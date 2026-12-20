package app.absentmotion.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.DeskShortcuts
import app.absentmotion.desk.MenuKey
import app.absentmotion.desk.Shortcut
import app.absentmotion.desk.WheelDown
import app.absentmotion.desk.WheelUp
import app.absentmotion.desk.shortcutText
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopNative
import app.absentmotion.ui.editor.LocalWide
import app.absentmotion.ui.editor.DeskDrop
import app.absentmotion.ui.editor.Timeline
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class DeskWheelShortcutTest {
    init { DesktopNative.hashCode() }

    @Test fun ctrlAndWheelChordsAreSavedAndNamed() {
        val keys = listOf(MenuKey(Key.K, command = true, ctrl = true), MenuKey(WheelUp, command = false, shift = true), MenuKey(WheelDown))
        val map = mapOf(Shortcut.NextFrame to keys)
        assertEquals(map, DeskShortcuts.decode(DeskShortcuts.encode(map)))
        assertEquals("⌃⌘K", shortcutText(keys[0], mac = true))
        assertEquals("⇧Scroll up", shortcutText(keys[1], mac = true))
        assertEquals("Ctrl+Scroll down", shortcutText(keys[2], mac = false))
    }

    @Test fun aBoundWheelRunsItsActionInTheEditor() = runSkikoComposeUiTest(size = Size(1280f, 800f)) {
        System.setProperty("am.data", File("build/wheel-shortcut-data").also { it.deleteRecursively() }.absolutePath)
        DeskShortcuts.reload()
        val app = DeskAppState()
        try {
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse(File("../testdata/scenes/styles.xml").readText()))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            val editor = app.editor!!
            runOnIdle { editor.frame = 5 }
            DeskShortcuts.bind(Shortcut.NextFrame, MenuKey(WheelDown, command = false))
            DeskShortcuts.bind(Shortcut.PreviousFrame, MenuKey(WheelUp, command = false))
            onRoot().performMouseInput { moveTo(Offset(640f, 300f)); scroll(1f) }
            runOnIdle { assertEquals(6, editor.frame) }
            onRoot().performMouseInput { scroll(3f) }
            runOnIdle { assertEquals(9, editor.frame) }
            onRoot().performMouseInput { scroll(-2f) }
            runOnIdle { assertEquals(7, editor.frame) }
            DeskShortcuts.resetAll()
            onRoot().performMouseInput { moveTo(Offset(640f, 300f)); scroll(2f) }
            runOnIdle { assertEquals(7, editor.frame) }
        } finally {
            DeskShortcuts.resetAll()
            runBlocking { app.closeEditor() }
            app.engine.close()
        }
    }

    @Test fun autoScrollOffLeavesTheTimelineWhereItIs() {
        System.setProperty("am.data", File("build/timeline-autoscroll-data").also { it.deleteRecursively() }.absolutePath)
        val app = DeskAppState()
        val id = app.store.create(Scene.parse(File("../testdata/scenes/styles.xml").readText()))
        val state = runBlocking { app.openNow(id)!! }
        try {
            runSkikoComposeUiTest(size = Size(1280f, 300f)) {
                setContent {
                    CompositionLocalProvider(LocalWide provides true) {
                        Box(Modifier.fillMaxSize().background(Am.TimelineBg)) { Timeline(state, Modifier.fillMaxSize()) }
                    }
                }
                runOnIdle { state.timelineZoom = 4000f }
                val at = Offset(700f, 100f)
                val start = DeskDrop.frameAt(at)!!
                runOnIdle { state.settings.timelineAutoScroll = false; state.frame = state.scene.lastFrame }
                runOnIdle { assertEquals(start, DeskDrop.frameAt(at)) }
                runOnIdle { state.settings.timelineAutoScroll = true; state.frame = state.scene.lastFrame - 1 }
                runOnIdle { assertNotEquals(start, DeskDrop.frameAt(at)) }
            }
        } finally {
            state.settings.timelineAutoScroll = true
            runBlocking { app.closeEditor() }
            app.engine.close()
        }
    }
}
