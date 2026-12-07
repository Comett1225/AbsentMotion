package app.absentmotion.ui.editor

import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimelineSnapTest {
    private val fps = 30

    @Test fun theBottomScrollbarMapsTheFingerToTheWholeTimeline() {
        assertEquals(0f, TimelineMath.panFraction(100f, 100f, 400f, 120f, 0f))
        assertEquals(0.5f, TimelineMath.panFraction(240f, 100f, 400f, 120f, 0f))
        assertEquals(1f, TimelineMath.panFraction(380f, 100f, 400f, 120f, 0f))
        assertEquals(0f, TimelineMath.panFraction(0f, 100f, 400f, 120f, 0f))
        assertEquals(1f, TimelineMath.panFraction(1000f, 100f, 400f, 120f, 0f))
        assertEquals(0f, TimelineMath.panFraction(160f, 100f, 400f, 120f, 60f))
    }

    @Test fun snapsToTheNearestTargetInsideTheZone() {
        val targets = setOf(30, 45, 90)
        assertEquals(30, TimelineMath.snapFrame(1010f, targets, fps, 20f))
        assertEquals(30, TimelineMath.snapFrame(990f, targets, fps, 20f))
        assertEquals(45, TimelineMath.snapFrame(1490f, targets, fps, 20f))
        assertNull(TimelineMath.snapFrame(1100f, targets, fps, 20f))
        assertNull(TimelineMath.snapFrame(1000f, emptySet(), fps, 20f))
    }

    @Test fun snappingIsFrameExact() {
        val targets = setOf(37)
        val exact = TimelineMath.frameTimeMs(37, fps)
        for (offset in -15..15) assertEquals(37, TimelineMath.snapFrame(exact + offset, targets, fps, 15f))
        assertNull(TimelineMath.snapFrame(exact + 15.5f, targets, fps, 15f))
    }

    @Test fun theZoneIsEightDpAtEveryZoom() {
        val targets = setOf(60)
        val at = TimelineMath.frameTimeMs(60, fps)
        fun zone(dpPerSecond: Float) = 8f / (dpPerSecond / 1000f)
        assertNull(TimelineMath.snapFrame(at + 30f, targets, fps, zone(1000f)))
        assertEquals(60, TimelineMath.snapFrame(at + 30f, targets, fps, zone(100f)))
        assertEquals(60, TimelineMath.snapFrame(at + 700f, targets, fps, zone(10f)))
    }

    @Test fun targetsAreThePlayheadBookmarksAndOtherLayersEdgesAndKeys() {
        val key = { t: String -> XmlNode("kf", mapOf("t" to t, "v" to "0,0,0")) }
        val moving = XmlNode("shape", mapOf("id" to "1", "startTime" to "0", "endTime" to "2999"),
            listOf(XmlNode("transform", children = listOf(XmlNode("location", children = listOf(key("0"), key("0.3")))))))
        val other = XmlNode("shape", mapOf("id" to "2", "startTime" to "1000", "endTime" to "1999"),
            listOf(XmlNode("transform", children = listOf(XmlNode("location", children = listOf(key("0"), key("0.5")))))))
        val scene = Scene.create("t", 1080, 1080, fps, 0).let { Scene(it.node.copy(children = it.node.children + moving + other)) }
            .withBookmarks(listOf(2500))
        val targets = TimelineMath.snapTargets(scene, skip = 1, playhead = 12)
        assertEquals(setOf(12, 75, 30, 60, 45), targets)
        val all = TimelineMath.snapTargets(scene, skip = 0, playhead = 12)
        assertEquals(setOf(12, 75, 30, 60, 45, 0, 90, 27), all)
    }

    @Test fun edgesOffTheFrameGridSnapToTheFramesWhereTheClipAppearsAndDisappears() {
        val clip = XmlNode("shape", mapOf("id" to "2", "startTime" to "3482", "endTime" to "3981"))
        val scene = Scene.create("t", 1080, 1080, 60, 0).let { Scene(it.node.copy(children = it.node.children + clip)) }
        val targets = TimelineMath.snapTargets(scene, skip = 1, playhead = 0)
        assertEquals(setOf(0, 209, 239), targets)
        assertEquals(scene.firstShownFrame(3482), 209)
        assertEquals(scene.lastShownFrame(3981), 238)
    }

    @Test fun scrubSnapsToNearbyBookmarksAndLeavesDistantFramesAlone() {
        val clip = XmlNode("shape", mapOf("id" to "1", "startTime" to "0", "endTime" to "2999"))
        val scene = Scene.create("t", 1080, 1080, fps, 0).add(Layer(clip)).withBookmarks(listOf(1000, 2512, 5000))
        val marks = TimelineMath.bookmarkFrames(scene)
        assertEquals(setOf(30, 75, 150), marks)
        val zone = 8f / (100f / 1000f)
        assertEquals(MoveTarget(30, 30), TimelineMath.scrubTarget(1040f, marks, fps, zone, scene.lastFrame))
        assertEquals(MoveTarget(30, 30), TimelineMath.scrubTarget(920f, marks, fps, zone, scene.lastFrame))
        assertEquals(MoveTarget(75, 75), TimelineMath.scrubTarget(2460f, marks, fps, zone, scene.lastFrame))
        assertEquals(MoveTarget(33, null), TimelineMath.scrubTarget(1100f, marks, fps, zone, scene.lastFrame))
        assertEquals(MoveTarget(15, null), TimelineMath.scrubTarget(500f, marks, fps, zone, scene.lastFrame))
        assertEquals(MoveTarget(30, null), TimelineMath.scrubTarget(1000f, emptySet(), fps, zone, scene.lastFrame))
        assertEquals(MoveTarget(90, null), TimelineMath.scrubTarget(3000f, setOf(150), fps, 5000f, scene.lastFrame))
    }

    @Test fun phonesScrubFreelyUnlessTheBookmarkSnapSettingIsOn() {
        val clip = XmlNode("shape", mapOf("id" to "1", "startTime" to "0", "endTime" to "2999"))
        val scene = Scene.create("t", 1080, 1080, fps, 0).add(Layer(clip)).withBookmarks(listOf(1000, 2512, 5000))
        assertEquals(emptySet<Int>(), TimelineMath.scrubSnapTargets(scene, desk = false, enabled = false))
        assertEquals(setOf(30, 75, 150), TimelineMath.scrubSnapTargets(scene, desk = false, enabled = true))
        assertEquals(emptySet<Int>(), TimelineMath.scrubSnapTargets(scene, desk = true, enabled = true))
    }
}
