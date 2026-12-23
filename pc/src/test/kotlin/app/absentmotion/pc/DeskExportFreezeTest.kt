package app.absentmotion.pc

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import app.absentmotion.engine.NativeEngine
import app.absentmotion.media.FramePace
import app.absentmotion.media.NativeSink
import app.absentmotion.platform.playFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class DeskExportFreezeTest {
    @Test fun closingWhileTheEncoderIsStuckReturnsAndFreesItAfterTheWrite() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stopped = AtomicBoolean()
        val freed = AtomicInteger()
        val sink = object : NativeSink(4) {
            init { handle = 1L }
            override fun send(data: ByteArray, count: Int): Boolean { entered.countDown(); release.await(); return !stopped.get() }
            override fun end(): String? = null
            override fun free() { freed.incrementAndGet() }
            override fun stop() { stopped.set(true) }
        }
        val writer = thread { runCatching { sink.output.write(ByteArray(4)) } }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val closer = thread { sink.close() }
        closer.join(2000)
        assertFalse("close waited for the stuck write", closer.isAlive)
        assertTrue(stopped.get())
        assertEquals(0, freed.get())
        release.countDown()
        writer.join(5000)
        assertEquals(1, freed.get())
        sink.close()
        assertEquals(1, freed.get())
    }

    @Test fun framesWhoseTimesDoNotAdvanceStillWaitAFrame() {
        val broken = FramePace(1 / 30.0) { 0L }
        val dues = List(5) { broken.due(0.0) }
        assertTrue(dues.toString(), dues.zipWithNext().all { (a, b) -> b - a >= 33_000_000 })
        val normal = FramePace(1 / 30.0) { 0L }
        assertEquals(listOf(0L, 33_333_333L, 66_666_666L), listOf(0.0, 1 / 30.0, 2 / 30.0).map { normal.due(it) })
    }

    @Test fun aLoopingPreviewReusesThreeBitmaps() {
        val (w, h, count) = Triple(4, 2, 12)
        val shown = ArrayList<ImageBitmap>()
        playFrames(java.io.ByteArrayInputStream(ByteArray(w * h * 4 * count) { (it / (w * h * 4) + 1).toByte() }), w, h) { shown += it; true }
        assertEquals(count, shown.size)
        assertEquals(3, shown.map { System.identityHashCode(it.asSkiaBitmap()) }.toSet().size)
        assertEquals(0x0c0c0c0c, shown.last().asSkiaBitmap().getColor(1, 1))
    }

    @Test fun trimFreesTheEnginesGraphicsMemory() {
        NativeEngine().use { engine ->
            engine.setScene("""<scene width="512" height="512" fps="30" totalTime="999" bgcolor="#ff000000"><shape id="1" startTime="0" endTime="999" fillType="color" s=".rect"><transform><location value="256,256,0" /></transform><property name="size" type="vec2" value="200,200" /><fillColor value="#ffff0000" /><effect id="absent.blur" hidden="false" /></shape></scene>""")
            assertTrue(engine.stillInto(100.0, 512, 512, ByteArray(512 * 512 * 4)))
            val before = engine.gpuBytes()
            assumeTrue("no graphics card", before > 0)
            engine.trim()
            assertTrue("$before -> ${engine.gpuBytes()}", engine.gpuBytes() < before / 4)
        }
    }
}
