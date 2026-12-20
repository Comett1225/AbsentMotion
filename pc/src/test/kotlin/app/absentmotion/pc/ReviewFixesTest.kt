package app.absentmotion.pc

import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import app.absentmotion.desk.DeskGallery
import app.absentmotion.desk.DeskSounds
import app.absentmotion.media.FfampNative
import app.absentmotion.media.syncTimeUs
import app.absentmotion.platform.PlatformFeatures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ReviewFixesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun cancellationListenerRunsWhenAttachedAfterCancel() {
        val signal = CancellationSignal()
        signal.cancel()
        val called = AtomicInteger(0)
        signal.setOnCancelListener { called.incrementAndGet() }
        assertEquals(1, called.get())
        signal.cancel()
        assertEquals(1, called.get())
    }

    @Test fun syncTimeUsFollowsOptionSemantics() {
        val syncs = longArrayOf(0L, 1_000_000L, 3_000_000L)
        assertEquals(1_000_000L, syncTimeUs(syncs, 1_600_000L, 0))
        assertEquals(3_000_000L, syncTimeUs(syncs, 1_600_000L, 1))
        assertEquals(1_000_000L, syncTimeUs(syncs, 1_600_000L, 2))
        assertEquals(3_000_000L, syncTimeUs(syncs, 2_500_000L, 2))
        assertEquals(1_600_000L, syncTimeUs(syncs, 1_600_000L, 3))
    }

    @Test fun handlerDropsCompletedCallbacks() {
        val looper = Looper.worker("handler-test")
        try {
            val handler = Handler(looper)
            val ran = CountDownLatch(1)
            handler.postDelayed({ ran.countDown() }, 10)
            assertTrue(ran.await(5, TimeUnit.SECONDS))
            Thread.sleep(50)
            val field = Handler::class.java.getDeclaredField("pending").apply { isAccessible = true }
            val map = field.get(handler) as Map<*, *>
            assertTrue(map.isEmpty())
        } finally {
            looper.quitSafely()
        }
    }

    @Test fun delayedChoreographerCallbackCanBeRemoved() {
        val ran = AtomicBoolean(false)
        val callback = Choreographer.FrameCallback { ran.set(true) }
        val choreographer = Choreographer.getInstance()
        choreographer.postFrameCallbackDelayed(callback, 80)
        choreographer.removeFrameCallback(callback)
        Thread.sleep(200)
        assertFalse(ran.get())
    }

    @Test fun failedSoundProbeIsNotCachedAsZeroLength() {
        val dir = tmp.newFolder("sounds")
        val missing = dir.resolve("missing.wav")
        val cache = dir.resolve("device-sounds.json")
        val found = DeskSounds.scan(listOf(missing), dir, cache)
        assertTrue(found.isEmpty())
        val saved = if (cache.isFile) cache.readText() else "{}"
        assertFalse(saved.contains(missing.path))
    }

    @Test fun galleryQueryHonorsIdAndUnknownSelections() {
        val unknown = DeskGallery.query(
            android.net.Uri.parse("content://media/external/images/media"),
            arrayOf("_id"),
            "_display_name = ?",
            arrayOf("no-such-file.png"),
        )
        assertEquals(0, unknown!!.count)
        unknown.close()
        val missingId = DeskGallery.query(
            android.net.Uri.parse("content://media/external/images/media"),
            arrayOf("_id"),
            "_id = ?",
            arrayOf("-999999"),
        )
        assertEquals(0, missingId!!.count)
        missingId.close()
    }

    @Test fun failedNativeOpenAndSpeechDoNotDeleteExistingFile() {
        assumeTrue(PlatformFeatures.ffamp)
        val dir = tmp.newFolder("native-keep")
        val keep = dir.resolve("keep.mp4").apply { writeText("preserve") }
        assertEquals(0L, FfampNative.exportOpen(keep.path, "no-such-codec", 64, 64, 30, 100000, 0, 0, 48000, 2, null, true))
        assertEquals("preserve", keep.readText())
        assertEquals(0L, FfampNative.soundOpen(keep.path, 99, 48000, 2, 128000))
        assertEquals("preserve", keep.readText())
        assertEquals(0L, FfampNative.sinkOpen(keep.path, 64, 64, 0, "bad-fps", 0.0, null, 0.0, 0.0, 0.0))
        assertEquals("preserve", keep.readText())
        val badIn = dir.resolve("missing.wav")
        val problem = FfampNative.speech(badIn.path, keep.path, 48000, 1.0, 1.0)
        assertTrue(problem != null)
        assertEquals("preserve", keep.readText())
    }
}
