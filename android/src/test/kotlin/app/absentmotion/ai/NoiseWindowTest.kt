package app.absentmotion.ai

import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Test

class NoiseWindowTest {
    private fun audio(attrs: String) = Scene.parse("""<scene width="100" height="100" fps="30"><audio id="1" src="raw.wav" $attrs/></scene>""").layer(1)!!

    private fun cleaned(layer: Layer, window: NoiseWindow): Layer = layer.withCleanedSound("clean${layer.aiMarks.size}.wav", NoiseSource.Voice.xml, null, window)

    @Test fun onlyTheTrimmedPartWithAMarginIsCleanedAndTheClipStaysInPlace() {
        val clip = audio("""startTime="0" endTime="3000" inTime="5000" outTime="8000"""")
        val window = clip.noiseWindow
        assertEquals(4000L to 9000L, window.fromMs to window.untilMs)
        assertEquals(176_400L, window.firstSample(44_100))
        assertEquals(396_900L, window.endSample(44_100))
        assertEquals(192_000L, window.firstSample(48_000))
        val moved = cleaned(clip, window)
        assertEquals("1000" to "4000", moved.node["inTime"] to moved.node["outTime"])
        val startInNewFile = moved.node["inTime"]!!.toLong() * 44_100 / 1000
        assertEquals(5000L * 44_100 / 1000, window.firstSample(44_100) + startInNewFile)
        val restored = moved.withoutAiMark(AiKind.Noise)
        assertEquals(listOf("raw.wav", "5000", "8000"), listOf(restored.node["src"], restored.node["inTime"], restored.node["outTime"]))
        val trimmed = moved.copy(node = moved.node.with("inTime", "2500"))
        val again = cleaned(trimmed, trimmed.noiseWindow)
        assertEquals(1500L, trimmed.noiseWindow.fromMs)
        assertEquals("1000" to "2500", again.node["inTime"] to again.node["outTime"])
        assertEquals(listOf("raw.wav", "6500", "8000"), again.withoutAiMark(AiKind.Noise).node.let { listOf(it["src"], it["inTime"], it["outTime"]) })
    }

    @Test fun theWindowFollowsSpeedLoopsAndTheFileStart() {
        assertEquals(0L to 7500L, audio("""startTime="0" endTime="3000" inTime="500" speed="2"""").noiseWindow.let { it.fromMs to it.untilMs })
        assertEquals(1000L to 7000L, audio("""startTime="0" endTime="9000" inTime="4000" loopIn="2000" outTime="6000" loop="true"""").noiseWindow.let { it.fromMs to it.untilMs })
        assertEquals(1000L to Long.MAX_VALUE, audio("""startTime="0" endTime="9000" inTime="2000" loop="true"""").noiseWindow.let { it.fromMs to it.untilMs })
        val whole = NoiseWindow()
        assertEquals(0L to Long.MAX_VALUE, whole.firstSample(48_000) to whole.endSample(48_000))
        assertEquals(Long.MAX_VALUE, whole.untilUs)
        assertEquals(clipOf(audio("""startTime="0" endTime="3000" inTime="500"""")), clipOf(cleaned(audio("""startTime="0" endTime="3000" inTime="500""""), NoiseWindow())))
    }

    @Test fun fastModeSplitsLongClipsAcrossCores() {
        assertEquals(6, noiseLanes(8, 1200))
        assertEquals(1, noiseLanes(4, 150))
        assertEquals(8, noiseLanes(16, 10_000))
        assertEquals(1, noiseLanes(0, 10_000))
    }

    private fun clipOf(layer: Layer) = layer.node["inTime"] to layer.node["outTime"]
}
