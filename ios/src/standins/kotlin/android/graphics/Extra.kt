package android.graphics

import android.content.Context

data class PointF(@JvmField var x: Float = 0f, @JvmField var y: Float = 0f)
data class Point(@JvmField var x: Int = 0, @JvmField var y: Int = 0)

object ImageFormat {
    const val UNKNOWN = 0
    const val PRIVATE = 0x22
    const val YUV_420_888 = 0x23
    const val JPEG = 0x100
}

object PixelFormat {
    const val RGBA_8888 = 1
    const val TRANSLUCENT = -3
    const val OPAQUE = -1
}

class SurfaceTexture(texName: Int) {
    constructor(singleBufferMode: Boolean) : this(0)
    fun interface OnFrameAvailableListener { fun onFrameAvailable(texture: SurfaceTexture) }
    fun setOnFrameAvailableListener(listener: OnFrameAvailableListener?) = Unit
    fun setOnFrameAvailableListener(listener: OnFrameAvailableListener?, handler: android.os.Handler?) = Unit
    fun setDefaultBufferSize(width: Int, height: Int) = Unit
    fun updateTexImage(): Unit = throw UnsupportedOperationException("SurfaceTexture is not available on iOS")
    fun getTransformMatrix(m: FloatArray) = Unit
    val timestamp: Long get() = 0
    fun release() = Unit
    fun detachFromGLContext() = Unit
    fun attachToGLContext(texName: Int) = Unit
}

object ImageDecoder {
    class Source internal constructor(internal val read: () -> ByteArray?)
    class ImageInfo internal constructor(val size: android.util.Size, val mimeType: String)
    fun interface OnHeaderDecodedListener { fun onHeaderDecoded(decoder: Decoder, info: ImageInfo, source: Source) }
    class Decoder internal constructor() {
        var allocator: Int = 0
        var isMutableRequired: Boolean = false
        fun setTargetSize(width: Int, height: Int) = Unit
        fun setTargetSampleSize(sample: Int) = Unit
    }
    const val ALLOCATOR_SOFTWARE = 1
    fun createSource(file: java.io.File): Source = Source { runCatching { file.readBytes() }.getOrNull() }
    fun createSource(bytes: ByteArray): Source = Source { bytes }
    fun createSource(resolver: android.content.ContentResolver, uri: android.net.Uri): Source = Source { resolver.openInputStream(uri)?.use { it.readBytes() } }
    fun createSource(buffer: java.nio.ByteBuffer): Source = Source { ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) } }
    fun decodeBitmap(source: Source): Bitmap = decodeBitmap(source, null)
    fun decodeBitmap(source: Source, listener: OnHeaderDecodedListener?): Bitmap =
        source.read()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: throw java.io.IOException("Cannot decode image")
    fun decodeDrawable(source: Source): android.graphics.drawable.Drawable = android.graphics.drawable.BitmapDrawable(null, decodeBitmap(source))
    fun decodeDrawable(source: Source, listener: OnHeaderDecodedListener?): android.graphics.drawable.Drawable = decodeDrawable(source)
}
