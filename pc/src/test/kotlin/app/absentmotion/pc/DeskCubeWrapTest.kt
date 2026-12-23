package app.absentmotion.pc

import app.absentmotion.compat.EffectMigration
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

class DeskCubeWrapTest {
    @get:Rule val folder = TemporaryFolder()

    private fun scene(picture: File, side: Int) = """<scene width="$side" height="$side" fps="30" totalTime="1000" bgcolor="#ff202020">
        <shape id="1" startTime="0" endTime="1000" fillType="media" fillImage="${picture.toURI()}" mediaFillMode="fill" s=".rect"><transform><location value="${side / 2},${side / 2},0"/></transform>
        <property name="size" type="vec2" value="540,540"/><effect id="absent.cube"><property name="rotX" type="float" value="-20"/><property name="rotY" type="float" value="-35"/>
        <property name="edge" type="float" value="0.75"/><property name="perspective" type="float" value="0.2"/></effect></shape></scene>"""

    @Test fun aCubeOnAPictureBiggerThanTheFrameIsTheSameClosedCubeAsInABiggerFrame() {
        val picture = folder.newFile("uv.png")
        ImageIO.write(BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB).apply {
            for (y in 0 until 256) for (x in 0 until 256) setRGB(x, y, (255 shl 24) or (x shl 16) or (y shl 8) or 128)
        }, "png", picture)
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(Scene.parse(scene(picture, 1200)), null)
            val wide = engine.render(0, 1200, 1200)
            engine.setScene(Scene.parse(scene(picture, 600)), null)
            val small = engine.render(0, 600, 600)
            var wrong = 0
            for (y in 0 until 600) for (x in 0 until 600) {
                val a = wide.getRGB(x + 300, y + 300)
                val b = small.getRGB(x, y)
                if ((0..16 step 8).sumOf { abs((a shr it and 255) - (b shr it and 255)) } > 12) wrong++
            }
            assertTrue("$wrong of 360000 pixels differ", wrong < 600)
        }
    }

    @Test fun anImportedAlightCubeKeepsItsSizesOnATurnedLayerAndRepeatsACroppedPicture() {
        val root = File("..").canonicalFile
        val pack = root.resolve("shared/assets/effects")
        val migration = EffectMigration.parse(pack.resolve("foreign.json").readText(), EffectCatalog.parse { pack.resolve(it).inputStream() })
        fun cube(height: String, depth: String, extra: String = "", turn: String = "0") = migration.migrate(Scene.parse("""<scene width="1080" height="1080" fps="30" totalTime="1000" bgcolor="#ff000000">
            <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="540,540,0"/><rotation value="$turn"/></transform><fillColor value="#ffffffff"/>
            <property name="size" type="vec2" value="540,405"/><effect id="com.alightcreative.effects.cube2"><property name="height" type="float" value="$height"/>
            <property name="depth" type="float" value="$depth"/>$extra</effect></shape></scene>""")).scene
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            fun face(scene: Scene): Pair<Double, Double> {
                engine.setScene(scene, null)
                val image = engine.render(0, 540, 540)
                fun lit(x: Int, y: Int) = (image.getRGB(x, y) shr 8 and 255) > 40
                return (0 until 540).count { lit(it, 270) }.toDouble() to (0 until 540).count { lit(270, it) }.toDouble()
            }
            val (width, height) = face(cube("1", "1"))
            assertEquals(135.0, width, 3.0)
            assertEquals(1.5, face(cube("1", "3")).first / width, 0.03)
            assertEquals(0.5, face(cube("0.5", "1")).second / height, 0.03)
            assertEquals(width, face(cube("1", "1", turn = "90")).first, 3.0)
            assertEquals(width, face(cube("1", "1", """<property name="texCrop" type="float" value="2" />""")).first, 3.0)
        }
    }

    @Test fun aNewCubeLooksLikeAnImportedAlightCubeAtItsDefaults() {
        val picture = folder.newFile("uv.png")
        ImageIO.write(BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB).apply {
            for (y in 0 until 256) for (x in 0 until 256) setRGB(x, y, (255 shl 24) or (x shl 16) or (y shl 8) or 128)
        }, "png", picture)
        val root = File("..").canonicalFile
        val pack = root.resolve("shared/assets/effects")
        val catalog = EffectCatalog.parse { pack.resolve(it).inputStream() }
        val migration = EffectMigration.parse(pack.resolve("foreign.json").readText(), catalog)
        fun layer(effect: String) = Scene.parse("""<scene width="720" height="720" fps="30" totalTime="1000" bgcolor="#ff000000">
            <shape id="1" startTime="0" endTime="1000" fillType="media" fillImage="${picture.toURI()}" mediaFillMode="fill" s=".rect"><transform><location value="360,360,0"/></transform>
            <property name="size" type="vec2" value="540,540"/>$effect</shape></scene>""")
        val added = layer(catalog.find("absent.cube")!!.instance().toXml().substringAfter("?>"))
        val imported = migration.migrate(layer("""<effect id="com.alightcreative.effects.cube2"/>""")).scene
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(added, null)
            val a = engine.render(0, 720, 720)
            engine.setScene(imported, null)
            val b = engine.render(0, 720, 720)
            var wrong = 0
            var lit = 0
            for (y in 0 until 720) for (x in 0 until 720) {
                if ((b.getRGB(x, y) and 0xffffff) != 0) lit++
                if ((0..16 step 8).sumOf { abs((a.getRGB(x, y) shr it and 255) - (b.getRGB(x, y) shr it and 255)) } > 6) wrong++
            }
            assertTrue("lit $lit", lit > 20000)
            assertEquals(0, wrong)
        }
    }
}
