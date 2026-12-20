package app.absentmotion.director

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectorEdlTest {
    @Test fun validatesAndAssemblesSceneMatchingMusicDuration() {
        val edl = DirectorEdl(
            durationMs = 2000,
            bpm = 120f,
            beatsMs = listOf(0, 500, 1000, 1500, 2000),
            segments = listOf(
                EdlSegment("seg_0", "a.mp4", 0, 1000, 0, 1000),
                EdlSegment("seg_1", "b.mp4", 0, 1000, 1000, 2000),
            ),
        )
        assertTrue(edl.validate().isEmpty())
        val scene = edl.assembleScene()
        assertEquals(2, scene.layers.size)
        assertEquals(0, scene.layers[0].startTime)
        assertEquals(2000, scene.layers[1].endTime)
    }
}
