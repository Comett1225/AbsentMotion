#pragma once

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

jlong Java_app_absentmotion_media_ObjectTracker_nativeCreate(JNIEnv* env, jclass a1, jbyteArray backbone, jbyteArray head);
void Java_app_absentmotion_media_ObjectTracker_nativeStart(JNIEnv* env, jclass a1, jlong handle, jbyteArray rgb, jint width, jint height, jfloatArray box);
jfloatArray Java_app_absentmotion_media_ObjectTracker_nativeTrack(JNIEnv* env, jclass a1, jlong handle, jbyteArray rgb, jint width, jint height, jfloat keep);
void Java_app_absentmotion_media_ObjectTracker_nativeRelease(JNIEnv* a0, jclass a1, jlong handle);

#ifdef __cplusplus
}
#endif
