package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.engine.EngineThread
import app.absentmotion.model.Scene
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeskRoughenEdgesTest {
    private val side = 400

    private fun scene(inside: String?, effect: Boolean = true) = Scene.parse("""<scene title="r" width="$side" height="$side" fps="30" totalTime="999" bgcolor="#ff000000">
<shape id="1" startTime="0" endTime="999" fillType="color" s=".rect"><transform><location value="${side / 2},${side / 2},0"/><scale value="1.5,1.5"/></transform>
<fillColor value="#ffffffff"/>
${if (!effect) "" else """<effect id="absent.roughenedges"><property name="strength" type="float" value="2.5"/><property name="blur" type="float" value="30"/><property name="detail" type="float" value="4"/>${inside?.let { """<property name="inside" type="float" value="$it"/>""" }.orEmpty()}</effect>"""}
</shape></scene>""")

    private fun ByteArray.level(x: Int, y: Int): Int = (0..2).sumOf { this[(y * side + x) * 4 + it].toInt() and 255 } / 3

    private fun ByteArray.holes(from: Int, to: Int): Int {
        var dark = 0
        for (y in from until to step 2) for (x in from until to step 2) if (level(x, y) < 128) dark++
        return dark
    }

    private fun save(pixels: ByteArray, file: File) {
        val image = java.awt.image.BufferedImage(side, side, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (y in 0 until side) for (x in 0 until side) image.setRGB(x, y, pixels.level(x, y) * 0x010101)
        javax.imageio.ImageIO.write(image, "png", file)
    }

    @Test fun strongRougheningTearsOnlyTheEdgesAndLeavesTheInsideWhole() = runBlocking {
        val out = File("build/roughen-edges").canonicalFile.also { it.deleteRecursively(); it.mkdirs() }
        System.setProperty("am.data", out.resolve("data").path)
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            assertEquals("ok", engine.effects.first { it.definitions.isNotEmpty() }.find("absent.roughenedges")?.status)
            fun render(inside: String?): ByteArray = runBlocking {
                val s = scene(inside)
                checkNotNull(engine.exportSession(s.toXml()) { still(s.frameStart(5), side, side) })
            }
            val kept = render("1")
            save(kept, out.resolve("kept.png"))
            save(render(null), out.resolve("legacy.png"))
            save(runBlocking { val s = scene(null, false); checkNotNull(engine.exportSession(s.toXml()) { still(s.frameStart(5), side, side) }) }, out.resolve("plain.png"))
            assertEquals(0, kept.holes(110, 290))
            var torn = 0
            for (x in 40 until 360 step 2) if (kept.level(x, 54) < 128) torn++
            assertTrue("the edge is still torn: $torn", torn > 5)
            val legacy = render(null)
            assertTrue("projects saved before keep their holes: ${legacy.holes(110, 290)}", legacy.holes(110, 290) > 0)
        } finally {
            engine.close()
        }
    }
}
