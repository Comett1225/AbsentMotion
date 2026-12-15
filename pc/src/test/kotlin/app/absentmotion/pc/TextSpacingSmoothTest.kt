package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.engine.EngineThread
import app.absentmotion.engine.TEXT_SPACING_EFFECT
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class TextSpacingSmoothTest {
    private val w = 1000
    private val h = 120

    private val xml = """<scene title="t" width="$w" height="$h" fps="30" totalTime="2000" bgcolor="#ff000000"><text id="1" startTime="0" endTime="2000" fillType="color" size="20" """ +
        """textMetrics="pixel" font="googlefonts?name=Roboto&amp;weight=400" wrapWidth="${w - 40}" align="center"><transform><location value="${w / 2},${h / 2},0"/></transform>""" +
        """<fillColor value="#ffffffff"/><content>WHO'S BETTER</content><effect id="$TEXT_SPACING_EFFECT" hidden="false"><property name="letterspacing" type="float">""" +
        """<kf t="0" v="0"/><kf t="1" v="0.4" e="cubicBezier 0.25 1.0 1.0 1.0"/></property></effect></text></scene>"""

    private fun width(p: ByteArray): Int {
        val lit = (0 until w).filter { x -> (0 until h).any { y -> (p[(y * w + x) * 4].toInt() and 255) > 100 } }
        return lit.last() - lit.first() + 1
    }

    @Test fun keyframedLetterSpacingWidensTheTextSmoothlyEveryFrame() = runBlocking {
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            engine.effects.first { it.find(TEXT_SPACING_EFFECT) != null }
            val frames = engine.exportSession(xml) { (0 until 60).map { checkNotNull(still(it * 100 / 3, w, h)) } }
            val strip = BufferedImage(w, h * 15, BufferedImage.TYPE_INT_RGB)
            frames.filterIndexed { i, _ -> i % 4 == 0 }.forEachIndexed { row, p ->
                for (y in 0 until h) for (x in 0 until w) strip.setRGB(x, row * h + y, (p[(y * w + x) * 4].toInt() and 255) * 0x010101)
            }
            ImageIO.write(strip, "png", File("build/text-spacing-smooth.png"))
            val widths = frames.map(::width)
            val growth = widths.zipWithNext { a, b -> b - a }
            val jumps = (1 until growth.size - 1).filter { growth[it] > maxOf(growth[it - 1], growth[it + 1]) + 3 }
            assertTrue("the text widens by more than 200 px: $widths", widths.last() - widths.first() > 200)
            assertTrue("the spacing follows the curve without jumps at frames $jumps: widths $widths, growth $growth", jumps.isEmpty())
        } finally { engine.close() }
    }
}
