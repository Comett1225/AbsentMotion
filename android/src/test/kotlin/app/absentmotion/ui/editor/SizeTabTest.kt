package app.absentmotion.ui.editor

import app.absentmotion.ui.editor.panels.Sides
import app.absentmotion.ui.editor.panels.boxless
import app.absentmotion.ui.editor.panels.measureLayerBox
import app.absentmotion.ui.editor.panels.percentText
import app.absentmotion.ui.editor.panels.resolveLayerSize
import app.absentmotion.ui.editor.panels.sidesOf
import app.absentmotion.ui.editor.panels.typedScale
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SizeTabTest {
    @Test fun theSizeIsTheLayersOwnSidesWhateverItsTurn() {
        val flat = sidesOf(floatArrayOf(0f, 0f, 200f, 0f, 200f, 100f, 0f, 100f))
        assertEquals(200f, flat.x, 1e-3f)
        assertEquals(100f, flat.y, 1e-3f)
        assertFalse(flat.upright)
        val quarter = sidesOf(floatArrayOf(0f, 0f, 0f, 200f, -100f, 200f, -100f, 0f))
        assertEquals(200f, quarter.x, 1e-3f)
        assertEquals(100f, quarter.y, 1e-3f)
        assertTrue(quarter.upright)
        val r = 50f * Math.sqrt(2.0).toFloat()
        val diamond = sidesOf(floatArrayOf(0f, 0f, r, r, 0f, 2 * r, -r, r))
        assertEquals(100f, diamond.x, 1e-3f)
        assertEquals(100f, diamond.y, 1e-3f)
        assertFalse(diamond.upright)
        val c = Math.cos(Math.PI / 4).toFloat()
        val s = Math.sin(Math.PI / 4).toFloat()
        val turned = sidesOf(floatArrayOf(0f, 0f, 200 * c, 200 * s, 200 * c - 100 * s, 200 * s + 100 * c, -100 * s, 100 * c))
        assertEquals(200f, turned.x, 1e-3f)
        assertEquals(100f, turned.y, 1e-3f)
        assertFalse(turned.upright)
    }

    @Test fun aNullOrALayerWithAnEmptyBoxIsSizedInPercent() {
        assertTrue(boxless("nullobj", Sides(216f, 216f, false)))
        assertTrue(boxless("nullobj", null))
        assertTrue(boxless("text", Sides(0f, 0f, false)))
        assertFalse(boxless("shape", Sides(200f, 0f, false)))
        assertFalse(boxless("shape", null))
        assertEquals("150.0%", percentText(1.5f))
        assertEquals("-100.0%", percentText(-1f))
        assertEquals("0.0%", percentText(-0f))
    }

    @Test fun aTypedPercentSetsThatAxisAndKeepsProportionsWhenLinked() {
        assertArrayEquals(floatArrayOf(2f, 1f), typedScale(floatArrayOf(1f, 0.5f), true, 2f, true), 1e-6f)
        assertArrayEquals(floatArrayOf(2f, 0.5f), typedScale(floatArrayOf(1f, 0.5f), true, 2f, false), 1e-6f)
        assertArrayEquals(floatArrayOf(0.5f, 0.25f), typedScale(floatArrayOf(1f, 0.5f), false, 0.25f, true), 1e-6f)
        assertArrayEquals(floatArrayOf(0.3f, 0.3f), typedScale(floatArrayOf(0f, 0f), false, 0.3f, true), 1e-6f)
        assertArrayEquals(floatArrayOf(-1.5f, 1.5f), typedScale(floatArrayOf(-1f, 1f), true, -1.5f, true), 1e-6f)
    }

    @Test fun jumpingBetweenKeyframeScalesMatchesTheSampledBox() {
        val endQuad = floatArrayOf(0f, 0f, 640f, 0f, 640f, 360f, 0f, 360f)
        val stale = measureLayerBox(endQuad, floatArrayOf(3f, 3f))
        val mismatched = resolveLayerSize(stale, floatArrayOf(1f, 1f))
        assertEquals(640f / 3f, mismatched.first, 1e-2f)
        assertEquals(360f / 3f, mismatched.second, 1e-2f)
        val sampled = measureLayerBox(endQuad, floatArrayOf(1f, 1f))
        val matched = resolveLayerSize(sampled, floatArrayOf(1f, 1f))
        assertEquals(640f, matched.first, 1e-2f)
        assertEquals(360f, matched.second, 1e-2f)
        val upright = measureLayerBox(floatArrayOf(0f, 0f, 0f, 640f, -360f, 640f, -360f, 0f), floatArrayOf(2f, 2f))
        val uprightSize = resolveLayerSize(upright, floatArrayOf(2f, 2f))
        assertEquals(360f, uprightSize.first, 1e-2f)
        assertEquals(640f, uprightSize.second, 1e-2f)
        val zero = measureLayerBox(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), floatArrayOf(0f, 0f))
        val zeroSize = resolveLayerSize(zero, floatArrayOf(1f, 1f))
        assertEquals(0f, zeroSize.first, 1e-3f)
        assertEquals(0f, zeroSize.second, 1e-3f)
    }
}
