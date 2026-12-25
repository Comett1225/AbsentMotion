package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.model.Layer
import app.absentmotion.model.applyCameraOrbit
import app.absentmotion.model.cameraOrbit
import app.absentmotion.model.orbitTargets
import app.absentmotion.ui.AppDialog
import app.absentmotion.ui.editor.ChromeIcons
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am

@Composable
internal fun CameraOrbitDialog(state: EditorState, camera: Layer, onDismiss: () -> Unit) {
    val existing = remember(camera.id) { camera.cameraOrbit() }
    val targets = remember(state.scene.node, camera.id) { state.scene.orbitTargets(camera.id) }
    var bound by remember(camera.id) { mutableStateOf(existing != null) }
    var targetId by remember(camera.id) {
        mutableStateOf(existing?.targetId?.takeIf { id -> targets.any { it.id == id } } ?: targets.firstOrNull()?.id)
    }
    var pickerOpen by remember(camera.id) { mutableStateOf(false) }
    var px by remember(camera.id) { mutableStateOf(existing?.px ?: true) }
    var py by remember(camera.id) { mutableStateOf(existing?.py ?: true) }
    var pz by remember(camera.id) { mutableStateOf(existing?.pz ?: true) }
    var rx by remember(camera.id) { mutableStateOf(existing?.rx ?: false) }
    var ry by remember(camera.id) { mutableStateOf(existing?.ry ?: false) }
    var rz by remember(camera.id) { mutableStateOf(existing?.rz ?: false) }
    val chosen = targets.firstOrNull { it.id == targetId }
    val unbinding = !bound && existing != null

    AppDialog(
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        title = { Text(stringResource(R.string.camera_orbit_title)) },
        containerColor = Am.Field,
        titleContentColor = Am.OnDark,
        textContentColor = Am.OnDark,
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.camera_orbit_subtitle), color = Am.Caption, fontSize = 12.sp, lineHeight = 16.sp)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.PanelInset)
                        .clickable { bound = !bound }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.camera_orbit_bind), Modifier.weight(1f), color = Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    PanelSwitch(bound) { bound = it }
                }
                Column(Modifier.fillMaxWidth().alpha(if (bound) 1f else 0.55f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.PanelInset).padding(12.dp)) {
                        Text(stringResource(R.string.camera_orbit_target), color = Am.Caption, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(6.dp))
                        if (targets.isEmpty()) {
                            Text(stringResource(R.string.camera_orbit_no_targets), color = Am.Caption, fontSize = 13.sp)
                        } else {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Am.Panel)
                                    .clickable(enabled = bound) { pickerOpen = !pickerOpen }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    chosen?.let { "${it.label} \u2022 ${it.kind}" } ?: "",
                                    Modifier.weight(1f), color = Am.OnDark, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Icon(ChromeIcons.ChevronDown, null, Modifier.size(16.dp), tint = Am.Caption)
                            }
                            if (pickerOpen && bound) {
                                Spacer(Modifier.height(6.dp))
                                Column(Modifier.fillMaxWidth().heightIn(max = 140.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.PanelInset).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.camera_orbit_follow), color = Am.OnDark, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        AxisChipRow(stringResource(R.string.camera_orbit_position), px, py, pz, bound, { px = it }, { py = it }, { pz = it })
                        AxisChipRow(stringResource(R.string.camera_orbit_rotation), rx, ry, rz, bound, { rx = it }, { ry = it }, { rz = it })
                        Text(stringResource(R.string.camera_orbit_hint), color = Am.Caption, fontSize = 11.sp, lineHeight = 15.sp)
                    }
                }
                if (unbinding) {
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Am.PanelInset)
                            .border(1.dp, Am.Accent.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Text(stringResource(R.string.camera_orbit_unbind_note), color = Am.OnDark, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                }
            }
        },
        dismissButton = { DialogPill(stringResource(R.string.action_close), primary = false, editor = true) { onDismiss() } },
        confirmButton = {
            DialogPill(
                stringResource(if (unbinding) R.string.camera_orbit_unbind else R.string.camera_orbit_apply),
                enabled = !bound || targetId != null,
            ) {
                state.edit { it.applyCameraOrbit(camera.id, state.sampleMs, bound, targetId, px, py, pz, rx, ry, rz) }
                onDismiss()
            }
        },
    )
}

@Composable
private fun AxisChipRow(
    label: String,
    x: Boolean,
    y: Boolean,
    z: Boolean,
    enabled: Boolean,
    onX: (Boolean) -> Unit,
    onY: (Boolean) -> Unit,
    onZ: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, Modifier.width(56.dp), color = Am.Caption, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        AxisChip("X", x, enabled, Modifier.weight(1f)) { onX(!x) }
        AxisChip("Y", y, enabled, Modifier.weight(1f)) { onY(!y) }
        AxisChip("Z", z, enabled, Modifier.weight(1f)) { onZ(!z) }
    }
}

@Composable
private fun AxisChip(axis: String, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    val bg = if (selected) Am.Accent.copy(alpha = 0.16f) else Am.Panel
    val stroke = if (selected) Am.Accent else Color.Transparent
    Row(
        modifier.height(34.dp).clip(shape).background(bg).border(1.dp, stroke, shape)
            .clickable(enabled = enabled, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected) {
            Icon(PanelIcons.Check, null, Modifier.size(14.dp), tint = Am.Accent)
            Spacer(Modifier.width(4.dp))
        }
        Text(axis, color = if (selected) Am.Accent else Am.OnDark, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}
