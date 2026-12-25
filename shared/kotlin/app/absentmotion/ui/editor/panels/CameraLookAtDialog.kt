package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.model.Layer
import app.absentmotion.model.applyCameraLookAt
import app.absentmotion.model.cameraLookAt
import app.absentmotion.model.orbitTargets
import app.absentmotion.ui.AppDialog
import app.absentmotion.ui.editor.ChromeIcons
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am

@Composable
internal fun CameraLookAtDialog(state: EditorState, camera: Layer, onDismiss: () -> Unit) {
    val existing = remember(camera.id) { camera.cameraLookAt() }
    val targets = remember(state.scene.node, camera.id) { state.scene.orbitTargets(camera.id) }
    var enabled by remember(camera.id) { mutableStateOf(existing != null) }
    var targetId by remember(camera.id) {
        mutableStateOf(existing?.takeIf { id -> targets.any { it.id == id } } ?: targets.firstOrNull()?.id)
    }
    var pickerOpen by remember(camera.id) { mutableStateOf(false) }
    val chosen = targets.firstOrNull { it.id == targetId }

    AppDialog(
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        title = { Text(stringResource(R.string.camera_lookat_title)) },
        containerColor = Am.Field,
        titleContentColor = Am.OnDark,
        textContentColor = Am.OnDark,
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.camera_lookat_subtitle), color = Am.Caption, fontSize = 12.sp, lineHeight = 16.sp)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                        .clickable { enabled = !enabled }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.camera_lookat_enable), Modifier.weight(1f), color = Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    PanelSwitch(enabled) { enabled = it }
                }
                Column(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.55f).clip(RoundedCornerShape(12.dp)).background(Am.PanelInset).padding(12.dp)) {
                    Text(stringResource(R.string.camera_orbit_target), color = Am.Caption, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    if (targets.isEmpty()) {
                        Text(stringResource(R.string.camera_orbit_no_targets), color = Am.Caption, fontSize = 13.sp)
                    } else {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Am.Panel)
                                .clickable(enabled = enabled) { pickerOpen = !pickerOpen }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                chosen?.let { "${it.label} \u2022 ${it.kind}" } ?: "",
                                Modifier.weight(1f), color = Am.OnDark, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Icon(ChromeIcons.ChevronDown, null, Modifier.size(16.dp), tint = Am.Caption)
                        }
                        if (pickerOpen && enabled) {
                            Spacer(Modifier.height(6.dp))
                            Column(Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (layer in targets) {
                                    val selected = layer.id == targetId
                                    Row(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) Am.FieldHi else Am.Panel)
                                            .clickable { targetId = layer.id; pickerOpen = false }
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            "${layer.label} \u2022 ${layer.kind}",
                                            Modifier.weight(1f),
                                            color = if (selected) Am.Accent else Am.OnDark,
                                            fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                        if (selected) Icon(PanelIcons.Check, null, Modifier.size(16.dp), tint = Am.Accent)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { DialogPill(stringResource(R.string.action_close), primary = false, editor = true) { onDismiss() } },
        confirmButton = {
            DialogPill(
                stringResource(if (!enabled && existing != null) R.string.camera_orbit_unbind else R.string.camera_lookat_apply),
                enabled = !enabled || targetId != null,
            ) {
                state.edit { it.applyCameraLookAt(camera.id, state.sampleMs, if (enabled) targetId else null) }
                onDismiss()
            }
        },
    )
}
