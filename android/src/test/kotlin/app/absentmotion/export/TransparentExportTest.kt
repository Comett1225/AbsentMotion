package app.absentmotion.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class TransparentExportTest {
    @Test fun onlyWebmVp9AndProResCanBeClear() {
        for (container in Container.entries) for (codec in Codec.entries) {
            val expected = codec == Codec.ProRes || container == Container.WebM && codec == Codec.Vp9
            assertEquals("$container $codec", expected, canBeClear(container, codec))
        }
        val webm = ExportSettings(720, 30, Codec.Vp9, container = Container.WebM, transparent = true)
        assertTrue(webm.clear)
        assertFalse(webm.copy(transparent = false).clear)
        assertFalse(webm.copy(container = Container.Mkv).clear)
        assertFalse(webm.copy(codec = Codec.Av1).clear)
        assertTrue(ExportSettings(720, 30, Codec.ProRes, container = Container.Mov, transparent = true).clear)
    }

    @Test fun clearPlanesPutAlphaInTheMatteLuma() {
        val rgba = byteArrayOf(255.toByte(), 255.toByte(), 255.toByte(), 255.toByte(), 0, 0, 0, 0, 0, 0, 0, 128.toByte(), 255.toByte(), 255.toByte(), 255.toByte(), 64)
        val colour = ByteArray(6)
        val matte = ByteArray(6)
        clearPlanes(rgba, 2, 2, colour, matte)
        assertEquals(listOf(255, 0, 128, 64), (0..3).map { matte[it].toInt() and 255 })
        assertEquals(listOf(128, 128), (4..5).map { matte[it].toInt() and 255 })
        assertEquals(235, colour[0].toInt() and 255)
        assertEquals(16, colour[1].toInt() and 255)
    }

    @Test fun matroskaAlphaGoesInBlockAdditions() {
        val file = File.createTempFile("alpha", ".webm")
        try {
            RandomAccessFile(file, "rw").use { raf ->
                val writer = MatroskaWriter(raf.channel, "webm")
                writer.start(listOf(MatroskaWriter.Track(true, "V_VP9", null, 64, 64, frameDurationNs(30), alpha = true)))
                writer.write(0, ByteArray(10) { 1 }, 0, true, ByteArray(6) { 7 })
                writer.write(0, ByteArray(10) { 2 }, 33_333, false, ByteArray(6) { 8 })
                writer.finish()
            }
            val data = file.readBytes()
            fun has(vararg bytes: Int) = data.toList().windowed(bytes.size).any { w -> w.indices.all { (w[it].toInt() and 255) == bytes[it] } }
            assertTrue(has(0x53, 0xC0, 0x81, 0x01))
            assertTrue(has(0xEE, 0x81, 0x01, 0xA5, 0x86, 7, 7, 7, 7, 7, 7))
            assertTrue(has(0xFB, 0x82, 0xFF, 0xDF))
        } finally {
            file.delete()
        }
    }
}
