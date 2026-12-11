#pragma once

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

jboolean Java_app_absentmotion_ai_DeskAiNative_nativeCaptionCpu(JNIEnv *, jobject a1);
jint Java_app_absentmotion_ai_DeskAiNative_nativeCutoutPixels(JNIEnv * env, jobject a1, jlong handle, jintArray pixels, jint width, jint height, jint size);

#ifdef __cplusplus
}
#endif
