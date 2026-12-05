package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class TilesTurnedZoomTest {
    private fun picture(): File {
        val image = BufferedImage(360, 640, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 640) for (x in 0 until 360) image.setRGB(x, y, if ((x / 60 + y / 60) % 2 == 0) Color.RED.rgb else Color.BLUE.rgb)
        return File.createTempFile("tiles-turned", ".png").also { ImageIO.write(image, "png", it); it.deleteOnExit() }
    }

    private fun tiles(mirror: Boolean) = """<effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="1"/><property name="mirror" type="bool" value="$mirror"/></effect>"""

    private fun gaps(body: String): Int {
        val scene = Scene.parse("""<scene width="360" height="640" fps="30" totalTime="1000" bgcolor="#ff000000">$body</scene>""")
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(0, 360, 640)
            return (0 until 640).sumOf { y -> (0 until 360).count { x -> val p = image.getRGB(x, y); (p shr 16 and 255) < 30 && (p and 255) < 30 } }
        }
    }

    private fun turn(rotation: Float, scale: Float) = """<transform><location value="180,320,0"/><rotation value="$rotation"/><scale value="$scale,$scale"/></transform>"""

    private fun halves() = """<shape id="11" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="90,320,0"/></transform>
        <property name="size" type="vec2" value="180,640"/><fillColor value="#ffff0000"/></shape>
        <shape id="12" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="270,320,0"/></transform>
        <property name="size" type="vec2" value="180,640"/><fillColor value="#ff0000ff"/></shape>"""

    @Test fun turnedAndZoomedLayersAndGroupsLeaveNoGaps() {
        val file = picture().toURI().toString().replaceFirst("file:/", "file:///")
        val found = buildList {
            for (mirror in listOf(true, false)) for (scale in listOf(1f, 1.4f, 0.7f)) for (rotation in listOf(16.9f, 45f)) {
                val picture = """<shape id="1" startTime="0" endTime="1000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$file">${turn(rotation, scale)}<property name="size" type="vec2" value="360,640"/>${tiles(mirror)}</shape>"""
                val group = """<embedScene id="10" label="Group" startTime="0" endTime="1000">${turn(rotation, scale)}<scene width="360" height="640" fps="30" totalTime="1000" bgcolor="#00000000">${halves()}</scene>${tiles(mirror)}</embedScene>"""
                val inner = """<embedScene id="10" label="Group" startTime="0" endTime="1000"><transform><location value="180,320,0"/></transform><scene width="360" height="640" fps="30" totalTime="1000" bgcolor="#00000000">
                    <shape id="11" startTime="0" endTime="1000" fillType="color" s=".rect">${turn(rotation, scale)}<property name="size" type="vec2" value="360,640"/><fillColor value="#ffff0000"/>${tiles(mirror)}</shape></scene></embedScene>"""
                for ((kind, body) in listOf("picture" to picture, "group" to group, "layer in group" to inner)) {
                    val n = gaps(body)
                    if (n > 0) add("$kind mirror=$mirror scale=$scale rotation=$rotation gaps=$n")
                }
            }
        }
        assertEquals(found.joinToString("\n"), 0, found.size)
    }

    @Test fun aTurnedLayerWithAMovedPivotOrARotatingParentLeavesNoGaps() {
        val file = picture().toURI().toString().replaceFirst("file:/", "file:///")
        val found = buildList {
            for (mirror in listOf(true, false)) for (rotation in listOf(16.9f, 45f)) {
                val pivoted = """<shape id="1" startTime="0" endTime="1000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$file"><transform><location value="265,500,0"/><pivot value="85,180,0"/><rotation value="$rotation"/></transform><property name="size" type="vec2" value="360,640"/>${tiles(mirror)}</shape>"""
                val parented = """<nullobj id="4" label="Null" startTime="0" endTime="1000"><transform><location value="180,320,0"/><rotation value="$rotation"/><scale value="1.3,1.3"/></transform></nullobj>
                    <shape id="1" startTime="0" endTime="1000" parent="4" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$file"><transform><location value="0,0,0"/></transform><property name="size" type="vec2" value="360,640"/>${tiles(mirror)}</shape>"""
                for ((kind, body) in listOf("pivot" to pivoted, "parent" to parented)) {
                    val n = gaps(body)
                    if (n > 0) add("$kind mirror=$mirror rotation=$rotation gaps=$n")
                }
            }
        }
        assertEquals(found.joinToString("\n"), 0, found.size)
    }

    @Test fun aTurnedTiledLayerUnderACameraLeavesNoGaps() {
        val file = picture().toURI().toString().replaceFirst("file:/", "file:///")
        val found = buildList {
            for (mirror in listOf(true, false)) for (rotation in listOf(16.9f, 45f)) for (z in listOf(0f, 40f)) {
                val camera = """<camera id="9" startTime="0" endTime="1000" type="perspective"><transform><location value="180,320,-800"/></transform><fov value="60"/></camera>"""
                val layer = """<shape id="1" startTime="0" endTime="1000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$file"><transform><location value="180,320,$z"/><rotation value="$rotation"/></transform><property name="size" type="vec2" value="360,640"/>${tiles(mirror)}</shape>"""
                val n = gaps(camera + layer)
                if (n > 0) add("camera mirror=$mirror rotation=$rotation z=$z gaps=$n")
            }
        }
        assertEquals(found.joinToString("\n"), 0, found.size)
    }

    private fun gapsAt(body: String, ms: Int): Int {
        val scene = Scene.parse("""<scene width="360" height="640" fps="30" totalTime="2000" bgcolor="#ff000000">$body</scene>""")
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(ms, 360, 640)
            return (0 until 640).sumOf { y -> (0 until 360).count { x -> val p = image.getRGB(x, y); (p shr 16 and 255) < 30 && (p and 255) < 30 } }
        }
    }

    @Test fun tilesWithAShakeLeaveNoGaps() {
        val file = picture().toURI().toString().replaceFirst("file:/", "file:///")
        val shake = """<effect id="absent.autoshake" hidden="false"><property name="magnitude" type="float" value="60"/><property name="angle" type="float" value="20"/><property name="frequency" type="float" value="4"/></effect>"""
        val found = buildList {
            for (mirror in listOf(true, false)) for (shakeFirst in listOf(false, true)) for (ms in listOf(100, 400, 900)) {
                val effects = if (shakeFirst) shake + tiles(mirror) else tiles(mirror) + shake
                val layer = """<shape id="1" startTime="0" endTime="2000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$file"><transform><location value="180,320,0"/><scale value="1.2,1.2"/></transform><property name="size" type="vec2" value="360,640"/>$effects</shape>"""
                val n = gapsAt(layer, ms)
                if (n > 0) add("shakeFirst=$shakeFirst mirror=$mirror ms=$ms gaps=$n")
            }
        }
        assertEquals(found.joinToString("\\n"), 0, found.size)
    }

    @Test fun aTurnedTiledLayerInAZoomedInGroupLeavesNoGaps() {
        val found = buildList {
            for (mirror in listOf(true, false)) for (rotation in listOf(16.9f, 45f)) for (scale in listOf(1.3f, 2f)) {
                val child = """<shape id="11" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="200,300,0"/><rotation value="$rotation"/></transform><property name="size" type="vec2" value="180,320"/><fillColor value="#ffff0000"/>${tiles(mirror)}</shape>"""
                val body = """<embedScene id="10" label="Group" startTime="0" endTime="1000"><transform><location value="180,320,0"/><scale value="$scale,$scale"/></transform><scene width="360" height="640" fps="30" totalTime="1000" bgcolor="#00000000">$child</scene></embedScene>"""
                val n = gaps(body)
                if (n > 0) add("zoomed group scale=$scale mirror=$mirror rotation=$rotation gaps=$n")
            }
        }
        assertEquals(found.joinToString("\\n"), 0, found.size)
    }

    @Test fun aTiledLayerInATurnedGroupStopsAtTheGroupsFrame() {
        val child = """<shape id="11" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="180,320,0"/></transform><property name="size" type="vec2" value="180,320"/><fillColor value="#ffff0000"/>${tiles(true)}</shape>"""
        val body = """<embedScene id="10" label="Group" startTime="0" endTime="1000"><transform><location value="180,320,0"/><rotation value="16.9"/><scale value="1.1,1.1"/></transform><scene width="360" height="640" fps="30" totalTime="1000" bgcolor="#00000000">$child</scene></embedScene>"""
        org.junit.Assert.assertTrue(gaps(body) > 0)
    }
}
