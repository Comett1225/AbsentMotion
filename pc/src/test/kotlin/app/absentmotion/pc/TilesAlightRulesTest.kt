package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class TilesAlightRulesTest {
    private val root = File(System.getProperty("am.repo"))

    private val ramp: File by lazy {
        val image = BufferedImage(240, 400, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 400) for (x in 0 until 240) image.setRGB(x, y, (x * 255 / 239 shl 16) or (y * 255 / 399 shl 8) or 128)
        File.createTempFile("ramp", ".png").also { ImageIO.write(image, "png", it); it.deleteOnExit() }
    }

    private fun uri(file: File) = file.toURI().toString().replaceFirst("file:/", "file:///")

    private fun tiles(offset: Float, vertical: Boolean = false, mirror: Boolean = false) =
        """<effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="1"/><property name="offset" type="float" value="$offset"/>
        <property name="mirror" type="bool" value="$mirror"/><property name="vertical" type="bool" value="$vertical"/><property name="sizing" type="float" value="2"/></effect>"""

    private fun layer(transform: String, effects: String, half: String = "120,200") =
        """<shape id="1" startTime="0" endTime="1000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="${uri(ramp)}">
        <transform>$transform</transform><property name="size" type="vec2" value="$half"/>$effects</shape>"""

    private fun render(body: String, width: Int = 720, height: Int = 1280): BufferedImage = DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
        engine.setScene(Scene.parse("""<scene width="$width" height="$height" fps="30" totalTime="1000" bgcolor="#ff000000"><media uri="${uri(ramp)}" type="image/png" width="240" height="400"/>$body</scene>"""), null)
        engine.render(0, width, height)
    }

    private fun red(image: BufferedImage, x: Int, y: Int) = image.getRGB(x, y) shr 16 and 255
    private fun green(image: BufferedImage, x: Int, y: Int) = image.getRGB(x, y) shr 8 and 255

    private fun near(expected: Int, actual: Int, what: String) = assertTrue("$what: expected about $expected, got $actual", Math.abs(expected - actual) <= 6)

    @Test fun offsetMovesEveryOtherRowLikeAlightMotion() {
        for (offset in listOf(0.25f, 0.75f)) {
            val image = render(layer("""<location value="360,640,0"/>""", tiles(offset)))
            val shift = Math.round(offset * 240)
            for (x in listOf(30, 200, 330, 610)) {
                val home = red(image, Math.floorMod(x + shift - 240, 240) + 240, 640)
                near(home, red(image, x, 300), "row above at $x, offset $offset")
                near(home, red(image, x, 980), "row below at $x, offset $offset")
                near(red(image, Math.floorMod(x - 240, 240) + 240, 640), red(image, x, 640), "own row at $x")
            }
        }
    }

    @Test fun verticalOffsetMovesEveryOtherColumnDownLikeAlightMotion() {
        val image = render(layer("""<location value="360,640,0"/>""", tiles(0.25f, vertical = true)))
        for (y in listOf(470, 640, 900)) {
            val home = green(image, 360, Math.floorMod(y - 100 - 440, 400) + 440)
            near(home, green(image, 120, y), "column left at $y")
            near(home, green(image, 600, y), "column right at $y")
        }
    }

    @Test fun tilesOnAChildOfAScaledGroupStopAtTheGroupFrame() {
        val child = layer("""<location value="360,640,0"/>""", tiles(0f), "400,400")
        val image = render("""<embedScene id="10" label="Group" startTime="0" endTime="1000"><transform><location value="360,640,0"/><scale value="0.6,0.6"/></transform>
            <scene width="720" height="1280" fps="30" totalTime="1000" bgcolor="#00000000">$child</scene></embedScene>""")
        val lit = (0 until 720).filter { x -> (0 until 1280 step 16).any { y -> image.getRGB(x, y).let { p -> maxOf(p shr 16 and 255, p shr 8 and 255, p and 255) > 12 } } }
        assertEquals(144, lit.first())
        assertEquals(575, lit.last())
    }

    @Test fun aPinchBetweenTwoTilesLeavesNoHolesOnATurnedLayer() {
        val pinch = """<effect id="absent.bulge" hidden="false"><property name="amount" type="float" value="-1"/><property name="radius" type="float" value="0.825"/>
            <property name="reach" type="float" value="1"/><property name="curve" type="float" value="1"/></effect>"""
        val mirrored = """<effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="1"/><property name="mirror" type="bool" value="true"/><property name="sizing" type="float" value="2"/></effect>"""
        val image = render(layer("""<location value="360,640,0"/><rotation value="45"/><scale value="0.65,0.65"/>""", mirrored + pinch + mirrored))
        val dark = (0 until 1280 step 4).sumOf { y -> (0 until 720 step 4).count { x -> image.getRGB(x, y).let { p -> maxOf(p shr 16 and 255, p shr 8 and 255, p and 255) < 12 } } }
        assertTrue("dark samples: $dark", dark < 600)
    }

    @Test fun cropInsideTilesShrinksTheImageAtHalfAndQuarter() {
        fun inside(zoom: Float) =
            """<effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="$zoom"/><property name="sizing" type="float" value="2"/></effect>"""
        fun blue(image: BufferedImage, x: Int, y: Int) = image.getRGB(x, y) and 255
        val full = render(layer("""<location value="360,640,0"/>""", inside(1f)))
        assertTrue(blue(full, 260, 640) > 100)
        assertTrue(blue(full, 360, 640) > 100)
        val half = render(layer("""<location value="360,640,0"/>""", inside(0.5f)))
        assertTrue(blue(half, 360, 640) > 100)
        assertTrue(blue(half, 260, 640) < 12)
        val quarter = render(layer("""<location value="360,640,0"/>""", inside(0.25f)))
        assertTrue(blue(quarter, 360, 640) > 100)
        assertTrue(blue(quarter, 310, 640) < 12)
    }
}
