package app.absentmotion.engine

import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
