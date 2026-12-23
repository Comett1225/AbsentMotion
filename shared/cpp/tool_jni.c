#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "tool_core.h"

#define MAX_FILES 16

typedef struct {
    JNIEnv* env;
    jobject host;
    jmethodID call;
    jmethodID file;
    jmethodID print;
    jfieldID stop;
    char* names[MAX_FILES];
    uint8_t* files[MAX_FILES];
    size_t lengths[MAX_FILES];
    int file_count;
} Bridge;

static char* bridge_call(void* opaque, int index, const char* json, size_t length, size_t* answer_length) {
    Bridge* b = opaque;
    JNIEnv* env = b->env;
    jbyteArray in = (*env)->NewByteArray(env, (jsize)length);
    if (!in) {
        (*env)->ExceptionClear(env);
        return NULL;
    }
    (*env)->SetByteArrayRegion(env, in, 0, (jsize)length, (const jbyte*)json);
    jbyteArray out = (jbyteArray)(*env)->CallObjectMethod(env, b->host, b->call, (jint)index, in);
    (*env)->DeleteLocalRef(env, in);
    if ((*env)->ExceptionCheck(env) || !out) {
        (*env)->ExceptionClear(env);
        return NULL;
    }
    jsize size = (*env)->GetArrayLength(env, out);
    char* answer = size > 0 ? malloc((size_t)size + 1) : NULL;
    if (answer) {
        (*env)->GetByteArrayRegion(env, out, 0, size, (jbyte*)answer);
        answer[size] = 0;
        *answer_length = (size_t)size;
    }
    (*env)->DeleteLocalRef(env, out);
    return answer;
}

static int bridge_stopped(void* opaque) {
    Bridge* b = opaque;
    return (*b->env)->GetBooleanField(b->env, b->host, b->stop) == JNI_TRUE;
}

static int bridge_file(void* opaque, const char* name, const uint8_t** data, size_t* length) {
    Bridge* b = opaque;
    JNIEnv* env = b->env;
    for (int i = 0; i < b->file_count; i++) {
        if (strcmp(b->names[i], name) == 0) {
            *data = b->files[i];
            *length = b->lengths[i];
            return 0;
        }
    }
    if (b->file_count >= MAX_FILES) return -1;
    jstring text = (*env)->NewStringUTF(env, name);
    if (!text) {
        (*env)->ExceptionClear(env);
        return -1;
    }
    jbyteArray out = (jbyteArray)(*env)->CallObjectMethod(env, b->host, b->file, text);
    (*env)->DeleteLocalRef(env, text);
    if ((*env)->ExceptionCheck(env) || !out) {
        (*env)->ExceptionClear(env);
        return -1;
    }
    jsize size = (*env)->GetArrayLength(env, out);
    uint8_t* copy = malloc(size > 0 ? (size_t)size : 1);
    char* label = strdup(name);
    if (!copy || !label) {
        free(copy);
        free(label);
        (*env)->DeleteLocalRef(env, out);
        return -1;
    }
    (*env)->GetByteArrayRegion(env, out, 0, size, (jbyte*)copy);
    (*env)->DeleteLocalRef(env, out);
    b->names[b->file_count] = label;
    b->lengths[b->file_count] = (size_t)size;
    b->files[b->file_count++] = copy;
    *data = copy;
    *length = (size_t)size;
    return 0;
}

static void bridge_print(void* opaque, const char* text, size_t length) {
    Bridge* b = opaque;
    JNIEnv* env = b->env;
    jbyteArray in = (*env)->NewByteArray(env, (jsize)length);
    if (!in) {
        (*env)->ExceptionClear(env);
        return;
    }
    (*env)->SetByteArrayRegion(env, in, 0, (jsize)length, (const jbyte*)text);
    (*env)->CallVoidMethod(env, b->host, b->print, in);
    (*env)->DeleteLocalRef(env, in);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static jbyteArray bytes_of(JNIEnv* env, const char* text, size_t length) {
    jbyteArray out = (*env)->NewByteArray(env, (jsize)length);
    if (!out) return NULL;
    if (length) (*env)->SetByteArrayRegion(env, out, 0, (jsize)length, (const jbyte*)text);
    return out;
}

static char* copy_bytes(JNIEnv* env, jbyteArray array, size_t* length) {
    jsize size = (*env)->GetArrayLength(env, array);
    char* copy = malloc((size_t)size + 1);
    if (!copy) return NULL;
    (*env)->GetByteArrayRegion(env, array, 0, size, (jbyte*)copy);
    copy[size] = 0;
    *length = (size_t)size;
    return copy;
}

JNIEXPORT jbyteArray JNICALL Java_app_absentmotion_tools_custom_ToolJs_nativeRun(
    JNIEnv* env, jclass cls, jbyteArray source, jstring function, jbyteArray args, jobjectArray calls, jobject host, jlongArray limits) {
    (void)cls;
    Bridge b;
    memset(&b, 0, sizeof b);
    b.env = env;
    b.host = host;
    jclass hostClass = (*env)->GetObjectClass(env, host);
    b.call = (*env)->GetMethodID(env, hostClass, "call", "(I[B)[B");
    if (b.call) b.file = (*env)->GetMethodID(env, hostClass, "file", "(Ljava/lang/String;)[B");
    if (b.file) b.print = (*env)->GetMethodID(env, hostClass, "print", "([B)V");
    if (b.print) b.stop = (*env)->GetFieldID(env, hostClass, "stop", "Z");
    if (!b.call || !b.file || !b.print || !b.stop) {
        (*env)->ExceptionClear(env);
        return bytes_of(env, "Ethe app could not start the tool", 33);
    }
    if ((*env)->GetArrayLength(env, limits) != TOOL_LIMIT_COUNT) return bytes_of(env, "Ebad limits", 11);
    jlong limit[TOOL_LIMIT_COUNT];
    int64_t values[TOOL_LIMIT_COUNT];
    (*env)->GetLongArrayRegion(env, limits, 0, TOOL_LIMIT_COUNT, limit);
    for (int i = 0; i < TOOL_LIMIT_COUNT; i++) values[i] = (int64_t)limit[i];
    int count = (*env)->GetArrayLength(env, calls);
    if (count > 64) return bytes_of(env, "Etoo many calls", 15);
    char* names[64];
    int got = 0;
    for (; got < count; got++) {
        jstring name = (jstring)(*env)->GetObjectArrayElement(env, calls, got);
        const char* utf = name ? (*env)->GetStringUTFChars(env, name, NULL) : NULL;
        names[got] = utf ? strdup(utf) : NULL;
        if (utf) (*env)->ReleaseStringUTFChars(env, name, utf);
        if (name) (*env)->DeleteLocalRef(env, name);
        if (!names[got]) break;
    }
    const char* fn = (*env)->GetStringUTFChars(env, function, NULL);
    size_t sourceLength = 0, argsLength = 0;
    char* code = copy_bytes(env, source, &sourceLength);
    char* data = copy_bytes(env, args, &argsLength);
    jbyteArray out = NULL;
    if (got == count && fn && code && data) {
        ToolHost tool_host = { &b, bridge_call, bridge_stopped, bridge_file, bridge_print };
        ToolRequest request = { code, sourceLength, fn, data, argsLength, (const char* const*)names, count, values, &tool_host };
        size_t length = 0;
        char* answer = tool_run(&request, &length);
        out = answer ? bytes_of(env, answer, length) : bytes_of(env, "Eout of memory", 14);
        free(answer);
    } else {
        (*env)->ExceptionClear(env);
        out = bytes_of(env, "Eout of memory", 14);
    }
    if (fn) (*env)->ReleaseStringUTFChars(env, function, fn);
    free(code);
    free(data);
    for (int i = 0; i < got; i++) free(names[i]);
    for (int i = 0; i < b.file_count; i++) {
        free(b.files[i]);
        free(b.names[i]);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    return out;
}
