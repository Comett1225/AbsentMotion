package app.absentmotion.ui.editor.panels

import app.absentmotion.model.Scene
import app.absentmotion.model.effects
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyPickingTest {
    private val scene = Scene.parse(
        """<scene width="100" height="100" fps="30" totalTime="1000"><shape id="1" startTime="0" endTime="1000" s=".rect">
        <effect id="absent.chromakey"/><effect id="absent.tint"/><effect id="absent.chromakey"/><effect id="absent.blur"/></shape></scene>"""
    )

    private fun hidden(keying: Boolean) = scene.pickingFrom(1, 2) { keying && it == "absent.chromakey" }.layer(1)!!.effects.map { it["hidden"] == "true" }

    @Test fun pickingASecondKeyColourSeesTheLayerWithoutTheEarlierKeys() {
        assertEquals(listOf(true, false, true, true), hidden(keying = true))
        assertEquals(listOf(false, false, true, true), hidden(keying = false))
    }
}
