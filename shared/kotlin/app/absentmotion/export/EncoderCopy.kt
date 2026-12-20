package app.absentmotion.export

import android.hardware.HardwareBuffer
import android.view.Surface
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal class EncoderCopy(surface: Surface, turn: Boolean, padRight: Int, padBottom: Int) : AutoCloseable {
    private var handle = nativeOpen(surface, turn, padRight, padBottom).also { check(it != 0L) { "encoder copy set-up failed" } }

    fun copy(buffer: HardwareBuffer, presentNs: Long): Boolean = nativeCopy(handle, buffer, presentNs)

    override fun close() {
        if (handle != 0L) nativeClose(handle)
        handle = 0L
    }

    private companion object {
        @JvmStatic external fun nativeOpen(surface: Surface, turn: Boolean, padRight: Int, padBottom: Int): Long
        @JvmStatic external fun nativeCopy(handle: Long, buffer: HardwareBuffer, presentNs: Long): Boolean
        @JvmStatic external fun nativeClose(handle: Long)
    }
}

internal class EncoderFeed(input: Surface, width: Int, height: Int, turn: Boolean = false, padRight: Int = 0, padBottom: Int = 0) : AutoCloseable {
    private val buffers = Array(2) { HardwareBuffer.create(width, height, HardwareBuffer.RGBA_8888, 1,
        HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE) }
    private val copy = try { EncoderCopy(input, turn, padRight, padBottom) } catch (t: Throwable) { buffers.forEach { it.close() }; throw t }
    private val copier = Executors.newSingleThreadExecutor { Thread(it, "am-export-copy").apply { isDaemon = true } }
    private val closeLock = Any()
    private var closed = false
    private var active = false
    private var released = false
    private val copies = arrayOfNulls<Future<Boolean>>(2)
    private var sent = 0
    var waitedNs = 0L
        private set
    var timedOut = false
        private set

    val next: HardwareBuffer get() = buffers[sent % 2]

    suspend fun ready(): Boolean = done(sent % 2)

    private fun releaseNative() {
        if (released) return
        released = true
        copy.close()
        buffers.forEach { it.close() }
    }

    fun send(presentNs: Long) {
        val buffer = next
        copies[sent++ % 2] = copier.submit<Boolean> {
            synchronized(closeLock) {
                if (closed) return@submit false
                active = true
            }
            try {
                copy.copy(buffer, presentNs)
            } finally {
                synchronized(closeLock) {
                    active = false
                    if (closed) releaseNative()
                }
            }
        }
    }

    suspend fun flush(): Boolean = done(sent % 2) and done((sent + 1) % 2)

    private suspend fun done(slot: Int): Boolean {
        val copying = copies[slot] ?: return true
        copies[slot] = null
        val started = System.nanoTime()
        return try {
            if (copying.isDone) copying.get()
            else kotlinx.coroutines.runInterruptible { copying.get(COPY_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }
        } catch (_: java.util.concurrent.TimeoutException) {
            timedOut = true
            copying.cancel(true)
            false
        } catch (e: kotlinx.coroutines.CancellationException) {
            copying.cancel(true)
            throw e
        } catch (_: Throwable) {
            false
        }.also { waitedNs += System.nanoTime() - started }
    }

    override fun close() {
        copies.forEach { it?.let { f -> runCatching { f.get(CLOSE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }.onFailure { f.cancel(true) } } }
        copier.shutdownNow()
        runCatching { copier.awaitTermination(CLOSE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }
        synchronized(closeLock) {
            closed = true
            if (!active) releaseNative()
        }
    }

    private companion object {
        const val COPY_TIMEOUT_MS = 15_000L
        const val CLOSE_TIMEOUT_MS = 1_500L
    }
}
