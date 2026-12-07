package app.absentmotion.editor

import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.floats
import app.absentmotion.model.keyframes
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs

class SquashStretchTest {
    private fun scene() = Scene.parse(
        """<scene title="t" width="1080" height="1920" totalTime="2999" fps="30" bgcolor="#ff000000">""" +
            """<shape id="1" startTime="0" endTime="2999" fillType="color" s=".rect"><transform><scale value="1,1"/></transform></shape></scene>""",
    )

    @Test fun theHelperAddsFourVolumePreservingKeysAtThePlayhead() {
        val next = scene().withSquashStretch(1, 30, amount = 0.2f)
        val keys = next.layer(1)!!.element(PropRef.Scale)!!.keyframes
        assertEquals(4, keys.size)
        val first = floats(keys[0].v, floatArrayOf(0f, 0f)).let { it[0] to it[1] }
        assert(abs(first.first - 1.2f) < 1e-3f)
        assert(abs(first.second - 1f / 1.2f) < 1e-3f)
        assert(abs(first.first * first.second - 1f) < 1e-3f)
        val last = floats(keys.last().v, floatArrayOf(0f, 0f)).let { it[0] to it[1] }
        assertEquals(1f, last.first, 1e-4f)
        assertEquals(1f, last.second, 1e-4f)
        assertEquals(1000f / 3000f, keys[0].t, 1e-4f)
        assertEquals(1100f / 3000f, keys.last().t, 1e-4f)
    }

    @Test fun pressingItAgainReplacesTheKeysInsteadOfStackingThem() {
        val once = scene().withSquashStretch(1, 30)
        val twice = once.withSquashStretch(1, 30)
        assertEquals(4, twice.layer(1)!!.element(PropRef.Scale)!!.keyframes.size)
    }
}
