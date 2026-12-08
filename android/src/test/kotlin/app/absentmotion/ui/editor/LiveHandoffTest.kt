package app.absentmotion.ui.editor

import app.absentmotion.engine.RenderedView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveHandoffTest {
    @Test fun holdsLastCachedFrameUntilLiveSurfaceRendersNewFrame() {
        val live = LiveHandoff()
        val stale = RenderedView(10L, 0)
        live.onLive(10L)
        assertFalse(live.draws(playing = true, frame = 0, timeMs = 0, covered = false, rendered = stale, shownFrame = 0))

        live.onCached(28)
        live.noteCached(29)
        assertTrue(live.draws(playing = true, frame = 29, timeMs = 966, covered = true, rendered = stale, shownFrame = 29))

        assertTrue(live.draws(playing = true, frame = 30, timeMs = 1000, covered = false, rendered = stale, shownFrame = 29))

        live.onLive(42L)
        assertTrue(live.draws(playing = true, frame = 30, timeMs = 1000, covered = false, rendered = stale, shownFrame = 29))

        live.onLive(43L)
        assertTrue(live.draws(playing = true, frame = 31, timeMs = 1033, covered = false, rendered = stale, shownFrame = 29))

        val fresh = RenderedView(43L, 1033)
        assertFalse(live.draws(playing = true, frame = 31, timeMs = 1033, covered = false, rendered = fresh, shownFrame = 29))

        live.onCached(50)
        live.onLive(50L)
        assertFalse(live.draws(playing = true, frame = 51, timeMs = 1700, covered = false, rendered = fresh, shownFrame = 29))
    }

    @Test fun anOlderRenderedFrameIsStaleOnlyWhilePausedAndUncached() {
        val rendered = RenderedView(7L, 100)
        assertTrue(previewStale(playing = false, rendered = rendered, timeMs = 133, cached = false))
        assertFalse(previewStale(playing = true, rendered = rendered, timeMs = 133, cached = false))
        assertFalse(previewStale(playing = false, rendered = rendered, timeMs = 100, cached = false))
        assertFalse(previewStale(playing = false, rendered = rendered, timeMs = 133, cached = true))
    }
}
