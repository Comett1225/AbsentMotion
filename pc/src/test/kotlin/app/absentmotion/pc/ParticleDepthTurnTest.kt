package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File

class ParticleDepthTurnTest {
    private fun cloud(engine: DesktopEngine, tilt: String): BufferedImage {
        val settings = mapOf("depth" to 1, "layer" to 2, "emitter" to 2, "zSpread" to 200, "gravity" to 0, "swirl" to 0, "lifetime" to 3, "rate" to 60, "speed" to 60, "spread" to 360)
        val effect = settings.entries.joinToString("") { (name, value) -> """<property name="$name" type="float" value="$value"/>""" }
        engine.setScene(Scene.parse(
            """<scene width="400" height="400" fps="30" totalTime="3000" bgcolor="#ff000000">
            <shape id="1" startTime="0" endTime="3000" fillType="color" s=".rect"><transform><location value="200,200,0"/>$tilt</transform>
            <property name="size" type="vec2" value="160,160"/><fillColor value="#ffffffff"/><effect id="absent.particles">$effect</effect></shape></scene>"""
        ), null)
        return BufferedImage(400, 400, BufferedImage.TYPE_INT_ARGB).also { it.graphics.drawImage(engine.render(1500, 400, 400), 0, 0, null) }
    }

    private fun apart(a: BufferedImage, b: BufferedImage): Int {
        var count = 0
        for (y in 0 until 400) for (x in 0 until 400) {
            val p = a.getRGB(x, y)
            val q = b.getRGB(x, y)
            if ((0..16 step 8).any { kotlin.math.abs((p shr it and 0xff) - (q shr it and 0xff)) > 24 }) count++
        }
        return count
    }

    @Test fun keyframedTiltTurnsTheWholeCloud() {
        val root = File("..").canonicalFile
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            val turning = cloud(engine, """<tilt><kf t="0" v="0,0"/><kf t="0.5" v="70,0"/><kf t="1" v="70,0"/></tilt>""")
            val held = cloud(engine, """<tilt value="70,0"/>""")
            val flat = cloud(engine, """<tilt value="0,0"/>""")
            val far = apart(held, flat)
            val near = apart(turning, held)
            assertTrue("far $far", far > 2000)
            assertTrue("near $near far $far", near * 50 < far)
        }
    }
}
