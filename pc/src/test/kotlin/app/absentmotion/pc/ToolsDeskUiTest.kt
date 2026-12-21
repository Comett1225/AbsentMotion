package app.absentmotion.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.library.CommunityIndex
import app.absentmotion.library.CommunityItem
import app.absentmotion.library.CommunityKind
import app.absentmotion.tools.custom.ToolProblem
import app.absentmotion.tools.custom.ToolStore
import app.absentmotion.tools.custom.ToolsChanged
import app.absentmotion.ui.home.AddedToolsSection
import app.absentmotion.ui.home.CommunityTab
import app.absentmotion.ui.home.ToolPage
import app.absentmotion.ui.home.ToolReviewDialog
import app.absentmotion.ui.home.sessionAllowed
import app.absentmotion.ui.home.sessionIndex
import app.absentmotion.ui.theme.Am
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class ToolsDeskUiTest {
    private val context get() = android.content.Context()

    @Before fun freshData() {
        System.setProperty("am.data", File("build/tools-ui-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
    }

    private fun signed(name: String) = File("../testdata/tools/signed/$name.amtool").readBytes()

    private fun store() = ToolStore(File(context.filesDir, "tools"), 999)

    @Test fun addingASignedToolShowsWhoMadeItAndWhatItCanDo() {
        val review = store().review(signed("text-physics"), "community:text-physics")
        runSkikoComposeUiTest(size = Size(900f, 900f)) {
            var closed = false
            setContent { Box(Modifier.fillMaxSize().background(Am.HomeBg)) { if (!closed) ToolReviewDialog(review) { closed = true } } }
            onNodeWithText("Add this tool?").assertExists()
            onNodeWithText("Text Physics").assertExists()
            onNodeWithText("by AbsentMotion").assertExists()
            onNodeWithText("Version 1.0").assertExists()
            onNodeWithText("Signed by AbsentMotion").assertExists()
            onNodeWithText("Adds buttons to the layer tools: Physics").assertExists()
            onNodeWithText("Reads and changes the open project").assertExists()
            onNodeWithText("Add").performClick()
            waitUntil(timeoutMillis = 10_000) { closed }
        }
        val tool = ToolStore(context).list().single()
        assertEquals("text-physics", tool.manifest.id)
        assertTrue(tool.usable)
    }

    @Test fun toolsThatAreNotSignedByAbsentMotionAreRefused() {
        val files = app.absentmotion.tools.custom.unzipTool(signed("haptics-demo"))
        val tampered = zip(files + ("main.js" to files.getValue("main.js").decodeToString().replace("Played.", "Hacked").toByteArray()))
        for (bad in listOf(tampered, File("../testdata/tools/haptics-demo/tool.json").readBytes())) {
            try { store().review(bad, "community:x"); fail() } catch (e: ToolProblem) {
                assertTrue(e.text.id == app.absentmotion.R.string.ctool_not_signed || e.text.id == app.absentmotion.R.string.ctool_bad_zip)
            }
        }
        try {
            store().review(unsigned("haptics-demo"), "file")
            fail()
        } catch (e: ToolProblem) {
            assertEquals(app.absentmotion.R.string.ctool_not_signed, e.text.id)
        }
        assertTrue(ToolStore(context).list().isEmpty())
    }

    private fun zip(files: Map<String, ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z -> files.forEach { (n, b) -> z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(b); z.closeEntry() } }
        return out.toByteArray()
    }

    private fun unsigned(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            File("../testdata/tools/$name").listFiles()!!.filter { it.isFile }.forEach { f -> z.putNextEntry(java.util.zip.ZipEntry(f.name)); z.write(f.readBytes()); z.closeEntry() }
        }
        return out.toByteArray()
    }

    @Test fun theToolsPageManagesAnAddedTool() {
        val store = store()
        store.install(store.review(signed("build-timer"), "community:build-timer"))
        ToolsChanged.bump()
        runSkikoComposeUiTest(size = Size(900f, 1400f)) {
            var open by androidx.compose.runtime.mutableStateOf<app.absentmotion.tools.custom.InstalledTool?>(null)
            setContent {
                Box(Modifier.fillMaxSize().background(Am.HomeBg)) {
                    androidx.compose.foundation.layout.Column { AddedToolsSection { open = it } }
                    open?.let { tool -> ToolPage(tool) { open = null } }
                }
            }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Build Timer").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Added tools").assertExists()
            if (app.absentmotion.tools.custom.ToolVerification.off) onNodeWithText("Add from file").assertExists() else onNodeWithText("Add from file").assertDoesNotExist()
            onNodeWithText("Build Timer").performClick()
            waitUntil(timeoutMillis = 10_000) { open != null }
            onNodeWithText("Signed by AbsentMotion").assertExists()
            onNodeWithText("Pause after no edits for (s)").assertExists()
            onNodeWithText("Runs every second while you edit and shows a label at the top").assertExists()
            onNodeWithText("On").performClick()
            waitUntil(timeoutMillis = 10_000) { ToolStore(context).list().single().enabled.not() }
            onNodeWithText("Remove").performClick()
            onAllNodesWithText("Remove").assertCountEquals(2)
            onAllNodesWithText("Remove")[1].performClick()
            waitUntil(timeoutMillis = 10_000) { ToolStore(context).list().isEmpty() }
        }
        assertFalse(File(context.filesDir, "tool-data").listFiles().orEmpty().any { it.name.startsWith("build-timer") })
    }

    @Test fun communityHasAToolsPage() {
        val before = sessionIndex
        val tool = CommunityItem(CommunityKind.Tool, "text-physics", "Text Physics", "AbsentMotion", "Drops text.", listOf("Text"), "2026-12-04",
            "tools/text-physics/text-physics.amtool", 3370, "0".repeat(64), thumbnail = "tools/text-physics/logo.svg", minVersion = 68)
        sessionIndex = CommunityIndex(listOf(tool))
        try {
            runSkikoComposeUiTest(size = Size(1100f, 800f)) {
                sessionAllowed = true
                setContent { CommunityTab(Modifier.fillMaxSize().background(Am.HomeBg)) {} }
                onNodeWithText("Tools").performClick()
                mainClock.advanceTimeBy(1000)
                onAllNodesWithText("Text Physics")[0].assertExists()
            }
        } finally {
            sessionIndex = before
        }
    }
}
