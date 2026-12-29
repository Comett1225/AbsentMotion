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

    @Test fun theLowProfileCutsPreviewsDownloadsCacheAndDecodeSide() {
        assertEquals(16, EffectGalleryBudget.previewPictures(false))
        assertEquals(8, EffectGalleryBudget.previewPictures(true))
        assertEquals(24, EffectGalleryBudget.pictureDownloads(false))
        assertEquals(6, EffectGalleryBudget.pictureDownloads(true))
        assertEquals(8 shl 20, EffectGalleryBudget.stillCacheBytes(false))
        assertEquals(4 shl 20, EffectGalleryBudget.stillCacheBytes(true))
        assertEquals(320, EffectGalleryBudget.decodeSide(false))
        assertEquals(160, EffectGalleryBudget.decodeSide(true))
        assertTrue(EffectGalleryBudget.pictureDownloads(true) < EffectGalleryBudget.pictureDownloads(false))
        assertTrue(EffectGalleryBudget.stillCacheBytes(true) < EffectGalleryBudget.stillCacheBytes(false))
    }
}
