package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class GroupMotionBlurTest {
    private val root = File("..").canonicalFile
    private val blur = """<effect id="absent.motionblur" hidden="false"><property name="tune" type="float" value="1"/></effect>"""

    private fun group(child: String, start: Int = 0) = Scene.parse(
        """<scene width="400" height="400" fps="30" totalTime="4000" bgcolor="#ff000000"><embedScene id="10" startTime="$start" endTime="4000">
        <transform><location value="200,200,0"/></transform><scene width="400" height="400" fps="30" totalTime="4000" bgcolor="#00000000">$child</scene>$blur</embedScene></scene>"""
    )

    private fun shape(w: Int, h: Int, fx: String = "") = """<shape id="1" startTime="0" endTime="4000" fillType="color" s=".rect"><transform><location value="200,200,0"/></transform>
        <property name="size" type="vec2" value="$w,$h"/><fillColor value="#ffffffff"/>$fx</shape>"""

    @Test fun aBlurredGroupIsWholeOnItsFirstFrame() {
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(group(shape(100, 100), start = 1000), null)
            assertEquals(255, engine.render(1000, 400, 400).getRGB(200, 200) shr 8 and 255)
        }
    }

    @Test fun aBlurredGroupSmearsMovingContentWithoutGaps() {
        val oscillate = """<effect id="absent.oscillate" hidden="false"><property name="angle" type="float" value="0"/><property name="frequency" type="float" value="6"/><property name="magnitude" type="float" value="120"/></effect>"""
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(group(shape(16, 60, oscillate)), null)
            val image = engine.render(166, 400, 400)
            val row = IntArray(400) { image.getRGB(it, 200) shr 8 and 255 }
            val lit = row.indices.filter { row[it] > 4 }
            val gaps = (lit.first() + 1 until lit.last()).count { x -> row[x] + 12 < row[x - 1] && (x + 1..minOf(lit.last(), x + 12)).any { row[it] > row[x] + 12 } }
            assertEquals(0, gaps)
        }
    }
}
