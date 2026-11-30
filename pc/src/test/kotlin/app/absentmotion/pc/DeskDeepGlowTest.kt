package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import java.awt.image.DataBufferInt
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.log10
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskDeepGlowTest {
    @Test fun wideGlowKeepsItsLook() {
        val root = File("..").canonicalFile
        val fixture = root.resolve("testdata/scenes/deep-glow")
        val width = 720
        val height = 540
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            assertTrue(engine.loadErrors["deepglow"].orEmpty(), "deepglow" !in engine.loadErrors)
            for ((blur, shape, exposure, original) in listOf(
                listOf("60", ".rect", "0.5", "1"),
                listOf("250", ".circle", "1.5", "0"),
                listOf("7", ".rect", "1", "1"),
            )) {
                val xml = """<scene width="$width" height="$height" fps="30" totalTime="999" bgcolor="#ff131927">
                    <shape id="1" startTime="0" endTime="999" fillType="color" s="$shape">
                        <transform><location value="339,239,0"/><rotation value="11"/></transform>
                        <property name="size" type="vec2" value="101,77"/><fillColor value="#ff95dfea"/>
                        <effect id="absent.deepglow">
                            <property name="style" type="float" value="1"/>
                            <property name="blur" type="float" value="$blur"/>
                            <property name="exposure" type="float" value="$exposure"/>
                            <property name="original" type="float" value="$original"/>
                        </effect>
                    </shape>
                </scene>"""
                engine.setScene(Scene.parse(xml))
                val image = engine.render(0, width, height)
                val reference = ImageIO.read(fixture.resolve("radius-$blur.png"))
                val pixels = (image.raster.dataBuffer as DataBufferInt).data
                val expected = reference.getRGB(0, 0, width, height, null, 0, width)
                var squaredError = 0L
                for (i in pixels.indices) for (shift in 0..16 step 8) {
                    val delta = (pixels[i] ushr shift and 255) - (expected[i] ushr shift and 255)
                    squaredError += delta * delta
                }
                val psnr = 10 * log10(255.0 * 255 * pixels.size * 3 / squaredError)
                println("Deep Glow $blur radius PSNR $psnr dB")
                assertTrue("Radius $blur PSNR was $psnr dB", psnr > 40)
            }
        }
    }
}
