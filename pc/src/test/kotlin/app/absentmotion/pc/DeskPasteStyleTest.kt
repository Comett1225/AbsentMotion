package app.absentmotion.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.R
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.DeskBack
import app.absentmotion.desk.DeskWindow
import app.absentmotion.desk.Strings
import app.absentmotion.editor.MultiSelect
import app.absentmotion.editor.StyleClipboard
import app.absentmotion.editor.StylePart
import app.absentmotion.editor.StyleSnapshot
import app.absentmotion.editor.copySelected
import app.absentmotion.editor.deleteSelected
import app.absentmotion.model.MotionSlot
import app.absentmotion.model.Scene
import app.absentmotion.model.effects
import app.absentmotion.model.withAnimation
import app.absentmotion.ui.editor.LocalWide
import app.absentmotion.ui.editor.PasteStylePanel
import app.absentmotion.ui.editor.StylePasteHost
import app.absentmotion.ui.editor.Timeline
import app.absentmotion.ui.onboarding.ONBOARDING_DONE
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class DeskPasteStyleTest {
    private val shots = File("build/ui-shots/paste-style").also { it.mkdirs() }

    @After fun clear() {
        MultiSelect.clear()
        StyleClipboard.clear()
        DeskWindow.chrome = DeskWindow.Chrome()
    }

    private fun scene() = Scene.parse("""
        <scene title="Styles" width="640" height="360" fps="30" totalTime="3000" bgcolor="#ff1b1d27">
            <shape id="1" label="Source" startTime="0" endTime="3000" fillType="color" s=".rect" blending="screen">
                <transform><location value="120,180,0"/><opacity value="0.5"/></transform><fillColor value="#ffff3030"/>
                <property name="size" type="vec2" value="60,60"/>
                <border direction="outside" id="1"><color value="#ffffffff"/><size value="8"/></border>
                <effect id="absent.glow" hidden="false"><property name="radius" type="float" value="40"/></effect>
            </shape>
            <shape id="2" label="Target" startTime="0" endTime="3000" fillType="color" s=".rect">
                <transform><location value="320,180,0"/></transform><fillColor value="#ff3060ff"/><property name="size" type="vec2" value="60,60"/>
            </shape>
            <shape id="3" label="Third" startTime="0" endTime="3000" fillType="color" s=".rect">
                <transform><location value="520,180,0"/></transform><fillColor value="#ff30ff60"/><property name="size" type="vec2" value="60,60"/>
            </shape>
        </scene>
    """.trimIndent())

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        mainClock.advanceTimeBy(300)
        waitForIdle()
        ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("$name.png"))
    }

    @Test fun theEditMenuPastesEachPartAndAlightOptionsOntoChosenLayers() {
        System.setProperty("am.data", File("build/paste-style-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val app = DeskAppState()
        try {
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                app.settings.apply { onboarding = ONBOARDING_DONE; tutorialAsk = 0 }
                DeskWindow.chrome = DeskWindow.Chrome(end = 138f)
                setContent { DeskApp(app) }
                runBlocking { app.openNow(app.store.create(scene())) }
                waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
                mainClock.advanceTimeBy(800)
                val editor = app.editor!!
                val pasteStyle = Strings.get(R.string.menu_paste_style)
                fun inMenu(label: String): SemanticsNodeInteraction {
                    val nodes = onAllNodesWithText(label, substring = false)
                    return nodes[nodes.fetchSemanticsNodes().withIndex().filter { it.value.boundsInRoot.left in 1f..860f }.minBy { it.value.boundsInRoot.left }.index]
                }
                fun openPasteStyle() {
                    Thread.sleep(350)
                    onAllNodesWithContentDescription(Strings.get(R.string.desk_menu)).onFirst().performClick()
                    mainClock.advanceTimeBy(300)
                    onAllNodesWithText(Strings.get(R.string.history_edit), substring = false).onFirst().performMouseInput { moveTo(center) }
                    mainClock.advanceTimeBy(300)
                    inMenu(pasteStyle).performMouseInput { moveTo(center) }
                    mainClock.advanceTimeBy(300)
                }
                runOnIdle {
                    editor.selectedId = 1
                    editor.copySelected()
                    editor.deleteSelected()
                    editor.selectedId = 2
                }
                openPasteStyle()
                shot("edit-menu-paste-style")
                for (part in listOf(
                    R.string.style_color_fill,
                    R.string.style_border_shadow,
                    R.string.style_blending_opacity,
                    R.string.style_move_transform,
                    R.string.edit_panel_edit_text,
                    R.string.edit_panel_effects,
                    R.string.history_speed,
                )) onAllNodesWithText(Strings.get(part), substring = false).onFirst().assertExists()
                val fxNodes = onAllNodesWithText(Strings.get(R.string.edit_panel_effects), substring = false)
                val fxIndex = fxNodes.fetchSemanticsNodes().withIndex()
                    .filter { it.value.boundsInRoot.left in 300f..860f }.single().index
                fxNodes[fxIndex].performClick()
                mainClock.advanceTimeBy(500)
                runOnIdle {
                    assertEquals(listOf("absent.glow"), editor.scene.layer(2)!!.effects.map { it["id"] })
                    assertEquals("#ff3060ff", editor.scene.layer(2)!!.node.child("fillColor")!!["value"])
                    editor.undo()
                    assertTrue(editor.scene.layer(2)!!.effects.isEmpty())
                    MultiSelect.ids = setOf(2L, 3L)
                    MultiSelect.active = true
                }
                val beforeMulti = editor.scene
                openPasteStyle()
                onNodeWithText(Strings.get(R.string.style_options) + "…", substring = false).performClick()
                waitUntil(timeoutMillis = 5_000) { editor.stylePasteOpen }
                mainClock.advanceTimeBy(300)
                onNodeWithTag("paste-style-Effects").performClick()
                onNodeWithTag("paste-style-Transform").performClick()
                shot("edit-menu-paste-style-options")
                onNodeWithText(Strings.get(R.string.cancel).uppercase()).performClick()
                waitForIdle()
                runOnIdle {
                    assertEquals(beforeMulti, editor.scene)
                    assertFalse(StylePart.Effects in StyleClipboard.selection)
                    assertFalse(StylePart.Transform in StyleClipboard.selection)
                }
                openPasteStyle()
                onNodeWithText(Strings.get(R.string.style_options) + "…", substring = false).performClick()
                waitUntil(timeoutMillis = 5_000) { editor.stylePasteOpen }
                mainClock.advanceTimeBy(300)
                onNodeWithText(Strings.get(R.string.downloader_paste).uppercase()).performClick()
                mainClock.advanceTimeBy(500)
                val afterMulti = editor.scene
                runOnIdle {
                    for (id in listOf(2L, 3L)) {
                        val layer = editor.scene.layer(id)!!
                        assertEquals("#ffff3030", layer.node.child("fillColor")!!["value"])
                        assertEquals("screen", layer.node["blending"])
                        assertTrue(layer.node.child("border") != null)
                        assertEquals(beforeMulti.layer(id)!!.node.child("transform")?.child("location"), layer.node.child("transform")?.child("location"))
                        assertTrue(layer.effects.isEmpty())
                    }
                    editor.undo()
                    assertEquals(beforeMulti, editor.scene)
                    editor.redo()
                    assertEquals(afterMulti, editor.scene)
                }
                runBlocking { app.closeEditor() }
            }
        } finally { app.engine.close() }
    }

    @Test fun theTimelineMenuOpensAlightOptionsAndDirectPasteUsesRememberedSelection() {
        System.setProperty("am.data", File("build/paste-style-timeline").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val app = DeskAppState()
        val state = runBlocking { app.openNow(app.store.create(scene()))!! }
        try {
            runSkikoComposeUiTest(size = Size(1280f, 420f)) {
                setContent {
                    CompositionLocalProvider(LocalWide provides true) {
                        Box(Modifier.fillMaxSize().background(Am.TimelineBg)) {
                            Timeline(state, Modifier.fillMaxSize())
                            StylePasteHost(state)
                        }
                    }
                }
                runOnIdle { state.timelineZoom = 100f; state.selectedId = 1; state.copySelected(); state.selectedId = null }
                waitForIdle()
                val rows = state.scene.layers.asReversed().map { it.id }
                var at: Offset? = null
                for (y in 30..200 step 4) {
                    onRoot().performMouseInput { moveTo(Offset(300f, y.toFloat())); press(); release() }
                    waitForIdle()
                    if (state.selectedId == rows[1]) { at = Offset(300f, y.toFloat()); break }
                }
                val row = requireNotNull(at) { "no clip row for ${rows[1]}" }
                fun openOptions() {
                    onRoot().performMouseInput { moveTo(row); press(MouseButton.Secondary); release(MouseButton.Secondary) }
                    waitForIdle()
                    onNodeWithTag("timeline-paste-style-options").performClick()
                    waitForIdle()
                }
                val before = state.scene
                openOptions()
                onNodeWithTag("paste-style-Text").assertIsNotEnabled()
                onNodeWithTag("paste-style-ColorFill").performClick()
                onNodeWithTag("paste-style-Blending").performClick()
                onNodeWithTag("paste-style-Transform").performClick()
                onNodeWithTag("paste-style-Effects").performClick()
                onNodeWithTag("paste-style-Speed").performClick()
                shot("timeline-menu-parts")
                onNodeWithText(Strings.get(R.string.cancel).uppercase()).performClick()
                waitForIdle()
                assertEquals(before, state.scene)
                onRoot().performMouseInput { moveTo(row); press(MouseButton.Secondary); release(MouseButton.Secondary) }
                waitForIdle()
                onNodeWithText(Strings.get(R.string.menu_paste_style)).performClick()
                waitForIdle()
                val target = state.scene.layer(rows[1])!!
                assertTrue(target.node.child("border") != null)
                assertEquals("#ff3060ff", target.node.child("fillColor")!!["value"])
                assertNull(target.node["blending"])
                assertTrue(target.effects.isEmpty())
                runOnIdle {
                    state.selectedId = 1
                    state.copySelected()
                    assertTrue(StylePart.ColorFill in StyleClipboard.activeSelection())
                    assertTrue(StylePart.Effects in StyleClipboard.activeSelection())
                    DeskBack.back()
                }
            }
        } finally { app.engine.close() }
    }

    @Test fun compactPanelMatchesAlightSevenButtonsAndShowsAnimationsOnlyWhenPresent() {
        val animated = scene().withAnimation(1, MotionSlot.In, "fade", 300).layer(1)!!
        val snapshot = StyleSnapshot.capture(animated, emptyList())
        runSkikoComposeUiTest(size = Size(320f, 360f)) {
            var pasted = false
            setContent {
                Box(Modifier.background(Am.Field)) {
                    PasteStylePanel(
                        snapshot = snapshot,
                        selected = snapshot.defaultSelection(),
                        onToggle = {},
                        onBack = {},
                        onCancel = {},
                        onPaste = { pasted = true },
                    )
                }
            }
            for (part in listOf("ColorFill", "BorderShadow", "Blending", "Transform", "Effects", "Speed", "Motions")) {
                onNodeWithTag("paste-style-$part").assertIsDisplayed().assertIsEnabled()
            }
            onNodeWithTag("paste-style-Text").assertIsDisplayed().assertIsNotEnabled()
            onNodeWithText(Strings.get(R.string.downloader_paste).uppercase()).performClick()
            assertTrue(pasted)
        }
    }
}
