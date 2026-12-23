package app.absentmotion.export

import org.junit.Assert.*
import org.junit.Test

class AacTimingTest {
    @Test fun encoderReportedDelayTakesPrecedenceOverTheFallback() {
        assertEquals(1024, aacDelayFrames(1024))
        assertEquals(0, aacDelayFrames(0))
        assertEquals(2048, aacDelayFrames(null))
        assertEquals(2048, aacDelayFrames(-1))
    }

    @Test fun evenOneFrameOfAudioFeedsEnoughTailToFlushThePrimingDelay() {
        assertEquals(1411L + 2048, aacInputFrames(32000, 2048))
        assertEquals(4410L + 1024, aacInputFrames(100000, 1024))
        assertEquals(44100L + 2048, aacInputFrames(1000000, 2048))
    }
    @Test fun roundedPacketBoundariesKeepTheFirstRealSamples() {
        val time = AacTimestamps(2048)
        assertEquals(-46440L, time.map(0))
        assertEquals(-23220L, time.map(23219))
        assertEquals(0L, time.map(46438))
        assertEquals(23220L, time.map(69658))
        val aligned = AacTimestamps(1024)
        assertEquals(-23220L, aligned.map(-23219))
        assertEquals(0L, aligned.map(0))
        assertEquals(23220L, aligned.map(23219))
    }

    @Test fun encoderTimesThatWanderStayOnTheFrameGrid() {
        val time = AacTimestamps(2048)
        assertEquals(listOf(-46440L, -23220L, 0L, 23220L, 46440L, 69660L), listOf(0L, 23219L, 46438L, 81000L, 82000L, 140000L).map { time.map(it) })
    }

    @Test fun aMuxerThatRefusesNegativeTimesGetsNoPrimingPacketsAndEverythingElseOnTime() {
        val time = AacTimestamps(2048, negative = false)
        assertNull(time.map(0))
        assertNull(time.map(23219))
        assertEquals(0L, time.map(46438))
        assertEquals(23220L, time.map(69658))
        assertEquals(46440L, time.map(92878))
        val aligned = AacTimestamps(1024, negative = false)
        assertNull(aligned.map(-23219))
        assertEquals(0L, aligned.map(0))
        assertEquals(23220L, aligned.map(23219))
    }

    @Test fun onlyAndroid9And10MuxersRefuseNegativeTimes() {
        assertFalse(muxerTakesNegativeTimes(28))
        assertFalse(muxerTakesNegativeTimes(29))
        assertTrue(muxerTakesNegativeTimes(30))
        assertTrue(muxerTakesNegativeTimes(36))
    }
}
