package app.absentmotion.media

import android.content.Context
import android.content.Desk
import androidx.compose.ui.unit.IntSize
import app.absentmotion.Judge
import app.absentmotion.desk.DeskProbe
import app.absentmotion.engine.EngineThread
import app.absentmotion.engine.PreviewView
import app.absentmotion.export.ExportDebug
import app.absentmotion.library.AppSettings
import app.absentmotion.model.Scene
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class ProxyWorkflowTest {
    private val context = Desk.context
    private val folder = File("build/proxy-check").canonicalFile

    @Before fun fresh() {
        folder.deleteRecursively()
        folder.mkdirs()
        VideoProxies.dir(context).deleteRecursively()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            .putBoolean(VideoProxies.SETTING, true).putBoolean(VideoProxies.USE, true).putInt(VideoProxies.SIZE, 360).putBoolean(AppSettings.LIGHTER_PREVIEW, false).apply()
        VideoProxies.paused = false
        VideoProxies.forgetChecks()
        VideoProxies.settingChanged()
    }

    private fun clip(name: String, colour: String, size: String, seconds: Int, vararg extra: String): File {
        val file = File(folder, name)
        val process = ProcessBuilder(listOf(Judge.ffmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=$size:r=30:d=$seconds", "-vf", "drawbox=c=$colour:t=fill") +
            extra + listOf("-an", "-c:v", "libx264", "-pix_fmt", "yuv420p", file.path)).redirectErrorStream(true).start()
        val said = process.inputStream.bufferedReader().readText()
        assertEquals(said, 0, process.waitFor())
        return file
    }

    private suspend fun settle(uri: String) = withTimeout(60_000) { while (VideoProxies.busy(uri)) delay(20) }

    @Test fun createProxyMakesASmallerCopyWithTheSameFrameTimes() = runBlocking {
        val source = clip("uneven.mp4", "green", "1280x720", 1, "-vf", "settb=1/1000,setpts=N*33+if(gt(N\\,10)\\,17\\,0)", "-fps_mode", "passthrough", "-enc_time_base", "1:1000")
        val uri = source.toURI().toString()
        VideoProxies.create(context, uri)
        settle(uri)
        assertTrue(VideoProxies.has(context, uri))
        val proxy = File(java.net.URI(checkNotNull(VideoProxies.ready(context, uri, mediaVersion(context, uri)))))
        val video = checkNotNull(DeskProbe.of(proxy).video)
        assertEquals(640 to 360, video.width to video.height)
        val stamps = VideoSources.timestamps(context, uri)
        assertTrue(stamps.toList().zipWithNext { a, b -> b - a }.contains(50_000))
        assertTrue(ProxyRules.sameFrames(stamps, VideoSources.timestamps(context, proxy.toURI().toString())))
    }

    @Test fun aFullHdClipGetsAPreviewCopyOnlyWithTheLighterPreview() = runBlocking {
        val source = clip("full.mp4", "red", "1920x1080", 1)
        val uri = source.toURI().toString()
        VideoProxies.request(context, uri)
        settle(uri)
        assertFalse(VideoProxies.has(context, uri))
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(AppSettings.LIGHTER_PREVIEW, true).apply()
        VideoProxies.settingChanged()
        VideoProxies.request(context, uri)
        settle(uri)
        assertTrue(VideoProxies.has(context, uri))
        val proxy = File(java.net.URI(checkNotNull(VideoProxies.ready(context, uri, mediaVersion(context, uri)))))
        assertEquals(640 to 360, checkNotNull(DeskProbe.of(proxy).video).let { it.width to it.height })
    }

    @Test fun removeProxyDeletesItAndTheAutomaticRuleDoesNotMakeItAgain() = runBlocking {
        val source = clip("sparse.mp4", "blue", "320x180", 3, "-g", "300", "-keyint_min", "300", "-sc_threshold", "0")
        val uri = source.toURI().toString()
        VideoProxies.request(context, uri)
        settle(uri)
        assertTrue(VideoProxies.has(context, uri))
        VideoProxies.remove(context, uri)
        assertFalse(VideoProxies.has(context, uri))
        withTimeout(10_000) { while (VideoProxies.dir(context).listFiles().orEmpty().any { it.extension == "mp4" }) delay(20) }
        VideoProxies.forgetChecks()
        VideoProxies.request(context, uri)
        settle(uri)
        assertFalse(VideoProxies.has(context, uri))
        assertEquals(null, VideoProxies.ready(context, uri, mediaVersion(context, uri)))
    }

    @Test fun previewShowsTheProxyAndExportUsesTheOriginal() = runBlocking {
        val original = clip("blue.mp4", "blue", "320x180", 1)
        val uri = original.toURI().toString()
        val key = checkNotNull(ProxyRules.key(uri, mediaVersion(context, uri)))
        clip("red.mp4", "red", "320x180", 1).copyTo(File(VideoProxies.dir(context).apply { mkdirs() }, "$key.mp4"), overwrite = true)
        VideoProxies.settingChanged()
        val scene = Scene.parse(
            """<scene width="320" height="180" fps="30" totalTime="1000" bgcolor="#ff000000">
            <shape id="1" startTime="0" endTime="1000" fillType="media" fillVideo="$uri" outTime="1000" mediaFillMode="stretch" s=".rect"><transform><location value="160,90,0"/></transform><property name="size" type="vec2" value="320,180"/></shape></scene>"""
        )
        val engine = EngineThread(0xff000000.toInt(), context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            engine.attachDesktop(this, 1, IntSize(320, 180))
            engine.setScene(scene)
            engine.awaitMedia()
            fun shown(): Int {
                val serial = engine.setView(PreviewView(100, 1f, 0f, 0f, handles = 0))
                while (engine.rendered.value.serial != serial) Thread.sleep(1)
                return checkNotNull(engine.pixelAt(0.5f, 0.5f))
            }
            fun red(argb: Int) = (argb shr 16 and 0xff) > 150 && (argb and 0xff) < 100
            var preview = shown()
            withTimeout(10_000) { while (!red(preview)) { delay(20); preview = shown() } }
            val still = checkNotNull(engine.exportSession(scene.toXml()) { still(100, 32, 18) })
            val at = (9 * 32 + 16) * 4
            assertTrue("export ${still.slice(at until at + 4)}", (still[at + 2].toInt() and 0xff) > 150 && (still[at].toInt() and 0xff) < 100)
            assertTrue(red(shown()))
        } finally {
            engine.close()
        }
    }

    @Test fun exportUsesThePreviewCopyWhenTheOriginalCannotBeRead() = runBlocking {
        val original = clip("gone.mp4", "blue", "320x180", 1)
        val uri = original.toURI().toString()
        val key = checkNotNull(ProxyRules.key(uri, mediaVersion(context, uri)))
        clip("red.mp4", "red", "320x180", 1).copyTo(File(VideoProxies.dir(context).apply { mkdirs() }, "$key.mp4"), overwrite = true)
        val stamp = original.lastModified()
        original.writeBytes(ByteArray(original.length().toInt()))
        original.setLastModified(stamp)
        VideoProxies.settingChanged()
        val scene = Scene.parse(
            """<scene width="320" height="180" fps="30" totalTime="1000" bgcolor="#ff000000">
            <shape id="1" startTime="0" endTime="1000" fillType="media" fillVideo="$uri" outTime="1000" mediaFillMode="stretch" s=".rect"><transform><location value="160,90,0"/></transform><property name="size" type="vec2" value="320,180"/></shape></scene>"""
        )
        val engine = EngineThread(0xff000000.toInt(), context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            engine.attachDesktop(this, 1, IntSize(320, 180))
            engine.setScene(scene)
            engine.awaitMedia()
            fun red(argb: Int) = (argb shr 16 and 0xff) > 150 && (argb and 0xff) < 100
            withTimeout(10_000) {
                while (!red(engine.pixelAt(0.5f, 0.5f) ?: 0)) {
                    val serial = engine.setView(PreviewView(100, 1f, 0f, 0f, handles = 0))
                    while (engine.rendered.value.serial != serial) delay(1)
                }
            }
            val still = checkNotNull(engine.exportSession(scene.toXml()) { still(100, 32, 18) })
            val at = (9 * 32 + 16) * 4
            assertTrue("export ${still.slice(at until at + 4)}", (still[at].toInt() and 0xff) > 150 && (still[at + 2].toInt() and 0xff) < 100)
            val renewed = engine.exportSession(scene.toXml()) {
                val buffer = ByteArray(32 * 18 * 4)
                frameInto(0, 32, 18, buffer)
                engine.simulateGpuLoss = true
                ExportDebug.lostReads.set(1)
                assertEquals(1, frameInto(33, 32, 18, buffer))
                buffer
            }
            assertEquals(1, engine.generation)
            assertTrue("export after a new engine ${renewed.slice(at until at + 4)}", (renewed[at].toInt() and 0xff) > 150 && (renewed[at + 2].toInt() and 0xff) < 100)
        } finally {
            ExportDebug.lostReads.set(0)
            engine.close()
        }
    }

    @Test fun aBackgroundExportEngineUsesTheReadyPreviewCopyWhenTheOriginalCannotBeRead() = runBlocking {
        val original = clip("unreadable.mp4", "blue", "320x180", 1)
        val uri = original.toURI().toString()
        val key = checkNotNull(ProxyRules.key(uri, mediaVersion(context, uri)))
        clip("copy.mp4", "red", "320x180", 1).copyTo(File(VideoProxies.dir(context).apply { mkdirs() }, "$key.mp4"), overwrite = true)
        val stamp = original.lastModified()
        original.writeBytes(ByteArray(original.length().toInt()))
        original.setLastModified(stamp)
        VideoProxies.settingChanged()
        val scene = Scene.parse(
            """<scene width="320" height="180" fps="30" totalTime="1000" bgcolor="#ff000000">
            <shape id="1" startTime="0" endTime="1000" fillType="media" fillVideo="$uri" outTime="1000" mediaFillMode="stretch" s=".rect"><transform><location value="160,90,0"/></transform><property name="size" type="vec2" value="320,180"/></shape></scene>"""
        )
        val engine = EngineThread(0xff000000.toInt(), context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            val still = checkNotNull(engine.exportSession(scene.toXml()) { still(100, 32, 18) })
            val at = (9 * 32 + 16) * 4
            assertTrue("export ${still.slice(at until at + 4)}", (still[at].toInt() and 0xff) > 150 && (still[at + 2].toInt() and 0xff) < 100)
        } finally {
            engine.close()
        }
    }
}
