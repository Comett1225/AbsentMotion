package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class BackdropEffectsTest {
    private val root = File("..").canonicalFile

    @Test fun spilledWaveWarpClearsUnwarpedFootage() {
        val scene = Scene.parse(
            """<scene width="100" height="100" fps="30" totalTime="1000" bgcolor="#00000000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="50,50,0"/></transform>
            <property name="size" type="vec2" value="50,50"/><fillColor value="#ffff0000"/></shape>
            <shape id="2" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="50,50,0"/></transform>
            <property name="size" type="vec2" value="50,50"/><fillColor value="#ffffffff"/>
            <effect id="absent.backdrop"><property name="spill" type="bool" value="true"/></effect>
            <effect id="absent.flip"><property name="shading" type="float" value="0"/></effect>
            <effect id="absent.wavewarp"><property name="phase" type="float" value="0.25"/><property name="spacing" type="float" value="0"/>
            <property name="warp" type="float" value="0"/><property name="magnitude" type="float" value="25"/></effect>
            </shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(0, 100, 100)
            assertEquals(0xffff0000.toInt(), image.getRGB(50, 50))
            assertEquals(0, image.getRGB(90, 50) ushr 24)
        }
    }

    @Test fun spillingCopyBackgroundKeepsTheBackgroundOutsideTheLayer() {
        val scene = Scene.parse(
            """<scene width="100" height="100" fps="30" totalTime="1000" bgcolor="#00000000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="50,50,0"/></transform>
            <property name="size" type="vec2" value="50,50"/><fillColor value="#ffff0000"/></shape>
            <shape id="2" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="50,50,0"/></transform>
            <property name="size" type="vec2" value="20,20"/><fillColor value="#ffffffff"/>
            <effect id="absent.backdrop"><property name="mask" type="bool" value="true"/><property name="spill" type="bool" value="true"/></effect>
            <effect id="absent.wavewarp"><property name="phase" type="float" value="0.25"/><property name="spacing" type="float" value="0"/>
            <property name="warp" type="float" value="0"/><property name="magnitude" type="float" value="10"/></effect>
            </shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(0, 100, 100)
            assertEquals(listOf(0xffff0000, 0xffff0000, 0xffff0000).map { it.toInt() }, listOf(5 to 5, 95 to 50, 50 to 95).map { (x, y) -> image.getRGB(x, y) })
        }
    }

    @Test fun mirroredBackdropTilesUseTheCopiedFrameBeyondItsEdges() {
        val scene = Scene.parse(
            """<scene width="100" height="100" fps="30" totalTime="1000" bgcolor="#00000000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="50,50,0"/></transform>
            <property name="size" type="vec2" value="50,50"/><fillColor value="#ffff0000"/></shape>
            <shape id="2" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="75,50,0"/></transform>
            <property name="size" type="vec2" value="25,50"/><fillColor value="#ff0000ff"/></shape>
            <shape id="3" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="65,50,0"/></transform>
            <property name="size" type="vec2" value="100,70"/><fillColor value="#ffffffff"/>
            <effect id="absent.backdrop"><property name="spill" type="bool" value="true"/></effect>
            <effect id="absent.tiles"><property name="mirror" type="bool" value="true"/><property name="zoom" type="float" value="2"/></effect>
            <effect id="absent.wavewarp"><property name="phase" type="float" value="0.25"/><property name="spacing" type="float" value="0"/>
            <property name="warp" type="float" value="0"/><property name="magnitude" type="float" value="25"/></effect>
            </shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(0, 100, 100)
            assertEquals(listOf(0xffff0000, 0xff0000ff, 0xff0000ff, 0xffff0000).map { it.toInt() },
                listOf(8, 32, 63, 94).map { image.getRGB(it, 50) })
        }
    }

    @Test fun aSeeThroughLayerCopyingTheBackgroundLeavesItAsItWas() {
        val scene = Scene.parse(
            """<scene width="100" height="100" fps="30" totalTime="1000" bgcolor="#00000000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="50,50,0"/></transform>
            <property name="size" type="vec2" value="50,50"/><fillColor value="#ffff0000"/></shape>
            <shape id="2" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="50,50,0"/></transform>
            <property name="size" type="vec2" value="20,20"/><fillColor value="#80ffffff"/>
            <effect id="absent.backdrop"><property name="mask" type="bool" value="true"/><property name="spill" type="bool" value="true"/></effect>
            </shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val pixel = engine.render(0, 100, 100).getRGB(50, 50)
            assertEquals("alpha", 255, pixel ushr 24)
            assertEquals("red", 255.0, (pixel shr 16 and 255).toDouble(), 2.0)
            assertEquals("green", 0.0, (pixel shr 8 and 255).toDouble(), 2.0)
        }
    }

    @Test fun aBlurredCopyOfTheBackgroundFadesIntoThePictureWithoutARim() {
        val scene = Scene.parse(
            """<scene width="720" height="720" fps="30" totalTime="1000" bgcolor="#ff808080">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="360,360,0"/></transform>
            <property name="size" type="vec2" value="200,150"/><fillColor value="#ffffffff"/>
            <effect id="absent.backdrop"><property name="mask" type="bool" value="true"/><property name="spill" type="bool" value="true"/></effect>
            <effect id="absent.blur"><property name="radius" type="float" value="20"/></effect>
            </shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val image = engine.render(0, 720, 720)
            assertEquals(listOf(0xff808080, 0xff808080, 0xff808080).map { it.toInt() }, listOf(160, 165, 360).map { image.getRGB(it, 360) })
        }
    }

    @Test fun aCopyThatReachesOutsideOverHalfSeeThroughFootageKeepsItsAlpha() {
        val scene = Scene.parse(
            """<scene width="100" height="100" fps="30" totalTime="1000" bgcolor="#00000000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="50,50,0"/></transform>
            <property name="size" type="vec2" value="50,50"/><fillColor value="#80ff0000"/></shape>
            <shape id="2" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="50,50,0"/></transform>
            <property name="size" type="vec2" value="20,20"/><fillColor value="#ffffffff"/>
            <effect id="absent.backdrop"><property name="mask" type="bool" value="true"/><property name="spill" type="bool" value="true"/></effect>
            </shape></scene>"""
        )
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(scene, null)
            val pixel = engine.render(0, 100, 100).getRGB(50, 50)
            assertEquals("alpha", 128.0, (pixel ushr 24).toDouble(), 2.0)
            assertEquals("red", 255.0, (pixel shr 16 and 255).toDouble(), 2.0)
        }
    }
}
