package app.absentmotion.bugs1212

import app.absentmotion.audio.BeatBand
import app.absentmotion.editor.Beat
import app.absentmotion.editor.BeatLinkRecord
import app.absentmotion.editor.BeatProperty
import app.absentmotion.editor.beatLinks
import app.absentmotion.editor.beatTag
import app.absentmotion.editor.isClipBeat
import app.absentmotion.editor.unlinkBeatLink
import app.absentmotion.editor.withBeatLink
import app.absentmotion.editor.withBeatLinkRecord
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.copyLayers
import app.absentmotion.model.keyframes
import app.absentmotion.model.retimedVideo
import app.absentmotion.model.splitAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class L6Test {
    private val scale = PropRef(PropRef.Kind.Transform, "scale")
    private val beats = listOf(Beat(1000, 1f), Beat(2000, 1f))

    private fun scene() = Scene(XmlNode.parse("""
        <scene width="100" height="100" fps="30" totalTime="4000">
          <audio id="5" startTime="0" endTime="4000" src="file:///a.mp3"/>
          <shape id="2" startTime="0" endTime="4000"><transform><scale value="1,1"/></transform></shape>
          <shape id="3" startTime="0" endTime="4000"><transform><scale value="2,2"/></transform></shape>
        </scene>
    """))

    private fun record(target: Long, base: String) = BeatLinkRecord(target, BeatProperty.Scale, BeatBand.All, 0.5f, false, listOf(1000, 2000), base)

    private fun twoTargets(tagA: String, tagB: String): Scene = scene()
        .withBeatLink(2, beats, BeatProperty.Scale, 0.5f, tag = tagA)
        .withBeatLink(3, beats, BeatProperty.Scale, 0.5f, tag = tagB)
        .update(5) { it.withBeatLinkRecord(record(2, "1,1")).withBeatLinkRecord(record(3, "2,2")) }

    private fun Scene.keys(id: Long) = layer(id)!!.element(scale)!!.keyframes

    @Test fun unlinkingOneTargetKeepsTheOtherTargetsKeys() {
        val linked = twoTargets(beatTag(5, BeatProperty.Scale, 2), beatTag(5, BeatProperty.Scale, 3))
        val count = linked.keys(3).size
        val unlinked = linked.unlinkBeatLink(5, record(2, "1,1"))
        assertTrue(unlinked.keys(2).isEmpty())
        assertEquals(count, unlinked.keys(3).size)
        assertEquals(listOf(3L), unlinked.layer(5)!!.beatLinks.map { it.targetId })
    }

    @Test fun oldSharedTagsAreNotStrippedFromAnotherLinkedTarget() {
        val tag = beatTag(5, BeatProperty.Scale)
        val linked = twoTargets(tag, tag)
        val count = linked.keys(3).size
        val unlinked = linked.unlinkBeatLink(5, record(2, "1,1"))
        assertTrue(unlinked.keys(2).isEmpty())
        assertEquals(count, unlinked.keys(3).size)
    }

    @Test fun copyingSourceAndTargetMovesTheKeysToTheCopy() {
        val linked = scene()
            .withBeatLink(2, beats, BeatProperty.Scale, 0.5f, tag = beatTag(5, BeatProperty.Scale, 2))
            .update(5) { it.withBeatLinkRecord(record(2, "1,1")) }
        var next = 100L
        val copies = copyLayers(listOf(linked.layer(5)!!, linked.layer(2)!!), newId = { next++ })
        val source = copies[0]
        val target = copies[1]
        assertEquals(listOf(target.id), source.beatLinks.map { it.targetId })
        assertTrue(target.element(scale)!!.keyframes.all { it.gen == beatTag(source.id, BeatProperty.Scale, target.id) })
        val withCopies = Scene(linked.node.copy(children = linked.node.children + copies.map { it.node }))
        val unlinked = withCopies.unlinkBeatLink(source.id, source.beatLinks.single())
        assertTrue(unlinked.keys(target.id).isEmpty())
        assertFalse(unlinked.keys(2).isEmpty())
    }

    @Test fun copyingOnlyTheSourceDropsItsLinks() {
        val linked = scene().update(5) { it.withBeatLinkRecord(record(2, "1,1")) }
        val copy = copyLayers(listOf(linked.layer(5)!!)).single()
        assertTrue(copy.beatLinks.isEmpty())
    }

    @Test fun theSecondHalfOfASplitSourceOwnsNoLinks() {
        val linked = scene().update(5) { it.withBeatLinkRecord(record(2, "1,1")) }
        val (first, second) = linked.splitAt(linked.layer(5)!!, 60, 99)!!
        assertEquals(1, first.beatLinks.size)
        assertTrue(second.beatLinks.isEmpty())
    }

    @Test fun retimingClampsTheSpeedAndTheLength() {
        val clip = Layer(XmlNode.parse("""<shape id="1" startTime="0" endTime="999" fillType="media" fillVideo="clip"/>"""))
        val slow = clip.retimedVideo(0, 100_000)
        assertEquals(0.05f, slow.node["speed"]!!.toFloat(), 1e-6f)
        assertEquals(19_980, slow.endTime)
        val fast = clip.retimedVideo(0, 2)
        assertEquals(99.9f, fast.node["speed"]!!.toFloat(), 1e-3f)
        assertEquals(10, fast.endTime)
    }

    @Test fun aBeatInThePartialFirstFrameBelongsToTheClip() {
        val s = scene()
        val clip = Layer(XmlNode.parse("""<audio id="7" startTime="1067" endTime="3000" src="file:///a.mp3"/>"""))
        assertTrue(s.isClipBeat(clip, s.frameStart(s.frameAt(1067))))
        assertFalse(s.isClipBeat(clip, 1000))
    }
}
