package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.engine.EngineThread
import app.absentmotion.model.Scene
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class SceneReuseTest {
    private val w = 320
    private val h = 240

    private fun shape(id: Int, x: Int, color: String, s: String) =
        """<shape id="$id" startTime="0" endTime="1000" fillType="color" s="$s"><transform><location value="$x,120,0"/></transform>""" +
            """<fillColor value="$color"/><property name="size" type="vec2" value="60,60"/></shape>"""

    private fun scene(vararg layers: String) =
        Scene.parse("""<scene width="$w" height="$h" fps="30" totalTime="1000" bgcolor="#ff000000">${layers.joinToString("")}<bookmark t="500"/></scene>""").toXml()

    private suspend fun still(engine: EngineThread, xml: String) = checkNotNull(engine.exportSession(xml) { still(0, w, h) })

    @Test fun editedProjectsDrawTheSameAsOnAFreshEngine() = runBlocking {
        val a = shape(1, 60, "#ffff0000", ".circle")
        val b = shape(2, 160, "#ff00ff00", ".roundrect")
        val c = shape(3, 260, "#ff0000ff", ".star")
        val steps = listOf(
            scene(a, b, c),
            scene(a, shape(2, 180, "#ff00ff00", ".roundrect"), c),
            scene(c, a),
            scene(c, a, b, b),
            scene(a, b, c),
            scene(a),
        )
        val reused = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            for ((index, xml) in steps.withIndex()) {
                val fresh = EngineThread(0xff000000.toInt(), Desk.context).let { engine -> try { still(engine, xml) } finally { engine.close() } }
                assertArrayEquals("step $index", fresh, still(reused, xml))
            }
        } finally {
            reused.close()
        }
    }
}
