#include "engine/common/log.hpp"
#include "engine/renderer/gles3_renderer.hpp"
#include "engine/ue1/ue1_actors.hpp"
#include "engine/ue1/ue1_bsp.hpp"
#include "engine/ue1/ue1_package.hpp"
#include "engine/ue1/ue1_texture.hpp"
#include "engine/ue1/xcm_bsp_parser.hpp"
#include "engine/vfs/ue1_vfs.hpp"

#include <jni.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <iterator>
#include <string>
#include <unordered_set>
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

std::string json_escape(const std::string& input) {
    std::string out;
    out.reserve(input.size());
    for (char c : input) {
        if (c == '\\') out += "\\\\";
        else if (c == '"') out += "\\\"";
        else if (c == '\n') out += "\\n";
        else if (c == '\r') out += "\\r";
        else out.push_back(c);
    }
    return out;
}

std::vector<enforcer::Ue1DecodedTexture> collect_bsp_textures(
    const std::vector<std::uint8_t>& map_bytes,
    const enforcer::Ue1Package* map_pkg,
    const std::vector<std::string>& ext_packages
) {
    std::vector<enforcer::Ue1DecodedTexture> all_textures;
    std::unordered_set<std::string> seen_keys;
    if (map_pkg != nullptr) {
        auto local = enforcer::decode_all_p8_textures(map_bytes, *map_pkg, "local");
        for (auto& tex : local) {
            if (seen_keys.insert(tex.key).second) {
                all_textures.push_back(std::move(tex));
            }
        }
    }

    std::unordered_set<std::string> visited_pkgs;
    for (const auto& raw_pkg_name : ext_packages) {
        std::string pkg_name = raw_pkg_name;
        std::transform(pkg_name.begin(), pkg_name.end(), pkg_name.begin(), [](unsigned char c) {
            return (c >= 'A' && c <= 'Z') ? static_cast<char>(c - 'A' + 'a') : static_cast<char>(c);
        });
        if (pkg_name.empty() || pkg_name == "local" || !visited_pkgs.insert(pkg_name).second) {
            continue;
        }
        auto resolved = g_vfs.resolve("Textures/" + pkg_name + ".utx");
        if (!resolved.has_value()) {
            resolved = g_vfs.resolve_package(pkg_name);
        }
        if (!resolved.has_value()) continue;

        std::vector<std::uint8_t> utx_bytes;
        std::string err;
        if (!g_vfs.read_all_bytes(resolved->virtual_path, utx_bytes, err)) continue;

        enforcer::Ue1Package utx_pkg;
        if (!utx_pkg.parse(utx_bytes, resolved->virtual_path)) continue;

        auto decoded = enforcer::decode_all_p8_textures(utx_bytes, utx_pkg, pkg_name);
        for (auto& tex : decoded) {
            if (seen_keys.insert(tex.key).second) {
                all_textures.push_back(std::move(tex));
            }
        }
    }
    return all_textures;
}

std::string upload_xcm_result(const std::vector<std::uint8_t>& bytes, enforcer::XcmParseResult& parsed) {
    if (!parsed.ok) {
        return "{\"ok\":false,\"format\":\"" +
               json_escape(enforcer::XcmBspParser::format_name(parsed.format)) +
               "\",\"profile\":\"" + json_escape(parsed.profile_name) +
               "\",\"diagnostics\":\"" + json_escape(parsed.diagnostics) +
               "\",\"error\":\"" + json_escape(parsed.error) + "\"}";
    }

    const enforcer::Ue1Package* pkg_ptr =
        (parsed.format == enforcer::XcmFormat::Ue1PackageBsp ||
         parsed.format == enforcer::XcmFormat::Ue1PolysBrush)
            ? &parsed.package
            : nullptr;
    auto textures = collect_bsp_textures(bytes, pkg_ptr, parsed.referenced_packages);

    const std::size_t node_count = parsed.scene.node_count;
    const std::size_t tri_count = parsed.scene.triangle_count;
    const std::size_t poly_count = parsed.scene.polygon_count;
    const std::size_t vert_count = parsed.scene.vertex_count;
    const std::size_t batch_count = parsed.scene.batches.size();
    const std::size_t tex_count = textures.size();
    const std::string fmt_label = enforcer::XcmBspParser::format_name(parsed.format);
    const std::string profile = parsed.profile_name.empty() ? fmt_label : parsed.profile_name;
    const std::string diag = parsed.diagnostics.empty() ? parsed.scene.parse_diagnostics : parsed.diagnostics;
    auto world = enforcer::load_world_actors(bytes, pkg_ptr, parsed.scene.map_label, parsed.scene.bounds_center);
    const std::size_t actor_count = world.actors.size();
    const std::size_t stub_count = world.stubbed_classes.size();
    g_renderer.set_bsp_scene(std::move(parsed.scene), std::move(textures), std::move(world));

    return "{\"ok\":true,\"format\":\"" + json_escape(fmt_label) +
           "\",\"profile\":\"" + json_escape(profile) +
           "\",\"nodes\":" + std::to_string(node_count) +
           ",\"polygons\":" + std::to_string(poly_count) +
           ",\"vertices\":" + std::to_string(vert_count) +
           ",\"triangles\":" + std::to_string(tri_count) +
           ",\"batches\":" + std::to_string(batch_count) +
           ",\"textures\":" + std::to_string(tex_count) +
           ",\"actors\":" + std::to_string(actor_count) +
           ",\"stubs\":" + std::to_string(stub_count) +
           ",\"diagnostics\":\"" + json_escape(diag) + "\"}";
}

std::string load_bsp_common(const std::vector<std::uint8_t>& bytes, const std::string& label) {
    auto parsed = enforcer::XcmBspParser::parse_bytes(bytes, label);
    return upload_xcm_result(bytes, parsed);
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM*, void*) {
    ENF_LOGI("libenforcer_native.so loaded (UE1 build 420 / package v69 + BSP/P8)");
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
                             ",\"targetUe1Version\":69,\"targetLicensee\":0,\"bspP8\":true}";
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
        return std_to_jstring(env, "{\"valid\":false,\"error\":\"" + json_escape(error) + "\"}");
    }

    enforcer::Ue1Package pkg;
    pkg.parse(bytes, path);
    return std_to_jstring(env, pkg.to_json());
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeLoadBspFromVfs(
    JNIEnv* env, jobject, jstring virtual_path
) {
    const std::string path = jstring_to_std(env, virtual_path);
    std::vector<std::uint8_t> bytes;
    auto parsed = enforcer::XcmBspParser::load_from_vfs(g_vfs, path, bytes);
    return std_to_jstring(env, upload_xcm_result(bytes, parsed));
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeLoadBspFromBytes(
    JNIEnv* env, jobject, jbyteArray bytes, jstring file_label
) {
    if (!bytes) {
        return std_to_jstring(env, "{\"ok\":false,\"error\":\"Null byte buffer\"}");
    }
    const jsize length = env->GetArrayLength(bytes);
    std::vector<std::uint8_t> buffer(static_cast<std::size_t>(length));
    if (length > 0) {
        env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(buffer.data()));
    }
    return std_to_jstring(env, load_bsp_common(buffer, jstring_to_std(env, file_label)));
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeLoadXcmFromVfs(
    JNIEnv* env, jobject, jstring map_query
) {
    const std::string query = jstring_to_std(env, map_query);
    std::vector<std::uint8_t> bytes;
    auto parsed = enforcer::XcmBspParser::load_from_vfs(g_vfs, query, bytes);
    return std_to_jstring(env, upload_xcm_result(bytes, parsed));
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeLoadXcmFromBytes(
    JNIEnv* env, jobject, jbyteArray bytes, jstring file_label
) {
    if (!bytes) {
        return std_to_jstring(env, "{\"ok\":false,\"error\":\"Null byte buffer\"}");
    }
    const jsize length = env->GetArrayLength(bytes);
    std::vector<std::uint8_t> buffer(static_cast<std::size_t>(length));
    if (length > 0) {
        env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(buffer.data()));
    }
    return std_to_jstring(env, load_bsp_common(buffer, jstring_to_std(env, file_label)));
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeListMapsJson(JNIEnv* env, jobject) {
    const auto maps = g_vfs.list_maps();
    std::string json = "[";
    for (std::size_t i = 0; i < maps.size(); ++i) {
        if (i > 0) json.push_back(',');
        json += "{\"virtualPath\":\"" + json_escape(maps[i].virtual_path) +
                "\",\"fileName\":\"" + json_escape(maps[i].file_name) +
                "\",\"extension\":\"" + json_escape(maps[i].extension) +
                "\",\"sizeBytes\":" + std::to_string(maps[i].size_bytes) + "}";
    }
    json.push_back(']');
    return std_to_jstring(env, json);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeClearBsp(JNIEnv*, jobject) {
    g_renderer.clear_bsp_scene();
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeSetRenderMode(JNIEnv*, jobject, jint mode) {
    const int clamped = std::clamp(static_cast<int>(mode), 0, 2);
    g_renderer.set_render_mode(static_cast<enforcer::RenderMode>(clamped));
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeFrameCamera(
    JNIEnv*, jobject, jfloat cx, jfloat cy, jfloat cz, jfloat radius
) {
    g_renderer.frame_camera_to_bounds({cx, cy, cz}, radius);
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
Java_com_example_engine_NativeBridge_nativeSetVerticalInput(JNIEnv*, jobject, jfloat z) {
    g_renderer.set_vertical_input(z);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeSetLookInput(JNIEnv*, jobject, jfloat yaw, jfloat pitch) {
    g_renderer.set_look_input(yaw, pitch);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeSetSpeedMultiplier(JNIEnv*, jobject, jfloat multiplier) {
    g_renderer.set_speed_multiplier(multiplier);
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

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeSetControlMode(JNIEnv*, jobject, jint mode) {
    g_renderer.set_control_mode(mode == 1 ? enforcer::ControlMode::Play : enforcer::ControlMode::Spectator);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeSetActionInputs(JNIEnv*, jobject, jboolean fire, jboolean jump, jboolean use) {
    g_renderer.set_action_inputs(fire == JNI_TRUE, jump == JNI_TRUE, use == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeQueueActionPulse(JNIEnv*, jobject, jboolean fire, jboolean jump, jboolean use) {
    g_renderer.queue_action_pulse(fire == JNI_TRUE, jump == JNI_TRUE, use == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_example_engine_NativeBridge_nativeRestartSimulation(JNIEnv*, jobject) {
    g_renderer.restart_simulation();
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeGetHudJson(JNIEnv* env, jobject) {
    const auto h = g_renderer.hud_telemetry();
    char buf[768];
    std::snprintf(
        buf,
        sizeof(buf),
        "{\"mode\":%d,\"hp\":%d,\"maxHp\":%d,\"armor\":%d,\"maxArmor\":%d,"
        "\"ammo\":%d,\"maxAmmo\":%d,\"score\":%d,\"aliveEnemies\":%d,\"totalEnemies\":%d,"
        "\"triggersActivated\":%d,\"totalTriggers\":%d,\"grounded\":%s,"
        "\"muzzleFlash\":%.2f,\"damageFlash\":%.2f,\"recoilKick\":%.2f,"
        "\"message\":\"%s\",\"mapTitle\":\"%s\",\"gameClass\":\"%s\",\"ticks\":%llu}",
        h.control_mode, h.health, h.max_health, h.armor, h.max_armor,
        h.ammo, h.max_ammo, h.score, h.alive_enemies, h.total_enemies,
        h.triggers_activated, h.total_triggers, h.grounded ? "true" : "false",
        h.muzzle_flash, h.damage_flash, h.recoil_kick,
        json_escape(h.active_message).c_str(),
        json_escape(h.map_title).c_str(),
        json_escape(h.game_class).c_str(),
        static_cast<unsigned long long>(h.fixed_ticks)
    );
    return std_to_jstring(env, buf);
}

JNIEXPORT jstring JNICALL
Java_com_example_engine_NativeBridge_nativeGetTelemetryJson(JNIEnv* env, jobject) {
    const auto t = g_renderer.telemetry();
    char buf[512];
    std::snprintf(
        buf,
        sizeof(buf),
        "{\"posX\":%.2f,\"posY\":%.2f,\"posZ\":%.2f,\"yaw\":%.1f,\"pitch\":%.1f,\"fps\":%.1f,"
        "\"bspTriangles\":%zu,\"bspBatches\":%zu,\"uploadedTextures\":%zu,\"renderMode\":%d,"
        "\"activeMap\":\"%s\",\"glVersion\":\"%s\",\"glRenderer\":\"%s\",\"glVendor\":\"%s\"}",
        t.pos_x, t.pos_y, t.pos_z, t.yaw_deg, t.pitch_deg, t.fps,
        t.bsp_triangles, t.bsp_batches, t.uploaded_textures, t.render_mode,
        json_escape(t.active_map).c_str(),
        json_escape(t.gl_version).c_str(),
        json_escape(t.gl_renderer).c_str(),
        json_escape(t.gl_vendor).c_str()
    );
    return std_to_jstring(env, buf);
}

} // extern "C"
