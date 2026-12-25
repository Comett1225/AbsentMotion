package app.absentmotion.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplaceBackgroundTest {
    @Test fun solidFillReplacesTransparentPixelsAndPreservesOpaque() {
        val fg = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt())
        val alpha = byteArrayOf(255.toByte(), 0)
        val out = ReplaceBackground.composite(fg, alpha, 2, 1, BackgroundFill.Solid(0xFF0000FF.toInt()))
        assertEquals(0xFFFF0000.toInt(), out[0])
        assertEquals(0xFF0000FF.toInt(), out[1])
    }

    @Test fun gradientFillInterpolatesBackground() {
        val fg = intArrayOf(0, 0, 0)
        val alpha = byteArrayOf(0, 0, 0)
        val out = ReplaceBackground.composite(
            fg, alpha, 1, 3,
            BackgroundFill.LinearGradient(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), vertical = true),
        )
        assertEquals(0, out[0] and 0xFF)
        assertEquals(128, out[1] and 0xFF)
        assertEquals(255, out[2] and 0xFF)
    }

    @Test fun imageFillScalesToForegroundSize() {
        val fg = intArrayOf(0, 0, 0, 0)
        val alpha = byteArrayOf(0, 0, 0, 0)
        val bg = intArrayOf(0xFF112233.toInt())
        val out = ReplaceBackground.composite(fg, alpha, 2, 2, BackgroundFill.ImagePixels(bg, 1, 1))
        for (px in out) assertEquals(0xFF112233.toInt(), px)
    }
}
