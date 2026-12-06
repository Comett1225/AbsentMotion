package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.absentmotion.R
import app.absentmotion.audio.PcmDecoder
import app.absentmotion.editor.BeatBand
import app.absentmotion.editor.BeatProperty
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.analyzeBeats
import app.absentmotion.editor.applyBeatLink
import app.absentmotion.editor.beatLinks
import app.absentmotion.editor.unlinkBeatLink
import app.absentmotion.model.Layer
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.shownName
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.editor.panels.RampChip
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Composable
internal fun BeatLinkSheet(state: EditorState, audio: Layer, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val candidates = remember(state.scene) {
        state.scene.layers.filter { it.kind != "audio" && it.kind != "camera" && it.kind != "light" }
    }
    val bands = listOf(BeatBand.All, BeatBand.Bass, BeatBand.Mid, BeatBand.High)
    val properties = listOf(BeatProperty.Scale, BeatProperty.Rotation, BeatProperty.Position)
    val strengths = listOf(0.25f, 0.5f, 1f, 1.5f)
    val firstLink = remember(audio.id) { audio.beatLinks.firstOrNull() }
    var target by remember(audio.id) {
        mutableStateOf(firstLink?.let { link -> candidates.firstOrNull { it.id == link.targetId } } ?: candidates.lastOrNull())
    }
    var band by remember(audio.id) { mutableIntStateOf(firstLink?.let { link -> bands.indexOf(link.band) }?.coerceAtLeast(0) ?: 0) }
    var property by remember(audio.id) { mutableIntStateOf(firstLink?.let { link -> properties.indexOf(link.property) }?.coerceAtLeast(0) ?: 0) }
    var strength by remember(audio.id) {
        mutableIntStateOf(firstLink?.let { link -> strengths.indices.minByOrNull { kotlin.math.abs(strengths[it] - link.strength) } } ?: 1)
    }
    var markers by remember(audio.id) { mutableStateOf(firstLink?.markers ?: true) }
    var found by remember(audio.id) { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    val bandNames = listOf(R.string.font_source_all, R.string.beat_bass, R.string.beat_mid, R.string.beat_high)
    val propertyNames = listOf(R.string.panel_size, R.string.a11y_tab_rotate, R.string.history_position)
    val title = stringResource(R.string.beat_link)
    val linkedLabel = stringResource(R.string.beat_linked)
    val targetLabel = stringResource(R.string.beat_target)
    val bandLabel = stringResource(R.string.beat_band)
    val propertyLabel = stringResource(R.string.beat_property)
    val strengthLabel = stringResource(R.string.beat_strength)
    val markersLabel = stringResource(R.string.beat_markers)
    val applyLabel = stringResource(R.string.apply)
    val cancelLabel = stringResource(R.string.cancel)
    LaunchedEffect(audio.node, band) {
        val uri = audio.node["src"] ?: return@LaunchedEffect
        found = null
        val timing = VideoTiming(audio)
        val from = timing.mediaMs(0.0).toInt().coerceAtLeast(0)
        val to = timing.mediaMs((audio.endTime - audio.startTime).toDouble()).toInt()
        found = withContext(Dispatchers.IO) {
            runCatching { PcmDecoder(context, uri).use { analyzeBeats(it, bands[band], from, to) { isActive } } }.getOrNull()?.size
        }
    }
    Dialog(onClose, sheetDialogProperties()) {
        PhoneScreen(onDismiss = onClose, sheet = true) {
            Box(
                Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = onClose).systemBarsPadding(),
                if (deskLayout) Alignment.Center else Alignment.BottomCenter,
            ) {
                Column(Modifier.fillMaxWidth().clip(SheetShape).background(Am.Panel).clickable(interactionSource = null, indication = null) {}.padding(16.dp)) {
                    Text(title, color = Am.OnDark, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(audio.shownName(), Modifier.padding(top = 4.dp), color = Am.OnDarkDim, fontSize = 13.sp, maxLines = 1)
                    if (audio.beatLinks.isNotEmpty()) {
                        Text(linkedLabel, Modifier.padding(top = 12.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                        Row(Modifier.fillMaxWidth().height(34.dp).horizontalScroll(rememberScrollState()).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                            for (record in audio.beatLinks) {
                                val name = candidates.firstOrNull { it.id == record.targetId }?.shownName() ?: "#${record.targetId}"
                                RampChip(stringResource(R.string.beat_unlink, name), true, true) {
                                    state.unlinkBeatLink(audio.id, record)
                                }
                            }
                        }
                    }
                    Text(targetLabel, Modifier.padding(top = 12.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).horizontalScroll(rememberScrollState()).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (layer in candidates.takeLast(24)) {
                            RampChip(layer.shownName(), true, layer.id == target?.id) { target = layer }
                        }
                    }
                    Text(propertyLabel, Modifier.padding(top = 10.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (i in properties.indices) RampChip(stringResource(propertyNames[i]), true, i == property) { property = i }
                    }
                    Text(bandLabel, Modifier.padding(top = 10.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (i in bands.indices) RampChip(stringResource(bandNames[i]), true, i == band) { band = i }
                    }
                    Text(strengthLabel, Modifier.padding(top = 10.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (i in strengths.indices) RampChip("${(strengths[i] * 100).toInt()}%", true, i == strength) { strength = i }
                    }
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 10.dp), Arrangement.spacedBy(6.dp)) {
                        RampChip(markersLabel, true, markers) { markers = !markers }
                    }
                    Text(
                        when {
                            found == null -> "…"
                            found == 0 -> stringResource(R.string.beat_none)
                            else -> stringResource(R.string.beat_found, found.toString())
                        },
                        Modifier.padding(top = 14.dp, bottom = 8.dp), color = Am.OnDark, fontSize = 14.sp, maxLines = 1,
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.spacedBy(10.dp)) {
                        Action(cancelLabel, Modifier.weight(1f), onClick = onClose)
                        Action(applyLabel, Modifier.weight(1f), primary = true, enabled = !busy && target != null && (found ?: 0) > 0) {
                            val chosen = target ?: return@Action
                            busy = true
                            scope.launch {
                                state.applyBeatLink(context, audio.id, chosen.id, bands[band], properties[property], strengths[strength], markers)
                                busy = false
                                onClose()
                            }
                        }
                    }
                }
            }
        }
    }
}
