package app.absentmotion.editor

import app.absentmotion.R
import app.absentmotion.library.AppSettings
import app.absentmotion.library.MediaKeeper
import app.absentmotion.library.ProjectStore
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.platform.Context
import app.absentmotion.platform.Log
import app.absentmotion.platform.Toast
import app.absentmotion.platform.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import app.absentmotion.media.VideoProxies
import kotlinx.coroutines.withContext

suspend fun EditorState.keepCopy(context: Context, media: MediaDeclaration, always: Boolean = false): MediaDeclaration =
    keepCopy(context, settings, store, projectId, media, scene, always)

fun inCache(context: Context, uri: String) = uri.startsWith("file:") && Uri.parse(uri).path?.startsWith(context.cacheDir.path + "/") == true

suspend fun keepCopy(context: Context, settings: AppSettings, store: ProjectStore, projectId: String, media: MediaDeclaration, scene: Scene?, always: Boolean = false): MediaDeclaration {
    val strict = always || inCache(context, media.uri)
    if (!strict && !settings.keepMediaCopies) return media
    val name = media.title.ifEmpty { context.getString(R.string.edit_keep_this_file) }
    if (media.size > BIG_FILE && !store.inMediaFolder(media.uri)) Toast.makeText(context, context.getString(R.string.edit_keep_copying, name), Toast.LENGTH_SHORT).show()
    val keeper = MediaKeeper(store, { uri -> context.contentResolver.openInputStream(Uri.parse(uri)) })
    return try {
        withContext(Dispatchers.IO) { keeper.keep(projectId, media, scene) { !isActive } }
    } catch (e: CancellationException) {
        throw e
    } catch (e: MediaKeeper.NoSpace) {
        Toast.makeText(context, context.getString(if (strict) R.string.edit_keep_not_added else R.string.edit_keep_no_space, name), Toast.LENGTH_LONG).show()
        media.alsoKeepingAccess(context)
    } catch (e: Exception) {
        Log.w("AMStore", "cannot keep a copy of ${media.uri}", e)
        Toast.makeText(context, context.getString(if (strict) R.string.edit_keep_not_added else R.string.edit_keep_failed, name), Toast.LENGTH_LONG).show()
        media.alsoKeepingAccess(context)
    }
}

fun EditorState.copyLater(context: Context, media: MediaDeclaration): Boolean {
    val scope = copyScope ?: return false
    if (!settings.keepMediaCopies || media.size <= BIG_FILE || inCache(context, media.uri) || store.inMediaFolder(media.uri) || !lasting(context, media.uri)) return false
    if (!copying.add(media.uri)) return true
    VideoProxies.copying(media.uri, true)
    scope.launch {
        var kept = media
        try {
            kept = keepCopy(context, settings, store, projectId, media, scene)
        } finally {
            copying -= media.uri
            VideoProxies.copying(media.uri, false)
        }
        if (kept.uri != media.uri) relinkMedia(media.uri, kept)
        else if (scene.media(media.uri) != null) VideoProxies.request(context, media.uri)
    }
    return true
}

private fun lasting(context: Context, uri: String): Boolean = uri.startsWith("file:") || uri.startsWith("content://media/") ||
    runCatching { context.contentResolver.takePersistableUriPermission(Uri.parse(uri), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess

private fun MediaDeclaration.alsoKeepingAccess(context: Context): MediaDeclaration = also {
    runCatching { context.contentResolver.takePersistableUriPermission(Uri.parse(uri), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
}

private const val BIG_FILE = 32L shl 20
