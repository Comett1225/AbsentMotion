#include <jni.h>
#include <cstdint>
#include <exception>
#include <new>
#include <vector>
#include "faces/nanotrack.h"
#include "faces/yunet.h"

namespace {

void throwJava(JNIEnv* env, const char* type, const char* message) {
    env->ThrowNew(env->FindClass(type), message);
}

faces::Detector* detectorOf(jlong value) { return reinterpret_cast<faces::Detector*>(static_cast<intptr_t>(value)); }

faces::ObjectTracker* trackerOf(jlong value) { return reinterpret_cast<faces::ObjectTracker*>(static_cast<intptr_t>(value)); }

std::vector<std::uint8_t> bytesOf(JNIEnv* env, jbyteArray array) {
    const jsize size = array ? env->GetArrayLength(array) : 0;
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
    if (size > 0) env->GetByteArrayRegion(array, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    return bytes;
}

}

extern "C" JNIEXPORT jlong JNICALL
Java_app_absentmotion_media_FaceDetector_nativeCreate(JNIEnv* env, jclass, jbyteArray model) {
    const jsize size = model ? env->GetArrayLength(model) : 0;
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
    if (size > 0) env->GetByteArrayRegion(model, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return 0;
    try {
        return reinterpret_cast<intptr_t>(new faces::Detector(bytes.data(), bytes.size()));
    } catch (const std::bad_alloc&) {
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to load the face model");
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", e.what());
    }
    return 0;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_app_absentmotion_media_FaceDetector_nativeDetect(JNIEnv* env, jclass, jlong handle, jbyteArray rgb, jint width, jint height, jfloat threshold) {
    faces::Detector* detector = detectorOf(handle);
    if (!detector || !rgb || width < 1 || height < 1 || env->GetArrayLength(rgb) < static_cast<int64_t>(width) * height * 3) {
        throwJava(env, "java/lang/IllegalArgumentException", "Face detection needs width x height RGB pixels");
        return nullptr;
    }
    jbyte* pixels = env->GetByteArrayElements(rgb, nullptr);
    if (!pixels) return nullptr;
    std::vector<faces::Face> found;
    try {
        found = detector->detect(reinterpret_cast<const std::uint8_t*>(pixels), width, height, threshold);
    } catch (const std::bad_alloc&) {
        env->ReleaseByteArrayElements(rgb, pixels, JNI_ABORT);
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to look for faces");
        return nullptr;
    } catch (const std::exception& e) {
        env->ReleaseByteArrayElements(rgb, pixels, JNI_ABORT);
        throwJava(env, "java/lang/IllegalStateException", e.what());
        return nullptr;
    }
    env->ReleaseByteArrayElements(rgb, pixels, JNI_ABORT);
    std::vector<jfloat> values;
    for (const faces::Face& f : found) values.insert(values.end(), {f.x, f.y, f.width, f.height, f.score});
    jfloatArray out = env->NewFloatArray(static_cast<jsize>(values.size()));
    if (out && !values.empty()) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(values.size()), values.data());
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_media_FaceDetector_nativeRelease(JNIEnv*, jclass, jlong handle) {
    delete detectorOf(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_app_absentmotion_media_ObjectTracker_nativeCreate(JNIEnv* env, jclass, jbyteArray backbone, jbyteArray head) {
    const std::vector<std::uint8_t> b = bytesOf(env, backbone);
    if (env->ExceptionCheck()) return 0;
    const std::vector<std::uint8_t> h = bytesOf(env, head);
    if (env->ExceptionCheck()) return 0;
    try {
        return reinterpret_cast<intptr_t>(new faces::ObjectTracker(b.data(), b.size(), h.data(), h.size()));
    } catch (const std::bad_alloc&) {
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to load the tracking model");
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", e.what());
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_media_ObjectTracker_nativeStart(JNIEnv* env, jclass, jlong handle, jbyteArray rgb, jint width, jint height, jfloatArray box) {
    faces::ObjectTracker* tracker = trackerOf(handle);
    if (!tracker || !rgb || !box || width < 1 || height < 1 || env->GetArrayLength(rgb) < static_cast<int64_t>(width) * height * 3 || env->GetArrayLength(box) < 4) {
        throwJava(env, "java/lang/IllegalArgumentException", "Object tracking needs width x height RGB pixels and a box");
        return;
    }
    jfloat b[4];
    env->GetFloatArrayRegion(box, 0, 4, b);
    const std::vector<std::uint8_t> pixels = bytesOf(env, rgb);
    if (env->ExceptionCheck()) return;
    try {
        tracker->start(pixels.data(), width, height, {b[0], b[1], b[2], b[3], 1});
    } catch (const std::bad_alloc&) {
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to track the object");
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", e.what());
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_app_absentmotion_media_ObjectTracker_nativeTrack(JNIEnv* env, jclass, jlong handle, jbyteArray rgb, jint width, jint height, jfloat keep) {
    faces::ObjectTracker* tracker = trackerOf(handle);
    if (!tracker || !rgb || width < 1 || height < 1 || env->GetArrayLength(rgb) < static_cast<int64_t>(width) * height * 3) {
        throwJava(env, "java/lang/IllegalArgumentException", "Object tracking needs width x height RGB pixels");
        return nullptr;
    }
    const std::vector<std::uint8_t> pixels = bytesOf(env, rgb);
    if (env->ExceptionCheck()) return nullptr;
    faces::Box found;
    try {
        found = tracker->track(pixels.data(), width, height, keep);
    } catch (const std::bad_alloc&) {
        throwJava(env, "java/lang/OutOfMemoryError", "Not enough memory to track the object");
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", e.what());
        return nullptr;
    }
    const jfloat values[5] = {found.x, found.y, found.width, found.height, found.score};
    jfloatArray out = env->NewFloatArray(5);
    if (out) env->SetFloatArrayRegion(out, 0, 5, values);
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_media_ObjectTracker_nativeRelease(JNIEnv*, jclass, jlong handle) {
    delete trackerOf(handle);
}
