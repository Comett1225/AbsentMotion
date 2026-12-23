package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import app.absentmotion.ui.theme.scrimClose
import app.absentmotion.ui.theme.windowFade
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.absentmotion.R
import app.absentmotion.editor.CycleMode
import app.absentmotion.editor.CycleSettings
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.keyframedRefs
import app.absentmotion.editor.withCycleLoop
import app.absentmotion.editor.withRuntimeLoop
import app.absentmotion.editor.withoutRuntimeLoop
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.shownName
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.editor.panels.RampChip
import app.absentmotion.ui.theme.Am

@Composable
private fun refLabel(ref: PropRef): String = if (ref.kind == PropRef.Kind.Effect) {
    "${ref.effectIndex + 1} · ${ref.name}"
} else when (ref.name) {
    "location" -> stringResource(R.string.history_position)
    "scale" -> stringResource(R.string.history_size)
    "rotation" -> stringResource(R.string.history_rotation)
    "opacity" -> stringResource(R.string.history_opacity)
    "skew" -> stringResource(R.string.a11y_tab_skew)
    "tilt" -> stringResource(R.string.a11y_tab_tilt)
    "pivot" -> stringResource(R.string.a11y_tab_pivot)
    else -> ref.name
}

@Composable
internal fun LoopSheet(state: EditorState, layer: Layer, onClose: () -> Unit) {
    val refs = remember(layer.node) { layer.keyframedRefs() }
    var refIndex by remember(layer.id) { mutableIntStateOf(0) }
    var mode by remember { mutableIntStateOf(0) }
    var repeats by remember { mutableIntStateOf(2) }
    var pause by remember { mutableIntStateOf(0) }
    var elastic by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf(false) }
    val title = stringResource(R.string.loop)
    val propertyLabel = stringResource(R.string.loop_property)
    val modeLabel = stringResource(R.string.loop_mode)
    val repeatsLabel = stringResource(R.string.loop_repeats)
    val pauseLabel = stringResource(R.string.loop_pause)
    val elasticLabel = stringResource(R.string.loop_elastic)
    val applyLabel = stringResource(R.string.apply)
    val cancelLabel = stringResource(R.string.cancel)
    val repeatLabel = stringResource(R.string.loop_repeat)
    val pingPongLabel = stringResource(R.string.loop_ping_pong)
    val liveLabel = stringResource(R.string.loop_live)
    val offLabel = stringResource(R.string.loop_live_off)
    val repeatCounts = listOf(2, 3, 4, 6, 8)
    val pauses = listOf(0, 100, 250, 500, 1000)
    val fade = app.absentmotion.ui.theme.rememberWindowFade(onClose)
    Dialog(fade::close, sheetDialogProperties()) {
        PhoneScreen(onDismiss = fade::close, sheet = true) {
            Box(
                Modifier.fillMaxSize().windowFade(fade).scrimClose(fade::close).systemBarsPadding(),
                if (deskLayout) Alignment.Center else Alignment.BottomCenter,
            ) {
                Column(Modifier.fillMaxWidth().clip(SheetShape).background(Am.Panel).clickable(interactionSource = null, indication = null) {}.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Text(title, color = Am.OnDark, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(layer.shownName(), Modifier.padding(top = 4.dp), color = Am.OnDarkDim, fontSize = 13.sp, maxLines = 1)
                    Text(propertyLabel, Modifier.padding(top = 12.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).horizontalScroll(rememberScrollState()).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (index in refs.indices) RampChip(refLabel(refs[index]), true, index == refIndex) { refIndex = index }
                    }
                    Text(modeLabel, Modifier.padding(top = 10.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        RampChip(repeatLabel, true, mode == 0) { mode = 0 }
                        RampChip(pingPongLabel, true, mode == 1) { mode = 1 }
                    }
                    Text(repeatsLabel, Modifier.padding(top = 10.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (count in repeatCounts) RampChip("$count", true, count == repeats) { repeats = count }
                    }
                    Text(pauseLabel, Modifier.padding(top = 10.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (ms in pauses) RampChip(if (ms == 0) "0" else "${ms} ms", true, ms == pause) { pause = ms }
                    }
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 10.dp), Arrangement.spacedBy(6.dp)) {
                        RampChip(elasticLabel, true, elastic) { elastic = !elastic }
                        RampChip(liveLabel, true, live) { live = !live }
                        RampChip(offLabel, true, false) {
                            refs.getOrNull(refIndex)?.let { ref ->
                                state.edit { scene -> scene.update(layer.id) { current -> current.withoutRuntimeLoop(ref) ?: current } }
                                onClose()
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.spacedBy(10.dp)) {
                        Action(cancelLabel, Modifier.weight(1f), onClick = onClose)
                        Action(applyLabel, Modifier.weight(1f), primary = true, enabled = refs.isNotEmpty()) {
                            val ref = refs.getOrNull(refIndex) ?: return@Action
                            state.edit {
                                it.update(layer.id) { current ->
                                    if (live) current.withRuntimeLoop(ref, if (mode == 0) CycleMode.Repeat else CycleMode.PingPong, pause) ?: current
                                    else current.withCycleLoop(ref, CycleSettings(
                                        mode = if (mode == 0) CycleMode.Repeat else CycleMode.PingPong,
                                        repeats = repeats,
                                        pauseMs = pause,
                                        elastic = elastic,
                                    )) ?: current
                                }
                            }
                            onClose()
                        }
                    }
                }
            }
        }
    }
}
