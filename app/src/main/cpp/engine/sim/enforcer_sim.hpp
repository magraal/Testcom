#pragma once

#include "engine/ue1/ue1_actors.hpp"
#include "engine/ue1/ue1_bsp.hpp"

#include <cstdint>
#include <string>
#include <vector>

namespace enforcer {

struct OverlayLineVertex {
    float x, y, z;
    float r, g, b, a;
};

struct SimHudTelemetry {
    int control_mode = 0;
    int health = 100;
    int max_health = 100;
    int armor = 25;
    int max_armor = 100;
    int ammo = 60;
    int max_ammo = 120;
    int score = 0;
    int alive_enemies = 0;
    int total_enemies = 0;
    int triggers_activated = 0;
    int total_triggers = 0;
    bool grounded = false;
    float muzzle_flash = 0.0f;
    float damage_flash = 0.0f;
    float recoil_kick = 0.0f;
    std::string active_message;
    std::string map_title;
    std::string game_class;
    std::uint64_t fixed_ticks = 0;
};

/// Fixed-timestep (60 Hz) gameplay simulation mirroring Kotlin EnforcerSimulation.
class EnforcerSimulation final {
public:
    static constexpr float kFixedDt = 1.0f / 60.0f;

    void load_world(const BspScene* scene, const Ue1WorldSnapshot* world);
    void clear_world();
    void reset();

    void queue_fire() noexcept { fire_queued_ = true; }
    void queue_jump() noexcept { jump_queued_ = true; }
    void queue_use() noexcept { use_queued_ = true; }

    void step_frame(
        float raw_dt,
        float move_x,
        float move_y,
        float look_x,
        float look_y,
        bool fire_held,
        bool jump_held,
        bool use_held,
        float speed_multiplier = 1.0f
    );

    [[nodiscard]] float player_x() const noexcept { return px_; }
    [[nodiscard]] float player_y() const noexcept { return py_; }
    [[nodiscard]] float player_z() const noexcept { return pz_; }
    [[nodiscard]] float player_yaw_deg() const noexcept { return yaw_deg_; }
    [[nodiscard]] float player_pitch_deg() const noexcept { return pitch_deg_; }
    [[nodiscard]] SimHudTelemetry hud_snapshot(ControlMode mode) const;

    void build_overlay_lines(std::vector<OverlayLineVertex>& out) const;

private:
    struct CollisionTri {
        float ax, ay, az, bx, by, bz, cx, cy, cz;
        float nx, ny, nz;
        float min_x, max_x, min_y, max_y, min_z, max_z;
    };

    struct SimEnemy {
        int id = 0;
        std::string name;
        float x = 0, y = 0, z = 0;
        float origin_x = 0, origin_z = 0;
        float radius = 0.45f, height = 1.2f;
        int health = 60, max_health = 60;
        float speed = 2.6f;
        float fire_cooldown = 1.5f;
        float hit_flash = 0.0f;
        float patrol_phase = 0.0f;
        bool alive = true;
    };

    struct SimPickup {
        int id = 0;
        int kind = 0; // 0 health, 1 armor, 2 ammo, 3 weapon
        std::string name;
        float x = 0, y = 0, z = 0;
        bool active = true;
        float respawn_timer = 0.0f;
    };

    struct SimTrigger {
        int id = 0;
        std::string event;
        float x = 0, y = 0, z = 0;
        float radius = 1.2f, height = 1.2f;
        bool activated = false;
        float pulse_timer = 0.0f;
    };

    struct SimProjectile {
        float x = 0, y = 0, z = 0;
        float vx = 0, vy = 0, vz = 0;
        bool from_player = true;
        float life = 2.0f;
        int damage = 25;
    };

    struct SimSpark {
        float x = 0, y = 0, z = 0;
        float life = 0.25f, max_life = 0.25f;
        bool enemy_hit = false;
    };

    void fixed_tick(float dt, float move_x, float move_y, bool fire_active, bool jump_active, bool use_active, float speed_mult);
    void resolve_player_collision();
    bool raycast_world(float ox, float oy, float oz, float dx, float dy, float dz, float max_dist, float& out_dist) const noexcept;
    void fire_player_weapon();
    void step_enemies(float dt);
    void step_projectiles(float dt);
    void show_message(const std::string& msg);

    bool has_world_ = false;
    std::vector<CollisionTri> tris_;
    Vec3f bounds_min_{-20.0f, -2.0f, -20.0f};
    Vec3f bounds_max_{20.0f, 12.0f, 20.0f};
    Vec3f bounds_center_{0.0f, 2.0f, 0.0f};

    Ue1WorldSnapshot cached_world_{};
    bool has_cached_world_ = false;

    float px_ = 0.0f, py_ = 2.0f, pz_ = 6.0f;
    float vx_ = 0.0f, vy_ = 0.0f, vz_ = 0.0f;
    float yaw_deg_ = 0.0f, pitch_deg_ = 0.0f;
    float radius_ = 0.42f, foot_height_ = 1.15f;
    bool grounded_ = false;
    float coyote_timer_ = 0.0f;
    int health_ = 100, max_health_ = 100;
    int armor_ = 25, max_armor_ = 100;
    int ammo_ = 60, max_ammo_ = 120;
    int score_ = 0;
    float fire_cooldown_ = 0.0f;
    float muzzle_flash_ = 0.0f;
    float damage_flash_ = 0.0f;
    float recoil_kick_ = 0.0f;
    float accumulator_ = 0.0f;
    float elapsed_ = 0.0f;
    std::string active_message_;
    float message_timer_ = 0.0f;
    bool fire_queued_ = false;
    bool jump_queued_ = false;
    bool use_queued_ = false;
    std::uint64_t fixed_ticks_ = 0;

    std::vector<Vec3f> spawn_markers_;
    std::vector<SimEnemy> enemies_;
    std::vector<SimPickup> pickups_;
    std::vector<SimTrigger> triggers_;
    std::vector<SimProjectile> projectiles_;
    std::vector<SimSpark> sparks_;
};

} // namespace enforcer
