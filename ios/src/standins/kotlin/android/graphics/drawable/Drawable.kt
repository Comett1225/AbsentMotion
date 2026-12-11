package android.graphics.drawable

import android.graphics.Bitmap

abstract class Drawable {
    open val intrinsicWidth: Int get() = -1
    open val intrinsicHeight: Int get() = -1
    open fun setBounds(left: Int, top: Int, right: Int, bottom: Int) = Unit
    open fun draw(canvas: android.graphics.Canvas) = Unit
}

open class BitmapDrawable(resources: Any?, val bitmap: Bitmap) : Drawable() {
    override val intrinsicWidth: Int get() = bitmap.width
    override val intrinsicHeight: Int get() = bitmap.height
}

open class AnimatedImageDrawable : Drawable() {
    var repeatCount: Int = 0
    fun start() = Unit
    fun stop() = Unit
    val isRunning: Boolean get() = false

    companion object {
        const val REPEAT_INFINITE = -1
    }
}
