package app.absentmotion.ui.editor

import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.XmlNode
import app.absentmotion.model.videoTimeUs
import app.absentmotion.model.keyframes
import app.absentmotion.model.withKeyframes
import app.absentmotion.ui.editor.panels.withMediaFill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFillReplaceTest {
    private val trimmed = Layer(XmlNode("text", linkedMapOf(
        "id" to "1", "startTime" to "0", "endTime" to "3000", "fillType" to "media", "fillVideo" to "content://old",
        "inTime" to "5000", "outTime" to "8000",
    )))

    private fun video(uri: String, ms: Long) = MediaDeclaration(XmlNode("media", mapOf("uri" to uri, "type" to "video/mp4", "duration" to "${ms * 1000}")))

    @Test fun aShorterReplacementStartsInsideTheNewClip() {
        val replaced = trimmed.withMediaFill(video("content://short", 1000))
        val fill = replaced.mediaFill!!
        assertEquals(0, fill.inTime)
        assertEquals(1000, fill.outTime)
        val scene = Scene(Scene.create("t", 100, 100, 30, 0).node.copy(children = listOf(replaced.node)))
        for (ms in listOf(0, 500, 2999)) assertTrue(replaced.videoTimeUs(ms, scene) in 0..1_000_000L)
    }

    @Test fun replacingMediaPreservesLayerEditsAndCanFillAShape() {
        val scene = Scene.parse("""
            <scene>
                <shape id="7" parent="2" clippingMask="true" startTime="1200" endTime="4200" speed="1.5"
                       fillType="media" fillVideo="content://old" mediaFillMode="fit" inTime="5000" outTime="9500">
                    <transform><location><kf t="0" v="10,20,0"/><kf t="1" v="30,40,0"/></location></transform>
                    <effect id="absent.edgeglow"/>
                    <speedMap><kf t="5000000000" v="1.5"/><kf t="6000000000" v="2.0"/></speedMap>
                </shape>
                <shape id="8" startTime="0" endTime="1000" fillType="color"/>
            </scene>
        """.trimIndent())
        val layer = scene.layer(7)!!
        val replaced = layer.withMediaFill(video("content://long", 20_000))
        val expected = layer.node.with("fillVideo", "content://long").with("inTime", null).with("outTime", "20000")
        assertEquals(expected.withChild("speedMap", null), replaced.node.withChild("speedMap", null))
        assertEquals(0, replaced.mediaFill!!.inTime)
        val before = VideoTiming(layer)
        val after = VideoTiming(replaced)
        for (ms in listOf(0.0, 500.0, 2000.0)) assertEquals(before.mediaMs(ms) - 5000, after.mediaMs(ms), 0.001)

        val image = MediaDeclaration(XmlNode("media", mapOf("uri" to "content://pic", "type" to "image/png")))
        val shape = scene.layer(8)!!.withMediaFill(image)
        assertEquals("media", shape.fillType)
        assertEquals(image.uri, shape.mediaFill!!.uri)
    }

    @Test fun anImageReplacementDropsTheVideoTrim() {
        val image = MediaDeclaration(XmlNode("media", mapOf("uri" to "content://pic", "type" to "image/png")))
        val replaced = trimmed.withMediaFill(image)
        assertEquals(null, replaced.node["inTime"])
        assertEquals(null, replaced.node["outTime"])
        assertEquals("content://pic", replaced.node["fillImage"])
    }

    @Test fun switchingTheFillTypeLeavesAnAnimatedColourAlone() {
        val colour = XmlNode("fillColor").withKeyframes(listOf(Keyframe(0f, "#ffff0000"), Keyframe(1f, "#ff0000ff", "cubicBezier 0.42 0.0 0.58 1.0")))
        val layer = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "1000", "fillType" to "color"), listOf(colour)), 0.5f, 0.49f..0.51f)
        for (type in listOf("none", "color", "gradient")) assertEquals(colour, layer.withFill(type).node.child("fillColor"))
        assertEquals(3, layer.withFill("color", 0xff00ff00.toInt()).node.child("fillColor")!!.keyframes.size)
    }
}
