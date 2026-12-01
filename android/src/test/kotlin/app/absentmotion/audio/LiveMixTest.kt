package app.absentmotion.audio

import app.absentmotion.sceneXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LiveMixTest {
    private val clips = AudioClip.of(sceneXml(
        """<audio id="1" src="a" startTime="0" endTime="999" outTime="30000"/>""",
    ))

    @Test fun aClipWithoutEffectsMixesStraightIntoTheOutput() {
        val out = FloatArray(8)
        FxRack(48_000) { _, _ -> null }.use { rack -> assertSame(out, rack.target(clips[0], out, 4)) }
    }

    @Test fun theMasterKeepsLeftAndRightApart() {
        val live = LiveMix()
        live.measure(floatArrayOf(0.5f, -0.25f, -0.4f, 0.1f), 2)
        assertEquals(0.5f, live.masterLeft, 0f)
        assertEquals(0.25f, live.masterRight, 0f)
        assertEquals(0.5f, live.master, 0f)
    }

    @Test fun theNumberHoldsTheTruePeakBetweenSamplesUntilPlaybackStartsAgain() {
        val live = LiveMix()
        val wave = FloatArray(2 * 4800) { 0.5f * kotlin.math.sin(kotlin.math.PI / 2 * (it / 2) + kotlin.math.PI / 4).toFloat() }
        for (start in 0 until 4800 step 512) {
            live.measure(wave.copyOfRange(2 * start, 2 * minOf(start + 512, 4800)), minOf(512, 4800 - start))
            if (start == 0) live.restart()
        }
        assertEquals(-9.03, 20 * kotlin.math.log10(live.master.toDouble()), 0.01)
        assertEquals(-6.02, 20 * kotlin.math.log10(live.highest.toDouble()), 0.05)
        live.measure(FloatArray(1024), 512)
        assertEquals(0.5f, live.highest, 0.01f)
        live.restart()
        assertEquals(0f, live.highest, 0f)
    }
}
