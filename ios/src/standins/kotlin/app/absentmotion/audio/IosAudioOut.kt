@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package app.absentmotion.audio

import kotlinx.cinterop.*
import platform.AudioToolbox.*
import platform.CoreAudioTypes.*
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.NSLock
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.dateWithTimeIntervalSinceNow

internal class IosAudioOut(private val rate: Int) {
    private val ring = FloatArray(rate / 2 * 2)
    private var start = 0
    private var filled = 0
    private val state = NSCondition()
    private val queueLock = NSLock()
    private var queue: AudioQueueRef? = null
    private val self = StableRef.create(this)
    @Volatile private var closed = false
    @Volatile private var running = false
    @Volatile private var interrupted = false
    private var interruptions: platform.darwin.NSObjectProtocol? = null
    private var disposed = false
    @Volatile var played = 0L
        private set
    private var tap: java.io.FileOutputStream? = null
    private var tapBytes = ByteArray(0)
    private var peak = 0f
    private var counted = 0

    fun start(): Boolean {
        queueLock.lock()
        try {
            if (closed) return false
            if (tap == null && kotlin.native.Platform.isDebugBinary && java.io.File(app.absentmotion.ios.IosOs.cacheDir, "audio-tap").exists()) {
                tap = runCatching { java.io.FileOutputStream(java.io.File(app.absentmotion.ios.IosOs.cacheDir, "audio-tap.f32"), true) }.getOrNull()
            }
            if (queue == null && !create()) return false
            if (interruptions == null) interruptions = NSNotificationCenter.defaultCenter.addObserverForName("AVAudioSessionInterruptionNotification", null, null) { note ->
                val type = (note?.userInfo?.get("AVAudioSessionInterruptionTypeKey") as? NSNumber)?.unsignedLongValue
                val ended = type == 0uL
                val opts = (note?.userInfo?.get("AVAudioSessionInterruptionOptionKey") as? NSNumber)?.unsignedLongValue ?: 0uL
                val shouldResume = (opts and 1uL) != 0uL
                if (type == 1uL) {
                    interrupted = true
                    app.absentmotion.ios.Main.post { app.absentmotion.ios.IosHost.state?.editor?.playing = false }
                } else if (ended && shouldResume) {
                    queueLock.lock()
                    try {
                        if (running && !closed) {
                            interrupted = false
                            queue?.let { AudioQueueStart(it, null) }
                            state.lock()
                            state.broadcast()
                            state.unlock()
                        }
                    } finally {
                        queueLock.unlock()
                    }
                }
            }
            interrupted = false
            running = AudioQueueStart(queue, null) == 0
            return running
        } finally {
            queueLock.unlock()
        }
    }

    fun stop() {
        queueLock.lock()
        try {
            running = false
            queue?.let { AudioQueuePause(it) }
        } finally {
            queueLock.unlock()
        }
        state.lock()
        start = 0
        filled = 0
        state.broadcast()
        state.unlock()
    }

    fun close() {
        queueLock.lock()
        try {
            if (closed) return
            closed = true
            running = false
            interruptions?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
            interruptions = null
            queue?.let {
                AudioQueuePause(it)
                AudioQueueDispose(it, true)
            }
            queue = null
            runCatching { tap?.close() }
            tap = null
            if (!disposed) {
                disposed = true
                self.dispose()
            }
        } finally {
            queueLock.unlock()
        }
        state.lock()
        start = 0
        filled = 0
        state.broadcast()
        state.unlock()
    }

    fun free(): Int {
        state.lock()
        val n = (ring.size - filled) / 2
        state.unlock()
        return n
    }

    fun push(block: FloatArray, frames: Int, alive: () -> Boolean): Boolean {
        var at = 0
        val total = frames * 2
        state.lock()
        try {
            while (at < total) {
                while (filled == ring.size) {
                    if (!alive() || closed || interrupted) return false
                    autoreleasepool { state.waitUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.01)) }
                }
                val n = minOf(total - at, ring.size - filled)
                for (k in 0 until n) ring[(start + filled + k) % ring.size] = block[at + k]
                filled += n
                at += n
            }
        } finally {
            state.unlock()
        }
        return true
    }

    private fun fill(buffer: AudioQueueBufferRef) {
        val data = buffer.pointed.mAudioData!!.reinterpret<FloatVar>()
        val want = (buffer.pointed.mAudioDataBytesCapacity.toInt() / 8) * 2
        state.lock()
        val n = minOf(want, filled)
        for (k in 0 until n) data[k] = ring[(start + k) % ring.size]
        start = (start + n) % ring.size
        filled -= n
        state.broadcast()
        state.unlock()
        for (k in n until want) data[k] = 0f
        if (kotlin.native.Platform.isDebugBinary) measure(data, want)
        played += n / 2
        buffer.pointed.mAudioDataByteSize = (want * 4).toUInt()
    }

    private fun measure(data: CPointer<FloatVar>, count: Int) {
        for (k in 0 until count) peak = maxOf(peak, kotlin.math.abs(data[k]))
        tap?.let { out ->
            val need = count * 4
            if (tapBytes.size < need) tapBytes = ByteArray(need)
            val bytes = data.reinterpret<ByteVar>()
            for (i in 0 until need) tapBytes[i] = bytes[i]
            runCatching { out.write(tapBytes, 0, need) }
        }
        counted += count / 2
        if (counted >= rate) {
            if (peak > 0f) platform.Foundation.NSLog("AMAudio out peak ${(peak * 1000).toInt()} per mille")
            peak = 0f
            counted = 0
        }
    }

    private fun create(): Boolean = memScoped {
        val format = alloc<AudioStreamBasicDescription>().apply {
            mSampleRate = rate.toDouble()
            mFormatID = kAudioFormatLinearPCM
            mFormatFlags = kAudioFormatFlagIsFloat or kAudioFormatFlagIsPacked
            mBytesPerPacket = 8u
            mFramesPerPacket = 1u
            mBytesPerFrame = 8u
            mChannelsPerFrame = 2u
            mBitsPerChannel = 32u
        }
        val made = alloc<AudioQueueRefVar>()
        if (AudioQueueNewOutput(format.ptr, staticCFunction(::refill), self.asCPointer(), null, null, 0u, made.ptr) != 0) return false
        val q = made.value ?: return false
        repeat(3) {
            val buffer = alloc<AudioQueueBufferRefVar>()
            if (AudioQueueAllocateBuffer(q, (rate / 100 * 8).toUInt(), buffer.ptr) == 0) {
                buffer.value?.let { b -> fill(b); AudioQueueEnqueueBuffer(q, b, 0u, null) }
            }
        }
        queue = q
        true
    }

    internal fun refilled(queue: AudioQueueRef?, buffer: AudioQueueBufferRef) = autoreleasepool {
        if (closed) return@autoreleasepool
        fill(buffer)
        AudioQueueEnqueueBuffer(queue, buffer, 0u, null)
    }
}

private fun refill(context: COpaquePointer?, queue: AudioQueueRef?, buffer: AudioQueueBufferRef?) {
    context?.asStableRef<IosAudioOut>()?.get()?.refilled(queue, buffer ?: return)
}
