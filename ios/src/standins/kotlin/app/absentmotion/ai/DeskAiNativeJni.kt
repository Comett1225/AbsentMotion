@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.absentmotion.ai

import app.absentmotion.ios.*
import app.absentmotion.ios.engine.*

internal object DeskAiNativeJni {
    fun nativeCutoutPixels(handle: Long, pixels: IntArray, width: Int, height: Int, size: Int): Int = jni { Java_app_absentmotion_ai_DeskAiNative_nativeCutoutPixels(jniEnv, null, handle, i(pixels), width, height, size) }
    fun nativeCaptionCpu(): Boolean = jni { Java_app_absentmotion_ai_DeskAiNative_nativeCaptionCpu(jniEnv, null).jni() }
}
