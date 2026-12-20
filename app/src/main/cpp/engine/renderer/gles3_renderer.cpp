#include "engine/renderer/gles3_renderer.hpp"

#include "engine/common/log.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <limits>
#include <vector>

namespace enforcer {

namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kDegToRad = kPi / 180.0f;
constexpr std::int32_t kMaxTexDim = 2048;
constexpr std::size_t kMaxTexturesPerFrame = 8;
constexpr int kMaxTextureWarnings = 16;

constexpr const char* kLineVertexShaderSrc = R"(#version 300 es
precision highp float;
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec4 aColor;
uniform mat4 uMvp;
out vec4 vColor;
void main() {
    gl_Position = uMvp * vec4(aPosition, 1.0);
    vColor = aColor;
}
)";

constexpr const char* kLineFragmentShaderSrc = R"(#version 300 es
precision mediump float;
in vec4 vColor;
out vec4 fragColor;
void main() {
    fragColor = vColor;
}
)";

constexpr const char* kBspVertexShaderSrc = R"(#version 300 es
precision highp float;
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aTexCoord;
uniform mat4 uMvp;
uniform vec2 uUvScale;
out vec3 vNormal;
out vec2 vUv;
out float vDepth;
void main() {
    vec4 clipPos = uMvp * vec4(aPosition, 1.0);
    gl_Position = clipPos;
    vNormal = aNormal;
    vUv = aTexCoord * uUvScale;
    vDepth = clipPos.w;
}
)";

constexpr const char* kBspFragmentShaderSrc = R"(#version 300 es
precision mediump float;
in vec3 vNormal;
in vec2 vUv;
in float vDepth;
uniform sampler2D uTexture;
uniform int uUseTexture;
uniform vec3 uBaseColor;
uniform vec3 uLightDir;
uniform int uMasked;
uniform float uAlpha;
uniform float uFogEnd;
uniform int uUnlit;
uniform int uModulated;
out vec4 fragColor;
void main() {
    vec3 albedo = uBaseColor;
    float alpha = uAlpha;
    if (uUseTexture != 0) {
        vec4 texSample = texture(uTexture, vUv);
        if (uMasked != 0 && texSample.a < 0.5) {
            discard;
        }
        albedo = texSample.rgb;
        alpha = uAlpha * (uMasked != 0 ? 1.0 : texSample.a);
    }
    vec3 fogColor = vec3(0.039, 0.059, 0.078);
    float fogFactor = clamp((vDepth - uFogEnd * 0.35) / max(1.0, uFogEnd * 0.65), 0.0, 0.72);
    if (uModulated != 0) {
        // PF_Modulated blends with DST*SRC; neutral 0.5 gray acts as identity under distance fog.
        fragColor = vec4(mix(albedo, vec3(0.5), fogFactor), 1.0);
        return;
    }
    vec3 n = normalize(vNormal);
    vec3 l = normalize(uLightDir);
    float ndotl = abs(dot(n, l));
    float hemi = 0.5 + 0.5 * n.y;
    float shade = (uUnlit != 0) ? 1.0 : (0.38 + 0.44 * ndotl + 0.18 * hemi);
    vec3 lit = albedo * shade;
    fragColor = vec4(mix(lit, fogColor, fogFactor), alpha);
}
)";

struct LineVertex {
    float x, y, z;
    float r, g, b, a;
};

void push_line(std::vector<LineVertex>& out,
               float x0, float y0, float z0,
               float x1, float y1, float z1,
               float r, float g, float b, float a) {
    out.push_back({x0, y0, z0, r, g, b, a});
    out.push_back({x1, y1, z1, r, g, b, a});
}

void push_box(std::vector<LineVertex>& out,
              float hx, float hy, float hz,
              float cy,
              float r, float g, float b, float a) {
    const float y0 = cy - hy;
    const float y1 = cy + hy;
    push_line(out, -hx, y0, -hz, hx, y0, -hz, r, g, b, a);
    push_line(out, hx, y0, -hz, hx, y0, hz, r, g, b, a);
    push_line(out, hx, y0, hz, -hx, y0, hz, r, g, b, a);
    push_line(out, -hx, y0, hz, -hx, y0, -hz, r, g, b, a);
    push_line(out, -hx, y1, -hz, hx, y1, -hz, r, g, b, a);
    push_line(out, hx, y1, -hz, hx, y1, hz, r, g, b, a);
    push_line(out, hx, y1, hz, -hx, y1, hz, r, g, b, a);
    push_line(out, -hx, y1, hz, -hx, y1, -hz, r, g, b, a);
    push_line(out, -hx, y0, -hz, -hx, y1, -hz, r, g, b, a);
    push_line(out, hx, y0, -hz, hx, y1, -hz, r, g, b, a);
    push_line(out, hx, y0, hz, hx, y1, hz, r, g, b, a);
    push_line(out, -hx, y0, hz, -hx, y1, hz, r, g, b, a);
}

std::int64_t now_nanos() {
    using namespace std::chrono;
    return duration_cast<nanoseconds>(steady_clock::now().time_since_epoch()).count();
}

} // namespace

Gles3Renderer::~Gles3Renderer() {
    release_gl_resources();
}

void Gles3Renderer::release_bsp_resources() noexcept {
    for (auto& batch : gpu_batches_) {
        if (batch.vbo != 0) glDeleteBuffers(1, &batch.vbo);
        if (batch.vao != 0) glDeleteVertexArrays(1, &batch.vao);
        if (batch.wire_vbo != 0) glDeleteBuffers(1, &batch.wire_vbo);
        if (batch.wire_vao != 0) glDeleteVertexArrays(1, &batch.wire_vao);
    }
    gpu_batches_.clear();

    for (auto& [_, tex] : gpu_textures_) {
        if (tex.id != 0) glDeleteTextures(1, &tex.id);
    }
    gpu_textures_.clear();
    gpu_textures_by_bare_name_.clear();
    texture_upload_queue_.clear();
    texture_upload_cursor_ = 0;
    failed_texture_keys_.clear();
    warned_texture_keys_.clear();
    texture_warn_count_ = 0;
    active_map_gl_.clear();
    has_loaded_bsp_ = false;
}

void Gles3Renderer::create_default_texture() noexcept {
    if (default_tex_id_ != 0) {
        glDeleteTextures(1, &default_tex_id_);
        default_tex_id_ = 0;
    }
    // 2x2 neutral matte fallback texture so missing/invalid UTexture surfaces never crash or bind null.
    const std::uint8_t fallback_rgba[16] = {
        230, 236, 242, 255,   196, 206, 216, 255,
        196, 206, 216, 255,   230, 236, 242, 255,
    };
    glGenTextures(1, &default_tex_id_);
    if (default_tex_id_ == 0) {
        ENF_LOGW("Failed allocating default 2x2 fallback GL texture.");
        return;
    }
    glBindTexture(GL_TEXTURE_2D, default_tex_id_);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, fallback_rgba);
    glBindTexture(GL_TEXTURE_2D, 0);
}

void Gles3Renderer::log_texture_warning_throttled(
    std::string_view map_label,
    std::size_t batch_index,
    std::string_view texture_key,
    const char* reason
) noexcept {
    const std::string key_str(texture_key.empty() ? "<null>" : texture_key);
    if (!warned_texture_keys_.insert(key_str).second) {
        return;
    }
    if (texture_warn_count_ >= kMaxTextureWarnings) {
        return;
    }
    ++texture_warn_count_;
    ENF_LOGW("BSP texture fallback: map='%s' batch=%zu tex='%s' reason='%s'",
             std::string(map_label).c_str(),
             batch_index,
             key_str.c_str(),
             reason ? reason : "unknown");
    if (texture_warn_count_ == kMaxTextureWarnings) {
        ENF_LOGW("BSP texture fallback warnings throttled for map='%s' (limit=%d)",
                 std::string(map_label).c_str(), kMaxTextureWarnings);
    }
}

bool Gles3Renderer::upload_texture_safe(
    const Ue1DecodedTexture* tex,
    std::string_view map_label
) noexcept {
    if (tex == nullptr) {
        log_texture_warning_throttled(map_label, 0, "<null>", "null_texture_ptr");
        return false;
    }
    if (tex->width <= 0 || tex->height <= 0 ||
        tex->width > kMaxTexDim || tex->height > kMaxTexDim) {
        failed_texture_keys_.insert(tex->key);
        log_texture_warning_throttled(map_label, 0, tex->key, "invalid_dimensions");
        return false;
    }
    const std::size_t w_sz = static_cast<std::size_t>(tex->width);
    const std::size_t h_sz = static_cast<std::size_t>(tex->height);
    if (w_sz > std::numeric_limits<std::size_t>::max() / h_sz) {
        failed_texture_keys_.insert(tex->key);
        log_texture_warning_throttled(map_label, 0, tex->key, "dimension_overflow");
        return false;
    }
    const std::size_t pixels = w_sz * h_sz;
    if (pixels > std::numeric_limits<std::size_t>::max() / 4U ||
        tex->rgba_pixels.empty() || tex->rgba_pixels.size() < pixels * 4U) {
        failed_texture_keys_.insert(tex->key);
        log_texture_warning_throttled(map_label, 0, tex->key, "truncated_pixel_buffer");
        return false;
    }

    // Clear stale GL error state before upload so we detect errors from this texture only.
    while (glGetError() != GL_NO_ERROR) {}

    GLuint tex_id = 0;
    glGenTextures(1, &tex_id);
    if (tex_id == 0) {
        failed_texture_keys_.insert(tex->key);
        log_texture_warning_throttled(map_label, 0, tex->key, "glGenTextures_failed");
        return false;
    }
    glBindTexture(GL_TEXTURE_2D, tex_id);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
    if (tex->no_smooth) {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    } else {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    }
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);

    int uploaded_levels = 0;
    if (!tex->mip_levels.empty()) {
        for (std::size_t lvl = 0; lvl < tex->mip_levels.size(); ++lvl) {
            const auto& mip = tex->mip_levels[lvl];
            if (mip.width <= 0 || mip.height <= 0 ||
                mip.width > kMaxTexDim || mip.height > kMaxTexDim) {
                if (lvl == 0) break;
                continue;
            }
            const std::size_t mw = static_cast<std::size_t>(mip.width);
            const std::size_t mh = static_cast<std::size_t>(mip.height);
            if (mw > std::numeric_limits<std::size_t>::max() / mh) {
                if (lvl == 0) break;
                continue;
            }
            const std::size_t mp = mw * mh;
            if (mp > std::numeric_limits<std::size_t>::max() / 4U ||
                mip.rgba_pixels.size() < mp * 4U) {
                if (lvl == 0) break;
                continue;
            }
            glTexImage2D(GL_TEXTURE_2D, static_cast<GLint>(lvl), GL_RGBA8,
                         mip.width, mip.height, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                         mip.rgba_pixels.data());
            if (glGetError() != GL_NO_ERROR) {
                if (lvl == 0) {
                    glBindTexture(GL_TEXTURE_2D, 0);
                    glDeleteTextures(1, &tex_id);
                    failed_texture_keys_.insert(tex->key);
                    log_texture_warning_throttled(map_label, 0, tex->key, "glTexImage2D_error");
                    return false;
                }
                break;
            }
            ++uploaded_levels;
        }
    } else {
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8,
                     tex->width, tex->height, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                     tex->rgba_pixels.data());
        if (glGetError() != GL_NO_ERROR) {
            glBindTexture(GL_TEXTURE_2D, 0);
            glDeleteTextures(1, &tex_id);
            failed_texture_keys_.insert(tex->key);
            log_texture_warning_throttled(map_label, 0, tex->key, "glTexImage2D_error");
            return false;
        }
        uploaded_levels = 1;
    }

    if (uploaded_levels == 0) {
        glBindTexture(GL_TEXTURE_2D, 0);
        glDeleteTextures(1, &tex_id);
        failed_texture_keys_.insert(tex->key);
        log_texture_warning_throttled(map_label, 0, tex->key, "no_valid_mips");
        return false;
    }

    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0);
    if (uploaded_levels == 1) {
        glGenerateMipmap(GL_TEXTURE_2D);
    } else {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, uploaded_levels - 1);
    }
    glBindTexture(GL_TEXTURE_2D, 0);

    if (const auto existing = gpu_textures_.find(tex->key); existing != gpu_textures_.end()) {
        if (existing->second.id != 0) glDeleteTextures(1, &existing->second.id);
    }
    GpuTexture gpu_tex{
        tex_id, tex->width, tex->height,
        tex->masked, tex->no_smooth, tex->modulated,
        tex->translucent, tex->unlit, tex->two_sided
    };
    gpu_textures_[tex->key] = gpu_tex;
    const std::size_t dot = tex->key.rfind('.');
    const std::string bare = (dot == std::string::npos) ? tex->key : tex->key.substr(dot + 1);
    if (!bare.empty() && gpu_textures_by_bare_name_.find(bare) == gpu_textures_by_bare_name_.end()) {
        gpu_textures_by_bare_name_[bare] = gpu_tex;
    }
    return true;
}

void Gles3Renderer::pump_texture_upload_queue() noexcept {
    if (texture_upload_cursor_ >= texture_upload_queue_.size()) {
        return;
    }
    std::size_t uploaded_this_frame = 0;
    while (texture_upload_cursor_ < texture_upload_queue_.size() &&
           uploaded_this_frame < kMaxTexturesPerFrame) {
        const Ue1DecodedTexture& tex = texture_upload_queue_[texture_upload_cursor_++];
        if (upload_texture_safe(&tex, active_map_gl_)) {
            ++uploaded_this_frame;
        }
    }
    if (texture_upload_cursor_ >= texture_upload_queue_.size()) {
        texture_upload_queue_.clear();
        texture_upload_cursor_ = 0;
    }
    std::lock_guard<std::mutex> lock(state_mutex_);
    telemetry_.uploaded_textures = gpu_textures_.size();
}

void Gles3Renderer::release_gl_resources() noexcept {
    release_bsp_resources();
    if (default_tex_id_ != 0) {
        glDeleteTextures(1, &default_tex_id_);
        default_tex_id_ = 0;
    }
    if (vbo_grid_ != 0) {
        glDeleteBuffers(1, &vbo_grid_);
        vbo_grid_ = 0;
    }
    if (vao_grid_ != 0) {
        glDeleteVertexArrays(1, &vao_grid_);
        vao_grid_ = 0;
    }
    if (vbo_rig_ != 0) {
        glDeleteBuffers(1, &vbo_rig_);
        vbo_rig_ = 0;
    }
    if (vao_rig_ != 0) {
        glDeleteVertexArrays(1, &vao_rig_);
        vao_rig_ = 0;
    }
    if (vbo_overlay_ != 0) {
        glDeleteBuffers(1, &vbo_overlay_);
        vbo_overlay_ = 0;
    }
    if (vao_overlay_ != 0) {
        glDeleteVertexArrays(1, &vao_overlay_);
        vao_overlay_ = 0;
    }
    if (line_program_ != 0) {
        glDeleteProgram(line_program_);
        line_program_ = 0;
    }
    if (bsp_program_ != 0) {
        glDeleteProgram(bsp_program_);
        bsp_program_ = 0;
    }
}

GLuint Gles3Renderer::compile_shader(GLenum type, const char* source) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint compiled = GL_FALSE;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
    if (!compiled) {
        char log[512] = {};
        glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        ENF_LOGE("Shader compile failed: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

GLuint Gles3Renderer::link_program(const char* vs_src, const char* fs_src) {
    const GLuint vs = compile_shader(GL_VERTEX_SHADER, vs_src);
    const GLuint fs = compile_shader(GL_FRAGMENT_SHADER, fs_src);
    if (vs == 0 || fs == 0) {
        if (vs != 0) glDeleteShader(vs);
        if (fs != 0) glDeleteShader(fs);
        return 0;
    }
    const GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    glDeleteShader(vs);
    glDeleteShader(fs);

    GLint linked = GL_FALSE;
    glGetProgramiv(prog, GL_LINK_STATUS, &linked);
    if (!linked) {
        char log[512] = {};
        glGetProgramInfoLog(prog, sizeof(log), nullptr, log);
        ENF_LOGE("Program link failed: %s", log);
        glDeleteProgram(prog);
        return 0;
    }
    return prog;
}

std::array<float, 3> Gles3Renderer::deterministic_color(const std::string& key) noexcept {
    std::uint32_t hash = 2166136261U;
    for (unsigned char c : key) {
        hash ^= c;
        hash *= 16777619U;
    }
    const float r = 0.28f + static_cast<float>(hash & 0xFFU) / 255.0f * 0.48f;
    const float g = 0.34f + static_cast<float>((hash >> 8U) & 0xFFU) / 255.0f * 0.46f;
    const float b = 0.42f + static_cast<float>((hash >> 16U) & 0xFFU) / 255.0f * 0.44f;
    return {r, g, b};
}

void Gles3Renderer::build_scene_buffers() {
    std::vector<LineVertex> grid_verts;
    constexpr int kHalfExtent = 16;
    for (int i = -kHalfExtent; i <= kHalfExtent; ++i) {
        const bool major = (i % 4 == 0);
        const float alpha = major ? 0.50f : 0.20f;
        const float r = major ? 0.22f : 0.14f;
        const float g = major ? 0.88f : 0.42f;
        const float b = major ? 1.00f : 0.56f;
        const float p = static_cast<float>(i);
        push_line(grid_verts, -static_cast<float>(kHalfExtent), 0.0f, p,
                  static_cast<float>(kHalfExtent), 0.0f, p, r, g, b, alpha);
        push_line(grid_verts, p, 0.0f, -static_cast<float>(kHalfExtent),
                  p, 0.0f, static_cast<float>(kHalfExtent), r, g, b, alpha);
    }
    push_line(grid_verts, 0.0f, 0.02f, 0.0f, 3.0f, 0.02f, 0.0f, 1.0f, 0.36f, 0.42f, 0.95f);
    push_line(grid_verts, 0.0f, 0.02f, 0.0f, 0.0f, 3.0f, 0.0f, 0.29f, 0.87f, 0.50f, 0.95f);
    push_line(grid_verts, 0.0f, 0.02f, 0.0f, 0.0f, 0.02f, 3.0f, 0.22f, 0.88f, 1.00f, 0.95f);

    grid_vertex_count_ = static_cast<GLsizei>(grid_verts.size());
    glGenVertexArrays(1, &vao_grid_);
    glGenBuffers(1, &vbo_grid_);
    glBindVertexArray(vao_grid_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_grid_);
    glBufferData(GL_ARRAY_BUFFER, static_cast<GLsizeiptr>(grid_verts.size() * sizeof(LineVertex)),
                 grid_verts.data(), GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(LineVertex), reinterpret_cast<void*>(0));
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(LineVertex),
                          reinterpret_cast<void*>(3 * sizeof(float)));

    std::vector<LineVertex> rig_verts;
    push_box(rig_verts, 1.15f, 1.15f, 1.15f, 1.85f, 0.22f, 0.88f, 1.00f, 0.92f);
    push_box(rig_verts, 0.58f, 0.58f, 0.58f, 1.85f, 1.00f, 0.71f, 0.28f, 0.95f);
    push_line(rig_verts, -1.15f, 0.70f, -1.15f, 1.15f, 3.00f, 1.15f, 0.22f, 0.88f, 1.00f, 0.35f);
    push_line(rig_verts, 1.15f, 0.70f, -1.15f, -1.15f, 3.00f, 1.15f, 0.22f, 0.88f, 1.00f, 0.35f);
    push_line(rig_verts, -1.15f, 0.70f, 1.15f, 1.15f, 3.00f, -1.15f, 0.22f, 0.88f, 1.00f, 0.35f);
    push_line(rig_verts, 1.15f, 0.70f, 1.15f, -1.15f, 3.00f, -1.15f, 0.22f, 0.88f, 1.00f, 0.35f);

    rig_vertex_count_ = static_cast<GLsizei>(rig_verts.size());
    glGenVertexArrays(1, &vao_rig_);
    glGenBuffers(1, &vbo_rig_);
    glBindVertexArray(vao_rig_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_rig_);
    glBufferData(GL_ARRAY_BUFFER, static_cast<GLsizeiptr>(rig_verts.size() * sizeof(LineVertex)),
                 rig_verts.data(), GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(LineVertex), reinterpret_cast<void*>(0));
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(LineVertex),
                          reinterpret_cast<void*>(3 * sizeof(float)));

    glGenVertexArrays(1, &vao_overlay_);
    glGenBuffers(1, &vbo_overlay_);
    glBindVertexArray(vao_overlay_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_overlay_);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(OverlayLineVertex), reinterpret_cast<void*>(0));
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(OverlayLineVertex),
                          reinterpret_cast<void*>(3 * sizeof(float)));

    glBindVertexArray(0);
}

void Gles3Renderer::on_surface_created() {
    release_gl_resources();
    glClearColor(0.039f, 0.059f, 0.078f, 1.0f);
    glEnable(GL_DEPTH_TEST);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glDisable(GL_CULL_FACE);

    line_program_ = link_program(kLineVertexShaderSrc, kLineFragmentShaderSrc);
    if (line_program_ != 0) {
        line_mvp_loc_ = glGetUniformLocation(line_program_, "uMvp");
    }

    bsp_program_ = link_program(kBspVertexShaderSrc, kBspFragmentShaderSrc);
    if (bsp_program_ != 0) {
        bsp_mvp_loc_ = glGetUniformLocation(bsp_program_, "uMvp");
        bsp_uv_scale_loc_ = glGetUniformLocation(bsp_program_, "uUvScale");
        bsp_use_tex_loc_ = glGetUniformLocation(bsp_program_, "uUseTexture");
        bsp_tex_loc_ = glGetUniformLocation(bsp_program_, "uTexture");
        bsp_base_color_loc_ = glGetUniformLocation(bsp_program_, "uBaseColor");
        bsp_light_dir_loc_ = glGetUniformLocation(bsp_program_, "uLightDir");
        bsp_masked_loc_ = glGetUniformLocation(bsp_program_, "uMasked");
        bsp_alpha_loc_ = glGetUniformLocation(bsp_program_, "uAlpha");
        bsp_fog_end_loc_ = glGetUniformLocation(bsp_program_, "uFogEnd");
        bsp_unlit_loc_ = glGetUniformLocation(bsp_program_, "uUnlit");
        bsp_modulated_loc_ = glGetUniformLocation(bsp_program_, "uModulated");
    }

    build_scene_buffers();
    create_default_texture();

    const char* version = reinterpret_cast<const char*>(glGetString(GL_VERSION));
    const char* renderer = reinterpret_cast<const char*>(glGetString(GL_RENDERER));
    const char* vendor = reinterpret_cast<const char*>(glGetString(GL_VENDOR));

    std::lock_guard<std::mutex> lock(state_mutex_);
    telemetry_.gl_version = version ? version : "Unknown";
    telemetry_.gl_renderer = renderer ? renderer : "Unknown";
    telemetry_.gl_vendor = vendor ? vendor : "Unknown";

    last_frame_ns_ = now_nanos();
    fps_window_start_ns_ = last_frame_ns_;
    fps_frames_ = 0;

    ENF_LOGI("GLES3 ready: %s | %s", telemetry_.gl_version.c_str(), telemetry_.gl_renderer.c_str());
}

void Gles3Renderer::on_surface_changed(int width, int height) {
    width_ = std::max(1, width);
    height_ = std::max(1, height);
    glViewport(0, 0, width_, height_);
}

void Gles3Renderer::set_move_input(float strafe_x, float forward_y) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    move_x_ = std::clamp(strafe_x, -1.0f, 1.0f);
    move_y_ = std::clamp(forward_y, -1.0f, 1.0f);
}

void Gles3Renderer::set_vertical_input(float up_down_z) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    move_z_ = std::clamp(up_down_z, -1.0f, 1.0f);
}

void Gles3Renderer::set_look_input(float yaw_delta, float pitch_delta) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    look_x_ = std::clamp(yaw_delta, -1.0f, 1.0f);
    look_y_ = std::clamp(pitch_delta, -1.0f, 1.0f);
}

void Gles3Renderer::set_speed_multiplier(float multiplier) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    speed_multiplier_ = std::clamp(multiplier, 0.25f, 8.0f);
}

void Gles3Renderer::set_render_mode(RenderMode mode) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    render_mode_ = mode;
    telemetry_.render_mode = static_cast<int>(mode);
}

void Gles3Renderer::set_control_mode(ControlMode mode) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    control_mode_ = mode;
}

void Gles3Renderer::set_action_inputs(bool fire_held, bool jump_held, bool use_held) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    fire_held_ = fire_held;
    jump_held_ = jump_held;
    use_held_ = use_held;
}

void Gles3Renderer::queue_action_pulse(bool fire, bool jump, bool use) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    if (fire) sim_.queue_fire();
    if (jump) sim_.queue_jump();
    if (use) sim_.queue_use();
}

void Gles3Renderer::restart_simulation() noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    pending_restart_sim_ = true;
}

void Gles3Renderer::apply_frame_camera_locked(const Vec3f& center, float radius) noexcept {
    const float dist = std::clamp(radius * 1.45f, 6.0f, 64.0f);
    telemetry_.pos_x = center.x;
    telemetry_.pos_y = center.y + dist * 0.38f;
    telemetry_.pos_z = center.z + dist * 0.92f;
    telemetry_.yaw_deg = 0.0f;
    telemetry_.pitch_deg = -22.0f;
}

void Gles3Renderer::frame_camera_to_bounds(const Vec3f& center, float radius) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    active_bounds_center_ = center;
    active_bounds_radius_ = std::max(1.0f, radius);
    apply_frame_camera_locked(active_bounds_center_, active_bounds_radius_);
}

void Gles3Renderer::reset_camera() noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    if (has_loaded_bsp_) {
        apply_frame_camera_locked(active_bounds_center_, active_bounds_radius_);
    } else {
        telemetry_.pos_x = 0.0f;
        telemetry_.pos_y = 2.6f;
        telemetry_.pos_z = 8.4f;
        telemetry_.yaw_deg = 0.0f;
        telemetry_.pitch_deg = -16.0f;
    }
}

void Gles3Renderer::set_bsp_scene(BspScene scene, std::vector<Ue1DecodedTexture> textures, Ue1WorldSnapshot world) {
    std::lock_guard<std::mutex> lock(state_mutex_);
    pending_scene_ = std::move(scene);
    pending_textures_ = std::move(textures);
    pending_world_ = std::move(world);
    has_pending_bsp_ = true;
    pending_clear_bsp_ = false;
}

void Gles3Renderer::clear_bsp_scene() {
    std::lock_guard<std::mutex> lock(state_mutex_);
    pending_clear_bsp_ = true;
    has_pending_bsp_ = false;
    pending_scene_ = {};
    pending_textures_.clear();
    pending_world_ = {};
}

void Gles3Renderer::process_pending_scene() {
    bool should_clear = false;
    bool has_new_scene = false;
    BspScene scene{};
    std::vector<Ue1DecodedTexture> textures;
    Ue1WorldSnapshot world{};
    {
        std::lock_guard<std::mutex> lock(state_mutex_);
        if (pending_clear_bsp_) {
            should_clear = true;
            pending_clear_bsp_ = false;
        } else if (has_pending_bsp_) {
            scene = std::move(pending_scene_);
            textures = std::move(pending_textures_);
            world = std::move(pending_world_);
            pending_scene_ = {};
            pending_textures_.clear();
            pending_world_ = {};
            has_pending_bsp_ = false;
            has_new_scene = true;
        }
    }

    if (should_clear) {
        release_bsp_resources();
        std::lock_guard<std::mutex> lock(state_mutex_);
        sim_.clear_world();
        cached_hud_ = sim_.hud_snapshot(control_mode_);
        telemetry_.bsp_triangles = 0;
        telemetry_.bsp_batches = 0;
        telemetry_.uploaded_textures = 0;
        telemetry_.active_map.clear();
        return;
    }

    if (!has_new_scene) {
        pump_texture_upload_queue();
        return;
    }

    release_bsp_resources();
    active_map_gl_ = scene.map_label;
    texture_upload_queue_ = std::move(textures);
    texture_upload_cursor_ = 0;

    // Upload the first small chunk immediately without holding state_mutex_;
    // remaining textures stream incrementally on subsequent frames to avoid ANRs.
    pump_texture_upload_queue();

    gpu_batches_.reserve(scene.batches.size());
    for (const auto& batch : scene.batches) {
        if (batch.vertices.size() < 3) continue;
        GpuBspBatch gpu{};
        gpu.texture_key = batch.texture_key;
        gpu.fallback_color = deterministic_color(batch.texture_key);
        gpu.masked = batch.masked;
        gpu.translucent = batch.translucent;
        gpu.two_sided = batch.two_sided;
        gpu.unlit = batch.unlit;
        gpu.modulated = batch.modulated;
        gpu.uvs_normalized = batch.uvs_normalized;
        gpu.vertex_count = static_cast<GLsizei>(batch.vertices.size());

        glGenVertexArrays(1, &gpu.vao);
        glGenBuffers(1, &gpu.vbo);
        glBindVertexArray(gpu.vao);
        glBindBuffer(GL_ARRAY_BUFFER, gpu.vbo);
        glBufferData(GL_ARRAY_BUFFER,
                     static_cast<GLsizeiptr>(batch.vertices.size() * sizeof(BspVertex)),
                     batch.vertices.data(), GL_STATIC_DRAW);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(BspVertex),
                              reinterpret_cast<void*>(offsetof(BspVertex, x)));
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, sizeof(BspVertex),
                              reinterpret_cast<void*>(offsetof(BspVertex, nx)));
        glEnableVertexAttribArray(2);
        glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, sizeof(BspVertex),
                              reinterpret_cast<void*>(offsetof(BspVertex, u)));

        std::vector<LineVertex> edges;
        edges.reserve(batch.vertices.size() * 2);
        const auto c = gpu.fallback_color;
        for (std::size_t i = 0; i + 2 < batch.vertices.size(); i += 3) {
            const auto& v0 = batch.vertices[i];
            const auto& v1 = batch.vertices[i + 1];
            const auto& v2 = batch.vertices[i + 2];
            push_line(edges, v0.x, v0.y, v0.z, v1.x, v1.y, v1.z, c[0], c[1], c[2], 0.90f);
            push_line(edges, v1.x, v1.y, v1.z, v2.x, v2.y, v2.z, c[0], c[1], c[2], 0.90f);
            push_line(edges, v2.x, v2.y, v2.z, v0.x, v0.y, v0.z, c[0], c[1], c[2], 0.90f);
        }
        gpu.wire_vertex_count = static_cast<GLsizei>(edges.size());
        glGenVertexArrays(1, &gpu.wire_vao);
        glGenBuffers(1, &gpu.wire_vbo);
        glBindVertexArray(gpu.wire_vao);
        glBindBuffer(GL_ARRAY_BUFFER, gpu.wire_vbo);
        glBufferData(GL_ARRAY_BUFFER,
                     static_cast<GLsizeiptr>(edges.size() * sizeof(LineVertex)),
                     edges.data(), GL_STATIC_DRAW);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(LineVertex), reinterpret_cast<void*>(0));
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(LineVertex),
                              reinterpret_cast<void*>(3 * sizeof(float)));

        gpu_batches_.push_back(std::move(gpu));
    }
    glBindVertexArray(0);

    {
        std::lock_guard<std::mutex> lock(state_mutex_);
        has_loaded_bsp_ = !gpu_batches_.empty();
        active_bounds_center_ = scene.bounds_center;
        active_bounds_radius_ = std::max(1.0f, scene.bounds_radius);
        sim_.load_world(&scene, &world);
        cached_hud_ = sim_.hud_snapshot(control_mode_);
        if (control_mode_ == ControlMode::Play) {
            telemetry_.pos_x = sim_.player_x();
            telemetry_.pos_y = sim_.player_y();
            telemetry_.pos_z = sim_.player_z();
            telemetry_.yaw_deg = sim_.player_yaw_deg();
            telemetry_.pitch_deg = sim_.player_pitch_deg();
        } else if (has_loaded_bsp_) {
            apply_frame_camera_locked(active_bounds_center_, active_bounds_radius_);
        }
        telemetry_.bsp_triangles = scene.triangle_count;
        telemetry_.bsp_batches = gpu_batches_.size();
        telemetry_.uploaded_textures = gpu_textures_.size();
        telemetry_.active_map = scene.map_label;
    }

    ENF_LOGI("Uploaded BSP '%s': %zu tris, %zu batches, %zu/%zu P8 textures uploaded (remaining=%zu)",
             scene.map_label.c_str(), scene.triangle_count, gpu_batches_.size(),
             gpu_textures_.size(),
             gpu_textures_.size() + (texture_upload_queue_.size() - texture_upload_cursor_),
             texture_upload_queue_.size() - texture_upload_cursor_);
}

CameraTelemetry Gles3Renderer::telemetry() const {
    std::lock_guard<std::mutex> lock(state_mutex_);
    return telemetry_;
}

SimHudTelemetry Gles3Renderer::hud_telemetry() const {
    std::lock_guard<std::mutex> lock(state_mutex_);
    return cached_hud_;
}

std::array<float, 16> Gles3Renderer::perspective(float fovy_rad, float aspect, float z_near, float z_far) noexcept {
    const float f = 1.0f / std::tan(fovy_rad * 0.5f);
    std::array<float, 16> m{};
    m[0] = f / aspect;
    m[5] = f;
    m[10] = (z_far + z_near) / (z_near - z_far);
    m[11] = -1.0f;
    m[14] = (2.0f * z_far * z_near) / (z_near - z_far);
    return m;
}

std::array<float, 16> Gles3Renderer::multiply(const std::array<float, 16>& a,
                                              const std::array<float, 16>& b) noexcept {
    std::array<float, 16> r{};
    for (int col = 0; col < 4; ++col) {
        for (int row = 0; row < 4; ++row) {
            r[col * 4 + row] =
                a[0 * 4 + row] * b[col * 4 + 0] +
                a[1 * 4 + row] * b[col * 4 + 1] +
                a[2 * 4 + row] * b[col * 4 + 2] +
                a[3 * 4 + row] * b[col * 4 + 3];
        }
    }
    return r;
}

std::array<float, 16> Gles3Renderer::translation(float x, float y, float z) noexcept {
    return {
        1, 0, 0, 0,
        0, 1, 0, 0,
        0, 0, 1, 0,
        x, y, z, 1
    };
}

std::array<float, 16> Gles3Renderer::rotation_x(float rad) noexcept {
    const float c = std::cos(rad);
    const float s = std::sin(rad);
    return {
        1, 0, 0, 0,
        0, c, s, 0,
        0, -s, c, 0,
        0, 0, 0, 1
    };
}

std::array<float, 16> Gles3Renderer::rotation_y(float rad) noexcept {
    const float c = std::cos(rad);
    const float s = std::sin(rad);
    return {
        c, 0, -s, 0,
        0, 1, 0, 0,
        s, 0, c, 0,
        0, 0, 0, 1
    };
}

void Gles3Renderer::on_draw_frame() {
    const std::int64_t now = now_nanos();
    float dt = static_cast<float>(now - last_frame_ns_) / 1'000'000'000.0f;
    last_frame_ns_ = now;
    dt = std::clamp(dt, 0.0f, 0.05f);

    // Perform GL buffer & incremental texture uploads WITHOUT holding state_mutex_
    // so UI-thread telemetry and input calls never stall (prevents ANRs).
    process_pending_scene();

    float pos_x = 0.0f, pos_y = 0.0f, pos_z = 0.0f, yaw_deg = 0.0f, pitch_deg = 0.0f;
    RenderMode mode = RenderMode::Textured;
    float bounds_radius = 10.0f;
    bool has_bsp = false;
    {
        std::lock_guard<std::mutex> lock(state_mutex_);
        has_bsp = has_loaded_bsp_;
        bounds_radius = active_bounds_radius_;
        mode = render_mode_;

        ++fps_frames_;
        const std::int64_t elapsed = now - fps_window_start_ns_;
        if (elapsed >= 500'000'000LL) {
            telemetry_.fps = static_cast<float>(fps_frames_) * 1'000'000'000.0f / static_cast<float>(elapsed);
            fps_frames_ = 0;
            fps_window_start_ns_ = now;
        }

        if (!paused_) {
            time_sec_ += dt;
        }
        if (pending_restart_sim_) {
            pending_restart_sim_ = false;
            sim_.reset();
        }
        if (control_mode_ == ControlMode::Play) {
            if (!paused_) {
                sim_.step_frame(dt, move_x_, move_y_, look_x_, look_y_, fire_held_, jump_held_, use_held_, speed_multiplier_);
            }
            telemetry_.pos_x = sim_.player_x();
            telemetry_.pos_y = sim_.player_y();
            telemetry_.pos_z = sim_.player_z();
            telemetry_.yaw_deg = sim_.player_yaw_deg();
            telemetry_.pitch_deg = sim_.player_pitch_deg();
        } else {
            // Spectator free-camera remains unrestricted even while scene animation is paused.
            telemetry_.yaw_deg += look_x_ * 105.0f * dt;
            while (telemetry_.yaw_deg > 180.0f) telemetry_.yaw_deg -= 360.0f;
            while (telemetry_.yaw_deg <= -180.0f) telemetry_.yaw_deg += 360.0f;
            // Dragging right joystick UP (look_y_ > 0) pitches camera UP cleanly.
            telemetry_.pitch_deg = std::clamp(telemetry_.pitch_deg + look_y_ * 88.0f * dt, -89.0f, 89.0f);

            const float yaw_rad = telemetry_.yaw_deg * kDegToRad;
            const float pitch_rad = telemetry_.pitch_deg * kDegToRad;
            const float sin_y = std::sin(yaw_rad);
            const float cos_y = std::cos(yaw_rad);
            const float sin_p = std::sin(pitch_rad);
            const float cos_p = std::cos(pitch_rad);

            const float base_speed = has_bsp ? std::clamp(bounds_radius * 0.65f, 6.5f, 36.0f) : 6.5f;
            const float move_speed = base_speed * speed_multiplier_;

            const float fwd_x = sin_y * cos_p;
            const float fwd_y = sin_p;
            const float fwd_z = -cos_y * cos_p;
            const float right_x = cos_y;
            const float right_z = sin_y;

            telemetry_.pos_x += (right_x * move_x_ + fwd_x * move_y_) * move_speed * dt;
            telemetry_.pos_y += (fwd_y * move_y_ + move_z_) * move_speed * dt;
            telemetry_.pos_z += (right_z * move_x_ + fwd_z * move_y_) * move_speed * dt;
        }
        cached_hud_ = sim_.hud_snapshot(control_mode_);
        sim_.build_overlay_lines(overlay_verts_);

        pos_x = telemetry_.pos_x;
        pos_y = telemetry_.pos_y;
        pos_z = telemetry_.pos_z;
        yaw_deg = telemetry_.yaw_deg;
        pitch_deg = telemetry_.pitch_deg;
    }

    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

    const float aspect = static_cast<float>(width_) / static_cast<float>(height_);
    const float z_far = has_bsp ? std::max(260.0f, bounds_radius * 6.0f) : 120.0f;
    const auto proj = perspective(58.0f * kDegToRad, aspect, 0.1f, z_far);
    const auto view = multiply(
        rotation_x(-pitch_deg * kDegToRad),
        multiply(rotation_y(yaw_deg * kDegToRad), translation(-pos_x, -pos_y, -pos_z))
    );
    const auto vp = multiply(proj, view);

    if (show_grid_ && line_program_ != 0) {
        glUseProgram(line_program_);
        glUniformMatrix4fv(line_mvp_loc_, 1, GL_FALSE, vp.data());
        glBindVertexArray(vao_grid_);
        glLineWidth(1.5f);
        glDrawArrays(GL_LINES, 0, grid_vertex_count_);
    }

    if (has_bsp) {
        if (mode == RenderMode::Wireframe) {
            if (line_program_ != 0) {
                glUseProgram(line_program_);
                glUniformMatrix4fv(line_mvp_loc_, 1, GL_FALSE, vp.data());
                glLineWidth(1.0f);
                for (const auto& batch : gpu_batches_) {
                    glBindVertexArray(batch.wire_vao);
                    glDrawArrays(GL_LINES, 0, batch.wire_vertex_count);
                }
            }
        } else if (bsp_program_ != 0) {
            glUseProgram(bsp_program_);
            glUniformMatrix4fv(bsp_mvp_loc_, 1, GL_FALSE, vp.data());
            glUniform3f(bsp_light_dir_loc_, 0.45f, 0.78f, 0.43f);
            glUniform1i(bsp_tex_loc_, 0);
            glUniform1f(bsp_fog_end_loc_, z_far);

            glActiveTexture(GL_TEXTURE0);
            auto resolve_gpu_tex = [&](const std::string& key) -> const GpuTexture* {
                if (key.empty() || key == "__untextured__") return nullptr;
                if (const auto it = gpu_textures_.find(key); it != gpu_textures_.end() && it->second.id != 0) {
                    return &it->second;
                }
                const std::size_t dot = key.rfind('.');
                const std::string bare = (dot == std::string::npos) ? key : key.substr(dot + 1);
                if (!bare.empty()) {
                    if (const auto bit = gpu_textures_by_bare_name_.find(bare);
                        bit != gpu_textures_by_bare_name_.end() && bit->second.id != 0) {
                        return &bit->second;
                    }
                }
                return nullptr;
            };

            auto draw_batch = [&](std::size_t batch_idx, const GpuBspBatch& batch) {
                if (batch.vao == 0 || batch.vertex_count < 3) {
                    return;
                }
                const GpuTexture* tex = resolve_gpu_tex(batch.texture_key);
                const bool is_modulated = batch.modulated || (tex != nullptr && tex->modulated);
                const bool is_translucent = !is_modulated && (batch.translucent || (tex != nullptr && tex->translucent));
                const bool is_unlit = batch.unlit || (tex != nullptr && tex->unlit);
                const bool is_masked = batch.masked || (tex != nullptr && tex->masked);
                const bool use_tex = (mode == RenderMode::Textured && tex != nullptr && tex->id != 0);
                if (use_tex) {
                    glBindTexture(GL_TEXTURE_2D, tex->id);
                    glUniform1i(bsp_use_tex_loc_, 1);
                    if (batch.uvs_normalized) {
                        glUniform2f(bsp_uv_scale_loc_, 1.0f, 1.0f);
                    } else {
                        glUniform2f(bsp_uv_scale_loc_,
                                    256.0f / static_cast<float>(std::max(1, tex->width)),
                                    256.0f / static_cast<float>(std::max(1, tex->height)));
                    }
                    glUniform1i(bsp_masked_loc_, is_masked ? 1 : 0);
                } else {
                    if (mode == RenderMode::Textured && texture_upload_cursor_ == 0 &&
                        texture_upload_queue_.empty() &&
                        batch.texture_key != "__untextured__" &&
                        failed_texture_keys_.find(batch.texture_key) == failed_texture_keys_.end()) {
                        log_texture_warning_throttled(active_map_gl_, batch_idx, batch.texture_key, "missing_or_unloaded");
                    }
                    glBindTexture(GL_TEXTURE_2D, default_tex_id_);
                    glUniform1i(bsp_use_tex_loc_, 0);
                    glUniform2f(bsp_uv_scale_loc_, 1.0f, 1.0f);
                    glUniform1i(bsp_masked_loc_, 0);
                }
                glUniform3f(bsp_base_color_loc_,
                            batch.fallback_color[0],
                            batch.fallback_color[1],
                            batch.fallback_color[2]);
                glUniform1f(bsp_alpha_loc_, is_translucent ? 0.68f : 1.0f);
                glUniform1i(bsp_unlit_loc_, is_unlit ? 1 : 0);
                glUniform1i(bsp_modulated_loc_, is_modulated ? 1 : 0);

                glBindVertexArray(batch.vao);
                glDrawArrays(GL_TRIANGLES, 0, batch.vertex_count);
            };

            // Pass 1: opaque and alpha-masked geometry
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            for (std::size_t i = 0; i < gpu_batches_.size(); ++i) {
                const GpuTexture* tex = resolve_gpu_tex(gpu_batches_[i].texture_key);
                const bool is_mod = gpu_batches_[i].modulated || (tex != nullptr && tex->modulated);
                const bool is_trans = !is_mod && (gpu_batches_[i].translucent || (tex != nullptr && tex->translucent));
                if (!is_mod && !is_trans) draw_batch(i, gpu_batches_[i]);
            }
            // Pass 2: translucent surfaces with depth writes disabled
            glDepthMask(GL_FALSE);
            for (std::size_t i = 0; i < gpu_batches_.size(); ++i) {
                const GpuTexture* tex = resolve_gpu_tex(gpu_batches_[i].texture_key);
                const bool is_mod = gpu_batches_[i].modulated || (tex != nullptr && tex->modulated);
                const bool is_trans = !is_mod && (gpu_batches_[i].translucent || (tex != nullptr && tex->translucent));
                if (is_trans) draw_batch(i, gpu_batches_[i]);
            }
            // Pass 3: modulated surfaces (PF_Modulated -> DST*SRC)
            glBlendFunc(GL_DST_COLOR, GL_SRC_COLOR);
            for (std::size_t i = 0; i < gpu_batches_.size(); ++i) {
                const GpuTexture* tex = resolve_gpu_tex(gpu_batches_[i].texture_key);
                if (gpu_batches_[i].modulated || (tex != nullptr && tex->modulated)) draw_batch(i, gpu_batches_[i]);
            }
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            glDepthMask(GL_TRUE);
            glBindTexture(GL_TEXTURE_2D, 0);
        }
    } else if (line_program_ != 0) {
        glUseProgram(line_program_);
        const auto rig_model = multiply(
            translation(0.0f, std::sin(time_sec_ * 1.4f) * 0.16f, 0.0f),
            rotation_y(time_sec_ * 0.55f)
        );
        const auto rig_mvp = multiply(vp, rig_model);
        glUniformMatrix4fv(line_mvp_loc_, 1, GL_FALSE, rig_mvp.data());
        glBindVertexArray(vao_rig_);
        glLineWidth(2.0f);
        glDrawArrays(GL_LINES, 0, rig_vertex_count_);
    }

    if (line_program_ != 0 && vao_overlay_ != 0 && !overlay_verts_.empty()) {
        glUseProgram(line_program_);
        glUniformMatrix4fv(line_mvp_loc_, 1, GL_FALSE, vp.data());
        glBindVertexArray(vao_overlay_);
        glBindBuffer(GL_ARRAY_BUFFER, vbo_overlay_);
        glBufferData(
            GL_ARRAY_BUFFER,
            static_cast<GLsizeiptr>(overlay_verts_.size() * sizeof(OverlayLineVertex)),
            overlay_verts_.data(),
            GL_DYNAMIC_DRAW
        );
        glLineWidth(2.2f);
        glDrawArrays(GL_LINES, 0, static_cast<GLsizei>(overlay_verts_.size()));
    }

    glBindVertexArray(0);
}

} // namespace enforcer
