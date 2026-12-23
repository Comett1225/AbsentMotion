package app.absentmotion.pc

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import app.absentmotion.desk.DeskWrap
import app.absentmotion.desk.EdgeWrap
import app.absentmotion.platform.dragPastEdge
import app.absentmotion.ui.editor.panels.EffectRuler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import javax.swing.JPanel
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class DeskWrapTest {
    private class Mouse(private val screens: List<Rectangle>, var x: Int, var y: Int, private val lag: Boolean = false) {
        val warps = mutableListOf<Point>()
        val seen = mutableListOf<Point>()
        private var queued: Point? = null
        val edges = EdgeWrap({ screens }) { tx, ty -> warps += Point(tx, ty); if (lag) queued = Point(tx, ty) else { x = tx; y = ty }; true }
        private val panel = JPanel()

        private fun send(id: Int, buttons: Int, button: Int): Point {
            val e = MouseEvent(panel, id, 0L, buttons, x, y, x, y, 1, false, button)
            edges.before(e)
            edges.after(e)
            return Point(e.x, e.y)
        }

        fun press(): Point = send(MouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.BUTTON1)
        fun release(): Point = send(MouseEvent.MOUSE_RELEASED, 0, MouseEvent.BUTTON1)
        fun hover(): Point = send(MouseEvent.MOUSE_MOVED, 0, MouseEvent.NOBUTTON)

        fun drag(dx: Int, dy: Int): Point {
            queued?.let {
                seen += send(MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON)
                x = it.x
                y = it.y
                queued = null
            }
            val all = screens.reduce { a, b -> a.union(b) }
            x = (x + dx).coerceIn(all.x, all.x + all.width - 1)
            val on = screens.firstOrNull { it.contains(x, y) } ?: screens.first { x in it.x until it.x + it.width }
            y = (y + dy).coerceIn(on.y, on.y + on.height - 1)
            return send(MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON).also { seen += it }
        }
    }

    private fun steps(points: List<Point>, axis: (Point) -> Int) = points.zipWithNext { a, b -> axis(b) - axis(a) }

    @Test fun reachingTheRightEdgeWarpsToTheLeftAndTheDragKeepsGoing() {
        val mouse = Mouse(listOf(Rectangle(0, 0, 1920, 1080)), 1801, 500)
        mouse.press()
        mouse.edges.arm(horizontal = true, vertical = false)
        repeat(600) { mouse.drag(7, 0) }
        assertEquals(Point(EdgeWrap.INSET, 500), mouse.warps.first())
        assertEquals(3, mouse.warps.size)
        assertTrue(steps(mouse.seen) { it.x }.all { it in 6..7 })
        assertEquals(1801 + 600 * 7 - 1, mouse.seen.last().x)
    }

    @Test fun leftAndTopEdgesWarpToTheOppositeSides() {
        val mouse = Mouse(listOf(Rectangle(0, 0, 1280, 800)), 40, 30)
        mouse.press()
        mouse.edges.arm(horizontal = true, vertical = true)
        repeat(30) { mouse.drag(-5, -3) }
        assertEquals(listOf(Point(1279 - EdgeWrap.INSET, 6), Point(1279 - EdgeWrap.INSET - 10, 799 - EdgeWrap.INSET)), mouse.warps)
        assertTrue(steps(mouse.seen) { it.x }.all { it == -5 })
        assertTrue(steps(mouse.seen) { it.y }.all { it == -3 })
    }

    @Test fun eventsQueuedBeforeTheWarpDoNotJump() {
        val mouse = Mouse(listOf(Rectangle(0, 0, 1000, 600)), 960, 300, lag = true)
        mouse.press()
        mouse.edges.arm(horizontal = true, vertical = false)
        repeat(40) { mouse.drag(4, 0) }
        assertEquals(listOf(Point(EdgeWrap.INSET, 300)), mouse.warps)
        assertTrue(steps(mouse.seen) { it.x }.all { it in 0..4 })
        assertEquals(960 + 40 * 4 - 1, mouse.seen.last().x)
    }

    @Test fun eachMonitorWrapsAtItsOwnEdges() {
        val left = Rectangle(0, 0, 1920, 1080)
        val right = Rectangle(1920, -200, 2560, 1440)
        val second = Mouse(listOf(left, right), 4400, 900)
        second.press()
        second.edges.arm(horizontal = true, vertical = true)
        repeat(30) { second.drag(5, 0) }
        assertEquals(Point(1920 + EdgeWrap.INSET, 900), second.warps.first())
        assertTrue(steps(second.seen) { it.x }.all { it in 4..5 })
        val first = Mouse(listOf(left, right), 1900, 400)
        first.press()
        first.edges.arm(horizontal = true, vertical = false)
        repeat(10) { first.drag(7, 0) }
        assertEquals(Point(EdgeWrap.INSET, 400), first.warps.first())
        assertTrue(steps(first.seen) { it.x }.all { it == 7 })
    }

    @Test fun linuxWrapsOnlyInX11Sessions() {
        assertTrue(app.absentmotion.desk.DeskOs.x11Session("x11", null, ":0"))
        assertTrue(app.absentmotion.desk.DeskOs.x11Session(null, null, ":0"))
        assertFalse(app.absentmotion.desk.DeskOs.x11Session("wayland", "wayland-0", ":0"))
        assertFalse(app.absentmotion.desk.DeskOs.x11Session(null, "wayland-0", ":0"))
        assertFalse(app.absentmotion.desk.DeskOs.x11Session("tty", null, null))
    }

    @Test fun nothingWarpsWhenSwitchedOffOrNotArmedAndReleaseEndsIt() {
        val off = Mouse(listOf(Rectangle(0, 0, 800, 600)), 780, 300)
        off.edges.on = false
        off.press()
        off.edges.arm(horizontal = true, vertical = true)
        repeat(20) { off.drag(5, 0) }
        assertTrue(off.warps.isEmpty())
        val plain = Mouse(listOf(Rectangle(0, 0, 800, 600)), 780, 300)
        plain.press()
        repeat(20) { plain.drag(5, 0) }
        assertTrue(plain.warps.isEmpty())
        assertEquals(799, plain.seen.last().x)
        val done = Mouse(listOf(Rectangle(0, 0, 800, 600)), 780, 300)
        done.press()
        done.edges.arm(horizontal = true, vertical = false)
        repeat(10) { done.drag(5, 0) }
        assertEquals(1, done.warps.size)
        assertTrue(done.release().x > 800)
        assertFalse(done.edges.armed)
        assertEquals(done.x, done.hover().x)
        done.press()
        repeat(200) { done.drag(5, 0) }
        assertEquals(1, done.warps.size)
    }

    @Test fun onlyAMousePressArmsTheWrap() = runSkikoComposeUiTest(size = Size(300f, 200f)) {
        val edges = DeskWrap.edges
        val reset = MouseEvent(JPanel(), MouseEvent.MOUSE_PRESSED, 0L, InputEvent.BUTTON1_DOWN_MASK, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON1)
        edges.before(reset)
        setContent { Box(Modifier.size(200.dp).testTag("pad").then(dragPastEdge())) }
        onNodeWithTag("pad").performTouchInput { down(center); moveBy(Offset(30f, 0f)); up() }
        runOnIdle { assertFalse(edges.armed) }
        onNodeWithTag("pad").performMouseInput { press() }
        runOnIdle { assertTrue(edges.armed) }
        onNodeWithTag("pad").performMouseInput { release() }
        edges.before(reset)
        runOnIdle { assertFalse(edges.armed) }
    }

    @Test fun aDisabledEffectRulerDoesNotArmTheWrap() = runSkikoComposeUiTest(size = Size(300f, 100f)) {
        val edges = DeskWrap.edges
        val reset = MouseEvent(JPanel(), MouseEvent.MOUSE_PRESSED, 0L, InputEvent.BUTTON1_DOWN_MASK, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON1)
        edges.before(reset)
        var enabled by mutableStateOf(false)
        setContent { EffectRuler(5f, 1f, 0f, 10f, enabled, {}, {}, {}, Modifier.fillMaxSize().testTag("ruler")) }
        onNodeWithTag("ruler").performMouseInput { press() }
        runOnIdle { assertFalse(edges.armed) }
        onNodeWithTag("ruler").performMouseInput { release() }
        enabled = true
        onNodeWithTag("ruler").performMouseInput { press() }
        runOnIdle { assertTrue(edges.armed) }
        onNodeWithTag("ruler").performMouseInput { release() }
        edges.before(reset)
    }

    @Test fun theEffectRulerKeepsCountingAcrossTheWarp() = runSkikoComposeUiTest(size = Size(1000f, 120f)) {
        var value by mutableFloatStateOf(5000f)
        val changes = mutableListOf<Float>()
        setContent {
            EffectRuler(value, 1f, 0f, 10000f, true, {}, { changes += it - value; value = it }, {}, Modifier.fillMaxSize().testTag("ruler"))
        }
        val mouse = Mouse(listOf(Rectangle(0, 0, 1000, 120)), 900, 60)
        mouse.press()
        mouse.edges.arm(horizontal = true, vertical = false)
        val ruler = onNodeWithTag("ruler")
        ruler.performMouseInput { moveTo(Offset(900f, 60f)); press() }
        repeat(400) {
            val at = mouse.drag(5, 0)
            ruler.performMouseInput { moveTo(Offset(at.x.toFloat(), at.y.toFloat())) }
        }
        val travelled = mouse.seen.last().x - 900
        ruler.performMouseInput { release() }
        runOnIdle {
            assertTrue("warps ${mouse.warps}", mouse.warps.size >= 2)
            assertTrue("steps ${changes.minOrNull()} ${changes.maxOrNull()}", changes.all { it in -1f..0f })
            assertTrue("travelled $travelled moved ${5000f - value}", travelled > 1500 && abs((5000f - value) - travelled / 5.5f) < 5f)
        }
    }
}
