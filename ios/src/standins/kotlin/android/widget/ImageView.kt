package android.widget

open class ImageView(context: android.content.Context) : android.view.View(context) {
    var scaleType: ScaleType = ScaleType.FIT_CENTER
    val drawable: android.graphics.drawable.Drawable? get() = null
    fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) = Unit
    fun setImageBitmap(bitmap: android.graphics.Bitmap?) = Unit
    enum class ScaleType { FIT_CENTER, CENTER_CROP, CENTER_INSIDE, FIT_XY, CENTER, MATRIX }
}
