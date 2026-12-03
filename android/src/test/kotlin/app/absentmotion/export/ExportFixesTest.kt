package app.absentmotion.export

import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class ExportFixesTest {
    private val scene = Scene.parse("""<scene width="1920" height="1080" fps="30" totalTime="9999"><shape id="1" startTime="0" endTime="9999"/></scene>""")

    @Test fun movWithPcmSoundIsEstimatedWithItsFullSoundSize() {
        val aac = ExportSettings(1080, 30, container = Container.Mov)
        val pcm = aac.copy(audio = aac.audio.copy(codec = AudioCodec.Pcm))
        val sound = estimateBytes(ExportKind.Video, scene, pcm, true) - estimateBytes(ExportKind.Video, scene, pcm, false)
        assertEquals(pcm.audio.sampleRate * pcm.audio.channels * 2 * 10L, sound)
        assertEquals(aac.audio.bitrateKbps * 125L * 10, estimateBytes(ExportKind.Video, scene, aac, true) - estimateBytes(ExportKind.Video, scene, aac, false))
        assertTrue(estimateBytes(ExportKind.Video, scene, pcm, true) > estimateBytes(ExportKind.Video, scene, aac, true))
    }

    @Test fun theMovRewrapNeedsRoomForItsCopiesAndMovesTheBarToTheEnd() {
        val s = ExportSettings(1080, 30, container = Container.Mov, audio = AudioSettings(AudioCodec.Pcm))
        val video = (videoBitrate(1920, 1080, s) / 8.0 * 10).toLong()
        assertEquals(2 * video, movScratchBytes(scene, s, 1920, 1080, false))
        assertEquals(2 * (video + 44_100L * 2 * 2 * 10), movScratchBytes(scene, s, 1920, 1080, true))
        for (sound in listOf(true, false)) {
            val steps = (0..10).map { movStep(it / 10.0, sound) }
            assertEquals(steps.sorted(), steps)
            assertEquals(0.8f, steps.last(), 1e-6f)
        }
        assertEquals(0.3f, movStep(0.0, true), 1e-6f)
        assertEquals(0f, movStep(0.0, false), 1e-6f)
        assertTrue(MovDrawnShare < 0.98f)
    }

    @Test fun aSoundTrackOnlyFfampCanListStillCountsAsSound() {
        val expect = Expectation(video = true, audio = true, durationUs = 1_000_000, frameUs = 33_333)
        assertEquals(1, judge(listOf(ProbedTrack("video/avc", 1_000_000)), expect, true, true).size)
        assertTrue(judge(listOf(ProbedTrack("video/avc", 1_000_000), ProbedTrack("audio/raw", 0)), expect, true, true).isEmpty())
    }

    @Test fun aSoundTrackOnlyFfampCanListIsCheckedForItsLength() {
        val expect = Expectation(video = true, audio = true, durationUs = 10_000_000, frameUs = 33_333)
        val video = listOf(ProbedTrack("video/avc", 10_000_000))
        assertEquals(1, judge(withFfampAudio(video, expect) { 4_000_000 }, expect, true, true).size)
        assertTrue(judge(withFfampAudio(video, expect) { 10_000_000 }, expect, true, true).isEmpty())
        assertEquals(video, withFfampAudio(video, expect) { null })
        assertEquals(video, withFfampAudio(video, expect) { 0 })
        assertEquals(video, withFfampAudio(video, expect.copy(audio = false)) { error("not asked") })
    }

    @Test fun shortSoundWaitsForTheEncoderToTellItsDelay() {
        val stop = AtomicBoolean()
        val delay = EncoderDelay(2048)
        assertEquals(2048, delay.get())
        assertFalse(delay.await(stop, 30))
        val teller = thread { Thread.sleep(50); delay.found(1600) }
        assertTrue(delay.await(stop, 5_000))
        teller.join()
        assertEquals(1600, delay.get())
        assertTrue(EncoderDelay(312, settled = true).await(stop, 0))
        val stopped = AtomicBoolean(true)
        val started = System.nanoTime()
        assertFalse(EncoderDelay(2048).await(stopped, 5_000))
        assertTrue(System.nanoTime() - started < 1_000_000_000L)
    }
}
