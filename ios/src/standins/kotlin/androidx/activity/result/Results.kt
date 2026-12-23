package androidx.activity.result

import androidx.activity.result.contract.ActivityResultContracts

class PickVisualMediaRequest(val mediaType: ActivityResultContracts.PickVisualMedia.VisualMediaType = ActivityResultContracts.PickVisualMedia.ImageAndVideo, val maxItems: Int? = null)

fun PickVisualMediaRequest(mediaType: ActivityResultContracts.PickVisualMedia.VisualMediaType, maxItems: Int): PickVisualMediaRequest = PickVisualMediaRequest(mediaType, maxItems as Int?)

open class ActivityResultLauncher<I>(private val run: (I) -> Unit) {
    fun launch(input: I) = run(input)
    fun unregister() {}
}
