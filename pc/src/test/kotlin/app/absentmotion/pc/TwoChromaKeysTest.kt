package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class TwoChromaKeysTest {
    private fun key(color: String, style: Int) =
        """<effect id="absent.chromakey"><property name="key" type="color" value="$color"/><property name="style" type="float" value="$style"/></effect>"""

    private fun advanced(color: String) =
        """<effect id="absent.advancedchromakey"><property name="c1color" type="color" value="$color"/><property name="c2active" type="float" value="0"/><property name="c3active" type="float" value="0"/><property name="c4active" type="float" value="0"/></effect>"""

    private fun alphas(vararg keys: String, colours: List<String> = listOf("#ffff0000", "#ff00ff00", "#ff0000ff")): List<Int> {
        val scene = Scene.parse(
            """<scene width="600" height="100" fps="30" totalTime="1000" bgcolor="#00000000">
            ${colours.mapIndexed { i, c -> """<shape id="${i + 1}" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="${100 + 200 * i},50,0"/></transform><property name="size" type="vec2" value="100,100"/><fillColor value="$c"/>${keys.joinToString("")}</shape>""" }.joinToString("")}
            </scene>"""
        )
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val out = engine.render(0, 600, 100)
            return listOf(100, 300, 500).map { out.getRGB(it, 50) ushr 24 }
        }
    }

    @Test fun twoKeysOnOneLayerEachRemoveOnlyTheirOwnColour() {
        for (style in 0..1) {
            assertEquals(listOf(255, 0, 255), alphas(key("#ff00ff00", style)))
            assertEquals(listOf(255, 0, 0), alphas(key("#ff00ff00", style), key("#ff0000ff", style)))
        }
    }

    @Test fun aBlackKeyKeepsAGreyObjectNextToAGreenKey() {
        val shades = listOf("#ff606060", "#ff000000", "#ff00ff00")
        for (style in 0..1) assertEquals("style $style", listOf(255, 0, 0), alphas(key("#ff00ff00", style), key("#ff000000", style), colours = shades))
        assertEquals("advanced", listOf(255, 0, 0), alphas(advanced("#ff00ff00"), advanced("#ff000000"), colours = shades))
        assertEquals("white key keeps grey", listOf(255, 255, 0), alphas(key("#ff00ff00", 0), key("#ffffffff", 0), colours = shades))
    }
}
