package app.absentmotion.ui.editor

import app.absentmotion.model.PropRef
import app.absentmotion.ui.editor.panels.MovePadAxisGuide
import app.absentmotion.ui.editor.panels.MovePadGroup
import app.absentmotion.ui.editor.panels.MovePadState
import app.absentmotion.ui.editor.panels.TURN_PER_DP
import app.absentmotion.ui.editor.panels.Turn
import app.absentmotion.ui.editor.panels.movePadAxisGuide
import app.absentmotion.ui.editor.panels.movePadKeyTarget
import app.absentmotion.ui.editor.panels.movePadRotationDelta
import app.absentmotion.ui.editor.panels.toggleMovePadAxis
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MovePadAxesTest {
    @Test fun initialStateDefaultsToPositionXY() {
        val state = MovePadState()
        assertEquals(MovePadGroup.Position, state.group)
        assertTrue(state.x)
        assertTrue(state.y)
        assertFalse(state.z)
    }

    @Test fun tappingXYInSameGroupIsolatesAndReEnablesWithoutEverBeingEmpty() {
        val initial = MovePadState()
        val onlyY = toggleMovePadAxis(initial, MovePadGroup.Position, 0)
        assertEquals(MovePadState(MovePadGroup.Position, false, true, false), onlyY)

        val stillY = toggleMovePadAxis(onlyY, MovePadGroup.Position, 1)
        assertEquals(onlyY, stillY)

        val backToXY = toggleMovePadAxis(onlyY, MovePadGroup.Position, 0)
        assertEquals(MovePadState(MovePadGroup.Position, true, true, false), backToXY)

        val onlyX = toggleMovePadAxis(backToXY, MovePadGroup.Position, 1)
        assertEquals(MovePadState(MovePadGroup.Position, true, false, false), onlyX)
    }

    @Test fun tappingZSelectsZExclusivelyAndTappingXFromZIsolatesX() {
        val zOnly = toggleMovePadAxis(MovePadState(), MovePadGroup.Position, 2)
        assertEquals(MovePadState(MovePadGroup.Position, false, false, true), zOnly)

        val stillZ = toggleMovePadAxis(zOnly, MovePadGroup.Position, 2)
        assertEquals(zOnly, stillZ)

        val xFromZ = toggleMovePadAxis(zOnly, MovePadGroup.Position, 0)
        assertEquals(MovePadState(MovePadGroup.Position, true, false, false), xFromZ)
    }

    @Test fun crossingGroupsIsolatesOnlyTheTappedAxis() {
        val rotX = toggleMovePadAxis(MovePadState(), MovePadGroup.Rotation, 0)
        assertEquals(MovePadState(MovePadGroup.Rotation, true, false, false), rotX)

        val rotXY = toggleMovePadAxis(rotX, MovePadGroup.Rotation, 1)
        assertEquals(MovePadState(MovePadGroup.Rotation, true, true, false), rotXY)

        val rotZ = toggleMovePadAxis(rotXY, MovePadGroup.Rotation, 2)
        assertEquals(MovePadState(MovePadGroup.Rotation, false, false, true), rotZ)

        val posY = toggleMovePadAxis(rotZ, MovePadGroup.Position, 1)
        assertEquals(MovePadState(MovePadGroup.Position, false, true, false), posY)
    }

    @Test fun movePadRotationDeltaMapsAxesAndRespectsCanTilt() {
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), movePadRotationDelta(MovePadState(), 12f, -8f), 1e-5f)

        val rotX = MovePadState(MovePadGroup.Rotation, true, false, false)
        assertArrayEquals(floatArrayOf(10f * TURN_PER_DP, 0f, 0f), movePadRotationDelta(rotX, 6f, -10f), 1e-5f)

        val rotY = MovePadState(MovePadGroup.Rotation, false, true, false)
        assertArrayEquals(floatArrayOf(0f, 8f * TURN_PER_DP, 0f), movePadRotationDelta(rotY, 8f, -10f), 1e-5f)

        val rotXY = MovePadState(MovePadGroup.Rotation, true, true, false)
        assertArrayEquals(floatArrayOf(-4f * TURN_PER_DP, 6f * TURN_PER_DP, 0f), movePadRotationDelta(rotXY, 6f, 4f), 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), movePadRotationDelta(rotXY, 6f, 4f, canTilt = false), 1e-5f)

        val rotZ = MovePadState(MovePadGroup.Rotation, false, false, true)
        assertArrayEquals(floatArrayOf(0f, 0f, -12f * TURN_PER_DP), movePadRotationDelta(rotZ, -12f, 9f, canTilt = false), 1e-5f)
    }

    @Test fun movePadAxisGuideMatchesActiveDragDirection() {
        assertEquals(MovePadAxisGuide.None, movePadAxisGuide(MovePadState()))
        assertEquals(MovePadAxisGuide.Horizontal, movePadAxisGuide(MovePadState(MovePadGroup.Position, true, false, false)))
        assertEquals(MovePadAxisGuide.Vertical, movePadAxisGuide(MovePadState(MovePadGroup.Position, false, true, false)))
        assertEquals(MovePadAxisGuide.Vertical, movePadAxisGuide(MovePadState(MovePadGroup.Position, false, false, true)))
        assertEquals(MovePadAxisGuide.Vertical, movePadAxisGuide(MovePadState(MovePadGroup.Rotation, true, false, false)))
        assertEquals(MovePadAxisGuide.Horizontal, movePadAxisGuide(MovePadState(MovePadGroup.Rotation, false, true, false)))
        assertEquals(MovePadAxisGuide.Horizontal, movePadAxisGuide(MovePadState(MovePadGroup.Rotation, false, false, true)))
        assertEquals(MovePadAxisGuide.None, movePadAxisGuide(MovePadState(MovePadGroup.Rotation, true, true, false)))
    }

    @Test fun movePadKeyTargetSeparatesLocationTiltAndRotation() {
        val turn = Turn()
        val locRef = movePadKeyTarget(MovePadState(MovePadGroup.Position, true, true, false), turn).ref
        val locZRef = movePadKeyTarget(MovePadState(MovePadGroup.Position, false, false, true), turn).ref
        val tiltXRef = movePadKeyTarget(MovePadState(MovePadGroup.Rotation, true, false, false), turn).ref
        val tiltYRef = movePadKeyTarget(MovePadState(MovePadGroup.Rotation, false, true, false), turn).ref
        val tiltXYRef = movePadKeyTarget(MovePadState(MovePadGroup.Rotation, true, true, false), turn).ref
        val rotZRef = movePadKeyTarget(MovePadState(MovePadGroup.Rotation, false, false, true), turn).ref

        assertEquals(PropRef.Location, locRef)
        assertEquals(PropRef.Location, locZRef)
        assertEquals(PropRef.Tilt, tiltXRef)
        assertEquals(PropRef.Tilt, tiltYRef)
        assertEquals(PropRef.Tilt, tiltXYRef)
        assertEquals(PropRef.Rotation, rotZRef)
        assertNotEquals(locRef, tiltXRef)
        assertNotEquals(tiltXRef, rotZRef)
        assertNotEquals(locRef, rotZRef)
    }
}
