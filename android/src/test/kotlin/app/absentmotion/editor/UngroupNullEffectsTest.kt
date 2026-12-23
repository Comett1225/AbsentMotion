package app.absentmotion.editor

import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class UngroupNullEffectsTest {
    private val scene = Scene.parse(
        """<scene width="400" height="400" fps="30" totalTime="2000" bgcolor="#ff000000">
        <nullobj id="1" label="Null" startTime="0" endTime="2000"><transform><location value="200,200,0"/></transform>
        <effect id="absent.oscillate" hidden="false"><property name="amount" type="float" value="40"/></effect></nullobj>
        <shape id="2" startTime="0" endTime="2000" parent="1" fillType="color" s=".rect"><transform><location value="20,0,0"/></transform><property name="size" type="vec2" value="50,50"/><fillColor value="#ffff0000"/></shape>
        </scene>"""
    )

    @Test fun ungroupingKeepsTheNullsEffects() {
        val grouped = scene.grouped(setOf(1, 2), null, 100, "G")
        val back = grouped.ungrouped(100)
        assertNotNull(back)
        val effects = back!!.layer(1)!!.node.children.filter { it.name == "effect" }.map { it["id"] }
        assertEquals(listOf("absent.oscillate"), effects)
        assertEquals("1", back.layer(2)!!.node["parent"])
    }

    @Test fun ungroupingAMovedZoomedTurnedGroupKeepsTheNullsEffects() {
        val grouped = scene.grouped(setOf(1, 2), null, 100, "G")
        for (transform in listOf("""<transform><location value="260,180,0"/></transform>""", """<transform><location value="200,200,0"/><scale value="1.5,1.5"/><rotation value="30"/></transform>""",
            """<transform><location value="200,200,0"/><scale><kf t="0" v="1,1"/><kf t="1" v="2,2"/></scale></transform>""")) {
            val moved = grouped.update(100) { layer -> app.absentmotion.model.Layer(layer.node.copy(children = layer.node.children.filter { it.name != "transform" } + app.absentmotion.model.XmlNode.parse(transform))) }
            val back = moved.ungrouped(100)
            assertNotNull(transform, back)
            val effects = back!!.layers.filter { it.kind == "nullobj" }.flatMap { l -> l.node.children.filter { it.name == "effect" }.map { it["id"] } }
            assertEquals(transform, listOf("absent.oscillate"), effects)
        }
    }
}
