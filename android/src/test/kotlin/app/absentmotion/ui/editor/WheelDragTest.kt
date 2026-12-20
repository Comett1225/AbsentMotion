package app.absentmotion.ui.editor

import androidx.compose.ui.geometry.Offset
import app.absentmotion.ui.editor.panels.WheelDrag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class WheelDragTest {
    @Test fun ringDragMovesRelativelyWithResistanceAndWraps() {
        val centre = Offset(100f, 100f)
        val from = Offset(100f, 0f)
        val to = Offset(200f, 100f)
        val delta = WheelDrag.angleDelta(from, to, centre)
        assertEquals(90f * WheelDrag.RESISTANCE, delta, 0.01f)
        assertEquals(0f, WheelDrag.angleDelta(from, from, centre), 0.001f)
        assertEquals(0f, WheelDrag.angleDelta(Offset(102f, 100f), Offset(98f, 100f), centre), 0.001f)
        assertEquals(delta, WheelDrag.stepRing(0f, from, to, centre), 0.01f)
        val ccw = WheelDrag.stepRing(10f, to, from, centre)
        assertEquals((10f - 90f * WheelDrag.RESISTANCE + 360f) % 360f, ccw, 0.01f)
    }

    @Test fun ringDragCrossesNegPos180WithoutJumping() {
        val centre = Offset(0f, 0f)
        val from = Offset(-100f, -1f)
        val to = Offset(-100f, 1f)
        val delta = WheelDrag.angleDelta(from, to, centre)
        assertTrue("expected small negative delta, got $delta", delta < 0f && delta > -2f)
    }

    @Test fun discDragMovesFromCurrentKnobWithResistanceAndClampsToEdge() {
        val radius = 100f
        val start = Offset(-50f, 0f)
        val moved = WheelDrag.stepDisc(start, Offset(40f, 0f), radius)
        assertEquals(-50f + 40f * WheelDrag.RESISTANCE, moved.x, 0.001f)
        assertEquals(0f, moved.y, 0.001f)

        val clamped = WheelDrag.stepDisc(Offset(90f, 0f), Offset(200f, 0f), radius)
        assertEquals(radius, hypot(clamped.x, clamped.y), 0.001f)
        assertEquals(radius, clamped.x, 0.001f)
        assertEquals(0f, clamped.y, 0.001f)

        val back = WheelDrag.stepDisc(clamped, Offset(-20f, 0f), radius)
        assertEquals(radius - 20f * WheelDrag.RESISTANCE, back.x, 0.001f)
    }

    @Test fun polarConversionRoundTripsAndKeepsFallbackHueAtCentre() {
        val radius = 50f
        val knob = WheelDrag.polarOf(200f, 0.6f, radius)
        val (hue, amount) = WheelDrag.hueAmountOf(knob, radius, 15f)
        assertEquals(200f, hue, 0.01f)
        assertEquals(0.6f, amount, 0.001f)
        val (centerHue, centerAmount) = WheelDrag.hueAmountOf(Offset.Zero, radius, 123f)
        assertEquals(123f, centerHue, 0.001f)
        assertEquals(0f, centerAmount, 0.001f)
    }
}
