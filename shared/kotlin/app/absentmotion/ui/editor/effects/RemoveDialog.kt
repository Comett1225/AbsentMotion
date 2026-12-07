package app.absentmotion.ui.editor.effects

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as Line
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.ai.AiAction
import app.absentmotion.ai.AiDevice
import app.absentmotion.ai.AiModel
import app.absentmotion.ai.AiNative
import app.absentmotion.ai.AiTools
import app.absentmotion.ai.AiVerdict
import app.absentmotion.ai.BackgroundRemoval
import app.absentmotion.ai.MAX_MATTE_SECONDS
import app.absentmotion.ai.MAX_REMOVE_GROW
import app.absentmotion.ai.MAX_TAPS
import app.absentmotion.ai.REMOVE_LIGHT_SIDE
import app.absentmotion.ai.RemoveQuality
import app.absentmotion.ai.RemoveSelection
import app.absentmotion.ai.Stroke
import app.absentmotion.ai.Tap
import app.absentmotion.ai.aiEstimate
import app.absentmotion.ai.aiRam
import app.absentmotion.ai.frameToView
import app.absentmotion.ai.imageEstimateText
import app.absentmotion.ai.matteSeconds
import app.absentmotion.ai.selectionAlpha
import app.absentmotion.ai.strongSide
import app.absentmotion.ai.viewToFrame
import app.absentmotion.export.formatBytes
import app.absentmotion.model.Scene
import app.absentmotion.ui.export.ExportIcons
import app.absentmotion.ui.editor.panels.EdgeSlider
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val BRUSH = 0.05f

private fun RemoveSelection.inView(turn: Int): RemoveSelection = copy(
    taps = taps.map { (u, v) -> frameToView(u, v, turn) },
    strokes = strokes.map { s -> Stroke(s.points.map { (u, v) -> frameToView(u, v, turn) }, s.size) },
)

@Composable
internal fun AiRemoveDialog(tools: AiTools, scene: Scene) {
    val layer = tools.removeSetup ?: return
    val context = LocalContext.current
    val fill = layer.mediaFill ?: return
    val image = !fill.video
    val media = scene.media(fill.uri)
    val turn = media?.orientation ?: 0
    val picture by produceState<ImageBitmap?>(null, fill.uri, fill.inTime, turn) {
        value = if (image) pickPicture(context, fill.uri, turn) else pickFrame(context, fill.uri, fill.inTime * 1000L)
    }
    val selection = tools.removal
    val quality = tools.removeQuality
    var brush by remember { mutableStateOf(false) }
    val overlay by produceState<ImageBitmap?>(null, picture, selection) {
        val shown = picture ?: return@produceState
        if (selection.empty) { value = null; return@produceState }
        value = try {
            withContext(Dispatchers.Default) {
                val full = shown.asAndroidBitmap()
                val scale = (320f / maxOf(full.width, full.height)).coerceAtMost(1f)
                val w = (full.width * scale).roundToInt().coerceAtLeast(1)
                val h = (full.height * scale).roundToInt().coerceAtLeast(1)
                val scaled = if (w == full.width && h == full.height) full else Bitmap.createScaledBitmap(full, w, h, true)
                val pixels = IntArray(w * h).also { scaled.getPixels(it, 0, w, 0, 0, w, h) }
                if (scaled !== full) scaled.recycle()
                val marked = selection.inView(turn).let { if (BackgroundRemoval.missingBytes(context) > 0) it.copy(taps = emptyList()) else it }
                val alpha = selectionAlpha(context, pixels, w, h, 0, marked)
                Bitmap.createBitmap(IntArray(w * h) { ((alpha[it].toInt() and 0xFF) * 3 / 5 shl 24) or 0xFF3B30 }, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    val seconds = if (image) 0.0 else media?.let(layer::matteSeconds) ?: 0.0
    val tooLong = !image && seconds > MAX_MATTE_SECONDS
    val missing = (if (AiModel.revision >= 0 && quality.model.installed(context)) 0L else quality.model.bytes) +
        (if (selection.taps.isEmpty()) 0L else BackgroundRemoval.missingBytes(context))
    var estimate by remember { mutableStateOf<String?>(null) }
    var cannot by remember { mutableStateOf(false) }
    LaunchedEffect(quality, layer, media) {
        estimate = null
        cannot = false
        if (media == null) return@LaunchedEffect
        val phone = AiDevice.phone(context)
        val side = if (quality == RemoveQuality.Light) REMOVE_LIGHT_SIDE else strongSide(aiRam(context), app.absentmotion.platform.PlatformFeatures.desktop)
        val gmac = (if (image) 1.0 else seconds * (media.fps ?: 30f)) * quality.model.gmacPerMegapixel * side * side / 1e6
        aiEstimate(phone.let { app.absentmotion.ai.AiPhone(it.runtime, it.gpu, it.ramBytes, it.speed, false) }, gmac, null).let {
            estimate = if (image) imageEstimateText(it) else it.text
            cannot = it.verdict == AiVerdict.Cannot
        }
    }
    AlertDialog(onDismissRequest = { tools.removeSetup = null },
        title = { Text(stringResource(AiAction.Remove.title), color = Am.OnDark) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Pills(listOf(false, true), brush, true, { stringResource(if (it) R.string.remove_brush else R.string.remove_tap) }) { brush = it }
                RemovePicker(picture, overlay, turn, selection, brush) { tools.removal = it }
                Text(stringResource(if (brush) R.string.remove_hint_brush else R.string.remove_hint_tap), Modifier.padding(top = 6.dp).fillMaxWidth().heightIn(min = 32.dp),
                    color = Am.Caption, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2)
                EdgeSlider(stringResource(R.string.remove_grow), selection.grow, 0..MAX_REMOVE_GROW) { tools.removal = selection.copy(grow = it) }
                Column(Modifier.padding(top = 8.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (option in RemoveQuality.entries) {
                        val on = option == quality
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (on) Am.FieldHi else Am.PanelInset)
                            .selectable(on, role = Role.RadioButton) { tools.removeQuality = option }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(on, null, colors = RadioButtonDefaults.colors(selectedColor = Am.Accent, unselectedColor = Am.OnDark))
                            Column(Modifier.padding(start = 10.dp)) {
                                Text(stringResource(option.title), color = if (on) Am.Accent else Am.OnDark, fontSize = 14.sp)
                                Text(stringResource(option.hint, formatBytes(option.model.bytes)), color = Am.Caption, fontSize = 12.sp, lineHeight = 16.sp)
                            }
                        }
                    }
                }
                val note = when {
                    media == null -> stringResource(R.string.aibrowser_no_size)
                    tooLong -> pluralStringResource(R.plurals.aibrowser_too_long, MAX_MATTE_SECONDS / 60, (MAX_MATTE_SECONDS / 60).toString())
                    else -> listOfNotNull(estimate ?: stringResource(if (image) R.string.ai_checking_device else R.string.ai_checking_phone),
                        if (missing > 0) stringResource(R.string.ai_download_once, formatBytes(missing)) else null).joinToString("\n")
                }
                Row(Modifier.padding(top = 12.dp).heightIn(min = 40.dp)) {
                    if (cannot && !tooLong) Icon(ExportIcons.Warning, null, Modifier.padding(end = 6.dp).size(16.dp), tint = Am.Warning)
                    Text(note, color = if (tooLong || cannot) Am.Warning else Am.Caption, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
        },
        confirmButton = {
            DialogPill(stringResource(if (missing > 0) R.string.ai_download_and_start else R.string.start),
                enabled = !selection.empty && media != null && !tooLong && (!cannot || AiNative.loaded)) {
                tools.apply(AiAction.Remove, confirmed = true, struggles = cannot)
            }
        },
        dismissButton = { DialogPill(stringResource(R.string.cancel), primary = false, editor = true) { tools.removeSetup = null } },
        containerColor = Am.Field)
}

@Composable
private fun RemovePicker(picture: ImageBitmap?, overlay: ImageBitmap?, turn: Int, selection: RemoveSelection, brush: Boolean, onChange: (RemoveSelection) -> Unit) {
    val latest by rememberUpdatedState(selection)
    var drawing by remember { mutableStateOf<List<Tap>>(emptyList()) }
    Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(240.dp).clip(RoundedCornerShape(6.dp)).background(Am.PanelInset), Alignment.Center) {
        if (picture == null) Text(stringResource(R.string.about_loading), color = Am.Caption, fontSize = 12.sp)
        else Canvas(Modifier.fillMaxSize().pointerInput(picture, turn, brush) {
            fun frame(at: Offset): Tap? {
                val box = fitted(picture, size.width.toFloat(), size.height.toFloat())
                if (!box.contains(at)) return null
                return viewToFrame((at.x - box.left) / box.width, (at.y - box.top) / box.height, turn)
            }
            if (brush) detectDragGestures(
                onDragStart = { at -> drawing = listOfNotNull(frame(at)) },
                onDragEnd = {
                    if (drawing.isNotEmpty()) onChange(latest.copy(strokes = latest.strokes + Stroke(drawing, BRUSH)))
                    drawing = emptyList()
                },
                onDragCancel = { drawing = emptyList() },
            ) { change, _ -> frame(change.position)?.let { drawing = drawing + it } }
            else detectTapGestures { at ->
                val box = fitted(picture, size.width.toFloat(), size.height.toFloat())
                val point = frame(at) ?: return@detectTapGestures
                val near = latest.taps.indexOfFirst { (u, v) ->
                    val (x, y) = frameToView(u, v, turn)
                    (Offset(box.left + x * box.width, box.top + y * box.height) - at).getDistance() < 24.dp.toPx()
                }
                onChange(latest.copy(taps = if (near >= 0) latest.taps.filterIndexed { i, _ -> i != near } else (latest.taps + point).takeLast(MAX_TAPS)))
            }
        }) {
            val box = fitted(picture, size.width, size.height)
            val offset = IntOffset(box.left.roundToInt(), box.top.roundToInt())
            val area = IntSize(box.width.roundToInt().coerceAtLeast(1), box.height.roundToInt().coerceAtLeast(1))
            drawImage(picture, dstOffset = offset, dstSize = area)
            overlay?.let { drawImage(it, dstOffset = offset, dstSize = area) }
            if (drawing.isNotEmpty()) {
                val path = Path()
                drawing.forEachIndexed { i, (u, v) ->
                    val (x, y) = frameToView(u, v, turn)
                    if (i == 0) path.moveTo(box.left + x * box.width, box.top + y * box.height) else path.lineTo(box.left + x * box.width, box.top + y * box.height)
                }
                drawPath(path, Color(0x99FF3B30), style = Line(BRUSH * minOf(box.width, box.height), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            for ((u, v) in selection.taps) {
                val (x, y) = frameToView(u, v, turn)
                val at = Offset(box.left + x * box.width, box.top + y * box.height)
                drawCircle(Color.Black.copy(alpha = 0.55f), 10.5.dp.toPx(), at)
                drawCircle(Am.Accent, 9.dp.toPx(), at)
                drawCircle(Color.White, 3.dp.toPx(), at)
            }
        }
        if (!selection.empty) Box(Modifier.align(Alignment.TopStart).padding(6.dp).height(30.dp).clip(RoundedCornerShape(15.dp)).background(Color.Black.copy(alpha = 0.6f))
            .clickable { onChange(RemoveSelection(grow = selection.grow)) }.padding(horizontal = 12.dp), Alignment.Center) {
            Text(stringResource(R.string.remove_clear), color = Color.White, fontSize = 13.sp, maxLines = 1)
        }
    }
}
