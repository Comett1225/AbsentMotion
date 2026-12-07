package app.absentmotion.audio

import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.effects.AudioOrder
import app.absentmotion.ui.editor.effects.AudioTabs
import app.absentmotion.ui.editor.effects.audioTabOf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AudioTabsTest {
    @Test fun everyListedEffectHasATabAndEveryTabHasEffects() {
        val keys = AudioTabs.map { it.first }
        assertEquals(keys.distinct(), keys)
        assertTrue(AudioOrder.all { audioTabOf(it) in keys })
        assertTrue(keys.all { key -> AudioOrder.any { audioTabOf(it) == key } })
    }

    @Test fun filtersAndDynamicsStayInTheirOwnTabs() {
        assertEquals("eq", audioTabOf(FxKind.Eq))
        assertEquals("eq", audioTabOf(FxKind.BassTreble))
        assertEquals("space", audioTabOf(FxKind.EightD))
        assertEquals("eq", audioTabOf(FxKind.LowPass))
        assertEquals("eq", audioTabOf(FxKind.HighPass))
        assertEquals("dynamics", audioTabOf(FxKind.Compressor))
        assertEquals("dynamics", audioTabOf(FxKind.Gate))
        assertEquals("space", audioTabOf(FxKind.Reverb))
        assertEquals("space", audioTabOf(FxKind.Echo))
        assertEquals("pitch", audioTabOf(FxKind.Vibrato))
        assertEquals("pitch", audioTabOf(FxKind.RingModulator))
    }

    @Test fun theEqualizerCurveFollowsTheBands() {
        val flat = AudioFx.of(FxKind.Eq)
        assertTrue(flat.eqCurve(32).all { abs(it) < 0.5f })
        val low = AudioFx.of(FxKind.Eq, "lowGain" to 18f)
        assertTrue(low.eqDb(40f) > 6f)
        assertTrue(abs(low.eqDb(15000f)) < 1f)
        val high = AudioFx.of(FxKind.Eq, "highGain" to -18f)
        assertTrue(high.eqDb(15000f) < -6f)
        val mid = AudioFx.of(FxKind.Eq, "mid2Gain" to 12f, "mid2Freq" to 1500f, "mid2Q" to 1f)
        assertTrue(mid.eqDb(1500f) > 10f)
        assertEquals(0f, AudioFx.of(FxKind.Reverb).eqDb(1000f), 0.01f)
    }

    @Test fun bassAndTrebleBecomeOneEqualizerUnit() {
        val flat = listOf(AudioFx.of(FxKind.BassTreble)).spec()!!
        assertArrayEquals(intArrayOf(FxKind.Eq.id), flat.kinds)
        assertEquals(15, flat.values.size)
        assertEquals(150f, flat.values[2], 0.01f)
        assertEquals(4000f, flat.values[13], 0.01f)
        assertEquals(0f, flat.values[3], 0.01f)
        assertEquals(0f, flat.values[14], 0.01f)
        val shaped = listOf(AudioFx.of(FxKind.BassTreble, "bass" to 6f, "treble" to -4f)).spec()!!
        assertEquals(6f, shaped.values[3], 0.01f)
        assertEquals(-4f, shaped.values[14], 0.01f)
        assertEquals(0f, shaped.values[5], 0.01f)
        assertEquals(0f, shaped.values[8], 0.01f)
        assertEquals(0f, shaped.values[11], 0.01f)
    }

    @Test fun eightDMapsToAutoPan() {
        val spec = listOf(AudioFx.of(FxKind.EightD, "speed" to 0.25f, "depth" to 0.6f, "phase" to 90f)).spec()!!
        assertArrayEquals(intArrayOf(NativeFx.AUTOPAN), spec.kinds)
        assertEquals(0.25f, spec.values[2], 0.001f)
        assertEquals(0.6f, spec.values[3], 0.001f)
        assertEquals(90f, spec.values[4], 0.001f)
    }

    @Test fun anEqualizerBandCanBeKeyframed() {
        val layer = Scene.parse(
            """<scene width="100" height="100" fps="30" totalTime="2000"><audio id="1" startTime="0" endTime="2000" src="file:///a.wav"/></scene>"""
        ).layer(1)!!.withAudioEffects(listOf(AudioFx.of(FxKind.Eq)))
        val gain = FxKind.Eq.params.first { it.key == "lowGain" }
        val ref = audioFxRef(0, gain)
        fun Layer.at(t: Float) = Layer(node, t, t..t)
        val first = layer.at(0f).withKeyframeToggled(ref, "0")
        val second = first.at(1f).withKeyframeToggled(ref, "0").at(1f).withValue(ref, "18")
        val fx = second.audioEffects.single()
        assertNotNull(fx.keyed(gain))
        assertEquals(0f, fx.at(gain, 0f), 0.1f)
        assertEquals(18f, fx.at(gain, 1f), 0.1f)
        val early = second.audioEffects.specAt(0f)!!.values
        val late = second.audioEffects.specAt(1f)!!.values
        assertTrue(early.toList() != late.toList())
    }
}
