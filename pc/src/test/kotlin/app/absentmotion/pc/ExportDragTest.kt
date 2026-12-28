package app.absentmotion.pc

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import app.absentmotion.R
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.DeskBack
import app.absentmotion.desk.Strings
import app.absentmotion.model.Scene
import app.absentmotion.ui.onboarding.ONBOARDING_DONE
import app.absentmotion.export.ExportKind
import app.absentmotion.export.ExportResult
import app.absentmotion.tools.Compressed
import app.absentmotion.ui.export.DeskFileDrag
import app.absentmotion.ui.export.DoneScreen
import app.absentmotion.ui.export.FileDrag
import app.absentmotion.ui.export.Gesture
import app.absentmotion.ui.export.dragPicture
import app.absentmotion.ui.export.dragTransferable
import app.absentmotion.ui.export.draggableFiles
import app.absentmotion.ui.export.macDragImage
import app.absentmotion.ui.home.CompressScreen
import app.absentmotion.ui.home.DeskModals
import app.absentmotion.ui.home.SoundResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import java.awt.GraphicsEnvironment
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.awt.image.MultiResolutionImage
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class ExportDragTest {
    private val folder = File("build/export-drag").absoluteFile
    private val shots = File(System.getProperty("am.dragShots") ?: "build/ui-shots/drag").also { it.mkdirs() }
    private val started = mutableListOf<FileDrag>()
    private val normal = DeskFileDrag.start

    @Before fun prepare() {
        folder.deleteRecursively()
        folder.mkdirs()
        DeskFileDrag.start = { started += it }
    }

    @After fun restore() {
        DeskFileDrag.start = normal
    }

    private fun picture(name: String = "frame.png"): File = File(folder, name).also {
        val image = BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = java.awt.Color(40, 120, 220)
        g.fillRect(0, 0, 320, 180)
        g.color = java.awt.Color.ORANGE
        g.fillOval(100, 30, 120, 120)
        g.dispose()
        ImageIO.write(image, "png", it)
    }

    private fun media(name: String) = File("../testdata/media/$name").canonicalFile

    private fun ComposeUiTest.root(): SemanticsNodeInteraction {
        val all = onAllNodes(isRoot())
        return all[all.fetchSemanticsNodes().indexOfFirst { it.size.width > 0 && it.size.height > 0 }]
    }

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        ImageIO.write(root().captureToImage().toAwtImage(), "png", shots.resolve("$name.png"))
    }

    private fun ComposeUiTest.press(at: Offset) {
        root().performMouseInput { moveTo(at); press() }
        mainClock.advanceTimeBy(100)
    }

    private fun ComposeUiTest.hold() = mainClock.advanceTimeBy(800)

    private fun ComposeUiTest.moveAndRelease(by: Float = 40f) {
        root().performMouseInput { moveBy(Offset(by, 0f)) }
        mainClock.advanceTimeBy(50)
        root().performMouseInput { release() }
        mainClock.advanceTimeBy(300)
    }

    private fun ComposeUiTest.done(kind: ExportKind, files: List<File>) {
        setContent { DoneScreen(kind, ExportResult(files.map { Uri.fromFile(it) }, "image/png", "Pictures/AbsentMotion"), {}, onShare = {}) }
        mainClock.advanceTimeBy(500)
        Thread.sleep(500)
        mainClock.advanceTimeBy(500)
    }

    private val middle = Offset(300f, 300f)

    @Test fun holdingThenMovingDragsTheExportedFile() {
        val file = picture()
        runSkikoComposeUiTest(size = Size(600f, 700f)) {
            done(ExportKind.Frame, listOf(file))
            shot("done-picture")
            root().performMouseInput { moveTo(middle) }
            mainClock.advanceTimeBy(1000)
            onNodeWithText("Hold and drag this file into another app").assertExists()
            shot("done-picture-tooltip")
            press(middle)
            hold()
            shot("done-picture-lifted")
            assertEquals(0, started.size)
            moveAndRelease()
            assertEquals(listOf(listOf(file)), started.map { it.files })
            assertEquals(0, DeskModals.open)
        }
    }

    @Test fun aClickStillOpensTheViewerAndTheViewerDragsToo() {
        val file = picture()
        runSkikoComposeUiTest(size = Size(600f, 700f)) {
            done(ExportKind.Frame, listOf(file))
            press(middle)
            root().performMouseInput { release() }
            mainClock.advanceTimeBy(500)
            assertEquals(1, DeskModals.open)
            assertEquals(0, started.size)
            Thread.sleep(300)
            mainClock.advanceTimeBy(300)
            press(middle)
            hold()
            moveAndRelease()
            assertEquals(listOf(listOf(file)), started.map { it.files })
            assertEquals(1, DeskModals.open)
        }
    }

    @Test fun holdingWithoutMovingDoesNotClickAndAQuickDragDoesNotDrag() {
        val file = picture()
        runSkikoComposeUiTest(size = Size(600f, 700f)) {
            done(ExportKind.Frame, listOf(file))
            press(middle)
            hold()
            root().performMouseInput { release() }
            mainClock.advanceTimeBy(500)
            assertEquals(0, DeskModals.open)
            assertEquals(0, started.size)
            press(middle)
            root().performMouseInput { moveBy(Offset(30f, 0f)) }
            hold()
            moveAndRelease()
            assertEquals(0, started.size)
        }
    }

    @Test fun escapeCancelsALiftedFile() {
        val file = picture()
        runSkikoComposeUiTest(size = Size(600f, 700f)) {
            done(ExportKind.Frame, listOf(file))
            press(middle)
            hold()
            runOnIdle { assertTrue(DeskBack.back()) }
            moveAndRelease()
            assertEquals(0, started.size)
            assertEquals(0, DeskModals.open)
        }
    }

    @Test fun aMissingOrEmptyFileStartsNothing() {
        val file = picture()
        val empty = File(folder, "empty.png").also { it.createNewFile() }
        assertEquals(emptyList<File>(), draggableFiles(listOf(Uri.fromFile(empty))))
        assertEquals(emptyList<File>(), draggableFiles(listOf(Uri.fromFile(file), Uri.fromFile(File(folder, "gone.png")))))
        runSkikoComposeUiTest(size = Size(600f, 700f)) {
            done(ExportKind.Frame, listOf(file))
            assertTrue(file.delete())
            press(middle)
            hold()
            moveAndRelease()
            assertEquals(0, started.size)
        }
    }

    @Test fun theStepButtonsOfASequenceKeepTheirHoldAndThePictureDragsAllFrames() {
        val files = (1..3).map { picture("frame_0000$it.png") }
        runSkikoComposeUiTest(size = Size(600f, 700f)) {
            done(ExportKind.Sequence, files)
            val next = onNodeWithContentDescription("Next").fetchSemanticsNode().boundsInRoot.center
            press(next)
            hold()
            root().performMouseInput { release() }
            mainClock.advanceTimeBy(500)
            onNodeWithText("2 / 3").assertExists()
            press(middle)
            hold()
            moveAndRelease()
            assertEquals(listOf(files), started.map { it.files })
        }
    }

    @Test fun veryManyFramesDragAsTheirFolder() {
        val frames = File(folder, "frames").also { it.mkdirs() }
        val files = (1..150).map { n -> File(frames, "frame_%05d.png".format(n)).also { it.writeBytes(byteArrayOf(1)) } }
        assertEquals(listOf(frames), draggableFiles(files.map { Uri.fromFile(it) }))
        File(frames, "other.txt").writeText("x")
        assertEquals(files, draggableFiles(files.map { Uri.fromFile(it) }))
    }

    @Test fun theFinishedExportOfTheComputerDialogDrags() {
        System.setProperty("am.data", File(folder, "data").absolutePath)
        System.setProperty("user.home", File(folder, "home").absolutePath)
        System.setProperty("am.exports", File(folder, "exports").absolutePath)
        DeskAppState().settings.apply { tutorialAsk = 0; onboarding = ONBOARDING_DONE; tutorialStep = null; tutorialProject = null }
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val repo = File("..").canonicalFile
            val xml = repo.resolve("testdata/scenes/styles.xml").readText().replace("\"testdata/", "\"" + repo.resolve("testdata").toURI().toString().replaceFirst("file:/", "file:///") + "/")
            val id = app.store.create(Scene.parse(xml))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            mainClock.advanceTimeBy(800)
            runOnIdle { app.editor!!.exportOpen = true }
            mainClock.advanceTimeBy(900)
            onAllNodesWithText(Strings.get(R.string.export_kind_frame_png)).onFirst().performClick()
            mainClock.advanceTimeBy(500)
            onAllNodesWithText(Strings.get(R.string.export)).filter(hasClickAction()).onLast().performClick()
            waitUntil(timeoutMillis = 60_000) { onAllNodesWithText(Strings.get(R.string.saved_to_storage)).fetchSemanticsNodes().isNotEmpty() }
            mainClock.advanceTimeBy(500)
            Thread.sleep(700)
            mainClock.advanceTimeBy(700)
            shot("computer-export-finished")
            press(Offset(356f, 380f))
            hold()
            shot("computer-export-lifted")
            moveAndRelease()
            assertEquals(1, started.size)
            val dragged = started.single().files.single()
            assertTrue(dragged.path, dragged.extension == "png" && dragged.isFile && dragged.path.startsWith(folder.path))
            assertEquals(0, DeskModals.open - 1)
            runBlocking { app.closeEditor() }
        }
    }

    @Test fun aCompressResultDrags() {
        System.setProperty("am.data", File(folder, "data").absolutePath)
        System.setProperty("user.home", File(folder, "home").absolutePath)
        runSkikoComposeUiTest(size = Size(1000f, 900f)) {
            setContent { CompressScreen(Uri.fromFile(media("test-image.jpg"))) {} }
            val start = hasText(Strings.get(R.string.compress_start)) and hasClickAction()
            waitUntil(timeoutMillis = 30_000) { onAllNodes(start and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            onNode(start).performClick()
            waitUntil(timeoutMillis = 30_000) { onAllNodesWithText(Strings.get(R.string.compress_result)).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription(Strings.get(R.string.compress_full_screen)).performScrollTo()
            mainClock.advanceTimeBy(500)
            Thread.sleep(700)
            mainClock.advanceTimeBy(700)
            shot("tool-compress")
            val corner = onNodeWithContentDescription(Strings.get(R.string.compress_full_screen)).fetchSemanticsNode().boundsInRoot
            press(Offset(corner.left - 150f, corner.top + 120f))
            hold()
            shot("tool-compress-lifted")
            moveAndRelease()
            assertEquals(listOf("test-image-compressed.jpg"), started.flatMap { drag -> drag.files.map { it.name } })
            assertEquals(0, DeskModals.open)
            onAllNodesWithContentDescription(Strings.get(R.string.action_close)).assertCountEquals(0)
        }
    }

    @Test fun aSoundResultDragsItsFile() {
        val sound = File(folder, "song.m4a").also { media("test-audio.m4a").copyTo(it) }
        runSkikoComposeUiTest(size = Size(500f, 300f)) {
            setContent { Column(Modifier.padding(16.dp)) { SoundResult(Compressed(sound, "audio/mp4", false), "0:03") } }
            shot("tool-sound")
            press(onNodeWithText("song.m4a").fetchSemanticsNode().boundsInRoot.center)
            hold()
            shot("tool-sound-lifted")
            moveAndRelease()
            assertEquals(listOf(listOf(sound)), started.map { it.files })
        }
    }

    @Test fun theDragCarriesOnlyTheFilesAndAllowsOnlyACopy() {
        val file = picture("a b ä.png")
        val plain = dragTransferable(listOf(file), linux = false)
        assertEquals(listOf(DataFlavor.javaFileListFlavor), plain.transferDataFlavors.toList())
        assertEquals(listOf(file), plain.getTransferData(DataFlavor.javaFileListFlavor))
        val linux = dragTransferable(listOf(file), linux = true)
        assertEquals(2, linux.transferDataFlavors.size)
        val list = linux.getTransferData(linux.transferDataFlavors[1]) as String
        assertTrue(list, list.startsWith("file:///") && list.endsWith("a%20b%20%C3%A4.png\r\n"))
        assumeFalse(GraphicsEnvironment.isHeadless())
        val source = javax.swing.JPanel()
        val gesture = Gesture(source)
        var actions = 0 to 0
        gesture.addDragGestureListener { actions = it.dragAction to it.sourceAsDragGestureRecognizer.sourceActions }
        gesture.fire(MouseEvent(source, MouseEvent.MOUSE_DRAGGED, 0, 0, 1, 1, 1, false, MouseEvent.BUTTON1))
        assertEquals(DnDConstants.ACTION_COPY to DnDConstants.ACTION_COPY, actions)
    }

    @Test fun aDraggedToolResultOutlivesTheTool() {
        val tools = File(folder, "compress").also { it.mkdirs() }
        val shelf = File(folder, "dragged")
        val old = File(shelf, "1").also { it.mkdirs(); it.setLastModified(1) }
        val result = File(tools, "song.m4a").also { it.writeText("sound") }
        val exported = picture()
        assertEquals("an export stays where it is", listOf(exported), app.absentmotion.ui.export.keptWhileDragged(listOf(exported), tools, shelf))
        val dragged = app.absentmotion.ui.export.keptWhileDragged(listOf(result), tools, shelf).single()
        assertTrue(result.delete())
        assertEquals("song.m4a", dragged.name)
        assertEquals("sound", dragged.readText())
        assertFalse(old.exists())
    }

    @Test fun theAppKnowsItsOwnDrag() {
        val file = picture()
        assertFalse(DeskFileDrag.own(listOf(file)))
        DeskFileDrag.files = listOf(file)
        assertTrue(DeskFileDrag.own(listOf(file)))
        assertFalse(DeskFileDrag.own(listOf(file, File(folder, "other.png"))))
        assertFalse(DeskFileDrag.own(emptyList()))
        DeskFileDrag.files = emptyList()
    }

    @Test fun theDragPicturesAreDrawnAtTheScreenDensity() = runBlocking {
        val frames = File(folder, "My sequence").also { it.mkdirs() }
        picture("My sequence/frame_00001.png")
        val sound = File(folder, "A very long name of an exported song (final mix).m4a").also { media("test-audio.m4a").copyTo(it) }
        val bundle = File(folder, "Project.absproj").also { it.writeText("x") }
        for ((name, files, count) in listOf(
            Triple("picture", listOf(picture()), 1), Triple("video", listOf(media("test-video.mp4")), 1),
            Triple("sound", listOf(sound), 1), Triple("folder", listOf(frames), 150), Triple("file", listOf(bundle), 1),
        )) {
            val image = dragPicture(files, count, 2f)
            assertEquals(272 to 224, image.width to image.height)
            ImageIO.write(image, "png", shots.resolve("drag-$name.png"))
        }
        val mac = macDragImage(dragPicture(listOf(sound), 1, 2f), 2f) as MultiResolutionImage
        assertEquals(listOf(136, 272), mac.resolutionVariants.map { it.getWidth(null) })
    }
}
