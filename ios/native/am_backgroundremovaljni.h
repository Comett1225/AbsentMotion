#pragma once

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

jlong Java_app_absentmotion_ai_BackgroundRemoval_nativeLoad(JNIEnv* env, jobject a1, jstring path);
jbyteArray Java_app_absentmotion_ai_BackgroundRemoval_nativeMatte(JNIEnv* env, jobject a1, jlong handle, jbyteArray rgb, jint width, jint height);
void Java_app_absentmotion_ai_BackgroundRemoval_nativeRelease(JNIEnv* a0, jobject a1, jlong handle);

#ifdef __cplusplus
}
#endif
