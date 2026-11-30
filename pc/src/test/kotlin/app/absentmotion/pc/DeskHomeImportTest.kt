package app.absentmotion.pc

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DeskHomeImportTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun dropsProjectsAndShowsPerFileResults() = home { app ->
        val element = temp.newFile("element.xml").apply {
            writeText(Scene(scene("From XML").node.with("type", "element")).toXml())
        }
        val bundle = temp.newFile("bundle.absproj").apply {
            ZipOutputStream(outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write("""{"format":"absentmotion-package","project":"project.xml"}""".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("project.xml"))
                zip.write(scene("From bundle").toXml().toByteArray())
                zip.closeEntry()
            }
        }
        val broken = temp.newFile("broken.xml").apply { writeText("<scene") }

        onNodeWithText("Import project (XML, .absproj)").assertIsDisplayed()
        drop(listOf(element, broken, bundle))
        waitForPills(2)
        onNodeWithText("2 of 3 imported").assertIsDisplayed()
        onNodeWithText("broken.xml: Malformed XML", substring = true).assertIsDisplayed()
        assertEquals(setOf("From XML", "From bundle"), app.store.list().filterNot { it.isElement }.map { it.title }.toSet())
        assertNull(app.editor)
        assertNull(app.importFailed)

        onNodeWithText("Assets").performClick()
        onNodeWithText("Import asset (XML, .absproj)").assertIsDisplayed()
        drop(listOf(bundle))
        waitForPills(3)
        onNodeWithText("Imported bundle.absproj").assertIsDisplayed()
        assertEquals("From bundle", app.store.list().single { it.isElement }.title)
    }

    @Test fun capsPillsAndShowsQueuedFailuresAsTheyExpire() = home {
        val broken = (1..5).map { i -> temp.newFile("broken-$i.xml").apply { writeText("<scene") } }
        drop(broken)
        waitForPills(3)
        onNodeWithText("0 of 5 imported").assertIsDisplayed()
        onNodeWithText("broken-1.xml: Malformed XML", substring = true).assertIsDisplayed()
        onNodeWithText("broken-3.xml: Malformed XML", substring = true).assertDoesNotExist()

        mainClock.advanceTimeBy(4100)
        pills().assertCountEquals(3)
        onNodeWithText("0 of 5 imported").assertDoesNotExist()
        onNodeWithText("broken-5.xml: Malformed XML", substring = true).assertIsDisplayed()

        mainClock.advanceTimeBy(4100)
        pills().assertCountEquals(0)
    }

    private fun home(body: ComposeUiTest.(DeskAppState) -> Unit) {
        val properties = mapOf("am.data" to temp.newFolder("data").path, "am.onboarding" to "done", "am.whatsNew" to "off")
        val previous = properties.keys.associateWith(System::getProperty)
        properties.forEach(System::setProperty)
        try {
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                val app = DeskAppState().also { assertTrue(!it.settings.autoUpdateCheck) }
                setContent { DeskApp(app) }
                body(app)
            }
        } finally {
            for ((key, value) in previous) if (value == null) System.clearProperty(key) else System.setProperty(key, value)
        }
    }

    private fun scene(title: String) = Scene.create(title, 320, 240, 30, 0xFF000000.toInt())

    private fun ComposeUiTest.pills() = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))

    private fun ComposeUiTest.waitForPills(count: Int) {
        waitUntil(timeoutMillis = 20_000) { pills().fetchSemanticsNodes(atLeastOneRootRequired = false).size >= count }
        pills().assertCountEquals(count)
    }

    @Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
    private fun ComposeUiTest.drop(files: List<File>) = runOnIdle {
        val transfer = object : Transferable {
            override fun getTransferDataFlavors() = arrayOf(DataFlavor.javaFileListFlavor)
            override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.javaFileListFlavor
            override fun getTransferData(flavor: DataFlavor): List<File> = files
        }
        val event = DragAndDropEvent(DragAndDropTransferAction.Copy, transfer, Offset(560f, 300f))
        val root = (this as SkikoComposeUiTest).scene.rootDragAndDropNode
        assertTrue(root.acceptDragAndDropTransfer(event))
        root.onEntered(event)
        root.onMoved(event)
        try { assertTrue(root.onDrop(event)) } finally { root.onEnded(event) }
    }
}
