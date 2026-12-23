package app.absentmotion.userbugs1218

import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.trimStartAt
import app.absentmotion.model.valueAt
import app.absentmotion.model.withKeyframes
import app.absentmotion.model.withSplit
import org.junit.Assert.assertEquals
import org.junit.Test

class StartKeyHoldsTest {
    private fun drawn(s: Scene, id: Long, frame: Int, ref: PropRef): List<Float> {
        val layer = s.layer(id)!!
        val t = (s.frameStart(frame) - layer.startTime).toFloat() / (layer.endTime - layer.startTime)
        return layer.element(ref)!!.valueAt(t)!!.split(",").map { it.trim().toFloat() }
    }

    private fun assertDrawn(expected: List<Float>, s: Scene, id: Long, frame: Int, ref: PropRef) {
        val got = drawn(s, id, frame, ref)
        assertEquals("$ref size", expected.size, got.size)
        expected.indices.forEach { assertEquals("$ref $it", expected[it], got[it], 1e-3f) }
    }

    private fun animated(s: Scene, from: Int, to: Int) = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "${s.frameStart(from)}", "endTime" to "${s.frameEnd(to)}"), listOf(
        XmlNode("transform", children = listOf(
            XmlNode("location").withKeyframes(listOf(Keyframe(0f, "540,540,0"), Keyframe(1f, "300,900,0"))),
            XmlNode("scale").withKeyframes(listOf(Keyframe(0f, "0.1,0.1"), Keyframe(1f, "3,3"))),
        )),
    )))

    private fun keyStartThenChangeLater(start: Scene, id: Long, first: Int): Scene {
        var s = start
        val atFirst = s.frameTime(first)
        s = s.update(id, atFirst, drawn = true) { it.withKeyframeToggled(PropRef.Location, "540,540,0") }
        s = s.update(id, atFirst, drawn = true) { it.withKeyframeToggled(PropRef.Scale, "1,1") }
        s = s.update(id, atFirst, drawn = true) { it.withTransform("scale", 1f, 1f) }
        s = s.update(id, atFirst, drawn = true) { it.withTransform("location", 540f, 540f, 0f) }
        val atLater = s.frameTime(first + 22)
        s = s.update(id, atLater, drawn = true) { it.withTransform("scale", 5.2f, 5.2f) }
        return s.update(id, atLater, drawn = true) { it.withTransform("location", 1121f, 2290f, 0f) }
    }

    @Test fun keysOnTheFirstFrameOfASplitClipAreWhatThatFrameDraws() {
        val base = Scene.create("t", 1080, 1080, 60, 0)
        var s = base.withLayers(listOf(animated(base, 500, 600)))
        s = s.withSplit(s.layer(1L)!!, 556, 2L)!!
        s = keyStartThenChangeLater(s, 2L, 556)
        assertDrawn(listOf(1f, 1f), s, 2L, 556, PropRef.Scale)
        assertDrawn(listOf(540f, 540f, 0f), s, 2L, 556, PropRef.Location)
        assertDrawn(listOf(5.2f, 5.2f), s, 2L, 578, PropRef.Scale)
        s.layerAt(2L, s.frameTime(556), drawn = true)!!.scale.forEach { assertEquals(1f, it, 1e-4f) }
    }

    @Test fun keysOnTheFirstFrameOfAClipTrimmedAtTheStartAreWhatThatFrameDraws() {
        val base = Scene.create("t", 1080, 1080, 60, 0)
        var s = base.withLayers(listOf(animated(base, 500, 600)))
        val trimmed = s.trimStartAt(s.layer(1L)!!, 556)!!
        s = s.update(1L) { trimmed }
        s = keyStartThenChangeLater(s, 1L, 556)
        assertDrawn(listOf(1f, 1f), s, 1L, 556, PropRef.Scale)
        assertDrawn(listOf(540f, 540f, 0f), s, 1L, 556, PropRef.Location)
    }

    @Test fun anOlderKeyInTheMiddleOfAFrameMovesToWhereTheFrameIsDrawnWhenEdited() {
        val base = Scene.create("t", 1080, 1080, 60, 0)
        val start = base.frameStart(10)
        val end = base.frameEnd(40)
        val mid = (base.frameTime(20) - start).toFloat() / (end - start)
        val layer = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "$start", "endTime" to "$end"), listOf(
            XmlNode("transform", children = listOf(XmlNode("scale").withKeyframes(listOf(Keyframe(0f, "0,0"), Keyframe(mid, "1,1"), Keyframe(1f, "9,9"))))),
        )))
        var s = base.withLayers(listOf(layer))
        s = s.update(1L, s.frameTime(20), drawn = true) { it.withTransform("scale", 2f, 2f) }
        assertEquals(3, s.layer(1L)!!.keyframes(PropRef.Scale).size)
        assertDrawn(listOf(2f, 2f), s, 1L, 20, PropRef.Scale)
        s.layerAt(1L, s.frameTime(20), drawn = true)!!.scale.forEach { assertEquals(2f, it, 1e-4f) }
    }
}
