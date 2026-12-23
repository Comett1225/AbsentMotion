package app.absentmotion.audio

import android.content.Context
import android.net.Uri
import app.absentmotion.R
import app.absentmotion.model.MediaDeclaration
import java.io.File

internal interface AudioTake : AutoCloseable {
    val file: File
    val mime: String
    val peak: Float
    fun pause() {}
    fun resume() {}
    fun stop()
}

internal suspend fun AudioTake.declaration(context: Context): MediaDeclaration? {
    val media = audioDeclaration(context, Uri.fromFile(file), mime)?.takeIf { it.duration > 0 } ?: return null
    val title = context.getString(R.string.audio_record)
    return MediaDeclaration(media.node.with("filename", "$title.${file.extension}").with("title", title).with("size", file.length().toString()))
}
