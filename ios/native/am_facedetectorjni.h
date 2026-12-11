#pragma once

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

jlong Java_app_absentmotion_media_FaceDetector_nativeCreate(JNIEnv* env, jclass a1, jbyteArray model);
jfloatArray Java_app_absentmotion_media_FaceDetector_nativeDetect(JNIEnv* env, jclass a1, jlong handle, jbyteArray rgb, jint width, jint height, jfloat threshold);
void Java_app_absentmotion_media_FaceDetector_nativeRelease(JNIEnv* a0, jclass a1, jlong handle);

#ifdef __cplusplus
}
#endif
