#pragma once

#include "engine/sim/enforcer_sim.hpp"
#include "engine/ue1/ue1_actors.hpp"
#include "engine/ue1/ue1_bsp.hpp"
#include "engine/ue1/ue1_texture.hpp"

#include <GLES3/gl3.h>

#include <array>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace enforcer {

enum class RenderMode : int {
    Textured = 0,
    SolidLit = 1,
    Wireframe = 2,
};

struct CameraTelemetry {
    float pos_x = 0.0f;
    float pos_y = 2.6f;
    float pos_z = 8.4f;
    float yaw_deg = 0.0f;
    float pitch_deg = -16.0f;
    float fps = 0.0f;
    std::size_t bsp_triangles = 0;
    std::size_t bsp_batches = 0;
    std::size_t uploaded_textures = 0;
    int render_mode = 0;
    std::string active_map;
    std::string gl_version;
    std::string gl_renderer;
    std::string gl_vendor;
};

/// OpenGL ES 3.0 tactical reference & UE1 BSP textured material renderer.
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
    void set_vertical_input(float up_down_z) noexcept;
    void set_look_input(float yaw_delta, float pitch_delta) noexcept;
    void set_speed_multiplier(float multiplier) noexcept;
    void set_show_grid(bool show) noexcept { show_grid_ = show; }
    void set_paused(bool paused) noexcept { paused_ = paused; }
    void set_render_mode(RenderMode mode) noexcept;
    void set_control_mode(ControlMode mode) noexcept;
    void set_action_inputs(bool fire_held, bool jump_held, bool use_held) noexcept;
    void queue_action_pulse(bool fire, bool jump, bool use) noexcept;
    void restart_simulation() noexcept;
    void reset_camera() noexcept;
    void frame_camera_to_bounds(const Vec3f& center, float radius) noexcept;

    /// Queues a parsed UE1 UModel BSP scene, optional decoded P8 textures, and actor world for upload on the GL thread.
    void set_bsp_scene(BspScene scene, std::vector<Ue1DecodedTexture> textures, Ue1WorldSnapshot world = {});
    void clear_bsp_scene();

    [[nodiscard]] CameraTelemetry telemetry() const;
    [[nodiscard]] SimHudTelemetry hud_telemetry() const;

private:
    struct GpuTexture {
        GLuint id = 0;
        std::int32_t width = 256;
        std::int32_t height = 256;
        bool masked = false;
        bool no_smooth = false;
        bool modulated = false;
        bool translucent = false;
        bool unlit = false;
        bool two_sided = false;
    };

    struct GpuBspBatch {
        GLuint vao = 0;
        GLuint vbo = 0;
        GLuint wire_vao = 0;
        GLuint wire_vbo = 0;
        GLsizei vertex_count = 0;
        GLsizei wire_vertex_count = 0;
        std::string texture_key;
        std::array<float, 3> fallback_color{0.58f, 0.68f, 0.78f};
        bool masked = false;
        bool translucent = false;
        bool two_sided = false;
        bool unlit = false;
        bool modulated = false;
        bool uvs_normalized = false;
    };

    static GLuint compile_shader(GLenum type, const char* source);
    static GLuint link_program(const char* vs_src, const char* fs_src);
    static std::array<float, 16> perspective(float fovy_rad, float aspect, float z_near, float z_far) noexcept;
    static std::array<float, 16> multiply(const std::array<float, 16>& a, const std::array<float, 16>& b) noexcept;
    static std::array<float, 16> rotation_y(float rad) noexcept;
    static std::array<float, 16> translation(float x, float y, float z) noexcept;
    static std::array<float, 16> rotation_x(float rad) noexcept;
    static std::array<float, 3> deterministic_color(const std::string& key) noexcept;

    void build_scene_buffers();
    void create_default_texture() noexcept;
    bool upload_texture_safe(const Ue1DecodedTexture* tex, std::string_view map_label) noexcept;
    void log_texture_warning_throttled(std::string_view map_label,
                                       std::size_t batch_index,
                                       std::string_view texture_key,
                                       const char* reason) noexcept;
    void release_bsp_resources() noexcept;
    void release_gl_resources() noexcept;
    void process_pending_scene();
    void pump_texture_upload_queue() noexcept;
    void apply_frame_camera_locked(const Vec3f& center, float radius) noexcept;

    GLuint line_program_ = 0;
    GLint line_mvp_loc_ = -1;

    GLuint bsp_program_ = 0;
    GLint bsp_mvp_loc_ = -1;
    GLint bsp_uv_scale_loc_ = -1;
    GLint bsp_use_tex_loc_ = -1;
    GLint bsp_tex_loc_ = -1;
    GLint bsp_base_color_loc_ = -1;
    GLint bsp_light_dir_loc_ = -1;
    GLint bsp_masked_loc_ = -1;
    GLint bsp_alpha_loc_ = -1;
    GLint bsp_fog_end_loc_ = -1;
    GLint bsp_unlit_loc_ = -1;
    GLint bsp_modulated_loc_ = -1;

    GLuint vao_grid_ = 0;
    GLuint vbo_grid_ = 0;
    GLsizei grid_vertex_count_ = 0;

    GLuint vao_rig_ = 0;
    GLuint vbo_rig_ = 0;
    GLsizei rig_vertex_count_ = 0;

    GLuint vao_overlay_ = 0;
    GLuint vbo_overlay_ = 0;
    std::vector<OverlayLineVertex> overlay_verts_;

    std::vector<GpuBspBatch> gpu_batches_;
    std::unordered_map<std::string, GpuTexture> gpu_textures_;
    std::unordered_map<std::string, GpuTexture> gpu_textures_by_bare_name_;
    std::vector<Ue1DecodedTexture> texture_upload_queue_;
    std::size_t texture_upload_cursor_ = 0;
    std::unordered_set<std::string> failed_texture_keys_;
    std::unordered_set<std::string> warned_texture_keys_;
    int texture_warn_count_ = 0;
    std::string active_map_gl_;
    GLuint default_tex_id_ = 0;
    bool has_loaded_bsp_ = false;
    Vec3f active_bounds_center_{};
    float active_bounds_radius_ = 10.0f;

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
    float move_z_ = 0.0f;
    float look_x_ = 0.0f;
    float look_y_ = 0.0f;
    float speed_multiplier_ = 1.0f;
    bool fire_held_ = false;
    bool jump_held_ = false;
    bool use_held_ = false;
    bool pending_restart_sim_ = false;
    ControlMode control_mode_ = ControlMode::Play;
    RenderMode render_mode_ = RenderMode::Textured;

    EnforcerSimulation sim_{};
    SimHudTelemetry cached_hud_{};

    bool pending_clear_bsp_ = false;
    bool has_pending_bsp_ = false;
    BspScene pending_scene_{};
    std::vector<Ue1DecodedTexture> pending_textures_;
    Ue1WorldSnapshot pending_world_{};

    CameraTelemetry telemetry_{};
};

} // namespace enforcer
