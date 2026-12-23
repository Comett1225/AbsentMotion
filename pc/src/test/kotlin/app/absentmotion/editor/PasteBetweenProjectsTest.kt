package app.absentmotion.editor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.keyframes
import app.absentmotion.ui.editor.DeskPreviewBounds
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private const val ALIGHT_LIKE = """<scene title="Imported" width="720" height="1280" fps="30" totalTime="2000" bgcolor="#ff000000">
<shape id="1" label="Back" startTime="0" endTime="2000" fillType="color" s=".rect"><transform><location value="360,640,0"/></transform><property name="size" type="vec2" value="720,1280"/></shape>
<shape id="2" label="Slide" startTime="0" endTime="2000" fillType="color" s=".rect"><transform><location><kf t="0.000000" v="100,1000,0"/><kf t="1.000000" v="620,1000,0"/></location></transform><property name="size" type="vec2" value="100,100"/></shape>
<embedScene id="3" label="Group 1" startTime="0" endTime="2000"><transform><location value="360,640,0"/></transform><scene width="720" height="1280" fps="30" totalTime="2000" retime="off"><shape id="4" label="Inner" startTime="0" endTime="2000" fillType="color" s=".ellipse"><transform><location><kf t="0.000000" v="200,300,0"/><kf t="1.000000" v="500,300,0"/></location></transform><property name="size" type="vec2" value="80,80"/></shape></scene></embedScene>
</scene>"""

@OptIn(ExperimentalTestApi::class)
class PasteBetweenProjectsTest {
    private var app: DeskAppState? = null

    @After fun close() {
        MultiSelect.clear()
        app?.engine?.close()
    }

    private fun Layer.keys() = node.child("transform")?.child("location")?.keyframes?.size ?: 0

    @Test fun anImportedProjectPastedIntoAnotherSizeShowsAndDragsWithoutNewKeyframes() {
        System.setProperty("am.data", File("build/paste-between-projects").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val desk = DeskAppState().also { app = it }
        val source = runBlocking { desk.openNow(desk.store.create(Scene.parse(ALIGHT_LIKE)))!! }
        source.selectAll()
        source.copySelected()
        MultiSelect.clear()
        runBlocking { desk.closeEditor() }
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            setContent { DeskApp(desk) }
            val state = runBlocking { desk.openNow(desk.store.create(Scene.create("Mine", 1280, 720, 30, 0xff202020.toInt())))!! }
            waitUntil(timeoutMillis = 30_000) { desk.engine.frame != null }
            mainClock.advanceTimeBy(800)
            val pasted = runOnIdle {
                state.frame = 15
                state.pasteLayer()
                state.scene.layers
            }
            assertEquals(3, pasted.size)
            val back = pasted.first()
            assertTrue(back.location.toList().toString(), back.location[0] in 0f..1280f && back.location[1] in 0f..720f)
            assertEquals(-260f, pasted[1].location[0] - back.location[0], 0.01f)
            assertEquals(360f, pasted[1].location[1] - back.location[1], 0.01f)
            runOnIdle {
                assertTrue(MultiSelect.active)
                assertEquals(pasted.mapTo(HashSet()) { it.id }, MultiSelect.ids)
                assertEquals(null, state.selectedId)
            }
            mainClock.advanceTimeBy(300)
            val bounds = DeskPreviewBounds.bounds
            val start = Offset((bounds.left + bounds.right) / 2, (bounds.top + bounds.bottom) / 2)
            onRoot().performMouseInput { moveTo(start); press(); moveTo(start + Offset(50f, -20f)); moveTo(start + Offset(100f, -40f)); release() }
            mainClock.advanceTimeBy(300)
            val moved = runOnIdle { state.scene.layers }
            val dx = moved[0].location[0] - pasted[0].location[0]
            val dy = moved[0].location[1] - pasted[0].location[1]
            assertTrue("moved by $dx,$dy", dx > 20f && dy < -5f)
            for ((before, after) in pasted.zip(moved)) {
                assertEquals(before.label, before.keys(), after.keys())
                assertEquals(before.label, before.location[0] + dx, after.location[0], 0.01f)
                assertEquals(before.label, before.location[1] + dy, after.location[1], 0.01f)
                assertEquals(before.label, before.nested?.node, after.nested?.node)
            }
            runBlocking { desk.closeEditor() }
        }
    }
}
