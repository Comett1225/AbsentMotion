package app.absentmotion.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoHoldsTest {
    @Test fun aCancelledSizeSampleLeavesTheNewExportsDecodersOpen() {
        val holds = VideoHolds()
        assertTrue(holds.closes(holds.hold(export = false)))
        assertTrue(holds.closes(holds.hold(export = true)))
        assertFalse(holds.closes(holds.hold(export = true)))
        holds.release(export = true)
        assertFalse(holds.closes(-1))
        assertTrue(holds.exporting)
        holds.release(export = true)
        assertTrue(holds.closes(-1))
        assertFalse(holds.exporting)
        holds.release(export = false)
        assertFalse(holds.held)
        assertFalse(holds.closes(-1))
    }

    @Test fun anExportsOwnSessionHoldKeepsItsDecoders() {
        val holds = VideoHolds()
        assertTrue(holds.closes(holds.hold(export = true)))
        assertFalse(holds.closes(holds.hold(export = false)))
        holds.release(export = false)
        assertFalse(holds.closes(-1))
        holds.release(export = true)
        assertFalse(holds.held)
        assertTrue(holds.reset().not())
    }
}
