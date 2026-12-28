package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.*
import android.content.Desk
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.FrameFilter
import app.absentmotion.editor.FramePlay
import app.absentmotion.editor.framesShown
import app.absentmotion.editor.withFrameHold
import app.absentmotion.editor.withGridPick
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.ExportKind
import app.absentmotion.export.ExportSettings
import app.absentmotion.export.Exporter
import app.absentmotion.export.MediaStoreExport
import app.absentmotion.model.FrameRef
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.frameCount
import app.absentmotion.model.keyframes
import app.absentmotion.model.nestedHostTime
import app.absentmotion.model.ownTime
import app.absentmotion.model.pickedLabel
import app.absentmotion.model.shownFrame
import app.absentmotion.model.trimmedTo
import app.absentmotion.pc.engine.DesktopEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class FrameGridTest {
    private fun colour(frame: Int) = 0x202020 + (frame * 0x010307) % 0xC0C0C0
    private fun group(frames: Int = 40, fps: Int = 20, hostFps: Int = 20, host: String = "", inner: String = "", marks: String = "", end: Int = 1999, start: Int = 0, frame: String = ""): Scene {
        fun at(f: Int) = f * 1000 / fps
        val shapes = (0 until frames).joinToString("") { i -> """<shape id="${i + 10}" startTime="${at(i)}" endTime="${at(i + 1) - 1}" s=".rect" fillType="color"><transform><location value="100,100,0"/></transform><fillColor value="#ff%06x"/><property name="size" type="vec2" value="80,80"/></shape>""".format(colour(i)) }
        return Scene.parse("""<scene title="s" width="200" height="200" fps="$hostFps" totalTime="3000" bgcolor="#ff000000"><embedScene id="1" label="Hero" startTime="$start" endTime="$end" $host><transform><location value="100,100,0"/></transform>$frame<scene width="200" height="200" fps="$fps" totalTime="${at(frames) - 1}" $inner>$marks$shapes</scene></embedScene></scene>""")
    }
    private fun Scene.shown(): List<Int> { val layer = layers.single(); return (frameAt(layer.startTime)..frameAt(layer.endTime)).map { layer.shownFrame(frameTime(it).toDouble(), fps) } }
    private fun Scene.pick(frame: Int, at: Int, key: Boolean = true, play: FramePlay = FramePlay.Single) =
        update(1, frameTime(at), drawn = true) { it.withGridPick(frame, play, key, frameTime(at), fps) }
    private val Scene.keys get() = layers.single().keyframes(FrameRef)

    private val cases = listOf(
        "plain" to group(),
        "marks" to group(marks = """<bookmark t="300" name="Walk"/><bookmark t="700"/>"""),
        "trimmed" to group(host = """inTime="430""""),
        "late" to group(start = 337, end = 1861, host = """inTime="215""""),
        "faster" to group(frames = 80, host = """speed="2""""),
        "slower" to group(host = """speed="0.37" inTime="90""""),
        "odd speed" to group(frames = 80, host = """speed="1.7" inTime="333""""),
        "loop" to group(frames = 9, inner = """retime="loop""""),
        "blank" to group(frames = 12, inner = """retime="blank""""),
        "ends early" to group(frames = 12),
        "stretched loop" to group(frames = 9, inner = """retime="loop-stretch""""),
        "loop part" to group(frames = 12, inner = """retime="loop" retimeIn="100" retimeOut="400""""),
        "stretch" to group(frames = 17, inner = """retime="stretch""""),
        "freeze" to group(frames = 13, inner = """retime="freeze""""),
        "more frames" to group(frames = 60, fps = 30, hostFps = 24),
        "fewer frames" to group(frames = 24, fps = 12, hostFps = 30),
        "picked" to group(frame = """<frame value="7"/>"""),
        "part" to group(frame = """<frame value="3,1"/>""", marks = """<bookmark t="400"/>"""),
        "keys" to group(frame = """<frame><kf t="0.2" v="4,2"/><kf t="0.5" v="9" e="step 1 0"/><kf t="0.8" v="2" e="step 1 0"/></frame>"""),
        "moving keys" to group(frame = """<frame><kf t="0" v="0"/><kf t="1" v="30"/></frame>"""),
        "curved keys" to group(frame = """<frame><kf t="0.1" v="0"/><kf t="0.9" v="30" e="cubicBezier 0.6 0 0.2 1"/></frame>"""),
    )

    @Test fun aPickWithAKeyframeKeepsThePicturesBeforeIt() {
        for ((name, scene) in cases) {
            val before = scene.shown()
            for (at in listOf(0, 1, 2, 7, 13, 20, 31).filter { it in scene.frameAt(scene.layers.single().startTime)..scene.frameAt(scene.layers.single().endTime) }) for (play in FramePlay.entries) {
                val picked = scene.pick(5, at, play = play)
                val first = scene.frameAt(scene.layers.single().startTime)
                assertEquals("$name at $at", before.take(at - first), picked.shown().take(at - first))
                assertEquals("$name at $at", 5, picked.shown()[at - first])
                val later = scene.keys.count { it.t > (scene.frameEnd(at) - scene.layers.single().startTime) / (scene.layers.single().endTime - scene.layers.single().startTime).toFloat() }
                if (play == FramePlay.Single && later == 0) assertEquals("$name after $at", setOf(5), picked.shown().drop(at - first).toSet())
                if (scene.layers.single().element(FrameRef) == null) assertEquals("$name at $at", if (at > first) 2 else 1, picked.keys.size)
                else assertTrue("$name at $at", picked.keys.none { it.v.ownTime })
            }
        }
    }

    private fun moving(scene: Scene): Scene = Scene.parse(scene.node.toXml().replaceFirst("<shape id=\"10\"", """<shape id="9" startTime="0" endTime="4000" s=".rect" fillType="color"><transform><location><kf t="0" v="0,20,0"/><kf t="0.5" v="400,20,0"/></location></transform><fillColor value="#ffffffff"/><property name="size" type="vec2" value="20,20"/></shape><shape id="10""""))

    @Test fun beforeTheFirstPickTheGroupLooksAsIfNothingWasPicked() {
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            fun drawn(scene: Scene, frames: Iterable<Int>) = frames.map { f -> engine.setScene(scene, null); engine.render(scene.frameTime(f), 200, 200).let { p -> p.getRGB(0, 0, 200, 200, null, 0, 200).contentHashCode() } }
            for ((name, plain) in cases.filter { it.second.layers.single().element(FrameRef) == null }) {
                val scene = moving(plain)
                val at = scene.frameAt(1300)
                val before = (scene.frameAt(scene.layers.single().startTime)..scene.lastFrame).filter { it < at && it % 3 != 1 } + (at - 1)
                val whole = drawn(scene, before)
                for (play in FramePlay.entries) assertEquals("$name ${play.name}", whole, drawn(scene.pick(5, at, play = play), before))
                val held = scene.pick(5, at, key = false)
                assertEquals("$name after", drawn(held, listOf(at, at + 4)), drawn(scene.pick(5, at), listOf(at, at + 4)))
            }
        }
    }

    @Test fun takingTheOnlyPickAwayLeavesTheGroupAsItWas() {
        val scene = group()
        val picked = scene.pick(5, 20)
        val without = picked.update(1, scene.frameTime(20), drawn = true) { it.withKeyframeToggled(FrameRef, "0").withFrameHold() }
        assertEquals(scene.layers.single().node.toXml(), without.layers.single().node.toXml())
        val cleared = picked.update(1, scene.frameTime(5), drawn = true) { it.withoutKeyframes(FrameRef).withFrameHold() }
        assertEquals(scene.layers.single().node.toXml(), cleared.layers.single().node.toXml())
        val twice = picked.pick(9, 10).pick(2, 15)
        assertEquals(4, twice.keys.size)
        assertEquals(scene.shown().take(10) + List(5) { 9 } + List(5) { 2 } + List(5) { 5 }, twice.shown().take(25))
    }

    @Test fun aClipMadeLongerToTheLeftKeepsWhatItShowed() {
        val marks = """<bookmark t="400" name="Walk"/><bookmark t="800"/>"""
        for (scene in listOf(group(start = 500, end = 2499, marks = marks), group(start = 500, end = 2499, host = """inTime="200"""", marks = marks))) for (play in FramePlay.entries) {
            val picked = scene.pick(8, 30, play = play)
            fun longer(s: Scene) = Scene(s.node.copy(children = s.node.children.map { if (it.name == "embedScene") Layer(it).trimmedTo(0, 2499).node else it }))
            val root = File("..").canonicalFile
            DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
                fun seen(s: Scene) = (10..49).map { engine.setScene(s, null); engine.render(s.frameTime(it), 200, 200).getRGB(100, 100) }
                assertEquals(play.name, seen(longer(scene)).take(20) + seen(picked).drop(20), seen(longer(picked)))
            }
        }
    }

    @Test fun withoutTheSwitchAPickIsTheOldOne() {
        val whole = group().pick(5, 20, key = false)
        assertEquals(setOf(5), whole.shown().toSet())
        assertTrue(whole.keys.isEmpty())
        assertEquals("5.000000", whole.layers.single().element(FrameRef)!!["value"])
        assertEquals("5.000000,1.000000", group().pick(5, 20, key = false, play = FramePlay.Loop).layers.single().element(FrameRef)!!["value"])
        assertNull(group().layers.single().element(FrameRef))
    }

    @Test fun aFrameWithoutANamePlaysOnToTheEndOfItsPart() {
        assertEquals((30..39) + List(20) { 39 }, group(end = 2499).pick(30, 20, play = FramePlay.Once).shown().drop(20).take(30))
        assertEquals((36..39) + (36..39) + (36..39), group().pick(36, 20, play = FramePlay.Loop).shown().drop(20).take(12))
        val parted = group(marks = """<bookmark t="400" name="Walk"/>""")
        assertEquals(listOf(5, 6, 7, 5, 6, 7), parted.pick(5, 20, play = FramePlay.Loop).shown().drop(20).take(6))
    }

    @Test fun theEngineDrawsTheSameFrames() {
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            for ((name, scene) in cases) for (play in FramePlay.entries) {
                val picked = scene.pick(5, 13, play = play)
                engine.setScene(picked, null)
                val shown = picked.shown()
                val first = picked.frameAt(picked.layers.single().startTime)
                for (i in shown.indices step 3) if (first + i >= 13 || scene.layers.single().element(FrameRef) != null) assertEquals("$name ${play.name} frame ${first + i}", colour(shown[i]), engine.render(picked.frameTime(first + i), 200, 200).getRGB(100, 100) and 0xFFFFFF)
            }
        }
    }

    @Test fun theExportShowsTheFramesOfThePreview() = runBlocking {
        System.setProperty("am.exports", File("build/frame-grid-export").canonicalFile.also { it.deleteRecursively() }.path)
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            val exporter = Exporter(Desk.context, engine, MediaStoreExport(Desk.context))
            for ((name, play) in listOf("plain" to FramePlay.Single, "faster" to FramePlay.Once, "trimmed" to FramePlay.Loop, "blank" to FramePlay.Single)) {
                val scene = cases.toMap().getValue(name)
                val picked = scene.pick(5, 13, play = play)
                suspend fun drawn(s: Scene) = exporter.export(ExportKind.Sequence, s, ExportSettings(200, 20), 0, name) {}.uris.map { it.toFile()!! }.sortedBy { it.name }
                    .take(40).map { ImageIO.read(it).let { p -> p.getRGB(p.width / 2, p.height / 2) and 0xFFFFFF } }
                assertEquals(name, drawn(scene).take(13) + picked.shown().drop(13).map(::colour), drawn(picked))
            }
        } finally {
            engine.close()
        }
    }

    @Test fun theFilterListsPartsAndChanges() {
        val scene = Scene.parse("""<scene width="9" height="9" fps="10" totalTime="1999"><bookmark t="500" name="B"/><bookmark t="200" name="A"/><bookmark t="900"/>
            <shape id="2" startTime="300" endTime="1199"><transform><opacity><kf t="0" v="1"/><kf t="0.5" v="0"/></opacity></transform></shape></scene>""")
        assertEquals(List(20) { it }, scene.framesShown(FrameFilter.All))
        assertEquals(listOf(2, 5), scene.framesShown(FrameFilter.Named))
        assertEquals(listOf(0, 3, 7, 12), scene.framesShown(FrameFilter.Changes))
    }

    @Test fun aLongGroupIsPickedAtOnce() {
        val scene = group(frames = 5000, end = 249_999)
        assertEquals(5000, scene.layers.single().nested!!.frameCount)
        val from = System.nanoTime()
        val picked = scene.pick(3, 4900)
        val ms = (System.nanoTime() - from) / 1e6
        println("pick in 5000 frames: $ms ms")
        assertEquals(2, picked.keys.size)
        assertTrue("$ms ms", ms < 1000)
    }

    private fun ComposeUiTest.settle(ms: Long = 400) { mainClock.advanceTimeBy(ms); runBlocking { delay(30) }; mainClock.advanceTimeBy(100) }

    private fun ComposeUiTest.shot(name: String) {
        repeat(8) { runBlocking { delay(150) }; mainClock.advanceTimeBy(200) }
        ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", File("build/ui-shots").also { it.mkdirs() }.resolve("frame-grid-$name.png"))
    }

    private fun open(name: String, scene: Scene, width: Int = 1280, height: Int = 800, test: ComposeUiTest.(DeskAppState) -> Unit) {
        System.setProperty("am.data", File("build/frame-grid-$name-data").also { it.deleteRecursively() }.absolutePath)
        runSkikoComposeUiTest(size = Size(width.toFloat(), height.toFloat())) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(scene)
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            runOnIdle { app.editor!!.selectedId = 1; app.editor!!.frame = 20; app.editor!!.panel = EditorPanel.Frame }
            settle(600)
            test(app)
            runBlocking { app.closeEditor() }
            app.engine.close()
        }
    }

    @Test fun theGridPicksAndUndoesInOneStep() = open("pick", group(marks = """<bookmark t="100" name="Walk"/><bookmark t="1000" name="Sit"/>""")) { app ->
        val editor = app.editor!!
        val before = editor.scene
        onNodeWithText("21 / 40").assertExists()
        onNode(hasContentDescription("All frames") and hasClickAction()).performClick()
        settle()
        onNodeWithText("21 / 40").assertDoesNotExist()
        shot("open")
        onNode(hasContentDescription("Frame 21, Sit")).assertIsSelected()
        onNode(hasContentDescription("Frame 22")).performClick()
        settle()
        assertEquals(2, editor.scene.keys.size)
        assertEquals(before.shown().take(20), editor.scene.shown().take(20))
        assertEquals(setOf(21), editor.scene.shown().drop(20).toSet())
        onNode(hasContentDescription("Frame 22")).assertIsSelected()
        runOnIdle { editor.undo() }
        assertEquals(before, editor.scene)
        onNodeWithText("Create keyframe").performClick()
        settle()
        assertFalse(app.settings.frameKeys)
        onNode(hasContentDescription("Frame 23")).performClick()
        settle()
        assertEquals(setOf(22), editor.scene.shown().toSet())
        runOnIdle { editor.undo() }
        assertEquals(before, editor.scene)
        onNodeWithText("Single frame").performClick()
        settle()
        onNodeWithText("Loop").performClick()
        settle()
        onNode(hasContentDescription("Frame 23")).performClick()
        settle()
        assertEquals("22.000000,1.000000", editor.selected!!.element(FrameRef)!!["value"])
        runOnIdle { app.settings.frameKeys = true; editor.undo() }
        onNodeWithText("All frames").performClick()
        settle()
        onNodeWithText("Named parts").performClick()
        settle()
        onNode(hasContentDescription("Frame 22")).assertDoesNotExist()
        onNode(hasContentDescription("Frame 3, Walk")).assertExists()
        onNode(hasContentDescription("Show as list")).performClick()
        settle()
        shot("parts-list")
        assertTrue(app.settings.frameList)
        runOnIdle { app.settings.frameList = false }
        onNode(hasContentDescription("All frames") and hasClickAction()).performClick()
        settle()
        onNodeWithText("21 / 40").assertExists()
    }

    @Test fun aGroupOfFiveThousandFramesOpensAtOnce() = open("long", group(frames = 5000, end = 249_999)) { app ->
        val used = { System.gc(); Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) shr 20 } }
        val memory = used()
        val from = System.nanoTime()
        onNode(hasContentDescription("All frames") and hasClickAction()).performClick()
        settle()
        val ms = (System.nanoTime() - from) / 1_000_000
        val cells = onAllNodes(hasContentDescription("Frame ", substring = true)).fetchSemanticsNodes().size
        assertTrue("$cells cells", cells in 6..80)
        shot("5000")
        println("grid of 5000: $ms ms, $cells cells, ${used() - memory} MB more")
        assertTrue("$ms ms", ms < 3000)
        runOnIdle { app.editor!!.frame = 4000 }
        settle()
        onNode(hasContentDescription("Frame 4001")).assertIsSelected()
    }

    @Test fun theGridFitsEveryWindow() {
        for ((width, height) in listOf(900 to 560, 1024 to 700, 1280 to 800, 2200 to 1300)) open("$width", group(marks = """<bookmark t="100" name="Walk"/>"""), width, height) { app ->
            onNode(hasContentDescription("All frames") and hasClickAction()).performClick()
            settle()
            val places = listOf("Create keyframe", "Single frame", "All frames").map { onAllNodesWithText(it).onFirst().fetchSemanticsNode().boundsInRoot }
            places.forEach { assertTrue("$width: $it", it.right <= width && it.bottom <= height && it.width > 20) }
            val size = onNode(hasContentDescription("Size") and hasProgressBarRangeInfo(ProgressBarRangeInfo(96f, 48f..200f))).fetchSemanticsNode().boundsInRoot
            assertTrue("$width: $size", size.width > 40 && size.right <= width && size.bottom <= height)
            onNodeWithText("Single frame").performClick(); settle(); onNodeWithText("Play once").performClick(); settle()
            assertEquals(places.first(), onNodeWithText("Create keyframe").fetchSemanticsNode().boundsInRoot)
            shot("$width")
        }
    }

    private fun old(name: String) = when (name) {
        "still" -> """<frame value="7"/>"""
        "part" -> """<frame value="3,1"/>"""
        "once" -> """<frame value="9,2"/>"""
        "keys" -> """<frame><kf t="0.2" v="4,2"/><kf t="0.5" v="9" e="step 1 0"/><kf t="0.8" v="2" e="step 1 0"/></frame>"""
        "moving" -> """<frame><kf t="0" v="0"/><kf t="1" v="30"/></frame>"""
        else -> """<frame loop="repeat"><kf t="0.1" v="2,1"/><kf t="0.4" v="6" e="step 1 0"/><kf t="0.6" v="1,2" e="step 1 0"/></frame>"""
    }
    private val rates = listOf("" to "", """speed="1.7" inTime="333"""" to "", "" to """retime="loop"""", "" to """retime="blank"""", """inTime="120"""" to """retime="stretch" retimeIn="100" retimeOut="400"""")

    @Test fun picksOfEarlierVersionsAreReadAsBefore() {
        val seen = StringBuilder()
        for (name in listOf("still", "part", "once", "keys", "moving", "looped")) for ((host, inner) in rates) {
            val scene = group(host = host, inner = inner, frame = old(name), marks = """<bookmark t="400" name="Walk"/>""")
            val text = scene.node.toXml()
            assertEquals(text, Scene.parse(text).node.toXml())
            val layer = scene.layers.single()
            val track = app.absentmotion.model.LayerTrack(layer.nested!!.layers[3], layer.nested!!, listOf(layer to 20))
            seen.append(name).append(track.linearAudioWindow())
            for (ms in 0..1999 step 7) seen.append(track.timeAt(ms.toDouble(), true)).append(track.timeAt(ms + 0.4, false, false)).append(layer.shownFrame(ms.toDouble(), 20)).append(layer.pickedLabel(ms.toDouble())?.play)
            seen.append(layer.trimmedTo(0, 2999).node.toXml()).append(layer.trimmedTo(300, 1500).node.toXml())
            for (inside in listOf(0.0, 250.0, 900.0)) seen.append(layer.nestedHostTime(inside, 20))
        }
        assertEquals("0f46942526def4e9", java.security.MessageDigest.getInstance("SHA-256").digest(seen.toString().toByteArray()).joinToString("") { "%02x".format(it) }.take(16))
    }
}
