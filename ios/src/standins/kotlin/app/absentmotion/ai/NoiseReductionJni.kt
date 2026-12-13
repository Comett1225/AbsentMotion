@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.absentmotion.ai

import app.absentmotion.ios.*
import app.absentmotion.ios.engine.*

internal object NoiseReductionJni {
    fun nativeCreate(): Long = jni { Java_app_absentmotion_ai_NoiseReduction_nativeCreate(jniEnv, null) }
    fun nativeProcess(handle: Long, pcm: FloatArray): FloatArray = jni { jniFloats(Java_app_absentmotion_ai_NoiseReduction_nativeProcess(jniEnv, null, handle, f(pcm))) ?: FloatArray(0) }
    fun nativeDestroy(handle: Long): Unit = jni { Java_app_absentmotion_ai_NoiseReduction_nativeDestroy(jniEnv, null, handle) }
    fun nativeOpenModel(model: ByteArray): Long = jni { Java_app_absentmotion_ai_NoiseReduction_nativeOpenModel(jniEnv, null, b(model)) }
    fun nativeModelProcess(handle: Long, pcm: FloatArray): FloatArray = jni { jniFloats(Java_app_absentmotion_ai_NoiseReduction_nativeModelProcess(jniEnv, null, handle, f(pcm))) ?: FloatArray(0) }
    fun nativeCloseModel(handle: Long): Unit = jni { Java_app_absentmotion_ai_NoiseReduction_nativeCloseModel(jniEnv, null, handle) }
    fun nativeOpenDpdfnet(param: ByteArray, weights: ByteArray): Long = jni { Java_app_absentmotion_ai_NoiseReduction_nativeOpenDpdfnet(jniEnv, null, b(param), b(weights)) }
    fun nativeDpdfnetProcess(handle: Long, pcm: FloatArray): FloatArray = jni { jniFloats(Java_app_absentmotion_ai_NoiseReduction_nativeDpdfnetProcess(jniEnv, null, handle, f(pcm))) ?: FloatArray(0) }
    fun nativeCloseDpdfnet(handle: Long): Unit = jni { Java_app_absentmotion_ai_NoiseReduction_nativeCloseDpdfnet(jniEnv, null, handle) }
    fun nativeForkDpdfnet(handle: Long): Long = jni { Java_app_absentmotion_ai_NoiseReduction_nativeForkDpdfnet(jniEnv, null, handle) }
}
