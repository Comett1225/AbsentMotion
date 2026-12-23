package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AlightFrameGapTest {
    private fun shape(id: Int, start: Int, end: Int) =
        """<shape id="$id" startTime="$start" endTime="$end" fillType="color" s=".rect"><transform><location value="50,50,0"/><scale value="2,2"/></transform><fillColor value="#ffffffff"/></shape>"""

    @Test fun backToBackAlightLayersLeaveNoEmptyFrame() {
        val scene = Scene.parse(
            """<scene width="100" height="100" fps="60" totalTime="20000" bgcolor="#ff000000" alightImport="true">${shape(1, 12434, 13349)}${shape(2, 13350, 14316)}${shape(3, 7700, 8633)}${shape(4, 8634, 9583)}</scene>"""
        )
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            for (frame in listOf(517, 518, 519, 799, 800, 801)) {
                for (ms in listOf(scene.frameStart(frame), scene.frameTime(frame))) {
                    val image = engine.render(ms, 100, 100)
                    assertTrue("frame $frame at $ms ms is empty", image.getRGB(50, 50) and 0xff > 200)
                }
            }
        }
    }
}
