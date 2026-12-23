package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.Smoothing
import app.absentmotion.export.frameCount
import app.absentmotion.export.frameTimeMs
import app.absentmotion.model.Scene
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class ReversedVideoTest {
    private val out = File("build/reversed-video").also { it.mkdirs() }

    private fun numbered(): File {
        val clip = out.resolve("numbered.mp4")
        if (!clip.isFile) check(ProcessBuilder(app.absentmotion.Judge.ffmpeg, "-v", "error", "-y", "-f", "lavfi", "-i",
            "color=black:s=640x360:r=30:d=4,format=yuv420p,geq=lum='if(mod(floor(N/pow(2\\,floor(X/80)))\\,2)\\,235\\,16)':cb=128:cr=128",
            "-c:v", "libx264", "-g", "60", "-bf", "2", "-pix_fmt", "yuv420p", clip.path).start().waitFor() == 0)
        return clip
    }

    private fun number(pixels: ByteArray, w: Int, h: Int): Int =
        (0 until 8).sumOf { bit -> if ((pixels[((h / 2) * w + w / 16 + bit * w / 8) * 4 + 1].toInt() and 255) > 128) 1 shl bit else 0 }

    @Test fun aReversedClipExportsEveryFrameBackwards() = runBlocking {
        val clip = numbered()
        val scene = Scene.parse("""<scene title="Reverse" width="640" height="360" bgcolor="#ff000000" totalTime="3999" fps="30">
  <media uri="${clip.toURI()}" type="video/mp4" orientation="0" duration="4000000" width="640" height="360" />
  <shape id="1" startTime="0" endTime="3999" fillType="media" fillVideo="${clip.toURI()}" outTime="4000" mediaFillMode="fill" s=".rect">
    <transform><location value="320,180,0" /></transform>
    <property name="size" type="vec2" value="320,180" />
    <timeRemap><kf t="0" v="3.999" /><kf t="1" v="0" /></timeRemap>
  </shape>
</scene>""")
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            val buffer = ByteArray(320 * 180 * 4)
            val shown = ArrayList<Int>()
            engine.exportSession(scene.toXml(), Smoothing(), 30) {
                for (k in 0 until frameCount(scene, 30)) {
                    check(stillInto(frameTimeMs(scene, 30, k), 320, 180, buffer))
                    shown += number(buffer, 320, 180)
                }
            }
            assertEquals((119 downTo 0).toList(), shown)
        } finally {
            engine.close()
        }
    }
}
