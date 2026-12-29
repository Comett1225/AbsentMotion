package app.absentmotion.effects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectGalleryBudgetTest {
    @Test fun smallAndLowRamPhonesGetTheLowProfile() {
        assertTrue(EffectGalleryBudget.lowProfile(2048, 128, false))
        assertTrue(EffectGalleryBudget.lowProfile(3700, 256, false))
        assertTrue(EffectGalleryBudget.lowProfile(12000, 512, true))
        assertTrue(EffectGalleryBudget.lowProfile(12000, 160, false))
        assertFalse(EffectGalleryBudget.lowProfile(12000, 512, false))
        assertFalse(EffectGalleryBudget.lowProfile(0, 0, false))
    }

    @Test fun theLowProfileKeepsSmallerAndFewerPicturesInMemory() {
        assertEquals(8 shl 20, EffectGalleryBudget.stillCacheBytes(false))
        assertEquals(4 shl 20, EffectGalleryBudget.stillCacheBytes(true))
        assertEquals(320, EffectGalleryBudget.decodeSide(false))
        assertEquals(160, EffectGalleryBudget.decodeSide(true))
        assertTrue(EffectGalleryBudget.stillCacheBytes(true) < EffectGalleryBudget.stillCacheBytes(false))
    }
}
