package app.absentmotion.userbugs1213

import app.absentmotion.model.Layer
import app.absentmotion.model.XmlNode
import app.absentmotion.ui.editor.roundRectResized
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class N7RoundRectResizeTest {
    @Test fun resizingRoundRectUpdatesSizeInsteadOfScaleAndKeepsCornerRadius() {
        val rr = Layer(XmlNode.parse(
            """<shape id="1" startTime="0" endTime="1000" fillType="color" s=".roundrect">
                <transform><scale value="1,1" /></transform>
                <property name="size" type="vec2" value="100,100" />
                <property name="cornerRadius" type="float" value="25" />
            </shape>""",
        ))
        val resized = roundRectResized(rr, floatArrayOf(2.5f, 0.5f), floatArrayOf(1f, 1f))!!
        val size = resized.prop("size")!!
        assertEquals(250f, size[0], 1e-4f)
        assertEquals(50f, size[1], 1e-4f)
        assertEquals(1f, resized.scale[0], 1e-4f)
        assertEquals(1f, resized.scale[1], 1e-4f)
        assertEquals(25f, resized.prop("cornerRadius")!![0], 1e-4f)
    }

    @Test fun roundRectResizedSkipsKeyedScaleAndOtherShapes() {
        val keyed = Layer(XmlNode.parse(
            """<shape id="1" startTime="0" endTime="1000" fillType="color" s=".roundrect">
                <transform><scale><kf t="0" v="1,1" /><kf t="1" v="2,2" /></scale></transform>
                <property name="size" type="vec2" value="100,100" />
            </shape>""",
        ))
        assertNull(roundRectResized(keyed, floatArrayOf(2f, 2f), floatArrayOf(1f, 1f)))

        val rect = Layer(XmlNode.parse(
            """<shape id="2" startTime="0" endTime="1000" fillType="color" s=".rect">
                <property name="size" type="vec2" value="100,100" />
            </shape>""",
        ))
        assertNull(roundRectResized(rect, floatArrayOf(2f, 2f), floatArrayOf(1f, 1f)))
    }
}
