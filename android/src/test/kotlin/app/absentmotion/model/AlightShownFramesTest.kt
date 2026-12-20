package app.absentmotion.model

import app.absentmotion.ui.editor.TimelineMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlightShownFramesTest {
    private fun scene(fps: Int, vararg clips: Layer) =
        Scene.parse("""<scene width="100" height="100" fps="$fps" alightImport="true"/>""").let { Scene(it.node.copy(children = clips.map { c -> c.node })) }

    private fun clip(id: Long, start: Int, end: Int) = Layer(XmlNode("shape", linkedMapOf("id" to "$id", "startTime" to "$start", "endTime" to "$end")))

    private fun engineShows(fps: Int, frame: Int, start: Int, end: Int): Boolean {
        val perMs = fps / 1000.0
        val middle = frame + 0.5
        return start * perMs < middle && middle <= end * perMs
    }

    @Test fun aClipEndingAt83MsAt30FpsStopsBeforeFrameTwoAndTheSnappedNextClipFillsIt() {
        val a = clip(1, 0, 83)
        val b = clip(2, 500, 700)
        val s = scene(30, a, b)
        assertEquals(1, s.lastShownFrame(83))
        assertFalse(engineShows(30, 2, 0, 83))
        assertTrue(2 in TimelineMath.snapTargets(s, b.id, 0))
        val moved = s.movedClip(b, TimelineMath.movedStart(s, b, 2))
        assertEquals(2, s.firstShownFrame(moved.startTime))
        for (frame in 0..4) assertTrue("frame $frame is empty", engineShows(30, frame, a.startTime, a.endTime) || engineShows(30, frame, moved.startTime, moved.endTime))
    }

    @Test fun shownFramesMatchTheEngineForEveryMillisecond() {
        for (fps in listOf(9, 11, 24, 25, 30, 60)) {
            for (ms in 0..3000) {
                val frames = 0..(ms * fps / 1000 + 2)
                assertEquals("fps $fps start $ms", frames.first { engineShows(fps, it, ms, Int.MAX_VALUE) }, scene(fps).firstShownFrame(ms))
                assertEquals("fps $fps end $ms", frames.lastOrNull { engineShows(fps, it, Int.MIN_VALUE, ms) } ?: -1, scene(fps).lastShownFrame(ms))
            }
        }
    }
}
