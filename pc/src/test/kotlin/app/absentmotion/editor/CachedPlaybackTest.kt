package app.absentmotion.editor

import app.absentmotion.engine.RenderedView
import app.absentmotion.ui.editor.LiveHandoff
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.random.Random

class CachedPlaybackTest {
    @Test fun cachedFramesThatDecodeSlowerThanTheFrameRateHoldTheLatestOneInsteadOfThePausedPicture() {
        val side = 1920
        val noise = BufferedImage(side, side, BufferedImage.TYPE_INT_RGB)
        val random = Random(5)
        for (y in 0 until side) for (x in 0 until side) noise.setRGB(x, y, random.nextInt(0x1000000))
        val jpeg = ByteArrayOutputStream().also { ImageIO.write(noise, "jpg", it) }.toByteArray()
        val fps = 120
        val frames = 2 * fps
        val store = FrameStore(0, Long.MAX_VALUE)
        repeat(frames) { store.put(it, jpeg) }
        val player = FramePlayer(store, side, side)
        val live = LiveHandoff()
        live.onLive(1L)
        val paused = RenderedView(1L, 0)
        var drawn = 0
        val early = ArrayList<Pair<Int, Int>>()
        try {
            val start = System.nanoTime()
            for (frame in 0 until frames) {
                if (frame == 0) live.onCached(frame) else live.noteCached(frame)
                player.want(frame, playing = true)
                val next = start + (frame + 1) * 1_000_000_000L / fps
                while (System.nanoTime() < next) Thread.sleep(1)
                val shown = player.shown?.frame
                if (live.draws(playing = true, frame = frame, timeMs = frame * 1000 / fps, covered = true, rendered = paused, shownFrame = shown)) {
                    drawn++
                    if (shown!! > frame) early += frame to shown
                }
            }
        } finally {
            player.close()
            store.close()
        }
        println("[cached] drew a cached frame on $drawn of $frames frames, ${player.shows} pictures shown")
        assertTrue("cached frames from the future: $early", early.isEmpty())
        assertTrue("the paused picture showed on ${frames - drawn} of $frames frames", drawn >= frames * 3 / 4)
    }
}
