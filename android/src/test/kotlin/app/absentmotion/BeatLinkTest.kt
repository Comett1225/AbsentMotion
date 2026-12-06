package app.absentmotion

import app.absentmotion.audio.PcmChunk
import app.absentmotion.audio.PcmSource
import app.absentmotion.editor.Beat
import app.absentmotion.editor.BeatBand
import app.absentmotion.editor.BeatProperty
import app.absentmotion.editor.analyzeBeats
import app.absentmotion.editor.withBeatKeys
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.XmlNode
import app.absentmotion.model.keyframes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class BeatLinkTest {
    private class Bursts(private val rate: Int, seconds: Double, private val bursts: List<Pair<Double, Double>>) : PcmSource {
        override val durationUs: Long = (seconds * 1_000_000).toLong()
        private var done = false
        override fun seek(us: Long) {}
        override fun next(): PcmChunk? {
            if (done) return null
            done = true
            val frames = (durationUs * rate / 1_000_000).toInt()
            val chunk = PcmChunk()
            chunk.rate = rate
            chunk.ptsUs = 0
            chunk.frames = frames
            val pcm = ShortArray(frames * 2)
            for (i in 0 until frames) {
                val t = i.toDouble() / rate
                val loud = bursts.any { t >= it.first && t < it.first + it.second }
                val value = if (loud) (sin(2 * PI * 440 * t) * 12000).toInt().toShort() else 0
                pcm[2 * i] = value
                pcm[2 * i + 1] = value
            }
            chunk.pcm = pcm
            return chunk
        }
        override fun close() {}
    }

    @Test fun beatsAreFoundAtTheBursts() {
        val decoder = Bursts(44100, 1.2, listOf(0.25 to 0.06, 0.7 to 0.06))
        val beats = analyzeBeats(decoder, BeatBand.All)
        assertTrue("found ${beats.size}: $beats", beats.size == 2)
        assertEquals(250.0, beats[0].atMs.toDouble(), 25.0)
        assertEquals(700.0, beats[1].atMs.toDouble(), 25.0)
        assertTrue(beats[0].strength > 0.5f)
    }

    @Test fun silenceHasNoBeats() {
        assertTrue(analyzeBeats(Bursts(44100, 0.5, emptyList()), BeatBand.All).isEmpty())
    }

    @Test fun keysAlternateBasePeakBasePerBeat() {
        val layer = Layer(XmlNode.parse("""<shape id="1" startTime="0" endTime="4000"/>"""))
        val stretched = layer.withBeatKeys(listOf(Beat(1000, 1f), Beat(3000, 0.5f)), BeatProperty.Scale, 0.5f)!!
        val keys = stretched.element(PropRef(PropRef.Kind.Transform, "scale"))!!.keyframes
        assertEquals(6, keys.size)
        assertEquals(1000f / 4000f, keys[1].t, 1e-4f)
        assertEquals(1.5f, keys[1].v.substringBefore(',').toFloat(), 1e-3f)
        assertEquals(1f, keys[2].v.substringBefore(',').toFloat(), 1e-3f)
        assertEquals(1.25f, keys[4].v.substringBefore(',').toFloat(), 1e-3f)
        assertEquals(1f, keys[0].v.substringBefore(',').toFloat(), 1e-3f)
    }

    @Test fun alreadyAnimatedPropertiesAreLeftAlone() {
        val animated = Layer(XmlNode.parse("""<shape id="1" startTime="0" endTime="4000"><transform><scale><kf t="0" v="1,1"/><kf t="1" v="2,2"/></scale></transform></shape>"""))
        assertNull(animated.withBeatKeys(listOf(Beat(1000, 1f)), BeatProperty.Scale, 0.2f))
    }

    @Test fun rotationUsesItsBaseValue() {
        val layer = Layer(XmlNode.parse("""<shape id="1" startTime="0" endTime="4000"><transform><rotation value="10"/></transform></shape>"""))
        val stretched = layer.withBeatKeys(listOf(Beat(2000, 1f)), BeatProperty.Rotation, 0.5f)!!
        val keys = stretched.element(PropRef(PropRef.Kind.Transform, "rotation"))!!.keyframes
        assertEquals(22f, keys[1].v.toFloat(), 1e-3f)
        assertEquals(10f, keys[0].v.toFloat(), 1e-3f)
    }

    @Test fun positionOffsetsXAndYButNotZ() {
        val layer = Layer(XmlNode.parse("""<shape id="1" startTime="0" endTime="4000"><transform><location value="100,50,0"/></transform></shape>"""))
        val stretched = layer.withBeatKeys(listOf(Beat(2000, 1f)), BeatProperty.Position, 1f)!!
        val keys = stretched.element(PropRef(PropRef.Kind.Transform, "location"))!!.keyframes
        assertEquals(3, keys.size)
        val parts = keys[1].v.split(',')
        assertEquals(0f, parts[2].toFloat(), 1e-3f)
        assertEquals(100f, keys[0].v.split(',')[0].toFloat(), 1e-3f)
        assertEquals(50f, keys[0].v.split(',')[1].toFloat(), 1e-3f)
    }
}
