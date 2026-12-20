#pragma once

#include "include/core/SkColor.h"
#include "include/core/SkImage.h"
#include "include/core/SkM44.h"
#include "include/core/SkRect.h"

#include <array>
#include <cstdint>
#include <vector>

class SkCanvas;

namespace am::gpu3d {

struct Camera {
    SkM44 eye = SkM44();
    float focal = 1.0f;
    float orthoDepth = 1.0f;
    int width = 0, height = 0;
    bool orthographic = false;
};

struct Light {
    int type = 0;
    SkV3 position{0, 0, 0};
    SkV3 direction{0, 0, -1};
    SkV3 color{1, 1, 1};
    float intensity = 1.0f;
    float falloff = 0.0f;
};

struct Plane {
    SkV3 corners[4];
    float opacity = 1.0f;
    float centerDepth = 0.0f;
    int blend = 0;
    int texW = 0, texH = 0;
    uint64_t cacheKey = 0;
    sk_sp<SkImage> glImage;
    std::vector<uint8_t> pixels;
};

struct MeshVertex {
    float x = 0, y = 0, z = 0;
    float nx = 0, ny = 0, nz = 1;
    float u = 0, v = 0;
    float r = 1, g = 1, b = 1, a = 1;
};

struct MeshBatch {
    sk_sp<SkImage> texture;
    std::vector<MeshVertex> vertices;
    float opacity = 1.0f;
    float centerDepth = 0.0f;
    int blend = 0;
    bool twoSided = false;
    bool mirrorWinding = false;
    bool useSceneLights = false;
    SkV3 defaultLightDir{0, 0, -1};
    float defaultAmbient = 0.35f;
    float defaultIntensity = 1.0f;
};

struct Particle {
    float sx = 0, sy = 0, ez = 0;
    float radiusX = 0, radiusY = 0;
    float angle = 0;
    SkColor color = 0;
};

struct ParticleBatch {
    sk_sp<SkImage> sprite;
    std::vector<Particle> particles;
    float scaleMul = 1.0f;
    float alphaMul = 1.0f;
    bool addMode = true;
};

struct Pass {
    Camera camera;
    std::array<Light, 4> lights;
    int lightCount = 0;
    std::vector<Plane> planes;
    std::vector<MeshBatch> meshes;
    std::vector<ParticleBatch> particles;
};

bool IsEnabled();
void SetEnabled(bool on);
bool Available(SkCanvas* canvas);
bool WantsDirectGl(SkCanvas* canvas);
uint64_t SceneVersion();
void InvalidateCache();
void Trim();
bool HasCachedPlane(SkCanvas* canvas, uint64_t key);
bool Render(SkCanvas* canvas, const Pass& pass);

}
