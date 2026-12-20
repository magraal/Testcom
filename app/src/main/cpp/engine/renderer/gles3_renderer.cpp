#include "engine/renderer/gles3_renderer.hpp"

#include "engine/common/log.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <vector>

namespace enforcer {

namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kDegToRad = kPi / 180.0f;

constexpr const char* kVertexShaderSrc = R"(#version 300 es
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

constexpr const char* kFragmentShaderSrc = R"(#version 300 es
precision mediump float;
in vec4 vColor;
out vec4 fragColor;
void main() {
    fragColor = vColor;
}
)";

struct Vertex {
    float x, y, z;
    float r, g, b, a;
};

void push_line(std::vector<Vertex>& out,
               float x0, float y0, float z0,
               float x1, float y1, float z1,
               float r, float g, float b, float a) {
    out.push_back({x0, y0, z0, r, g, b, a});
    out.push_back({x1, y1, z1, r, g, b, a});
}

void push_box(std::vector<Vertex>& out,
              float hx, float hy, float hz,
              float cy,
              float r, float g, float b, float a) {
    const float y0 = cy - hy;
    const float y1 = cy + hy;
    // Bottom rectangle
    push_line(out, -hx, y0, -hz, hx, y0, -hz, r, g, b, a);
    push_line(out, hx, y0, -hz, hx, y0, hz, r, g, b, a);
    push_line(out, hx, y0, hz, -hx, y0, hz, r, g, b, a);
    push_line(out, -hx, y0, hz, -hx, y0, -hz, r, g, b, a);
    // Top rectangle
    push_line(out, -hx, y1, -hz, hx, y1, -hz, r, g, b, a);
    push_line(out, hx, y1, -hz, hx, y1, hz, r, g, b, a);
    push_line(out, hx, y1, hz, -hx, y1, hz, r, g, b, a);
    push_line(out, -hx, y1, hz, -hx, y1, -hz, r, g, b, a);
    // Vertical edges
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

void Gles3Renderer::release_gl_resources() noexcept {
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
    if (program_ != 0) {
        glDeleteProgram(program_);
        program_ = 0;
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

void Gles3Renderer::build_scene_buffers() {
    // Ground tactical grid + UE1 coordinate axes
    std::vector<Vertex> grid_verts;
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
    // RGB origin axes
    push_line(grid_verts, 0.0f, 0.02f, 0.0f, 3.0f, 0.02f, 0.0f, 1.0f, 0.36f, 0.42f, 0.95f);
    push_line(grid_verts, 0.0f, 0.02f, 0.0f, 0.0f, 3.0f, 0.0f, 0.29f, 0.87f, 0.50f, 0.95f);
    push_line(grid_verts, 0.0f, 0.02f, 0.0f, 0.0f, 0.02f, 3.0f, 0.22f, 0.88f, 1.00f, 0.95f);

    grid_vertex_count_ = static_cast<GLsizei>(grid_verts.size());
    glGenVertexArrays(1, &vao_grid_);
    glGenBuffers(1, &vbo_grid_);
    glBindVertexArray(vao_grid_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_grid_);
    glBufferData(GL_ARRAY_BUFFER, static_cast<GLsizeiptr>(grid_verts.size() * sizeof(Vertex)),
                 grid_verts.data(), GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(Vertex), reinterpret_cast<void*>(0));
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(Vertex), reinterpret_cast<void*>(3 * sizeof(float)));

    // Reference UE1 actor bounding volume rig (nested wireframe shells)
    std::vector<Vertex> rig_verts;
    push_box(rig_verts, 1.15f, 1.15f, 1.15f, 1.85f, 0.22f, 0.88f, 1.00f, 0.92f);
    push_box(rig_verts, 0.58f, 0.58f, 0.58f, 1.85f, 1.00f, 0.71f, 0.28f, 0.95f);
    // Diagonal brace cross-lines
    push_line(rig_verts, -1.15f, 0.70f, -1.15f, 1.15f, 3.00f, 1.15f, 0.22f, 0.88f, 1.00f, 0.35f);
    push_line(rig_verts, 1.15f, 0.70f, -1.15f, -1.15f, 3.00f, 1.15f, 0.22f, 0.88f, 1.00f, 0.35f);
    push_line(rig_verts, -1.15f, 0.70f, 1.15f, 1.15f, 3.00f, -1.15f, 0.22f, 0.88f, 1.00f, 0.35f);
    push_line(rig_verts, 1.15f, 0.70f, 1.15f, -1.15f, 3.00f, -1.15f, 0.22f, 0.88f, 1.00f, 0.35f);

    rig_vertex_count_ = static_cast<GLsizei>(rig_verts.size());
    glGenVertexArrays(1, &vao_rig_);
    glGenBuffers(1, &vbo_rig_);
    glBindVertexArray(vao_rig_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_rig_);
    glBufferData(GL_ARRAY_BUFFER, static_cast<GLsizeiptr>(rig_verts.size() * sizeof(Vertex)),
                 rig_verts.data(), GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(Vertex), reinterpret_cast<void*>(0));
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, sizeof(Vertex), reinterpret_cast<void*>(3 * sizeof(float)));

    glBindVertexArray(0);
}

void Gles3Renderer::on_surface_created() {
    release_gl_resources();
    glClearColor(0.039f, 0.059f, 0.078f, 1.0f);
    glEnable(GL_DEPTH_TEST);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);

    program_ = link_program(kVertexShaderSrc, kFragmentShaderSrc);
    if (program_ != 0) {
        mvp_loc_ = glGetUniformLocation(program_, "uMvp");
    }
    build_scene_buffers();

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

void Gles3Renderer::set_look_input(float yaw_delta, float pitch_delta) noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    look_x_ = std::clamp(yaw_delta, -1.0f, 1.0f);
    look_y_ = std::clamp(pitch_delta, -1.0f, 1.0f);
}

void Gles3Renderer::reset_camera() noexcept {
    std::lock_guard<std::mutex> lock(state_mutex_);
    telemetry_.pos_x = 0.0f;
    telemetry_.pos_y = 2.6f;
    telemetry_.pos_z = 8.4f;
    telemetry_.yaw_deg = 0.0f;
    telemetry_.pitch_deg = -16.0f;
}

CameraTelemetry Gles3Renderer::telemetry() const {
    std::lock_guard<std::mutex> lock(state_mutex_);
    return telemetry_;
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
    std::array<float, 16> m{
        1, 0, 0, 0,
        0, 1, 0, 0,
        0, 0, 1, 0,
        x, y, z, 1
    };
    return m;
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

    float pos_x, pos_y, pos_z, yaw_deg, pitch_deg;
    {
        std::lock_guard<std::mutex> lock(state_mutex_);
        ++fps_frames_;
        const std::int64_t elapsed = now - fps_window_start_ns_;
        if (elapsed >= 500'000'000LL) {
            telemetry_.fps = static_cast<float>(fps_frames_) * 1'000'000'000.0f / static_cast<float>(elapsed);
            fps_frames_ = 0;
            fps_window_start_ns_ = now;
        }

        if (!paused_) {
            time_sec_ += dt;
            telemetry_.yaw_deg += look_x_ * 95.0f * dt;
            telemetry_.pitch_deg = std::clamp(telemetry_.pitch_deg - look_y_ * 72.0f * dt, -75.0f, 75.0f);

            const float yaw_rad = telemetry_.yaw_deg * kDegToRad;
            const float sin_y = std::sin(yaw_rad);
            const float cos_y = std::cos(yaw_rad);
            constexpr float kMoveSpeed = 6.5f;

            telemetry_.pos_x += (move_x_ * cos_y + move_y_ * sin_y) * kMoveSpeed * dt;
            telemetry_.pos_z += (move_x_ * sin_y - move_y_ * cos_y) * kMoveSpeed * dt;
        }

        pos_x = telemetry_.pos_x;
        pos_y = telemetry_.pos_y;
        pos_z = telemetry_.pos_z;
        yaw_deg = telemetry_.yaw_deg;
        pitch_deg = telemetry_.pitch_deg;
    }

    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
    if (program_ == 0) {
        return;
    }

    const float aspect = static_cast<float>(width_) / static_cast<float>(height_);
    const auto proj = perspective(58.0f * kDegToRad, aspect, 0.1f, 120.0f);
    const auto view = multiply(
        rotation_x(-pitch_deg * kDegToRad),
        multiply(rotation_y(yaw_deg * kDegToRad), translation(-pos_x, -pos_y, -pos_z))
    );
    const auto vp = multiply(proj, view);

    glUseProgram(program_);

    if (show_grid_) {
        glUniformMatrix4fv(mvp_loc_, 1, GL_FALSE, vp.data());
        glBindVertexArray(vao_grid_);
        glLineWidth(1.5f);
        glDrawArrays(GL_LINES, 0, grid_vertex_count_);
    }

    const auto rig_model = multiply(
        translation(0.0f, std::sin(time_sec_ * 1.4f) * 0.16f, 0.0f),
        rotation_y(time_sec_ * 0.55f)
    );
    const auto rig_mvp = multiply(vp, rig_model);
    glUniformMatrix4fv(mvp_loc_, 1, GL_FALSE, rig_mvp.data());
    glBindVertexArray(vao_rig_);
    glLineWidth(2.0f);
    glDrawArrays(GL_LINES, 0, rig_vertex_count_);

    glBindVertexArray(0);
}

} // namespace enforcer
