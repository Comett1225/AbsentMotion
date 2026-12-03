package app.absentmotion.model

import app.absentmotion.engine.animatesTextSpacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FontAxesTest {
    private fun scene(extra: String) = """<scene width="100" height="100" fps="30" totalTime="1000"><text id="1" startTime="0" endTime="1000" font="imported?name=A.ttf">$extra<content>a</content></text></scene>"""

    private fun layer(extra: String, ms: Int = 0) = Scene.parse(scene(extra)).layers.single().at(ms, 30)

    @Test fun axisSettingsAreReadAtTheLayerTimeAndOldTextHasNone() {
        val plain = layer("")
        assertEquals(emptyMap<String, Float>(), plain.fontAxes)
        assertNull(plain.textWeight)
        assertNull(plain.fontVariation)
        val set = plain.withFontAxis("wght", 650f).withFontAxis("wdth", 80f).withFontAxis("WAVE", 12.5f)
        assertEquals(650f, set.textWeight)
        assertEquals("wdth=80.0,WAVE=12.5", set.fontVariation)
        val effect = """<effect id="absent.fontweight" hidden="false"><property name="weight" type="float" value="300"/></effect>"""
        assertEquals("the Font Weight effect still wins", 300f, Layer(set.node.copy(children = set.node.children + XmlNode.parse(effect))).textWeight)
        val keyed = """<property name="${FONT_AXIS}wdth" type="float"><kf t="0" v="50"/><kf t="1" v="150"/></property><property name="${FONT_AXIS}wght" type="float" value="700"/>"""
        assertEquals(100f, layer(keyed, 500).fontAxes["wdth"])
        assertEquals(setOf("wdth"), layer(keyed).withoutStillFontAxes().fontAxes.keys)
        assertFalse(animatesTextSpacing(scene("""<property name="${FONT_AXIS}wght" type="float" value="700"/>""")))
        assertTrue(animatesTextSpacing(scene(keyed)))
        assertFalse(animatesTextSpacing(scene("""<property name="${FONT_AXIS}wght" type="float" value="700"/><property name="size" type="float"><kf t="0" v="1"/></property>""")))
    }
}
