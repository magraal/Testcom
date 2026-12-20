#pragma once

#include "engine/ue1/ue1_bsp.hpp"
#include "engine/ue1/ue1_package.hpp"

#include <cstdint>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace enforcer {

enum class ControlMode : int {
    Spectator = 0,
    Play = 1,
};

enum class ActorCategory : int {
    LevelInfo = 0,
    GameInfo,
    PlayerStart,
    PawnEnemy,
    WeaponPickup,
    Trigger,
    Light,
    Brush,
    MeshProp,
    KeyPoint,
    SoundEmitter,
    StubUnscripted,
};

struct Ue1ActorRecord {
    std::int32_t export_index = -1;
    std::string object_name;
    std::string class_name;
    ActorCategory category = ActorCategory::StubUnscripted;
    Vec3f location_gl{};
    float rotation_yaw_deg = 0.0f;
    float rotation_pitch_deg = 0.0f;
    float rotation_roll_deg = 0.0f;
    float draw_scale = 1.0f;
    float collision_radius = 0.45f;
    float collision_height = 0.90f;
    std::string mesh_ref;
    std::string brush_ref;
    std::string texture_ref;
    std::string tag;
    std::string event;
    std::string group;
    bool hidden = false;
    bool collide_actors = false;
    bool block_actors = false;
    bool collide_world = false;
    bool is_stubbed = false;
    std::string title;
    std::string author;
    std::string default_game_type;
    bool has_zone_gravity = false;
    float zone_gravity_z = -14.84f;
};

struct Ue1LevelInfo {
    std::string title = "Enforcer Entry";
    std::string author = "MicroProse / UE1";
    std::string default_game_type = "Enforcer.EnforcerGame";
    std::string map_file;
    float gravity_gl = -14.84f;
    float time_seconds = 0.0f;
};

struct Ue1GameInfo {
    std::string game_class = "Enforcer.EnforcerGame";
    std::string default_player_class = "Enforcer.EnforcerPlayer";
    int max_health = 100;
    int max_armor = 100;
    int starting_ammo = 60;
    int lives = 3;
    float respawn_delay_sec = 2.0f;
};

struct Ue1WorldSnapshot {
    Ue1LevelInfo level_info{};
    Ue1GameInfo game_info{};
    std::vector<Ue1ActorRecord> actors;
    std::vector<std::string> stubbed_classes;
    std::vector<std::string> warnings;
};

/// Parses UE1 v69 actor/object exports with stubbed handlers for unsupported UnrealScript classes.
Ue1WorldSnapshot load_world_actors(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package* pkg,
    std::string_view map_label,
    const Vec3f& bounds_center = {},
    float world_scale = 1.0f / 64.0f
);

ActorCategory classify_actor_class(std::string_view class_name, std::string_view object_name);

} // namespace enforcer
