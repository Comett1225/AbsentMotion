package app.absentmotion.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PhysicsGeometryTest {
    private fun rect(l: Double, t: Double, r: Double, b: Double) =
        listOf(PVertex(l, t), PVertex(r, t), PVertex(r, b), PVertex(l, b))

    private fun area(poly: List<PVertex>) =
        abs(poly.indices.sumOf { i -> val a = poly[i]; val b = poly[(i + 1) % poly.size]; a.x * b.y - b.x * a.y }) / 2.0

    private fun turn(a: PVertex, b: PVertex, c: PVertex) =
        (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)

    private fun PhysicsMesh.contains(x: Double, y: Double) = parts.any { poly ->
        val p = PVertex(x, y)
        poly.indices.all { i -> turn(poly[i], poly[(i + 1) % poly.size], p) >= -1e-9 }
    }

    @Test fun cutoutPreservesHoleAndRemovesInteriorArea() {
        val shape = physicsMesh(
            listOf(
                PhysicsContour(rect(-60.0, -60.0, 60.0, 60.0)),
                PhysicsContour(rect(-25.0, -25.0, 25.0, 25.0), hole = true),
            ),
            precision = 2,
        )!!
        assertEquals(11900.0, shape.parts.sumOf(::area), 0.0001)
        assertFalse(shape.contains(0.0, 0.0))
        assertTrue(shape.contains(40.0, 0.0))
    }

    @Test fun concavityAndOverlappingContoursDoNotDoubleCount() {
        val union = listOf(
            PhysicsContour(rect(0.0, 0.0, 30.0, 10.0)),
            PhysicsContour(rect(0.0, 0.0, 10.0, 30.0)),
        )
        val exact = physicsMesh(union, precision = 2)!!
        assertEquals(500.0, exact.parts.sumOf(::area), 0.001)
        assertFalse(exact.contains(18.0, 18.0))
    }

    @Test fun degenerateAndSelfIntersectingShapesHaveExplicitFallback() {
        assertNull(physicsMesh(listOf(PhysicsContour(listOf(PVertex(0.0, 0.0), PVertex(2.0, 0.0)))), precision = 2))
        val crossing = listOf(PVertex(0.0, 0.0), PVertex(20.0, 20.0), PVertex(0.0, 20.0), PVertex(20.0, 0.0))
        assertTrue(physicsMesh(listOf(PhysicsContour(crossing)), precision = 2)!!.fallback)
    }
}
