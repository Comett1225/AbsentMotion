package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.engine.EngineThread
import app.absentmotion.model.Scene
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeskGroupTimingTest {
    private val side = 300

    private fun box(id: Int, x: Int, start: Int) = """<shape id="$id" startTime="$start" endTime="3000" fillType="color" s=".rect"><transform><location value="$x,150,0"/><scale value="0.25,0.25"/></transform><fillColor value="#ffffffff"/></shape>"""

    private val scene = Scene.parse("""<scene title="g" width="$side" height="$side" fps="60" totalTime="3000" bgcolor="#ff000000" type="element" retime="freeze">
<embedScene id="10" label="Group 1" startTime="0" endTime="3000"><transform><location value="150,150,0"/></transform>
<scene title="" width="$side" height="$side" exportWidth="$side" exportHeight="$side" bgcolor="#00000000" totalTime="3000" fps="60" retime="off">
${box(1, 50, 0)}${box(2, 150, 1000)}${box(3, 250, 2000)}
</scene></embedScene></scene>""")

    private fun ByteArray.level(x: Int, y: Int): Int = (0..2).sumOf { this[(y * side + x) * 4 + it].toInt() and 255 } / 3

    @Test fun layersInsideAGroupAppearAtTheirOwnTimesOnTheMainTimeline() = runBlocking {
        val out = File("build/group-timing").canonicalFile.also { it.deleteRecursively(); it.mkdirs() }
        System.setProperty("am.data", out.resolve("data").path)
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            fun at(ms: Int): ByteArray = runBlocking { checkNotNull(engine.exportSession(scene.toXml()) { still(scene.frameStart(scene.frameAt(ms)), side, side) }) }
            val early = at(300)
            val middle = at(1500)
            val late = at(2600)
            assertTrue(early.level(50, 150) > 200 && early.level(150, 150) < 50 && early.level(250, 150) < 50)
            assertTrue(middle.level(50, 150) > 200 && middle.level(150, 150) > 200 && middle.level(250, 150) < 50)
            assertTrue(late.level(50, 150) > 200 && late.level(150, 150) > 200 && late.level(250, 150) > 200)
        } finally {
            engine.close()
        }
    }
}
