package app.absentmotion

import app.absentmotion.model.*
import org.junit.Assert.*
import org.junit.Test

class TimeStretchTest {
    private fun layer(xml: String) = Layer(XmlNode.parse(xml))

    @Test fun stretchingEndToPlayheadScalesKeyframeTimesAndKeepsTheStart() {
        val layer = layer("""<text id="1" startTime="1000" endTime="3000"><transform><opacity><kf t="0" v="0"/><kf t="0.5" v="0.5"/><kf t="1" v="1"/></opacity></transform></text>""")
        val stretched = layer.timeStretchedTo(5000)
        assertEquals(1000, stretched.startTime)
        assertEquals(5000, stretched.endTime)
        assertEquals(3000, stretched.timeOf(0.5f))
        assertEquals(layer.node.child("transform"), stretched.node.child("transform"))
        assertEquals("3000", layer.node["endTime"])
    }

    @Test fun shrinkingAVideoToThePlayheadSpeedsItUpWithoutLosingContent() {
        val layer = layer("""<shape id="1" startTime="0" endTime="4000" fillType="media" fillVideo="clip"/>""")
        val shrunk = layer.timeStretchedTo(1000)
        assertEquals(0, shrunk.startTime)
        assertEquals(1000, shrunk.endTime)
        assertEquals(4.0, shrunk.node["speed"]?.toDoubleOrNull()!!, 1e-6)
        assertEquals(VideoTiming(layer).mediaMs(4000.0), VideoTiming(shrunk).mediaMs(1000.0), 1.0)
    }

    @Test fun stretchingAVideoToThePlayheadSlowsItDownWithoutLosingContent() {
        val layer = layer("""<shape id="1" startTime="0" endTime="4000" fillType="media" fillVideo="clip"/>""")
        val stretched = layer.timeStretchedTo(8000)
        assertEquals(8000, stretched.endTime)
        assertEquals(0.5, stretched.node["speed"]?.toDoubleOrNull()!!, 1e-6)
        assertEquals(VideoTiming(layer).mediaMs(4000.0), VideoTiming(stretched).mediaMs(8000.0), 1.0)
    }

    @Test fun aKeyframedSpeedRampKeepsItsShapeAcrossTheStretch() {
        val layer = layer("""<shape id="1" startTime="0" endTime="4000" fillType="media" fillVideo="clip"><speedMap><kf t="0" v="1"/><kf t="4000000000" v="3"/></speedMap></shape>""")
        val stretched = layer.timeStretchedTo(8000)
        assertEquals(8000, stretched.endTime)
        assertNull(stretched.node["speed"])
        assertEquals(listOf(0.5f, 1.5f), stretched.node.child("speedMap")!!.keyframes.map { it.v.toFloat() })
        assertEquals(VideoTiming(layer).mediaMs(4000.0), VideoTiming(stretched).mediaMs(8000.0), 1.0)
    }

    @Test fun aGroupShowsTheSameInnerTimeAtMatchingRelativePositions() {
        val layer = layer("""<embedScene id="1" startTime="2000" endTime="4000" inTime="400"><scene fps="30" totalTime="4000" retime="off"><text id="2" startTime="0" endTime="4000"/></scene></embedScene>""")
        val stretched = layer.timeStretchedTo(6000)
        assertEquals("800", stretched.node["inTime"])
        for (u in listOf(0.0, 0.25, 0.5, 1.0)) {
            val before = layer.nestedTime(layer.startTime + u * 2000, 30, quantize = false).ms
            val after = stretched.nestedTime(stretched.startTime + u * 4000, 30, quantize = false).ms
            assertEquals(before, after, 2.0)
        }
    }

    @Test fun aRemappedLayerStretchesWithoutTouchingTheMap() {
        val layer = layer("""<shape id="1" startTime="0" endTime="4000" fillType="media" fillVideo="clip"><timeRemap><kf t="0" v="0"/><kf t="1" v="4"/></timeRemap></shape>""")
        val stretched = layer.timeStretchedTo(8000)
        assertEquals(8000, stretched.endTime)
        assertNull(stretched.node["speed"])
        assertEquals(layer.node.child("timeRemap"), stretched.node.child("timeRemap"))
        assertEquals(VideoTiming(layer).mediaMs(4000.0), VideoTiming(stretched).mediaMs(8000.0), 1.0)
    }

    @Test fun targetsOutsideTheLayerChangeNothing() {
        val layer = layer("""<shape id="1" startTime="1000" endTime="4000" fillType="media" fillVideo="clip"/>""")
        assertTrue(layer.timeStretchedTo(500) === layer)
        assertTrue(layer.timeStretchedTo(4000) === layer)
    }

    @Test fun zeroLengthStretchAndRetimeDoNotProduceNonFiniteSpeed() {
        val zero = layer("""<embedScene id="1" startTime="500" endTime="500" inTime="100"><scene fps="30" totalTime="1000" retime="off"/></embedScene>""")
        assertTrue(zero.timeStretchedTo(1000) === zero)
        val normal = layer("""<shape id="1" startTime="0" endTime="1000" fillType="media" fillVideo="clip"/>""")
        assertTrue(normal.retimedVideo(500, 500) === normal)
    }

    @Test fun framePairWithEmptyStampsReturnsZeroPair() {
        val scene = Scene(XmlNode("scene", linkedMapOf("width" to "1080", "height" to "1920", "fps" to "30", "totalTime" to "1000")))
        val video = layer("""<shape id="1" startTime="0" endTime="1000" fillType="media" fillVideo="clip"/>""")
        assertEquals(FramePair(0L, 0L, 0f), video.framePair(0.0, scene, LongArray(0)))
    }
}
