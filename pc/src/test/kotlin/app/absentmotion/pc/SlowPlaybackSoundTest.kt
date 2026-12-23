package app.absentmotion.pc

import android.net.Uri
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.audio.DeskOutput
import app.absentmotion.audio.OfflineMix
import app.absentmotion.audio.Resampler
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.model.Scene
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

@OptIn(ExperimentalTestApi::class)
class SlowPlaybackSoundTest {
    private val dir = File("build/slow-sound").absoluteFile.also { it.mkdirs() }

    private val tone: String by lazy {
        val file = File(dir, "tone440.wav")
        if (!file.exists()) check(ProcessBuilder(app.absentmotion.Judge.ffmpeg, "-nostdin", "-y", "-v", "error", "-f", "lavfi", "-i",
            "aevalsrc=0.25*sin(2*PI*440*t)|0.25*sin(2*PI*440*t):s=48000:d=12", "-c:a", "pcm_f32le", file.path).start().waitFor() == 0)
        Uri.fromFile(file).toString()
    }

    private fun scene(clip: String) = Scene.parse("""<scene title="Slow" width="640" height="360" totalTime="23999" fps="30" bgcolor="#ff000000"><audio id="1" label="Tone" src="$tone" $clip</audio></scene>""")

    private class Case(val name: String, val playback: Int, val clip: String, val export: String?, val hz: Double?, val snr: Double = 40.0)

    private val ramp = """<speedMap><kf t="0" v="1"/><kf t="3000000000" v="0.25"/></speedMap>"""
    private val halfRamp = """<speedMap><kf t="0" v="0.5"/><kf t="3000000000" v="0.125"/></speedMap>"""

    private val cases = listOf(
        Case("playback 0.5x", 2, """startTime="0" endTime="5999">""", """startTime="0" endTime="11999" speed="0.5">""", 220.0),
        Case("playback 0.25x", 1, """startTime="0" endTime="5999">""", """startTime="0" endTime="23999" speed="0.25">""", 110.0),
        Case("clip 0.5x", 4, """startTime="0" endTime="5999" speed="0.5">""", """startTime="0" endTime="5999" speed="0.5">""", 220.0),
        Case("clip speed curve", 4, """startTime="0" endTime="5999">$ramp""", """startTime="0" endTime="5999">$ramp""", null, 30.0),
        Case("speed curve at playback 0.5x", 2, """startTime="0" endTime="5999">$ramp""", """startTime="0" endTime="11999">$halfRamp""", null, 30.0),
        Case("keep pitch at playback 0.5x", 2, """startTime="0" endTime="5999" keepPitch="true">""", null, 440.0),
    )

    private fun hz(x: FloatArray, from: Int, rate: Int): Double {
        var rising = 0
        val frames = x.size / 2
        for (i in from + 1 until frames) if (x[2 * (i - 1)] < 0f && x[2 * i] >= 0f) rising++
        return rising * rate.toDouble() / (frames - from - 1)
    }

    @Test fun slowPlaybackAndSlowClipsAreHeardLikeTheExport() {
        System.setProperty("am.data", File(dir, "data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val heard = java.io.ByteArrayOutputStream()
        DeskOutput.capture = { block, frames -> synchronized(heard) { val b = java.nio.ByteBuffer.allocate(frames * 8).order(java.nio.ByteOrder.LITTLE_ENDIAN); for (i in 0 until 2 * frames) b.putFloat(block[i]); heard.write(b.array()) } }
        val report = StringBuilder()
        val wrong = ArrayList<String>()
        fun expect(ok: Boolean, what: String) { if (!ok) wrong += what }
        try {
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                val app = DeskAppState()
                setContent { DeskApp(app) }
                for (case in cases) {
                    val state = runBlocking { app.openNow(app.store.create(scene(case.clip)))!! }
                    waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
                    runOnIdle { state.selectedId = null; app.settings.playbackSpeed = case.playback }
                    mainClock.advanceTimeBy(1000)
                    Thread.sleep(300)
                    synchronized(heard) { heard.reset() }
                    mainClock.autoAdvance = false
                    runOnIdle { state.frame = 15; state.playing = true }
                    repeat(48) { mainClock.advanceTimeByFrame(); Thread.sleep(25) }
                    runOnIdle { state.playing = false }
                    repeat(5) { mainClock.advanceTimeByFrame() }
                    mainClock.autoAdvance = true
                    val bytes = synchronized(heard) { heard.toByteArray() }
                    val got = FloatArray(bytes.size / 4).also { java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
                    val rate = DeskOutput.nativeRate
                    val frames = got.size / 2
                    val skip = rate / 20
                    val rms = sqrt((2 * skip until got.size).sumOf { got[it].toDouble() * got[it] } / (got.size - 2 * skip).coerceAtLeast(1))
                    var line = "%-30s frames=%6d rms=%.4f".format(java.util.Locale.ROOT, case.name, frames, rms)
                    expect(frames > rate / 2 && rms > 0.15, "${case.name}: silent")
                    if (frames > rate / 2) case.hz?.let { want ->
                        val pitch = hz(got, skip, rate)
                        line += " pitch=%.1f Hz (want %.0f)".format(java.util.Locale.ROOT, pitch, want)
                        expect(abs(pitch - want) < want * 0.02, "${case.name}: pitch")
                    }
                    var quietest = if (frames > rate / 2) Double.MAX_VALUE else 0.0
                    var w = skip
                    while (frames > rate / 2 && w + rate / 50 <= frames) {
                        quietest = minOf(quietest, sqrt((w until w + rate / 50).sumOf { got[2 * it].toDouble() * got[2 * it] } / (rate / 50)))
                        w += rate / 100
                    }
                    line += " quietest20ms=%.4f".format(java.util.Locale.ROOT, quietest)
                    expect(quietest > 0.15, "${case.name}: a gap")
                    if (frames > rate / 2) case.export?.let { xml ->
                        val startMs = state.scene.frameStart(15) * 4.0 / case.playback
                        val first = Math.round(startMs * rate / 1000)
                        val ref = (OfflineMix.of(app.context, scene(xml), Resampler.ULTRA, rate) as OfflineMix).use { it.floats(first * 1_000_000 / rate, (first + frames) * 1_000_000 / rate) }
                        val lag = (-32..32).minBy { l -> (skip until frames - 64).sumOf { f -> abs(got[2 * f] - ref.getOrElse(2 * (f + l)) { 0f }).toDouble() } }
                        var signal = 0.0; var noise = 0.0; var worst = 0f; var jump = 0f; var refJump = 0f
                        for (f in skip until frames) {
                            for (c in 0..1) { val d = got[2 * f + c] - ref[2 * f + c]; signal += ref[2 * f + c] * ref[2 * f + c]; noise += d * d; worst = maxOf(worst, abs(d)) }
                            jump = maxOf(jump, abs(got[2 * f] - got[2 * f - 2])); refJump = maxOf(refJump, abs(ref[2 * f] - ref[2 * f - 2]))
                        }
                        val snr = 10 * log10(signal / noise.coerceAtLeast(1e-20))
                        line += " lag=%d snr=%.1f dB maxdiff=%.5f step=%.5f exportStep=%.5f".format(java.util.Locale.ROOT, lag, snr, worst, jump, refJump)
                        expect(lag == 0, "${case.name}: lag")
                        expect(snr > case.snr, "${case.name}: differs from the export")
                        expect(jump < refJump * 1.05f, "${case.name}: a click")
                    }
                    report.appendLine(line)
                    println(line)
                    runBlocking { app.closeEditor() }
                    mainClock.advanceTimeBy(300)
                }
                val state = runBlocking { app.openNow(app.store.create(scene("""startTime="0" endTime="5999">""")))!! }
                waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
                runOnIdle { state.selectedId = null; app.settings.playbackSpeed = 2 }
                mainClock.advanceTimeBy(1000)
                mainClock.autoAdvance = false
                runOnIdle { state.frame = 15; state.playing = true }
                repeat(20) { mainClock.advanceTimeByFrame(); Thread.sleep(25) }
                runOnIdle { state.frame = 90 }
                val from = System.nanoTime()
                repeat(40) { mainClock.advanceTimeByFrame(); Thread.sleep(25) }
                val real = (System.nanoTime() - from) / 1e6
                val at = state.engine.audio!!.positionMs() ?: -1.0
                val shown = state.frame
                runOnIdle { state.playing = false }
                repeat(5) { mainClock.advanceTimeByFrame() }
                mainClock.autoAdvance = true
                val line = "scrub to 3000 ms while playing 0.5x: after %.0f ms the sound is at %.0f ms, frame %d".format(java.util.Locale.ROOT, real, at, shown)
                println(line)
                report.appendLine(line)
                expect(at in 3000.0 + real * 0.5 - 120..3000.0 + real * 0.5 + 40, "scrub: sound position")
                expect(shown in 90 + (real * 0.5 * 30 / 1000).toInt() - 5..90 + (real * 0.5 * 30 / 1000).toInt() + 2, "scrub: frame")
                runOnIdle { app.settings.playbackSpeed = 4 }
                mainClock.autoAdvance = false
                runOnIdle { state.frame = 15; state.playing = true }
                repeat(24) { mainClock.advanceTimeByFrame(); Thread.sleep(25) }
                val samples = java.util.concurrent.ConcurrentLinkedQueue<Pair<Long, Double>>()
                val sampling = java.util.concurrent.atomic.AtomicBoolean(true)
                val sampler = Thread { while (sampling.get()) { state.engine.audio!!.positionMs()?.let { samples += System.nanoTime() to it }; Thread.sleep(1) } }.apply { start() }
                Thread.sleep(100)
                val switched = System.nanoTime()
                runOnIdle { app.settings.playbackSpeed = 2 }
                repeat(40) { mainClock.advanceTimeByFrame(); Thread.sleep(25) }
                sampling.set(false)
                sampler.join()
                runOnIdle { state.playing = false }
                repeat(5) { mainClock.advanceTimeByFrame() }
                mainClock.autoAdvance = true
                val after = samples.filter { it.first >= switched }
                var top = samples.filter { it.first < switched }.lastOrNull()?.second ?: 0.0
                val held = top
                var lastUp = switched
                var stall = 0.0
                for ((t, p) in after) if (p > top + 0.25) { stall = maxOf(stall, (t - lastUp) / 1e6); top = p; lastUp = t }
                val back = held - (after.minOfOrNull { it.second } ?: held)
                val tail = after.filter { it.first > switched + 400_000_000L }
                val slope = if (tail.size > 1) (tail.last().second - tail.first().second) / ((tail.last().first - tail.first().first) / 1e6) else Double.NaN
                val change = "1x -> 0.5x while playing at %.0f ms: the sound position stood still for at most %.0f ms, went back %.1f ms, then moved %.3f ms per ms".format(java.util.Locale.ROOT, held, stall, back, slope)
                println(change)
                report.appendLine(change)
                expect(stall < 60 && back < 1 && abs(slope - 0.5) < 0.02, "speed change while playing")
                runBlocking { app.closeEditor() }
            }
        } finally {
            DeskOutput.capture = null
            File(dir, "report.txt").writeText(report.toString())
        }
        assertTrue(wrong.joinToString("; ") + "\n" + report, wrong.isEmpty())
    }
}
