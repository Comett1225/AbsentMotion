package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class DeskTiltedPictureTest {
    @get:Rule val folder = TemporaryFolder()

    private fun scene(tilt: Int, fill: String) = """<scene width="1080" height="1080" fps="30" totalTime="1000" bgcolor="#ff0000ff">
        <shape id="11" startTime="0" endTime="1000" $fill s=".rect"><transform><location value="540,540,0"/><tilt value="0,$tilt"/></transform>
            <property name="size" type="vec2" value="1080,1004"/><fillColor value="#ffff0000"/></shape></scene>"""

    private fun red(image: BufferedImage): Int {
        var count = 0
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val c = image.getRGB(x, y)
            if ((c shr 16 and 255) > 128 && (c and 255) < 128) count++
        }
        return count
    }

    @Test fun aTiltedPictureCoversWhatTheSameShapeCovers() {
        val picture = folder.newFile("red.png")
        ImageIO.write(BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB).apply { for (y in 0 until 64) for (x in 0 until 64) setRGB(x, y, 0xffff0000.toInt()) }, "png", picture)
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            for (tilt in listOf(-120, -60, 120)) {
                engine.setScene(Scene.parse(scene(tilt, """fillType="color"""")), null)
                val shape = red(engine.render(0, 270, 270))
                engine.setScene(Scene.parse(scene(tilt, """fillType="media" fillImage="${picture.absolutePath}" mediaFillMode="fill"""")), null)
                assertEquals("tilt $tilt", shape.toDouble(), red(engine.render(0, 270, 270)).toDouble(), shape * 0.01)
            }
        }
    }
}
