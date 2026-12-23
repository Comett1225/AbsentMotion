#include "faces/nanotrack.h"

#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <iterator>
#include <vector>

namespace {

constexpr int kWidth = 384;
constexpr int kHeight = 216;
constexpr int kFrames = 48;

struct Spot {
    float x, y, size;
    bool mirrored;
};

Spot Where(int k) {
    const float t = float(k) / (kFrames - 1);
    return {60 + 260 * t + 25 * std::sin(t * 9), 108 + 50 * std::sin(t * 6.5f), 34 * (1 + 0.7f * t), k >= kFrames / 2};
}

void Ellipse(std::vector<std::uint8_t>& rgb, float cx, float cy, float rx, float ry, std::uint8_t r, std::uint8_t g, std::uint8_t b) {
    for (int y = std::max(0, int(cy - ry)); y <= std::min(kHeight - 1, int(cy + ry) + 1); y++) {
        for (int x = std::max(0, int(cx - rx)); x <= std::min(kWidth - 1, int(cx + rx) + 1); x++) {
            const float dx = (x + 0.5f - cx) / rx, dy = (y + 0.5f - cy) / ry;
            if (dx * dx + dy * dy > 1) continue;
            std::uint8_t* p = &rgb[(std::size_t(y) * kWidth + x) * 3];
            p[0] = r;
            p[1] = g;
            p[2] = b;
        }
    }
}

std::vector<std::uint8_t> Frame(int k) {
    std::vector<std::uint8_t> rgb(std::size_t(kWidth) * kHeight * 3);
    for (int y = 0; y < kHeight; y++) {
        for (int x = 0; x < kWidth; x++) {
            std::uint8_t* p = &rgb[(std::size_t(y) * kWidth + x) * 3];
            const bool ground = y > 150;
            p[0] = ground ? 90 : 120;
            p[1] = ground ? 170 : 190;
            p[2] = ground ? 90 : 235;
        }
    }
    Ellipse(rgb, 300, 60, 40, 16, 250, 250, 250);
    Ellipse(rgb, 90, 170, 22, 22, 230, 120, 40);
    const Spot s = Where(k);
    const float u = s.size, side = s.mirrored ? -1.0f : 1.0f;
    Ellipse(rgb, s.x, s.y + u * 0.45f, u * 0.55f, u * 0.6f, 240, 130, 40);
    Ellipse(rgb, s.x, s.y - u * 0.35f, u * 0.5f, u * 0.45f, 250, 210, 170);
    Ellipse(rgb, s.x - u * 0.35f, s.y - u * 0.8f, u * 0.14f, u * 0.25f, 240, 130, 40);
    Ellipse(rgb, s.x + u * 0.35f, s.y - u * 0.8f, u * 0.14f, u * 0.25f, 240, 130, 40);
    Ellipse(rgb, s.x + side * u * 0.18f, s.y - u * 0.38f, u * 0.09f, u * 0.12f, 20, 20, 30);
    Ellipse(rgb, s.x + side * u * 0.38f, s.y - u * 0.38f, u * 0.07f, u * 0.1f, 20, 20, 30);
    return rgb;
}

std::vector<std::uint8_t> Load(const char* path) {
    std::ifstream file(path, std::ios::binary);
    return {std::istreambuf_iterator<char>(file), {}};
}

}

int main(int argc, char** argv) {
    const char* backbone = argc > 1 ? argv[1] : "shared/assets/tracking/nanotrack_backbone_sim.onnx";
    const char* head = argc > 2 ? argv[2] : "shared/assets/tracking/nanotrack_head_sim.onnx";
    const std::vector<std::uint8_t> b = Load(backbone), h = Load(head);
    faces::ObjectTracker tracker(b.data(), b.size(), h.data(), h.size());
    const Spot first = Where(0);
    tracker.start(Frame(0).data(), kWidth, kHeight, {first.x, first.y + first.size * 0.05f, first.size * 1.1f, first.size * 1.9f, 1});
    float worst = 0;
    double ms = 0;
    for (int k = 1; k < kFrames; k++) {
        const std::vector<std::uint8_t> rgb = Frame(k);
        const auto began = std::chrono::steady_clock::now();
        const faces::Box box = tracker.track(rgb.data(), kWidth, kHeight, 0.9f);
        ms += std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - began).count();
        const Spot s = Where(k);
        const float off = std::hypot(box.x - s.x, box.y - (s.y + s.size * 0.05f)) / s.size;
        worst = std::max(worst, off);
        if (off > 0.35f || box.score < 0.9f) {
            std::printf("frame %d: box %.1f,%.1f score %.2f, object at %.1f,%.1f size %.1f\n", k, box.x, box.y, box.score, s.x, s.y, s.size);
            return 1;
        }
        if (k == kFrames - 1 && (box.height < s.size * 1.4f || box.height > s.size * 2.6f)) {
            std::printf("box height %.1f does not follow the object size %.1f\n", box.height, s.size);
            return 1;
        }
    }
    std::printf("object tracker: %d frames, worst centre error %.2f of the object size, %.1f ms a frame\n", kFrames, worst, ms / (kFrames - 1));
    return 0;
}
