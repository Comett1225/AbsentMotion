package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class AlightBlendNamesTest {
    private fun colourWith(blend: String): Int {
        val scene = Scene.parse(
            """<scene width="100" height="100" fps="30" totalTime="1000" bgcolor="#ffffffff">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect" blending="$blend"><transform><location value="50,50,0"/></transform><property name="size" type="vec2" value="100,100"/><fillColor value="#ffff0000"/></shape></scene>"""
        )
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            return engine.render(0, 100, 100).getRGB(50, 50) and 0xffffff
        }
    }

    @Test fun alightsDifferenceAndAddNamesBlendLikeOurOwn() {
        assertEquals(colourWith("diff"), colourWith("difference"))
        assertEquals(colourWith("linear-dodge"), colourWith("add"))
        assertEquals(0x00ffff, colourWith("difference"))
    }
}
