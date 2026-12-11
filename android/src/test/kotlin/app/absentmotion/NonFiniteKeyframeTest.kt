package app.absentmotion

import app.absentmotion.model.Layer
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.XmlNode
import app.absentmotion.model.floats
import app.absentmotion.model.formatFloats
import app.absentmotion.model.keyframes
import app.absentmotion.model.valueAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NonFiniteKeyframeTest {
    @Test fun keyframesWithNonFiniteTimesAreIgnoredInsteadOfCrashing() {
        val node = XmlNode("opacity", emptyMap(), listOf(
            XmlNode("kf", linkedMapOf("t" to "0", "v" to "1")),
            XmlNode("kf", linkedMapOf("t" to "NaN", "v" to "2")),
            XmlNode("kf", linkedMapOf("t" to "Infinity", "v" to "3")),
            XmlNode("kf", linkedMapOf("t" to "-Infinity", "v" to "4")),
            XmlNode("kf", linkedMapOf("v" to "5")),
        ))
        assertEquals(listOf(0f, 0f), node.keyframes.map { it.t })
        for (t in listOf(-1f, 0f, 0.5f, 1f, 2f)) assertTrue(node.valueAt(t) in setOf("1", "5"))
    }

    @Test fun keyedSwitchesFlipHalfwayLikeTheEngine() {
        val node = XmlNode("property", mapOf("type" to "bool"), listOf(
            XmlNode("kf", linkedMapOf("t" to "0", "v" to "true")),
            XmlNode("kf", linkedMapOf("t" to "1", "v" to "false")),
        ))
        assertEquals(listOf("true", "true", "false", "false"), listOf(0f, 0.4f, 0.6f, 1f).map { node.valueAt(it) })
    }

    @Test fun aSpeedMapWithNonFiniteKeysOrValuesStillGivesFiniteTimes() {
        val map = XmlNode("speedMap", linkedMapOf("value" to "NaN"), listOf(
            XmlNode("kf", mapOf("t" to "0", "v" to "1")),
            XmlNode("kf", mapOf("t" to "NaN", "v" to "2")),
            XmlNode("kf", mapOf("t" to "1000000000", "v" to "NaN")),
            XmlNode("kf", mapOf("t" to "2000000000", "v" to "2")),
        ))
        val layer = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "3000", "fillType" to "media",
            "fillVideo" to "content://v", "speed" to "NaN"), listOf(map)))
        val timing = VideoTiming(layer)
        for (ms in listOf(0.0, 500.0, 1500.0, 2999.0, 5000.0)) assertTrue(timing.mediaMs(ms).isFinite())
        val constant = Layer(layer.node.copy(children = listOf(XmlNode("speedMap", linkedMapOf("value" to "NaN")))))
        assertEquals(1000.0, VideoTiming(constant).mediaMs(1000.0), 1e-6)
    }

    @Test fun invalidNumbersKeepTheirPlaceAndAreNeverWritten() {
        assertEquals(listOf(7f, 5f, 0f), floats("NaN,5", floatArrayOf(7f, 8f, 0f)).toList())
        assertEquals(listOf(1f, 0f, 3f), floats("1,x,3,", FloatArray(0)).toList())
        assertEquals("0.000000,2.000000", formatFloats(floatArrayOf(Float.NaN, 2f)))
    }

    @Test fun aLayerEndingBeforeItStartsReadsAsZeroLength() {
        val layer = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "500", "endTime" to "100")))
        assertEquals(500, layer.endTime)
    }

    @Test fun nonFiniteQueryTimesDoNotCrashValueAtOrVideoTiming() {
        val node = XmlNode("opacity", emptyMap(), listOf(
            XmlNode("kf", linkedMapOf("t" to "0", "v" to "0")),
            XmlNode("kf", linkedMapOf("t" to "1", "v" to "1")),
        ))
        assertEquals("0", node.valueAt(Float.NaN))
        assertEquals("0", node.valueAt(Float.NEGATIVE_INFINITY))
        assertEquals("1", node.valueAt(Float.POSITIVE_INFINITY))

        val video = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "0", "endTime" to "2000", "fillType" to "media", "fillVideo" to "content://v"), listOf(
            XmlNode("speedMap", emptyMap(), listOf(
                XmlNode("kf", linkedMapOf("t" to "0", "v" to "1")),
                XmlNode("kf", linkedMapOf("t" to "1000000000", "v" to "2")),
            )),
        )))
        val timing = VideoTiming(video)
        assertTrue(timing.mediaMs(Double.NaN).isFinite())
        assertTrue(timing.localMs(Double.NaN).isFinite())
        assertTrue(timing.speed(Double.NaN).isFinite())
    }
}
