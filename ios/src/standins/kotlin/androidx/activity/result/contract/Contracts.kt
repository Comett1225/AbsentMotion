package androidx.activity.result.contract

import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import app.absentmotion.ios.IosPick

abstract class ActivityResultContract<I, O> {
    abstract fun launch(input: I, done: (O) -> Unit)
}

private fun kindOf(request: PickVisualMediaRequest): Int = when (request.mediaType) {
    ActivityResultContracts.PickVisualMedia.VideoOnly -> 1
    ActivityResultContracts.PickVisualMedia.ImageOnly -> 2
    else -> 0
}

object ActivityResultContracts {
    class OpenDocument : ActivityResultContract<Array<String>, Uri?>() {
        override fun launch(input: Array<String>, done: (Uri?) -> Unit) = IosPick.files(input.toList(), false) { done(it.firstOrNull()) }
    }
    class OpenMultipleDocuments : ActivityResultContract<Array<String>, List<Uri>>() {
        override fun launch(input: Array<String>, done: (List<Uri>) -> Unit) = IosPick.files(input.toList(), true, done)
    }
    class GetContent : ActivityResultContract<String, Uri?>() {
        override fun launch(input: String, done: (Uri?) -> Unit) = IosPick.files(listOf(input), false) { done(it.firstOrNull()) }
    }
    class CreateDocument(private val mime: String = "*/*") : ActivityResultContract<String, Uri?>() {
        override fun launch(input: String, done: (Uri?) -> Unit) = done(Uri.fromFile(java.io.File(app.absentmotion.ios.IosOs.exports, java.io.File(input).name)))
    }
    class PickVisualMedia : ActivityResultContract<PickVisualMediaRequest, Uri?>() {
        override fun launch(input: PickVisualMediaRequest, done: (Uri?) -> Unit) = IosPick.media(kindOf(input), false) { done(it.firstOrNull()) }
        interface VisualMediaType
        object ImageAndVideo : VisualMediaType
        object ImageOnly : VisualMediaType
        object VideoOnly : VisualMediaType
        class SingleMimeType(val mimeType: String) : VisualMediaType
    }
    class PickMultipleVisualMedia(val max: Int = 100) : ActivityResultContract<PickVisualMediaRequest, List<Uri>>() {
        override fun launch(input: PickVisualMediaRequest, done: (List<Uri>) -> Unit) = IosPick.media(kindOf(input), true, done)
    }
    class RequestPermission : ActivityResultContract<String, Boolean>() {
        override fun launch(input: String, done: (Boolean) -> Unit) = app.absentmotion.ios.IosGalleryAccess.ask(arrayOf(input)) { done(it[input] == true) }
    }
    class RequestMultiplePermissions : ActivityResultContract<Array<String>, Map<String, Boolean>>() {
        override fun launch(input: Array<String>, done: (Map<String, Boolean>) -> Unit) = app.absentmotion.ios.IosGalleryAccess.ask(input, done)
    }
    class StartActivityForResult : ActivityResultContract<android.content.Intent, Any?>() {
        override fun launch(input: android.content.Intent, done: (Any?) -> Unit) = done(null)
    }
}
