package app.absentmotion.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class FullScaleTest {
    private fun tone(level: Float) = FloatArray(96_000) { (level * sin(2 * PI * 100 * (it / 2) / 48_000)).toFloat() }

    @Test fun soundWithinFullScaleIsNotTouched() {
        val out = tone(1f)
        FullScale(48_000).process(out, 48_000)
        assertArrayEquals(tone(1f), out, 0f)
    }

    @Test fun louderSoundIsTurnedDownWithoutFlatteningEveryWave() {
        val limiter = FullScale(48_000)
        val out = tone(3f)
        limiter.process(out, 48_000)
        assertTrue(out.all { abs(it) <= 1f })
        assertEquals(1f, out.maxOf { it }, 1e-6f)
        val flat = (48_000 until 96_000 step 2).count { abs(out[it]) > 0.9999f }
        assertTrue("$flat samples at full scale", flat < 1_500)
        limiter.process(FloatArray(96_000), 48_000)
        val after = tone(0.5f)
        limiter.process(after, 48_000)
        assertArrayEquals(tone(0.5f), after, 0f)
    }
}
