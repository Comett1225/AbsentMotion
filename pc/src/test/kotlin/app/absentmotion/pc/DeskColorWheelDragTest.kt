package app.absentmotion.pc

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.*
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.FullColor
import app.absentmotion.model.Scene
import app.absentmotion.model.addEffect
import app.absentmotion.model.effectProperty
import app.absentmotion.model.effects
import app.absentmotion.ui.editor.panels.FullColorPicker
import app.absentmotion.ui.editor.panels.WheelDrag
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@OptIn(ExperimentalTestApi::class)
class DeskColorWheelDragTest {
    @Test fun hotColorWheelDragsRelativelyWithResistanceAndSingleUndo() {
        System.setProperty("am.data", File("build/hotwheel-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse("""<scene width="1080" height="1920" fps="30" totalTime="3000" bgcolor="#ff202020"><shape id="7" startTime="0" endTime="3000" fillType="color" s=".rect"><transform><location value="540,960,0"/></transform><property name="size" type="vec2" value="400,400"/><fillColor value="#ffff0000"/></shape></scene>"""))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.effects.value.definitions.isNotEmpty() && app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            fun settle() { mainClock.advanceTimeBy(700); waitForIdle() }
            fun num(name: String) = editor.scene.layer(7)!!.effects[0].effectProperty(name)!!["value"]!!.toFloat()
            runOnIdle {
                editor.selectedId = 7
                editor.editSelected { it.addEffect(editor.engine.effects.value.find("absent.splittone")!!.instance()) }
                editor.panel = EditorPanel.Effects
                editor.effectIndex = 0
            }
            settle()

            val startHue = num("shadowHue")
            val startAmount = num("shadowAmount")
            val wheel = onNodeWithContentDescription("Shadows").fetchSemanticsNode().boundsInRoot
            val centre = wheel.center
            val radius = wheel.width / 2f

            onRoot().performTouchInput { down(centre + Offset(radius * 0.8f, 0f)); up() }
            settle()
            assertEquals(startHue, num("shadowHue"), 0.01f)
            assertEquals(startAmount, num("shadowAmount"), 0.001f)

            val grab = centre + Offset(radius * 0.5f, -radius * 0.5f)
            val dragX = radius * 0.6f
            onRoot().performTouchInput {
                down(grab)
                moveTo(grab + Offset(dragX * 0.5f, 0f))
                moveTo(grab + Offset(dragX, 0f))
                up()
            }
            settle()

            val startRad = Math.toRadians(startHue.toDouble())
            val expectedX = (cos(startRad) * startAmount).toFloat() + (dragX / radius) * WheelDrag.RESISTANCE
            val expectedY = (sin(startRad) * startAmount).toFloat()
            val expectedHue = ((Math.toDegrees(atan2(expectedY, expectedX).toDouble()).toFloat()) % 360f + 360f) % 360f
            val expectedAmount = hypot(expectedX, expectedY).coerceIn(0f, 1f)
            assertEquals(expectedHue, num("shadowHue"), 2.5f)
            assertEquals(expectedAmount, num("shadowAmount"), 0.03f)

            runOnIdle { editor.undo() }
            settle()
            assertEquals(startHue, num("shadowHue"), 0.01f)
            assertEquals(startAmount, num("shadowAmount"), 0.001f)

            onRoot().performTouchInput {
                down(centre)
                moveTo(centre + Offset(-radius * 5f, 0f))
                up()
            }
            settle()
            assertEquals(1f, num("shadowAmount"), 0.001f)
            runBlocking { app.closeEditor() }
        }
    }

    @Test fun fullColorPickerHueRingDragsRelativelyWithResistance() {
        System.setProperty("am.data", File("build/colorwheel-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        runSkikoComposeUiTest(size = Size(540f, 960f)) {
            val settings = app.absentmotion.library.AppSettings(android.content.Context())
            var current = 0xFFFF0000.toInt()
            var ends = 0
            setContent {
                FullColorPicker(settings, FullColor(0xFFFF0000.toInt()) { c, _ -> current = c }, {}, { ends++ })
            }
            waitForIdle()
            val deg = onNodeWithText("0°").fetchSemanticsNode().boundsInRoot
            val hex = onNodeWithText("#FF0000 (100%)").fetchSemanticsNode().boundsInRoot
            val u = (hex.top - deg.top) / 371f
            val centre = Offset(deg.center.x, deg.top + 293.5f * u)
            val ringRadius = 441f * u
            val top = Offset(centre.x, centre.y - ringRadius)

            fun hueOf(argb: Int): Float {
                val hsv = FloatArray(3)
                app.absentmotion.platform.Color.colorToHSV(argb, hsv)
                return hsv[0]
            }

            onRoot().performTouchInput { down(top); up() }
            waitForIdle()
            assertEquals(0f, hueOf(current), 0.5f)
            assertEquals(0, ends)

            val endDrag = Offset(centre.x + ringRadius, centre.y)
            onRoot().performTouchInput {
                down(top)
                moveTo(Offset(centre.x + ringRadius * 0.707f, centre.y - ringRadius * 0.707f))
                moveTo(endDrag)
                up()
            }
            waitForIdle()
            val movedHue = hueOf(current)
            val expectedHue = 90f * WheelDrag.RESISTANCE
            assertTrue("expected hue near $expectedHue, got $movedHue", kotlin.math.abs(movedHue - expectedHue) < 3f)
            assertEquals(1, ends)
        }
    }
}
