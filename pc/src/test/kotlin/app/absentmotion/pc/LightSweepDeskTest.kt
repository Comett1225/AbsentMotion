package app.absentmotion.pc

import android.content.Context
import app.absentmotion.engine.EngineThread
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class LightSweepDeskTest {
    private val context = object : Context() {
        override fun getExternalFilesDir(type: String?): File = File("build/light-sweep").absoluteFile.also { it.mkdirs() }
    }

    private fun scene(position: Float) = """<scene title="l" width="200" height="100" totalTime="999" fps="10" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="999" fillType="color" s=".rect"><fillColor value="#ff808080"/><transform><location value="100,50,0"/></transform><property name="size" type="vec2" value="100,50"/><effect id="absent.lightsweep" hidden="false"><property name="angle" type="float" value="0"/><property name="speed" type="float" value="0"/><property name="position" type="float" value="$position"/></effect></shape></scene>"""

    private fun brightest(pixels: ByteArray): Int = (0 until 200).maxBy { x -> pixels[(50 * 200 + x) * 4].toInt() and 255 }

    @Test fun positionPlacesTheStillLight() = runBlocking {
        val engine = EngineThread(0xff000000.toInt(), context)
        try {
            val spots = listOf(0.25f, 0.5f).map { p -> brightest(engine.exportSession(scene(p), app.absentmotion.export.Smoothing(), 10) { still(500, 200, 100) }!!) }
            println("light at ${spots[0]} and ${spots[1]}")
            assertTrue("moving Position moves the light: ${spots[0]} -> ${spots[1]}", spots[1] - spots[0] > 10)
        } finally { engine.close() }
    }
}
