package app.absentmotion.engine

data class RenderedView(val serial: Long, val timeMs: Int)

data class SnapGuide(val vertical: Boolean, val at: Float, val wide: Boolean)

data class PreviewView(
    val timeMs: Int, val scale: Float, val dx: Float, val dy: Float, val selectedId: Long = 0, val handles: Int = 8,
    val pixels: Boolean = false, val divisor: Int = 1, val gridSpacing: Float = 0f, val solo: Int = 0,
    val soloIds: List<Long> = emptyList(), val camera: Boolean = true, val guides: List<SnapGuide> = emptyList(),
    val refPx: Float = 0f, val accurateBlur: Boolean = false, val surfaceWidth: Int = 0,
    val space3d: Boolean = false, val spaceYaw: Float = 32f, val spacePitch: Float = 22f,
    val spaceDistance: Float = 1.6f, val spacePanX: Float = 0f, val spacePanY: Float = 0f, val spacePanZ: Float = 0f,
)

internal fun previewScaleFix(surfaceWidth: Int, divisor: Int, targetWidth: Int): Float {
    if (surfaceWidth <= 0 || targetWidth <= 0) return 1f
    val expected = (surfaceWidth / divisor.coerceAtLeast(1)).coerceAtLeast(1)
    return if (kotlin.math.abs(targetWidth - expected) > 1) targetWidth.toFloat() / expected else 1f
}

