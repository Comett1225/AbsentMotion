package app.absentmotion.ui.editor

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.audio.SoundGroup
import app.absentmotion.audio.SoundShelf
import app.absentmotion.audio.cover
import app.absentmotion.platform.LocalContext
import app.absentmotion.ui.home.HomeIcons
import app.absentmotion.ui.home.deskPress
import app.absentmotion.ui.theme.Am

@Composable
internal fun SoundShelfGrid(
    shelves: List<SoundShelf>,
    group: SoundGroup,
    modifier: Modifier,
    state: LazyGridState = rememberLazyGridState(),
    selectedKey: String? = null,
    header: LazyGridScope.() -> Unit = {},
    onOpen: (SoundShelf) -> Unit,
) {
    LazyVerticalGrid(
        GridCells.Adaptive(96.dp), modifier.deskScrollbar(state), state = state,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        header()
        items(shelves, key = { "shelf:${group.name}:${it.key}" }) { shelf ->
            SoundShelfTile(shelf, group, selectedKey == shelf.key) { onOpen(shelf) }
        }
    }
}

@Composable
private fun SoundShelfTile(shelf: SoundShelf, group: SoundGroup, selected: Boolean, onOpen: () -> Unit) {
    val context = LocalContext.current
    val folder = group == SoundGroup.Folders
    val cover by produceState<ImageBitmap?>(null, shelf, group, context) {
        if (!folder) value = shelf.cover(context, group)
    }
    val shape = RoundedCornerShape(5.dp)
    Column(Modifier.fillMaxWidth().clip(shape).deskPress(5.dp).clickable(onClick = onOpen)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape), Alignment.Center) {
            val image = cover
            if (image != null) {
                Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                val seed = shelf.key.hashCode()
                val (top, bottom) = TilePalettes[seed.mod(TilePalettes.size)]
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(top), Color(bottom)))), Alignment.Center) {
                    if (folder) Icon(HomeIcons.Folder, null, Modifier.size(36.dp), tint = Color.White)
                    else WaveformArt(seed, Modifier.fillMaxWidth().height(30.dp))
                }
            }
            if (selected) Box(Modifier.matchParentSize().border(2.dp, Am.Accent, shape))
        }
        Text(shelfLabel(shelf, group), Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp),
            color = if (selected) Am.Accent else Am.OnDark, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(pluralStringResource(R.plurals.sounds_count, shelf.sounds.size, shelf.sounds.size), Modifier.padding(horizontal = 2.dp),
            color = Am.OnDarkDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
