package app.absentmotion.audio

import app.absentmotion.model.Layer
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioClipTest {
    private fun clip(vararg attrs: Pair<String, String>) =
        AudioClip(Layer(XmlNode("audio", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "9999", "src" to "a.m4a", *attrs))), "a.m4a")

    @Test fun aLoopWithoutAnEndUsesTheDecoderDurationWhenAvailable() {
        val open = clip("loop" to "true", "inTime" to "100")
        open.resolveDuration(400000)
        assertEquals(400.0, open.outMs, 0.0)
        assertEquals(150.0, open.wrap(450.0), 0.0)
        assertEquals(150.0, open.wrap(1050.0), 0.0)
        val bounded = clip("loop" to "true", "outTime" to "300")
        bounded.resolveDuration(400000)
        assertEquals(300.0, bounded.outMs, 0.0)
    }

    @Test fun aLoopWithoutAnEndPlaysOnInsteadOfRepeatingItsFirstBlock() {
        val open = clip("loop" to "true", "inTime" to "200")
        assertEquals(5000.0, open.wrap(5000.0), 1e-9)
        val span = open.span(0.0, 1024, 1000.0 / 48000, 0)!!
        assertTrue(span.step > 0)
        assertEquals(open.mediaAt(0.0), span.pos, 1e-9)
        val bounded = clip("loop" to "true", "inTime" to "200", "outTime" to "1200")
        assertEquals(200.0, bounded.wrap(5200.0), 1e-9)
        assertEquals(700.0, bounded.wrap(1700.0), 1e-9)
        assertEquals(5000.0, clip("outTime" to "1200").wrap(5000.0), 1e-9)
    }

    @Test fun volumeBoostReaches500Percent() {
        assertEquals(5f, MAX_GAIN, 0f)
        val boosted = AudioClip(
            Layer(XmlNode("audio", linkedMapOf("id" to "2", "startTime" to "0", "endTime" to "1000", "src" to "a.m4a"), mutableListOf(
                XmlNode("gain", linkedMapOf("value" to "5.0")),
            ))),
            "a.m4a",
        )
        assertEquals(5f, boosted.gainAt(500.0), 1e-4f)
        val capped = AudioClip(
            Layer(XmlNode("audio", linkedMapOf("id" to "3", "startTime" to "0", "endTime" to "1000", "src" to "a.m4a"), mutableListOf(
                XmlNode("gain", linkedMapOf("value" to "9.0")),
            ))),
            "a.m4a",
        )
        assertEquals(5f, capped.gainAt(500.0), 1e-4f)
    }

    @Test fun volumeDipInsideOneExportBlockIsKept() {
        val clip = AudioClip(
            Layer(XmlNode("audio", linkedMapOf("id" to "4", "startTime" to "0", "endTime" to "1000", "src" to "a.m4a"), mutableListOf(
                XmlNode("gain", children = mutableListOf(
                    XmlNode("kf", linkedMapOf("t" to "0", "v" to "1")),
                    XmlNode("kf", linkedMapOf("t" to "0.01", "v" to "0")),
                    XmlNode("kf", linkedMapOf("t" to "0.02", "v" to "1")),
                )),
            ))),
            "a.m4a",
        )
        val span = clip.span(0.0, 1024, 1000.0 / 48000)!!
        val gains = span.gains!!
        assertEquals(1f, gains.first(), 0.05f)
        assertEquals(0f, gains.min(), 0.1f)
        assertEquals(null, AudioClip(Layer(XmlNode("audio", linkedMapOf("id" to "5", "startTime" to "0", "endTime" to "1000", "src" to "a.m4a"))), "a.m4a").span(0.0, 1024, 1000.0 / 48000)!!.gains)
    }

    @Test fun volumeDipBetweenTwoGainStepsStillGoesSilent() {
        val clip = AudioClip(
            Layer(XmlNode("audio", linkedMapOf("id" to "6", "startTime" to "0", "endTime" to "1000", "src" to "a.m4a"), mutableListOf(
                XmlNode("gain", children = mutableListOf(
                    XmlNode("kf", linkedMapOf("t" to "0", "v" to "1")),
                    XmlNode("kf", linkedMapOf("t" to "0.0095", "v" to "1")),
                    XmlNode("kf", linkedMapOf("t" to "0.00975", "v" to "0")),
                    XmlNode("kf", linkedMapOf("t" to "0.01025", "v" to "0")),
                    XmlNode("kf", linkedMapOf("t" to "0.0105", "v" to "1")),
                )),
            ))),
            "a.m4a",
        )
        val dt = 1000.0 / 48000
        val spans = generateSequence(clip.span(0.0, 1024, dt)) { clip.span(0.0, 1024, dt, it.to) }.toList()
        assertEquals(0, spans.first().from)
        spans.zipWithNext().forEach { (a, b) -> assertEquals(a.to, b.from) }
        assertEquals(1024, spans.last().to)
        assertEquals(0f, spans.minOf { minOf(it.g0, it.gains?.min() ?: it.g0) }, 1e-6f)
    }
}
