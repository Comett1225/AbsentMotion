#include <jni.h>
#include <cstdint>
#include <vector>
#include "dpdfnet/dpdfnet.h"

extern "C" JNIEXPORT jlong JNICALL
Java_app_absentmotion_ai_NoiseReduction_nativeOpenDpdfnet(JNIEnv* env, jobject, jbyteArray param, jbyteArray weights) {
    const jsize paramSize = param ? env->GetArrayLength(param) : 0;
    const jsize weightSize = weights ? env->GetArrayLength(weights) : 0;
    if (paramSize <= 0 || weightSize <= 0) return 0;
    std::vector<char> text(paramSize);
    std::vector<std::uint8_t> bytes(weightSize);
    env->GetByteArrayRegion(param, 0, paramSize, reinterpret_cast<jbyte*>(text.data()));
    env->GetByteArrayRegion(weights, 0, weightSize, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return 0;
    return reinterpret_cast<intptr_t>(dpdfnet::Denoiser::Load(text.data(), text.size(), std::move(bytes), 1).release());
}

extern "C" JNIEXPORT jlong JNICALL
Java_app_absentmotion_ai_NoiseReduction_nativeForkDpdfnet(JNIEnv*, jobject, jlong handle) {
    if (!handle) return 0;
    return reinterpret_cast<intptr_t>(reinterpret_cast<dpdfnet::Denoiser*>(static_cast<intptr_t>(handle))->Fork().release());
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_app_absentmotion_ai_NoiseReduction_nativeDpdfnetProcess(JNIEnv* env, jobject, jlong handle, jfloatArray pcm) {
    if (!handle || !pcm || env->GetArrayLength(pcm) != dpdfnet::kHop) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"), "The noise model needs 480 mono samples");
        return nullptr;
    }
    float input[dpdfnet::kHop], output[dpdfnet::kHop];
    env->GetFloatArrayRegion(pcm, 0, dpdfnet::kHop, input);
    if (env->ExceptionCheck()) return nullptr;
    reinterpret_cast<dpdfnet::Denoiser*>(static_cast<intptr_t>(handle))->Process(input, output);
    auto result = env->NewFloatArray(dpdfnet::kHop);
    if (result) env->SetFloatArrayRegion(result, 0, dpdfnet::kHop, output);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_app_absentmotion_ai_NoiseReduction_nativeCloseDpdfnet(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<dpdfnet::Denoiser*>(static_cast<intptr_t>(handle));
}
