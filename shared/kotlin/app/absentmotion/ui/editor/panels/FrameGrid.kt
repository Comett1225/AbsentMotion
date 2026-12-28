package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.FrameFilter
import app.absentmotion.editor.FramePlay
import app.absentmotion.editor.framesShown
import app.absentmotion.editor.withGridPick
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.frameLabels
import app.absentmotion.model.shownFrame
import app.absentmotion.ui.HoldName
import app.absentmotion.ui.editor.DropOrRise
import app.absentmotion.ui.editor.FrameThumbnail
import app.absentmotion.ui.editor.GRID_FRAME_PX
import app.absentmotion.ui.editor.MenuPopup
import app.absentmotion.ui.editor.MenuRow
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.home.HomeIcons
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Presence
import kotlin.math.roundToInt

private val BarHeight = 40.dp

@Composable
internal fun FrameGridButton(state: EditorState, modifier: Modifier = Modifier) {
    Row(modifier.height(38.dp).padding(bottom = 4.dp).clip(PanelShape).background(Am.Button).clickable(role = Role.Button) { state.frameGrid = true }.padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        PanelIcon(HomeIcons.Squares, Am.OnDark, size = 20.dp)
        Text(stringResource(R.string.frame_all), color = Am.OnDark, fontSize = 13.sp, maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun FrameGrid(state: EditorState, layer: Layer, scene: Scene, modifier: Modifier = Modifier) {
    val settings = state.settings
    val shown = layer.shownFrame(state.sampleMs.toDouble(), state.scene.fps)
    val names = remember(scene.node) { scene.frameLabels.associate { it.from to it.name } }
    val frames = remember(scene.node, state.frameFilter) { scene.framesShown(state.frameFilter) }
    val at = frames.binarySearch(shown)
    val list = settings.frameList
    val grid = androidx.compose.runtime.key(layer.id) { rememberLazyGridState(maxOf(at, 0)) }
    LaunchedEffect(at, frames) { if (at >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.index == at }) grid.scrollToItem(at) }
    fun pick(frame: Int) = state.editSelected { it.withGridPick(frame, state.framePlay, settings.frameKeys, state.sampleMs, state.scene.fps) }
    Column(modifier.background(Am.Panel)) {
        Row(Modifier.fillMaxWidth().height(BarHeight).padding(horizontal = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).fillMaxHeight().toggleable(settings.frameKeys, role = Role.Switch) { settings.frameKeys = it },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThinSwitch(settings.frameKeys, Modifier.clearAndSetSemantics {}) { settings.frameKeys = it }
                FitText(stringResource(R.string.frame_create_key), Modifier.weight(1f).padding(start = 2.dp), TextAlign.Start)
            }
            Choice(FramePlay.entries, state.framePlay, { it.text }) { state.framePlay = it }
        }
        if (frames.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().padding(20.dp), Alignment.Center) {
            Text(stringResource(R.string.frame_labels_hint), color = Am.OnDarkDim, fontSize = 12.sp, textAlign = TextAlign.Center)
        } else LazyVerticalGrid(
            if (list) GridCells.Fixed(1) else GridCells.Adaptive(settings.frameSize.dp), Modifier.weight(1f).fillMaxWidth(), grid,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(frames, key = { it }) { frame -> FrameCell(state, layer, frame, names[frame], frame == shown, list) { pick(frame) } }
        }
        Row(Modifier.fillMaxWidth().height(BarHeight).padding(horizontal = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            GridTool(HomeIcons.Squares, stringResource(R.string.home_view_cards), !list) { settings.frameList = false }
            GridTool(HomeIcons.Rows, stringResource(R.string.home_view_list), list) { settings.frameList = true }
            Choice(FrameFilter.entries, state.frameFilter, { it.text }) { state.frameFilter = it }
            val size = stringResource(R.string.panel_size)
            ThinSlider(settings.frameSize.toFloat(), { settings.frameSize = it.roundToInt() }, Modifier.weight(1f).semantics { contentDescription = size }, valueRange = 48f..200f)
        }
    }
}

@Composable
private fun FrameCell(state: EditorState, layer: Layer, frame: Int, name: String?, shown: Boolean, list: Boolean, pick: () -> Unit) {
    val title = stringResource(R.string.frame_number, "${frame + 1}")
    val cell = Modifier.clip(PanelShape).background(Am.Well).then(if (shown) Modifier.border(2.dp, Am.Accent, PanelShape) else Modifier).clickable(role = Role.Button, onClick = pick)
        .clearAndSetSemantics { contentDescription = if (name == null) title else "$title, $name"; selected = shown }
    if (list) Row(cell.fillMaxWidth().height((state.settings.frameSize * 0.6f).coerceAtLeast(36f).dp).padding(end = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        FrameThumbnail(layer, frame, state.engine, Modifier.fillMaxHeight().aspectRatio(1f).padding(3.dp), GRID_FRAME_PX)
        Text(title, color = Am.OnDark, fontSize = 13.sp, maxLines = 1, softWrap = false)
        Text(name.orEmpty(), Modifier.weight(1f), color = Am.OnDarkDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
    } else Box(cell.aspectRatio(1f)) {
        FrameThumbnail(layer, frame, state.engine, Modifier.fillMaxSize().padding(3.dp), GRID_FRAME_PX)
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp), verticalAlignment = Alignment.Bottom) {
            val shade = TextStyle(shadow = Shadow(Color.Black, blurRadius = 6f))
            Text(name.orEmpty(), Modifier.weight(1f).padding(end = 3.dp), color = Am.OnDark, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, style = shade)
            Text("${frame + 1}", color = Am.OnDark, fontSize = 9.sp, maxLines = 1, softWrap = false, style = shade)
        }
    }
}

@Composable
private fun GridTool(icon: ImageVector, name: String, on: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(34.dp).clip(PanelShape).background(if (on) Am.Button else Color.Transparent).clickable(role = Role.Button, onClick = onClick).semantics { selected = on }, Alignment.Center) {
        PanelIcon(icon, if (on) Am.Accent else Am.OnDark, size = 20.dp, description = name)
        HoldName(name)
    }
}

@Composable
private fun <T> RowScope.Choice(all: List<T>, chosen: T, text: (T) -> Int, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.weight(1f)) {
        Row(Modifier.fillMaxWidth().height(32.dp).clip(PanelShape).background(Am.Button).clickable(role = Role.DropdownList) { open = true }.padding(start = 10.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            FitText(stringResource(text(chosen)), Modifier.weight(1f), TextAlign.Start)
            Spacer(Modifier.width(4.dp))
            PanelIcon(HomeIcons.ChevronDown, Am.OnDarkDim, size = 14.dp)
        }
        Presence(open) {
            MenuPopup(DropOrRise, { open = false }) {
                all.forEach { one -> MenuRow(stringResource(text(one)), trailing = if (one == chosen) PanelIcons.Check else null) { onChoose(one); open = false } }
            }
        }
    }
}

@Composable
private fun FitText(text: String, modifier: Modifier, align: TextAlign) =
    Text(text, modifier, color = Am.OnDark, textAlign = align, maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(7.sp, 13.sp, 0.5.sp))
