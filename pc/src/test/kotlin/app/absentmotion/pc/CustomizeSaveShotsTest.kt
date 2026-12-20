package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import app.absentmotion.R
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.Strings
import app.absentmotion.ui.home.CustomizeQuickSheet
import app.absentmotion.ui.home.CustomizeToolsSheet
import app.absentmotion.ui.home.DefaultToolOrder
import app.absentmotion.ui.home.DefaultProjectToolOrder
import app.absentmotion.ui.home.QuickDefault
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Palette
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class CustomizeSaveShotsTest {
    init { System.setProperty("am.data", File("build/customize-save-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath) }
    private val dir = File("build/ui-shots/customize").also { it.mkdirs() }
    private val density = Density(2.625f)
    private val phone = Size(412 * density.density, 915 * density.density)

    private fun ComposeUiTest.shot(name: String) =
        ImageIO.write(onAllNodes(isRoot()).fetchSemanticsNodes().indices.last().let { onAllNodes(isRoot())[it] }.captureToImage().toAwtImage(), "png", dir.resolve("$name.png"))

    @Test fun quickSettingsSaveOnlyWithSaveAndAskBeforeLeaving() {
        val settings = DeskAppState().settings
        val before = Am.palette
        Am.palette = Palette.AbsentMotion
        try {
            settings.quickSettings = QuickDefault
            var closed = 0
            runSkikoComposeUiTest(size = phone, density = density) {
                setContent { CustomizeQuickSheet(settings) { closed++ } }
                waitForIdle()
                onAllNodesWithContentDescription(Strings.get(R.string.added_effect_remove))[1].performClick()
                waitForIdle()
                assertEquals(QuickDefault, settings.quickSettings)
                shot("quick-edited")
                onNodeWithContentDescription(Strings.get(R.string.home_back)).performClick()
                waitForIdle()
                onNodeWithText(Strings.get(R.string.quick_unsaved_title)).assertExists()
                shot("quick-leave-warning")
                onNodeWithText(Strings.get(R.string.discard)).performClick()
                waitForIdle()
                assertEquals(1, closed)
                assertEquals(QuickDefault, settings.quickSettings)
            }
            runSkikoComposeUiTest(size = phone, density = density) {
                setContent { CustomizeQuickSheet(settings) { closed++ } }
                waitForIdle()
                onNodeWithContentDescription(Strings.get(R.string.home_back)).performClick()
                waitForIdle()
                assertEquals(2, closed)
                onAllNodesWithContentDescription(Strings.get(R.string.added_effect_remove))[1].performClick()
                onNodeWithText(Strings.get(R.string.tools_save)).performClick()
                waitForIdle()
                assertEquals(3, closed)
                assertEquals(QuickDefault.size - 1, settings.quickSettings.size)
            }
        } finally {
            settings.quickSettings = QuickDefault
            Am.palette = before
        }
    }

    @Test fun projectTabShowsTheEditorToolsBoxAndAQuickSwipeDoesNotMoveATool() {
        val settings = DeskAppState().settings
        val before = Am.palette
        Am.palette = Palette.AbsentMotion
        try {
            settings.projectToolOrder = DefaultProjectToolOrder; settings.projectToolsHidden = emptySet()
            settings.toolOrder = DefaultToolOrder; settings.toolsHidden = emptySet()
            runSkikoComposeUiTest(size = phone, density = density) {
                setContent { CustomizeToolsSheet(settings) {} }
                waitForIdle()
                val grip = onNodeWithTag("grip-compress", useUnmergedTree = true)
                grip.performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(0f, 300f)); up() }
                waitForIdle()
                assertEquals(DefaultToolOrder, settings.toolOrder)
                onNodeWithText(Strings.get(R.string.tools_customize_project)).performClick()
                waitForIdle()
                onNodeWithContentDescription(Strings.get(R.string.add_tab_tools)).assertExists()
                shot("tools-in-a-project")
                val remove = Strings.get(R.string.added_effect_remove)
                onNodeWithContentDescription(remove + " " + Strings.get(R.string.tools_gif)).performClick()
                onNodeWithContentDescription(remove + " " + Strings.get(R.string.tools_merge)).performClick()
                waitForIdle()
                assertTrue(settings.projectToolsHidden.isEmpty())
                shot("tools-in-a-project-two-hidden")
                onNodeWithText(Strings.get(R.string.tools_save)).performClick()
                waitForIdle()
                assertEquals(setOf("gif", "merge"), settings.projectToolsHidden)
                onNodeWithText(Strings.get(R.string.done)).assertExists()
                fun middle(name: String) = onNodeWithContentDescription(name).fetchSemanticsNode().let { it.positionInRoot + androidx.compose.ui.geometry.Offset(it.size.width / 2f, it.size.height / 2f) }
                val from = middle(Strings.get(R.string.tools_gif))
                val to = middle(Strings.get(R.string.tools_compress))
                val anchor = onNodeWithText(Strings.get(R.string.tools_customize_page))
                val origin = anchor.fetchSemanticsNode().boundsInRoot.topLeft
                mainClock.autoAdvance = false
                anchor.performTouchInput { down(from - origin) }
                mainClock.advanceTimeBy(700)
                for (step in 1..16) {
                    anchor.performTouchInput { moveTo(from + (to - from) * (step / 16f) - origin) }
                    mainClock.advanceTimeBy(32)
                }
                shot("tools-in-a-project-dragging-in")
                anchor.performTouchInput { up() }
                mainClock.advanceTimeBy(1000)
                mainClock.autoAdvance = true
                waitForIdle()
                shot("tools-in-a-project-dropped")
                onNodeWithText(Strings.get(R.string.tools_save)).performClick()
                waitForIdle()
                assertEquals(setOf("merge"), settings.projectToolsHidden)
                assertEquals(DefaultProjectToolOrder.indexOf("compress"), app.absentmotion.ui.home.projectTools(settings, importer = true).indexOf("gif"))
                onNodeWithContentDescription(Strings.get(R.string.palette_add) + " " + Strings.get(R.string.tools_merge)).performClick()
                waitForIdle()
                onNodeWithText(Strings.get(R.string.discard)).performClick()
                waitForIdle()
                assertEquals(setOf("merge"), settings.projectToolsHidden)
                onNodeWithContentDescription(Strings.get(R.string.palette_add) + " " + Strings.get(R.string.tools_merge)).assertExists()
            }
        } finally {
            settings.projectToolOrder = DefaultProjectToolOrder; settings.projectToolsHidden = emptySet()
            Am.palette = before
        }
    }
}
