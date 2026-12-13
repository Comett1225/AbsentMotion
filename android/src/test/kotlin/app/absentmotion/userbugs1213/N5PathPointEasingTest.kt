package app.absentmotion.userbugs1213

import app.absentmotion.model.Contour
import app.absentmotion.model.Easing
import app.absentmotion.model.Knot
import app.absentmotion.model.Layer
import app.absentmotion.model.PathRef
import app.absentmotion.model.Pt
import app.absentmotion.model.XmlNode
import app.absentmotion.model.contours
import app.absentmotion.model.shapeKeys
import app.absentmotion.model.withContours
import app.absentmotion.model.withContoursAt
import app.absentmotion.model.withShapeKeyToggled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class N5PathPointEasingTest {
    private val first = listOf(Contour(listOf(Knot(Pt(0f, 0f)), Knot(Pt(100f, 0f)), Knot(Pt(50f, 100f))), closed = true))
    private val second = listOf(Contour(listOf(Knot(Pt(100f, 0f)), Knot(Pt(100f, 0f)), Knot(Pt(50f, 100f))), closed = true))
    private val third = listOf(Contour(listOf(Knot(Pt(200f, 0f)), Knot(Pt(100f, 0f)), Knot(Pt(50f, 100f))), closed = true))

    private fun animated(): Layer {
        val base = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "1000"))).withContours(first)
        return base.at(200, 30).withShapeKeyToggled()
            .at(600, 30).withContoursAt(second)
            .at(900, 30).withContoursAt(third)
    }

    @Test fun pathRefSupportsEasingReadWriteAndInterpolatesNonLinearly() {
        val layer = animated()
        assertEquals(listOf(0.2f, 0.6f, 0.9f), layer.keyframes(PathRef).map { it.t })
        assertTrue(layer.at(200, 30).onKeyframe(PathRef))
        assertFalse(layer.at(400, 30).onKeyframe(PathRef))
        assertNull(layer.at(0, 30).easing(PathRef))
        assertEquals(0.4f, layer.at(0, 30).nearestStretchMiddle(PathRef)!!, 1e-4f)
        assertEquals(Easing.Linear, layer.at(400, 30).easing(PathRef))

        val easeIn = Easing("cubicBezier", listOf(0.8f, 0f, 1f, 0.2f))
        val eased = layer.at(400, 30).withEasing(PathRef, easeIn)
        assertEquals(easeIn, eased.at(400, 30).easing(PathRef))
        assertEquals(Easing.Linear, eased.at(750, 30).easing(PathRef))

        val linearX = layer.at(400, 30).contours!!.single().knots[0].p.x
        val easedX = eased.at(400, 30).contours!!.single().knots[0].p.x
        assertEquals(50f, linearX, 0.5f)
        assertTrue("expected slow start easedX=$easedX < 35", easedX < 35f)

        val easeOut = Easing("cubicBezier", listOf(0.2f, 0.8f, 0.2f, 1f))
        val everywhere = eased.withEasingEverywhere(PathRef, easeOut)
        assertEquals(easeOut, everywhere.at(400, 30).easing(PathRef))
        assertEquals(easeOut, everywhere.at(750, 30).easing(PathRef))

        val toggledOff = everywhere.at(600, 30).withKeyframeToggled(PathRef, "")
        assertEquals(listOf(0.2f, 0.9f), toggledOff.shapeKeys.map { it.t })
    }
}
