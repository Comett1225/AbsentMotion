#include "gpu.h"
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include "include/gpu/ganesh/GrDirectContext.h"
#include "include/gpu/ganesh/gl/GrGLDirectContext.h"
#include "include/gpu/ganesh/gl/GrGLInterface.h"
#ifdef _WIN32
#include <windows.h>
#include <GL/gl.h>
#include "include/gpu/ganesh/gl/win/GrGLMakeWinInterface.h"
#else
#include <dlfcn.h>
#include "include/gpu/ganesh/gl/GrGLAssembleInterface.h"
#endif

static bool UsableGl(const char* version, const char* renderer) {
    int major = 0;
    if (!version || !renderer || std::sscanf(version, "%d", &major) != 1 || major < 3) return false;
    for (const char* soft : {"GDI Generic", "llvmpipe", "softpipe", "SwiftShader"}) if (std::strstr(renderer, soft)) return false;
    return true;
}

static std::string GlName(const char* version, const char* renderer) { return std::string(renderer) + " (OpenGL " + version + ")"; }

#ifdef _WIN32
struct GlGpu : DesktopGpu {
    HWND window = nullptr;
    HDC dc = nullptr;
    HGLRC rc = nullptr;
    sk_sp<GrDirectContext> gpu;
    bool bind() { return wglGetCurrentContext() == rc || wglMakeCurrent(dc, rc); }
    GrDirectContext* context() override {
        if (gpu && !bind()) return nullptr;
        return gpu.get();
    }
    ~GlGpu() override {
        if (gpu) {
            if (bind()) gpu->releaseResourcesAndAbandonContext();
            else gpu->abandonContext();
        }
        gpu.reset();
        if (rc) {
            if (wglGetCurrentContext() == rc) wglMakeCurrent(nullptr, nullptr);
            wglDeleteContext(rc);
        }
        if (window) {
            if (dc) ReleaseDC(window, dc);
            DestroyWindow(window);
        }
    }
    bool init() {
        HINSTANCE instance = GetModuleHandleW(nullptr);
        WNDCLASSW type = {};
        type.style = CS_OWNDC;
        type.lpfnWndProc = DefWindowProcW;
        type.hInstance = instance;
        type.lpszClassName = L"AbsentMotionGL";
        if (!RegisterClassW(&type) && GetLastError() != ERROR_CLASS_ALREADY_EXISTS) return false;
        window = CreateWindowExW(0, type.lpszClassName, L"", WS_POPUP, 0, 0, 1, 1, HWND_MESSAGE, nullptr, instance, nullptr);
        if (!window || !(dc = GetDC(window))) return false;
        PIXELFORMATDESCRIPTOR format = {};
        format.nSize = sizeof(format);
        format.nVersion = 1;
        format.dwFlags = PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL | PFD_DOUBLEBUFFER;
        format.iPixelType = PFD_TYPE_RGBA;
        format.cColorBits = 32;
        format.cAlphaBits = 8;
        format.cStencilBits = 8;
        format.iLayerType = PFD_MAIN_PLANE;
        const int picked = ChoosePixelFormat(dc, &format);
        if (!picked || !SetPixelFormat(dc, picked, &format)) return false;
        if (!(rc = wglCreateContext(dc)) || !wglMakeCurrent(dc, rc)) return false;
        const char* version = (const char*)glGetString(GL_VERSION);
        const char* renderer = (const char*)glGetString(GL_RENDERER);
        if (!UsableGl(version, renderer)) return false;
        name = GlName(version, renderer);
        gpu = GrDirectContexts::MakeGL(GrGLInterfaces::MakeWin());
        return gpu != nullptr;
    }
};
#else
using EGLDisplay = void*;
using EGLConfig = void*;
using EGLContext = void*;
using EGLSurface = void*;
using EGLint = int32_t;
using EGLBoolean = unsigned;
using EGLenum = unsigned;
using EglGetProc = void* (*)(const char*);
using EglGetDisplay = EGLDisplay (*)(void*);
using EglGetPlatformDisplay = EGLDisplay (*)(EGLenum, void*, const EGLint*);
using EglInitialize = EGLBoolean (*)(EGLDisplay, EGLint*, EGLint*);
using EglBindApi = EGLBoolean (*)(EGLenum);
using EglChooseConfig = EGLBoolean (*)(EGLDisplay, const EGLint*, EGLConfig*, EGLint, EGLint*);
using EglCreatePbuffer = EGLSurface (*)(EGLDisplay, EGLConfig, const EGLint*);
using EglCreateContext = EGLContext (*)(EGLDisplay, EGLConfig, EGLContext, const EGLint*);
using EglMakeCurrent = EGLBoolean (*)(EGLDisplay, EGLSurface, EGLSurface, EGLContext);
using EglGetCurrentContext = EGLContext (*)();
using EglDestroyContext = EGLBoolean (*)(EGLDisplay, EGLContext);
using EglDestroySurface = EGLBoolean (*)(EGLDisplay, EGLSurface);
using EglTerminate = EGLBoolean (*)(EGLDisplay);
using GlGetString = const unsigned char* (*)(unsigned);
constexpr EGLint EGL_NONE = 0x3038, EGL_SURFACE_TYPE = 0x3033, EGL_PBUFFER_BIT = 0x0001, EGL_RENDERABLE_TYPE = 0x3040, EGL_OPENGL_BIT = 0x0008,
                 EGL_RED_SIZE = 0x3024, EGL_GREEN_SIZE = 0x3023, EGL_BLUE_SIZE = 0x3022, EGL_ALPHA_SIZE = 0x3021, EGL_WIDTH = 0x3057, EGL_HEIGHT = 0x3056;
constexpr EGLenum EGL_OPENGL_API = 0x30A2, EGL_PLATFORM_SURFACELESS_MESA = 0x31DD;
constexpr unsigned GL_VERSION = 0x1F02, GL_RENDERER = 0x1F01;

struct GlGpu : DesktopGpu {
    void* library = nullptr;
    EglGetProc getProc = nullptr;
    EglMakeCurrent makeCurrent = nullptr;
    EglGetCurrentContext currentContext = nullptr;
    EglDestroyContext destroyContext = nullptr;
    EglDestroySurface destroySurface = nullptr;
    EglTerminate terminate = nullptr;
    EGLDisplay display = nullptr;
    EGLSurface surface = nullptr;
    EGLContext rc = nullptr;
    sk_sp<GrDirectContext> gpu;
    bool bind() { return currentContext() == rc || makeCurrent(display, surface, surface, rc); }
    GrDirectContext* context() override {
        if (gpu && !bind()) return nullptr;
        return gpu.get();
    }
    ~GlGpu() override {
        if (gpu) {
            if (bind()) gpu->releaseResourcesAndAbandonContext();
            else gpu->abandonContext();
        }
        gpu.reset();
        if (rc) {
            if (currentContext() == rc) makeCurrent(display, nullptr, nullptr, nullptr);
            destroyContext(display, rc);
        }
        if (surface) destroySurface(display, surface);
        if (display && terminate) {
            static std::mutex lock;
            static std::map<EGLDisplay, int> refs;
            bool last = false;
            {
                std::lock_guard<std::mutex> hold(lock);
                auto it = refs.find(display);
                if (it != refs.end() && --it->second == 0) {
                    refs.erase(it);
                    last = true;
                }
            }
            if (last) terminate(display);
        }
        if (library) dlclose(library);
    }
    template <typename T> T symbol(const char* name) { return (T)dlsym(library, name); }
    bool start(EGLDisplay candidate) {
        auto initialize = symbol<EglInitialize>("eglInitialize");
        EGLint major = 0, minor = 0;
        if (!candidate || !initialize(candidate, &major, &minor)) return false;
        display = candidate;
        static std::mutex lock;
        static std::map<EGLDisplay, int> refs;
        std::lock_guard<std::mutex> hold(lock);
        refs[display]++;
        return true;
    }
    bool init() {
        library = dlopen("libEGL.so.1", RTLD_NOW | RTLD_LOCAL);
        if (!library) return false;
        getProc = symbol<EglGetProc>("eglGetProcAddress");
        makeCurrent = symbol<EglMakeCurrent>("eglMakeCurrent");
        currentContext = symbol<EglGetCurrentContext>("eglGetCurrentContext");
        destroyContext = symbol<EglDestroyContext>("eglDestroyContext");
        destroySurface = symbol<EglDestroySurface>("eglDestroySurface");
        terminate = symbol<EglTerminate>("eglTerminate");
        auto getDisplay = symbol<EglGetDisplay>("eglGetDisplay");
        auto bindApi = symbol<EglBindApi>("eglBindAPI");
        auto chooseConfig = symbol<EglChooseConfig>("eglChooseConfig");
        auto createPbuffer = symbol<EglCreatePbuffer>("eglCreatePbufferSurface");
        auto createContext = symbol<EglCreateContext>("eglCreateContext");
        if (!getProc || !makeCurrent || !currentContext || !destroyContext || !destroySurface || !getDisplay || !bindApi ||
            !chooseConfig || !createPbuffer || !createContext || !symbol<EglInitialize>("eglInitialize")) return false;
        auto platformDisplay = (EglGetPlatformDisplay)getProc("eglGetPlatformDisplayEXT");
        if (!start(getDisplay(nullptr)) && !(platformDisplay && start(platformDisplay(EGL_PLATFORM_SURFACELESS_MESA, nullptr, nullptr)))) return false;
        if (!bindApi(EGL_OPENGL_API)) return false;
        const EGLint pbuffer[] = {EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8,
                                  EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
        const EGLint any[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
        EGLConfig config = nullptr;
        EGLint count = 0;
        if (chooseConfig(display, pbuffer, &config, 1, &count) && count > 0) {
            const EGLint size[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
            surface = createPbuffer(display, config, size);
        } else if (!chooseConfig(display, any, &config, 1, &count) || count < 1) return false;
        if (!(rc = createContext(display, config, nullptr, nullptr)) || !makeCurrent(display, surface, surface, rc)) return false;
        auto getString = (GlGetString)getProc("glGetString");
        if (!getString) return false;
        const char* version = (const char*)getString(GL_VERSION);
        const char* renderer = (const char*)getString(GL_RENDERER);
        if (!UsableGl(version, renderer)) return false;
        name = GlName(version, renderer);
        auto interface = GrGLMakeAssembledInterface((void*)getProc, [](void* get, const char name[]) { return (GrGLFuncPtr)((EglGetProc)get)(name); });
        gpu = interface ? GrDirectContexts::MakeGL(interface) : nullptr;
        return gpu != nullptr;
    }
};
#endif

std::unique_ptr<DesktopGpu> CreateDesktopGpu() {
    if (!std::getenv("AM_SKIP_VULKAN"))
        if (auto vulkan = CreateVulkanGpu()) return vulkan;
    auto gl = std::make_unique<GlGpu>();
    if (!gl->init()) return nullptr;
    return gl;
}
