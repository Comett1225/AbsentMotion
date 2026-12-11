package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.DeskKeys
import app.absentmotion.desk.DeskShortcuts
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.MultiSelect
import app.absentmotion.model.Scene
import app.absentmotion.model.effects
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class QuickEffectsPaletteTest {
    @Test fun quickEffectsSearchesAppliesTracksRecentsAndSupportsKeepOpen() {
        val dir = File("build/quick-effects-data").also { it.deleteRecursively(); it.mkdirs() }
        System.setProperty("am.data", dir.absolutePath)
        DeskShortcuts.reload()
        val app = DeskAppState()
        try {
            val id = app.store.create(Scene.parse(File("../testdata/scenes/styles.xml").readText()))
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                setContent { DeskApp(app) }
                runBlocking { app.openNow(id) }
                waitUntil(timeoutMillis = 30_000) { app.engine.frame != null && app.engine.effects.value.definitions.isNotEmpty() }
                val editor = app.editor!!
                val layerId = editor.scene.layers.last().id
                runOnIdle {
                    editor.selectedId = layerId
                    editor.quickEffectsOpen = true
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Quick Effects").fetchSemanticsNodes().isNotEmpty() }
                onNodeWithTag("quick-effects-input").performTextInput("Gaussian Blur")
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Gaussian Blur").fetchSemanticsNodes().isNotEmpty() }
                onNodeWithTag("quick-effects-input").performKeyInput { pressKey(Key.Enter) }
                waitForIdle()
                runOnIdle {
                    assertFalse(editor.quickEffectsOpen)
                    assertEquals(EditorPanel.Effects, editor.panel)
                    assertTrue(editor.scene.layer(layerId)!!.effects.any { it["id"]?.contains("blur", ignoreCase = true) == true })
                }

                runOnIdle { editor.quickEffectsOpen = true }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Recent").fetchSemanticsNodes().isNotEmpty() }
                System.getenv("AM_SHOT_OUT")?.let { out -> javax.imageio.ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(out)) }
                onNodeWithTag("quick-effects-keep-open").performClick()
                onNodeWithTag("quick-effects-input").performTextInput("Vignette")
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Vignette").fetchSemanticsNodes().isNotEmpty() }
                val beforeCount = editor.scene.layer(layerId)!!.effects.size
                onNodeWithTag("quick-effects-input").performKeyInput { pressKey(Key.Enter) }
                waitForIdle()
                runOnIdle {
                    assertTrue(editor.quickEffectsOpen)
                    assertEquals(beforeCount + 1, editor.scene.layer(layerId)!!.effects.size)
                }
                onNodeWithTag("quick-effects-input").performKeyInput { pressKey(Key.Escape) }
                waitForIdle()
                runOnIdle { assertFalse(editor.quickEffectsOpen) }
            }
        } finally {
            MultiSelect.clear()
            DeskKeys.releaseAll()
            DeskShortcuts.resetAll()
            runBlocking { app.closeEditor() }
            app.engine.close()
        }
    }
}
