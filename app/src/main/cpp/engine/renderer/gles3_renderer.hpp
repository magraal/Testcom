#pragma once

#include <GLES3/gl3.h>

#include <array>
#include <cstdint>
#include <mutex>
#include <string>

namespace enforcer {

struct CameraTelemetry {
    float pos_x = 0.0f;
    float pos_y = 2.6f;
    float pos_z = 8.4f;
    float yaw_deg = 0.0f;
    float pitch_deg = -16.0f;
    float fps = 0.0f;
    std::string gl_version;
    std::string gl_renderer;
    std::string gl_vendor;
};

/// OpenGL ES 3.0 tactical reference renderer driven by twin-stick camera input.
class Gles3Renderer final {
public:
    Gles3Renderer() = default;
    ~Gles3Renderer();

    Gles3Renderer(const Gles3Renderer&) = delete;
    Gles3Renderer& operator=(const Gles3Renderer&) = delete;

    void on_surface_created();
    void on_surface_changed(int width, int height);
    void on_draw_frame();

    void set_move_input(float strafe_x, float forward_y) noexcept;
    void set_look_input(float yaw_delta, float pitch_delta) noexcept;
    void set_show_grid(bool show) noexcept { show_grid_ = show; }
    void set_paused(bool paused) noexcept { paused_ = paused; }
    void reset_camera() noexcept;

    [[nodiscard]] CameraTelemetry telemetry() const;

private:
    static GLuint compile_shader(GLenum type, const char* source);
    static GLuint link_program(const char* vs_src, const char* fs_src);
    static std::array<float, 16> perspective(float fovy_rad, float aspect, float z_near, float z_far) noexcept;
    static std::array<float, 16> multiply(const std::array<float, 16>& a, const std::array<float, 16>& b) noexcept;
    static std::array<float, 16> rotation_y(float rad) noexcept;
    static std::array<float, 16> translation(float x, float y, float z) noexcept;
    static std::array<float, 16> rotation_x(float rad) noexcept;

    void build_scene_buffers();
    void release_gl_resources() noexcept;

    GLuint program_ = 0;
    GLint mvp_loc_ = -1;
    GLuint vao_grid_ = 0;
    GLuint vbo_grid_ = 0;
    GLsizei grid_vertex_count_ = 0;

    GLuint vao_rig_ = 0;
    GLuint vbo_rig_ = 0;
    GLsizei rig_vertex_count_ = 0;

    int width_ = 1;
    int height_ = 1;
    float time_sec_ = 0.0f;
    std::int64_t last_frame_ns_ = 0;
    int fps_frames_ = 0;
    std::int64_t fps_window_start_ns_ = 0;

    bool show_grid_ = true;
    bool paused_ = false;

    mutable std::mutex state_mutex_;
    float move_x_ = 0.0f;
    float move_y_ = 0.0f;
    float look_x_ = 0.0f;
    float look_y_ = 0.0f;
    CameraTelemetry telemetry_{};
};

} // namespace enforcer
