package app.absentmotion.audio

import app.absentmotion.awaitCondition
import app.absentmotion.editor.FramePlay
import app.absentmotion.editor.withGridPick
import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OwnTimeSoundTest {
    private val rate = 48_000
    private fun scene(host: String = "", inner: String = "", total: Int = 1199, frame: String = "") = Scene.parse("""<scene width="100" height="100" fps="30" totalTime="3999"><embedScene id="1" startTime="500" endTime="3499" $host>$frame
        <scene width="100" height="100" fps="30" totalTime="$total" $inner><audio id="2" src="tone" startTime="0" endTime="$total" outTime="20000"/></scene></embedScene></scene>""")

    private val cases = mapOf(
        "plain" to scene(total = 2999), "ends early" to scene(), "faster" to scene("""speed="1.5"""", total = 4499), "slower" to scene("""speed="0.5""""),
        "trimmed" to scene("""inTime="700"""", total = 3699), "blank" to scene(inner = """retime="blank""""), "freeze" to scene(inner = """retime="freeze""""),
        "loop" to scene(inner = """retime="loop""""), "loop part" to scene(inner = """retime="loop" retimeIn="200" retimeOut="800""""),
        "stretch" to scene(inner = """retime="stretch""""), "stretched loop" to scene(inner = """retime="loop-stretch""""),
    )

    private fun Scene.pick(ms: Int, key: Boolean = true) = update(1, frameTime(frameAt(ms)), drawn = true) { it.withGridPick(3, FramePlay.Single, key, frameTime(frameAt(ms)), fps) }
    private fun export(scene: Scene) = OfflineMix({ ToneSource(440.0) }, AudioClip.of(scene), Resampler.ULTRA, { _, _ -> null }, FakeFx(), rate).use { it.floats(0, 4_000_000) }
    private fun FloatArray.peak(fromMs: Int, untilMs: Int) = (fromMs * rate / 1000 * 2 until untilMs * rate / 1000 * 2).maxOf { abs(this[it]) }

    @Test fun beforeThePickTheExportSoundsAsIfNothingWasPickedAndThenItIsSilent() {
        for ((name, scene) in cases) {
            val whole = export(scene)
            val at = 1500
            val heard = export(scene.pick(at))
            for (i in 0 until (at - 5) * rate / 1000 * 2) assertEquals("$name sample $i", whole[i], heard[i], 1e-4f)
            assertTrue(name, heard.peak(600, 1400) > 0.4f)
            assertEquals(name, 0f, heard.peak(at + 20, 3990), 0f)
            assertEquals(name, 0f, export(scene.pick(at, key = false)).peak(0, 3990), 0f)
        }
    }

    @Test fun playingSoundsLikeTheExport() {
        val block = 1024
        val dt = 1000.0 / rate
        for ((name, scene) in cases) {
            val picked = scene.pick(1500)
            val clip = AudioClip.of(picked).single()
            val export = export(picked)
            val stream = LayerStream("tone", clip.mediaAt(900.0) - LayerStream.LEAD_MS) { ToneSource(440.0) }
            val rack = FxRack(rate) { _, _ -> null }
            val out = FloatArray(2 * block)
            try {
                var loud = 0f
                val first = Math.round(900.0 / dt)
                for (b in 0 until 36) {
                    val frame = first + b * block
                    val t0 = frame * dt
                    if (t0 < 1490) awaitCondition("$name at ${t0.toInt()} ms") { stream.prepare(clip.wrap(clip.mediaAt(t0))) }
                    mixStreams(listOf(clip), out, block, t0, rate, Resampler.ULTRA, rack, 1.0) { stream }
                    val jumps = name.contains("loop")
                    if (t0 + block * dt < 1480) for (k in (if (b == 0) 256 else 0) until 2 * block) {
                        if (!jumps) assertEquals("$name block $b", export[(2 * frame + k).toInt()], out[k], 2e-2f)
                        loud = maxOf(loud, abs(out[k]))
                    } else if (t0 > 1520) assertEquals("$name block $b", 0f, out.maxOf { abs(it) }, 0f)
                }
                assertTrue("$name is silent", loud > 0.4f)
            } finally {
                stream.close()
            }
        }
    }

    @Test fun theSoundsOfAGroupStillOpenOneAfterAnother() {
        val sounds = (0 until 12).joinToString("") { """<audio id="${30 + it}" src="tone" startTime="${it * 500}" endTime="${it * 500 + 499}" outTime="30000"/>""" }
        val picked = Scene.parse("""<scene width="100" height="100" fps="30"><embedScene id="1" startTime="0" endTime="5999"><scene width="100" height="100" fps="30" totalTime="5999">$sounds</scene></embedScene></scene>""").pick(4000)
        var opened = 0
        OfflineMix({ opened++; ToneSource(440.0) }, AudioClip.of(picked), Resampler.ULTRA, master = FakeFx()).use { it(0, 900_000); assertTrue("$opened", opened <= 3) }
    }

    @Test fun picksOfEarlierVersionsStaySilent() {
        for (frame in listOf("""<frame value="4"/>""", """<frame value="4,1"/>""", """<frame value="4,2"/>""", """<frame><kf t="0.2" v="4,2"/><kf t="0.6" v="9" e="step 1 0"/></frame>"""))
            assertEquals(frame, 0f, export(scene(frame = frame)).peak(0, 3990), 0f)
    }
}
