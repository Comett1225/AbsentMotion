package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.R
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.Strings
import app.absentmotion.model.Scene
import app.absentmotion.ui.onboarding.ONBOARDING_DONE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class DeskPackTileTest {
    @get:Rule val data = TemporaryFolder()

    @Test fun theOfficialPacksAreSquareTilesWithTheirLogosAndNames() {
        val previousData = System.getProperty("am.data")
        System.setProperty("am.data", data.root.absolutePath)
        try {
            runSkikoComposeUiTest(size = Size(1280f, 900f)) {
                val app = DeskAppState()
                app.settings.apply { onboarding = ONBOARDING_DONE; tutorialAsk = 0 }
                val scene = Scene.parse("""<scene width="320" height="240" fps="30" totalTime="1000"><shape id="1" startTime="0" endTime="1000" s=".rect"/></scene>""")
                setContent { DeskApp(app) }
                runBlocking { app.openNow(app.store.create(scene)); app.engine.awaitEffects() }
                runOnIdle { app.editor!!.selectedId = 1; app.editor!!.effectBrowserOpen = true }
                onNodeWithText(Strings.get(R.string.added_effect_category)).performClick()
                listOf("Toji Motion", "Ultra Motion").forEach { onNodeWithText(it).assertIsDisplayed() }
                waitUntil(timeoutMillis = 5_000) { listOf("Toji Motion", "Ultra Motion").all { onAllNodesWithContentDescription(it).fetchSemanticsNodes().isNotEmpty() } }
                File("build/shots").mkdirs()
                ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", File("build/shots/pack-tile.png"))
                listOf("Toji Motion", "Ultra Motion").forEach { name ->
                    val logos = onAllNodesWithContentDescription(name, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
                    assertTrue("$name square tile $logos", logos.any { kotlin.math.abs(it.width - it.height) < 2f && it.width > 60f })
                }
            }
        } finally {
            if (previousData == null) System.clearProperty("am.data") else System.setProperty("am.data", previousData)
        }
    }
}
