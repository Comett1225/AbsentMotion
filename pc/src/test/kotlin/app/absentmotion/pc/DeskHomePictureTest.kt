package app.absentmotion.pc

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.ui.home.EditorSettings
import app.absentmotion.ui.theme.Am
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class DeskHomePictureTest {
    private val shots = File("build/ui-shots/home-background").absoluteFile.also { it.deleteRecursively(); it.mkdirs() }

    private fun ComposeUiTest.capture(name: String): BufferedImage {
        mainClock.advanceTimeBy(800)
        waitForIdle()
        return onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage().also { ImageIO.write(it, "png", shots.resolve("$name.png")) }
    }

    private fun home(theme: String, name: String): Pair<Color, Color> {
        val app = DeskAppState()
        app.settings.theme = theme
        var seen = Color.Unspecified
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            setContent { DeskApp(app) }
            waitForIdle()
            val shot = capture(name)
            seen = Color(shot.getRGB(12, shot.height - 12))
        }
        return seen to Am.palette.HomeBg
    }

    private fun near(expected: Color, seen: Color) {
        val a = expected.toArgb(); val b = seen.toArgb()
        for (shift in listOf(16, 8, 0)) assertTrue("expected ${Integer.toHexString(a)} saw ${Integer.toHexString(b)}", abs((a shr shift and 255) - (b shr shift and 255)) <= 10)
    }

    @Test fun aPictureShowsBehindTheHomePagesAtTheChosenOpacityAndRemoveBringsThePlainBackgroundBack() {
        val saved = listOf("am.data", "am.pick").associateWith { System.getProperty(it) }
        val dir = File("build/home-picture").absoluteFile.also { it.deleteRecursively(); it.mkdirs() }
        val data = dir.resolve("data")
        System.setProperty("am.data", data.path)
        val red = Color(0xFFE01010)
        val original = dir.resolve("red.png").also { file ->
            ImageIO.write(BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until 64) for (y in 0 until 48) setRGB(x, y, red.toArgb()) }, "png", file)
        }
        try {
            val settings = DeskAppState().settings
            settings.theme = "Daylight"
            assertNull(settings.homePicture)
            System.setProperty("am.pick", original.path)
            runSkikoComposeUiTest(size = Size(900f, 1100f)) {
                setContent { Column { EditorSettings(settings) } }
                waitForIdle()
                onNodeWithText("Choose a picture").performClick()
                waitUntil(timeoutMillis = 5_000) { settings.homePicture != null }
                onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
                waitForIdle()
                assertEquals(50, settings.homePictureOpacity)
                capture("settings-row")
            }
            System.clearProperty("am.pick")
            val copy = settings.homePicture!!
            assertTrue(copy.isFile && copy.path.startsWith(data.path))
            original.delete()
            assertTrue(data.resolve("prefs/settings.properties").readText().contains("homePictureOpacity=50"))

            for ((theme, name) in listOf("Daylight" to "home-light", "Dark" to "home-dark")) {
                val again = DeskAppState().settings
                assertEquals(copy, again.homePicture)
                assertEquals(50, again.homePictureOpacity)
                val (seen, plain) = home(theme, name)
                near(Color(plain.red * 0.5f + red.red * 0.5f, plain.green * 0.5f + red.green * 0.5f, plain.blue * 0.5f + red.blue * 0.5f), seen)
            }

            runSkikoComposeUiTest(size = Size(900f, 1100f)) {
                setContent { Column { EditorSettings(settings) } }
                waitForIdle()
                onNodeWithText("Remove").performClick()
                waitForIdle()
            }
            assertNull(settings.homePicture)
            assertFalse(copy.exists())
            val (seen, plain) = home("Daylight", "home-removed")
            near(plain, seen)
        } finally {
            saved.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
        }
    }
}
