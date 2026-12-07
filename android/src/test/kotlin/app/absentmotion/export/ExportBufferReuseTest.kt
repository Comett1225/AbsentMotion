package app.absentmotion.export

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportBufferReuseTest {
    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun onlyKeyframesThatCarryParameterSetsNeedCopying() {
        val sps = hex("00000001674201")
        assertTrue(hasAvcParameterSets(ByteBuffer.wrap(sps), 0, sps.size))
        val pps = hex("00000168ce")
        assertTrue(hasAvcParameterSets(ByteBuffer.wrap(pps), 0, pps.size))
        val idr = hex("0000000165888000")
        assertFalse(hasAvcParameterSets(ByteBuffer.wrap(idr), 0, idr.size))
        val carried = hex("aabb00000168ce")
        assertTrue(hasAvcParameterSets(ByteBuffer.wrap(carried), 2, carried.size - 2))
        val truncated = hex("00000001")
        assertFalse(hasAvcParameterSets(ByteBuffer.wrap(truncated), 0, truncated.size))
    }

    @Test fun audioBlocksReuseTheDestinationAndPadTheLastOne() {
        val dest = ShortArray(8)
        fillAudioBlock(shortArrayOf(100, 200, -2, 0), 1, 4, dest)
        assertArrayEquals(shortArrayOf(150, -1, 0, 0), dest.copyOf(4))
        fillAudioBlock(shortArrayOf(10, 20, 30), 1, 2, dest)
        assertArrayEquals(shortArrayOf(15, 0), dest.copyOf(2))
        fillAudioBlock(shortArrayOf(1, 2, 3, 4), 2, 3, dest)
        assertArrayEquals(shortArrayOf(1, 2, 3, 4, 0, 0), dest.copyOf(6))
        fillAudioBlock(shortArrayOf(1, 2, 3, 4, 5, 6), 2, 2, dest)
        assertArrayEquals(shortArrayOf(1, 2, 3, 4), dest.copyOf(4))
    }
}
