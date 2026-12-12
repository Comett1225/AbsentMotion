package app.absentmotion.ui.editor.effects

import android.content.Context
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.absentmotion.effects.MediaLook
import app.absentmotion.effects.mediaLook
import app.absentmotion.effects.screenFromName
import app.absentmotion.library.openableUri
import app.absentmotion.media.decodePicture
import app.absentmotion.model.MediaFill
import app.absentmotion.ui.editor.videoFrameSample
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private val looks = ConcurrentHashMap<String, MediaLook>()

internal fun knownLook(media: MediaFill): MediaLook? = looks[lookKey(media)]

internal suspend fun mediaLookOf(context: Context, media: MediaFill): MediaLook {
    looks[lookKey(media)]?.let { return it }
    val image = try {
        if (media.video) videoFrameSample(context, media.uri, media.inTime * 1000L + 300_000L)
        else withContext(Dispatchers.IO) { smallPicture(context, media.uri) }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    val seen = image?.let { val pixels = IntArray(it.width * it.height); it.readPixels(pixels); mediaLook(pixels, it.width, it.height) } ?: MediaLook()
    val look = if (seen.screen == null) seen.copy(screen = screenFromName(media.uri)) else seen
    if (looks.size > 256) looks.clear()
    looks[lookKey(media)] = look
    return look
}

private fun lookKey(media: MediaFill) = "${media.uri}#${media.inTime}"

private fun smallPicture(context: Context, uri: String): ImageBitmap? =
    decodePicture(context.contentResolver, Uri.parse(openableUri(uri)), 160)?.asImageBitmap()
