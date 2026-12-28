package app.absentmotion.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStripBlendTest {
    @Test fun overlapBlendsFromPreviousStripToCurrentStrip() {
        val line = 2
        val output = IntArray(14 * line)
        val prev = IntArray(14 * line) { 0xFFFF0000.toInt() }
        val strip = IntArray(14 * line) { 0xFF0000FF.toInt() }
        blendStripOverlap(output, prev, prevFrom = 0, strip, from = 4, top = 14, scale = 1, line = line)
        val firstPixel = output[(14 - AiNet.OVERLAP) * line]
        val midPixel = output[(14 - AiNet.OVERLAP / 2) * line]
        val lastPixel = output[13 * line]
        assertTrue("first ${firstPixel.toUInt()}", (firstPixel shr 16 and 255) > 200 && (firstPixel and 255) < 60)
        assertTrue("mid ${midPixel.toUInt()}", (midPixel shr 16 and 255) in 80..180 && (midPixel and 255) in 80..180)
        assertTrue("last ${lastPixel.toUInt()}", (lastPixel shr 16 and 255) < 60 && (lastPixel and 255) > 200)
        assertEquals(255, midPixel shr 24 and 255)
    }

    @Test fun noOverlapWhenStripsTouchWithoutContext() {
        val line = 2
        val output = IntArray(8 * line) { 0xFF112233.toInt() }
        val prev = IntArray(4 * line) { 0xFFFF0000.toInt() }
        val strip = IntArray(4 * line) { 0xFF0000FF.toInt() }
        blendStripOverlap(output, prev, prevFrom = 0, strip, from = 4, top = 4, scale = 1, line = line)
        assertEquals(0xFF112233.toInt(), output[0])
    }
}
