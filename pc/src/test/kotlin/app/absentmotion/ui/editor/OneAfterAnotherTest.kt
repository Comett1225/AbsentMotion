package app.absentmotion.ui.editor

import android.content.Desk
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.absentmotion.R
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.Strings
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.MultiSelect
import app.absentmotion.editor.chooseOrder
import app.absentmotion.editor.orderAdded
import app.absentmotion.editor.putInARow
import app.absentmotion.editor.startsTogether
import app.absentmotion.i18n.txt
import app.absentmotion.model.Scene
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class OneAfterAnotherTest {
    private val stack = """<shape id="1" label="Low" startTime="0" endTime="999" fillType="color" s=".rect"/>
<shape id="2" label="Middle" startTime="0" endTime="1999" fillType="color" s=".rect"/><shape id="3" label="High" startTime="0" endTime="499" fillType="color" s=".rect"/>"""

    private fun editor(name: String, body: String = "", tracks: Boolean = false, block: (EditorState) -> Unit) {
        System.setProperty("am.data", File("build/row-$name").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        SharedPreferences.named("settings").edit().remove("addInRowLayers").remove("addInRowTracks").apply()
        val app = DeskAppState()
        val style = if (tracks) """ timelineStyle="tracks"""" else ""
        val scene = Scene.parse("""<scene title="Row" width="1080" height="1920" fps="30" totalTime="1999" bgcolor="#ff000000"$style>$body</scene>""")
        val state = runBlocking { app.openNow(app.store.create(scene))!! }
        try { block(state) } finally {
            MultiSelect.clear()
            runBlocking { app.closeEditor() }
            app.engine.close()
        }
    }

    private fun EditorState.spans() = scene.layers.map { it.startTime to it.endTime }

    private fun EditorState.chooseAll() {
        MultiSelect.active = true
        MultiSelect.ids = scene.layers.mapTo(HashSet()) { it.id }
    }

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        val file = File("build/row-shots").also { it.mkdirs() }.resolve("$name.png")
        ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", file)
    }

    private val files by lazy {
        val dir = File("build/row-files").absoluteFile.also { it.mkdirs() }
        listOf(0xffe08a1e.toInt(), 0xff2e8b57.toInt()).mapIndexed { i, color ->
            val image = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until 48) for (x in 0 until 64) image.setRGB(x, y, color)
            dir.resolve("picture$i.png").also { ImageIO.write(image, "png", it) }
        } + listOf("test-video.mp4", "test-audio.m4a").map { File("../testdata/media/$it").canonicalFile }
    }

    private fun EditorState.pick(picked: List<File>) = runBlocking { addPictures(Desk.context, picked.map(Uri::fromFile)) }

    private fun EditorState.inOneRow() = scene.layers.zipWithNext().all { (a, b) -> b.startTime == a.endTime + 1 }

    @Test fun theChosenClipsLineUpInOneStepAndLockedOnesStay() = editor("choose", stack) { state ->
        state.chooseAll()
        val before = state.scene
        state.putInARow()
        assertEquals(listOf(0 to 999, 1000 to 2999, 3000 to 3499), state.spans())
        state.undo()
        assertEquals(before, state.scene)
        assertFalse(state.canUndo)
        for (id in 1L..3L) state.edit { it.update(id) { l -> l.copy(node = l.node.with("lock", "timing")) } }
        state.putInARow()
        assertEquals(before.layers.map { it.startTime to it.endTime }, state.spans())
        assertEquals(txt(R.string.layer_timing_locked_hint), state.historyNotes.last().text)
    }

    @Test fun picturesVideosAndSoundsStartTogetherInLayersAndFollowInTracksAsBefore() {
        editor("layers") { state ->
            state.pick(files)
            assertEquals(4, state.scene.layers.size)
            assertTrue(state.scene.startsTogether(state.scene.layers.map { it.id }))
            assertNull(state.settings.addInRow(false))
        }
        editor("tracks", tracks = true) { state ->
            state.pick(files)
            assertEquals(4, state.scene.layers.size)
            assertTrue(state.spans().toString(), state.inOneRow())
            assertNull(state.settings.addInRow(true))
        }
        editor("sounds", tracks = true) { state ->
            runBlocking { state.addSounds(Desk.context, List(2) { Uri.fromFile(files.last()) }) }
            assertEquals(2, state.scene.layers.size)
            assertTrue("sounds from the sound picker keep starting together", state.scene.startsTogether(state.scene.layers.map { it.id }))
        }
    }

    @Test fun aChoiceIsKeptForItsKindOfTimelineAndCanBeChangedAfterAdding() = editor("choice") { state ->
        state.pick(files.take(1))
        assertTrue("one file has nothing to choose", state.historyNotes.isEmpty())
        state.undo()
        state.historyNotes.clear()
        state.pick(files)
        val note = state.historyNotes.single()
        assertEquals(state.scene.layers.map { it.id }, note.added)
        val together = state.scene
        state.orderAdded(note.added, true)
        assertTrue(state.spans().toString(), state.inOneRow())
        assertEquals(true, state.settings.addInRow(false))
        assertNull(state.settings.addInRow(true))
        state.undo()
        assertEquals("one step back", together, state.scene)
        state.redo()
        state.orderAdded(note.added, false)
        assertEquals(together, state.scene)
        assertEquals(false, state.settings.addInRow(false))
        state.edit { s -> s.layers.fold(s) { acc, l -> acc.remove(l.id) } }
        state.chooseOrder(true)
        state.pick(files)
        assertTrue("the next files follow the choice", state.inOneRow())
    }

    private fun ComposeUiTest.tap(name: String) {
        onAllNodes(hasText(name) and hasClickAction()).onLast().performClick()
        mainClock.advanceTimeBy(600)
        waitForIdle()
    }

    private fun language(folder: String) {
        val load = Strings::class.java.getDeclaredMethod("load", File::class.java).apply { isAccessible = true }
        load.invoke(Strings, Strings.resDir().resolve("values/strings.xml"))
        if (folder.isNotEmpty()) load.invoke(Strings, Strings.resDir().resolve("$folder/strings.xml"))
    }

    @Test fun thePhoneBarKeepsItsButtonsAndTheMenuLinesClipsUp() {
        try {
            for (folder in listOf("values-de", "")) {
                language(folder)
                editor("bar", stack) { state ->
                    state.chooseAll()
                    runSkikoComposeUiTest(size = Size(320f * 2, 560f * 2), density = Density(2f)) {
                        setContent { Box(Modifier.fillMaxSize().background(Am.Panel)) { MultiBar(state, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(48.dp)) } }
                        shot("bar$folder")
                        onAllNodes(hasClickAction()).onFirst().performClick()
                        mainClock.advanceTimeBy(600)
                        shot("bar-menu$folder")
                        onAllNodes(hasText(Strings.get(R.string.structure_in_a_row)) and hasClickAction()).onLast().performScrollTo()
                        tap(Strings.get(R.string.structure_in_a_row))
                        assertEquals(listOf(0 to 999, 1000 to 2999, 3000 to 3499), state.spans())
                    }
                }
            }
        } finally { language("") }
    }

    @Test fun theComputerPanelHasATileForIt() = editor("tile", stack) { state ->
        state.chooseAll()
        runSkikoComposeUiTest(size = Size(300f * 2, 1500f * 2), density = Density(2f)) {
            setContent { Box(Modifier.fillMaxSize().background(Am.Panel)) { DeskMulti(state, Modifier.width(300.dp).fillMaxHeight()) } }
            shot("desk-tiles")
            tap("One after another")
            assertEquals(listOf(0 to 999, 1000 to 2999, 3000 to 3499), state.spans())
        }
    }

    @Test fun theNoteAfterAddingSwitchesBothWaysAndGoesWithItsLayers() {
        try {
            for (folder in listOf("values-de", "")) {
                language(folder)
                editor("note") { state ->
                    state.pick(files)
                    runSkikoComposeUiTest(size = Size(320f * 2, 200f * 2), density = Density(2f)) {
                        setContent { Box(Modifier.fillMaxSize().background(Am.PreviewBg)) { HistoryNotes(state, Modifier.align(Alignment.BottomCenter)) } }
                        mainClock.autoAdvance = false
                        mainClock.advanceTimeBy(600)
                        shot("note$folder")
                        fun press(label: Int) {
                            onAllNodes(hasText(Strings.get(label)) and hasClickAction()).onLast().performClick()
                            mainClock.advanceTimeBy(600)
                        }
                        press(R.string.structure_in_a_row)
                        assertTrue(state.inOneRow())
                        shot("note-row$folder")
                        press(R.string.structure_same_time)
                        assertTrue(state.scene.startsTogether(state.scene.layers.map { it.id }))
                        state.edit { s -> s.layers.fold(s) { acc, l -> acc.remove(l.id) } }
                        mainClock.advanceTimeBy(600)
                        assertTrue(state.historyNotes.isEmpty())
                    }
                }
            }
        } finally { language("") }
    }
}
