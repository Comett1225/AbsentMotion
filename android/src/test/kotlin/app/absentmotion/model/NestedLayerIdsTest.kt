package app.absentmotion.model

import app.absentmotion.audio.AudioClip
import app.absentmotion.audio.OfflineMix
import app.absentmotion.audio.PcmChunk
import app.absentmotion.audio.PcmSource
import app.absentmotion.audio.Resampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NestedLayerIdsTest {
    private class Tone : PcmSource {
        override val durationUs = 3_000_000L
        private var at = 0L
        private val chunk = PcmChunk()

        override fun seek(us: Long) { at = us.coerceAtLeast(0) * 48 / 1000 }

        override fun next(): PcmChunk? {
            val n = minOf(1024L, durationUs * 48 / 1000 - at).toInt()
            if (n <= 0) return null
            if (chunk.pcm.size < 2 * n) chunk.pcm = ShortArray(2 * n)
            for (i in 0 until 2 * n) chunk.pcm[i] = 8000
            chunk.frames = n
            chunk.rate = 48_000
            chunk.ptsUs = at * 1000 / 48
            at += n
            return chunk
        }

        override fun close() {}
    }

    private fun group(id: Int, x: Int, inTime: Int, child: Int) =
        """<embedScene id="$id" startTime="0" endTime="999"><transform><location value="$x,180,0"/></transform>""" +
            """<scene width="320" height="360" fps="30" totalTime="999">""" +
            """<shape id="$child" startTime="0" endTime="999" fillType="media" fillVideo="file:/v.mp4" inTime="$inTime" outTime="2000"/>""" +
            """<audio id="${child + 1}" parent="$child" src="tone" startTime="0" endTime="999" inTime="$inTime" outTime="3000"/></scene></embedScene>"""

    private fun xml(second: Int) = """<scene width="640" height="360" fps="30" totalTime="999">${group(1, 160, 0, 101)}${group(2, 480, 900, second)}</scene>"""

    @Test fun repeatedIdsInsideGroupsAreRenumberedWhenAProjectIsRead() {
        val scene = Scene.parse(xml(101))
        val ids = scene.node.layerIds()
        assertEquals(6, ids.toSet().size)
        val (first, second) = scene.layers.map { it.nested!!.layers }
        assertEquals(listOf(101L, 102L), first.map { it.id })
        assertTrue(second.none { it.id == 101L || it.id == 102L })
        assertEquals("${second[0].id}", second[1].node["parent"])
        assertEquals("900", second[0].node["inTime"])
        assertEquals("101", second[0].node["noiseId"])
        assertEquals(null, first[0].node["noiseId"])
    }

    @Test fun readingTheSameProjectTwiceGivesTheSameIds() {
        assertEquals(Scene.parse(xml(101)).node, Scene.parse(xml(101)).node)
    }

    @Test fun aProjectWithoutRepeatedIdsIsReadUnchanged() {
        assertEquals(XmlNode.parse(xml(201)), Scene.parse(xml(201)).node)
    }

    @Test fun theEngineIsGivenTheSameRenumberedIdsAsTheApp() {
        val (scene, sent) = Scene.parseForEngine(xml(101))
        assertEquals(scene.node, Scene.parse(sent).node)
        assertEquals(6, XmlNode.parse(sent).layerIds().toSet().size)
        val clean = xml(201)
        assertTrue(Scene.parseForEngine(clean).second === clean)
    }

    @Test fun addingTheSameGroupTwiceGivesEveryLayerItsOwnId() {
        val group = Layer(XmlNode.parse(group(7, 160, 0, 101)))
        val scene = Scene.create("t", 640, 360, 30, 0).add(group).add(group)
        val ids = scene.node.layerIds()
        assertEquals(6, ids.size)
        assertEquals(6, ids.toSet().size)
        val again = scene.layers[1].nested!!.layers
        assertNotEquals(101L, again[0].id)
        assertEquals("${again[0].id}", again[1].node["parent"])
        assertTrue(scene.freeLayerId() !in ids)
        val next = scene.freeLayerIds()
        val fresh = List(500) { next() }
        assertEquals(500, fresh.toSet().size)
        assertTrue(fresh.none { it in ids })
        val copy = XmlNode.parse(scene.node.toXml())
        assertTrue(copy !== scene.node && copy == scene.node && copy.hashCode() == scene.node.hashCode())
        assertNotEquals(scene.node, scene.layers[0].node)
    }

    @Test fun groupsSharingChildIdsStillMixEverySoundOnItsOwn() {
        val all = AudioClip.of(Scene(XmlNode.parse(xml(101))))
        assertEquals(4, all.size)
        assertEquals(4, all.map { it.id }.toSet().size)
        val clips = all.filter { it.uri == "tone" }
        assertEquals(2, clips.size)
        var opened = 0
        OfflineMix({ opened++; Tone() }, clips.take(1), Resampler.ULTRA).use { it(0, 900_000) }
        val single = opened
        opened = 0
        val mixed = OfflineMix({ opened++; Tone() }, clips, Resampler.ULTRA).use { it(0, 900_000) }
        assertTrue(single > 0)
        assertEquals(2 * single, opened)
        assertTrue(mixed.drop(mixed.size / 4).take(mixed.size / 2).all { it > 9000 })
    }
}
