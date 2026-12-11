#include "gpu.h"
#include "include/gpu/ganesh/GrDirectContext.h"
#include "include/gpu/ganesh/GrContextOptions.h"
#include "include/gpu/ganesh/mtl/GrMtlBackendContext.h"
#include "include/gpu/ganesh/mtl/GrMtlDirectContext.h"
#import <Metal/Metal.h>
#import <Foundation/Foundation.h>
#include <TargetConditionals.h>

struct MetalGpu : DesktopGpu {
    sk_sp<GrDirectContext> gpu;
    GrDirectContext* context() override { return gpu.get(); }
};

static id<MTLDevice> MemDevice;
size_t AmMetalAllocated() { return MemDevice ? (size_t)MemDevice.currentAllocatedSize : 0; }
std::unique_ptr<DesktopGpu> CreateDesktopGpu() {
    id<MTLDevice> device = MTLCreateSystemDefaultDevice();
    id<MTLCommandQueue> queue = [device newCommandQueue];
    if (!device || !queue) return nullptr;
    MemDevice = device;
    GrMtlBackendContext backend;
    backend.fDevice.retain((__bridge GrMTLHandle)device);
    backend.fQueue.retain((__bridge GrMTLHandle)queue);
    auto result = std::make_unique<MetalGpu>();
    result->name = device.name ? device.name.UTF8String : "";
    GrContextOptions options;
    options.fRuntimeProgramCacheSize = 16;
    result->gpu = GrDirectContexts::MakeMetal(backend, options);
#if TARGET_OS_IPHONE
    const uint64_t ram = [NSProcessInfo processInfo].physicalMemory;
    if (ram <= (4ULL << 30)) {
        result->budget = 384ULL << 20;
    } else if (ram <= (6ULL << 30)) {
        result->budget = 640ULL << 20;
    } else {
        result->budget = 2048ULL << 20;
    }
#endif
    return result;
}
