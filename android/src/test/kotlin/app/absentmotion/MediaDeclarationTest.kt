package app.absentmotion

import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.exifOrientation
import app.absentmotion.model.fpsText
import app.absentmotion.model.imageUris
import app.absentmotion.model.mapMediaUris
import app.absentmotion.model.replaceMedia
import app.absentmotion.model.mediaUris
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaDeclarationTest {
    @Test fun aVideosFrameRateIsStoredAsFramesPerSecond() {
        assertEquals("30.00", fpsText(30f))
        assertEquals("29.97", fpsText(29.97f))
        assertEquals(30f, MediaDeclaration(XmlNode("media", mapOf("fps" to fpsText(30f)))).fps)
        assertEquals(null, MediaDeclaration(XmlNode("media", mapOf("fps" to "0.00"))).fps)
    }

    @Test fun everyExifOrientationGivesItsTurnAndMirror() {
        val expected = mapOf(0 to (0 to false), 1 to (0 to false), 2 to (0 to true), 3 to (180 to false), 4 to (180 to true),
            5 to (270 to true), 6 to (90 to false), 7 to (90 to true), 8 to (270 to false), 9 to (0 to false))
        for ((tag, turn) in expected) assertEquals("tag $tag", turn, exifOrientation(tag))
    }

    @Test fun unusedFillMediaIsIgnoredWhenFillTypeIsNotMedia() {
        val scene = Scene.parse(
            """<scene width="100" height="100">
                <shape id="1" fillType="color" fillImage="amproj:leftover.png" fillVideo="amproj:leftover.mp4"/>
                <shape id="2" fillType="none" fillImage="amproj:none.png"/>
                <shape id="3" fillType="gradient" fillVideo="amproj:grad.mp4"/>
                <shape id="4" fillType="media" fillImage="amproj:used.png"/>
                <shape id="5" fillType="media" fillVideo="amproj:used.mp4"/>
                <image id="6" fillImage="amproj:img.png"/>
                <video id="7" fillVideo="amproj:vid.mp4"/>
                <audio id="8" src="amproj:song.mp3"/>
                <model id="9" src="amproj:mesh.glb"/>
            </scene>""",
        )
        assertEquals(
            setOf("amproj:used.png", "amproj:used.mp4", "amproj:img.png", "amproj:vid.mp4", "amproj:song.mp3", "amproj:mesh.glb"),
            scene.node.mediaUris(),
        )
        assertEquals(setOf("amproj:used.png", "amproj:img.png"), scene.node.imageUris())
    }

    @Test fun stabilizerSamplesAreNotMediaAndFollowTheirClip() {
        val samples = "0,0.000000,0.000000,0.000000 33,0.010000,0.020000,0.000000"
        val scene = Scene.parse(
            """<scene width="100" height="100">
                <media uri="amproj:clip.mp4" filename="clip.mp4" type="video/mp4"/>
                <shape id="1" fillType="media" fillVideo="amproj:clip.mp4"><effect id="absent.stabilizer"><stabpath uri="amproj:clip.mp4" w="100" h="100" from="0" to="33" src="$samples"/></effect></shape>
            </scene>""",
        )
        assertEquals(setOf("amproj:clip.mp4"), scene.node.mediaUris())
        val moved = scene.node.mapMediaUris { if (it == "amproj:clip.mp4") "amproj:moved.mp4" else "blocked-$it" }
        val stab = moved.children.first { it.name == "shape" }.children.first().children.first()
        assertEquals("amproj:moved.mp4", stab["uri"])
        assertEquals(samples, stab["src"])
        val swapped = scene.replaceMedia("amproj:clip.mp4", MediaDeclaration(XmlNode("media", mapOf("uri" to "amproj:other.mp4", "type" to "video/mp4"))), dropMarks = true)
        assertEquals(null, swapped.node.children.first { it.name == "shape" }.children.first().children.firstOrNull { it.name == "stabpath" })
    }

    @Test fun swappingAPictureForAVideoPlaysTheVideoAndBack() {
        val scene = Scene.parse(
            """<scene width="100" height="100">
                <media uri="amproj:pic.png" filename="pic.png" type="image/png"/>
                <shape id="1" fillType="media" fillImage="amproj:pic.png"/>
            </scene>""",
        )
        val video = MediaDeclaration(XmlNode("media", mapOf("uri" to "amproj:clip.mp4", "type" to "video/mp4", "duration" to "4000000")))
        val toVideo = scene.replaceMedia("amproj:pic.png", video).layers.first().node
        assertEquals(null, toVideo["fillImage"])
        assertEquals("amproj:clip.mp4", toVideo["fillVideo"])
        assertEquals("4000", toVideo["outTime"])
        val unknown = MediaDeclaration(XmlNode("media", mapOf("uri" to "amproj:clip.mp4", "type" to "video/mp4", "duration" to "0")))
        val noLength = scene.replaceMedia("amproj:pic.png", unknown).layers.first().node
        assertEquals("amproj:clip.mp4", noLength["fillVideo"])
        assertEquals(null, noLength["outTime"])
        val picture = MediaDeclaration(XmlNode("media", mapOf("uri" to "amproj:still.png", "type" to "image/png")))
        val back = Scene(scene.node).replaceMedia("amproj:pic.png", video).replaceMedia("amproj:clip.mp4", picture).layers.first().node
        assertEquals("amproj:still.png", back["fillImage"])
        assertEquals(null, back["fillVideo"])
        assertEquals(null, back["outTime"])
        val same = scene.replaceMedia("amproj:pic.png", picture).layers.first().node
        assertEquals("amproj:still.png", same["fillImage"])
    }
}
