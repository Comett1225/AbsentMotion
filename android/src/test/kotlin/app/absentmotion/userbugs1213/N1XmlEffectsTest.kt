package app.absentmotion.userbugs1213

import app.absentmotion.compat.EffectMigration
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class N1XmlEffectsTest {
    private val pack = File("../shared/assets/effects")
    private val catalog = EffectCatalog.parse { File(pack, it).inputStream() }
    private val migration = EffectMigration.parse(File(pack, "foreign.json").readText(), catalog)

    private fun migrate(effect: String): XmlNode {
        val scene = Scene.parse(
            """<scene title="n1" width="1080" height="1080" fps="30" totalTime="1000" am="com.alightcreative.motion/5.0.273">
              <shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect">
                <property name="size" type="vec2" value="110,82.5" />
                $effect
              </shape>
            </scene>""",
        )
        return migration.migrate(scene).scene.node.children.single { it.name == "shape" }.children.single { it.name == "effect" }
    }

    private fun XmlNode.prop(name: String) = children.single { it.name == "property" && it["name"] == name }["value"]!!

    @Test fun omittedElectricEdgesAndHexArrayDefaultsMatchAlight() {
        val ee = migrate("""<effect id="com.alightcreative.effects.electricedges" locallyApplied="true" />""")
        assertEquals("absent.electricedges", ee["id"])
        assertEquals(18f, ee.prop("blur").toFloat(), 1e-4f)
        assertEquals(0.42f, ee.prop("strength").toFloat(), 1e-4f)
        assertEquals("#ffff77ff", ee.prop("color"))
        assertEquals("#ffddbbaa", ee.prop("glowColor"))
        assertEquals("#ffeedd55", ee.prop("maskColor"))

        val hex = migrate("""<effect id="com.alightcreative.effects.hexarray" locallyApplied="true" />""")
        assertEquals("absent.hexgrid", hex["id"])
        assertEquals(16.5f, hex.prop("cell").toFloat(), 1e-4f)
        assertEquals(0f, hex.prop("colors").toFloat(), 1e-4f)
        assertEquals(1f, hex.prop("opacity").toFloat(), 1e-4f)
        assertEquals(0.05f, hex.prop("feather").toFloat(), 1e-4f)
        assertEquals(1f, hex.prop("alight").toFloat(), 1e-4f)
        assertEquals("#ff0000ff", hex.prop("color1"))
        assertEquals("#ffff0000", hex.prop("color2"))
        assertEquals("#ff00ff00", hex.prop("color3"))

        val customHex = migrate(
            """<effect id="com.alightcreative.effects.hexarray" locallyApplied="true">
                <property name="colorMode" type="int" value="0" />
                <property name="color1" type="color" value="#ff123456" />
            </effect>""",
        )
        assertEquals(2f, customHex.prop("alight").toFloat(), 1e-4f)
        assertEquals("#ff123456", customHex.prop("color1"))
    }
}
