#include <jni.h>
#include <compression.h>
#include <mach/mach.h>
#include <os/proc.h>

#include <algorithm>
#include <string>

static AmJniEnv Env;
static thread_local std::string Pending;
static thread_local bool Thrown = false;

extern "C" void am_jni_throw(const char* type, const char* message) {
    if (Thrown) return;
    Thrown = true;
    Pending = std::string(type ? type : "java/lang/RuntimeException") + '\t' + (message ? message : "");
}

extern "C" int am_jni_pending(void) { return Thrown; }

extern "C" AmJni* am_jni_exception(void) {
    if (!Thrown) return nullptr;
    Thrown = false;
    return Env.NewStringUTF(Pending.c_str());
}

extern "C" JNIEnv* am_jni_env(void) { return &Env; }

extern "C" AmJni* am_jni_new(int32_t length, int32_t elementSize) {
    auto* r = (AmJni*)std::calloc(1, sizeof(AmJni));
    if (!r) return nullptr;
    r->length = length < 0 ? 0 : length;
    r->data = std::calloc((size_t)r->length + 1, (size_t)(elementSize < 1 ? 1 : elementSize));
    if (!r->data) {
        std::free(r);
        return nullptr;
    }
    r->owned = 1;
    return r;
}

extern "C" void am_jni_free(AmJni* value) {
    if (!value) return;
    if (value->owned) std::free(value->data);
    std::free(value);
}

extern "C" uint8_t* am_jni_brotli(const uint8_t* input, size_t size, size_t* outSize) {
    size_t limit = *outSize ? *outSize : ((size_t)256 << 20);
    compression_stream stream;
    if (compression_stream_init(&stream, COMPRESSION_STREAM_DECODE, COMPRESSION_BROTLI) != COMPRESSION_STATUS_OK) return nullptr;
    size_t capacity = std::min(size * 4 + 4096, limit + 65536), used = 0;
    auto* out = (uint8_t*)std::malloc(capacity);
    stream.src_ptr = input;
    stream.src_size = size;
    compression_status status = COMPRESSION_STATUS_OK;
    while (out && status == COMPRESSION_STATUS_OK) {
        if (capacity - used < 65536) {
            if (used > limit) break;
            auto* grown = (uint8_t*)std::realloc(out, capacity = std::min(capacity * 2, limit + 131072));
            if (!grown) break;
            out = grown;
        }
        stream.dst_ptr = out + used;
        stream.dst_size = capacity - used;
        status = compression_stream_process(&stream, COMPRESSION_STREAM_FINALIZE);
        used = capacity - stream.dst_size;
    }
    compression_stream_destroy(&stream);
    if (status != COMPRESSION_STATUS_END || used > limit) { std::free(out); return nullptr; }
    *outSize = used;
    return out;
}

extern "C" int64_t am_jni_mem_used(void) {
    task_vm_info_data_t info;
    mach_msg_type_number_t count = TASK_VM_INFO_COUNT;
    if (task_info(mach_task_self(), TASK_VM_INFO, reinterpret_cast<task_info_t>(&info), &count) != KERN_SUCCESS) return 0;
    return static_cast<int64_t>(info.phys_footprint);
}

extern "C" int64_t am_jni_mem_avail(void) {
    return static_cast<int64_t>(os_proc_available_memory());
}
