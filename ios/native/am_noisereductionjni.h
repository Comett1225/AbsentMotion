#pragma once

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

jlong Java_app_absentmotion_ai_NoiseReduction_nativeCreate(JNIEnv* env, jobject a1);
jfloatArray Java_app_absentmotion_ai_NoiseReduction_nativeProcess(JNIEnv* env, jobject a1, jlong handle, jfloatArray pcm);
void Java_app_absentmotion_ai_NoiseReduction_nativeDestroy(JNIEnv* a0, jobject a1, jlong handle);
jlong Java_app_absentmotion_ai_NoiseReduction_nativeOpenModel(JNIEnv* env, jobject a1, jbyteArray model);
jfloatArray Java_app_absentmotion_ai_NoiseReduction_nativeModelProcess(JNIEnv* env, jobject a1, jlong handle, jfloatArray pcm);
void Java_app_absentmotion_ai_NoiseReduction_nativeCloseModel(JNIEnv* a0, jobject a1, jlong handle);
jlong Java_app_absentmotion_ai_NoiseReduction_nativeOpenDpdfnet(JNIEnv* env, jobject a1, jbyteArray param, jbyteArray weights);
jlong Java_app_absentmotion_ai_NoiseReduction_nativeForkDpdfnet(JNIEnv* a0, jobject a1, jlong handle);
jfloatArray Java_app_absentmotion_ai_NoiseReduction_nativeDpdfnetProcess(JNIEnv* env, jobject a1, jlong handle, jfloatArray pcm);
void Java_app_absentmotion_ai_NoiseReduction_nativeCloseDpdfnet(JNIEnv* a0, jobject a1, jlong handle);

#ifdef __cplusplus
}
#endif
