package app.absentmotion.ui.editor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.inCache
import app.absentmotion.editor.keepCopy
import app.absentmotion.media.mediaDeclaration
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.mediaUris
import app.absentmotion.model.replaceMedia
import app.absentmotion.platform.Context
import app.absentmotion.platform.Uri
import app.absentmotion.platform.rememberDocumentPicker
import app.absentmotion.ui.AppDialog
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun Scene.mediaName(uri: String): String = media(uri)?.let { it.filename.ifEmpty { it.title } }?.ifEmpty { null } ?: uri.substringAfterLast('/')

internal class MissingGroup(val name: String, val uris: Set<String>, val type: String, val layers: Int)

internal fun missingGroups(scene: Scene, missing: Set<String>): List<MissingGroup> =
    missing.groupBy { scene.mediaName(it).lowercase() }.values.map { uris ->
        val set = uris.toSet()
        MissingGroup(scene.mediaName(uris.min()), set, uris.firstNotNullOfOrNull { scene.media(it)?.type?.ifEmpty { null } } ?: "",
            scene.layers.count { layer -> layer.node.mediaUris().any { it in set } })
    }.filter { it.layers > 0 }.sortedBy { it.name.lowercase() }

internal fun sameNameMissing(scene: Scene, missing: Set<String>, uri: String): Set<String> {
    if (uri !in missing) return setOf(uri)
    val name = scene.mediaName(uri).lowercase()
    return missing.filterTo(HashSet()) { scene.mediaName(it).lowercase() == name }
}

internal fun Scene.replaceAllMedia(olds: Set<String>, with: MediaDeclaration): Scene = olds.fold(this) { scene, old -> scene.replaceMedia(old, with, dropMarks = true) }

internal suspend fun EditorState.replaceMissing(context: Context, olds: Set<String>, picked: MediaDeclaration) {
    val kept = keepCopy(context, picked)
    if (inCache(context, kept.uri)) return
    edit { it.replaceAllMedia(olds, kept) }
}

@Composable
internal fun MissingMediaCheck(state: EditorState) {
    val context = LocalContext.current
    val scope = LocalEditorScope.current
    var open by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<MissingGroup?>(null) }
    LaunchedEffect(state) {
        val scene = state.scene
        val gone = withContext(Dispatchers.IO) {
            scene.node.mediaUris().filterTo(HashSet()) { uri ->
                runCatching { context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.close() == null }.getOrDefault(true)
            }
        }
        state.missingMedia = gone
        val hidden = context.getSharedPreferences("missing_media_hidden", Context.MODE_PRIVATE).getStringSet(state.projectId, null).orEmpty()
        open = gone.isNotEmpty() && !hidden.containsAll(gone)
    }
    val chosen: (Uri?) -> Unit = { uri ->
        val group = picking
        picking = null
        if (uri != null && group != null) {
            if (!app.absentmotion.library.AppSettings(context).keepMediaCopies) runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            scope.launch { mediaDeclaration(context, uri)?.let { state.replaceMissing(context, group.uris, it) } }
        }
    }
    val visual = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), chosen)
    val file = rememberDocumentPicker(chosen)
    val groups = remember(state.scene, state.missingMedia) { missingGroups(state.scene, state.missingMedia) }
    LaunchedEffect(groups.isEmpty()) { if (groups.isEmpty()) open = false }
    if (!open || groups.isEmpty()) return
    AppDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.export_missing_title), color = Am.OnDark) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.editor_missing_media_list), color = Am.OnDark)
                for (group in groups) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(group.name, color = Am.OnDark, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(pluralStringResource(R.plurals.editor_missing_layers, group.layers, group.layers), color = Am.OnDarkDim, fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(10.dp))
                    DialogPill(stringResource(R.string.template_replace), primary = false, editor = true) {
                        picking = group
                        when {
                            group.type.startsWith("audio/") -> file.launch()
                            group.type.startsWith("video/") -> visual.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                            group.type.startsWith("image/") -> visual.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            else -> visual.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }
                    }
                }
            }
        },
        confirmButton = { DialogPill(stringResource(R.string.ok)) { open = false } },
        dismissButton = {
            DialogPill(stringResource(R.string.dont_show_again), primary = false, editor = true) {
                context.getSharedPreferences("missing_media_hidden", Context.MODE_PRIVATE).edit().putStringSet(state.projectId, state.missingMedia).apply()
                open = false
            }
        },
        containerColor = Am.Field,
    )
}
