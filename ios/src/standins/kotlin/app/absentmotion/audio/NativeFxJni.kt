@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.absentmotion.audio

import app.absentmotion.ios.*
import app.absentmotion.ios.engine.*

internal object NativeFxJni {
    fun nativeCreate(kinds: IntArray, rate: Int, maxBlock: Int): Long = jni { Java_app_absentmotion_audio_NativeFx_nativeCreate(jniEnv, null, i(kinds), rate, maxBlock) }
    fun nativeSet(handle: Long, values: FloatArray): Boolean = jni { Java_app_absentmotion_audio_NativeFx_nativeSet(jniEnv, null, handle, f(values)).jni() }
    fun nativeProcess(handle: Long, data: FloatArray, frames: Int): Unit = jni { Java_app_absentmotion_audio_NativeFx_nativeProcess(jniEnv, null, handle, f(data), frames) }
    fun nativeReset(handle: Long): Unit = Java_app_absentmotion_audio_NativeFx_nativeReset(jniEnv, null, handle)
    fun nativeLatency(handle: Long): Int = Java_app_absentmotion_audio_NativeFx_nativeLatency(jniEnv, null, handle)
    fun nativeDestroy(handle: Long): Unit = Java_app_absentmotion_audio_NativeFx_nativeDestroy(jniEnv, null, handle)
}
