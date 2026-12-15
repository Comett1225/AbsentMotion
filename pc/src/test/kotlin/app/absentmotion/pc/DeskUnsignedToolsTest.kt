package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.library.AppSettings
import app.absentmotion.pc.engine.DesktopNative
import app.absentmotion.tools.custom.ToolVerification
import app.absentmotion.ui.home.SettingsPage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

class DeskUnsignedToolsTest {
    init { DesktopNative.hashCode() }

    @OptIn(ExperimentalTestApi::class)
    @Test fun theSwitchAsksFirstThenToolsCanBeAddedFromAFile() = runSkikoComposeUiTest(size = Size(1280f, 800f)) {
        val dir = File("build/unsigned-tools").absoluteFile.also { it.deleteRecursively(); it.mkdirs() }
        val app = DeskAppState()
        app.settings.allowUnsignedTools = false
        try {
            setContent { DeskApp(app) }
            fun settle() { mainClock.advanceTimeBy(800); waitForIdle() }
            fun shot(name: String) = ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", dir.resolve("$name.png"))
            settle()
            assertFalse(onAllNodesWithText("Add from file").fetchSemanticsNodes().isNotEmpty())
            runOnIdle { app.openSettings(SettingsPage.Updates) }
            settle()
            onNodeWithText("Allow unsigned tools").performClick()
            settle()
            assertFalse(ToolVerification.off)
            assertTrue(onAllNodesWithText("Allow unsigned tools?").fetchSemanticsNodes().isNotEmpty())
            shot("1-warning")
            onAllNodesWithText("Allow").filter(hasClickAction()).onFirst().performClick()
            settle()
            assertTrue(ToolVerification.off)
            assertTrue(AppSettings(app.context).allowUnsignedTools)
            shot("2-switch-on")
            runOnIdle { app.settingsOpen = false }
            settle()
            onAllNodesWithText("Tools").filter(hasClickAction()).onFirst().performClick()
            settle()
            onNodeWithText("Add from file").performScrollTo()
            settle()
            shot("3-tools-add-from-file")
            runOnIdle { app.openSettings(SettingsPage.Updates) }
            settle()
            onNodeWithText("Allow unsigned tools").performClick()
            settle()
            assertFalse(ToolVerification.off)
        } finally {
            app.settings.allowUnsignedTools = false
        }
    }
}
