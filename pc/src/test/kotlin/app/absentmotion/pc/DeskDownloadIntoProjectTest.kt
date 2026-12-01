package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import app.absentmotion.R
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.DeskOs
import app.absentmotion.desk.Strings
import app.absentmotion.model.Scene
import app.absentmotion.ui.onboarding.ONBOARDING_DONE
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DeskDownloadIntoProjectTest {
    private val repo = File("..").canonicalFile
    private val shots = File("build/ui-shots/download-into-project").also { it.mkdirs() }
    private val saved = listOf("am.data", "user.home", "am.exports").associateWith { System.getProperty(it) }

    @org.junit.After fun restoreProperties() {
        saved.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
    }

    private val info = """{"title":"Sample clip","extractor_key":"Youtube","duration":3,"formats":[
        {"format_id":"140","ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","abr":128,"tbr":128,"filesize":1000,"protocol":"https","audio_channels":2},
        {"format_id":"136","ext":"mp4","vcodec":"avc1.4d401f","acodec":"none","width":1280,"height":720,"fps":30,"tbr":2000,"filesize":5000,"protocol":"https"}]}"""

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        mainClock.advanceTimeBy(600)
        waitForIdle()
        ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("$name.png"))
    }

    private fun ComposeUiTest.settle(ms: Long = 500) { mainClock.advanceTimeBy(ms); waitForIdle() }

    private fun ComposeUiTest.waitText(id: Int) = waitUntil(timeoutMillis = 30_000) { settle(200); onAllNodesWithText(Strings.get(id)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun aDownloadInsideAProjectIsAddedAsALayerAtThePlayhead() {
        assumeTrue(DeskOs.mac)
        System.setProperty("am.data", File("build/download-into-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        System.setProperty("user.home", File("build/download-into-home").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        System.setProperty("am.exports", File("build/download-into-exports").also { it.deleteRecursively() }.absolutePath)
        DeskAppState().settings.apply { tutorialAsk = 0; onboarding = ONBOARDING_DONE; tutorialStep = null; tutorialProject = null }
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val engine = File(app.context.filesDir, "downloader").also { it.mkdirs() }
            File(engine, "release.txt").writeText("test")
            File(engine, "yt-dlp_macos").apply {
                writeText(
                    "#!/bin/sh\ncase \"\$*\" in\n  *--dump-single-json*) cat <<'JSON'\n${info.replace("\n", " ")}\nJSON\n  exit 0;;\nesac\n" +
                        "prev=\"\"\nfor a in \"\$@\"; do [ \"\$prev\" = \"-o\" ] && out=\"\$a\"; prev=\"\$a\"; done\n" +
                        "echo \"[download] Destination: one\"\necho \"[download] 100% of 1.00MiB in 00:01\"\n" +
                        "f=\$(printf %s \"\$out\" | sed 's/%(format_id)s\\.//; s/%(ext)s/mp4/')\ncp '${repo.resolve("testdata/media/test-video.mp4").path}' \"\$f\"\n",
                )
                setExecutable(true)
            }
            val id = app.store.create(Scene.parse(repo.resolve("testdata/scenes/styles.xml").readText()))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            settle(800)
            val editor = app.editor!!
            runOnIdle { editor.frame = 30 }
            settle()
            val before = editor.scene.layers.size
            val undoBefore = editor.canUndo
            onAllNodesWithText(Strings.get(R.string.add_tab_tools)).onFirst().performClick()
            settle()
            onAllNodesWithText(Strings.get(R.string.tools_downloader)).onFirst().performClick()
            settle()
            onAllNodes(hasSetTextAction()).filterToOne(hasText("Styles").not()).performTextInput("https://www.youtube.com/watch?v=aBcDeFgHiJk")
            waitUntil(timeoutMillis = 30_000) { settle(200); onAllNodesWithText("Sample clip").fetchSemanticsNodes().isNotEmpty() }
            onNode(hasText(Strings.get(R.string.downloader_download)) and hasClickAction()).performClick()
            waitText(R.string.tools_add_to_project)
            onAllNodesWithText(Strings.get(R.string.downloader_new_project)).assertCountEquals(0)
            shot("1-downloaded-in-project")
            onNode(hasText(Strings.get(R.string.tools_add_to_project)) and hasClickAction()).performClick()
            waitUntil(timeoutMillis = 30_000) { settle(200); editor.scene.layers.size == before + 1 }
            settle(800)
            val added = editor.selected!!
            assertTrue(added.node["fillVideo"].orEmpty(), editor.store.inMediaFolder(added.node["fillVideo"].orEmpty()))
            assertEquals(editor.scene.frameStart(30), added.startTime)
            shot("2-added-as-layer")
            editor.undo()
            assertEquals(before, editor.scene.layers.size)
            assertEquals(undoBefore, editor.canUndo)
            runBlocking { app.closeEditor() }
        }
    }
}
