@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.absentmotion.ai

import app.absentmotion.ios.*
import app.absentmotion.ios.engine.*
import java.util.function.IntConsumer

internal object WhisperJni {
    fun nativeOpen(path: String, heads: Int): Long = jni { Java_app_absentmotion_ai_Whisper_nativeOpen(jniEnv, null, s(path), heads) }
    fun nativeCancel(handle: Long): Unit = jni { Java_app_absentmotion_ai_Whisper_nativeCancel(jniEnv, null, handle) }
    fun nativeClose(handle: Long): Unit = jni { Java_app_absentmotion_ai_Whisper_nativeClose(jniEnv, null, handle) }
    fun nativeRun(handle: Long, pcm: FloatArray, english: Boolean, listener: IntConsumer): ByteArray? = jni { jniBytes(Java_app_absentmotion_ai_Whisper_nativeRun(jniEnv, null, handle, f(pcm), english.jni(), step { listener.accept(it.toInt()); true })) }
    fun nativeRunLanguage(handle: Long, pcm: FloatArray, language: String, listener: IntConsumer): ByteArray? = jni { jniBytes(Java_app_absentmotion_ai_Whisper_nativeRunLanguage(jniEnv, null, handle, f(pcm), s(language), step { listener.accept(it.toInt()); true })) }
}
