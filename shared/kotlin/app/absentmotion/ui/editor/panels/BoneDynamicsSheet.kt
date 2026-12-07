package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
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
import app.absentmotion.editor.BoneDynamicsSettings
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.withBoneDynamics
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.shownName
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.editor.Action
import app.absentmotion.ui.editor.PhoneScreen
import app.absentmotion.ui.editor.SheetShape
import app.absentmotion.ui.theme.Am

@Composable
internal fun BoneDynamicsSheet(state: EditorState, layer: Layer, ref: PropRef, onClose: () -> Unit) {
    var stiffness by remember(ref) { mutableIntStateOf(1) }
    var damping by remember(ref) { mutableIntStateOf(1) }
    var delay by remember(ref) { mutableIntStateOf(1) }
    var live by remember(ref) { mutableStateOf(false) }
    val stiffnessValues = listOf(40f, 80f, 120f, 160f)
    val dampingValues = listOf(4f, 8f, 12f, 20f)
    val delayValues = listOf(0, 50, 100, 200)
    val title = stringResource(R.string.bone_dynamics)
    val stiffnessLabel = stringResource(R.string.bone_stiffness)
    val dampingLabel = stringResource(R.string.bone_damping)
    val delayLabel = stringResource(R.string.bone_delay)
    val applyLabel = stringResource(R.string.apply)
    val cancelLabel = stringResource(R.string.cancel)
    val bakeLabel = stringResource(R.string.bone_bake)
    val liveLabel = stringResource(R.string.bone_live)
    val offLabel = stringResource(R.string.audio_choice_off)
    Dialog(onClose, sheetDialogProperties()) {
        PhoneScreen(onDismiss = onClose, sheet = true) {
            Box(
                Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = onClose).systemBarsPadding(),
                if (deskLayout) Alignment.Center else Alignment.BottomCenter,
            ) {
                Column(Modifier.fillMaxWidth().clip(SheetShape).background(Am.Panel).clickable(interactionSource = null, indication = null) {}.padding(16.dp)) {
                    Text(title, color = Am.OnDark, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("${layer.shownName()} · ${ref.name}", Modifier.padding(top = 4.dp), color = Am.OnDarkDim, fontSize = 13.sp, maxLines = 1)
                    Text(stiffnessLabel, Modifier.padding(top = 12.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (index in stiffnessValues.indices) RampChip("${stiffnessValues[index].toInt()}", true, index == stiffness) { stiffness = index }
                    }
                    Text(dampingLabel, Modifier.padding(top = 10.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (index in dampingValues.indices) RampChip("${dampingValues[index].toInt()}", true, index == damping) { damping = index }
                    }
                    Text(delayLabel, Modifier.padding(top = 10.dp), color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1)
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                        for (index in delayValues.indices) RampChip(if (delayValues[index] == 0) "0" else "${delayValues[index]} ms", true, index == delay) { delay = index }
                    }
                    Row(Modifier.fillMaxWidth().height(34.dp).padding(top = 10.dp), Arrangement.spacedBy(6.dp)) {
                        RampChip(bakeLabel, true, !live) { live = false }
                        RampChip(liveLabel, true, live) { live = true }
                        RampChip(offLabel, true, false) {
                            state.edit { scene -> scene.update(layer.id) { current -> current.withProp("model.dynamics", "float", "0") } }
                            onClose()
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.spacedBy(10.dp)) {
                        Action(cancelLabel, Modifier.weight(1f), onClick = onClose)
                        Action(applyLabel, Modifier.weight(1f), primary = true) {
                            if (live) {
                                state.edit { scene ->
                                    scene.update(layer.id) { current ->
                                        current.withProp("model.dynamics", "float", "1")
                                            .withProp("model.dynamics.stiffness", "float", stiffnessValues[stiffness].toString())
                                            .withProp("model.dynamics.damping", "float", dampingValues[damping].toString())
                                            .withProp("model.dynamics.delay", "float", delayValues[delay].toString())
                                    }
                                }
                                onClose()
                                return@Action
                            }
                            state.edit {
                                it.update(layer.id) { current ->
                                    current.withBoneDynamics(ref, BoneDynamicsSettings(
                                        stiffness = stiffnessValues[stiffness],
                                        damping = dampingValues[damping],
                                        delayMs = delayValues[delay],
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
