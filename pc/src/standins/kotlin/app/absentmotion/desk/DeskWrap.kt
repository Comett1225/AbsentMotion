package app.absentmotion.desk

import java.awt.AWTEvent
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent

class EdgeWrap(private val screens: () -> List<Rectangle>, private val warp: (Int, Int) -> Boolean) {
    var on = true
    var armed = false
        private set
    private var horizontal = false
    private var vertical = false
    private var screen: Rectangle? = null
    private var shiftX = 0
    private var shiftY = 0
    private var lastX = 0
    private var lastY = 0
    private var jump: IntArray? = null

    fun arm(horizontal: Boolean, vertical: Boolean) {
        if (!on) return
        armed = true
        this.horizontal = this.horizontal || horizontal
        this.vertical = this.vertical || vertical
    }

    fun before(e: MouseEvent) {
        when (e.id) {
            MouseEvent.MOUSE_PRESSED -> if (e.modifiersEx and BUTTONS and (if (e.button in 1..3) InputEvent.getMaskForButton(e.button) else 0).inv() == 0) {
                reset()
                lastX = e.xOnScreen
                lastY = e.yOnScreen
            }
            MouseEvent.MOUSE_MOVED -> reset()
            MouseEvent.MOUSE_DRAGGED -> if (armed && on) drag(e.xOnScreen, e.yOnScreen)
        }
        if (shiftX != 0 || shiftY != 0) e.translatePoint(shiftX, shiftY)
    }

    fun after(e: MouseEvent) {
        if (e.id == MouseEvent.MOUSE_RELEASED && e.modifiersEx and BUTTONS == 0) reset()
    }

    fun cancel() = reset()

    private fun reset() {
        armed = false
        horizontal = false
        vertical = false
        screen = null
        shiftX = 0
        shiftY = 0
        jump = null
    }

    private fun drag(x: Int, y: Int) {
        jump?.let { j ->
            if (far(x, y, j[2], j[3]) > far(x, y, j[0], j[1])) return
            shiftX = j[4]
            shiftY = j[5]
            jump = null
        }
        val b = screen ?: screens().firstOrNull { it.contains(lastX, lastY) }?.also { screen = it } ?: return
        val vx = x + shiftX
        val vy = y + shiftY
        val dx = vx - lastX
        val dy = vy - lastY
        lastX = vx
        lastY = vy
        val toX = if (!horizontal) x else when {
            dx > 0 && x >= b.x + b.width - EDGE -> b.x + INSET
            dx < 0 && x < b.x + EDGE -> b.x + b.width - 1 - INSET
            else -> x
        }
        val toY = if (!vertical) y else when {
            dy > 0 && y >= b.y + b.height - EDGE -> b.y + INSET
            dy < 0 && y < b.y + EDGE -> b.y + b.height - 1 - INSET
            else -> y
        }
        if ((toX != x || toY != y) && warp(toX, toY)) jump = intArrayOf(x, y, toX, toY, shiftX + x - toX, shiftY + y - toY)
    }

    private fun far(x: Int, y: Int, toX: Int, toY: Int): Long = (x - toX).toLong() * (x - toX) + (y - toY).toLong() * (y - toY)

    companion object {
        const val EDGE = 2
        const val INSET = 8
        private const val BUTTONS = InputEvent.BUTTON1_DOWN_MASK or InputEvent.BUTTON2_DOWN_MASK or InputEvent.BUTTON3_DOWN_MASK
    }
}

object DeskWrap {
    private val robot by lazy { runCatching { java.awt.Robot() }.getOrNull() }

    val edges = EdgeWrap({ GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration.bounds } }) { x, y ->
        if (DeskOs.mac) runCatching { app.absentmotion.pc.engine.DesktopNative.warpPointer(x, y) }.getOrDefault(false)
        else robot?.let { it.mouseMove(x, y); true } ?: false
    }

    fun install() {
        if (GraphicsEnvironment.isHeadless() || !app.absentmotion.platform.PlatformFeatures.dragPastEdge) return
        if (System.getenv("XDG_SESSION_TYPE").equals("wayland", ignoreCase = true)) return
        Toolkit.getDefaultToolkit().systemEventQueue.push(object : EventQueue() {
            override fun dispatchEvent(event: AWTEvent) {
                if (event is WindowEvent && (event.id == WindowEvent.WINDOW_LOST_FOCUS || event.id == WindowEvent.WINDOW_DEACTIVATED)) edges.cancel()
                if (event is MouseEvent) edges.before(event)
                super.dispatchEvent(event)
                if (event is MouseEvent) edges.after(event)
            }
        })
    }
}
