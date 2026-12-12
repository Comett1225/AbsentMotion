package app.absentmotion.userbugs1212

import app.absentmotion.export.FrameLooks
import app.absentmotion.export.LookCells
import app.absentmotion.export.firstLooksRight
import app.absentmotion.export.lostPicture
import app.absentmotion.export.middleLooksRight
import app.absentmotion.export.rgbaLook
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class U5Test {
    private val black = FloatArray(LookCells * LookCells)
    private val blueShape = FloatArray(LookCells * LookCells) { if (it % LookCells in 2..4 && it / LookCells in 2..4) 0.0722f else 0f }

    @Test
    fun blackExportOfDarkShapeIsCaught() {
        val drawn = FrameLooks(500_000, blueShape, blueShape)
        assertTrue(lostPicture(blueShape, black))
        assertFalse(firstLooksRight(drawn, black))
        assertFalse(middleLooksRight(drawn, black, black))
        assertTrue(firstLooksRight(drawn, blueShape))
        assertTrue(middleLooksRight(drawn, blueShape, blueShape))
    }

    @Test
    fun blackDrawnFrameStaysRight() {
        val drawn = FrameLooks(500_000, black, black)
        assertFalse(lostPicture(black, black))
        assertTrue(firstLooksRight(drawn, black))
    }

    @Test
    fun premultipliedReadbackMatchesDrawnLook() {
        val w = 16
        val h = 16
        val unpremul = ByteArray(w * h * 4) { i -> if (i % 4 == 3) 128.toByte() else if (i % 4 == 0) 255.toByte() else 0 }
        val premul = ByteArray(w * h * 4) { i -> if (i % 4 == 3) 128.toByte() else if (i % 4 == 0) 128.toByte() else 0 }
        val a = rgbaLook(unpremul, w, h)
        val b = rgbaLook(premul, w, h, premultiplied = true)
        assertTrue(a.indices.all { kotlin.math.abs(a[it] - b[it]) < 0.01f })
        assertTrue(lostPicture(blueShape, rgbaLook(ByteArray(w * h * 4), w, h, premultiplied = true)))
    }
}
