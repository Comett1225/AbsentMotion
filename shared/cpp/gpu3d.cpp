#include "gpu3d.h"

#include "include/core/SkCanvas.h"

#include <atomic>

#if defined(__ANDROID__)

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <android/log.h>

#include "include/core/SkBitmap.h"
#include "include/core/SkColorSpace.h"
#include "include/core/SkData.h"
#include "include/core/SkPaint.h"
#include "include/core/SkPixmap.h"
#include "include/core/SkSamplingOptions.h"
#include "include/gpu/ganesh/GrBackendSurface.h"
#include "include/gpu/ganesh/GrDirectContext.h"
#include "include/gpu/ganesh/SkImageGanesh.h"
#include "include/gpu/ganesh/SkSurfaceGanesh.h"
#include "include/gpu/ganesh/gl/GrGLBackendSurface.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <list>
#include <vector>

#define LOGI3D(...) __android_log_print(ANDROID_LOG_INFO, "AMGpu3D", __VA_ARGS__)
#define LOGE3D(...) __android_log_print(ANDROID_LOG_ERROR, "AMGpu3D", __VA_ARGS__)

#endif

namespace am::gpu3d {
namespace {

std::atomic<bool> gEnabled{true};
std::atomic<uint64_t> gSceneVersion{1};

#if defined(__ANDROID__)

const char* kPlaneVert =
    "#version 300 es\n"
    "layout(location=0) in vec3 aPos;\n"
    "layout(location=1) in vec2 aUv;\n"
    "uniform mat4 uProjView;\n"
    "out vec2 vUv;\n"
    "void main() {\n"
    "    vUv = aUv;\n"
    "    gl_Position = uProjView * vec4(aPos, 1.0);\n"
    "}\n";

const char* kPlaneFrag =
    "#version 300 es\n"
    "precision highp float;\n"
    "uniform sampler2D uTex;\n"
    "uniform float uOpacity;\n"
    "uniform int uAlphaMode;\n"
    "in vec2 vUv;\n"
    "out vec4 outColor;\n"
    "void main() {\n"
    "    vec4 c = texture(uTex, vUv) * uOpacity;\n"
    "    if (uAlphaMode == 0) {\n"
    "        if (c.a < 0.95) discard;\n"
    "    } else if (uAlphaMode == 1) {\n"
    "        if (c.a <= 0.002 || c.a >= 0.95) discard;\n"
    "    } else {\n"
    "        if (c.a <= 0.002) discard;\n"
    "    }\n"
    "    outColor = c;\n"
    "}\n";

const char* kParticleVert =
    "#version 300 es\n"
    "layout(location=0) in vec3 aPos;\n"
    "layout(location=1) in vec2 aUv;\n"
    "layout(location=2) in vec4 aColor;\n"
    "out vec2 vUv;\n"
    "out vec4 vColor;\n"
    "void main() {\n"
    "    vUv = aUv;\n"
    "    vColor = aColor;\n"
    "    gl_Position = vec4(aPos, 1.0);\n"
    "}\n";

const char* kParticleFrag =
    "#version 300 es\n"
    "precision highp float;\n"
    "uniform sampler2D uTex;\n"
    "in vec2 vUv;\n"
    "in vec4 vColor;\n"
    "out vec4 outColor;\n"
    "void main() {\n"
    "    vec4 t = texture(uTex, vUv);\n"
    "    vec4 c = vec4(t.rgb * vColor.rgb * vColor.a, t.a * vColor.a);\n"
    "    if (c.a <= 0.001 && (c.r + c.g + c.b) <= 0.001) discard;\n"
    "    outColor = c;\n"
    "}\n";

const char* kMeshVert =
    "#version 300 es\n"
    "layout(location=0) in vec3 aPos;\n"
    "layout(location=1) in vec3 aNormal;\n"
    "layout(location=2) in vec2 aUv;\n"
    "layout(location=3) in vec4 aColor;\n"
    "uniform mat4 uProjView;\n"
    "uniform mat3 uEyeRot;\n"
    "out vec3 vWorldPos;\n"
    "out vec3 vWorldNormal;\n"
    "out vec3 vEyeNormal;\n"
    "out vec2 vUv;\n"
    "out vec4 vColor;\n"
    "void main() {\n"
    "    vWorldPos = aPos;\n"
    "    vWorldNormal = aNormal;\n"
    "    vEyeNormal = uEyeRot * aNormal;\n"
    "    vUv = aUv;\n"
    "    vColor = aColor;\n"
    "    gl_Position = uProjView * vec4(aPos, 1.0);\n"
    "}\n";

const char* kMeshFrag =
    "#version 300 es\n"
    "precision highp float;\n"
    "uniform sampler2D uTex;\n"
    "uniform int uHasTex;\n"
    "uniform float uOpacity;\n"
    "uniform int uAlphaMode;\n"
    "uniform int uUseSceneLights;\n"
    "uniform vec3 uDefaultLightDir;\n"
    "uniform float uDefaultAmbient;\n"
    "uniform float uDefaultIntensity;\n"
    "uniform int uLightCount;\n"
    "uniform int uLightType[4];\n"
    "uniform vec3 uLightPos[4];\n"
    "uniform vec3 uLightDir[4];\n"
    "uniform vec3 uLightColor[4];\n"
    "uniform float uLightIntensity[4];\n"
    "uniform float uLightFalloff[4];\n"
    "in vec3 vWorldPos;\n"
    "in vec3 vWorldNormal;\n"
    "in vec3 vEyeNormal;\n"
    "in vec2 vUv;\n"
    "in vec4 vColor;\n"
    "out vec4 outColor;\n"
    "void main() {\n"
    "    vec4 base = vColor;\n"
    "    if (uHasTex != 0) {\n"
    "        vec4 t = texture(uTex, vUv);\n"
    "        vec3 tRgb = t.a > 0.001 ? t.rgb / t.a : vec3(0.0);\n"
    "        base.rgb *= tRgb;\n"
    "        base.a *= t.a;\n"
    "    }\n"
    "    float side = gl_FrontFacing ? 1.0 : -1.0;\n"
    "    vec3 illum = vec3(0.0);\n"
    "    if (uUseSceneLights != 0 && uLightCount > 0) {\n"
    "        float nLen = length(vWorldNormal);\n"
    "        vec3 N = nLen > 1e-6 ? (vWorldNormal / nLen) * side : vec3(0.0, 0.0, 1.0);\n"
    "        for (int i = 0; i < 4; i++) {\n"
    "            if (i >= uLightCount) break;\n"
    "            float amount = uLightIntensity[i];\n"
    "            if (uLightType[i] != 0) {\n"
    "                vec3 L = uLightDir[i];\n"
    "                if (uLightType[i] == 2) {\n"
    "                    vec3 d = uLightPos[i] - vWorldPos;\n"
    "                    float dist = length(d);\n"
    "                    L = dist > 1e-6 ? d / dist : vec3(0.0);\n"
    "                    float sc = dist / 1000.0;\n"
    "                    amount /= (1.0 + uLightFalloff[i] * sc * sc);\n"
    "                } else {\n"
    "                    float lLen = length(L);\n"
    "                    if (lLen > 1e-6) L /= lLen;\n"
    "                }\n"
    "                amount *= max(0.0, dot(N, L));\n"
    "            }\n"
    "            illum += amount * uLightColor[i];\n"
    "        }\n"
    "    } else {\n"
    "        float nLen = length(vEyeNormal);\n"
    "        float facing = nLen > 1e-6 ? (dot(vEyeNormal, uDefaultLightDir) / nLen) * side : 0.0;\n"
    "        float k = clamp(uDefaultAmbient + uDefaultIntensity * max(facing, 0.0), 0.0, 4.0);\n"
    "        illum = vec3(k);\n"
    "    }\n"
    "    float finalA = clamp(base.a * uOpacity, 0.0, 1.0);\n"
    "    vec3 litRgb = min(base.rgb * clamp(illum, 0.0, 4.0), vec3(1.0));\n"
    "    vec4 outC = vec4(litRgb * finalA, finalA);\n"
    "    if (uAlphaMode == 0) {\n"
    "        if (outC.a < 0.95) discard;\n"
    "    } else if (uAlphaMode == 1) {\n"
    "        if (outC.a <= 0.002 || outC.a >= 0.95) discard;\n"
    "    } else {\n"
    "        if (outC.a <= 0.002) discard;\n"
    "    }\n"
    "    outColor = outC;\n"
    "}\n";

GLuint CompileShader(GLenum type, const char* src) {
    GLuint s = glCreateShader(type);
    if (!s) return 0;
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[512] = {};
        glGetShaderInfoLog(s, sizeof(log), nullptr, log);
        LOGE3D("shader compile error: %s", log);
        glDeleteShader(s);
        return 0;
    }
    return s;
}

GLuint LinkProgram(const char* vsSrc, const char* fsSrc) {
    GLuint vs = CompileShader(GL_VERTEX_SHADER, vsSrc);
    GLuint fs = CompileShader(GL_FRAGMENT_SHADER, fsSrc);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return 0;
    }
    GLuint p = glCreateProgram();
    if (!p) {
        glDeleteShader(vs);
        glDeleteShader(fs);
        return 0;
    }
    glAttachShader(p, vs);
    glAttachShader(p, fs);
    glLinkProgram(p);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(p, GL_LINK_STATUS, &ok);
    if (!ok) {
        char log[512] = {};
        glGetProgramInfoLog(p, sizeof(log), nullptr, log);
        LOGE3D("program link error: %s", log);
        glDeleteProgram(p);
        return 0;
    }
    return p;
}

struct CachedTexture {
    uint64_t key = 0;
    GLuint tex = 0;
    int width = 0, height = 0;
};

struct CachedPlane {
    uint64_t key = 0;
    uint64_t version = 0;
    GLuint tex = 0;
    int w = 0, h = 0;
};

struct GlBucket {
    EGLContext context = EGL_NO_CONTEXT;
    GLuint planeProg = 0;
    GLint locProjView = -1, locPlaneTex = -1, locOpacity = -1, locAlphaMode = -1;
    GLuint partProg = 0;
    GLint locPartTex = -1;
    GLuint meshProg = 0;
    GLint locMeshProjView = -1, locMeshEyeRot = -1, locMeshTex = -1, locMeshHasTex = -1;
    GLint locMeshOpacity = -1, locMeshAlphaMode = -1;
    GLint locMeshUseSceneLights = -1, locMeshDefaultDir = -1, locMeshDefaultAmbient = -1, locMeshDefaultIntensity = -1;
    GLint locMeshLightCount = -1, locMeshLightType = -1, locMeshLightPos = -1, locMeshLightDir = -1;
    GLint locMeshLightColor = -1, locMeshLightIntensity = -1, locMeshLightFalloff = -1;

    GLuint fbo = 0;
    GLuint depthRb = 0;
    GLuint offColorTex = 0;
    int depthW = 0, depthH = 0;
    int colorW = 0, colorH = 0;

    GLuint msaaFbo = 0;
    GLuint msaaColorRb = 0;
    GLuint msaaDepthRb = 0;
    int msaaSamples = 0;
    int msaaW = 0, msaaH = 0;

    struct TransientTex {
        GLuint tex = 0;
        int w = 0, h = 0;
    };

    GLuint vao = 0, vbo = 0;
    std::list<CachedTexture> textures;
    std::list<CachedPlane> planeCache;
    std::vector<TransientTex> transientPlanes;
    bool failed = false;

    void resetHandles() {
        context = EGL_NO_CONTEXT;
        planeProg = partProg = meshProg = 0;
        locProjView = locPlaneTex = locOpacity = locAlphaMode = locPartTex = -1;
        locMeshProjView = locMeshEyeRot = locMeshTex = locMeshHasTex = -1;
        locMeshOpacity = locMeshAlphaMode = -1;
        locMeshUseSceneLights = locMeshDefaultDir = locMeshDefaultAmbient = locMeshDefaultIntensity = -1;
        locMeshLightCount = locMeshLightType = locMeshLightPos = locMeshLightDir = -1;
        locMeshLightColor = locMeshLightIntensity = locMeshLightFalloff = -1;
        fbo = depthRb = offColorTex = msaaFbo = msaaColorRb = msaaDepthRb = vao = vbo = 0;
        depthW = depthH = colorW = colorH = msaaSamples = msaaW = msaaH = 0;
        textures.clear();
        planeCache.clear();
        transientPlanes.clear();
        failed = false;
    }

    void destroyCurrent() {
        if (planeProg) glDeleteProgram(planeProg);
        if (partProg) glDeleteProgram(partProg);
        if (meshProg) glDeleteProgram(meshProg);
        if (fbo) glDeleteFramebuffers(1, &fbo);
        if (depthRb) glDeleteRenderbuffers(1, &depthRb);
        if (offColorTex) glDeleteTextures(1, &offColorTex);
        if (msaaFbo) glDeleteFramebuffers(1, &msaaFbo);
        if (msaaColorRb) glDeleteRenderbuffers(1, &msaaColorRb);
        if (msaaDepthRb) glDeleteRenderbuffers(1, &msaaDepthRb);
        if (vao) glDeleteVertexArrays(1, &vao);
        if (vbo) glDeleteBuffers(1, &vbo);
        for (const CachedTexture& ct : textures) {
            if (ct.tex) glDeleteTextures(1, &ct.tex);
        }
        for (const CachedPlane& cp : planeCache) {
            if (cp.tex) glDeleteTextures(1, &cp.tex);
        }
        for (const TransientTex& tt : transientPlanes) {
            if (tt.tex) glDeleteTextures(1, &tt.tex);
        }
        resetHandles();
    }

    void clearCaches() {
        for (const CachedTexture& ct : textures) {
            if (ct.tex) glDeleteTextures(1, &ct.tex);
        }
        textures.clear();
        for (const CachedPlane& cp : planeCache) {
            if (cp.tex) glDeleteTextures(1, &cp.tex);
        }
        planeCache.clear();
        for (const TransientTex& tt : transientPlanes) {
            if (tt.tex) glDeleteTextures(1, &tt.tex);
        }
        transientPlanes.clear();
    }

    bool ensureInit(EGLContext currentCtx) {
        if (context != EGL_NO_CONTEXT && context != currentCtx) {
            resetHandles();
        }
        if (failed) return false;
        if (planeProg && partProg && meshProg && fbo && vao && vbo) return true;
        context = currentCtx;
        planeProg = LinkProgram(kPlaneVert, kPlaneFrag);
        partProg = LinkProgram(kParticleVert, kParticleFrag);
        meshProg = LinkProgram(kMeshVert, kMeshFrag);
        if (!planeProg || !partProg || !meshProg) {
            destroyCurrent();
            failed = true;
            return false;
        }
        locProjView = glGetUniformLocation(planeProg, "uProjView");
        locPlaneTex = glGetUniformLocation(planeProg, "uTex");
        locOpacity = glGetUniformLocation(planeProg, "uOpacity");
        locAlphaMode = glGetUniformLocation(planeProg, "uAlphaMode");
        locPartTex = glGetUniformLocation(partProg, "uTex");

        locMeshProjView = glGetUniformLocation(meshProg, "uProjView");
        locMeshEyeRot = glGetUniformLocation(meshProg, "uEyeRot");
        locMeshTex = glGetUniformLocation(meshProg, "uTex");
        locMeshHasTex = glGetUniformLocation(meshProg, "uHasTex");
        locMeshOpacity = glGetUniformLocation(meshProg, "uOpacity");
        locMeshAlphaMode = glGetUniformLocation(meshProg, "uAlphaMode");
        locMeshUseSceneLights = glGetUniformLocation(meshProg, "uUseSceneLights");
        locMeshDefaultDir = glGetUniformLocation(meshProg, "uDefaultLightDir");
        locMeshDefaultAmbient = glGetUniformLocation(meshProg, "uDefaultAmbient");
        locMeshDefaultIntensity = glGetUniformLocation(meshProg, "uDefaultIntensity");
        locMeshLightCount = glGetUniformLocation(meshProg, "uLightCount");
        locMeshLightType = glGetUniformLocation(meshProg, "uLightType");
        locMeshLightPos = glGetUniformLocation(meshProg, "uLightPos");
        locMeshLightDir = glGetUniformLocation(meshProg, "uLightDir");
        locMeshLightColor = glGetUniformLocation(meshProg, "uLightColor");
        locMeshLightIntensity = glGetUniformLocation(meshProg, "uLightIntensity");
        locMeshLightFalloff = glGetUniformLocation(meshProg, "uLightFalloff");

        glGenFramebuffers(1, &fbo);
        glGenRenderbuffers(1, &depthRb);
        glGenFramebuffers(1, &msaaFbo);
        glGenRenderbuffers(1, &msaaColorRb);
        glGenRenderbuffers(1, &msaaDepthRb);
        glGenVertexArrays(1, &vao);
        glGenBuffers(1, &vbo);

        GLint maxS = 0;
        glGetIntegerv(GL_MAX_SAMPLES, &maxS);
        msaaSamples = maxS >= 4 ? 4 : (maxS >= 2 ? 2 : 0);
        return true;
    }

    bool ensureDepthAndColor(int w, int h, bool allocateOffColor, GLuint* outColorTex) {
        if (depthW != w || depthH != h) {
            glBindRenderbuffer(GL_RENDERBUFFER, depthRb);
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, w, h);
            glBindRenderbuffer(GL_RENDERBUFFER, 0);
            depthW = w;
            depthH = h;
        }
        if (msaaSamples >= 2 && (msaaW != w || msaaH != h)) {
            while (glGetError() != GL_NO_ERROR) {}
            glBindRenderbuffer(GL_RENDERBUFFER, msaaColorRb);
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, msaaSamples, GL_RGBA8, w, h);
            glBindRenderbuffer(GL_RENDERBUFFER, msaaDepthRb);
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, msaaSamples, GL_DEPTH_COMPONENT24, w, h);
            glBindRenderbuffer(GL_RENDERBUFFER, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, msaaFbo);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, msaaColorRb);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, msaaDepthRb);
            if (glGetError() != GL_NO_ERROR || glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                LOGE3D("gpu3d: MSAA %dx FBO incomplete, falling back to 1x", msaaSamples);
                msaaSamples = 0;
                msaaW = msaaH = 0;
            } else {
                msaaW = w;
                msaaH = h;
            }
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
        if (allocateOffColor) {
            if (!offColorTex || colorW != w || colorH != h) {
                if (!offColorTex) glGenTextures(1, &offColorTex);
                glBindTexture(GL_TEXTURE_2D, offColorTex);
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                colorW = w;
                colorH = h;
            }
            *outColorTex = offColorTex;
            return true;
        }
        GLuint fresh = 0;
        glGenTextures(1, &fresh);
        if (!fresh) return false;
        glBindTexture(GL_TEXTURE_2D, fresh);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        *outColorTex = fresh;
        return true;
    }

    void prunePlaneCache(uint64_t version) {
        for (auto it = planeCache.begin(); it != planeCache.end();) {
            if (it->version != version) {
                if (it->tex) glDeleteTextures(1, &it->tex);
                it = planeCache.erase(it);
            } else {
                ++it;
            }
        }
    }

    bool findCachedPlane(uint64_t key, uint64_t version, GLuint* outTex) {
        for (auto it = planeCache.begin(); it != planeCache.end(); ++it) {
            if (it->key == key && it->version == version && it->tex != 0) {
                planeCache.splice(planeCache.begin(), planeCache, it);
                if (outTex) *outTex = it->tex;
                return true;
            }
        }
        return false;
    }

    GLuint putCachedPlane(uint64_t key, uint64_t version, int w, int h, const uint8_t* pixels) {
        prunePlaneCache(version);
        GLuint existing = 0;
        if (findCachedPlane(key, version, &existing)) return existing;
        GLuint tex = 0;
        glGenTextures(1, &tex);
        if (!tex) return 0;
        glBindTexture(GL_TEXTURE_2D, tex);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        planeCache.push_front({key, version, tex, w, h});
        auto cacheBytes = [&] {
            size_t total = 0;
            for (const CachedPlane& cp : planeCache) total += (size_t)cp.w * (size_t)cp.h * 4u;
            return total;
        };
        while (planeCache.size() > 8 || (planeCache.size() > 1 && cacheBytes() > (48u << 20))) {
            if (planeCache.back().tex) glDeleteTextures(1, &planeCache.back().tex);
            planeCache.pop_back();
        }
        return tex;
    }

    CachedTexture textureFor(const sk_sp<SkImage>& img, bool repeat) {
        if (!img) return {};
        const uint64_t key = ((uint64_t)img->uniqueID() << 1) | (repeat ? 1ull : 0ull);
        for (auto it = textures.begin(); it != textures.end(); ++it) {
            if (it->key == key) {
                textures.splice(textures.begin(), textures, it);
                return *it;
            }
        }
        const int w = img->width(), h = img->height();
        if (w <= 0 || h <= 0) return {};
        SkPixmap pixmap;
        SkBitmap bmp;
        const void* srcPixels = nullptr;
        size_t rowBytes = (size_t)w * 4;
        const SkImageInfo info = SkImageInfo::Make(w, h, kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
        if (img->peekPixels(&pixmap) && pixmap.colorType() == kRGBA_8888_SkColorType && pixmap.rowBytes() == rowBytes) {
            srcPixels = pixmap.addr();
        } else {
            if (!bmp.tryAllocPixels(info)) return {};
            if (!img->readPixels(nullptr, bmp.pixmap(), 0, 0)) return {};
            srcPixels = bmp.getPixels();
        }
        if (!srcPixels) return {};
        GLuint tex = 0;
        glGenTextures(1, &tex);
        if (!tex) return {};
        glBindTexture(GL_TEXTURE_2D, tex);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, srcPixels);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        const GLint wrap = repeat ? GL_REPEAT : GL_CLAMP_TO_EDGE;
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap);
        CachedTexture ct{key, tex, w, h};
        textures.push_front(ct);
        while (textures.size() > 24) {
            if (textures.back().tex) glDeleteTextures(1, &textures.back().tex);
            textures.pop_back();
        }
        return ct;
    }
};

struct OffscreenGl {
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    bool initTried = false;
    bool ok = false;
    GlBucket bucket;

    ~OffscreenGl() {
        if (ok && display != EGL_NO_DISPLAY && context != EGL_NO_CONTEXT) {
            EGLDisplay prevD = eglGetCurrentDisplay();
            EGLContext prevC = eglGetCurrentContext();
            EGLSurface prevDraw = eglGetCurrentSurface(EGL_DRAW);
            EGLSurface prevRead = eglGetCurrentSurface(EGL_READ);
            if (eglMakeCurrent(display, surface, surface, context)) {
                bucket.destroyCurrent();
            }
            if (prevC != EGL_NO_CONTEXT && prevD != EGL_NO_DISPLAY) {
                eglMakeCurrent(prevD, prevDraw, prevRead, prevC);
            } else {
                eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            eglDestroySurface(display, surface);
            eglDestroyContext(display, context);
        }
    }

    bool ensure() {
        if (ok) return true;
        if (initTried) return false;
        initTried = true;
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) {
            LOGE3D("offscreen EGL initialize failed (0x%x)", eglGetError());
            return false;
        }
        const EGLint cfgAttribs[] = {
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
            EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
            EGL_RED_SIZE, 8,
            EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8,
            EGL_ALPHA_SIZE, 8,
            EGL_NONE,
        };
        EGLConfig cfg = nullptr;
        EGLint count = 0;
        if (!eglChooseConfig(display, cfgAttribs, &cfg, 1, &count) || count < 1) {
            LOGE3D("offscreen eglChooseConfig failed (0x%x)", eglGetError());
            return false;
        }
        const EGLint ctxAttribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        context = eglCreateContext(display, cfg, EGL_NO_CONTEXT, ctxAttribs);
        if (context == EGL_NO_CONTEXT) {
            LOGE3D("offscreen eglCreateContext failed (0x%x)", eglGetError());
            return false;
        }
        const EGLint pbufAttribs[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
        surface = eglCreatePbufferSurface(display, cfg, pbufAttribs);
        if (surface == EGL_NO_SURFACE) {
            LOGE3D("offscreen eglCreatePbufferSurface failed (0x%x)", eglGetError());
            eglDestroyContext(display, context);
            context = EGL_NO_CONTEXT;
            return false;
        }
        ok = true;
        return true;
    }
};

OffscreenGl& OffscreenState() {
    thread_local OffscreenGl offscreen;
    return offscreen;
}

GlBucket& SharedBucket() {
    thread_local GlBucket bucket;
    return bucket;
}

std::vector<uint8_t>& ReadbackBuf() {
    thread_local std::vector<uint8_t> buf;
    return buf;
}

GrDirectContext* DirectGl(SkCanvas* canvas) {
    if (!canvas) return nullptr;
    auto* rctx = canvas->recordingContext();
    if (!rctx) return nullptr;
    GrDirectContext* direct = rctx->asDirectContext();
    if (!direct || direct->backend() != GrBackendApi::kOpenGL) return nullptr;
    if (eglGetCurrentContext() == EGL_NO_CONTEXT) return nullptr;
    return direct;
}

void SetBlendModeGl(int blend) {
    if (blend == 1) {
        glBlendFuncSeparate(GL_ONE, GL_ONE, GL_ZERO, GL_ONE);
    } else if (blend == 2) {
        glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_COLOR, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
    } else {
        glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
    }
}

struct ResolvedPlane {
    GLuint tex = 0;
    bool owned = false;
    bool flipV = false;
};

struct DrawItem {
    float depth = 0.0f;
    int kind = 0;
    int idx = 0;
    int subIdx = 0;
};

#endif

}

bool IsEnabled() { return gEnabled.load(std::memory_order_relaxed); }

void SetEnabled(bool on) { gEnabled.store(on, std::memory_order_relaxed); }

uint64_t SceneVersion() { return gSceneVersion.load(std::memory_order_relaxed); }

void InvalidateCache() { gSceneVersion.fetch_add(1, std::memory_order_relaxed); }

void Trim() {
    gSceneVersion.fetch_add(1, std::memory_order_relaxed);
#if defined(__ANDROID__)
    std::vector<uint8_t>().swap(ReadbackBuf());
    GlBucket& shared = SharedBucket();
    if (shared.context != EGL_NO_CONTEXT && shared.context == eglGetCurrentContext()) {
        shared.clearCaches();
    }
    OffscreenGl& offscreen = OffscreenState();
    if (offscreen.ok && offscreen.display != EGL_NO_DISPLAY && offscreen.context != EGL_NO_CONTEXT) {
        EGLDisplay prevD = eglGetCurrentDisplay();
        EGLContext prevC = eglGetCurrentContext();
        EGLSurface prevDraw = eglGetCurrentSurface(EGL_DRAW);
        EGLSurface prevRead = eglGetCurrentSurface(EGL_READ);
        if (eglMakeCurrent(offscreen.display, offscreen.surface, offscreen.surface, offscreen.context)) {
            offscreen.bucket.clearCaches();
        }
        if (prevC != EGL_NO_CONTEXT && prevD != EGL_NO_DISPLAY) {
            eglMakeCurrent(prevD, prevDraw, prevRead, prevC);
        } else {
            eglMakeCurrent(offscreen.display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        }
    }
#endif
}

bool WantsDirectGl(SkCanvas* canvas) {
#if defined(__ANDROID__)
    return IsEnabled() && DirectGl(canvas) != nullptr;
#else
    (void)canvas;
    return false;
#endif
}

bool HasCachedPlane(SkCanvas* canvas, uint64_t key) {
#if !defined(__ANDROID__)
    (void)canvas;
    (void)key;
    return false;
#else
    if (!IsEnabled() || key == 0 || DirectGl(canvas) != nullptr) return false;
    OffscreenGl& off = OffscreenState();
    if (!off.ok || !off.bucket.planeProg) return false;
    return off.bucket.findCachedPlane(key, SceneVersion(), nullptr);
#endif
}

bool Available(SkCanvas* canvas) {
#if defined(__ANDROID__)
    if (!IsEnabled() || !canvas) return false;
    const SkMatrix m = canvas->getTotalMatrix();
    if (m.hasPerspective() || !m.invert(nullptr)) return false;
    return true;
#else
    (void)canvas;
    return false;
#endif
}

bool Render(SkCanvas* canvas, const Pass& pass) {
#if !defined(__ANDROID__)
    (void)canvas;
    (void)pass;
    return false;
#else
    if (!Available(canvas)) return false;
    if (pass.camera.width <= 0 || pass.camera.height <= 0) {
        LOGE3D("gpu3d render skipped: invalid camera dimensions %dx%d", pass.camera.width, pass.camera.height);
        return false;
    }
    if (pass.planes.empty() && pass.meshes.empty() && pass.particles.empty()) return true;

    const SkMatrix devM = canvas->getTotalMatrix();
    SkMatrix invM;
    if (devM.hasPerspective() || !devM.invert(&invM)) {
        LOGE3D("gpu3d render failed: non-invertible or perspective canvas matrix");
        return false;
    }
    const SkRect devClip = SkRect::Make(canvas->getDeviceClipBounds());
    const SkRect localClip = canvas->getLocalClipBounds();
    SkRect devRect = devM.mapRect(localClip);
    if (!devRect.intersect(devClip) || !devRect.isFinite() || devRect.isEmpty()) return true;

    const int fbW = std::clamp((int)std::ceil(devRect.width()), 1, 2048);
    const int fbH = std::clamp((int)std::ceil(devRect.height()), 1, 2048);
    const SkRect viewRect = invM.mapRect(devRect);
    if (!viewRect.isFinite() || viewRect.isEmpty()) return true;

    const float L = viewRect.left(), T = viewRect.top();
    const float vw = viewRect.width(), vh = viewRect.height();
    const float mx = pass.camera.width * 0.5f, my = pass.camera.height * 0.5f;
    const float f = std::max(pass.camera.focal, 1.0f);
    const float nearZ = std::max(1.5f, f * 0.002f);
    const float farZ = std::max(60000.0f, f * 60.0f);
    const float A = (farZ + nearZ) / (farZ - nearZ);
    const float B = -(2.0f * farZ * nearZ) / (farZ - nearZ);

    SkM44 proj;
    if (pass.camera.orthographic) {
        const float k = f / std::max(pass.camera.orthoDepth, 1.0f);
        const float sx = 2.0f * k / vw;
        const float sy = 2.0f * k / vh;
        const float ox = 2.0f * (mx - L) / vw - 1.0f;
        const float oy = 2.0f * (my - T) / vh - 1.0f;
        const float sz = 2.0f / (farZ - nearZ);
        const float oz = -(farZ + nearZ) / (farZ - nearZ);
        proj = SkM44(sx, 0, 0, ox,
                     0, sy, 0, oy,
                     0, 0, sz, oz,
                     0, 0, 0, 1);
    } else {
        const float sx = 2.0f * f / vw;
        const float sy = 2.0f * f / vh;
        const float ox = 2.0f * (mx - L) / vw - 1.0f;
        const float oy = 2.0f * (my - T) / vh - 1.0f;
        proj = SkM44(sx, 0, ox, 0,
                     0, sy, oy, 0,
                     0, 0, A, B,
                     0, 0, 1, 0);
    }
    const SkM44 projView = proj * pass.camera.eye;
    float mat16[16];
    projView.getColMajor(mat16);

    const float eyeRot9[9] = {
        pass.camera.eye.rc(0, 0), pass.camera.eye.rc(1, 0), pass.camera.eye.rc(2, 0),
        pass.camera.eye.rc(0, 1), pass.camera.eye.rc(1, 1), pass.camera.eye.rc(2, 1),
        pass.camera.eye.rc(0, 2), pass.camera.eye.rc(1, 2), pass.camera.eye.rc(2, 2),
    };

    GrDirectContext* direct = DirectGl(canvas);
    const bool sharedGl = direct != nullptr;

    std::vector<ResolvedPlane> resolvedPlanes(pass.planes.size());
    if (sharedGl) {
        direct->flushAndSubmit();
        for (size_t i = 0; i < pass.planes.size(); i++) {
            const Plane& p = pass.planes[i];
            if (!p.glImage) continue;
            GrBackendTexture bet;
            GrSurfaceOrigin origin = kTopLeft_GrSurfaceOrigin;
            if (SkImages::GetBackendTextureFromImage(p.glImage.get(), &bet, false, &origin)) {
                GrGLTextureInfo glInfo;
                if (GrBackendTextures::GetGLTextureInfo(bet, &glInfo) && glInfo.fID != 0) {
                    resolvedPlanes[i].tex = glInfo.fID;
                    resolvedPlanes[i].owned = false;
                    resolvedPlanes[i].flipV = (origin == kBottomLeft_GrSurfaceOrigin);
                }
            }
        }
    }

    GlBucket& sharedBucket = SharedBucket();
    OffscreenGl& offscreen = OffscreenState();

    EGLDisplay prevDisplay = EGL_NO_DISPLAY;
    EGLContext prevContext = EGL_NO_CONTEXT;
    EGLSurface prevDraw = EGL_NO_SURFACE;
    EGLSurface prevRead = EGL_NO_SURFACE;

    GlBucket* bucket = nullptr;
    if (sharedGl) {
        bucket = &sharedBucket;
        if (!bucket->ensureInit(eglGetCurrentContext())) {
            LOGE3D("gpu3d sharedGl ensureInit failed");
            return false;
        }
    } else {
        if (!offscreen.ensure()) return false;
        prevDisplay = eglGetCurrentDisplay();
        prevContext = eglGetCurrentContext();
        prevDraw = eglGetCurrentSurface(EGL_DRAW);
        prevRead = eglGetCurrentSurface(EGL_READ);
        if (!eglMakeCurrent(offscreen.display, offscreen.surface, offscreen.surface, offscreen.context)) {
            LOGE3D("gpu3d offscreen eglMakeCurrent failed (0x%x)", eglGetError());
            return false;
        }
        bucket = &offscreen.bucket;
        if (!bucket->ensureInit(offscreen.context)) {
            LOGE3D("gpu3d offscreen ensureInit failed");
            if (prevContext != EGL_NO_CONTEXT && prevDisplay != EGL_NO_DISPLAY) {
                eglMakeCurrent(prevDisplay, prevDraw, prevRead, prevContext);
            } else {
                eglMakeCurrent(offscreen.display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
            return false;
        }
    }

    auto restoreContext = [&]() {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, bucket->fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, 0, 0);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_BLEND);
        glDisable(GL_POLYGON_OFFSET_FILL);
        glDepthMask(GL_TRUE);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, 0);
        glBindSampler(0, 0);
        glUseProgram(0);
        if (!sharedGl) {
            if (prevContext != EGL_NO_CONTEXT && prevDisplay != EGL_NO_DISPLAY) {
                eglMakeCurrent(prevDisplay, prevDraw, prevRead, prevContext);
            } else {
                eglMakeCurrent(offscreen.display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            }
        } else {
            direct->resetContext();
        }
    };

    GLuint outTex = 0;
    if (!bucket->ensureDepthAndColor(fbW, fbH, true, &outTex)) {
        LOGE3D("gpu3d ensureDepthAndColor failed (%dx%d)", fbW, fbH);
        restoreContext();
        return false;
    }

    glBindFramebuffer(GL_FRAMEBUFFER, bucket->fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, outTex, 0);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, bucket->depthRb);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
        LOGE3D("gpu3d resolve FBO incomplete (%dx%d)", fbW, fbH);
        restoreContext();
        return false;
    }

    const bool msaaActive = bucket->msaaSamples >= 2 && bucket->msaaW == fbW && bucket->msaaH == fbH;

    const uint64_t sceneVer = SceneVersion();
    size_t transientIdx = 0;
    for (size_t i = 0; i < pass.planes.size(); i++) {
        const Plane& p = pass.planes[i];
        ResolvedPlane& rp = resolvedPlanes[i];
        if (sharedGl && rp.tex != 0) {
            glBindTexture(GL_TEXTURE_2D, rp.tex);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            continue;
        }
        if (!sharedGl && p.cacheKey != 0) {
            GLuint cachedTex = 0;
            if (bucket->findCachedPlane(p.cacheKey, sceneVer, &cachedTex)) {
                rp.tex = cachedTex;
                rp.owned = false;
                rp.flipV = false;
                continue;
            }
        }
        if (!p.pixels.empty() && p.texW > 0 && p.texH > 0) {
            if (!sharedGl && p.cacheKey != 0) {
                GLuint cached = bucket->putCachedPlane(p.cacheKey, sceneVer, p.texW, p.texH, p.pixels.data());
                if (cached) {
                    rp.tex = cached;
                    rp.owned = false;
                    rp.flipV = false;
                    continue;
                }
            }
            if (transientIdx < 16) {
                if (transientIdx >= bucket->transientPlanes.size()) {
                    bucket->transientPlanes.resize(transientIdx + 1);
                }
                GlBucket::TransientTex& slot = bucket->transientPlanes[transientIdx++];
                if (!slot.tex) glGenTextures(1, &slot.tex);
                if (slot.tex) {
                    glBindTexture(GL_TEXTURE_2D, slot.tex);
                    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
                    if (slot.w == p.texW && slot.h == p.texH) {
                        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, p.texW, p.texH, GL_RGBA, GL_UNSIGNED_BYTE, p.pixels.data());
                    } else {
                        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, p.texW, p.texH, 0, GL_RGBA, GL_UNSIGNED_BYTE, p.pixels.data());
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                        slot.w = p.texW;
                        slot.h = p.texH;
                    }
                    rp.tex = slot.tex;
                    rp.owned = false;
                    rp.flipV = false;
                    continue;
                }
            }
            GLuint tex = 0;
            glGenTextures(1, &tex);
            if (tex) {
                glBindTexture(GL_TEXTURE_2D, tex);
                glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, p.texW, p.texH, 0, GL_RGBA, GL_UNSIGNED_BYTE, p.pixels.data());
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                rp.tex = tex;
                rp.owned = true;
                rp.flipV = false;
                continue;
            }
        }
        if (p.glImage) {
            SkBitmap bmp;
            const SkImageInfo info = SkImageInfo::Make(p.glImage->width(), p.glImage->height(), kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
            if (bmp.tryAllocPixels(info) && p.glImage->readPixels(nullptr, bmp.pixmap(), 0, 0)) {
                GLuint tex = 0;
                glGenTextures(1, &tex);
                if (tex) {
                    glBindTexture(GL_TEXTURE_2D, tex);
                    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
                    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, info.width(), info.height(), 0, GL_RGBA, GL_UNSIGNED_BYTE, bmp.getPixels());
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                    rp.tex = tex;
                    rp.owned = true;
                    rp.flipV = false;
                }
            }
        }
    }

    std::vector<CachedTexture> batchSprites(pass.particles.size());
    for (size_t i = 0; i < pass.particles.size(); i++) {
        batchSprites[i] = bucket->textureFor(pass.particles[i].sprite, false);
    }

    std::vector<CachedTexture> meshTextures(pass.meshes.size());
    for (size_t i = 0; i < pass.meshes.size(); i++) {
        if (pass.meshes[i].texture) {
            meshTextures[i] = bucket->textureFor(pass.meshes[i].texture, true);
        }
    }

    const GLuint drawFbo = msaaActive ? bucket->msaaFbo : bucket->fbo;
    glBindFramebuffer(GL_FRAMEBUFFER, drawFbo);
    glViewport(0, 0, fbW, fbH);
    glDisable(GL_SCISSOR_TEST);
    glDisable(GL_CULL_FACE);
    glDisable(GL_STENCIL_TEST);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glDepthMask(GL_TRUE);
    glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
    glClearDepthf(1.0f);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

    glBindVertexArray(bucket->vao);
    glBindBuffer(GL_ARRAY_BUFFER, bucket->vbo);

    const int lightCount = std::clamp(pass.lightCount, 0, 4);
    int lightTypes[4] = {};
    float lightPos[12] = {}, lightDir[12] = {}, lightColor[12] = {};
    float lightIntensity[4] = {}, lightFalloff[4] = {};
    for (int i = 0; i < lightCount; i++) {
        const Light& lt = pass.lights[(size_t)i];
        lightTypes[i] = lt.type;
        lightPos[i * 3 + 0] = lt.position.x;
        lightPos[i * 3 + 1] = lt.position.y;
        lightPos[i * 3 + 2] = lt.position.z;
        lightDir[i * 3 + 0] = lt.direction.x;
        lightDir[i * 3 + 1] = lt.direction.y;
        lightDir[i * 3 + 2] = lt.direction.z;
        lightColor[i * 3 + 0] = lt.color.x;
        lightColor[i * 3 + 1] = lt.color.y;
        lightColor[i * 3 + 2] = lt.color.z;
        lightIntensity[i] = lt.intensity;
        lightFalloff[i] = lt.falloff;
    }

    auto drawPlane = [&](size_t idx, int alphaMode) {
        const Plane& p = pass.planes[idx];
        const ResolvedPlane& rp = resolvedPlanes[idx];
        if (!rp.tex) return;
        const float vTop = rp.flipV ? 1.0f : 0.0f;
        const float vBot = rp.flipV ? 0.0f : 1.0f;
        const float verts[6 * 5] = {
            p.corners[0].x, p.corners[0].y, p.corners[0].z, 0.0f, vTop,
            p.corners[1].x, p.corners[1].y, p.corners[1].z, 1.0f, vTop,
            p.corners[3].x, p.corners[3].y, p.corners[3].z, 0.0f, vBot,
            p.corners[3].x, p.corners[3].y, p.corners[3].z, 0.0f, vBot,
            p.corners[1].x, p.corners[1].y, p.corners[1].z, 1.0f, vTop,
            p.corners[2].x, p.corners[2].y, p.corners[2].z, 1.0f, vBot,
        };
        glDisable(GL_CULL_FACE);
        glUseProgram(bucket->planeProg);
        glUniformMatrix4fv(bucket->locProjView, 1, GL_FALSE, mat16);
        glUniform1i(bucket->locPlaneTex, 0);
        glUniform1f(bucket->locOpacity, p.opacity);
        glUniform1i(bucket->locAlphaMode, alphaMode);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, rp.tex);

        glEnableVertexAttribArray(0);
        glEnableVertexAttribArray(1);
        glDisableVertexAttribArray(2);
        glDisableVertexAttribArray(3);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 5 * sizeof(float), (const void*)0);
        glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 5 * sizeof(float), (const void*)(3 * sizeof(float)));
        glEnable(GL_POLYGON_OFFSET_FILL);
        glPolygonOffset(0.0f, -1.0f * (float)(idx + 1));
        glBufferData(GL_ARRAY_BUFFER, sizeof(verts), verts, GL_STREAM_DRAW);
        glDrawArrays(GL_TRIANGLES, 0, 6);
        glDisable(GL_POLYGON_OFFSET_FILL);
    };

    auto drawMesh = [&](size_t idx, int alphaMode) {
        const MeshBatch& m = pass.meshes[idx];
        if (m.vertices.empty()) return;
        const CachedTexture& ct = meshTextures[idx];
        const bool hasTex = ct.tex != 0;

        if (m.twoSided) {
            glDisable(GL_CULL_FACE);
        } else {
            glEnable(GL_CULL_FACE);
            glCullFace(GL_BACK);
            glFrontFace(m.mirrorWinding ? GL_CCW : GL_CW);
        }

        glUseProgram(bucket->meshProg);
        glUniformMatrix4fv(bucket->locMeshProjView, 1, GL_FALSE, mat16);
        glUniformMatrix3fv(bucket->locMeshEyeRot, 1, GL_FALSE, eyeRot9);
        glUniform1i(bucket->locMeshTex, 0);
        glUniform1i(bucket->locMeshHasTex, hasTex ? 1 : 0);
        glUniform1f(bucket->locMeshOpacity, m.opacity);
        glUniform1i(bucket->locMeshAlphaMode, alphaMode);
        glUniform1i(bucket->locMeshUseSceneLights, (m.useSceneLights && lightCount > 0) ? 1 : 0);
        glUniform3f(bucket->locMeshDefaultDir, m.defaultLightDir.x, m.defaultLightDir.y, m.defaultLightDir.z);
        glUniform1f(bucket->locMeshDefaultAmbient, m.defaultAmbient);
        glUniform1f(bucket->locMeshDefaultIntensity, m.defaultIntensity);
        glUniform1i(bucket->locMeshLightCount, lightCount);
        if (lightCount > 0) {
            glUniform1iv(bucket->locMeshLightType, 4, lightTypes);
            glUniform3fv(bucket->locMeshLightPos, 4, lightPos);
            glUniform3fv(bucket->locMeshLightDir, 4, lightDir);
            glUniform3fv(bucket->locMeshLightColor, 4, lightColor);
            glUniform1fv(bucket->locMeshLightIntensity, 4, lightIntensity);
            glUniform1fv(bucket->locMeshLightFalloff, 4, lightFalloff);
        }
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, hasTex ? ct.tex : 0);

        glEnableVertexAttribArray(0);
        glEnableVertexAttribArray(1);
        glEnableVertexAttribArray(2);
        glEnableVertexAttribArray(3);
        const GLsizei stride = (GLsizei)sizeof(MeshVertex);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, stride, (const void*)offsetof(MeshVertex, x));
        glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, stride, (const void*)offsetof(MeshVertex, nx));
        glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, stride, (const void*)offsetof(MeshVertex, u));
        glVertexAttribPointer(3, 4, GL_FLOAT, GL_FALSE, stride, (const void*)offsetof(MeshVertex, r));
        glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr)(m.vertices.size() * sizeof(MeshVertex)), m.vertices.data(), GL_STREAM_DRAW);
        glDrawArrays(GL_TRIANGLES, 0, (GLsizei)m.vertices.size());
        glDisable(GL_CULL_FACE);
    };

    glEnable(GL_DEPTH_TEST);
    glDepthFunc(GL_LEQUAL);
    glDepthMask(GL_TRUE);
    glDisable(GL_BLEND);
    for (size_t i = 0; i < pass.planes.size(); i++) {
        const Plane& p = pass.planes[i];
        if (p.opacity >= 0.99f && p.blend == 0 && resolvedPlanes[i].tex) {
            drawPlane(i, 0);
        }
    }
    for (size_t i = 0; i < pass.meshes.size(); i++) {
        const MeshBatch& m = pass.meshes[i];
        if (m.opacity >= 0.99f && m.blend == 0 && !m.vertices.empty()) {
            drawMesh(i, 0);
        }
    }

    std::vector<DrawItem> items;
    size_t reserveCount = pass.planes.size() + pass.meshes.size();
    for (const ParticleBatch& b : pass.particles) reserveCount += b.particles.size();
    items.reserve(reserveCount);

    for (size_t i = 0; i < pass.planes.size(); i++) {
        if (!resolvedPlanes[i].tex) continue;
        const Plane& p = pass.planes[i];
        const bool opaque = p.opacity >= 0.99f && p.blend == 0;
        items.push_back({p.centerDepth, opaque ? 0 : 1, (int)i, 0});
    }
    for (size_t i = 0; i < pass.meshes.size(); i++) {
        const MeshBatch& m = pass.meshes[i];
        if (m.vertices.empty()) continue;
        const bool opaque = m.opacity >= 0.99f && m.blend == 0;
        items.push_back({m.centerDepth, opaque ? 3 : 4, (int)i, 0});
    }
    for (size_t b = 0; b < pass.particles.size(); b++) {
        if (!batchSprites[b].tex) continue;
        const auto& plist = pass.particles[b].particles;
        for (size_t pi = 0; pi < plist.size(); pi++) {
            items.push_back({plist[pi].ez, 2, (int)b, (int)pi});
        }
    }

    std::stable_sort(items.begin(), items.end(), [](const DrawItem& a, const DrawItem& b) {
        return a.depth > b.depth;
    });

    glEnable(GL_DEPTH_TEST);
    glDepthFunc(GL_LEQUAL);
    glDepthMask(GL_FALSE);
    glEnable(GL_BLEND);

    std::vector<float> pVerts;
    const int kPartOrder[6] = {0, 1, 2, 2, 1, 3};

    for (size_t i = 0; i < items.size();) {
        const DrawItem& it = items[i];
        if (it.kind == 0) {
            SetBlendModeGl(0);
            drawPlane((size_t)it.idx, 1);
            i++;
            continue;
        }
        if (it.kind == 1) {
            SetBlendModeGl(pass.planes[(size_t)it.idx].blend);
            drawPlane((size_t)it.idx, 2);
            i++;
            continue;
        }
        if (it.kind == 3) {
            SetBlendModeGl(0);
            drawMesh((size_t)it.idx, 1);
            i++;
            continue;
        }
        if (it.kind == 4) {
            SetBlendModeGl(pass.meshes[(size_t)it.idx].blend);
            drawMesh((size_t)it.idx, 2);
            i++;
            continue;
        }

        const int batchIdx = it.idx;
        size_t end = i + 1;
        while (end < items.size() && items[end].kind == 2 && items[end].idx == batchIdx) {
            end++;
        }
        const ParticleBatch& batch = pass.particles[(size_t)batchIdx];
        const CachedTexture& cs = batchSprites[(size_t)batchIdx];
        if (cs.tex && cs.width > 0 && cs.height > 0) {
            const float padU = std::min(2.0f / cs.width, 0.25f);
            const float padV = std::min(2.0f / cs.height, 0.25f);
            const float u0 = padU, u1 = 1.0f - padU;
            const float v0 = padV, v1 = 1.0f - padV;
            const float qU[6] = {u0, u1, u0, u0, u1, u1};
            const float qV[6] = {v0, v0, v1, v1, v0, v1};

            pVerts.clear();
            pVerts.reserve((end - i) * 6 * 9);
            for (size_t k = i; k < end; k++) {
                const Particle& pt = batch.particles[(size_t)items[k].subIdx];
                if (pt.ez < nearZ || pt.ez > farZ) continue;
                const float ndcZ = pass.camera.orthographic
                    ? ((2.0f * pt.ez - (farZ + nearZ)) / (farZ - nearZ))
                    : (A + B / pt.ez);
                if (ndcZ < -1.0f || ndcZ > 1.0f) continue;

                const float ca = std::cos(pt.angle);
                const float sa = std::sin(pt.angle);
                const float rx = pt.radiusX * batch.scaleMul;
                const float ry = pt.radiusY * batch.scaleMul;
                const float ux = ca * rx, uy = sa * rx;
                const float vx = -sa * ry, vy = ca * ry;

                const float cx[4] = {pt.sx - ux - vx, pt.sx + ux - vx, pt.sx - ux + vx, pt.sx + ux + vx};
                const float cy[4] = {pt.sy - uy - vy, pt.sy + uy - vy, pt.sy - uy + vy, pt.sy + uy + vy};

                const float r = SkColorGetR(pt.color) / 255.0f;
                const float g = SkColorGetG(pt.color) / 255.0f;
                const float b = SkColorGetB(pt.color) / 255.0f;
                const float a = (SkColorGetA(pt.color) / 255.0f) * batch.alphaMul;
                if (a <= 0.001f) continue;

                for (int q = 0; q < 6; q++) {
                    const int cIdx = kPartOrder[q];
                    const float ndcX = 2.0f * (cx[cIdx] - L) / vw - 1.0f;
                    const float ndcY = 2.0f * (cy[cIdx] - T) / vh - 1.0f;
                    pVerts.push_back(ndcX);
                    pVerts.push_back(ndcY);
                    pVerts.push_back(ndcZ);
                    pVerts.push_back(qU[q]);
                    pVerts.push_back(qV[q]);
                    pVerts.push_back(r);
                    pVerts.push_back(g);
                    pVerts.push_back(b);
                    pVerts.push_back(a);
                }
            }
            if (!pVerts.empty()) {
                glDisable(GL_CULL_FACE);
                SetBlendModeGl(batch.addMode ? 1 : 0);
                glUseProgram(bucket->partProg);
                glUniform1i(bucket->locPartTex, 0);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_2D, cs.tex);

                glEnableVertexAttribArray(0);
                glEnableVertexAttribArray(1);
                glEnableVertexAttribArray(2);
                glDisableVertexAttribArray(3);
                glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 9 * sizeof(float), (const void*)0);
                glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 9 * sizeof(float), (const void*)(3 * sizeof(float)));
                glVertexAttribPointer(2, 4, GL_FLOAT, GL_FALSE, 9 * sizeof(float), (const void*)(5 * sizeof(float)));
                glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr)(pVerts.size() * sizeof(float)), pVerts.data(), GL_STREAM_DRAW);
                glDrawArrays(GL_TRIANGLES, 0, (GLsizei)(pVerts.size() / 9));
            }
        }
        i = end;
    }

    if (msaaActive) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, bucket->msaaFbo);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, bucket->fbo);
        glBlitFramebuffer(0, 0, fbW, fbH, 0, 0, fbW, fbH, GL_COLOR_BUFFER_BIT, GL_NEAREST);
        glBindFramebuffer(GL_FRAMEBUFFER, bucket->fbo);
    }

    for (const ResolvedPlane& rp : resolvedPlanes) {
        if (rp.owned && rp.tex) glDeleteTextures(1, &rp.tex);
    }

    static std::atomic<bool> logged{false};
    if (!logged.exchange(true, std::memory_order_relaxed)) {
        LOGI3D("gpu3d: active (%s, Z24, MSAA=%dx, %dx%d, planes=%zu, meshes=%zu, batches=%zu)",
               sharedGl ? "sharedGl" : "offscreen", msaaActive ? bucket->msaaSamples : 1,
               fbW, fbH, pass.planes.size(), pass.meshes.size(), pass.particles.size());
    }

    if (sharedGl) {
        restoreContext();
        GrGLTextureInfo info;
        info.fTarget = GL_TEXTURE_2D;
        info.fID = outTex;
        info.fFormat = GL_RGBA8;
        sk_sp<SkImage> outImg = SkImages::BorrowTextureFrom(
            direct, GrBackendTextures::MakeGL(fbW, fbH, skgpu::Mipmapped::kNo, info),
            kTopLeft_GrSurfaceOrigin, kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
        if (!outImg) return false;
        SkPaint paint;
        paint.setBlendMode(SkBlendMode::kSrcOver);
        canvas->drawImageRect(outImg, SkRect::MakeIWH(fbW, fbH), viewRect,
                              SkSamplingOptions(SkFilterMode::kLinear), &paint, SkCanvas::kFast_SrcRectConstraint);
        direct->flushAndSubmit();
        return true;
    }

    const size_t readBytes = (size_t)fbW * fbH * 4;
    auto& readBuf = ReadbackBuf();
    readBuf.resize(readBytes);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    glReadPixels(0, 0, fbW, fbH, GL_RGBA, GL_UNSIGNED_BYTE, readBuf.data());
    restoreContext();

    const SkImageInfo imgInfo = SkImageInfo::Make(fbW, fbH, kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
    sk_sp<SkImage> outImg;
    GrDirectContext* vkDirect = canvas->recordingContext() ? canvas->recordingContext()->asDirectContext() : nullptr;
    if (vkDirect) {
        sk_sp<SkSurface> uploadSurf = SkSurfaces::RenderTarget(vkDirect, skgpu::Budgeted::kYes, imgInfo);
        if (uploadSurf) {
            uploadSurf->writePixels(SkPixmap(imgInfo, readBuf.data(), (size_t)fbW * 4), 0, 0);
            outImg = uploadSurf->makeImageSnapshot();
        }
    }
    if (!outImg) {
        outImg = SkImages::RasterFromData(imgInfo, SkData::MakeWithCopy(readBuf.data(), readBytes), (size_t)fbW * 4);
    }
    if (!outImg) return false;
    SkPaint paint;
    paint.setBlendMode(SkBlendMode::kSrcOver);
    canvas->drawImageRect(outImg, SkRect::MakeIWH(fbW, fbH), viewRect,
                          SkSamplingOptions(SkFilterMode::kLinear), &paint, SkCanvas::kFast_SrcRectConstraint);
    return true;
#endif
}

}
