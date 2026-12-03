package app.absentmotion.ui.editor

import app.absentmotion.ui.editor.panels.Sides
import app.absentmotion.ui.editor.panels.boxless
import app.absentmotion.ui.editor.panels.percentText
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
}
