#if defined(ENFORCER_USE_NATIVE_ACTIVITY)

#include "engine/common/log.hpp"
#include "engine/renderer/gles3_renderer.hpp"
#include "engine/vfs/ue1_vfs.hpp"

#include <EGL/egl.h>
#include <android_native_app_glue.h>

#include <cstdint>
#include <string>

namespace {

struct EngineAppState {
    android_app* app = nullptr;
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLSurface surface = EGL_NO_SURFACE;
    EGLContext context = EGL_NO_CONTEXT;
    enforcer::Gles3Renderer renderer;
    enforcer::Ue1Vfs vfs;
    bool animating = false;
};

void init_egl(EngineAppState& state) {
    const EGLint attribs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        EGL_BLUE_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_RED_SIZE, 8,
        EGL_DEPTH_SIZE, 24,
        EGL_NONE
    };
    state.display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    eglInitialize(state.display, nullptr, nullptr);

    EGLConfig config = nullptr;
    EGLint num_configs = 0;
    eglChooseConfig(state.display, attribs, &config, 1, &num_configs);

    const EGLint ctx_attribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    state.context = eglCreateContext(state.display, config, EGL_NO_CONTEXT, ctx_attribs);
    state.surface = eglCreateWindowSurface(state.display, config, state.app->window, nullptr);
    eglMakeCurrent(state.display, state.surface, state.surface, state.context);

    EGLint w = 0, h = 0;
    eglQuerySurface(state.display, state.surface, EGL_WIDTH, &w);
    eglQuerySurface(state.display, state.surface, EGL_HEIGHT, &h);
    state.renderer.on_surface_created();
    state.renderer.on_surface_changed(w, h);
    state.animating = true;
}

void term_egl(EngineAppState& state) {
    state.animating = false;
    if (state.display != EGL_NO_DISPLAY) {
        eglMakeCurrent(state.display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (state.context != EGL_NO_CONTEXT) {
            eglDestroyContext(state.display, state.context);
        }
        if (state.surface != EGL_NO_SURFACE) {
            eglDestroySurface(state.display, state.surface);
        }
        eglTerminate(state.display);
    }
    state.display = EGL_NO_DISPLAY;
    state.context = EGL_NO_CONTEXT;
    state.surface = EGL_NO_SURFACE;
}

void handle_cmd(android_app* app, int32_t cmd) {
    auto* state = static_cast<EngineAppState*>(app->userData);
    switch (cmd) {
        case APP_CMD_INIT_WINDOW:
            if (app->window != nullptr) {
                init_egl(*state);
            }
            break;
        case APP_CMD_TERM_WINDOW:
            term_egl(*state);
            break;
        case APP_CMD_GAINED_FOCUS:
            state->renderer.set_paused(false);
            break;
        case APP_CMD_LOST_FOCUS:
            state->renderer.set_paused(true);
            break;
        default:
            break;
    }
}

} // namespace

void android_main(android_app* app) {
    EngineAppState state;
    state.app = app;
    app->userData = &state;
    app->onAppCmd = handle_cmd;

    if (app->activity && app->activity->externalDataPath) {
        const std::string data_root = std::string(app->activity->externalDataPath) + "/enforcer_data";
        state.vfs.mount(data_root);
    }

    while (true) {
        int events = 0;
        android_poll_source* source = nullptr;
        const int timeout = state.animating ? 0 : -1;
        while (ALooper_pollOnce(timeout, nullptr, &events, reinterpret_cast<void**>(&source)) >= 0) {
            if (source != nullptr) {
                source->process(app, source);
            }
            if (app->destroyRequested != 0) {
                term_egl(state);
                return;
            }
        }
        if (state.animating && state.display != EGL_NO_DISPLAY) {
            state.renderer.on_draw_frame();
            eglSwapBuffers(state.display, state.surface);
        }
    }
}

#endif // ENFORCER_USE_NATIVE_ACTIVITY
