package android.view

class Surface(texture: android.graphics.SurfaceTexture? = null) {
    val isValid: Boolean get() = false
    fun release() = Unit

    companion object {
        const val ROTATION_0 = 0
        const val ROTATION_90 = 1
        const val ROTATION_180 = 2
        const val ROTATION_270 = 3
    }
}

open class TextureView(context: android.content.Context) : View(context) {
    var surfaceTextureListener: SurfaceTextureListener? = null
    val surfaceTexture: android.graphics.SurfaceTexture? get() = null
    val isAvailable: Boolean get() = false
    var isOpaque: Boolean = true
    fun getBitmap(width: Int, height: Int): android.graphics.Bitmap? = null

    interface SurfaceTextureListener {
        fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int)
        fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int)
        fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean
        fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture)
    }
}
