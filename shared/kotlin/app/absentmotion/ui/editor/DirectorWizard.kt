package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.absentmotion.R

data class DirectorCutItem(val id: String, val clip: String, val startMs: Int, val endMs: Int)

@Composable
internal fun DirectorWizard(
    initialCuts: List<DirectorCutItem>,
    progress: Float,
    onBuildScene: (cuts: List<DirectorCutItem>, style: String, format: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val styles = remember { listOf("dynamic", "calm", "beat-clip") }
    val formats = remember { listOf("9:16", "16:9", "1:1") }
    var style by remember { mutableStateOf("dynamic") }
    var format by remember { mutableStateOf("9:16") }
    val cuts = remember(initialCuts) { mutableStateListOf<DirectorCutItem>().apply { addAll(initialCuts) } }

    Column(modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.director_title))
        if (progress in 0f..0.99f) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            styles.forEach { s ->
                val active = s == style
                Text(
                    s,
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) Color(0xFF4EA1FF) else Color(0x33FFFFFF))
                        .clickable { style = s }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            formats.forEach { f ->
                val active = f == format
                Text(
                    f,
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) Color(0xFF4EA1FF) else Color(0x33FFFFFF))
                        .clickable { format = f }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(cuts, key = { _, item -> item.id }) { idx, item ->
                Column(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x22FFFFFF))
                        .clickable { cuts.removeAt(idx) }
                        .padding(10.dp),
                ) {
                    Text(item.id)
                    Text("${item.startMs}–${item.endMs} ms")
                    Text(stringResource(R.string.director_remove_cut))
                }
            }
        }
        Button(onClick = { onBuildScene(cuts.toList(), style, format) }, enabled = cuts.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.director_build))
        }
    }
}
