#include "engine/common/log.hpp"
#include "engine/renderer/gles3_renderer.hpp"
#include "engine/ue1/ue1_package.hpp"
#include "engine/vfs/ue1_vfs.hpp"

#include <jni.h>

#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

namespace {
enforcer::Ue1Vfs g_vfs;
enforcer::Gles3Renderer g_renderer;

std::string jstring_to_std(JNIEnv* env, jstring value) {
    if (!value) {
        return {};
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) {
        return {};
    }
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

jstring std_to_jstring(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}
} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM*, void*) {
    ENF_LOGI("libenforcer_native.so loaded (UE1 build 420 / package v69)");
    return JNI_VERSION_1_6;
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeGetBuildInfo(JNIEnv* env, jobject) {
#if defined(__aarch64__)
    constexpr const char* kAbi = "arm64-v8a";
#elif defined(__arm__)
    constexpr const char* kAbi = "armeabi-v7a";
#elif defined(__x86_64__)
    constexpr const char* kAbi = "x86_64";
#else
    constexpr const char* kAbi = "unknown";
#endif
    const std::string json = std::string("{\"abi\":\"") + kAbi +
                             "\",\"cppStd\":" + std::to_string(__cplusplus) +
                             ",\"targetUe1Version\":69,\"targetLicensee\":0}";
    return std_to_jstring(env, json);
}

JNIEXPORT jint JNICALL
Java_com_example_engine_NativeBridge_nativeMountVfs(JNIEnv* env, jobject, jstring root_dir) {
    const std::string path = jstring_to_std(env, root_dir);
    return static_cast<jint>(g_vfs.mount(path));
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeClearVfs(JNIEnv*, jobject) {
    g_vfs.clear();
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeListVfsJson(JNIEnv* env, jobject) {
    return std_to_jstring(env, g_vfs.to_json());
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeResolveVfsPath(JNIEnv* env, jobject, jstring query) {
    const std::string req = jstring_to_std(env, query);
    const auto resolved = g_vfs.resolve(req);
    if (!resolved.has_value()) {
        return std_to_jstring(env, "");
    }
    return std_to_jstring(env, resolved->virtual_path);
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeParsePackageBytes(
    JNIEnv* env, jobject, jbyteArray bytes, jstring file_label
) {
    if (!bytes) {
        return std_to_jstring(env, "{\"valid\":false,\"error\":\"Null byte buffer\"}");
    }
    const jsize length = env->GetArrayLength(bytes);
    std::vector<std::uint8_t> buffer(static_cast<std::size_t>(length));
    if (length > 0) {
        env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(buffer.data()));
    }

    enforcer::Ue1Package pkg;
    pkg.parse(buffer, jstring_to_std(env, file_label));
    return std_to_jstring(env, pkg.to_json());
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeParseVfsPackage(
    JNIEnv* env, jobject, jstring virtual_path
) {
    const std::string path = jstring_to_std(env, virtual_path);
    std::vector<std::uint8_t> bytes;
    std::string error;
    if (!g_vfs.read_all_bytes(path, bytes, error)) {
        std::string escaped;
        escaped.reserve(error.size());
        for (char c : error) {
            if (c == '\\') escaped += "\\\\";
            else if (c == '"') escaped += "\\\"";
            else if (c == '\n') escaped += "\\n";
            else escaped.push_back(c);
        }
        return std_to_jstring(env, "{\"valid\":false,\"error\":\"" + escaped + "\"}");
    }

    enforcer::Ue1Package pkg;
    pkg.parse(bytes, path);
    return std_to_jstring(env, pkg.to_json());
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeOnSurfaceCreated(JNIEnv*, jobject) {
    g_renderer.on_surface_created();
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeOnSurfaceChanged(JNIEnv*, jobject, jint width, jint height) {
    g_renderer.on_surface_changed(static_cast<int>(width), static_cast<int>(height));
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeOnDrawFrame(JNIEnv*, jobject) {
    g_renderer.on_draw_frame();
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeSetMoveInput(JNIEnv*, jobject, jfloat x, jfloat y) {
    g_renderer.set_move_input(x, y);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeSetLookInput(JNIEnv*, jobject, jfloat yaw, jfloat pitch) {
    g_renderer.set_look_input(yaw, pitch);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeSetShowGrid(JNIEnv*, jobject, jboolean show) {
    g_renderer.set_show_grid(show == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeSetPaused(JNIEnv*, jobject, jboolean paused) {
    g_renderer.set_paused(paused == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeResetCamera(JNIEnv*, jobject) {
    g_renderer.reset_camera();
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeGetTelemetryJson(JNIEnv* env, jobject) {
    const auto t = g_renderer.telemetry();
    char buf[384];
    std::snprintf(
        buf,
        sizeof(buf),
        "{\"posX\":%.2f,\"posY\":%.2f,\"posZ\":%.2f,\"yaw\":%.1f,\"pitch\":%.1f,\"fps\":%.1f,"
        "\"glVersion\":\"%s\",\"glRenderer\":\"%s\",\"glVendor\":\"%s\"}",
        t.pos_x, t.pos_y, t.pos_z, t.yaw_deg, t.pitch_deg, t.fps,
        t.gl_version.c_str(), t.gl_renderer.c_str(), t.gl_vendor.c_str()
    );
    return std_to_jstring(env, buf);
}

} // extern "C"
