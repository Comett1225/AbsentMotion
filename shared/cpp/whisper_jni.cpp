#include <jni.h>

#include <algorithm>
#include <atomic>
#include <exception>
#include <new>
#include <string>
#include <thread>
#include <vector>

#include "whisper.h"

namespace {

struct Job {
    whisper_context *ctx;
    std::atomic<bool> cancel{false};
};

struct Listener {
    JNIEnv *env;
    jobject target;
    jmethodID accept;
    Job *job;
};

Job *job(jlong handle) { return reinterpret_cast<Job *>(handle); }

}

extern "C" JNIEXPORT jlong JNICALL
Java_app_absentmotion_ai_Whisper_nativeOpen(JNIEnv *env, jobject, jstring path, jint heads) {
    const char *chars = path ? env->GetStringUTFChars(path, nullptr) : nullptr;
    if (!chars) return 0;
    whisper_context_params params = whisper_context_default_params();
    params.flash_attn = false;
    params.dtw_token_timestamps = true;
    params.dtw_aheads_preset = heads == 3 ? WHISPER_AHEADS_TINY : heads == 2 ? WHISPER_AHEADS_LARGE_V3_TURBO : heads == 1 ? WHISPER_AHEADS_SMALL : WHISPER_AHEADS_BASE;
#ifdef __APPLE__
    params.use_gpu = true;
#else
    params.use_gpu = false;
#endif
    whisper_context *ctx = nullptr;
    try {
        ctx = whisper_init_from_file_with_params(chars, params);
    } catch (const std::exception &) {
        ctx = nullptr;
    }
    env->ReleaseStringUTFChars(path, chars);
    Job *j = ctx ? new (std::nothrow) Job{ctx} : nullptr;
    if (!j && ctx) whisper_free(ctx);
    return reinterpret_cast<jlong>(j);
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_Whisper_nativeCancel(JNIEnv *, jobject, jlong handle) {
    if (Job *j = job(handle)) j->cancel = true;
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_Whisper_nativeClose(JNIEnv *, jobject, jlong handle) {
    Job *j = job(handle);
    if (!j) return;
    whisper_free(j->ctx);
    delete j;
}

static jbyteArray runWhisper(JNIEnv *env, jlong handle, jfloatArray pcm, const char *lang, jobject listener) {
    Job *j = job(handle);
    if (!j || !pcm || !listener) return nullptr;
    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = std::clamp(static_cast<int>(std::thread::hardware_concurrency()), 1, 8);
    p.language = (lang && lang[0]) ? lang : "auto";
    p.print_progress = false;
    p.print_realtime = false;
    p.print_timestamps = false;
    p.token_timestamps = true;
    p.max_len = 1;
    p.split_on_word = true;
    p.suppress_nst = true;
    p.n_max_text_ctx = 0;
    jmethodID accept = env->GetMethodID(env->GetObjectClass(listener), "accept", "(I)V");
    if (!accept || !pcm) return nullptr;
    Listener progress{env, listener, accept, j};
    p.progress_callback = [](whisper_context *, whisper_state *, int percent, void *data) {
        auto *l = static_cast<Listener *>(data);
        if (l->env->ExceptionCheck()) return;
        l->env->CallVoidMethod(l->target, l->accept, percent);
        if (l->env->ExceptionCheck()) l->job->cancel = true;
    };
    p.progress_callback_user_data = &progress;
    p.abort_callback = [](void *data) { return static_cast<Job *>(data)->cancel.load(); };
    p.abort_callback_user_data = j;

    std::string out;
    try {
        std::vector<float> samples(env->GetArrayLength(pcm));
        env->GetFloatArrayRegion(pcm, 0, static_cast<jsize>(samples.size()), samples.data());
        if (whisper_full(j->ctx, p, samples.data(), static_cast<int>(samples.size())) != 0 || j->cancel) return nullptr;
        const whisper_token eot = whisper_token_eot(j->ctx);
        for (int i = 0, n = whisper_full_n_segments(j->ctx); i < n; i++) {
            int64_t dtw = -1;
            for (int k = 0, m = whisper_full_n_tokens(j->ctx, i); k < m; k++) {
                const whisper_token_data token = whisper_full_get_token_data(j->ctx, i, k);
                if (token.id < eot && token.t_dtw >= 0) { dtw = token.t_dtw * 10; break; }
            }
            out += std::to_string(whisper_full_get_segment_t0(j->ctx, i) * 10) + '\t' +
                   std::to_string(whisper_full_get_segment_t1(j->ctx, i) * 10) + '\t' +
                   std::to_string(dtw) + '\t' +
                   whisper_full_get_segment_text(j->ctx, i) + '\n';
        }
    } catch (const std::exception &) {
        return nullptr;
    }
    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    if (!result) {
        env->ExceptionClear();
        return nullptr;
    }
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte *>(out.data()));
    return result;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_absentmotion_ai_Whisper_nativeRun(JNIEnv *env, jobject, jlong handle, jfloatArray pcm, jboolean english,
                                              jobject listener) {
    return runWhisper(env, handle, pcm, english ? "en" : "auto", listener);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_absentmotion_ai_Whisper_nativeRunLanguage(JNIEnv *env, jobject, jlong handle, jfloatArray pcm, jstring language,
                                                      jobject listener) {
    const char *chars = language ? env->GetStringUTFChars(language, nullptr) : nullptr;
    jbyteArray result = runWhisper(env, handle, pcm, chars ? chars : "auto", listener);
    if (chars) env->ReleaseStringUTFChars(language, chars);
    return result;
}
