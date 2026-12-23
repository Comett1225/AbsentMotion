package app.absentmotion.pc

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.*
import app.absentmotion.R
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.Strings
import app.absentmotion.editor.addCamera
import app.absentmotion.editor.addEmptyGroup
import app.absentmotion.export.MediaStoreExport
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import app.absentmotion.ui.camera.projectFrame
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class CameraRoundTest {
    private val root = File("..").canonicalFile

    private fun ComposeUiTest.open(app: DeskAppState, xml: String) {
        setContent { DeskApp(app) }
        runBlocking { app.openNow(app.store.create(Scene.parse(xml))) }
        waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
        mainClock.advanceTimeBy(800)
    }

    @Test fun aCameraCannotBeAddedInsideAGroup() {
        System.setProperty("am.data", File("build/camera-round-group").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            open(app, """<scene width="1920" height="1080" fps="30" totalTime="3000" bgcolor="#ff000000"></scene>""")
            val editor = app.editor!!
            onAllNodesWithText(Strings.get(R.string.desk_objects)).filter(hasClickAction()).onFirst().performClick()
            mainClock.advanceTimeBy(500)
            fun tile() = onAllNodesWithText(Strings.get(R.string.camera)).filter(hasClickAction()).onFirst()
            fun enabled() = androidx.compose.ui.semantics.SemanticsProperties.Disabled !in tile().fetchSemanticsNode().config
            assertTrue(enabled())
            runOnIdle { editor.addEmptyGroup() }
            mainClock.advanceTimeBy(300)
            runOnIdle { editor.enterGroup(editor.selectedId!!) }
            mainClock.advanceTimeBy(500)
            runOnIdle { assertTrue(editor.inGroup) }
            assertFalse(enabled())
            val layers = editor.scene.layers.size
            runOnIdle { editor.addCamera() }
            mainClock.advanceTimeBy(300)
            runOnIdle { assertEquals(layers, editor.scene.layers.size) }
            runBlocking { app.closeEditor() }
        }
    }

    @Test fun closingTheCameraWhileRecordingAsksBeforeTheTakeIsThrownAway() {
        System.setProperty("am.data", File("build/camera-round-discard").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        System.setProperty("am.fakeCamera", "true")
        try {
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                val app = DeskAppState()
                open(app, """<scene width="1080" height="1920" fps="30" totalTime="3000" bgcolor="#ff000000"></scene>""")
                val editor = app.editor!!
                val videos = MediaStoreExport(android.content.Desk.context).folder("video/mp4")
                fun takes() = videos.listFiles().orEmpty().count { it.name.startsWith("video-") }
                val before = takes()
                runOnIdle { editor.cameraOpen = true }
                waitUntil(timeoutMillis = 30_000) { onAllNodesWithText(Strings.get(R.string.camera_video)).fetchSemanticsNodes().isNotEmpty() }
                waitUntil(timeoutMillis = 30_000) { onAllNodesWithText(Strings.get(R.string.desk_camera_starting)).fetchSemanticsNodes().isEmpty() }
                onNodeWithText(Strings.get(R.string.camera_video)).performClick()
                onNodeWithContentDescription(Strings.get(R.string.camera_start_recording)).performClick()
                waitUntil(timeoutMillis = 30_000) { mainClock.advanceTimeBy(100); onAllNodesWithContentDescription(Strings.get(R.string.desk_camera_stop_recording)).fetchSemanticsNodes().isNotEmpty() }
                onAllNodesWithContentDescription(Strings.get(R.string.action_close)).onLast().performClick()
                mainClock.advanceTimeBy(300)
                onNodeWithText(Strings.get(R.string.camera_discard_title)).assertExists()
                onNodeWithText(Strings.get(R.string.camera_keep_recording)).performClick()
                mainClock.advanceTimeBy(300)
                onAllNodesWithText(Strings.get(R.string.camera_discard_title)).assertCountEquals(0)
                runOnIdle { assertTrue(editor.cameraOpen) }
                onAllNodesWithContentDescription(Strings.get(R.string.desk_camera_stop_recording)).assertCountEquals(1)
                onAllNodesWithContentDescription(Strings.get(R.string.action_close)).onLast().performClick()
                mainClock.advanceTimeBy(300)
                onNodeWithText(Strings.get(R.string.discard)).performClick()
                mainClock.advanceTimeBy(300)
                runOnIdle { assertFalse(editor.cameraOpen) }
                waitUntil(timeoutMillis = 10_000) { takes() == before }
                runBlocking { app.closeEditor() }
            }
        } finally { System.clearProperty("am.fakeCamera") }
    }

    @Test fun theComputerCameraFramesTheProjectShape() {
        val tall = projectFrame(1600f, 900f, 9f / 16f)
        assertEquals(Rect(546.875f, 0f, 1053.125f, 900f), tall)
        assertEquals(Rect(0f, 0f, 1600f, 900f), projectFrame(1600f, 900f, 16f / 9f))
        assertEquals(Rect(0f, 50f, 1600f, 850f), projectFrame(1600f, 900f, 2f))
    }

    @Test fun aLayerComingOutFromBehindTheLensIsNotSmearedAcrossThePicture() {
        val scene = Scene.parse(
            """<scene width="720" height="720" fps="30" totalTime="1000" bgcolor="#ff000000">
            <camera id="9" startTime="0" endTime="1000" type="perspective"><transform><location><kf t="0" v="360,360,500"/><kf t="1" v="360,360,-99500"/></location></transform><fov value="60"/>
            <effect id="absent.motionblur" hidden="false"><property name="tune" type="float" value="1"/></effect></camera>
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="460,360,0"/></transform><property name="size" type="vec2" value="400,400"/><fillColor value="#ffffffff"/></shape></scene>"""
        )
        fun lit(engine: DesktopEngine, xml: Scene) = engine.run {
            setScene(xml, null)
            val image = render(33, 720, 720)
            (0 until 720).count { (image.getRGB(it, 360) shr 8 and 255) > 8 }
        }
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            val still = lit(engine, Scene.parse(scene.toXml().replace("<effect id=\"absent.motionblur\" hidden=\"false\">", "<effect id=\"absent.motionblur\" hidden=\"true\">")))
            val blurred = lit(engine, scene)
            assertTrue("$blurred lit pixels with the camera blur, $still without", still in 1..400 && blurred <= still + 4)
        }
    }
}
