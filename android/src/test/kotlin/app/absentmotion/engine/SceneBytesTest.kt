package app.absentmotion.engine

import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SceneBytesTest {
    private val scene = Scene.parse("""<scene width="100" height="100" fps="30" totalTime="1000"><shape id="1" startTime="0" endTime="1000" fillType="color" s=".rect"><fillColor value="#ffff0000"/></shape></scene>""")

    @Test fun aNormalSceneGoesToTheEngineInMemory() {
        val bytes = scene.node.smallSceneBytes()!!
        assertEquals(1L, Scene.parse(String(bytes, Charsets.UTF_8)).layers.single().id)
    }

    @Test fun aSceneOverTheLimitUsesTheFile() {
        assertNull(scene.node.smallSceneBytes(cap = 16))
    }

    @Test fun unchangedLayersKeepTheirTextAndTheResultMatchesAFullWrite() {
        val two = Scene.parse("""<scene width="100" height="100" fps="30" totalTime="1000"><shape id="1" startTime="0" endTime="1000" s=".rect" label="a &amp; &quot;b&quot;"><fillColor value="#ffff0000"/></shape><shape id="2" startTime="0" endTime="1000" s=".oval"/><bookmark t="5"/></scene>""")
        val parts = SceneParts()
        assertEquals(two.node.toXml(), String(two.node.smallSceneBytes(parts = parts)!!, Charsets.UTF_8))
        val first = parts.parts.getValue(two.node.children[0])
        val edited = two.node.copy(children = two.node.children.toMutableList().also { it[1] = it[1].with("s", ".star") })
        assertEquals(edited.toXml(), String(edited.smallSceneBytes(parts = parts)!!, Charsets.UTF_8))
        assertSame(first, parts.parts.getValue(edited.children[0]))
        assertEquals(3, parts.parts.size)
        assertNull(edited.smallSceneBytes(cap = 64, parts = parts))
        assertEquals(0, parts.parts.size)
    }
}
