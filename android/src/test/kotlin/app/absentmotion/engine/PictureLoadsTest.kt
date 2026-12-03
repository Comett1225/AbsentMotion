package app.absentmotion.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureLoadsTest {
    @Test fun aNewPictureNextToLoadedOnesKeepsThePreRenderedFrames() {
        val loads = PictureLoads()
        assertFalse(loads.installed("a.png"))
        assertFalse(loads.installed("b.png"))
        loads.settled(listOf("a.png", "b.png"))
        assertFalse("adding a third picture layer", loads.installed("c.png"))
        loads.removed("b.png")
        loads.settled(listOf("a.png", "c.png"))
        assertFalse("adding the removed picture back", loads.installed("b.png"))
    }

    @Test fun aChangedOrRecoveredPictureClearsThem() {
        val loads = PictureLoads()
        assertFalse(loads.installed("a.png"))
        loads.settled(listOf("a.png", "missing.png"))
        assertTrue("the same picture read again after its file changed", loads.installed("a.png"))
        assertTrue("a picture that could not be read before", loads.installed("missing.png"))
        loads.settled(listOf("a.png", "missing.png"))
        loads.removed("missing.png")
        assertFalse(loads.installed("missing.png"))
    }
}
