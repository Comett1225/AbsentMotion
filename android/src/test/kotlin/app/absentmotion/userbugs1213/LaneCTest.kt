package app.absentmotion.userbugs1213

import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.replaceMedia
import org.junit.Assert.assertEquals
import org.junit.Test

class LaneCTest {
    private fun scene(inTime: Int) = Scene.parse(
        """<scene width="100" height="100">
            <media uri="amproj:old.mp4" type="video/mp4" duration="30000000"/>
            <shape id="1" fillType="media" fillVideo="amproj:old.mp4" inTime="$inTime" outTime="${inTime + 3000}" loop="true" loopIn="$inTime"/>
        </scene>""",
    )

    private val mine = MediaDeclaration(XmlNode("media", mapOf("uri" to "amproj:mine.mp4", "type" to "video/mp4", "duration" to "8000000")))

    @Test fun swappedVideoShorterThanTheOldTrimPlaysFromItsStart() {
        val node = scene(12000).replaceMedia("amproj:old.mp4", mine, dropMarks = true).layers.first().node
        assertEquals("amproj:mine.mp4", node["fillVideo"])
        assertEquals(null, node["inTime"])
        assertEquals(null, node["loopIn"])
        assertEquals("8000", node["outTime"])
    }

    @Test fun swappedVideoKeepsATrimThatStillFits() {
        val node = scene(2000).replaceMedia("amproj:old.mp4", mine, dropMarks = true).layers.first().node
        assertEquals("2000", node["inTime"])
        assertEquals("5000", node["outTime"])
    }
}
