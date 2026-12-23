package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class StreaksAlightRulesTest {
    private val root = File(System.getProperty("am.repo"))

    private val dot: File by lazy {
        val image = BufferedImage(1600, 1200, BufferedImage.TYPE_INT_RGB)
        for (y in 696..704) for (x in 996..1004) image.setRGB(x, y, 0xffffff)
        File.createTempFile("dot", ".png").also { ImageIO.write(image, "png", it); it.deleteOnExit() }
    }

    private fun uri(file: File) = file.toURI().toString().replaceFirst("file:/", "file:///")

    private fun render(effect: String): BufferedImage = DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
        engine.setScene(Scene.parse("""<scene width="720" height="720" fps="30" totalTime="1000" bgcolor="#ff000000"><media uri="${uri(dot)}" type="image/png" width="1600" height="1200"/>
            <shape id="1" startTime="0" endTime="1000" fillType="media" mediaFillMode="fill" s=".rect" fillImage="${uri(dot)}"><transform><location value="360,360,0"/></transform>
            <property name="size" type="vec2" value="720,540"/>$effect</shape></scene>"""), null)
        engine.render(0, 720, 720)
    }

    private fun extent(image: BufferedImage, threshold: Int = 60): Double {
        var lo = Int.MAX_VALUE; var hi = Int.MIN_VALUE
        for (y in 400 until 500) for (x in 480 until 600) {
            if ((image.getRGB(x, y) shr 8 and 255) > threshold) { lo = minOf(lo, x); hi = maxOf(hi, x) }
        }
        return (hi - lo).toDouble()
    }

    @Test fun zoomStreaksOnALayerBiggerThanTheFrameAreAsLongAsInAlightMotion() {
        val effect = """<effect id="absent.zoomstreaks" hidden="false"><property name="zoom" type="float" value="0.15"/><property name="alight" type="float" value="2"/></effect>"""
        val length = extent(render(effect))
        assertTrue("streak width $length px, Alight Motion 17 px", length in 13.0..21.0)
    }

    @Test fun zoomBlurOnALayerBiggerThanTheFrameReachesAsFarAsInAlightMotion() {
        val effect = """<effect id="absent.radialblur" hidden="false"><property name="zoom" type="float" value="0.15"/><property name="adaptive" type="bool" value="true"/><property name="style" type="float" value="1"/></effect>"""
        val length = extent(render(effect), 20)
        assertTrue("blur width $length px, Alight Motion 15 px", length in 11.0..19.0)
    }
}
