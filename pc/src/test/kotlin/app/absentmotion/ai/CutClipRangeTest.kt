package app.absentmotion.ai

import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Test

class CutClipRangeTest {
    private val media = MediaDeclaration(XmlNode("media", linkedMapOf("uri" to "a.mp4", "duration" to "660000000", "width" to "1920", "height" to "1080", "fps" to "30")))

    private fun clip(vararg extra: Pair<String, String>) = Layer(XmlNode("shape", linkedMapOf("id" to "1", "startTime" to "5000", "endTime" to "25000",
        "fillType" to "media", "fillVideo" to "a.mp4", "inTime" to "300000", *extra)))

    @Test fun aCutPartOfALongVideoOnlyUsesThatPart() {
        assertEquals(20.0, clip().matteSeconds(media), 0.05)
        assertEquals(300000, clip().processFromMs)
        assertEquals(320000, clip().processToMs)
        assertEquals(20.0, clip("outTime" to "660000").matteSeconds(media), 0.05)
        assertEquals(10.0, clip("speed" to "0.5").matteSeconds(media), 0.05)
        assertEquals(15.0, clip("outTime" to "315000").matteSeconds(media), 0.05)
    }

    @Test fun aLoopingClipStillUsesItsLoop() {
        assertEquals(1.0, clip("outTime" to "301000", "loop" to "true").matteSeconds(media), 0.05)
    }
}
