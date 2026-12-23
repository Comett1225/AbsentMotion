package android.media

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import app.absentmotion.desk.DeskMedia
import android.content.mime
import java.io.File

open class MediaMetadataRetriever : AutoCloseable {
    private var file: File? = null
    private var stills: app.absentmotion.media.Stills? = null
    private var syncs: LongArray? = null
    private var probe: Map<String, String>? = null

    private fun metadata(): Map<String, String> = probe ?: file?.let { DeskMedia.probe(it) }.orEmpty().also { probe = it }

    private fun resetSource(next: File?) {
        stills?.close()
        stills = null
        syncs = null
        probe = null
        file = next
    }

    fun setDataSource(context: Context?, uri: Uri) = resetSource(uri.toFile())
    fun setDataSource(path: String) = resetSource(File(path))
    fun setDataSource(fd: java.io.FileDescriptor) {
        resetSource(null)
        throw java.io.IOException("File descriptors are not supported on this computer")
    }

    fun extractMetadata(key: Int): String? = metadata().let { info ->
        when (key) {
            METADATA_KEY_DURATION -> info["duration"]
            METADATA_KEY_VIDEO_WIDTH -> info["width"]
            METADATA_KEY_VIDEO_HEIGHT -> info["height"]
            METADATA_KEY_VIDEO_ROTATION -> info["rotation"] ?: "0"
            METADATA_KEY_HAS_VIDEO -> if (info["width"] != null) "yes" else null
            METADATA_KEY_HAS_AUDIO -> if (info["audio"] == "1") "yes" else null
            METADATA_KEY_MIMETYPE -> file?.name?.let { android.content.Desk.mime(it) }
            METADATA_KEY_CAPTURE_FRAMERATE, METADATA_KEY_VIDEO_FRAME_COUNT -> null
            METADATA_KEY_TITLE -> info["title"]
            METADATA_KEY_ARTIST -> info["artist"]
            METADATA_KEY_ALBUM -> info["album"]
            else -> null
        }
    }

    fun getFrameAtTime(timeUs: Long, option: Int): Bitmap? = getScaledFrameAtTime(timeUs, option, 4096, 4096)
    fun getFrameAtTime(timeUs: Long): Bitmap? = getFrameAtTime(timeUs, OPTION_CLOSEST_SYNC)
    fun getFrameAtTime(): Bitmap? = getFrameAtTime(0)
    fun getScaledFrameAtTime(timeUs: Long, option: Int, width: Int, height: Int): Bitmap? {
        val source = file ?: return null
        val targetUs = if (option == OPTION_CLOSEST) timeUs else {
            val table = syncs ?: app.absentmotion.media.syncTimestampsUs(source).also { syncs = it }
            app.absentmotion.media.syncTimeUs(table, timeUs, option)
        }
        return DeskMedia.frame(source, targetUs / 1000, maxOf(width, height))?.let { Bitmap(it) }
    }
    fun tileAt(timeUs: Long, nearUs: Long, width: Int, height: Int): Bitmap? {
        val source = file ?: return null
        val side = maxOf(width, height)
        val reader = stills?.takeIf { it.maxSide == side } ?: runCatching { app.absentmotion.media.Stills(source, side) }.getOrNull()?.also { stills?.close(); stills = it } ?: return null
        return runCatching { reader.at(timeUs / 1000, nearUs / 1000) }.getOrNull()?.let { Bitmap(it) }
    }
    val embeddedPicture: ByteArray? get() = null
    fun release() = resetSource(null)
    override fun close() = release()

    companion object {
        const val OPTION_PREVIOUS_SYNC = 0; const val OPTION_NEXT_SYNC = 1; const val OPTION_CLOSEST_SYNC = 2; const val OPTION_CLOSEST = 3
        const val METADATA_KEY_ALBUM = 1; const val METADATA_KEY_ARTIST = 2; const val METADATA_KEY_TITLE = 7; const val METADATA_KEY_MIMETYPE = 12
        const val METADATA_KEY_DURATION = 9; const val METADATA_KEY_HAS_AUDIO = 16; const val METADATA_KEY_HAS_VIDEO = 17
        const val METADATA_KEY_VIDEO_WIDTH = 18; const val METADATA_KEY_VIDEO_HEIGHT = 19; const val METADATA_KEY_VIDEO_ROTATION = 24
        const val METADATA_KEY_CAPTURE_FRAMERATE = 25; const val METADATA_KEY_VIDEO_FRAME_COUNT = 32
    }
}
