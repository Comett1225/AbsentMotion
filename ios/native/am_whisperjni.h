#pragma once

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

jlong Java_app_absentmotion_ai_Whisper_nativeOpen(JNIEnv * env, jobject a1, jstring path, jint heads);
void Java_app_absentmotion_ai_Whisper_nativeCancel(JNIEnv *, jobject a1, jlong handle);
void Java_app_absentmotion_ai_Whisper_nativeClose(JNIEnv *, jobject a1, jlong handle);
jbyteArray Java_app_absentmotion_ai_Whisper_nativeRun(JNIEnv * env, jobject a1, jlong handle, jfloatArray pcm, jboolean english, jobject listener);
jbyteArray Java_app_absentmotion_ai_Whisper_nativeRunLanguage(JNIEnv * env, jobject a1, jlong handle, jfloatArray pcm, jstring language, jobject listener);

#ifdef __cplusplus
}
#endif
