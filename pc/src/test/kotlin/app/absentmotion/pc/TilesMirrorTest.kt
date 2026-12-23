package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class TilesMirrorTest {
    private val root = File(System.getProperty("am.repo"))

    private fun uri(file: File) = file.toURI().toString().replaceFirst("file:/", "file:///")

    private fun picture(width: Int, height: Int, colour: (Int, Int) -> Int): String {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, colour(x, y))
        return uri(File.createTempFile("tiles-mirror", ".png").also { ImageIO.write(image, "png", it); it.deleteOnExit() })
    }

    private val ramp by lazy { picture(256, 144) { x, y -> Color(x, y * 255 / 143, if ((x / 32 + y / 24) % 2 == 0) 40 else 200).rgb } }

    private fun tiles(sizing: Int, zoom: Float = 1f) =
        """<effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="$zoom"/><property name="mirror" type="bool" value="true"/><property name="sizing" type="float" value="$sizing"/></effect>"""

    private fun DesktopEngine.shot(body: String, width: Int, height: Int, time: Int = 0): BufferedImage {
        setScene(Scene.parse("""<scene width="$width" height="$height" fps="30" totalTime="5000" bgcolor="#ff000000">$body</scene>"""), null)
        return render(time, width, height)
    }

    private fun near(a: Int, b: Int) = listOf(16, 8, 0).all { s -> Math.abs((a shr s and 255) - (b shr s and 255)) <= 24 }

    private fun mirrorMisses(image: BufferedImage, seamX: Int, seamY: Int, rows: List<Int>, columns: List<Int>): List<String> = buildList {
        for (y in rows) for (d in listOf(4, 12, 30)) {
            if (!near(image.getRGB(seamX + d, y), image.getRGB(seamX - d - 1, y))) add("x ${seamX + d} vs ${seamX - d - 1} at y $y")
        }
        for (x in columns) for (d in listOf(4, 12, 30)) {
            if (!near(image.getRGB(x, seamY + d), image.getRGB(x, seamY - d - 1))) add("y ${seamY + d} vs ${seamY - d - 1} at x $x")
        }
    }

    @Test fun neighbouringTilesMeetAsReflectionsOnPicturesVideosAndGroups() {
        val video = uri(root.resolve("testdata/media/test-video.mp4"))
        val layers = mapOf(
            "picture" to { fx: String -> """<shape id="1" startTime="0" endTime="5000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$ramp"><transform><location value="320,180,0"/></transform><property name="size" type="vec2" value="128,72"/>$fx</shape>""" },
            "video" to { fx: String -> """<media uri="$video" type="video/mp4" width="1280" height="720" duration="5000000" fps="30.00"/><shape id="1" startTime="0" endTime="5000" fillType="media" mediaFillMode="fill" s=".rect" fillVideo="$video" inTime="0" outTime="5000"><transform><location value="320,180,0"/></transform><property name="size" type="vec2" value="128,72"/>$fx</shape>""" },
            "group" to { fx: String -> """<embedScene id="10" label="Group" startTime="0" endTime="5000"><transform><location value="320,180,0"/></transform><scene width="256" height="144" fps="30" totalTime="5000" bgcolor="#00000000"><shape id="11" startTime="0" endTime="5000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$ramp"><transform><location value="128,72,0"/></transform><property name="size" type="vec2" value="128,72"/></shape></scene>$fx</embedScene>""" },
        )
        val found = DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            buildList {
                for ((kind, layer) in layers) for (sizing in 0..2) {
                    val image = engine.shot(layer(tiles(sizing)), 640, 360, 500)
                    if (image.getRGB(320, 180) and 0xffffff == 0) add("$kind sizing $sizing: nothing drawn")
                    mirrorMisses(image, 448, 252, listOf(120, 180, 240), listOf(220, 320, 420)).forEach { add("$kind sizing $sizing: $it") }
                }
                val cropped = engine.shot(layers.getValue("picture")(tiles(0, 2f)), 640, 360)
                mirrorMisses(cropped, 384, 216, listOf(160, 200), listOf(300, 340)).forEach { add("picture crop 2: $it") }
            }
        }
        assertEquals(found.joinToString("\n"), 0, found.size)
    }

    @Test fun mirroredTilesOnATurnedOrShakingPictureLeaveNoDarkLines() {
        val white = picture(1080, 1920) { _, _ -> Color.WHITE.rgb }
        val moves = listOf(
            Triple("turned -17", """<rotation value="-17"/>""", "") to listOf(0),
            Triple("turned -24.5", """<rotation value="-24.5"/>""", "") to listOf(0),
            Triple("swing", "", """<effect id="absent.swing" hidden="false"/>""") to listOf(561, 748, 935),
            Triple("oscillate", "", """<effect id="absent.oscillate" hidden="false"/>""") to listOf(130, 370, 610),
        )
        val found = DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            buildList {
                for ((move, times) in moves) for (sizing in listOf(0, 2)) for (time in times) {
                    val (name, transform, shake) = move
                    val layer = """<media uri="$white" type="image/png" width="1080" height="1920"/><shape id="1" startTime="0" endTime="5000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$white"><transform><location value="540,960,0"/>$transform</transform><property name="size" type="vec2" value="540,960"/>${tiles(sizing)}$shake</shape>"""
                    val image = engine.shot(layer, 1080, 1920, time)
                    val dark = (0 until 1920).sumOf { y -> (0 until 1080).count { x -> image.getRGB(x, y).let { p -> minOf(p shr 16 and 255, p shr 8 and 255, p and 255) < 240 } } }
                    if (dark > 0) add("$name sizing $sizing at $time ms: $dark dark pixels")
                }
            }
        }
        assertEquals(found.joinToString("\n"), 0, found.size)
    }

    @Test fun tinyTilesShowASmoothPictureInsteadOfNoise() {
        val random = java.util.Random(1)
        val checker = picture(1440, 1440) { _, _ -> if (random.nextBoolean()) Color.WHITE.rgb else Color.BLACK.rgb }
        val layer = """<media uri="$checker" type="image/png" width="1440" height="1440"/><shape id="1" startTime="0" endTime="5000" fillType="media" mediaFillMode="stretch" s=".rect" fillImage="$checker"><transform><location value="720,720,0"/></transform><property name="size" type="vec2" value="1440,1440"/><effect id="absent.tiles" hidden="false"><property name="zoom" type="float" value="20"/></effect></shape>"""
        val image = DesktopEngine(root.resolve("shared/assets"), root).use { it.shot(layer, 1440, 1440) }
        val grey = (200 until 1240 step 7).flatMap { y -> (200 until 1240 step 7).map { x -> Triple(x, y, image.getRGB(x, y) and 255) } }
        val mean = grey.map { it.third }.average()
        val off = grey.filter { Math.abs(it.third - mean) > 60 }
        assertEquals("pixels far from the mean ${mean.toInt()}: ${off.take(12)} of ${grey.size}", 0, off.size)
    }
}
