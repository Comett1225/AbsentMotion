#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef int32_t jint;
typedef int64_t jlong;
typedef uint8_t jboolean;
typedef int8_t jbyte;
typedef uint16_t jchar;
typedef int16_t jshort;
typedef float jfloat;
typedef double jdouble;
typedef jint jsize;

typedef struct AmJni {
    int32_t length;
    int32_t utf8;
    void* data;
    int32_t owned;
    uint8_t (*step)(void* context, double done);
    void* context;
} AmJni;

typedef AmJni* jobject;
typedef jobject jclass;
typedef jobject jstring;
typedef jobject jarray;
typedef jobject jthrowable;
typedef jobject jobjectArray;
typedef jobject jbooleanArray;
typedef jobject jbyteArray;
typedef jobject jcharArray;
typedef jobject jshortArray;
typedef jobject jintArray;
typedef jobject jlongArray;
typedef jobject jfloatArray;
typedef jobject jdoubleArray;
typedef void* jmethodID;
typedef void* jfieldID;

typedef struct AmJniEnv JNIEnv;
typedef struct AmJavaVM JavaVM;

#define JNI_TRUE 1
#define JNI_FALSE 0
#define JNI_OK 0
#define JNI_ABORT 2
#define JNI_VERSION_1_6 0x00010006
#define JNI_VERSION_1_8 0x00010008
#define JNIEXPORT __attribute__((visibility("default")))
#define JNICALL

JNIEXPORT JNIEnv* am_jni_env(void);
JNIEXPORT AmJni* am_jni_new(int32_t length, int32_t elementSize);
JNIEXPORT void am_jni_free(AmJni* value);
JNIEXPORT uint8_t* am_jni_brotli(const uint8_t* input, size_t size, size_t* outSize);
JNIEXPORT void am_jni_throw(const char* type, const char* message);
JNIEXPORT int am_jni_pending(void);
JNIEXPORT AmJni* am_jni_exception(void);
JNIEXPORT int64_t am_jni_mem_used(void);
JNIEXPORT int64_t am_jni_mem_avail(void);

#ifdef __cplusplus
}

#include <cstdarg>
#include <cstdlib>
#include <cstring>

struct AmJniEnv {
    jsize GetArrayLength(jarray a) { return a ? a->length : 0; }
    template <class T> void get(jarray a, jsize start, jsize n, T* out) { if (a && n > 0) std::memcpy(out, (const T*)a->data + start, (size_t)n * sizeof(T)); }
    template <class T> void set(jarray a, jsize start, jsize n, const T* in) { if (a && n > 0) std::memcpy((T*)a->data + start, in, (size_t)n * sizeof(T)); }
    void GetByteArrayRegion(jbyteArray a, jsize s, jsize n, jbyte* b) { get(a, s, n, b); }
    void GetIntArrayRegion(jintArray a, jsize s, jsize n, jint* b) { get(a, s, n, b); }
    void GetLongArrayRegion(jlongArray a, jsize s, jsize n, jlong* b) { get(a, s, n, b); }
    void GetFloatArrayRegion(jfloatArray a, jsize s, jsize n, jfloat* b) { get(a, s, n, b); }
    void GetDoubleArrayRegion(jdoubleArray a, jsize s, jsize n, jdouble* b) { get(a, s, n, b); }
    void GetShortArrayRegion(jshortArray a, jsize s, jsize n, jshort* b) { get(a, s, n, b); }
    void SetByteArrayRegion(jbyteArray a, jsize s, jsize n, const jbyte* b) { set(a, s, n, b); }
    void SetIntArrayRegion(jintArray a, jsize s, jsize n, const jint* b) { set(a, s, n, b); }
    void SetLongArrayRegion(jlongArray a, jsize s, jsize n, const jlong* b) { set(a, s, n, b); }
    void SetFloatArrayRegion(jfloatArray a, jsize s, jsize n, const jfloat* b) { set(a, s, n, b); }
    void SetDoubleArrayRegion(jdoubleArray a, jsize s, jsize n, const jdouble* b) { set(a, s, n, b); }
    void SetShortArrayRegion(jshortArray a, jsize s, jsize n, const jshort* b) { set(a, s, n, b); }
    jbyteArray NewByteArray(jsize n) { return am_jni_new(n, 1); }
    jshortArray NewShortArray(jsize n) { return am_jni_new(n, 2); }
    jintArray NewIntArray(jsize n) { return am_jni_new(n, 4); }
    jlongArray NewLongArray(jsize n) { return am_jni_new(n, 8); }
    jfloatArray NewFloatArray(jsize n) { return am_jni_new(n, 4); }
    jdoubleArray NewDoubleArray(jsize n) { return am_jni_new(n, 8); }
    jbyte* GetByteArrayElements(jbyteArray a, jboolean* copy) { if (copy) *copy = 0; return a ? (jbyte*)a->data : nullptr; }
    void ReleaseByteArrayElements(jbyteArray, jbyte*, jint) {}
    jint* GetIntArrayElements(jintArray a, jboolean* copy) { if (copy) *copy = 0; return a ? (jint*)a->data : nullptr; }
    void ReleaseIntArrayElements(jintArray, jint*, jint) {}
    jfloat* GetFloatArrayElements(jfloatArray a, jboolean* copy) { if (copy) *copy = 0; return a ? (jfloat*)a->data : nullptr; }
    void ReleaseFloatArrayElements(jfloatArray, jfloat*, jint) {}
    jshort* GetShortArrayElements(jshortArray a, jboolean* copy) { if (copy) *copy = 0; return a ? (jshort*)a->data : nullptr; }
    void ReleaseShortArrayElements(jshortArray, jshort*, jint) {}
    void* GetPrimitiveArrayCritical(jarray a, jboolean* copy) { if (copy) *copy = 0; return a ? a->data : nullptr; }
    void ReleasePrimitiveArrayCritical(jarray, void*, jint) {}
    jstring NewStringUTF(const char* s) {
        if (!s) return nullptr;
        const size_t n = std::strlen(s);
        AmJni* r = am_jni_new((int32_t)n + 1, 1);
        if (!r) return nullptr;
        std::memcpy(r->data, s, n + 1);
        r->length = (int32_t)n;
        r->utf8 = 1;
        return r;
    }
    jstring NewString(const jchar* s, jsize n) {
        AmJni* r = am_jni_new(n, 2);
        if (!r) return nullptr;
        if (n > 0) std::memcpy(r->data, s, (size_t)n * 2);
        return r;
    }
    jsize GetStringLength(jstring s) { return s ? s->length : 0; }
    const jchar* GetStringChars(jstring s, jboolean* copy) { if (copy) *copy = 0; return s ? (const jchar*)s->data : nullptr; }
    void ReleaseStringChars(jstring, const jchar*) {}
    const char* GetStringUTFChars(jstring s, jboolean* copy) {
        if (copy) *copy = s && !s->utf8;
        if (!s || s->utf8) return s ? (const char*)s->data : nullptr;
        auto* out = (char*)std::malloc((size_t)s->length * 3 + 1);
        if (!out) return nullptr;
        const auto* in = (const jchar*)s->data;
        size_t n = 0;
        for (jsize i = 0; i < s->length; i++) {
            uint32_t c = in[i];
            if (c >= 0xD800 && c < 0xDC00 && i + 1 < s->length && in[i + 1] >= 0xDC00 && in[i + 1] < 0xE000) c = 0x10000 + ((c - 0xD800) << 10) + (in[++i] - 0xDC00);
            if (c < 0x80) out[n++] = (char)c;
            else if (c < 0x800) { out[n++] = (char)(0xC0 | c >> 6); out[n++] = (char)(0x80 | (c & 63)); }
            else if (c < 0x10000) { out[n++] = (char)(0xE0 | c >> 12); out[n++] = (char)(0x80 | (c >> 6 & 63)); out[n++] = (char)(0x80 | (c & 63)); }
            else { out[n++] = (char)(0xF0 | c >> 18); out[n++] = (char)(0x80 | (c >> 12 & 63)); out[n++] = (char)(0x80 | (c >> 6 & 63)); out[n++] = (char)(0x80 | (c & 63)); }
        }
        out[n] = 0;
        return out;
    }
    void ReleaseStringUTFChars(jstring s, const char* chars) { if (s && !s->utf8) std::free((void*)chars); }
    void* GetDirectBufferAddress(jobject b) { return b ? b->data : nullptr; }
    jlong GetDirectBufferCapacity(jobject b) { return b ? b->length : -1; }
    jobject GetObjectArrayElement(jobjectArray a, jsize i) { return a ? ((jobject*)a->data)[i] : nullptr; }
    jsize GetObjectArrayLength(jobjectArray a) { return GetArrayLength(a); }
    jclass GetObjectClass(jobject o) { return o; }
    jmethodID GetMethodID(jclass c, const char*, const char*) { return c && c->step ? (jmethodID)c->step : nullptr; }
    jboolean CallBooleanMethod(jobject o, jmethodID m, ...) {
        va_list args;
        va_start(args, m);
        const double done = va_arg(args, double);
        va_end(args);
        return o && o->step ? o->step(o->context, done) : 1;
    }
    void CallVoidMethod(jobject o, jmethodID m, ...) {
        va_list args;
        va_start(args, m);
        const jint value = va_arg(args, jint);
        va_end(args);
        if (o && o->step && !o->step(o->context, value)) am_jni_throw("java/lang/RuntimeException", "callback failed");
    }
    jclass FindClass(const char* name) { thread_local AmJni type; type = AmJni{}; type.data = (void*)name; return &type; }
    jint ThrowNew(jclass type, const char* message) { am_jni_throw(type ? (const char*)type->data : nullptr, message); return 0; }
    void DeleteLocalRef(jobject) {}
    jboolean ExceptionCheck() { return am_jni_pending() ? 1 : 0; }
    void ExceptionClear() { am_jni_free(am_jni_exception()); }
};

#endif
