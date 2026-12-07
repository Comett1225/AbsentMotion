package app.absentmotion.ui.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import app.absentmotion.engine.NativeEngine
import app.absentmotion.model.Easing
import app.absentmotion.model.handles
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt

private fun svg(data: String): Path = PathParser().parsePathString(data).toPath()

private const val REVERSE_ARROWS = "M16 3L20 7L16 11M20 7L4 7M8 21L4 17L8 13M4 17L20 17"
private const val CHEVRON_LEFT = "M15 18L9 12L15 6"
private const val CHEVRON_RIGHT = "M9 18L15 12L9 6"

private val REVERSE_ARROWS_PATH = svg(REVERSE_ARROWS)
private val CHEVRON_LEFT_PATH = svg(CHEVRON_LEFT)
private val CHEVRON_RIGHT_PATH = svg(CHEVRON_RIGHT)

@Composable
internal fun ReverseIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(85.px, 70.px)) {
        val k = size.height / 24f
        withTransform({ translate((size.width - size.height) / 2f, 0f); scale(k, k, Offset.Zero) }) {
            drawPath(REVERSE_ARROWS_PATH, tint, style = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
internal fun ChevronIcon(next: Boolean, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(70.px)) {
        val k = size.width / 24f
        scale(k, k, Offset.Zero) {
            drawPath(if (next) CHEVRON_RIGHT_PATH else CHEVRON_LEFT_PATH, tint, style = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
internal fun CurveThumb(easing: Easing, tint: Color, modifier: Modifier = Modifier) {
    val thumb = remember(easing) {
        val bounce = if (easing.type == "bounce") NativeEngine.ease(easing.toString(), FloatArray(60) { it / 59f }) else null
        thumbGeometry(easing, bounce)
    }
    Canvas(modifier.size(68.px)) {
        val k = size.width / 68f
        scale(k, k, Offset.Zero) { drawThumb(tint, thumb) }
    }
}

private fun tx(u: Float) = 3f + 61f * u
private fun ty(v: Float) = 64f - 60f * v

private class ThumbSegment(val u0: Float, val u1: Float, val v0: Float, val v1: Float)

private class ThumbGeometry(
    val curves: List<Path> = emptyList(),
    val details: List<Path> = emptyList(),
    val segments: List<ThumbSegment> = emptyList(),
    val dots: List<Offset> = emptyList(),
)

private fun thumbPolyline(f: (Float) -> Float, count: Int = 48, scaleY: Float = 1f): Path {
    val path = Path()
    for (i in 0 until count) {
        val u = i / (count - 1f)
        val x = tx(u)
        val y = ty((f(u) * scaleY).coerceIn(0f, 1f))
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    return path
}

private fun thumbSegment(u0: Float, u1: Float, v0: Float, v1: Float = v0) = ThumbSegment(u0, u1, v0, v1)
private fun thumbDot(u: Float, v: Float) = Offset(tx(u), ty(v))

private fun thumbGeometry(easing: Easing, bounce: FloatArray?): ThumbGeometry = when (easing.type) {
    "cubicBezier" -> if (easing.p.size >= 4) {
        val p = easing.p
        ThumbGeometry(
            curves = listOf(
                Path().apply {
                    moveTo(tx(0f), ty(0f))
                    cubicTo(tx(p[0]), ty(p[1]), tx(p[2]), ty(p[3]), tx(1f), ty(1f))
                },
            ),
            segments = listOf(thumbSegment(0f, p[0], 0f, p[1]), thumbSegment(1f, p[2], 1f, p[3])),
            dots = listOf(thumbDot(p[0], p[1]), thumbDot(p[2], p[3])),
        )
    } else ThumbGeometry()
    "bounce" -> if (bounce != null) {
        val handle = easing.handles().firstOrNull()
        ThumbGeometry(
            curves = listOf(thumbPolyline({ bounce[(it * (bounce.size - 1)).roundToInt()] }, bounce.size)),
            dots = if (handle != null) listOf(thumbDot(handle.x, handle.y)) else emptyList(),
        )
    } else ThumbGeometry()
    "elastic" -> ThumbGeometry(
        curves = listOf(thumbPolyline({ 1f - exp(-5f * it) * cos(2f * PI.toFloat() * 1.7f * it) }, 60, 0.8f)),
        dots = listOf(thumbDot(0.15f, 0.8f)),
    )
    "cyclic" -> ThumbGeometry(
        curves = listOf(thumbPolyline({ 0.5f + 0.42f * cos(2f * PI.toFloat() * 1.25f * it) }, 60)),
        dots = listOf(thumbDot(0f, 0.92f)),
    )
    "random" -> {
        val noise = floatArrayOf(0f, 1f, -1f, 1f, -0.6f, 1f, -1f, 0.8f, -1f, 1f, -0.8f, 1f, -1f, 0.7f, -0.5f, 0f)
        ThumbGeometry(
            curves = listOf(thumbPolyline({ 0.1f + 0.8f * it + 0.12f * noise[(it * 15f + 0.5f).toInt()] }, 16)),
            dots = listOf(thumbDot(0.2f, 0.27f)),
        )
    }
    "step" -> ThumbGeometry(
        segments = listOf(
            thumbSegment(0f, 0.37f, 0f),
            thumbSegment(0.18f, 0.49f, 0.27f),
            thumbSegment(0.35f, 0.66f, 0.5f),
            thumbSegment(0.53f, 0.83f, 0.73f),
            thumbSegment(0.69f, 1f, 1f),
        ),
        dots = listOf(thumbDot(0.37f, 0f)),
    )
    else -> ThumbGeometry(
        details = listOf(0f to 0.3f, 0.3f to 0.6f, 0.55f to 0.9f).map { (u0, v) ->
            Path().apply {
                moveTo(tx(u0), ty(v))
                for (i in 1..6) lineTo(tx(u0 + 0.07f * i), ty(v + if (i % 2 == 1) 0.07f else -0.04f))
            }
        },
        segments = listOf(thumbSegment(0f, 0.45f, 0f)),
        dots = listOf(thumbDot(0.45f, 0f)),
    )
}

private fun DrawScope.drawThumb(tint: Color, thumb: ThumbGeometry) {
    val line = if (tint == Color.White) tint.copy(alpha = 0.83f) else tint
    drawRoundRect(tint.copy(alpha = 0.16f), Offset(3f, 4f), Size(61f, 60f), CornerRadius(8f))
    drawRoundRect(tint.copy(alpha = 0.4f), Offset(3f, 4f), Size(61f, 60f), CornerRadius(8f), style = Stroke(3f))
    val curve = Stroke(3.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    for (path in thumb.curves) drawPath(path, line, style = curve)
    for (s in thumb.segments) drawLine(tint, Offset(tx(s.u0), ty(s.v0)), Offset(tx(s.u1), ty(s.v1)), 4.4f, StrokeCap.Round)
    for (dot in thumb.dots) drawCircle(tint, 5.5f, dot)
    if (thumb.details.isNotEmpty()) {
        val detail = Stroke(3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        for (path in thumb.details) drawPath(path, line, style = detail)
    }
}
