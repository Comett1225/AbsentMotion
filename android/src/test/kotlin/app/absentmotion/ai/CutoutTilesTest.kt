package app.absentmotion.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CutoutTilesTest {
    @Test fun smallImageUsesSingleTile() {
        val tiles = CutoutTiles.plan(width = 512, height = 400, tileSize = 768, overlap = 64)
        assertEquals(listOf(CutoutTile(0, 0, 512, 400)), tiles)
    }

    @Test fun fourKImageCoversEveryPixelWithOverlap() {
        val tiles = CutoutTiles.plan(width = 3840, height = 2160, tileSize = 1024, overlap = 128)
        assertTrue(tiles.size >= 12)
        assertEquals(0, tiles.minOf { it.x })
        assertEquals(0, tiles.minOf { it.y })
        assertEquals(3840, tiles.maxOf { it.right })
        assertEquals(2160, tiles.maxOf { it.bottom })
    }

    @Test fun stitchedConstantAlphaStaysExact() {
        val w = 200
        val h = 100
        val overlap = 32
        val tiles = CutoutTiles.plan(w, h, tileSize = 120, overlap = overlap).map { tile ->
            tile to ByteArray(tile.width * tile.height) { 180.toByte() }
        }
        val merged = CutoutTiles.stitchAlpha(w, h, overlap, tiles)
        assertEquals(w * h, merged.size)
        for (i in merged.indices) {
            assertEquals(180, merged[i].toInt() and 0xFF)
        }
    }
}
