@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.absentmotion.media

import app.absentmotion.ios.*
import app.absentmotion.ios.engine.*

internal object ObjectTrackerJni {
    fun nativeCreate(backbone: ByteArray, head: ByteArray): Long = jni { Java_app_absentmotion_media_ObjectTracker_nativeCreate(jniEnv, null, b(backbone), b(head)) }
    fun nativeStart(handle: Long, rgb: ByteArray, width: Int, height: Int, box: FloatArray): Unit = jni { Java_app_absentmotion_media_ObjectTracker_nativeStart(jniEnv, null, handle, b(rgb), width, height, f(box)) }
    fun nativeTrack(handle: Long, rgb: ByteArray, width: Int, height: Int, keep: Float): FloatArray = jni { jniFloats(Java_app_absentmotion_media_ObjectTracker_nativeTrack(jniEnv, null, handle, b(rgb), width, height, keep)) ?: FloatArray(0) }
    fun nativeRelease(handle: Long): Unit = jni { Java_app_absentmotion_media_ObjectTracker_nativeRelease(jniEnv, null, handle) }
}
