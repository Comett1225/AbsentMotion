package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class AlightStretchSegmentTest {
    private fun leftEdge(style: Int): Int {
        val scene = Scene.parse(
            """<scene width="1280" height="720" fps="30" totalTime="1000" bgcolor="#ff000000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="640,360,0"/></transform>
            <property name="size" type="vec2" value="640,300"/><fillColor value="#ffffffff"/>
            <effect id="absent.stretch"><property name="cutAngle" type="float" value="80"/><property name="span" type="float" value="20"/>
            <property name="style" type="float" value="$style"/></effect></shape></scene>"""
        )
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            return engine.render(0, 1280, 720).getRGB(2, 100) and 0xff
        }
    }

    @Test fun alightStyleSmearsTheFrameEdgeIntoTheGap() {
        assertEquals(255, leftEdge(1))
        assertEquals(0, leftEdge(0))
    }
}
