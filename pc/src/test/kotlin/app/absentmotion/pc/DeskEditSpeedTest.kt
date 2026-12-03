package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.Judge
import app.absentmotion.desk.DeskMedia
import app.absentmotion.engine.EngineThread
import app.absentmotion.fonts.FontLibrary
import app.absentmotion.fonts.FontName
import app.absentmotion.fonts.prepareText
import app.absentmotion.model.Scene
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.videoTiming
import app.absentmotion.model.videoTimeUs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeskEditSpeedTest {
    private val repo = File("..").canonicalFile
    private val folder = File("build/edit-speed").canonicalFile

    private fun fresh(): File = folder.also { it.deleteRecursively(); repo.resolve("testdata/media").copyRecursively(it) }

    private fun uri(name: String) = folder.resolve(name).toURI().toString().replaceFirst("file:/", "file:///")

    private fun scene(pictures: List<String>, video: Boolean): Scene {
        val layers = pictures.mapIndexed { i, name ->
            """<shape id="${i + 1}" startTime="0" endTime="2000" fillType="media" mediaFillMode="fill" s=".rect" fillImage="${uri(name)}"><transform><location value="${50 + i * 60},60,0"/></transform><property name="size" type="vec2" value="50,50"/></shape>"""
        } + listOfNotNull(if (video) """<shape id="90" startTime="0" endTime="2000" fillType="media" mediaFillMode="fill" s=".rect" fillVideo="${uri("test-video.mp4")}" inTime="0" outTime="2000"><transform><location value="200,150,0"/></transform><property name="size" type="vec2" value="160,90"/></shape>""" else null)
        return Scene.parse("""<scene width="400" height="240" fps="30" totalTime="2000" bgcolor="#ff000000">${layers.joinToString("")}</scene>""")
    }

    @Test fun mediaEditsKeepThePreRenderedFramesAndChangedFilesClearThem() = runBlocking {
        fresh()
        listOf("one.png", "two.png").forEach { folder.resolve("test-alpha.png").copyTo(folder.resolve(it)) }
        val engine = EngineThread(0xff000000.toInt(), Desk.context).also { it.effects.first { e -> e.definitions.isNotEmpty() } }
        try {
            suspend fun show(next: Scene) { engine.setScene(next); engine.awaitMedia() }
            show(scene(listOf("test-image.jpg", "test-alpha.png"), video = true))
            val start = engine.mediaRevision.value
            show(scene(listOf("test-image.jpg", "test-alpha.png", "one.png"), video = true))
            show(scene(listOf("test-image.jpg", "one.png"), video = true))
            show(scene(listOf("test-image.jpg", "one.png"), video = false))
            show(scene(listOf("test-image.jpg", "one.png", "two.png"), video = true))
            engine.refreshMedia()
            engine.awaitMedia()
            assertEquals("adding and removing picture and video layers, and a media refresh", start, engine.mediaRevision.value)
            val png = folder.resolve("one.png")
            png.setLastModified(png.lastModified() + 5_000)
            engine.refreshMedia()
            engine.awaitMedia()
            val changed = engine.mediaRevision.value
            assertNotEquals("a picture whose file changed", start, changed)
            show(scene(listOf("test-image.jpg", "late.png"), video = true))
            val missing = engine.mediaRevision.value
            assertEquals(changed, missing)
            folder.resolve("test-alpha.png").copyTo(folder.resolve("late.png"))
            engine.refreshMedia()
            engine.awaitMedia()
            assertNotEquals("a picture that was missing and now loads", missing, engine.mediaRevision.value)
        } finally { engine.close() }
    }

    @Test fun eachFontIsLookedUpOncePerTextPass() {
        val library = FontLibrary(Desk.context)
        val fonts = listOf("Anton", "Bangers").map { FontName("googlefonts", it).xml.replace("&", "&amp;") }
        val texts = (1..20).joinToString("") { i ->
            """<text id="$i" startTime="0" endTime="1000" fillType="color" size="20" font="${fonts[i % 2]}" wrapWidth="200" align="center"><transform><location value="150,${i * 10},0"/></transform><fillColor value="#ffffffff"/><content>Line $i</content></text>"""
        }
        val xml = """<scene width="300" height="240" fps="30" totalTime="1000" bgcolor="#ff000000">$texts</scene>"""
        val before = library.fileLookups
        val prepared = Scene.parse(library.prepareText(xml)).node.children.filter { it.name == "text" }
        assertEquals("20 text layers in two fonts", 2, library.fileLookups - before)
        assertEquals(20, prepared.size)
        assertEquals(2, prepared.map { it["_fontPath"] }.toSet().size)
        assertTrue(prepared.all { File(it["_fontPath"]!!).isFile })
    }

    @Test fun videoProbesAndSmallThumbnailsAreRemembered() {
        fresh()
        val clip = folder.resolve("big.mp4")
        val made = ProcessBuilder(Judge.ffmpeg, "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=1920x1080:r=30:d=1", "-c:v", "libx264", "-pix_fmt", "yuv420p", clip.path).redirectErrorStream(true).start()
        assertEquals(made.inputStream.bufferedReader().readText(), 0, made.waitFor())
        val probes = DeskMedia.probeReads
        val first = DeskMedia.probe(clip)
        assertEquals("1920", first["width"])
        assertSame(first, DeskMedia.probe(clip))
        assertEquals("the second probe is remembered", probes + 1, DeskMedia.probeReads)
        val frames = DeskMedia.frameReads
        val thumb = DeskMedia.frame(clip, 0, 256)!!
        val again = DeskMedia.frame(clip, 0, 256)!!
        assertEquals("the small thumbnail is decoded once", frames + 1, DeskMedia.frameReads)
        assertNotSame("callers get their own copy", thumb, again)
        assertEquals(thumb.getRGB(10, 10), again.getRGB(10, 10))
        DeskMedia.frame(clip, 0, 1920)
        DeskMedia.frame(clip, 0, 1920)
        assertEquals("big frames are not kept", frames + 3, DeskMedia.frameReads)
        clip.setLastModified(clip.lastModified() + 5_000)
        DeskMedia.probe(clip)
        assertEquals("a changed file is probed again", probes + 2, DeskMedia.probeReads)
    }

    @Test fun rememberedSpeedTimingGivesTheSameVideoTimes() {
        val scene = Scene.parse("""<scene width="400" height="240" fps="30" totalTime="6000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="6000" fillType="media" s=".rect" fillVideo="file:///clip.mp4" inTime="0" outTime="20000">
<transform><location value="200,120,0"/></transform><speedMap><kf t="0" v="0.5"/><kf t="2000000000" v="4" e="cubicBezier 0.42 0 1 1"/><kf t="6000000000" v="1" e="cubicBezier 0.25 0.1 0.25 1"/></speedMap></shape></scene>""")
        val layer = scene.layers.single()
        assertSame(layer.videoTiming, layer.videoTiming)
        for (t in 0 until 6000 step 7) assertEquals("at $t ms", layer.videoTimeUs(t, scene, VideoTiming(layer)), layer.videoTimeUs(t, scene))
        val edited = Scene.parse(scene.toXml().replace("v=\"4\"", "v=\"2\"")).layers.single()
        assertNotSame(layer.videoTiming, edited.videoTiming)
        assertEquals(edited.videoTimeUs(3000, scene, VideoTiming(edited)), edited.videoTimeUs(3000, scene))
        assertNotEquals(layer.videoTimeUs(3000, scene), edited.videoTimeUs(3000, scene))
    }
}
