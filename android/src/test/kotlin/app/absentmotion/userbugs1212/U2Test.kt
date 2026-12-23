package app.absentmotion.userbugs1212

import app.absentmotion.audio.AudioClip
import app.absentmotion.audio.OfflineMix
import app.absentmotion.audio.Resampler
import app.absentmotion.audio.ToneSource
import app.absentmotion.sceneXml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class U2Test {
    private fun render(vararg layers: String): ShortArray =
        OfflineMix({ uri -> ToneSource(if (uri == "tone1") 440.0 else 660.0) }, AudioClip.of(sceneXml(*layers)), Resampler.ULTRA, { _, _ -> null }).use { it(0, 2_000_000) }

    @Test fun aSoundOverTheMusicDoesNotLowerTheMusic() {
        val music = """<audio id="1" src="tone1" startTime="0" endTime="1999" outTime="30000"></audio>"""
        val sfx = """<audio id="2" src="tone2" startTime="500" endTime="1499" outTime="30000"><gain value="0.9"/></audio>"""
        val both = render(music, sfx)
        val alone = render(music)
        val over = render(sfx)
        assertTrue(both.maxOf { abs(it.toInt()) } > 20_000)
        for (i in both.indices) assertEquals("at $i", alone[i] + over[i].toFloat(), both[i].toFloat(), 2f)
    }
}
