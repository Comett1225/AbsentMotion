package app.absentmotion.editor

import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.keyframes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PasteAcrossSizesTest {
    private fun shape(id: Long, location: String) =
        """<shape id="$id" startTime="0" endTime="1000" fillType="color" s=".rect"><transform>$location</transform><property name="size" type="vec2" value="200,200" /></shape>"""

    private fun still(id: Long, x: Float, y: Float) = shape(id, """<location value="$x,$y,0" />""")
    private fun moving(id: Long, from: String, to: String) = shape(id, """<location><kf t="0.000000" v="$from,0" /><kf t="1.000000" v="$to,0" /></location>""")
    private fun group(id: Long, w: Int, h: Int, inner: String) =
        """<embedScene id="$id" startTime="0" endTime="1000"><transform><location value="${w / 2f},${h / 2f},0" /></transform><scene width="$w" height="$h" fps="30" totalTime="1000" retime="off">$inner</scene></embedScene>"""

    private fun project(w: Int, h: Int, vararg layers: String) =
        Scene.parse("""<scene title="t" width="$w" height="$h" fps="30" totalTime="1000" bgcolor="#ff000000">${layers.joinToString("")}</scene>""")

    private fun Scene.pasteInto(target: Scene): Scene =
        target.pastedCopies(layersToCopy(layers.map { it.id }.toSet()), width to height, 0).fold(target) { acc, layer -> acc.add(layer) }

    private fun Layer.keyCount() = node.child("transform")?.child("location")?.keyframes?.size ?: 0

    private fun Scene.shows(layer: Layer) = layer.location[0] in 0f..width.toFloat() && layer.location[1] in 0f..height.toFloat()

    @Test fun aLayerPastedIntoAProjectOfAnotherSizeLandsInTheFrame() {
        val source = project(720, 1280, still(1, 580.25f, 1014.43f))
        for ((w, h) in listOf(1280 to 720, 1080 to 1920, 360 to 360)) {
            val pasted = source.pasteInto(Scene.create("t", w, h, 30, 0)).layers.single()
            assertTrue("$w x $h: ${pasted.location.toList()}", Scene.create("t", w, h, 30, 0).shows(pasted))
        }
        val same = source.pasteInto(Scene.create("t", 720, 1280, 30, 0)).layers.single()
        assertEquals(580.25f, same.location[0], 1e-3f)
        assertEquals(1014.43f, same.location[1], 1e-3f)
    }

    @Test fun aWholeProjectPastedIntoASmallerOneMovesAsOnePieceIntoTheFrame() {
        val source = project(2160, 3840, still(1, 1080f, 1920f), still(2, 1080f, 600f), moving(3, "300,3000", "1800,3000"),
            group(4, 2160, 3840, still(41, 900f, 1900f)))
        val target = Scene.create("t", 1080, 1920, 30, 0)
        val pasted = source.pasteInto(target).layers
        val dx = pasted[0].location[0] - 1080f
        val dy = pasted[0].location[1] - 1920f
        for ((was, now) in source.layers.zip(pasted)) {
            assertEquals(was.location[0] + dx, now.location[0], 1e-3f)
            assertEquals(was.location[1] + dy, now.location[1], 1e-3f)
        }
        assertTrue(pasted[0].location.toList().toString(), target.shows(pasted[0]))
        assertEquals(2, pasted[2].keyCount())
        assertEquals(1800f + dx, pasted[2].at(1000, 30).location[0], 1e-3f)
        assertEquals(source.layers[3].nested!!.layers.map { it.location.toList() }, pasted[3].nested!!.layers.map { it.location.toList() })
        val centred = project(1080, 1920, still(1, 540f, 960f)).pasteInto(Scene.create("t", 1920, 1080, 30, 0)).layers.single()
        assertEquals(960f, centred.location[0], 1e-3f)
        assertEquals(540f, centred.location[1], 1e-3f)
    }

    @Test fun draggingPastedLayersMovesThemWithoutNewKeyframes() {
        val source = project(720, 1280, still(1, 360f, 640f), moving(2, "100,100", "600,100"), group(3, 720, 1280, moving(31, "10,10", "90,90") + still(32, 50f, 50f)))
        val pasted = source.pasteInto(Scene.create("t", 1280, 720, 30, 0))
        val ids = pasted.layers.map { it.id }.toSet()
        val moved = pasted.movedTogether(ids, 500, 0f, 0f, 1f, 30f, -20f)
        for ((before, after) in pasted.layers.zip(moved.layers)) {
            assertEquals(before.keyCount(), after.keyCount())
            assertEquals(before.location[0] + 30f, after.location[0], 1e-3f)
            assertEquals(before.location[1] - 20f, after.location[1], 1e-3f)
            assertEquals(before.nested?.node, after.nested?.node)
        }
        val slide = moved.layers[1].at(1000, 30)
        assertEquals(pasted.layers[1].at(1000, 30).location[0] + 30f, slide.location[0], 1e-3f)
        val scaled = pasted.movedTogether(ids, 500, 640f, 360f, 2f, 0f, 0f)
        assertEquals(pasted.layers.map { it.keyCount() }, scaled.layers.map { it.keyCount() })
        assertEquals(0, scaled.layers[0].node.child("transform")!!.child("scale")!!.keyframes.size)
    }

    @Test fun draggingOnePastedGroupMovesOnlyTheGroup() {
        val inner = moving(31, "10,10", "90,90") + still(32, 50f, 50f)
        val still = group(3, 720, 1280, inner)
        val animated = still.replace("""<location value="360.0,640.0,0" />""", """<location><kf t="0.000000" v="360,640,0" /><kf t="1.000000" v="360,300,0" /></location>""")
        for ((xml, keys) in listOf(still to 0, animated to 3)) {
            val scene = project(720, 1280, xml).pasteInto(Scene.create("t", 1280, 720, 30, 0))
            val before = scene.layers.single()
            val after = scene.update(before.id, 500) { scene.withWorldLocation(it, 500) { x, y -> x + 40f to y - 10f } }.layers.single()
            assertEquals(keys, after.keyCount())
            assertEquals(before.nested!!.node, after.nested!!.node)
        }
    }

    @Test fun layersPastedFromFarOffTheCanvasLandInTheMiddle() {
        val source = project(1080, 1080, still(1, 3000f, -1800f), still(2, 3400f, -1600f))
        val target = Scene.create("t", 1080, 1080, 30, 0)
        val pasted = source.pasteInto(target).layers
        val mx = (pasted.minOf { it.location[0] } + pasted.maxOf { it.location[0] }) / 2f
        val my = (pasted.minOf { it.location[1] } + pasted.maxOf { it.location[1] }) / 2f
        assertEquals(540f, mx, 1e-3f)
        assertEquals(540f, my, 1e-3f)
        assertEquals(400f, pasted[1].location[0] - pasted[0].location[0], 1e-3f)
        assertTrue(pasted.all { it.keyCount() == 0 })
    }
}
