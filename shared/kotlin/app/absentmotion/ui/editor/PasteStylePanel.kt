package app.absentmotion.ui.editor

import androidx.compose.foundation.background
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.absentmotion.R
import app.absentmotion.editor.AlightStyleParts
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.StyleClipboard
import app.absentmotion.editor.StylePart
import app.absentmotion.editor.StyleSnapshot
import app.absentmotion.editor.pasteStyleOnChosen
import app.absentmotion.platform.Hint
import app.absentmotion.platform.LocalContext
import app.absentmotion.ui.AppDialog
import app.absentmotion.ui.HoldName
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.theme.Am

private val TileShape = RoundedCornerShape(6.dp)

internal fun styleIcon(part: StylePart): ImageVector = when (part) {
    StylePart.ColorFill -> PanelIcons.PaintBucket
    StylePart.BorderShadow -> PanelIcons.BorderShadow
    StylePart.Blending -> PanelIcons.Blending
    StylePart.Transform -> PanelIcons.MoveTransform
    StylePart.Text -> TextIcons.Edit
    StylePart.Effects -> PanelIcons.Effects
    StylePart.Speed -> PanelIcons.Speed
    StylePart.Motions -> PanelIcons.Animate
}

@Composable
internal fun StylePasteHost(state: EditorState) {
    val context = LocalContext.current
    val feedback = state.stylePasteFeedback
    LaunchedEffect(feedback) {
        if (feedback != null) {
            styleToast(context, feedback)
            state.stylePasteFeedback = null
        }
    }
    if (!state.stylePasteOpen) return
    val snapshot = StyleClipboard.snapshot ?: run { state.stylePasteOpen = false; return }
    AppDialog(
        onDismissRequest = { state.stylePasteOpen = false },
        title = null,
        confirmButton = {},
        containerColor = Am.Field,
        titleContentColor = Am.OnDark,
        textContentColor = Am.OnDark,
        text = {
            PasteStylePanel(
                snapshot = snapshot,
                selected = StyleClipboard.selection,
                onToggle = StyleClipboard::toggle,
                onBack = null,
                onCancel = { state.stylePasteOpen = false },
                onPaste = {
                    val parts = StyleClipboard.activeSelection()
                    state.stylePasteOpen = false
                    styleToast(context, state.pasteStyleOnChosen(parts))
                },
            )
        },
    )
}

@Composable
internal fun PasteStylePopup(state: EditorState, position: PopupPositionProvider, onDismiss: () -> Unit) {
    val snapshot = StyleClipboard.snapshot ?: return
    val context = LocalContext.current
    Popup(position, onDismiss, PopupProperties(focusable = true)) {
        app.absentmotion.ui.editor.panels.NativeOverlayLayer {
            Box(Modifier.deskCursor().width(if (deskLayout) 244.dp else 250.dp).clip(TileShape).background(Am.Field)) {
                PasteStylePanel(
                    snapshot = snapshot,
                    selected = StyleClipboard.selection,
                    onToggle = StyleClipboard::toggle,
                    onBack = null,
                    onCancel = onDismiss,
                    onPaste = {
                        val parts = StyleClipboard.activeSelection()
                        onDismiss()
                        styleToast(context, state.pasteStyleOnChosen(parts))
                    },
                )
            }
        }
    }
}

@Composable
internal fun PasteStylePanel(
    snapshot: StyleSnapshot,
    selected: Set<StylePart>,
    onToggle: (StylePart) -> Unit,
    onBack: (() -> Unit)?,
    onCancel: () -> Unit,
    onPaste: () -> Unit,
) {
    val row1 = AlightStyleParts.subList(0, 3)
    val row2 = AlightStyleParts.subList(3, 7)
    val activeCount = selected.count { snapshot.isOffered(it) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 38.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                val backLabel = stringResource(R.string.topbar_back)
                Box(
                    Modifier.size(36.dp).clip(TileShape).clickable(role = Role.Button, onClick = onBack),
                    Alignment.Center,
                ) {
                    Icon(PanelIcons.Back, backLabel, Modifier.size(20.dp), tint = Am.OnDark)
                    HoldName(backLabel)
                }
            }
            Text(
                stringResource(R.string.menu_paste_style),
                Modifier.weight(1f).padding(start = if (onBack != null) 4.dp else 6.dp),
                color = Am.OnDark,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (part in row1) {
                StyleToggleTile(part, part in selected, snapshot.isOffered(part), Modifier.weight(1f)) { onToggle(part) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (part in row2) {
                StyleToggleTile(part, part in selected, snapshot.isOffered(part), Modifier.weight(1f)) { onToggle(part) }
            }
        }
        if (snapshot.hasMotions) {
            StyleToggleRow(StylePart.Motions, StylePart.Motions in selected) { onToggle(StylePart.Motions) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            ActionTextButton(stringResource(R.string.cancel), enabled = true, accent = false, onClick = onCancel)
            Spacer(Modifier.width(4.dp))
            ActionTextButton(stringResource(R.string.downloader_paste), enabled = activeCount > 0, accent = true, onClick = onPaste)
        }
    }
}

@Composable
private fun StyleToggleTile(
    part: StylePart,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onToggle: () -> Unit,
) {
    val label = stringResource(part.label)
    val tint = when {
        !enabled -> Am.OnDark.copy(alpha = DimAlpha)
        selected -> Am.Accent
        else -> Am.OnDark
    }
    val tile: @Composable () -> Unit = {
        Box(
            Modifier.fillMaxWidth().height(52.dp).clip(TileShape).background(Am.Button)
                .testTag("paste-style-${part.name}")
                .semantics { contentDescription = label }
                .toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() }),
            Alignment.Center,
        ) {
            Icon(styleIcon(part), null, Modifier.size(24.dp), tint = tint)
            HoldName(label)
        }
    }
    Box(modifier) {
        if (deskLayout) Hint(label, tile) else tile()
    }
}

@Composable
private fun StyleToggleRow(part: StylePart, selected: Boolean, onToggle: () -> Unit) {
    val label = stringResource(part.label)
    val tint = if (selected) Am.Accent else Am.OnDark
    Row(
        Modifier.fillMaxWidth().height(40.dp).clip(TileShape).background(Am.Button)
            .testTag("paste-style-${part.name}")
            .semantics { contentDescription = label }
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(styleIcon(part), null, Modifier.size(20.dp), tint = tint)
        Text(label, color = tint, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun ActionTextButton(label: String, enabled: Boolean, accent: Boolean, onClick: () -> Unit) {
    val color = when {
        !enabled -> Am.OnDark.copy(alpha = DimAlpha)
        accent -> Am.Accent
        else -> Am.OnDark
    }
    Box(
        Modifier.heightIn(min = 40.dp).clip(TileShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        Alignment.Center,
    ) {
        Text(label.uppercase(), color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
