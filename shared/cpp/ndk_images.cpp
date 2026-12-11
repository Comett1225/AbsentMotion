#include <android/hardware_buffer_jni.h>
#include <android/native_window_jni.h>
#include <jni.h>
#include <media/NdkImageReader.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <memory>
#include <mutex>
#include <unordered_map>

namespace {

struct Frames {
    AImageReader* reader = nullptr;
    std::mutex lock;
    std::condition_variable ready;
    std::deque<AImage*> images;
    bool closed = false;
    std::atomic<int> inFlight{0};
};

std::mutex g_liveLock;
std::unordered_map<void*, std::shared_ptr<Frames>> g_live;

void Arrived(void* context, AImageReader* reader) {
    std::shared_ptr<Frames> frames;
    {
        std::lock_guard<std::mutex> liveGuard(g_liveLock);
        auto it = g_live.find(context);
        if (it == g_live.end()) return;
        frames = it->second;
        frames->inFlight.fetch_add(1, std::memory_order_acq_rel);
    }
    std::lock_guard<std::mutex> guard(frames->lock);
    if (!frames->closed) {
        while (true) {
            AImage* image = nullptr;
            if (AImageReader_acquireNextImage(reader, &image) != AMEDIA_OK || !image) break;
            if (frames->closed) AImage_delete(image);
            else frames->images.push_back(image);
        }
    }
    frames->inFlight.fetch_sub(1, std::memory_order_acq_rel);
    frames->ready.notify_all();
}

struct Using {
    std::shared_ptr<Frames> frames;
    explicit Using(jlong handle) {
        std::lock_guard<std::mutex> liveGuard(g_liveLock);
        auto it = g_live.find(reinterpret_cast<void*>(handle));
        if (it == g_live.end()) return;
        frames = it->second;
        frames->inFlight.fetch_add(1, std::memory_order_acq_rel);
    }
    ~Using() {
        if (!frames) return;
        {
            std::lock_guard<std::mutex> guard(frames->lock);
            frames->inFlight.fetch_sub(1, std::memory_order_acq_rel);
        }
        frames->ready.notify_all();
    }
};

AImage* Image(jlong handle) { return reinterpret_cast<AImage*>(handle); }

void DeleteQueued(Frames* frames) {
    for (AImage* image : frames->images) AImage_delete(image);
    frames->images.clear();
}

}

extern "C" {

JNIEXPORT jlong JNICALL Java_app_absentmotion_media_NdkImages_open(JNIEnv*, jobject, jint width, jint height, jint count) {
    auto frames = std::make_shared<Frames>();
    if (AImageReader_newWithUsage(width, height, AIMAGE_FORMAT_PRIVATE, AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE, count, &frames->reader) != AMEDIA_OK) {
        return 0;
    }
    void* key = frames.get();
    {
        std::lock_guard<std::mutex> liveGuard(g_liveLock);
        g_live[key] = frames;
    }
    AImageReader_ImageListener listener{key, Arrived};
    AImageReader_setImageListener(frames->reader, &listener);
    return reinterpret_cast<jlong>(key);
}

JNIEXPORT jobject JNICALL Java_app_absentmotion_media_NdkImages_surface(JNIEnv* env, jobject, jlong handle) {
    Using live(handle);
    ANativeWindow* window = nullptr;
    if (!live.frames || AImageReader_getWindow(live.frames->reader, &window) != AMEDIA_OK || !window) return nullptr;
    return ANativeWindow_toSurface(env, window);
}

JNIEXPORT jlong JNICALL Java_app_absentmotion_media_NdkImages_poll(JNIEnv*, jobject, jlong handle, jlong timeoutMs) {
    Using live(handle);
    Frames* frames = live.frames.get();
    if (!frames) return 0;
    std::unique_lock<std::mutex> guard(frames->lock);
    frames->ready.wait_for(guard, std::chrono::milliseconds(timeoutMs), [&] { return !frames->images.empty() || frames->closed; });
    if (frames->closed || frames->images.empty()) return 0;
    AImage* image = frames->images.front();
    frames->images.pop_front();
    return reinterpret_cast<jlong>(image);
}

JNIEXPORT void JNICALL Java_app_absentmotion_media_NdkImages_drain(JNIEnv*, jobject, jlong handle) {
    Using live(handle);
    if (!live.frames) return;
    std::lock_guard<std::mutex> guard(live.frames->lock);
    DeleteQueued(live.frames.get());
}

JNIEXPORT void JNICALL Java_app_absentmotion_media_NdkImages_close(JNIEnv*, jobject, jlong handle) {
    std::shared_ptr<Frames> frames;
    {
        std::lock_guard<std::mutex> liveGuard(g_liveLock);
        auto it = g_live.find(reinterpret_cast<void*>(handle));
        if (it == g_live.end()) return;
        frames = std::move(it->second);
        g_live.erase(it);
    }
    {
        std::lock_guard<std::mutex> guard(frames->lock);
        frames->closed = true;
        frames->ready.notify_all();
    }
    AImageReader_setImageListener(frames->reader, nullptr);
    {
        std::unique_lock<std::mutex> guard(frames->lock);
        frames->ready.wait(guard, [&] { return frames->inFlight.load(std::memory_order_acquire) == 0; });
        DeleteQueued(frames.get());
    }
    AImageReader_delete(frames->reader);
}

JNIEXPORT jlong JNICALL Java_app_absentmotion_media_NdkImages_timestamp(JNIEnv*, jobject, jlong image) {
    int64_t ns = 0;
    AImage_getTimestamp(Image(image), &ns);
    return ns;
}

JNIEXPORT void JNICALL Java_app_absentmotion_media_NdkImages_crop(JNIEnv* env, jobject, jlong image, jintArray out) {
    AImageCropRect rect{};
    AImage_getCropRect(Image(image), &rect);
    const jint values[4] = {rect.left, rect.top, rect.right, rect.bottom};
    env->SetIntArrayRegion(out, 0, 4, values);
}

JNIEXPORT jobject JNICALL Java_app_absentmotion_media_NdkImages_buffer(JNIEnv* env, jobject, jlong image) {
    AHardwareBuffer* buffer = nullptr;
    if (AImage_getHardwareBuffer(Image(image), &buffer) != AMEDIA_OK || !buffer) return nullptr;
    return AHardwareBuffer_toHardwareBuffer(env, buffer);
}

JNIEXPORT void JNICALL Java_app_absentmotion_media_NdkImages_release(JNIEnv*, jobject, jlong image) {
    AImage_delete(Image(image));
}

}
