package app.absentmotion.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.ui.export.ExportIcons
import app.absentmotion.ui.home.BigButton
import app.absentmotion.ui.home.QuickDefault
import app.absentmotion.ui.home.QuickEditor
import app.absentmotion.ui.home.SettingsDrawer
import app.absentmotion.ui.home.TitleBar
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Palette
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class QuickDrawerShotsTest {
    init { System.setProperty("am.data", File("build/quick-drawer-data").absolutePath) }
    private val dir = File("build/ui-shots/quick").also { it.mkdirs() }
    private val looks = listOf("light" to Palette.AbsentMotion, "dark" to Palette.Dark)
    private val density = Density(2.625f)
    private fun phone(height: Int) = Size(412 * density.density, height * density.density)

    private fun ComposeUiTest.shot(name: String) =
        ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", dir.resolve("$name.png"))

    private fun each(block: (String) -> Unit) {
        val before = Am.palette
        try {
            for ((look, palette) in looks) { Am.palette = palette; block(look) }
        } finally {
            Am.palette = before
        }
    }

    @Test fun drawerShowsTheAppCardFirstAndTheCogAlways() {
        val settings = DeskAppState().settings
        var advanced = 0
        each { look ->
            settings.quickSettings = QuickDefault
            runSkikoComposeUiTest(size = phone(915), density = density) {
                setContent {
                    Box(Modifier.fillMaxSize().background(Color.Black)) { SettingsDrawer(settings, rememberDrawerState(DrawerValue.Open)) { advanced++ } }
                }
                waitForIdle()
                shot("drawer-default-$look")
                onNodeWithContentDescription("Open Settings").assertHasClickAction().performClick()
                runOnIdle { settings.quickSettings = listOf("theme", "app") }
                onNodeWithText("AbsentMotion").assertExists()
                onNodeWithContentDescription("Open Settings").assertHasClickAction()
            }
        }
        assertEquals(2, advanced)
        assertEquals(listOf("app", "theme"), settings.quickSettings)
    }

    @Test fun pretendDrawerRemovesAddsAndKeepsPreviewsQuiet() {
        val settings = DeskAppState().settings
        each { look ->
            settings.quickSettings = QuickDefault
            for ((form, height) in listOf("phone" to 915, "full" to 1300)) runSkikoComposeUiTest(size = phone(height), density = density) {
                setContent {
                    Column(Modifier.fillMaxSize().background(Am.SheetBg)) {
                        TitleBar("Customize quick settings", ExportIcons.Back, "Back", {})
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) { QuickEditor(settings) }
                        Row(Modifier.fillMaxWidth().background(Am.Card).padding(16.dp), Arrangement.spacedBy(12.dp)) {
                            BigButton("Reset", Modifier.weight(1f), primary = false, enabled = settings.quickSettings != QuickDefault) { settings.quickSettings = QuickDefault }
                            BigButton("Done", Modifier.weight(1f)) {}
                        }
                    }
                }
                waitForIdle()
                if (form == "full") {
                    shot("customize-default-$look")
                    assertEquals(QuickDefault.size - 1, onAllNodesWithContentDescription("Remove").fetchSemanticsNodes().size)
                    onAllNodesWithContentDescription("Add")[3].performClick()
                    onAllNodesWithContentDescription("Remove")[3].performClick()
                    waitForIdle()
                    val vibration = settings.vibration
                    onNodeWithContentDescription("Vibration").performClick()
                    onNodeWithContentDescription("Advanced settings").performClick()
                    assertEquals(vibration, settings.vibration)
                    shot("customize-changed-$look")
                } else shot("customize-phone-$look")
            }
            assertEquals(QuickDefault - "help" + "vibration", settings.quickSettings)
        }
    }
}
