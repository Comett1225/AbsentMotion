package app.absentmotion.effects

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class EffectGalleryBudgetTest {
    @Test fun smallAndLowRamPhonesGetTheLowProfile() {
        assertTrue(EffectGalleryBudget.lowProfile(2048, 128, false))
        assertTrue(EffectGalleryBudget.lowProfile(3700, 256, false))
        assertTrue(EffectGalleryBudget.lowProfile(12000, 512, true))
        assertTrue(EffectGalleryBudget.lowProfile(12000, 160, false))
        assertFalse(EffectGalleryBudget.lowProfile(12000, 512, false))
        assertFalse(EffectGalleryBudget.lowProfile(0, 0, false))
    }

    @Test fun autoResolvesWeakMidAndStrongDevices() {
        assertEquals(MemoryProfile.Low, EffectGalleryBudget.autoProfile(2048, 128, false, false, false))
        assertEquals(MemoryProfile.Low, EffectGalleryBudget.autoProfile(3700, 256, false, false, false))
        assertEquals(MemoryProfile.Low, EffectGalleryBudget.autoProfile(16000, 512, false, true, false))
        assertEquals(MemoryProfile.Low, EffectGalleryBudget.autoProfile(16000, 512, false, false, true))
        assertEquals(MemoryProfile.Normal, EffectGalleryBudget.autoProfile(8000, 256, false, false, false))
        assertEquals(MemoryProfile.Normal, EffectGalleryBudget.autoProfile(12000, 512, false, false, false))
    }

    @Test fun theChosenProfileHasPriorityOverAutomatic() {
        assertEquals(MemoryProfile.Low, EffectGalleryBudget.resolveProfile(MemoryProfile.Low, 12000, 512, false, false, false))
        assertEquals(MemoryProfile.Normal, EffectGalleryBudget.resolveProfile(MemoryProfile.Normal, 2048, 128, true, true, true))
        assertEquals(MemoryProfile.Low, EffectGalleryBudget.resolveProfile(MemoryProfile.Auto, 2048, 128, true, false, false))
        assertEquals(MemoryProfile.Normal, EffectGalleryBudget.resolveProfile(MemoryProfile.Auto, 12000, 512, false, false, false))
    }

    @Test fun unknownStoredValuesFallBackToAutomatic() {
        assertEquals(MemoryProfile.Auto, MemoryProfile.parse(null))
        assertEquals(MemoryProfile.Auto, MemoryProfile.parse(""))
        assertEquals(MemoryProfile.Auto, MemoryProfile.parse("unknown"))
        assertEquals(MemoryProfile.Low, MemoryProfile.parse("low"))
        assertEquals(MemoryProfile.Normal, MemoryProfile.parse("Normal"))
        assertEquals(MemoryProfile.Auto, MemoryProfile.parse("auto"))
    }

    @Test fun theProfileIsSavedRestoredAndCleared() {
        val saved = mutableMapOf<String, String?>("lighterPreview" to "false", "previewQuality" to "Auto")
        val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "putString" -> { saved[args[0] as String] = args[1] as String?; proxy }
                "remove" -> { saved[args[0] as String] = null; proxy }
                "apply" -> null
                else -> error(method.name)
            }
        } as SharedPreferences.Editor
        val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> saved[args[0] as String] ?: args[1]
                "contains" -> saved.containsKey(args[0] as String)
                "edit" -> editor
                else -> error(method.name)
            }
        } as SharedPreferences
        assertEquals(MemoryProfile.Auto, EffectGalleryBudget.savedProfile(prefs))
        EffectGalleryBudget.saveProfile(prefs, MemoryProfile.Low)
        assertEquals("low", saved[EffectGalleryBudget.Key])
        assertEquals(MemoryProfile.Low, EffectGalleryBudget.savedProfile(prefs))
        EffectGalleryBudget.saveProfile(prefs, MemoryProfile.Normal)
        assertEquals(MemoryProfile.Normal, EffectGalleryBudget.savedProfile(prefs))
        EffectGalleryBudget.saveProfile(prefs, MemoryProfile.Auto)
        assertNull(saved[EffectGalleryBudget.Key])
        assertEquals(MemoryProfile.Auto, EffectGalleryBudget.savedProfile(prefs))
        saved[EffectGalleryBudget.Key] = "something-else"
        assertEquals(MemoryProfile.Auto, EffectGalleryBudget.savedProfile(prefs))
    }

    @Test fun switchingTheProfileChangesTheBudgets() {
        assertEquals(8 shl 20, EffectGalleryBudget.stillCacheBytes(MemoryProfile.Normal))
        assertEquals(4 shl 20, EffectGalleryBudget.stillCacheBytes(MemoryProfile.Low))
        assertEquals(320, EffectGalleryBudget.decodeSide(MemoryProfile.Normal))
        assertEquals(160, EffectGalleryBudget.decodeSide(MemoryProfile.Low))
        assertTrue(EffectGalleryBudget.stillCacheBytes(MemoryProfile.Low) < EffectGalleryBudget.stillCacheBytes(MemoryProfile.Normal))
        assertTrue(EffectGalleryBudget.pictureCacheBytes(MemoryProfile.Low) < EffectGalleryBudget.pictureCacheBytes(MemoryProfile.Normal))
        assertTrue(EffectGalleryBudget.pictureDownloads(MemoryProfile.Low) < EffectGalleryBudget.pictureDownloads(MemoryProfile.Normal))
        assertTrue(EffectGalleryBudget.previewPictures(MemoryProfile.Low) < EffectGalleryBudget.previewPictures(MemoryProfile.Normal))
        assertTrue(EffectGalleryBudget.previewEngines(MemoryProfile.Low) < EffectGalleryBudget.previewEngines(MemoryProfile.Normal))
        assertEquals(MemoryProfile.Low, EffectGalleryBudget.active(MemoryProfile.Low))
        assertEquals(MemoryProfile.Normal, EffectGalleryBudget.active(MemoryProfile.Normal))
    }

    @Test fun thePictureCacheStaysWithinItsBudgetAndEvictsTheOldest() {
        val cache = PictureLru(10)
        cache.put("a", ByteArray(4))
        cache.put("b", ByteArray(4))
        assertEquals(8, cache.size)
        assertEquals(2, cache.count)
        cache.get("a")
        cache.put("c", ByteArray(4))
        assertEquals(8, cache.size)
        assertEquals(null, cache.get("b"))
        assertEquals(4, cache.get("a")?.size)
        assertEquals(4, cache.get("c")?.size)
        cache.setLimit(4)
        assertTrue(cache.size <= 4)
        cache.put("huge", ByteArray(100))
        assertTrue(cache.size <= 4)
    }

    @Test fun aLargePackDoesNotKeepEveryPictureInMemory() {
        fun retainedFor(packSize: Int): Int {
            val cache = PictureLru(EffectGalleryBudget.pictureCacheBytes(MemoryProfile.Low))
            var peak = 0
            for (index in 0 until packSize) {
                val key = "pack.effect-$index"
                if (cache.get(key) == null) cache.put(key, ByteArray(4096))
                val previewPicture = if (index < 12) cache.get(key) else null
                val retained = cache.size + (previewPicture?.size ?: 0)
                if (retained > peak) peak = retained
            }
            return peak
        }
        val small = retainedFor(10)
        val large = retainedFor(1044)
        val budget = EffectGalleryBudget.pictureCacheBytes(MemoryProfile.Low)
        assertTrue(small <= budget)
        assertTrue(large <= budget + 4096)
        assertTrue(large < 1044 * 4096)
        val cache = PictureLru(budget)
        for (index in 0 until 1044) cache.put("pack.effect-$index", ByteArray(4096))
        assertTrue(cache.size <= EffectGalleryBudget.pictureCacheBytes(MemoryProfile.Low))
        assertTrue(cache.count < 1044)
        cache.clear()
        assertEquals(0, cache.size)
        assertEquals(0, cache.count)
    }

    @Test fun applyingTheProfileResizesTheSharedPictureCache() {
        EffectPictureCache.applyProfile(MemoryProfile.Low)
        assertEquals(EffectGalleryBudget.pictureCacheBytes(MemoryProfile.Low), EffectPictureCache.thumbs.limitBytes)
        EffectPictureCache.thumbs.put("a", ByteArray(EffectGalleryBudget.pictureCacheBytes(MemoryProfile.Low) + 10))
        assertEquals(0, EffectPictureCache.thumbs.count)
        EffectPictureCache.applyProfile(MemoryProfile.Normal)
        EffectPictureCache.thumbs.clear()
    }
}
