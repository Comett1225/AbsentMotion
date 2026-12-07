package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class ChromaKeyNeutralTest {
    private val root = File("..").canonicalFile

    private fun key(colour: String, style: Int) =
        """<effect id="absent.chromakey" hidden="false"><property name="key" type="color" value="$colour"/><property name="style" type="float" value="$style"/></effect>"""

    private fun scene(style: Int) = Scene.parse(
        """<scene width="400" height="400" fps="30" totalTime="1000" bgcolor="#ff000000"><embedScene id="10" startTime="0" endTime="1000">
        <transform><location value="200,200,0"/></transform><scene width="400" height="400" fps="30" totalTime="1000" bgcolor="#00000000">
        <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="200,200,0"/></transform><property name="size" type="vec2" value="400,400"/><fillColor value="#ff00ff00"/></shape>
        <shape id="2" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="200,200,0"/></transform><property name="size" type="vec2" value="100,100"/><fillColor value="#ff606060"/></shape>
        </scene>${key("#ff00ff00", style)}${key("#ff000000", style)}</embedScene></scene>"""
    )

    @Test fun aGreyObjectSurvivesGreenThenBlackKeysAtDefaultSettings() {
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            for (style in 0..1) {
                engine.setScene(scene(style), null)
                val image = engine.render(0, 400, 400)
                assertEquals("grey stays, style $style", 0x60, image.getRGB(200, 200) shr 8 and 255)
                assertEquals("green goes, style $style", 0, image.getRGB(20, 20) shr 8 and 255)
            }
        }
    }
}
