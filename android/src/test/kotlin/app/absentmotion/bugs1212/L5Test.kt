package app.absentmotion.bugs1212

import app.absentmotion.ai.PcmFeed
import app.absentmotion.audio.PcmChunk
import app.absentmotion.audio.PcmSource
import app.absentmotion.editor.extractedAudio
import app.absentmotion.model.Scene
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class L5Test {
    private class Chunks(private val chunks: List<Pair<Long, Int>>) : PcmSource {
        private var index = 0
        private var value = 1
        override val durationUs = -1L
        override fun seek(us: Long) = Unit
        override fun close() = Unit

        override fun next(): PcmChunk? {
            val (pts, count) = chunks.getOrNull(index++) ?: return null
            return PcmChunk().apply {
                pcm = ShortArray(count * 2) { (value + it / 2).toShort() }
                frames = count
                rate = 1000
                ptsUs = pts
                value += count
            }
        }
    }

    private fun left(pcm: ShortArray) = IntArray(pcm.size / 2) { pcm[2 * it].toInt() }

    @Test fun soundAfterAGapStaysAtItsTime() {
        val source = Chunks(listOf(0L to 100, 200_000L to 2))
        val feed = PcmFeed(source, source.next()!!, 1000)
        val out = left(feed.read(203))
        assertEquals(100, out[99])
        assertEquals(0, out[150])
        assertArrayEquals(intArrayOf(101, 102, 0), out.copyOfRange(200, 203))
    }

    @Test fun overlappingSoundIsNotPlayedTwice() {
        val source = Chunks(listOf(0L to 4, 2_000L to 4))
        val feed = PcmFeed(source, source.next()!!, 1000)
        assertArrayEquals(intArrayOf(1, 2, 3, 4, 7, 8, 0), left(feed.read(7)))
    }

    @Test fun extractAudioKeepsPitch() {
        val video = Scene.parse("""<scene width="100" height="100" fps="30">
            <shape id="1" startTime="0" endTime="1999" fillType="media" fillVideo="content://v" outTime="2000" speed="2" keepPitch="true"/></scene>""").layer(1)!!
        assertEquals("true", video.extractedAudio(2)!!.node["keepPitch"])
    }
}
