#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <vector>
#import <CoreGraphics/CoreGraphics.h>
#import <CoreVideo/CoreVideo.h>
#import <Foundation/Foundation.h>
#import <Vision/Vision.h>

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_absentmotion_pc_engine_DesktopNative_subjectLabels(JNIEnv *env, jobject, jintArray pixels, jint width, jint height) {
    if (!pixels || width < 1 || height < 1 || int64_t(width) * height > env->GetArrayLength(pixels)) return nullptr;
    if (@available(macOS 14.0, *)) {
        std::vector<jint> argb(static_cast<size_t>(width) * height);
        env->GetIntArrayRegion(pixels, 0, static_cast<jsize>(argb.size()), argb.data());
        if (env->ExceptionCheck()) return nullptr;
        CGColorSpaceRef color = CGColorSpaceCreateDeviceRGB();
        if (!color) return nullptr;
        CGContextRef context = CGBitmapContextCreate(argb.data(), width, height, 8, static_cast<size_t>(width) * 4, color,
            kCGBitmapByteOrder32Little | kCGImageAlphaNoneSkipFirst);
        CGColorSpaceRelease(color);
        if (!context) return nullptr;
        CGImageRef image = CGBitmapContextCreateImage(context);
        CGContextRelease(context);
        if (!image) return nullptr;
        std::vector<jbyte> labels(static_cast<size_t>(width) * height, 0);
        bool ok = false;
        @autoreleasepool {
            VNGenerateForegroundInstanceMaskRequest *request = [[VNGenerateForegroundInstanceMaskRequest alloc] init];
            VNImageRequestHandler *handler = [[VNImageRequestHandler alloc] initWithCGImage:image options:@{}];
            NSError *error = nil;
            if ([handler performRequests:@[request] error:&error]) {
                ok = true;
                VNInstanceMaskObservation *found = request.results.firstObject;
                CVPixelBufferRef mask = found ? found.instanceMask : nullptr;
                if (mask && CVPixelBufferLockBaseAddress(mask, kCVPixelBufferLock_ReadOnly) == kCVReturnSuccess) {
                    const size_t mw = CVPixelBufferGetWidth(mask), mh = CVPixelBufferGetHeight(mask), row = CVPixelBufferGetBytesPerRow(mask);
                    const auto *base = static_cast<const uint8_t *>(CVPixelBufferGetBaseAddress(mask));
                    if (base && mw > 0 && mh > 0) {
                        for (jint y = 0; y < height; y++) {
                            const uint8_t *line = base + std::min(mh - 1, static_cast<size_t>(y) * mh / height) * row;
                            for (jint x = 0; x < width; x++) labels[static_cast<size_t>(y) * width + x] = static_cast<jbyte>(line[std::min(mw - 1, static_cast<size_t>(x) * mw / width)]);
                        }
                    }
                    CVPixelBufferUnlockBaseAddress(mask, kCVPixelBufferLock_ReadOnly);
                }
            }
        }
        CGImageRelease(image);
        if (!ok) return nullptr;
        jbyteArray out = env->NewByteArray(static_cast<jsize>(labels.size()));
        if (out) env->SetByteArrayRegion(out, 0, static_cast<jsize>(labels.size()), labels.data());
        return out;
    }
    return nullptr;
}
