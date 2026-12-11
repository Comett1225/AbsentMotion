#pragma once

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

jlong Java_app_absentmotion_audio_NativeFx_nativeCreate(JNIEnv* env, jclass a1, jintArray kinds, jint rate, jint maxBlock);
jboolean Java_app_absentmotion_audio_NativeFx_nativeSet(JNIEnv* env, jclass a1, jlong handle, jfloatArray values);
void Java_app_absentmotion_audio_NativeFx_nativeProcess(JNIEnv* env, jclass a1, jlong handle, jfloatArray data, jint frames);
void Java_app_absentmotion_audio_NativeFx_nativeReset(JNIEnv* a0, jclass a1, jlong handle);
jint Java_app_absentmotion_audio_NativeFx_nativeLatency(JNIEnv* a0, jclass a1, jlong handle);
void Java_app_absentmotion_audio_NativeFx_nativeDestroy(JNIEnv* a0, jclass a1, jlong handle);

#ifdef __cplusplus
}
#endif
