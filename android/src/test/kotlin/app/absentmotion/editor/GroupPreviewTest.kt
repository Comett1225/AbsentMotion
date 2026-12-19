package app.absentmotion.editor

import app.absentmotion.audio.AudioClip
import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupPreviewTest {
    private val project = Scene.parse("""<scene width="100" height="100" fps="30" totalTime="9999">
        <audio id="1" startTime="0" endTime="9999" src="music"/>
        <embedScene id="2" startTime="3000" endTime="4999" inTime="200" speed="2">
            <scene width="100" height="100" fps="60" totalTime="4999" retime="off">
                <audio id="3" startTime="0" endTime="4999" src="voice"/>
                <embedScene id="4" startTime="1000" endTime="2999">
                    <scene width="100" height="100" fps="30" totalTime="1999" retime="off">
                        <audio id="5" startTime="0" endTime="1999" src="effect"/>
                    </scene>
                </embedScene>
            </scene>
        </embedScene>
    </scene>""")

    @Test fun trimmedGroupMapsItsVisibleDuration() {
        val group = GroupPreview(project, listOf(2L))
        assertEquals(3000..4999, group.window)
        assertEquals(400, group.localTime(3000))
        assertEquals(3000, group.projectTime(0, emptyList()))
        assertEquals(3800, group.projectTime(2000, emptyList()))
        assertEquals(4999, group.projectTime(4999, emptyList()))
    }

    @Test fun nestedGroupUsesTheParentSpeedAndCut() {
        val group = GroupPreview(project, listOf(2L, 4L))
        assertEquals(3300..4299, group.window)
        assertEquals(600, group.localTime(3600))
        assertEquals(1600, group.localTime(3600, 1))
        assertEquals(3600, group.projectTime(600, emptyList()))
    }

    @Test fun groupOnlyKeepsTheOriginalClipTiming() {
        val group = GroupPreview(project, listOf(2L, 4L))
        val mix = AudioClip.of(group.groupMix())
        assertEquals(listOf("effect"), mix.map { it.uri })
        assertEquals(600.0, mix.single().mediaAt(3600.0), 0.001)
        assertEquals(listOf("music", "voice", "effect"), AudioClip.of(project).map { it.uri })
    }

    @Test fun opacityOnlyChangesTheSurroundingsInThePreview() {
        val root = Scene.parse("""<scene fps="30" totalTime="999" bgcolor="#ff000000">
            <shape id="1"><transform><opacity value="0.6"/></transform></shape>
            <embedScene id="2" startTime="0" endTime="999"><scene fps="30" totalTime="999">
                <shape id="3"><transform><opacity><kf t="0" v="0.4"/><kf t="1" v="0.8"/></opacity></transform></shape>
                <embedScene id="4" startTime="0" endTime="999"><scene fps="30" totalTime="999"><shape id="5"/></scene></embedScene>
            </scene></embedScene>
        </scene>""")
        val group = GroupPreview(root, listOf(2L, 4L))
        assertTrue(group.surroundings(1f).node === root.node)
        val preview = group.surroundings(0.5f)
        assertEquals(128, preview.bgColor ushr 24)
        assertEquals(0.3f, preview.layer(1)!!.opacity, 0.001f)
        assertEquals(0.6f, root.layer(1)!!.opacity, 0.001f)
        val inner = preview.layer(2)!!.nested!!
        assertEquals(0.2f, inner.layer(3)!!.opacity, 0.001f)
        assertEquals(1f, inner.layer(4)!!.opacity, 0.001f)
        assertEquals(1f, inner.layer(4)!!.nested!!.layer(5)!!.opacity, 0.001f)
    }

    @Test fun freezePreservesEntryAndFullPlacement() {
        val frozen = Scene.parse("""<scene fps="60" totalTime="8000">
            <embedScene id="1" startTime="2000" endTime="5999">
                <scene fps="60" totalTime="1999" retime="freeze"/>
            </embedScene>
        </scene>""")
        val group = GroupPreview(frozen, listOf(1L))
        assertTrue(group.localTime(5000) == group.localTime(5500))
        assertEquals(5500, group.projectTime(group.localTime(5500), listOf(5500)))
        assertEquals(2000..5999, group.window)
    }

    @Test fun heldLogoFollowsTheEntirePlacementWithoutChangingSourceLayers() {
        val root = Scene.parse("""<scene fps="60" totalTime="35432">
            <embedScene id="1" startTime="10766" endTime="14615" retimeLength="4033">
                <scene fps="60" totalTime="1998" retime="freeze">
                    <shape id="2" startTime="0" endTime="1999"/>
                    <shape id="3" startTime="0" endTime="1999"/>
                    <shape id="4" startTime="0" endTime="999"/>
                </scene>
            </embedScene>
        </scene>""")
        val group = GroupPreview(root, listOf(1L))
        assertEquals(10766..14615, group.window)
        val source = root.layer(1)!!.nested!!
        val timeline = group.timelineScene(source)
        assertEquals(230, timeline.lastFrame)
        assertEquals(listOf(3849, 3849, 999), timeline.layers.map { it.endTime })
        assertEquals(1999, source.layer(2)!!.endTime)
        assertEquals(1998, source.totalTime)
        for (frame in 0..timeline.lastFrame) {
            val ms = group.projectTime(timeline.frameStart(frame), emptyList())
            assertEquals(frame, timeline.frameAt(group.placementTime(ms)))
            val playing = root.frameStart(root.frameAt(group.window.first) + frame)
            assertEquals(frame, timeline.frameAt(group.placementTime(playing)))
        }
        assertEquals(231, root.frameAt(group.window.last) - root.frameAt(group.window.first) + 1)
        assertEquals(119, root.frameAt(group.localTime(root.frameStart(root.frameAt(group.window.last)))))
    }

    @Test fun playbackContinuesAfterThePlacementEvenWhenTheProjectEnds() {
        val scene = Scene.parse("""<scene fps="60" totalTime="6166">
            <embedScene id="1" startTime="0" endTime="6166">
                <scene fps="60" totalTime="9999" retime="freeze">
                    <shape id="2" startTime="0" endTime="9999"/>
                </scene>
            </embedScene>
        </scene>""")
        val group = GroupPreview(scene, listOf(1L))
        val timeline = group.timelineScene(scene.layer(1)!!.nested!!)
        assertEquals(0..370, group.placementFrames)
        assertEquals(370, timeline.frameAt(group.localTime(6166)))
        assertEquals(listOf(PlaybackSpan(true, 0..370), PlaybackSpan(false, 371..599)), group.playbackSpans(timeline.lastFrame))
        assertEquals(6166, scene.totalTime)
    }

    @Test fun trimmedAndSpedUpGroupsUseTheirLocalClockOnBothSides() {
        val group = GroupPreview(project, listOf(2L))
        val spans = group.playbackSpans(299)
        assertEquals(24..263, group.placementFrames)
        assertEquals(listOf(PlaybackSpan(false, 0..23), PlaybackSpan(true, 90..149), PlaybackSpan(false, 264..299)), spans)
        for (frame in 0..299) assertEquals(1, spans.count { it.contains(frame, group.placementFrames) })
    }

    @Test fun shortGnuPlacementStillPlaysBothSecondsOfSource() {
        val scene = Scene.parse("""<scene fps="60" totalTime="35432">
            <embedScene id="1" startTime="14916" endTime="15432" inTime="300" retimeLength="1999">
                <scene fps="60" totalTime="1998" retime="freeze"/>
            </embedScene>
        </scene>""")
        val group = GroupPreview(scene, listOf(1L))
        val spans = group.playbackSpans(119)
        assertEquals(18..48, group.placementFrames)
        assertEquals(0..17, spans.first().frames)
        assertEquals(49..119, spans.last().frames)
    }
}
