package app.absentmotion.editor

import app.absentmotion.effects.EffectCatalog
import app.absentmotion.model.Scene
import app.absentmotion.model.addEffect
import app.absentmotion.model.cropIndex
import app.absentmotion.model.effects
import app.absentmotion.model.withNewCrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CropOrderTest {
    private val catalog = EffectCatalog.parse { File("../shared/assets/effects", it).inputStream() }
    private fun effect(id: String) = catalog.find("absent.$id")!!.instance()
    private val base = Scene.parse("""<scene width="100" height="100" fps="30"><shape id="1" startTime="0" endTime="1000" s=".rect"/></scene>""")
    private fun ids(scene: Scene) = scene.layer(1)!!.effects.map { it["id"] }

    @Test fun aNewCropGoesBeforeTheFirstTiles() {
        val tiled = base.update(1) { it.addEffect(effect("blur")).addEffect(effect("tiles")).addEffect(effect("glow")).addEffect(effect("tiles")) }
        assertEquals(listOf("absent.blur", "absent.crop", "absent.tiles", "absent.glow", "absent.tiles"), ids(tiled.update(1) { it.withNewCrop(effect("crop")) }))
    }

    @Test fun withoutTilesANewCropStillGoesLast() {
        val blurred = base.update(1) { it.addEffect(effect("blur")) }
        assertEquals(listOf("absent.blur", "absent.crop"), ids(blurred.update(1) { it.withNewCrop(effect("crop")) }))
        assertEquals(listOf("absent.crop"), ids(base.update(1) { it.withNewCrop(effect("crop")) }))
    }

    @Test fun undoTakesTheNewCropAwayAndRedoPutsItBackBeforeTiles() {
        var scene = base.update(1) { it.addEffect(effect("tiles")) }
        val history = EditHistory({ scene }) { next, _ -> scene = next }
        history.edit(null, scene.update(1) { it.withNewCrop(effect("crop")) })
        assertEquals(listOf("absent.crop", "absent.tiles"), ids(scene))
        history.undo()
        assertEquals(listOf("absent.tiles"), ids(scene))
        history.redo()
        assertEquals(listOf("absent.crop", "absent.tiles"), ids(scene))
    }

    @Test fun aSavedTilesThenCropStackKeepsItsOrder() {
        val saved = Scene.parse(base.update(1) { it.addEffect(effect("tiles")).addEffect(effect("crop")) }.toXml())
        val layer = saved.layer(1)!!
        assertEquals(listOf("absent.tiles", "absent.crop"), layer.effects.map { it["id"] })
        assertTrue(layer.cropIndex > layer.effects.indexOfFirst { it["id"] == "absent.tiles" })
    }
}
