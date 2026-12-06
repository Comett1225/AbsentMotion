package app.absentmotion

import app.absentmotion.audio.PcmChunk
import app.absentmotion.audio.PcmSource
import app.absentmotion.editor.Beat
import app.absentmotion.editor.BeatBand
import app.absentmotion.editor.BeatLinkRecord
import app.absentmotion.editor.BeatProperty
import app.absentmotion.editor.analyzeBeats
import app.absentmotion.editor.beatLinks
import app.absentmotion.editor.unlinkBeatLink
import app.absentmotion.editor.beatTag
import app.absentmotion.editor.withBeatLink
import app.absentmotion.editor.withBeatLinkRecord
import app.absentmotion.editor.withBeatKeys
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.keyframes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class BeatLinkTest {
    private class Signal(private val rate: Int, seconds: Double, private val sample: (Double) -> Double) : PcmSource {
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
                val value = (sample(i.toDouble() / rate) * 32767).toInt().coerceIn(-32768, 32767).toShort()
                pcm[2 * i] = value
                pcm[2 * i + 1] = value
            }
            chunk.pcm = pcm
            return chunk
        }
        override fun close() {}
    }

    private fun clicks(rate: Int, seconds: Double, times: List<Double>, background: Double = 0.0): PcmSource =
        Signal(rate, seconds) { t ->
            var value = if (background > 0) background * sin(2 * PI * 220 * t) else 0.0
            if (times.any { t >= it && t < it + 0.012 }) value += 0.5 * sin(2 * PI * 1000 * t)
            value
        }

    @Test fun beatsAreFoundAtTheBursts() {
        val times = listOf(0.25, 0.7)
        val decoder = clicks(44100, 1.2, times)
        val beats = analyzeBeats(decoder, BeatBand.All)
        assertTrue("found ${beats.size}: $beats", beats.size == 2)
        assertEquals(times[0] * 1000, beats[0].atMs.toDouble(), 25.0)
        assertEquals(times[1] * 1000, beats[1].atMs.toDouble(), 25.0)
    }

    @Test fun aDenseEditSectionKeepsItsBeats() {
        val intro = listOf(0.2, 0.7, 1.2)
        val dense = (0 until 8).map { 1.6 + it * 0.2 }
        val all = intro + dense
        val decoder = clicks(44100, 3.4, all, background = 0.05)
        val beats = analyzeBeats(decoder, BeatBand.All)
        assertEquals("found ${beats.map { it.atMs }}", all.size, beats.size)
        for (i in all.indices) assertEquals(all[i] * 1000, beats[i].atMs.toDouble(), 30.0)
    }

    @Test fun missingBeatsInTheGridAreFilledFromTheTempo() {
        val all = listOf(0.2, 0.4, 0.6, 0.8, 1.0, 1.4, 1.6, 1.8, 2.2)
        val expected = listOf(0.2, 0.4, 0.6, 0.8, 1.0, 1.2, 1.4, 1.6, 1.8, 2.0, 2.2)
        val beats = analyzeBeats(clicks(44100, 2.6, all), BeatBand.All)
        assertEquals("found ${beats.map { it.atMs }}", expected.size, beats.size)
        for (i in expected.indices) assertEquals(expected[i] * 1000, beats[i].atMs.toDouble(), 35.0)
    }

    @Test fun silenceHasNoBeats() {
        assertTrue(analyzeBeats(clicks(44100, 0.5, emptyList()), BeatBand.All).isEmpty())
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

    @Test fun anAnimatedPropertyGetsBeatKeysAdded() {
        val animated = Layer(XmlNode.parse("""<shape id="1" startTime="0" endTime="4000"><transform><scale><kf t="0" v="1,1"/><kf t="1" v="2,2"/></scale></transform></shape>"""))
        val merged = animated.withBeatKeys(listOf(Beat(2000, 1f)), BeatProperty.Scale, 0.5f)!!
        val keys = merged.element(PropRef(PropRef.Kind.Transform, "scale"))!!.keyframes
        assertEquals(5, keys.size)
        assertEquals(1f, keys.first().v.substringBefore(',').toFloat(), 1e-3f)
        assertEquals(2f, keys.last().v.substringBefore(',').toFloat(), 1e-3f)
        val peak = keys.first { abs(it.t - 0.5f) < 1e-4f }
        assertEquals(2.25f, peak.v.substringBefore(',').toFloat(), 1e-3f)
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

    @Test fun aLinkIsCachedOnTheAudioLayer() {
        val audio = Layer(XmlNode.parse("""<audio id="5" startTime="0" endTime="4000" src="file:///a.mp3"/>"""))
        val record = BeatLinkRecord(2, BeatProperty.Scale, BeatBand.All, 1f, true, listOf(1000, 2000), "1,1")
        val linked = audio.withBeatLinkRecord(record)
        assertEquals(listOf(record), linked.beatLinks)
        val saved = StringBuilder().also { linked.node.writeXml(it) }.toString()
        assertEquals(listOf(record), Layer(XmlNode.parse(saved)).beatLinks)
    }

    @Test fun unlinkingRemovesOnlyGeneratedKeysAndBookmarks() {
        val scene = Scene(XmlNode.parse("""
            <scene width="100" height="100" fps="30" totalTime="5999">
              <bookmark t="2000"/>
              <bookmark t="3000"/>
              <audio id="5" startTime="0" endTime="4000" src="file:///a.mp3">
                <beatLink target="2" property="Scale" band="All" strength="0.5" markers="true" beats="2000" base="1,1"/>
              </audio>
              <shape id="2" startTime="0" endTime="4000">
                <transform><scale><kf t="0.050000" v="2,2"/><kf t="0.496000" v="1,1"/><kf t="0.500000" v="1.5,1.5" e="RAMP_EASE"/><kf t="0.522500" v="1,1" e="RAMP_EASE"/></scale></transform>
              </shape>
            </scene>
        """))
        val audio = scene.layer(5)!!
        val record = audio.beatLinks.single()
        val unlinked = scene.unlinkBeatLink(5, record)
        assertTrue(unlinked.layer(5)!!.beatLinks.isEmpty())
        val keys = unlinked.layer(2)!!.element(PropRef(PropRef.Kind.Transform, "scale"))!!.keyframes
        assertEquals(1, keys.size)
        assertEquals(0.05f, keys[0].t, 1e-4f)
        assertEquals(listOf(3000), unlinked.bookmarks)
    }

    @Test fun unlinkingAfterTheClipMovedStillRemovesEveryGeneratedKeyAndRestoresTheValue() {
        val beats = List(300) { Beat(200 + it * 397, 1f) }
        val scene = Scene(XmlNode.parse("""
            <scene width="100" height="100" fps="30" totalTime="200000">
              <audio id="5" startTime="0" endTime="130000" src="file:///a.mp3"/>
              <shape id="2" startTime="0" endTime="130000"><transform><scale value="1,1"/></transform></shape>
            </scene>
        """))
        val linked = scene.withBeatLink(2, beats, BeatProperty.Scale, 0.5f, tag = beatTag(5))
            .update(5) { it.withBeatLinkRecord(BeatLinkRecord(2, BeatProperty.Scale, BeatBand.All, 0.5f, false, beats.map { b -> b.atMs }, "1,1")) }
        val saved = StringBuilder().also { linked.node.writeXml(it) }.toString()
        val reopened = Scene(XmlNode.parse(saved))
        val moved = reopened.update(2) { Layer(it.node.copy(attrs = it.node.attrs + ("startTime" to "5000") + ("endTime" to "135000"))) }
        val unlinked = moved.unlinkBeatLink(5, moved.layer(5)!!.beatLinks.single())
        val scale = unlinked.layer(2)!!.element(PropRef(PropRef.Kind.Transform, "scale"))!!
        assertTrue(scale.keyframes.isEmpty())
        assertEquals("1,1", scale["value"])
    }
}
