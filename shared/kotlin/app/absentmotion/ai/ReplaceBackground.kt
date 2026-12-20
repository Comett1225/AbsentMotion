package app.absentmotion.ai

sealed class BackgroundFill {
    data class Solid(val argb: Int) : BackgroundFill()
    data class LinearGradient(val startArgb: Int, val endArgb: Int, val vertical: Boolean = true) : BackgroundFill()
    data class ImagePixels(val argb: IntArray, val width: Int, val height: Int) : BackgroundFill()
}

object ReplaceBackground {
    fun composite(foreground: IntArray, alpha: ByteArray, width: Int, height: Int, fill: BackgroundFill): IntArray {
        val count = width * height
        require(foreground.size >= count && alpha.size >= count) { "buffer smaller than dimensions" }
        val out = IntArray(count)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val i = row + x
                val bg = sampleFill(fill, x, y, width, height)
                out[i] = blendOver(foreground[i], alpha[i].toInt() and 0xFF, bg)
            }
        }
        return out
    }

    private fun sampleFill(fill: BackgroundFill, x: Int, y: Int, width: Int, height: Int): Int = when (fill) {
        is BackgroundFill.Solid -> fill.argb
        is BackgroundFill.LinearGradient -> {
            val t = if (fill.vertical) {
                if (height <= 1) 0f else y.toFloat() / (height - 1)
            } else {
                if (width <= 1) 0f else x.toFloat() / (width - 1)
            }
            lerpColor(fill.startArgb, fill.endArgb, t)
        }
        is BackgroundFill.ImagePixels -> {
            val sx = (x * fill.width / width.coerceAtLeast(1)).coerceIn(0, fill.width - 1)
            val sy = (y * fill.height / height.coerceAtLeast(1)).coerceIn(0, fill.height - 1)
            fill.argb[sy * fill.width + sx]
        }
    }

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(shift: Int): Int {
            val c0 = (a ushr shift) and 0xFF
            val c1 = (b ushr shift) and 0xFF
            return (c0 + (c1 - c0) * k + 0.5f).toInt().coerceIn(0, 255)
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun blendOver(fg: Int, alpha: Int, bg: Int): Int {
        if (alpha >= 255) return (0xFF shl 24) or (fg and 0x00FFFFFF)
        if (alpha <= 0) return bg
        val inv = 255 - alpha
        val r = (((fg ushr 16) and 0xFF) * alpha + ((bg ushr 16) and 0xFF) * inv + 127) / 255
        val g = (((fg ushr 8) and 0xFF) * alpha + ((bg ushr 8) and 0xFF) * inv + 127) / 255
        val b = ((fg and 0xFF) * alpha + (bg and 0xFF) * inv + 127) / 255
        val a = (alpha + (((bg ushr 24) and 0xFF) * inv + 127) / 255).coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
