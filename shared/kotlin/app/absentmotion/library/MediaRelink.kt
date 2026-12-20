package app.absentmotion.library

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.replaceMedia
import app.absentmotion.model.withLegacyExifOrientation
import app.absentmotion.media.exifTag

object MediaRelink {
    private val videoExtensions = setOf("mp4", "mov", "m4v", "webm", "mkv", "avi", "wmv", "asf", "3gp", "3g2", "mts", "m2ts")
    private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "svg")
    private val audioExtensions = setOf("mp3", "wav", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wma", "aif", "aiff", "aifc", "caf", "amr", "mka", "weba")

    fun opens(context: Context, uri: String) =
        runCatching { context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.use { true } }.getOrNull() == true

    internal fun lookupName(media: MediaDeclaration): String =
        media.filename.ifEmpty { media.title }.substringAfterLast('/').substringAfterLast('\\')

    internal fun lookupKind(media: MediaDeclaration): String? = when {
        media.type.startsWith("video") -> "video"
        media.type.startsWith("image") -> "image"
        media.type.startsWith("audio") -> "audio"
        else -> when (lookupName(media).substringAfterLast('.', "").lowercase()) {
            in videoExtensions -> "video"
            in imageExtensions -> "image"
            in audioExtensions -> "audio"
            else -> null
        }
    }

    internal fun canAutoFind(media: MediaDeclaration): Boolean =
        lookupName(media).isNotEmpty() && media.size > 0 && lookupKind(media) != null

    fun find(context: Context, media: MediaDeclaration): String? {
        val name = lookupName(media)
        if (name.isEmpty() || media.size <= 0) return null
        val collection = when (lookupKind(media)) {
            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> return null
        }
        return runCatching {
            context.contentResolver.query(
                collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.SIZE} = ?",
                arrayOf(name, media.size.toString()), null,
            )?.use { c -> pick(media, generateSequence { if (c.moveToNext()) c.getLong(0) else null }) }
                ?.let { android.content.ContentUris.withAppendedId(collection, it).toString() }
        }.getOrNull()
    }

    internal fun pick(media: MediaDeclaration, candidates: Sequence<Long>): Long? =
        if (lookupName(media).isEmpty() || media.size <= 0) null else candidates.take(2).toList().singleOrNull()

    fun relink(context: Context, scene: Scene): Scene = scene.media.fold(scene) { s, m ->
        val uri = if (opens(context, m.uri)) m.uri else find(context, m)
        if (uri == null) s else {
            val linked = if (uri == m.uri && !s.isMissing(uri)) s else s.replaceMedia(m.uri, MediaDeclaration(m.node.with("uri", uri).with("missing", null)))
            if ((m.type.startsWith("image/") || lookupKind(m) == "image") && m.orientation == 0) linked.withLegacyExifOrientation(uri, exifTag(context.contentResolver, Uri.parse(uri))) else linked
        }
    }
}
