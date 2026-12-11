package app.absentmotion.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.audio.BeatAnalysis
import app.absentmotion.audio.BeatBand
import app.absentmotion.audio.BeatHit
import app.absentmotion.audio.BeatMode
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.analyzeLayerBeats
import app.absentmotion.editor.applyBeatMarkers
import app.absentmotion.editor.clearClipBookmarks
import app.absentmotion.model.Layer
import app.absentmotion.model.shownName
import app.absentmotion.platform.BackHandler
import app.absentmotion.platform.Toast
import app.absentmotion.ui.adaptive.adaptiveWindowIsWide
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.editor.panels.NativeOverlayLayer
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.rememberWindowFade
import app.absentmotion.ui.theme.scrimClose
import app.absentmotion.ui.theme.windowFade
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
internal fun BeatSheetShell(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val centered = deskLayout || adaptiveWindowIsWide()
    val shape = if (centered) RoundedCornerShape(20.dp) else RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    val fade = rememberWindowFade(onClose)
    BackHandler(onBack = fade::close)
    NativeOverlayLayer {
        Box(
            Modifier
                .fillMaxSize()
                .windowFade(fade)
                .background(Color.Black.copy(alpha = 0.62f))
                .scrimClose(fade::close)
                .systemBarsPadding()
                .padding(if (centered) 20.dp else 0.dp),
            if (centered) Alignment.Center else Alignment.BottomCenter,
        ) {
            Column(
                Modifier
                    .then(if (centered) Modifier.widthIn(max = 460.dp) else Modifier)
                    .fillMaxWidth()
                    .clip(shape)
                    .background(Am.Panel)
                    .then(if (centered) Modifier.border(1.dp, Am.OnDark.copy(alpha = 0.09f), shape) else Modifier)
                    .clickable(interactionSource = null, indication = null) {}
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun BeatSheetHeader(title: String, subtitle: String, status: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Am.OnDark, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(subtitle, color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (status.isNotEmpty()) {
                    Text(status, color = Am.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Am.Field)
                .clickable(onClick = onClose),
            Alignment.Center,
        ) {
            Icon(ChromeIcons.Close, stringResource(R.string.cancel), Modifier.size(16.dp), tint = Am.OnDarkDim)
        }
    }
}

@Composable
internal fun BeatWaveformPreview(
    analysis: BeatAnalysis?,
    hits: List<BeatHit>,
    error: String?,
    height: Dp = 68.dp,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(Am.Well)
            .border(1.dp, Am.OnDark.copy(alpha = 0.06f), shape),
        Alignment.Center,
    ) {
        when {
            error != null -> Text(error, color = Am.OnDarkDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            analysis == null -> Text(stringResource(R.string.beat_reading), color = Am.OnDarkDim, fontSize = 13.sp, maxLines = 1)
            else -> {
                val waveColor = Am.OnDarkDim.copy(alpha = 0.42f)
                val pinColor = Am.Accent
                Canvas(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
                    val bars = analysis.waveform
                    val w = size.width
                    val h = size.height
                    val midY = h * 0.54f
                    if (bars.isNotEmpty() && w > 0f && h > 0f) {
                        val step = w / bars.size
                        val barW = max(1.5f, step * 0.62f)
                        val r = CornerRadius(barW * 0.5f, barW * 0.5f)
                        for (i in bars.indices) {
                            val amp = (bars[i] * h * 0.42f).coerceAtLeast(1.5f)
                            val x = i * step + (step - barW) * 0.5f
                            drawRoundRect(waveColor, Offset(x, midY - amp), Size(barW, amp * 2f), r)
                        }
                    }
                    val duration = analysis.durationMs
                    if (duration > 0.0 && hits.isNotEmpty()) {
                        val lineW = 1.8.dp.toPx()
                        val cap = 3.2.dp.toPx()
                        for (hit in hits) {
                            val x = ((hit.atMs / duration).toFloat().coerceIn(0f, 1f)) * w
                            val alpha = (0.55f + 0.45f * hit.strength).coerceIn(0.45f, 1f)
                            val c = pinColor.copy(alpha = alpha)
                            drawLine(c, Offset(x, cap * 1.4f), Offset(x, h), strokeWidth = lineW)
                            val head = Path().apply {
                                moveTo(x, 0f)
                                lineTo(x + cap, cap)
                                lineTo(x, cap * 2f)
                                lineTo(x - cap, cap)
                                close()
                            }
                            drawPath(head, c)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BeatSegmentedRow(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(shape)
            .background(Am.Field)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        for (i in labels.indices) {
            val active = i == selected
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) Am.Accent else Color.Transparent)
                    .clickable { onSelect(i) },
                Alignment.Center,
            ) {
                Text(
                    labels[i],
                    color = if (active) Color.White else Am.OnDarkDim,
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun BeatSliderRow(
    label: String,
    valueText: String,
    value: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableIntStateOf(1) }
    val thumbPx = with(androidx.compose.ui.platform.LocalDensity.current) { 9.dp.toPx() }
    fun along(x: Float) = ((x - thumbPx) / (widthPx - thumbPx * 2f).coerceAtLeast(1f)).coerceIn(0f, 1f)
    val clamped = value.coerceIn(0f, 1f)
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Am.OnDarkDim, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(valueText, color = Am.OnDark, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(30.dp)
                .onSizeChanged { widthPx = max(1, it.width) }
                .pointerInput(onChange) {
                    detectTapGestures { offset -> onChange(along(offset.x)) }
                }
                .pointerInput(onChange) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        onChange(along(change.position.x))
                    }
                },
            Alignment.CenterStart,
        ) {
            val trackBg = Am.Well
            val accent = Am.Accent
            val thumbColor = Color.White
            Canvas(Modifier.fillMaxSize()) {
                val trackH = 5.dp.toPx()
                val cy = size.height * 0.5f
                val r = CornerRadius(trackH * 0.5f, trackH * 0.5f)
                val thumbR = 9.dp.toPx()
                val usable = (size.width - thumbR * 2f).coerceAtLeast(1f)
                val cx = thumbR + clamped * usable
                drawRoundRect(trackBg, Offset(0f, cy - trackH * 0.5f), Size(size.width, trackH), r)
                drawRoundRect(accent, Offset(0f, cy - trackH * 0.5f), Size(cx, trackH), r)
                drawCircle(thumbColor, thumbR, Offset(cx, cy))
            }
        }
    }
}

@Composable
internal fun BeatMarkerSheet(state: EditorState, layer: Layer, onClose: () -> Unit) {
    val context = LocalContext.current
    val modes = listOf(BeatMode.Beats, BeatMode.Hits)
    val bands = listOf(BeatBand.All, BeatBand.Bass, BeatBand.Mid, BeatBand.High)
    var mode by remember(layer.id) { mutableIntStateOf(0) }
    var band by remember(layer.id) { mutableIntStateOf(0) }
    var sensitivity by remember(layer.id) { mutableFloatStateOf(0.5f) }
    var analysis by remember(layer.id) { mutableStateOf<BeatAnalysis?>(null) }
    var error by remember(layer.id) { mutableStateOf<String?>(null) }
    val noSoundText = stringResource(R.string.menu_beats_not_found)
    LaunchedEffect(layer.node) {
        analysis = null
        error = null
        val result = runCatching { analyzeLayerBeats(context, state.scene, layer) }
        analysis = result.getOrNull()
        if (result.isFailure) error = noSoundText
    }
    val hits = remember(analysis, mode, band, sensitivity) {
        analysis?.pick(bands[band], modes[mode], sensitivity).orEmpty()
    }
    val hasClipMarks = remember(state.scene.bookmarks, layer.startTime, layer.endTime) {
        state.scene.bookmarks.any { it in layer.startTime..layer.endTime }
    }
    val status = when {
        error != null -> ""
        analysis == null -> stringResource(R.string.beat_reading)
        hits.isEmpty() -> stringResource(R.string.beat_none)
        analysis!!.bpm >= 40.0 -> stringResource(R.string.beat_bpm_count, analysis!!.bpm.roundToInt().toString(), hits.size.toString())
        else -> stringResource(R.string.beat_found, hits.size.toString())
    }
    BeatSheetShell(onClose) {
        BeatSheetHeader(
            title = stringResource(R.string.beat_markers_title),
            subtitle = layer.shownName(),
            status = status,
            onClose = onClose,
        )
        Spacer(Modifier.height(14.dp))
        BeatWaveformPreview(analysis, hits, error, height = 74.dp)
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.beat_mode), color = Am.OnDarkDim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        BeatSegmentedRow(
            labels = listOf(stringResource(R.string.beat_mode_beats), stringResource(R.string.beat_mode_hits)),
            selected = mode,
            onSelect = { mode = it },
        )
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.beat_band), color = Am.OnDarkDim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        BeatSegmentedRow(
            labels = listOf(
                stringResource(R.string.font_source_all),
                stringResource(R.string.beat_bass),
                stringResource(R.string.beat_mid),
                stringResource(R.string.beat_high),
            ),
            selected = band,
            onSelect = { band = it },
        )
        Spacer(Modifier.height(12.dp))
        BeatSliderRow(
            label = stringResource(R.string.beat_sensitivity),
            valueText = "${(sensitivity * 100).roundToInt()}%",
            value = sensitivity,
            onChange = { sensitivity = it },
        )
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (hasClipMarks) {
                Action(stringResource(R.string.beat_clear), Modifier.weight(1f)) {
                    state.clearClipBookmarks(layer)
                    onClose()
                }
            } else {
                Action(stringResource(R.string.cancel), Modifier.weight(1f), onClick = onClose)
            }
            Action(
                label = stringResource(R.string.menu_mark_beats),
                modifier = Modifier.weight(1.4f),
                primary = true,
                enabled = analysis != null && hits.isNotEmpty(),
            ) {
                val count = state.applyBeatMarkers(layer, hits, replaceInClip = true)
                val appContext = context.applicationContext
                val msg = if (count == 0) appContext.getString(R.string.menu_no_new_beats)
                else appContext.resources.getQuantityString(R.plurals.menu_beats_marked, count, count.toString())
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                onClose()
            }
        }
    }
}
