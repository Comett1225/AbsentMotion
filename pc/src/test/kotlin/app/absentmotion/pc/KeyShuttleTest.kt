package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.Judge
import app.absentmotion.audio.DeskOutput
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.DeskKeys
import app.absentmotion.desk.DeskOs
import app.absentmotion.desk.DeskShortcuts
import app.absentmotion.desk.MenuKey
import app.absentmotion.desk.Shortcut
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.MultiSelect
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.PlaybackLoop
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

private fun shape(id: Int, extra: String = "", inner: String = "", at: String = "200,200,0", size: Int = 60, color: String = "#ffffffff", start: Int = 0, end: Int = 2999) =
    """<shape id="$id" startTime="$start" endTime="$end" fillType="color" s=".rect" $extra><fillColor value="$color"/><transform><location value="$at"/></transform><property name="size" type="vec2" value="$size,$size"/>$inner</shape>"""

private const val SPIN = """<transform><location><kf t="0" v="100,100,0"/><kf t="1" v="300,140,0"/></location><rotation><kf t="0" v="0"/><kf t="1" v="180"/></rotation></transform>"""

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class KeyShuttleTest {
    private var opened: DeskAppState? = null

    private fun data(name: String) {
        System.setProperty("am.data", File("build/keys-$name").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        DeskShortcuts.reload()
    }

    private fun scene(layers: String) = Scene.parse("""<scene title="Keys" width="400" height="400" fps="30" totalTime="2999" bgcolor="#ff202020">$layers</scene>""")

    private fun open(name: String, layers: String = shape(1)): EditorState {
        data(name)
        val desk = DeskAppState().also { opened = it }
        return runBlocking { desk.openNow(desk.store.create(scene(layers)))!! }
    }

    @After fun close() {
        MultiSelect.clear()
        DeskKeys.releaseAll()
        DeskShortcuts.resetAll()
        opened?.engine?.close()
    }

    private fun event(key: Key, down: Boolean, command: Boolean = false) =
        KeyEvent(key, if (down) KeyEventType.KeyDown else KeyEventType.KeyUp, isMetaPressed = command && DeskOs.mac, isCtrlPressed = command && !DeskOs.mac)

    private fun press(key: Key, command: Boolean = false, held: Int = 0): Boolean {
        val handled = DeskKeys.handle(opened!!, event(key, true, command))
        repeat(held) { DeskKeys.handle(opened!!, event(key, true, command)) }
        DeskKeys.handle(opened!!, event(key, false, command))
        return handled
    }

    @Test fun commaAndPeriodPlayWithNothingSelectedAndNudgeOtherwise() {
        val state = open("shuttle", shape(1, start = 300, end = 1999))
        state.settings.playbackSpeed = 4
        fun now() = state.shuttle to state.playing
        press(Key.Period, held = 8)
        assertEquals(4 to true, now())
        assertNull(state.shuttleLabel)
        press(Key.Period)
        assertEquals("1.5×", state.shuttleLabel)
        press(Key.Period)
        press(Key.Period)
        assertEquals(8 to true, now())
        assertEquals("2×", state.shuttleLabel)
        press(Key.Comma)
        assertEquals(-4 to true, now())
        assertEquals("-1×", state.shuttleLabel)
        press(Key.Comma, held = 8)
        press(Key.Comma)
        press(Key.Comma)
        assertEquals("-2×", state.shuttleLabel)
        press(Key.Spacebar)
        assertEquals(0 to false, now())
        press(Key.Spacebar)
        assertEquals(0 to true, now())
        assertEquals(4, state.playQuarters)
        press(Key.Period)
        assertEquals(6 to true, now())
        state.playing = false
        state.settings.playbackSpeed = 1
        press(Key.Spacebar)
        press(Key.Period)
        assertEquals(4 to true, now())
        assertEquals(1, state.settings.playbackSpeed)
        state.playing = false
        state.settings.playbackSpeed = 4
        press(Key.Period)
        state.playing = false
        assertEquals(0 to false, now())
        state.selectedId = 1L
        press(Key.Period, held = 2)
        assertEquals(0 to false, now())
        assertEquals(400, state.scene.layer(1L)!!.startTime)
    }

    @Test fun aKeyTheUserPutOnAnotherActionBeatsTheNewDefault() {
        data("custom")
        val b = MenuKey(Key.B, command = false)
        assertEquals(Shortcut.Split, DeskShortcuts.find(b))
        android.content.SharedPreferences.named("desk").edit().putString("shortcuts", DeskShortcuts.encode(mapOf(Shortcut.GraphEditor to listOf(b)))).apply()
        DeskShortcuts.reload()
        assertEquals(Shortcut.GraphEditor, DeskShortcuts.find(b))
        assertFalse(b in DeskShortcuts.keys(Shortcut.Split))
        assertFalse(Shortcut.Split in DeskShortcuts.custom)
        DeskShortcuts.reset(Shortcut.GraphEditor)
        assertEquals(Shortcut.Split, DeskShortcuts.find(b))
        DeskShortcuts.bind(Shortcut.GraphEditor, b)
        assertEquals(Shortcut.GraphEditor, DeskShortcuts.find(b))
    }

    private val video = File("../testdata/media/test-video.mp4").canonicalFile
    private val sound: File by lazy {
        File("build/keys-tone.wav").absoluteFile.also {
            if (!it.isFile) check(ProcessBuilder(Judge.ffmpeg, "-nostdin", "-y", "-v", "error", "-f", "lavfi", "-i", "aevalsrc=0.25*sin(2*PI*440*t):s=48000:d=12", it.path).start().waitFor() == 0)
        }
    }

    private fun everything(): String {
        val shake = """<effect id="absent.autoshake"><property name="magnitude" type="float" value="30"/><property name="frequency" type="float" value="4"/></effect>"""
        val follow = """<effect id="absent.movealongpath"><property name="progress" type="float"><kf t="0" v="0"/><kf t="1" v="1"/></property></effect>"""
        return listOf(
            """<shape id="1" startTime="0" endTime="2999" fillType="media" fillVideo="${video.absolutePath}" inTime="0" outTime="3000" mediaFillMode="fill" s=".rect"><transform><location value="200,200,0"/></transform><property name="size" type="vec2" value="400,400"/></shape>""",
            """<shape id="2" startTime="0" endTime="2999" fillType="color" s=".rect"><fillColor value="#ffff0000"/>$SPIN<property name="size" type="vec2" value="80,80"/></shape>""",
            shape(3, """parent="2"""", at = "60,0,0", size = 30, color = "#ff00ff00"),
            shape(4, size = 120, at = "100,300,0", color = "#ff0000ff"),
            shape(5, """clippingMask="true"""", """<effect id="absent.displacementmap"/>""", at = "130,300,0", size = 120, color = "#ffffff00"),
            """<embedScene id="6" startTime="0" endTime="2999"><transform><location value="200,200,0"/></transform><scene width="400" height="400" fps="30" totalTime="2999">${shape(61, inner = shake, at = "300,300,0", color = "#ff00ffff")}${shape(62, """parent="61"""", at = "0,-60,0", size = 20)}</scene></embedScene>""",
            shape(7, at = "300,80,0", color = "#ffff00ff"),
            shape(8, """parent="2" lock="timing"""", at = "-70,0,0", size = 20, color = "#ffff8800"),
            shape(9, """parent="2"""", at = "0,70,0", size = 20, color = "#ff8800ff", start = 2000),
            shape(11, at = "90,90,0", size = 90, color = "#ff808080"),
            shape(12, inner = follow, size = 24, color = "#ff000000"),
            """<shape id="13" startTime="0" endTime="2999" fillType="color" s=".rect" genIn="a spin 2000"><fillColor value="#ff00aa55"/><transform><location value="360,360,0"/><rotation><kf t="0" v="0" gen="in"/><kf t="0.66" v="80" gen="in"/></rotation></transform><property name="size" type="vec2" value="50,50"/></shape>""",
            """<audio id="10" startTime="0" endTime="2999" src="${android.net.Uri.fromFile(sound)}" inTime="0" outTime="3000"/>""",
        ).joinToString("")
    }

    private fun pictures(state: EditorState, name: String) = listOf(0, 700, 1466, 1500, 1533, 2100, 2966).associateWith { time ->
        val file = File("build/keys-pictures/$name-$time.png").absoluteFile.also { it.parentFile.mkdirs(); it.delete() }
        assertTrue(runBlocking { opened!!.engine.stillPng(state.scene, time, 400, 400, file) })
        file.readBytes()
    }

    @Test fun bWithNothingSelectedCutsEverythingAsOneStepAndThePictureStays() {
        val state = open("cut", everything())
        val before = state.scene
        val whole = pictures(state, "before")
        state.frame = 45
        assertTrue(press(Key.B))
        val cut = state.scene
        assertNull(state.selectedId)
        assertFalse(MultiSelect.active)
        assertEquals(before.layers.size + 11, cut.layers.size)
        val second = cut.layers.filter { it.startTime == 1500 }.associateBy { it.node["noiseId"]!!.toLong() }
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L, 6L, 7L, 10L, 11L, 12L, 13L), second.keys)
        assertEquals("${second.getValue(11L).id}", second.getValue(12L).node["pathLayer"])
        assertEquals("11", cut.layer(12L)!!.node["pathLayer"])
        assertEquals("${second.getValue(2L).id}", second.getValue(3L).node["parent"])
        assertEquals("2", cut.layer(3L)!!.node["parent"])
        assertEquals("2", cut.layer(8L)!!.node["parent"])
        assertEquals("${second.getValue(2L).id}", cut.layer(9L)!!.node["parent"])
        assertEquals(2999, cut.layer(8L)!!.endTime)
        val after = pictures(state, "after")
        for ((time, picture) in whole) assertArrayEquals("the picture at $time ms", picture, after.getValue(time))
        state.undo()
        assertEquals(before, state.scene)
        assertFalse(state.canUndo)
        state.redo()
        assertFalse(press(Key.B, command = true))
        assertEquals(cut.layers.size, state.scene.layers.size)
        state.frame = 70
        assertTrue(press(Key.B, command = true))
        assertEquals(cut.layers.size + 12, state.scene.layers.size)
    }

    @Test fun nothingUnderThePlayheadLeavesNoUndoStep() {
        val state = open("cut-nothing", shape(1, start = 1000, end = 1999) + shape(2, """lock="all""""))
        state.frame = 10
        assertFalse(press(Key.B))
        assertFalse(state.canUndo)
        state.frame = 45
        state.selectedId = 1L
        press(Key.B)
        assertEquals(3, state.scene.layers.size)
    }

    @Test fun thePlayheadRunsBothWaysAndStopsOrLoopsAtTheEnds() {
        data("loop")
        runSkikoComposeUiTest(size = Size(200f, 200f)) {
            val desk = DeskAppState().also { opened = it }
            val state = runBlocking { desk.openNow(desk.store.create(scene(shape(1))))!! }
            state.settings.playbackSpeed = 4
            state.settings.loopingPlay = false
            setContent { PlaybackLoop(state) }
            mainClock.autoAdvance = false
            fun run(ms: Long) = mainClock.advanceTimeBy(ms)
            fun moved(direction: Int, presses: Int): Int {
                runOnIdle { state.playing = false }
                run(100)
                runOnIdle { state.frame = 45; repeat(presses) { state.shuttle(direction) } }
                run(100)
                val from = state.frame
                run(500)
                return state.frame - from
            }
            for ((presses, frames) in listOf(1 to 15, 2 to 22, 3 to 30)) {
                moved(1, presses).let { assertTrue("forwards, $presses presses moved $it", abs(it - frames) <= 2) }
                moved(-1, presses).let { assertTrue("backwards, $presses presses moved $it", abs(it + frames) <= 2) }
            }
            runOnIdle { state.playing = false }
            run(100)
            runOnIdle { state.frame = 5; state.shuttle(-1) }
            run(600)
            assertEquals(0, state.frame)
            assertFalse(state.playing)
            assertEquals(0, state.shuttle)
            runOnIdle { state.shuttle(-1) }
            run(200)
            assertEquals(0, state.frame)
            assertFalse(state.playing)
            runOnIdle { state.settings.loopingPlay = true; state.shuttle(-1) }
            run(500)
            assertTrue("${state.frame}", state.playing && state.frame in 70..state.scene.lastFrame)
            runOnIdle { state.shuttle(1) }
            run(1000)
            assertTrue("${state.frame}", state.playing && state.shuttle == 4)
            runOnIdle { state.frame = 20 }
            run(100)
            assertFalse(state.playing)
            assertEquals(20, state.frame)
        }
    }

    @Test fun fasterPlaybackIsHeardAndTheClocksStayTogether() {
        data("fast-sound")
        val heard = java.util.concurrent.atomic.AtomicLong()
        val rising = java.util.concurrent.atomic.AtomicLong()
        var last = 0f
        DeskOutput.capture = { block, frames ->
            for (i in 0 until frames) { val v = block[2 * i]; if (last < 0f && v >= 0f) rising.incrementAndGet(); last = v }
            heard.addAndGet(frames.toLong())
        }
        try {
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                val desk = DeskAppState().also { opened = it }
                setContent { DeskApp(desk) }
                val tone = android.net.Uri.fromFile(sound)
                val state = runBlocking { desk.openNow(desk.store.create(Scene.parse("""<scene title="Fast" width="640" height="360" totalTime="11999" fps="30" bgcolor="#ff000000"><audio id="1" startTime="0" endTime="11999" src="$tone"/></scene>""")))!! }
                state.settings.playbackSpeed = 4
                waitUntil(timeoutMillis = 30_000) { desk.engine.frame != null }
                mainClock.advanceTimeBy(1000)
                Thread.sleep(300)
                for ((presses, speed) in listOf(2 to 1.5, 3 to 2.0)) {
                    mainClock.autoAdvance = false
                    heard.set(0)
                    rising.set(0)
                    runOnIdle { state.frame = 15; repeat(presses) { state.shuttle(1) } }
                    repeat(60) { mainClock.advanceTimeByFrame(); Thread.sleep(25) }
                    val frame = state.frame
                    val samples = heard.get()
                    val hz = rising.get() * DeskOutput.nativeRate.toDouble() / samples
                    val played = (frame - 15) / 30.0
                    val output = samples * speed / DeskOutput.nativeRate
                    println("[keys] ${speed}x: ${"%.0f".format(hz)} Hz from a 440 Hz tone, picture ${"%.2f".format(played)} s, sound ${"%.2f".format(output)} s")
                    runOnIdle { state.playing = false }
                    repeat(5) { mainClock.advanceTimeByFrame() }
                    mainClock.autoAdvance = true
                    assertEquals(440 * speed, hz, 440 * speed * 0.06)
                    assertEquals(output, played, 0.35)
                }
            }
        } finally {
            DeskOutput.capture = null
        }
    }
}
