package app.absentmotion.editor

import app.absentmotion.desk.DeskAppState
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class AssetGroupTest {
    private var app: DeskAppState? = null

    @After fun close() {
        MultiSelect.clear()
        app?.engine?.close()
    }

    private fun asset(fill: String = "") = """<embedScene id="5" label="Star" link="element-1" startTime="0" endTime="2999" $fill><transform><location value="200,200,0"/></transform>
<scene type="element" width="400" height="400" fps="30" totalTime="2999" retime="off" bgcolor="#00000000"><shape id="6" label="Inner" startTime="0" endTime="2999" fillType="color" s=".rect"><transform><location value="200,200,0"/></transform><fillColor value="#ffffffff"/><property name="size" type="vec2" value="100,100"/></shape></scene></embedScene>"""

    @Test fun anAssetOpensLikeAGroupAndKeepsItsLink() {
        System.setProperty("am.data", File("build/asset-group").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val desk = DeskAppState().also { app = it }
        val state = runBlocking { desk.openNow(desk.store.create(Scene.parse("""<scene title="Assets" width="400" height="400" fps="30" totalTime="2999" bgcolor="#ff000000">${asset()}</scene>""")))!! }
        state.enterGroup(5L)
        assertTrue(state.inGroup)
        state.edit { it.update(6L) { l -> l.withLabel("Edited") } }
        state.exitGroup()
        val outer = state.scene.layer(5L)!!
        assertEquals("element-1", outer.link)
        assertEquals("Edited", outer.nested!!.layer(6L)!!.label)
        assertNull(outer.mediaFill)
    }

    @Test fun editsInsideAnAssetSurviveReopeningWhileUneditedCopiesFollowTheLibrary() {
        System.setProperty("am.data", File("build/asset-reopen").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val desk = DeskAppState().also { app = it }
        fun element(label: String) = """<scene title="Star" type="element" width="400" height="400" fps="30" totalTime="2999" retime="off" bgcolor="#00000000"><shape id="6" label="$label" startTime="0" endTime="2999" fillType="color" s=".rect"><transform><location value="200,200,0"/></transform><fillColor value="#ffffffff"/><property name="size" type="vec2" value="100,100"/></shape></scene>"""
        val source = desk.store.create(Scene.parse(element("Inner")))
        val link = desk.store.linkOf(source)
        fun placed(id: Long) = """<embedScene id="$id" label="Star" link="$link" startTime="0" endTime="2999"><transform><location value="200,200,0"/></transform>${element("Inner")}</embedScene>"""
        val project = desk.store.create(Scene.parse("""<scene title="Assets" width="400" height="400" fps="30" totalTime="2999" bgcolor="#ff000000">${placed(5)}${placed(7)}</scene>"""))
        val state = runBlocking { desk.openNow(project)!! }
        state.enterGroup(5L)
        val inner = state.scene.layers.single().id
        state.edit { it.update(inner) { l -> l.withLabel("Edited") } }
        state.exitGroup()
        runBlocking { desk.closeEditor() }
        desk.store.save(source, Scene.parse(element("Updated")))
        val reopened = desk.store.load(project)!!
        assertEquals("Edited", reopened.layer(5L)!!.nested!!.layers.single().label)
        assertEquals(link, reopened.layer(5L)!!.link)
        assertEquals("Updated", reopened.layer(7L)!!.nested!!.layers.single().label)
    }

    @Test fun aPictureFillCoversWhatTheAssetDrawsOnly() {
        val out = File("build/asset-fill").also { it.mkdirs() }
        val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().apply { color = Color(255, 0, 0); fillRect(0, 0, 64, 64); dispose() }
        val file = File(out, "red.png").also { ImageIO.write(image, "png", it) }
        val uri = file.toURI().toString().replaceFirst("file:/", "file:///")
        val xml = """<scene width="400" height="400" totalTime="2999" fps="30" bgcolor="#ff000000"><media uri="$uri" filename="red.png" title="red.png" type="image/png" width="64" height="64"/>${asset("""fillType="media" fillImage="$uri" mediaFillMode="fill"""")}</scene>"""
        val root = File("..").canonicalFile
        val pixels = DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            engine.setScene(Scene.parse(xml))
            engine.render(0, 400, 400).getRGB(0, 0, 400, 400, null, 0, 400)
        }
        assertEquals(0xff0000, pixels[200 * 400 + 200] and 0xffffff)
        assertEquals(0x000000, pixels[200 * 400 + 40] and 0xffffff)
    }
}
