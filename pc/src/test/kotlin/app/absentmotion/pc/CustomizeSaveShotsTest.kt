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
            settings.projectToolOrder = DefaultToolOrder; settings.projectToolsHidden = emptySet()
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
                onNodeWithText(Strings.get(R.string.tools_gif)).performScrollTo().performClick()
                waitForIdle()
                assertTrue("gif" in settings.projectToolsHidden)
                shot("tools-in-a-project-gif-hidden")
            }
        } finally {
            settings.projectToolOrder = DefaultToolOrder; settings.projectToolsHidden = emptySet()
            Am.palette = before
        }
    }
}
