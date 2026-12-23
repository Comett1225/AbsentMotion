package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class TilesWholeLayerTest {
    private fun picture(): File {
        val image = BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 100) for (x in 0 until 100) image.setRGB(x, y, if (x < 50) Color.RED.rgb else Color.BLUE.rgb)
        return File.createTempFile("tiles", ".png").also { ImageIO.write(image, "png", it); it.deleteOnExit() }
    }

    private fun scene(file: File, x: Int, mirror: Int) = Scene.parse(
        """<scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="1000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="${file.toURI().toString().replaceFirst("file:/", "file:///")}">
        <transform><location value="$x,100,0"/></transform><property name="size" type="vec2" value="50,50"/>
        <effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="1"/><property name="mirror" type="float" value="$mirror"/></effect></shape></scene>"""
    )

    private fun groupScene(x: Int) = Scene.parse(
        """<scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#ff000000"><embedScene id="10" label="Group" startTime="0" endTime="1000">
        <transform><location value="100,100,0"/></transform>
        <scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#00000000">
        <shape id="11" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="${x - 25},100,0"/></transform>
        <property name="size" type="vec2" value="25,50"/><fillColor value="#ffff0000"/></shape>
        <shape id="12" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="${x + 25},100,0"/></transform>
        <property name="size" type="vec2" value="25,50"/><fillColor value="#ff0000ff"/></shape></scene>
        <effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="1"/></effect></embedScene></scene>"""
    )

    private fun colourAt(x: Int, y: Int, image: BufferedImage): String {
        val p = image.getRGB(x, y)
        val r = p shr 16 and 255
        val b = p and 255
        return when { r > 200 && b < 60 -> "red"; b > 200 && r < 60 -> "blue"; r < 30 && b < 30 -> "black"; else -> "other" }
    }

    private fun render(x: Int, mirror: Int): List<String> {
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene(picture(), x, mirror), null)
            val image = engine.render(0, 200, 200)
            return listOf(25, 75, 125, 175).map { colourAt(it, 100, image) }
        }
    }

    @Test fun aLayerBesideTheCanvasStillFillsItWithTiles() {
        assertEquals(listOf("red", "blue", "red", "blue"), render(250, 0))
    }

    @Test fun aLayerPartlyOffTheCanvasKeepsItsHiddenHalfInTheTiles() {
        assertEquals(listOf("red", "blue", "red", "blue"), render(230, 0))
    }

    @Test fun mirroredTilesAlsoFillAnOffCanvasLayer() {
        assertEquals(listOf("red", "blue", "blue", "red"), render(250, 1))
    }

    @Test fun warpsAfterTilesStillFindTilesPastTheScreenEdge() {
        val root = File("..").canonicalFile
        val warps = listOf(
            """<effect id="absent.twirl" hidden="false"><property name="strength" type="float" value="0.5"/><property name="radius" type="float" value="1.5"/></effect>""",
            """<effect id="absent.wavewarp" hidden="false"/>""",
        )
        for (warp in warps) {
            val scene = Scene.parse(
                """<scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="1000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="${picture().toURI().toString().replaceFirst("file:/", "file:///")}">
                <transform><location value="100,100,0"/></transform><property name="size" type="vec2" value="200,200"/>
                <effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="1"/><property name="mirror" type="float" value="1"/></effect>$warp</shape></scene>"""
            )
            DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
                engine.setScene(scene, null)
                val image = engine.render(0, 200, 200)
                val black = (0 until 200).sumOf { y -> (0 until 200).count { x -> colourAt(x, y, image) == "black" } }
                assertEquals(warp, 0, black)
            }
        }
    }

    @Test fun aLayerInsideTheCanvasIsUnchanged() {
        assertEquals(listOf("blue", "red", "blue", "red"), render(100, 0))
    }

    @Test fun insideTilesKeepMirroredLayerSizedTilesOverTheWholeFrameForAMovedScaledLayer() {
        val root = File("..").canonicalFile
        val scene = Scene.parse(
            """<scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="1000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="${picture().toURI().toString().replaceFirst("file:/", "file:///")}">
            <transform><location value="60,60,0"/><scale value="0.5,0.5"/></transform><property name="size" type="vec2" value="50,50"/>
            <effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="2"/><property name="mirror" type="bool" value="true"/><property name="sizing" type="float" value="2"/></effect></shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(0, 200, 200)
            for (y in listOf(15, 100, 190)) {
                assertEquals("row $y", listOf("red", "red", "blue", "blue", "red", "red", "blue", "blue"), listOf(22, 47, 72, 97, 122, 147, 172, 192).map { colourAt(it, y, image) })
            }
            assertEquals(0, (0 until 200).sumOf { y -> (0 until 200).count { x -> colourAt(x, y, image) == "black" } })
        }
    }

    @Test fun tilesOnATurnedLayerMeetWithoutGaps() {
        val root = File("..").canonicalFile
        for (sizing in listOf(0, 2)) {
            val scene = Scene.parse(
                """<scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="1000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="${picture().toURI().toString().replaceFirst("file:/", "file:///")}">
                <transform><location value="100,100,0"/><rotation value="25"/></transform><property name="size" type="vec2" value="40,40"/>
                <effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="1"/><property name="mirror" type="bool" value="true"/><property name="sizing" type="float" value="$sizing"/></effect></shape></scene>"""
            )
            DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
                engine.setScene(scene, null)
                val image = engine.render(0, 200, 200)
                assertEquals("sizing $sizing", 0, (0 until 200).sumOf { y -> (0 until 200).count { x -> colourAt(x, y, image) == "black" } })
            }
        }
    }

    @Test fun aGroupBesideTheCanvasStillFillsItWithTiles() {
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(groupScene(250), null)
            val image = engine.render(0, 200, 200)
            assertEquals(listOf("red", "blue", "red", "blue"), listOf(25, 75, 125, 175).map { colourAt(it, 100, image) })
        }
    }

    @Test fun aGroupInsideTheCanvasTilesFromItsOwnContent() {
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(groupScene(100), null)
            val image = engine.render(0, 200, 200)
            assertEquals(listOf("blue", "red", "blue", "red"), listOf(25, 75, 125, 175).map { colourAt(it, 100, image) })
        }
    }

    @Test fun tilesOnAGroupAndItsChildKeepThePictureVisible() {
        val root = File("..").canonicalFile
        val tiles = """<effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="1"/></effect>"""
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            for ((group, child) in listOf(tiles to "", "" to tiles, tiles to tiles)) {
                val scene = Scene.parse(
                    """<scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#ff000000">
                    <embedScene id="10" startTime="0" endTime="1000"><transform><location value="100,100,0"/></transform>
                    <scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#00000000">
                    <shape id="11" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="100,100,0"/></transform>
                    <property name="size" type="vec2" value="50,50"/><fillColor value="#ffff0000"/>$child</shape>
                    </scene>$group</embedScene></scene>"""
                )
                engine.setScene(scene, null)
                val image = engine.render(0, 200, 200)
                assertEquals("group=${group.isNotEmpty()}, child=${child.isNotEmpty()}",
                    listOf("red", "red", "red", "red"), listOf(25, 75, 125, 175).map { colourAt(it, 100, image) })
            }
        }
    }

    private val quad: String by lazy {
        val image = BufferedImage(160, 90, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 90) for (x in 0 until 160) image.setRGB(x, y, if (y < 45) (if (x < 80) 0xff0000 else 0x00ff00) else (if (x < 80) 0x0000ff else 0xffff00))
        File.createTempFile("quad", ".png").also { ImageIO.write(image, "png", it); it.deleteOnExit() }.toURI().toString().replaceFirst("file:/", "file:///")
    }

    private fun quadScene(body: String) =
        """<scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#ff000000"><media uri="$quad" type="image/png" width="160" height="90"/>$body</scene>"""

    private fun quadLayer(effects: String, transform: String = "", half: String = "48,27", at: String = "100,100", id: Int = 1) =
        """<shape id="$id" startTime="0" endTime="1000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$quad"><transform><location value="$at,0"/>$transform</transform><property name="size" type="vec2" value="$half"/>$effects</shape>"""

    private fun quadGroup(child: String, effects: String, transform: String = "", inner: String = "") =
        """<embedScene id="10" label="Group" startTime="0" endTime="1000"><transform><location value="100,100,0"/>$transform</transform><scene width="200" height="200" fps="30" totalTime="1000" bgcolor="#00000000" $inner>$child</scene>$effects</embedScene>"""

    private fun tiles(sizing: Int = 0, mirror: Boolean = true, zoom: Float = 1f) =
        """<effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="$zoom"/><property name="mirror" type="bool" value="$mirror"/><property name="sizing" type="float" value="$sizing"/></effect>"""

    private fun quadColour(p: Int): String {
        val r = p shr 16 and 255
        val g = p shr 8 and 255
        val b = p and 255
        return when {
            r > 200 && g < 60 && b < 60 -> "red"
            g > 200 && r < 60 && b < 60 -> "green"
            b > 200 && r < 60 && g < 60 -> "blue"
            r > 200 && g > 200 && b < 60 -> "yellow"
            r < 30 && g < 30 && b < 30 -> "black"
            else -> "other"
        }
    }

    private fun <T> quadEngine(block: (DesktopEngine) -> T): T {
        val root = File("..").canonicalFile
        return DesktopEngine(root.resolve("shared/assets"), root).use(block)
    }

    private fun DesktopEngine.shot(body: String, time: Int = 0): BufferedImage {
        setScene(Scene.parse(quadScene(body)), null)
        return render(time, 200, 200)
    }

    private fun blackIn(image: BufferedImage) = (0 until 200).sumOf { y -> (0 until 200).count { x -> quadColour(image.getRGB(x, y)) == "black" } }

    @Test fun aCroppedLayerTilesTheWholeFrameInEveryPoseAndSizing() {
        val crops = mapOf(
            "even" to """<effect id="absent.crop" hidden="false"><property name="left" type="float" value="0.22"/><property name="right" type="float" value="0.22"/></effect>""",
            "uneven" to """<effect id="absent.crop" hidden="false"><property name="left" type="float" value="0.3"/><property name="top" type="float" value="0.15"/><property name="right" type="float" value="0.1"/><property name="bottom" type="float" value="0.05"/></effect>""",
            "keyed" to """<effect id="absent.crop" hidden="false"><property name="left" type="float"><kf t="0" v="0"/><kf t="1" v="0.4"/></property><property name="right" type="float" value="0.1"/></effect>""",
        )
        val poses = mapOf("upright" to "", "turned" to """<rotation value="30"/>""", "upside down" to """<rotation value="180"/>""", "flipped" to """<scale value="-1,1"/>""")
        quadEngine { engine ->
            for ((crop, effect) in crops) for ((pose, transform) in poses) for (sizing in 0..2) {
                assertEquals("$crop $pose sizing $sizing", 0, blackIn(engine.shot(quadLayer(effect + tiles(sizing), transform), 500)))
            }
        }
    }

    @Test fun aCroppedLayerRepeatsOnlyItsCroppedPictureSideBySide() {
        val crop = """<effect id="absent.crop" hidden="false"><property name="left" type="float" value="0.25"/><property name="right" type="float" value="0.25"/></effect>"""
        quadEngine { engine ->
            val image = engine.shot(quadLayer(crop + tiles(mirror = false), half = "96,27"))
            assertEquals(listOf("green", "red", "green", "red"), listOf(30, 76, 124, 172).map { quadColour(image.getRGB(it, 90)) })
        }
    }

    @Test fun aCropAfterTilesStillCutsTheTilesToTheCroppedBox() {
        val crop = """<effect id="absent.crop" hidden="false"><property name="left" type="float" value="0.22"/><property name="right" type="float" value="0.22"/></effect>"""
        quadEngine { engine ->
            val image = engine.shot(quadLayer(tiles() + crop))
            assertEquals("black", quadColour(image.getRGB(20, 100)))
            assertEquals("black", quadColour(image.getRGB(100, 20)))
            assertEquals("red", quadColour(image.getRGB(90, 90)))
        }
    }

    @Test fun tilesOnACopyBackgroundLayerStillRepeatTheWholeBackground() {
        val adjustment = """<shape id="2" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="100,100,0"/></transform><property name="size" type="vec2" value="40,40"/><fillColor value="#ffffffff"/><effect id="absent.backdrop" hidden="false"><property name="spill" type="bool" value="true"/></effect>${tiles(mirror = false, zoom = 2f)}</shape>"""
        quadEngine { engine ->
            val image = engine.shot(quadLayer("", half = "100,100") + adjustment)
            assertEquals(listOf("red", "green", "blue", "yellow", "green"), listOf(75 to 75, 125 to 75, 75 to 125, 125 to 125, 25 to 75).map { (x, y) -> quadColour(image.getRGB(x, y)) })
        }
    }

    @Test fun tilesOnAGroupThatSpillsPastItsFrameRepeatItsContent() {
        quadEngine { engine ->
            val image = engine.shot(quadGroup(quadLayer("", half = "185,185"), tiles(mirror = false), """<scale value="0.3,0.3"/>"""))
            assertEquals(listOf("red", "green", "blue", "yellow"), listOf(60 to 60, 140 to 60, 60 to 140, 140 to 140).map { (x, y) -> quadColour(image.getRGB(x, y)) })
        }
    }

    @Test fun tilesOnATurnedGroupFillTheFrame() {
        quadEngine { engine ->
            for (turn in listOf(10, 30, 180)) {
                assertEquals("turned $turn", 0, blackIn(engine.shot(quadGroup(quadLayer("", half = "30,30"), tiles(), """<rotation value="$turn"/>"""))))
            }
        }
    }

    @Test fun tilesOnAGroupRepeatOnlyWhatItShows() {
        val crop = """<effect id="absent.crop" hidden="false"><property name="left" type="float" value="0.22"/><property name="right" type="float" value="0.22"/></effect>"""
        quadEngine { engine ->
            assertEquals("cropped child", 0, blackIn(engine.shot(quadGroup(quadLayer(crop, half = "60,34"), tiles()))))
            assertEquals("cropped child, turned group", 0, blackIn(engine.shot(quadGroup(quadLayer(crop, half = "60,34"), tiles(), """<rotation value="30"/>"""))))
            assertEquals("fixed frame", 0, blackIn(engine.shot(quadGroup(quadLayer("", half = "180,60"), tiles(), """<scale value="0.5,0.5"/>""", """precompose="fixedResolution""""))))
        }
    }

    @Test fun aCropAfterTilesOnAGroupKeepsTheTilesInsideTheKeptPart() {
        val crop = """<effect id="absent.crop" hidden="false"><property name="left" type="float" value="0.25"/></effect>"""
        quadEngine { engine ->
            val points = listOf(60 to 100, 60 to 40, 150 to 40, 150 to 160, 110 to 100)
            val whole = engine.shot(quadGroup(quadLayer("", half = "100,100"), tiles(mirror = false, zoom = 2f)))
            val cropped = engine.shot(quadGroup(quadLayer("", half = "100,100"), tiles(mirror = false, zoom = 2f) + crop))
            assertEquals(points.map { (x, y) -> quadColour(whole.getRGB(x, y)) }, points.map { (x, y) -> quadColour(cropped.getRGB(x, y)) })
            assertEquals("black", quadColour(cropped.getRGB(20, 100)))
        }
    }

    @Test fun tilesOnATiltedLayerBiggerThanTheFrameKeepItsWholePlane() {
        fun tilted(effects: String) = """<shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="100,100,0"/><tilt value="60,0"/></transform>
            <property name="size" type="vec2" value="200,200"/><fillColor value="#ffff0000"/>$effects</shape>"""
        quadEngine { engine ->
            val plain = blackIn(engine.shot(tilted("")))
            val tiled = blackIn(engine.shot(tilted(tiles())))
            assertTrue("$tiled black with Tiles, $plain without", tiled <= plain)
        }
    }

    @Test fun tilesOnATiltedLayerFillTheWholeFrame() {
        quadEngine { engine ->
            for (tilt in listOf("25,0", "0,25", "-30,0", "15,15", "0,-20")) {
                assertEquals("tilt $tilt", 0, blackIn(engine.shot(quadLayer(tiles(), """<tilt value="$tilt"/>"""))))
            }
        }
    }

    @Test fun tilesOnAZoomedLayerBiggerThanTheCaptureLimitWrapWithoutBlackBars() {
        val zoomed = """<scale value="25,25"/>"""
        val hue = """<effect id="absent.huesaturation" hidden="false"><property name="hue" type="float" value="0.3"/></effect>"""
        quadEngine { engine ->
            val pushed = engine.shot(quadLayer(tiles(mirror = false), zoomed, "100,100", "2540,100"))
            assertEquals(listOf("green", "yellow", "red", "blue"), listOf(20 to 50, 20 to 150, 100 to 50, 100 to 150).map { (x, y) -> quadColour(pushed.getRGB(x, y)) })
            assertEquals("pushed", 0, blackIn(pushed))
            assertEquals("pushed under another effect", 0, blackIn(engine.shot(quadLayer(hue + tiles(mirror = false), zoomed, "100,100", "2540,100"))))
            assertEquals("cropped tiles", 0, blackIn(engine.shot(quadLayer(tiles(mirror = false, zoom = 50f), zoomed, "100,100"))))
        }
    }
}
