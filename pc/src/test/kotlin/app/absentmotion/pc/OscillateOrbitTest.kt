package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.hypot

class OscillateOrbitTest {
    private fun centre(engine: DesktopEngine, ms: Int): Pair<Double, Double> {
        val image = engine.render(ms, 400, 400)
        val hit = (0 until 400).flatMap { y -> (0 until 400).map { x -> x to y } }.filter { (x, y) -> image.getRGB(x, y).let { (it shr 16 and 255) > 200 && (it shr 8 and 255) < 60 && (it and 255) < 60 } }
        return hit.map { it.first }.average() to hit.map { it.second }.average()
    }

    @Test fun orbitMovesAroundACircleAndAngleModeStaysOnALine() {
        val root = File("..").canonicalFile
        fun scene(direction: Int) = Scene.parse(
            """<scene width="400" height="400" fps="30" totalTime="4000" bgcolor="#ff000000">
            <shape id="1" startTime="0" endTime="4000" fillType="color" s=".rect"><transform><location value="200,200,0"/></transform>
            <property name="size" type="vec2" value="20,20"/><fillColor value="#ffff0000"/>
            <effect id="absent.oscillate" hidden="false"><property name="direction" type="float" value="$direction"/><property name="angle" type="float" value="0"/><property name="frequency" type="float" value="1"/><property name="magnitude" type="float" value="80"/></effect>
            </shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene(2), null)
            val points = listOf(0, 250, 500, 750).map { centre(engine, it) }
            points.forEach { (x, y) -> assertEquals(80.0, hypot(x - 200, y - 200), 2.0) }
            assertTrue(points.map { it.first }.max() - points.map { it.first }.min() > 120)
            assertTrue(points.map { it.second }.max() - points.map { it.second }.min() > 120)
            engine.setScene(scene(0), null)
            val line = listOf(0, 250, 500, 750).map { centre(engine, it) }
            line.forEach { assertEquals(200.0, it.second, 2.0) }
        }
    }
}
