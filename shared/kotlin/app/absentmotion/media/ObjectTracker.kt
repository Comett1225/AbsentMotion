package app.absentmotion.media

import android.content.Context
import java.io.Closeable

internal class ObjectTracker(backbone: ByteArray, head: ByteArray) : Closeable {
    private var handle = nativeCreate(backbone, head)

    @Synchronized fun start(frame: RgbFrame, x: Float, y: Float, width: Float, height: Float) {
        check(handle != 0L) { "The object tracker is closed" }
        nativeStart(handle, frame.pixels, frame.width, frame.height, floatArrayOf(x, y, width, height))
    }

    @Synchronized fun track(frame: RgbFrame): FloatArray {
        check(handle != 0L) { "The object tracker is closed" }
        return nativeTrack(handle, frame.pixels, frame.width, frame.height, KEEP)
    }

    @Synchronized override fun close() {
        if (handle != 0L) nativeRelease(handle)
        handle = 0L
    }

    companion object {
        const val BACKBONE = "tracking/nanotrack_backbone_sim.onnx"
        const val HEAD = "tracking/nanotrack_head_sim.onnx"
        const val SIDE = 640
        const val KEEP = 0.9f

        init { runCatching { app.absentmotion.platform.loadNoiseLibrary() } }

        fun open(context: Context) = ObjectTracker(context.assets.open(BACKBONE).use { it.readBytes() }, context.assets.open(HEAD).use { it.readBytes() })

        @JvmStatic private external fun nativeCreate(backbone: ByteArray, head: ByteArray): Long
        @JvmStatic private external fun nativeStart(handle: Long, rgb: ByteArray, width: Int, height: Int, box: FloatArray)
        @JvmStatic private external fun nativeTrack(handle: Long, rgb: ByteArray, width: Int, height: Int, keep: Float): FloatArray
        @JvmStatic private external fun nativeRelease(handle: Long)
    }
}

internal fun objectFactor(width: Int, height: Int): Int = maxOf(1, kotlin.math.ceil(maxOf(width, height) / ObjectTracker.SIDE.toDouble()).toInt())
