package app.absentmotion.pc

import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.RemapPreset
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.XmlNode
import app.absentmotion.model.keys
import app.absentmotion.model.remapMoved
import app.absentmotion.model.withKeyframes
import org.junit.Assert.assertEquals
import org.junit.Test

class RemapPresetTest {
    private fun timing(preset: RemapPreset, end: Float) = VideoTiming(Layer(XmlNode("shape", mapOf("id" to "1", "startTime" to "0", "endTime" to "2000"),
        listOf(XmlNode("timeRemap").withKeyframes(preset.keys(end))))))

    @Test
    fun presetsMapLayerTimeToClipTime() {
        val normal = timing(RemapPreset.Normal, 7f)
        assertEquals(0.0, normal.mediaMs(0.0), 1e-3)
        assertEquals(7000.0, normal.mediaMs(2000.0), 1e-3)
        val reverse = timing(RemapPreset.Reverse, 7f)
        assertEquals(7000.0, reverse.mediaMs(0.0), 1e-3)
        assertEquals(0.0, reverse.mediaMs(2000.0), 1e-3)
        val scrub = timing(RemapPreset.Scrub, 7f)
        listOf(0.0 to 0.0, 500.0 to 4000.0, 1000.0 to 2000.0, 1500.0 to 5000.0, 2000.0 to 7000.0).forEach { (local, media) ->
            assertEquals(media, scrub.mediaMs(local), 1e-2)
        }
    }

    @Test
    fun dragKeepsEndsAndGaps() {
        val keys = listOf(Keyframe(0f, "0"), Keyframe(0.5f, "1"), Keyframe(1f, "2"))
        val middle = keys.remapMoved(1, 0.99f, 3f)[1]
        assertEquals(0.96f, middle.t, 1e-6f)
        assertEquals(3f, middle.v.toFloat(), 1e-6f)
        assertEquals(0.04f, keys.remapMoved(1, -1f, 0f)[1].t, 1e-6f)
        assertEquals(0f, keys.remapMoved(0, 0.3f, 1f)[0].t, 0f)
        assertEquals(1f, keys.remapMoved(2, 0.3f, 1f)[2].t, 0f)
        assertEquals(keys, keys.remapMoved(5, 0.3f, 1f))
    }
}
