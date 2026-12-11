package app.absentmotion.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File

class WaveformTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun peaksSitWhereTheSoundIsHeardWhenItStartsLate() {
        val chunk = PcmChunk().apply { pcm = ShortArray(2 * 480) { 16000 }; frames = 480; rate = 48_000; ptsUs = 300_000 }
        var given = false
        val source = object : PcmSource {
            override val durationUs = 1_000_000L
            override fun seek(us: Long) {}
            override fun next(): PcmChunk? = if (given) null else chunk.also { given = true }
            override fun close() {}
        }
        val peaks = Waveforms.peaksOf(source)
        assertEquals(0f, peaks.peak(0.0, 290.0), 0f)
        assertTrue(peaks.peak(300.0, 305.0) > 0.4f)
    }

    @Test fun corruptWaveformCacheWithHugeOrNegativeCountIsRejectedWithoutAllocating() {
        val dir = tmp.newFolder()
        val valid = File(dir, "good.bin")
        val data = byteArrayOf(10, 20, 30, 40)
        Waveforms.writeCacheFile(valid, "file:///a.wav", "pts|1", data)
        assertArrayEquals(data, Waveforms.readCacheFile(valid, "file:///a.wav", "pts|1")!!.data)

        for (badCount in listOf(-1, 0, 1_000_000_000, 1000)) {
            val bad = File(dir, "bad-$badCount.bin")
            DataOutputStream(bad.outputStream()).use { out ->
                out.writeUTF("file:///a.wav")
                out.writeUTF("pts|1")
                out.writeInt(badCount)
                out.writeByte(1)
            }
            assertNull(Waveforms.readCacheFile(bad, "file:///a.wav", "pts|1"))
        }
    }
}
