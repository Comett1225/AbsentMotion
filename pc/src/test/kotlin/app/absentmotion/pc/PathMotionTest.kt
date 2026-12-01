package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class PathMotionTest {
    @Test fun oscillateAfterMoveAlongPathMovesTheLayerAroundItsPlaceOnThePath() {
        val root = File("..").canonicalFile
        val scene = Scene.parse(
            """<scene width="400" height="400" fps="30" totalTime="4000" bgcolor="#ff000000">
            <shape id="2" startTime="0" endTime="4000" fillType="color" s=".rect"><transform><location value="200,200,0"/></transform>
            <property name="size" type="vec2" value="100,100"/><fillColor value="#ff0000ff"/></shape>
            <shape id="1" startTime="0" endTime="4000" fillType="color" s=".rect"><transform><location value="0,0,0"/></transform>
            <property name="size" type="vec2" value="20,20"/><fillColor value="#ffff0000"/>
            <effect id="absent.movealongpath" hidden="false"><property name="progress" type="float" value="0.375"/></effect>
            <effect id="absent.oscillate" hidden="false"><property name="angle" type="float" value="90"/><property name="frequency" type="float" value="2"/><property name="magnitude" type="float" value="80"/></effect>
            </shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            fun redY(ms: Int): Double {
                val image = engine.render(ms, 400, 400)
                val rows = (0 until 400).filter { y -> (0 until 400).any { x -> image.getRGB(x, y).let { (it shr 16 and 255) > 200 && (it shr 8 and 255) < 60 && (it and 255) < 60 } } }
                return (rows.first() + rows.last()) / 2.0
            }
            assertEquals(80 * sin(2 * PI * 2 * 0.133), redY(133) - redY(0), 1.5)
        }
    }
}
