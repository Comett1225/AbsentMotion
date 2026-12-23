@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.absentmotion.media

import app.absentmotion.ios.*
import app.absentmotion.ios.engine.*

internal object FaceDetectorJni {
    fun nativeCreate(model: ByteArray): Long = jni { Java_app_absentmotion_media_FaceDetector_nativeCreate(jniEnv, null, b(model)) }
    fun nativeDetect(handle: Long, rgb: ByteArray, width: Int, height: Int, threshold: Float): FloatArray = jni { jniFloats(Java_app_absentmotion_media_FaceDetector_nativeDetect(jniEnv, null, handle, b(rgb), width, height, threshold)) ?: FloatArray(0) }
    fun nativeRelease(handle: Long): Unit = jni { Java_app_absentmotion_media_FaceDetector_nativeRelease(jniEnv, null, handle) }
}
