package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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
                val packs = listOf("Toji Motion", "Ultra Motion", "AE")
                packs.forEach { onNodeWithText(it).assertIsDisplayed() }
                assertTrue(onAllNodesWithText("AE Studio").fetchSemanticsNodes().isEmpty())
                assertTrue(onAllNodesWithText("AE Compositor").fetchSemanticsNodes().isEmpty())
                assertTrue(onAllNodesWithText("AE Classic").fetchSemanticsNodes().isEmpty())
                waitUntil(timeoutMillis = 5_000) { packs.all { onAllNodesWithContentDescription(it).fetchSemanticsNodes().isNotEmpty() } }
                File("build/shots").mkdirs()
                ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", File("build/shots/pack-tile.png"))
                packs.forEach { name ->
                    val logos = onAllNodesWithContentDescription(name, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
                    assertTrue("$name square tile $logos", logos.any { kotlin.math.abs(it.width - it.height) < 2f && it.width > 60f })
                }
            }
        } finally {
            if (previousData == null) System.clearProperty("am.data") else System.setProperty("am.data", previousData)
        }
    }

    @Test fun anAddedOfficialPackFolderCarriesThePackName() {
        val previousData = System.getProperty("am.data")
        System.setProperty("am.data", data.root.absolutePath)
        val pack = data.newFile("ae-bundle.abmfx")
        ZipOutputStream(pack.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("tint.json"))
            zip.write("""{"id":"tint","name":"Studio Tint","author":"Studio FX","category":"color","params":[],"sksl":"uniform shader image; half4 main(float2 p) { return image.eval(p) * half4(1, 0.5, 1, 1); }"}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("shift.json"))
            zip.write("""{"id":"shift","name":"Compositor Shift","author":"Compositor FX","category":"color","params":[],"sksl":"uniform shader image; half4 main(float2 p) { return image.eval(p) * half4(0.5, 1, 1, 1); }"}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("fade.json"))
            zip.write("""{"id":"fade","name":"Classic Fade","author":"Classic FX","category":"color","params":[],"sksl":"uniform shader image; half4 main(float2 p) { return image.eval(p) * half4(1, 1, 0.5, 1); }"}""".toByteArray())
            zip.closeEntry()
        }
        System.setProperty("am.pick", pack.absolutePath)
        try {
            runSkikoComposeUiTest(size = Size(1280f, 900f)) {
                val app = DeskAppState()
                app.settings.apply { onboarding = ONBOARDING_DONE; tutorialAsk = 0 }
                val scene = Scene.parse("""<scene width="320" height="240" fps="30" totalTime="1000"><shape id="1" startTime="0" endTime="1000" s=".rect"/></scene>""")
                setContent { DeskApp(app) }
                runBlocking { app.openNow(app.store.create(scene)); app.engine.awaitEffects() }
                runOnIdle { app.editor!!.selectedId = 1; app.editor!!.effectBrowserOpen = true }
                onNodeWithText(Strings.get(R.string.added_effect_category)).performClick()
                onNodeWithText(Strings.get(R.string.added_effect_card)).performClick()
                val added = {
                    val slugs = app.engine.effects.value.definitions.map { it.addedCreator }.toSet()
                    "studio-fx" in slugs && "compositor-fx" in slugs && "classic-fx" in slugs
                }
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(Strings.get(R.string.added_effect_pack_question)).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText(Strings.get(R.string.added_effect_pack_add)).performClick()
                waitUntil(timeoutMillis = 10_000) { added() }
                onNodeWithText("AE").performClick()
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Studio Tint").fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText("Studio Tint").assertIsDisplayed()
                onNodeWithText("Compositor Shift").assertIsDisplayed()
                onNodeWithText("Classic Fade").assertIsDisplayed()
                onNodeWithText("AE").assertIsDisplayed()
                assertTrue(onAllNodesWithText("Studio FX").fetchSemanticsNodes().isEmpty())
                assertTrue(onAllNodesWithText("Compositor FX").fetchSemanticsNodes().isEmpty())
                assertTrue(onAllNodesWithText("Classic FX").fetchSemanticsNodes().isEmpty())
            }
        } finally {
            System.clearProperty("am.pick")
            if (previousData == null) System.clearProperty("am.data") else System.setProperty("am.data", previousData)
        }
    }
}
