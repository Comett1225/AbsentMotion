package app.absentmotion.physics

import org.dyn4j.dynamics.Body
import org.dyn4j.geometry.Geometry
import org.dyn4j.geometry.MassType
import org.dyn4j.geometry.Vector2
import org.dyn4j.geometry.decompose.Bayazit
import org.dyn4j.world.World
import org.junit.Assert.*
import org.junit.Test

class PhysicsLibraryCompatibilityTest {
    @Test fun sensorReportsARealOverlapWithoutStoppingTheFallingBody() {
        val world = World<Body>().apply { setGravity(0.0, 9.81) }
        val sensor = Body().apply {
            addFixture(Geometry.createRectangle(3.0, 0.3)).isSensor = true
            setMass(MassType.INFINITE)
            translate(0.0, 1.0)
        }
        val ball = Body().apply {
            addFixture(Geometry.createCircle(0.15))
            setMass(MassType.NORMAL)
        }
        world.addBody(sensor)
        world.addBody(ball)
        var detected = false
        repeat(90) {
            world.updatev(1.0 / 60)
            detected = detected || sensor in world.getInContactBodies(ball, true)
        }
        assertTrue(detected)
        assertTrue(ball.transform.translationY > 2.0)
    }

    @Test fun concaveContourDecomposesIntoNonOverlappingConvexArea() {
        val pieces = Bayazit().decompose(Vector2(0.0, 0.0), Vector2(3.0, 0.0), Vector2(3.0, 1.0),
            Vector2(1.0, 1.0), Vector2(1.0, 3.0), Vector2(0.0, 3.0))
        assertTrue(pieces.size > 1)
        assertEquals(5.0, pieces.sumOf { it.area }, 1e-9)
    }
}
