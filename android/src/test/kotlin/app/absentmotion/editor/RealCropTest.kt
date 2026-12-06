package app.absentmotion.editor

import app.absentmotion.model.CropBox
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.cropIndex
import app.absentmotion.model.mediaCrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RealCropTest {
    private val imageXml =
        """<scene width="1080" height="1080" fps="30" totalTime="1000"><media uri="pic" width="800" height="600" type="image/png" /><shape id="1" startTime="0" endTime="1000" fillType="media" fillImage="pic" mediaFillMode="fill" s=".rect"><transform><location value="540,540,0" /></transform><property name="size" type="vec2" value="400,300" /></shape></scene>"""

    @Test fun canRealCropDistinguishesMediaAndOtherLayers() {
        val mixed = Scene.parse(
            """<scene width="100" height="100" fps="30">
                <media uri="pic" width="200" height="200" type="image/png" />
                <media uri="vid" width="200" height="200" type="video/mp4" />
                <shape id="1" startTime="0" endTime="1000" fillType="media" fillImage="pic" s=".rect" />
                <shape id="2" startTime="0" endTime="1000" fillType="media" fillVideo="vid" s=".rect" />
                <shape id="3" startTime="0" endTime="1000" fillType="color" s=".rect" />
                <text id="4" startTime="0" endTime="1000" font="f"><content>hi</content></text>
                <embedScene id="5" startTime="0" endTime="1000"><scene width="100" height="100" fps="30" /></embedScene>
                <audio id="6" startTime="0" endTime="1000" src="a" />
            </scene>""",
        )
        assertTrue(mixed.layer(1)!!.canCrop && mixed.layer(1)!!.canRealCrop)
        assertTrue(mixed.layer(2)!!.canCrop && mixed.layer(2)!!.canRealCrop)
        assertTrue(mixed.layer(3)!!.canCrop && !mixed.layer(3)!!.canRealCrop)
        assertTrue(mixed.layer(4)!!.canCrop && !mixed.layer(4)!!.canRealCrop)
        assertTrue(mixed.layer(5)!!.canCrop && !mixed.layer(5)!!.canRealCrop)
        assertFalse(mixed.layer(6)!!.canCrop || mixed.layer(6)!!.canRealCrop)
    }

    @Test fun realCropResizesLayerKeepsCanvasPlaceAndUndoes() {
        var scene = Scene.parse(imageXml)
        val history = EditHistory({ scene }) { next, _ -> scene = next }
        val box = CropBox(left = 0.2f, top = 0.1f, right = 0.3f, bottom = 0.4f)
        history.edit(null, scene.withRealCrop(1, box, 0))
        val cropped = scene.layer(1)!!
        assertEquals(-1, cropped.cropIndex)
        assertNotNull(cropped.mediaCrop)
        assertEquals(0.2f, cropped.mediaCrop!!.left, 1e-4f)
        assertEquals(0.1f, cropped.mediaCrop!!.top, 1e-4f)
        assertEquals(0.7f, cropped.mediaCrop!!.right, 1e-4f)
        assertEquals(0.6f, cropped.mediaCrop!!.bottom, 1e-4f)
        val size = cropped.prop("size")!!
        assertEquals(200f, size[0], 1e-3f)
        assertEquals(150f, size[1], 1e-3f)
        assertEquals(500f, cropped.location[0], 1e-3f)
        assertEquals(450f, cropped.location[1], 1e-3f)

        val reset = scene.withoutRealCrop(1, 0)
        val restored = reset.layer(1)!!
        assertNull(restored.mediaCrop)
        assertEquals(400f, restored.prop("size")!![0], 1e-3f)
        assertEquals(300f, restored.prop("size")!![1], 1e-3f)
        assertEquals(540f, restored.location[0], 1e-3f)
        assertEquals(540f, restored.location[1], 1e-3f)

        history.undo()
        val undone = scene.layer(1)!!
        assertNull(undone.mediaCrop)
        assertEquals(400f, undone.prop("size")!![0], 1e-3f)
        assertEquals(300f, undone.prop("size")!![1], 1e-3f)
        assertEquals(540f, undone.location[0], 1e-3f)
        assertEquals(540f, undone.location[1], 1e-3f)

        history.redo()
        assertEquals(200f, scene.layer(1)!!.prop("size")!![0], 1e-3f)
        assertNotNull(scene.layer(1)!!.mediaCrop)
    }

    @Test fun realCropOnRotatedLayerCompensatesLocationInWorldSpace() {
        val turned = Scene.parse(
            """<scene width="1000" height="1000" fps="30" totalTime="1000">
                <media uri="pic" width="400" height="200" type="image/png" />
                <shape id="1" startTime="0" endTime="1000" fillType="media" fillImage="pic" mediaFillMode="fill" s=".rect">
                    <transform><location value="500,500,0" /><rotation value="90" /></transform>
                    <property name="size" type="vec2" value="200,100" />
                </shape>
            </scene>""",
        )
        val cropped = turned.withRealCrop(1, CropBox(left = 0.5f, top = 0f, right = 0f, bottom = 0f), 0).layer(1)!!
        assertEquals(100f, cropped.prop("size")!![0], 1e-3f)
        assertEquals(100f, cropped.prop("size")!![1], 1e-3f)
        assertEquals(500f, cropped.location[0], 1e-2f)
        assertEquals(600f, cropped.location[1], 1e-2f)
    }
}
