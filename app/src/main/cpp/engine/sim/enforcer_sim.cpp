#include "engine/sim/enforcer_sim.hpp"

#include <algorithm>
#include <cmath>
#include <limits>

namespace enforcer {

namespace {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kDegToRad = kPi / 180.0f;
constexpr float kMaxFrameDt = 0.05f;
constexpr int kMaxSubsteps = 4;
constexpr std::size_t kMaxCollisionTris = 24000;
constexpr std::size_t kMaxProjectiles = 96;
constexpr float kBaseWalkSpeed = 7.2f;
constexpr float kJumpVelocity = 6.8f;
constexpr float kFireCooldown = 0.16f;
constexpr float kProjectileSpeed = 36.0f;

std::string to_lower_ascii(const std::string& s) {
    std::string out = s;
    for (char& c : out) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return out;
}

void push_line(std::vector<OverlayLineVertex>& out,
               float x0, float y0, float z0,
               float x1, float y1, float z1,
               float r, float g, float b, float a) {
    out.push_back({x0, y0, z0, r, g, b, a});
    out.push_back({x1, y1, z1, r, g, b, a});
}

void push_box(std::vector<OverlayLineVertex>& out,
              float cx, float cy, float cz,
              float hx, float hy, float hz,
              float r, float g, float b, float a) {
    const float y0 = cy - hy;
    const float y1 = cy + hy;
    push_line(out, cx - hx, y0, cz - hz, cx + hx, y0, cz - hz, r, g, b, a);
    push_line(out, cx + hx, y0, cz - hz, cx + hx, y0, cz + hz, r, g, b, a);
    push_line(out, cx + hx, y0, cz + hz, cx - hx, y0, cz + hz, r, g, b, a);
    push_line(out, cx - hx, y0, cz + hz, cx - hx, y0, cz - hz, r, g, b, a);
    push_line(out, cx - hx, y1, cz - hz, cx + hx, y1, cz - hz, r, g, b, a);
    push_line(out, cx + hx, y1, cz - hz, cx + hx, y1, cz + hz, r, g, b, a);
    push_line(out, cx + hx, y1, cz + hz, cx - hx, y1, cz + hz, r, g, b, a);
    push_line(out, cx - hx, y1, cz + hz, cx - hx, y1, cz - hz, r, g, b, a);
    push_line(out, cx - hx, y0, cz - hz, cx - hx, y1, cz - hz, r, g, b, a);
    push_line(out, cx + hx, y0, cz - hz, cx + hx, y1, cz - hz, r, g, b, a);
    push_line(out, cx + hx, y0, cz + hz, cx + hx, y1, cz + hz, r, g, b, a);
    push_line(out, cx - hx, y0, cz + hz, cx - hx, y1, cz + hz, r, g, b, a);
}

void closest_point_on_tri(float px, float py, float pz,
                          float ax, float ay, float az,
                          float bx, float by, float bz,
                          float cx, float cy, float cz,
                          float& ox, float& oy, float& oz) noexcept {
    const float abx = bx - ax, aby = by - ay, abz = bz - az;
    const float acx = cx - ax, acy = cy - ay, acz = cz - az;
    const float apx = px - ax, apy = py - ay, apz = pz - az;

    const float d1 = abx * apx + aby * apy + abz * apz;
    const float d2 = acx * apx + acy * apy + acz * apz;
    if (d1 <= 0.0f && d2 <= 0.0f) { ox = ax; oy = ay; oz = az; return; }

    const float bpx = px - bx, bpy = py - by, bpz = pz - bz;
    const float d3 = abx * bpx + aby * bpy + abz * bpz;
    const float d4 = acx * bpx + acy * bpy + acz * bpz;
    if (d3 >= 0.0f && d4 <= d3) { ox = bx; oy = by; oz = bz; return; }

    const float vc = d1 * d4 - d3 * d2;
    if (vc <= 0.0f && d1 >= 0.0f && d3 <= 0.0f) {
        const float v = d1 / (d1 - d3);
        ox = ax + v * abx; oy = ay + v * aby; oz = az + v * abz;
        return;
    }

    const float cpx = px - cx, cpy = py - cy, cpz = pz - cz;
    const float d5 = abx * cpx + aby * cpy + abz * cpz;
    const float d6 = acx * cpx + acy * cpy + acz * cpz;
    if (d6 >= 0.0f && d5 <= d6) { ox = cx; oy = cy; oz = cz; return; }

    const float vb = d5 * d2 - d1 * d6;
    if (vb <= 0.0f && d2 >= 0.0f && d6 <= 0.0f) {
        const float w = d2 / (d2 - d6);
        ox = ax + w * acx; oy = ay + w * acy; oz = az + w * acz;
        return;
    }

    const float va = d3 * d6 - d5 * d4;
    if (va <= 0.0f && (d4 - d3) >= 0.0f && (d5 - d6) >= 0.0f) {
        const float w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
        ox = bx + w * (cx - bx); oy = by + w * (cy - by); oz = bz + w * (cz - bz);
        return;
    }

    const float denom = 1.0f / (va + vb + vc);
    const float v = vb * denom;
    const float w = vc * denom;
    ox = ax + abx * v + acx * w;
    oy = ay + aby * v + acy * w;
    oz = az + abz * v + acz * w;
}

} // namespace

void EnforcerSimulation::load_world(const BspScene* scene, const Ue1WorldSnapshot* world) {
    tris_.clear();
    has_world_ = false;
    if (scene != nullptr && !scene->batches.empty()) {
        bounds_min_ = scene->bounds_min;
        bounds_max_ = scene->bounds_max;
        bounds_center_ = scene->bounds_center;
        tris_.reserve(std::min(scene->triangle_count, kMaxCollisionTris));
        for (const auto& batch : scene->batches) {
            if (batch.translucent && batch.modulated) continue;
            const auto& v = batch.vertices;
            for (std::size_t i = 0; i + 2 < v.size() && tris_.size() < kMaxCollisionTris; i += 3) {
                const auto& a = v[i];
                const auto& b = v[i + 1];
                const auto& c = v[i + 2];
                const float e1x = b.x - a.x, e1y = b.y - a.y, e1z = b.z - a.z;
                const float e2x = c.x - a.x, e2y = c.y - a.y, e2z = c.z - a.z;
                const float nx = e1y * e2z - e1z * e2y;
                const float ny = e1z * e2x - e1x * e2z;
                const float nz = e1x * e2y - e1y * e2x;
                const float len = std::sqrt(nx * nx + ny * ny + nz * nz);
                if (len > 1e-4f) {
                    tris_.push_back({
                        a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z,
                        nx / len, ny / len, nz / len,
                        std::min({a.x, b.x, c.x}), std::max({a.x, b.x, c.x}),
                        std::min({a.y, b.y, c.y}), std::max({a.y, b.y, c.y}),
                        std::min({a.z, b.z, c.z}), std::max({a.z, b.z, c.z})
                    });
                }
            }
        }
        has_world_ = !tris_.empty();
    }

    if (world != nullptr) {
        cached_world_ = *world;
        has_cached_world_ = true;
    } else {
        cached_world_ = Ue1WorldSnapshot{};
        has_cached_world_ = false;
    }
    reset();
}

void EnforcerSimulation::clear_world() {
    tris_.clear();
    has_world_ = false;
    has_cached_world_ = false;
    cached_world_ = Ue1WorldSnapshot{};
    spawn_markers_.clear();
    enemies_.clear();
    pickups_.clear();
    triggers_.clear();
    projectiles_.clear();
    sparks_.clear();
    bounds_min_ = {-20.0f, -2.0f, -20.0f};
    bounds_max_ = {20.0f, 12.0f, 20.0f};
    bounds_center_ = {0.0f, 2.0f, 0.0f};
    px_ = 0.0f; py_ = 1.6f; pz_ = 6.0f;
    vx_ = vy_ = vz_ = 0.0f;
    yaw_deg_ = pitch_deg_ = 0.0f;
    active_message_.clear();
    message_timer_ = 0.0f;
    fixed_ticks_ = 0;
}

void EnforcerSimulation::reset() {
    spawn_markers_.clear();
    enemies_.clear();
    pickups_.clear();
    triggers_.clear();
    projectiles_.clear();
    sparks_.clear();
    accumulator_ = 0.0f;
    elapsed_ = 0.0f;
    fire_queued_ = jump_queued_ = use_queued_ = false;
    fixed_ticks_ = 0;

    float sx = bounds_center_.x;
    float sy = bounds_min_.y + 3.2f;
    float sz = bounds_center_.z + 2.0f;
    float syaw = 0.0f;
    bool found_start = false;

    int next_id = 1;
    if (has_cached_world_) {
        for (const auto& a : cached_world_.actors) {
            if (a.category == ActorCategory::PlayerStart) {
                spawn_markers_.push_back(a.location_gl);
                if (!found_start) {
                    found_start = true;
                    sx = a.location_gl.x;
                    sy = a.location_gl.y + 1.25f;
                    sz = a.location_gl.z;
                    syaw = a.rotation_yaw_deg;
                }
            } else if (a.category == ActorCategory::PawnEnemy) {
                SimEnemy e{};
                e.id = next_id++;
                e.name = a.object_name;
                e.x = a.location_gl.x;
                e.y = a.location_gl.y + 0.9f;
                e.z = a.location_gl.z;
                e.origin_x = e.x;
                e.origin_z = e.z;
                e.radius = std::clamp(a.collision_radius, 0.32f, 1.4f);
                e.height = std::clamp(a.collision_height, 0.6f, 2.2f);
                e.fire_cooldown = 1.2f + static_cast<float>(e.id % 5) * 0.45f;
                e.patrol_phase = static_cast<float>(e.id) * 1.1f;
                enemies_.push_back(std::move(e));
            } else if (a.category == ActorCategory::WeaponPickup) {
                SimPickup p{};
                p.id = next_id++;
                p.name = a.object_name;
                p.x = a.location_gl.x;
                p.y = a.location_gl.y + 0.4f;
                p.z = a.location_gl.z;
                const std::string lower = to_lower_ascii(a.class_name + " " + a.object_name);
                if (lower.find("health") != std::string::npos || lower.find("med") != std::string::npos) p.kind = 0;
                else if (lower.find("armor") != std::string::npos || lower.find("shield") != std::string::npos) p.kind = 1;
                else if (lower.find("ammo") != std::string::npos || lower.find("cell") != std::string::npos) p.kind = 2;
                else p.kind = 3;
                pickups_.push_back(std::move(p));
            } else if (a.category == ActorCategory::Trigger) {
                SimTrigger t{};
                t.id = next_id++;
                t.event = a.event.empty() ? a.object_name : a.event;
                t.x = a.location_gl.x;
                t.y = a.location_gl.y;
                t.z = a.location_gl.z;
                t.radius = std::clamp(a.collision_radius, 0.8f, 4.0f);
                t.height = std::clamp(a.collision_height, 0.8f, 4.0f);
                triggers_.push_back(std::move(t));
            }
        }
    }

    if (!found_start && has_world_) {
        float dist = 0.0f;
        if (raycast_world(bounds_center_.x, bounds_max_.y + 2.0f, bounds_center_.z, 0.0f, -1.0f, 0.0f,
                          (bounds_max_.y - bounds_min_.y) + 8.0f, dist)) {
            sx = bounds_center_.x;
            sy = (bounds_max_.y + 2.0f) - dist + 1.35f;
            sz = bounds_center_.z;
        }
    }

    px_ = sx; py_ = sy; pz_ = sz;
    vx_ = vy_ = vz_ = 0.0f;
    yaw_deg_ = syaw;
    pitch_deg_ = 0.0f;
    grounded_ = false;
    coyote_timer_ = 0.0f;
    max_health_ = has_cached_world_ ? cached_world_.game_info.max_health : 100;
    health_ = max_health_;
    max_armor_ = has_cached_world_ ? cached_world_.game_info.max_armor : 100;
    armor_ = 25;
    ammo_ = has_cached_world_ ? cached_world_.game_info.starting_ammo : 60;
    max_ammo_ = ammo_ * 2;
    score_ = 0;
    fire_cooldown_ = muzzle_flash_ = damage_flash_ = recoil_kick_ = 0.0f;
    show_message(found_start ? "Spawned at PlayerStart" : "Spawned at level center");
}

void EnforcerSimulation::show_message(const std::string& msg) {
    active_message_ = msg;
    message_timer_ = 2.6f;
}

void EnforcerSimulation::step_frame(
    float raw_dt,
    float move_x,
    float move_y,
    float look_x,
    float look_y,
    bool fire_held,
    bool jump_held,
    bool use_held,
    float speed_multiplier
) {
    const float clamped_dt = std::clamp(raw_dt, 0.0f, kMaxFrameDt);
    yaw_deg_ += std::clamp(look_x, -1.0f, 1.0f) * 105.0f * clamped_dt;
    while (yaw_deg_ > 180.0f) yaw_deg_ -= 360.0f;
    while (yaw_deg_ <= -180.0f) yaw_deg_ += 360.0f;
    pitch_deg_ = std::clamp(pitch_deg_ + std::clamp(look_y, -1.0f, 1.0f) * 88.0f * clamped_dt, -89.0f, 89.0f);

    accumulator_ += clamped_dt;
    int substeps = 0;
    while (accumulator_ >= kFixedDt && substeps < kMaxSubsteps) {
        fixed_tick(kFixedDt,
                   std::clamp(move_x, -1.0f, 1.0f),
                   std::clamp(move_y, -1.0f, 1.0f),
                   fire_held || fire_queued_,
                   jump_held || jump_queued_,
                   use_held || use_queued_,
                   std::clamp(speed_multiplier, 0.5f, 3.0f));
        fire_queued_ = jump_queued_ = use_queued_ = false;
        accumulator_ -= kFixedDt;
        ++substeps;
        ++fixed_ticks_;
    }
}

void EnforcerSimulation::fixed_tick(
    float dt, float move_x, float move_y,
    bool fire_active, bool jump_active, bool use_active, float speed_mult
) {
    elapsed_ += dt;
    if (message_timer_ > 0.0f) {
        message_timer_ = std::max(0.0f, message_timer_ - dt);
        if (message_timer_ == 0.0f) active_message_.clear();
    }
    fire_cooldown_ = std::max(0.0f, fire_cooldown_ - dt);
    muzzle_flash_ = std::max(0.0f, muzzle_flash_ - dt * 8.0f);
    damage_flash_ = std::max(0.0f, damage_flash_ - dt * 3.5f);
    recoil_kick_ = std::max(0.0f, recoil_kick_ - dt * 6.0f);
    coyote_timer_ = grounded_ ? 0.12f : std::max(0.0f, coyote_timer_ - dt);

    const float yaw_rad = yaw_deg_ * kDegToRad;
    const float sin_y = std::sin(yaw_rad);
    const float cos_y = std::cos(yaw_rad);
    const float move_speed = kBaseWalkSpeed * speed_mult;
    const float wish_x = (cos_y * move_x + sin_y * move_y) * move_speed;
    const float wish_z = (sin_y * move_x - cos_y * move_y) * move_speed;
    const float blend = std::clamp((grounded_ ? 14.0f : 4.5f) * dt, 0.0f, 1.0f);
    vx_ += (wish_x - vx_) * blend;
    vz_ += (wish_z - vz_) * blend;

    if (jump_active && coyote_timer_ > 0.0f) {
        vy_ = kJumpVelocity;
        grounded_ = false;
        coyote_timer_ = 0.0f;
    }
    const float gravity = has_cached_world_ ? cached_world_.level_info.gravity_gl : -14.84f;
    vy_ = std::max(-42.0f, vy_ + gravity * dt);

    px_ += vx_ * dt;
    py_ += vy_ * dt;
    pz_ += vz_ * dt;
    resolve_player_collision();

    if (fire_active && fire_cooldown_ <= 0.0f) fire_player_weapon();

    for (auto& t : triggers_) {
        if (t.pulse_timer > 0.0f) t.pulse_timer = std::max(0.0f, t.pulse_timer - dt);
        const float dx = px_ - t.x;
        const float dy = (py_ - 0.4f) - t.y;
        const float dz = pz_ - t.z;
        const float dist_sq = dx * dx + dz * dz;
        const float range = t.radius + 1.1f;
        if (dist_sq <= range * range && std::fabs(dy) <= t.height + 1.6f) {
            if (use_active || dist_sq <= t.radius * t.radius) {
                if (!t.activated || use_active) {
                    t.activated = true;
                    t.pulse_timer = 0.8f;
                    show_message("Triggered: " + t.event);
                }
            }
        }
    }

    for (auto& p : pickups_) {
        if (!p.active) {
            p.respawn_timer -= dt;
            if (p.respawn_timer <= 0.0f) p.active = true;
            continue;
        }
        const float dx = px_ - p.x;
        const float dy = (py_ - 0.5f) - p.y;
        const float dz = pz_ - p.z;
        if (dx * dx + dy * dy + dz * dz <= 1.65f * 1.65f) {
            bool taken = false;
            if (p.kind == 0 && health_ < max_health_) { health_ = std::min(max_health_, health_ + 25); show_message("+25 Health"); taken = true; }
            else if (p.kind == 1 && armor_ < max_armor_) { armor_ = std::min(max_armor_, armor_ + 25); show_message("+25 Armor"); taken = true; }
            else if (p.kind == 2 && ammo_ < max_ammo_) { ammo_ = std::min(max_ammo_, ammo_ + 24); show_message("+24 Plasma"); taken = true; }
            else if (p.kind == 3) { ammo_ = std::min(max_ammo_, ammo_ + 30); score_ += 50; show_message("Weapon: " + p.name); taken = true; }
            if (taken) { p.active = false; p.respawn_timer = 18.0f; }
        }
    }

    step_enemies(dt);
    step_projectiles(dt);
    for (std::size_t i = sparks_.size(); i-- > 0;) {
        sparks_[i].life -= dt;
        if (sparks_[i].life <= 0.0f) sparks_.erase(sparks_.begin() + static_cast<std::ptrdiff_t>(i));
    }
}

void EnforcerSimulation::fire_player_weapon() {
    if (ammo_ <= 0) {
        fire_cooldown_ = 0.35f;
        ammo_ = 15;
        show_message("Out of ammo — recharging");
        return;
    }
    --ammo_;
    fire_cooldown_ = kFireCooldown;
    muzzle_flash_ = 1.0f;
    recoil_kick_ = 1.0f;

    const float yr = yaw_deg_ * kDegToRad;
    const float pr = pitch_deg_ * kDegToRad;
    const float dx = std::sin(yr) * std::cos(pr);
    const float dy = std::sin(pr);
    const float dz = -std::cos(yr) * std::cos(pr);
    const float rx = std::cos(yr);
    const float rz = std::sin(yr);

    projectiles_.push_back({
        px_ + rx * 0.16f + dx * 0.45f,
        py_ - 0.10f + dy * 0.45f,
        pz_ + rz * 0.16f + dz * 0.45f,
        dx * kProjectileSpeed, dy * kProjectileSpeed, dz * kProjectileSpeed,
        true, 2.4f, 25
    });
    if (projectiles_.size() > kMaxProjectiles) projectiles_.erase(projectiles_.begin());
}

void EnforcerSimulation::step_enemies(float dt) {
    for (auto& e : enemies_) {
        if (!e.alive) continue;
        e.hit_flash = std::max(0.0f, e.hit_flash - dt * 5.0f);
        e.fire_cooldown = std::max(0.0f, e.fire_cooldown - dt);
        e.patrol_phase += dt;

        const float dx = px_ - e.x;
        const float dy = (py_ - 0.25f) - (e.y + e.height * 0.3f);
        const float dz = pz_ - e.z;
        const float dist = std::sqrt(dx * dx + dz * dz);
        if (dist < 28.0f && dist > 0.01f) {
            float hit_d = 0.0f;
            const bool blocked = has_world_ && raycast_world(
                e.x, e.y + e.height * 0.3f, e.z,
                dx / dist, dy / std::max(dist, 0.1f), dz / dist,
                dist, hit_d
            );
            if (!blocked && dist > 4.5f) {
                e.x += (dx / dist) * e.speed * dt;
                e.z += (dz / dist) * e.speed * dt;
            }
            if (!blocked && e.fire_cooldown <= 0.0f) {
                e.fire_cooldown = 1.9f;
                const float full = std::max(0.1f, std::sqrt(dx * dx + dy * dy + dz * dz));
                projectiles_.push_back({
                    e.x + (dx / full) * (e.radius + 0.25f),
                    e.y + e.height * 0.3f,
                    e.z + (dz / full) * (e.radius + 0.25f),
                    (dx / full) * (kProjectileSpeed * 0.55f),
                    (dy / full) * (kProjectileSpeed * 0.55f),
                    (dz / full) * (kProjectileSpeed * 0.55f),
                    false, 2.6f, 10
                });
            }
        } else {
            e.x = e.origin_x + std::sin(e.patrol_phase * 0.7f) * 1.4f;
            e.z = e.origin_z + std::cos(e.patrol_phase * 0.5f) * 1.4f;
        }
    }
}

void EnforcerSimulation::step_projectiles(float dt) {
    for (std::size_t i = projectiles_.size(); i-- > 0;) {
        auto& p = projectiles_[i];
        p.life -= dt;
        if (p.life <= 0.0f) {
            projectiles_.erase(projectiles_.begin() + static_cast<std::ptrdiff_t>(i));
            continue;
        }
        const float sx = p.vx * dt, sy = p.vy * dt, sz = p.vz * dt;
        const float slen = std::sqrt(sx * sx + sy * sy + sz * sz);
        bool remove = false;
        float hit_d = 0.0f;
        if (has_world_ && slen > 1e-4f && raycast_world(p.x, p.y, p.z, sx / slen, sy / slen, sz / slen, slen, hit_d)) {
            sparks_.push_back({p.x + (sx / slen) * hit_d, p.y + (sy / slen) * hit_d, p.z + (sz / slen) * hit_d, 0.28f, 0.28f, false});
            remove = true;
        }
        if (!remove) {
            p.x += sx; p.y += sy; p.z += sz;
            if (p.from_player) {
                for (auto& e : enemies_) {
                    if (!e.alive) continue;
                    const float ex = p.x - e.x;
                    const float ey = p.y - (e.y + e.height * 0.15f);
                    const float ez = p.z - e.z;
                    const float r = e.radius + 0.25f;
                    if (ex * ex + ez * ez <= r * r && std::fabs(ey) <= e.height * 0.65f) {
                        e.health -= p.damage;
                        e.hit_flash = 1.0f;
                        sparks_.push_back({p.x, p.y, p.z, 0.28f, 0.28f, true});
                        if (e.health <= 0) { e.alive = false; score_ += 100; show_message("Eliminated " + e.name + " (+100)"); }
                        remove = true;
                        break;
                    }
                }
            } else {
                const float dx = p.x - px_, dy = p.y - (py_ - 0.35f), dz = p.z - pz_;
                const float r = radius_ + 0.22f;
                if (dx * dx + dz * dz <= r * r && std::fabs(dy) <= 0.9f) {
                    int rem = p.damage;
                    if (armor_ > 0) {
                        const int absorbed = std::min(armor_, rem / 2 + 1);
                        armor_ -= absorbed;
                        rem -= absorbed;
                    }
                    health_ = std::max(0, health_ - rem);
                    damage_flash_ = 1.0f;
                    if (health_ <= 0) { reset(); show_message("Pawn downed — respawning"); }
                    remove = true;
                }
            }
        }
        if (remove) projectiles_.erase(projectiles_.begin() + static_cast<std::ptrdiff_t>(i));
    }
    if (sparks_.size() > 48) sparks_.erase(sparks_.begin(), sparks_.begin() + static_cast<std::ptrdiff_t>(sparks_.size() - 48));
}

void EnforcerSimulation::resolve_player_collision() {
    grounded_ = false;
    const float foot_y = py_ - foot_height_;
    if (!has_world_) {
        if (foot_y <= 0.0f) {
            py_ = foot_height_;
            if (vy_ < 0.0f) vy_ = 0.0f;
            grounded_ = true;
        }
        return;
    }

    const float center_y = py_ - 0.55f;
    for (const auto& t : tris_) {
        if (px_ + radius_ < t.min_x || px_ - radius_ > t.max_x) continue;
        if (pz_ + radius_ < t.min_z || pz_ - radius_ > t.max_z) continue;
        if (py_ + 0.25f < t.min_y || foot_y > t.max_y) continue;

        const float cy = (t.ny >= 0.5f || t.ny <= -0.5f) ? (foot_y + radius_) : center_y;
        float ox = 0, oy = 0, oz = 0;
        closest_point_on_tri(px_, cy, pz_, t.ax, t.ay, t.az, t.bx, t.by, t.bz, t.cx, t.cy, t.cz, ox, oy, oz);
        const float dx = px_ - ox, dy = cy - oy, dz = pz_ - oz;
        const float dist_sq = dx * dx + dy * dy + dz * dz;
        if (dist_sq >= radius_ * radius_ || dist_sq < 1e-8f) continue;

        const float dist = std::sqrt(dist_sq);
        const float pen = radius_ - dist;
        const float push_x = dx / dist, push_y = dy / dist, push_z = dz / dist;
        px_ += push_x * pen;
        py_ += push_y * pen;
        pz_ += push_z * pen;
        if (push_y >= 0.55f) {
            grounded_ = true;
            if (vy_ < 0.0f) vy_ = 0.0f;
        } else {
            const float vn = vx_ * push_x + vy_ * push_y + vz_ * push_z;
            if (vn < 0.0f) {
                vx_ -= push_x * vn;
                vy_ -= push_y * vn;
                vz_ -= push_z * vn;
            }
        }
    }

    if (py_ < bounds_min_.y - 4.1f) {
        px_ = bounds_center_.x;
        py_ = std::min(bounds_max_.y, bounds_min_.y + 4.0f);
        pz_ = bounds_center_.z;
        vx_ = vy_ = vz_ = 0.0f;
        show_message("Recovered from out-of-bounds");
    }
}

bool EnforcerSimulation::raycast_world(
    float ox, float oy, float oz,
    float dx, float dy, float dz,
    float max_dist, float& out_dist
) const noexcept {
    float best = max_dist;
    bool hit = false;
    for (const auto& t : tris_) {
        const float e1x = t.bx - t.ax, e1y = t.by - t.ay, e1z = t.bz - t.az;
        const float e2x = t.cx - t.ax, e2y = t.cy - t.ay, e2z = t.cz - t.az;
        const float hx = dy * e2z - dz * e2y;
        const float hy = dz * e2x - dx * e2z;
        const float hz = dx * e2y - dy * e2x;
        const float a = e1x * hx + e1y * hy + e1z * hz;
        if (a > -1e-6f && a < 1e-6f) continue;
        const float f = 1.0f / a;
        const float sx = ox - t.ax, sy = oy - t.ay, sz = oz - t.az;
        const float u = f * (sx * hx + sy * hy + sz * hz);
        if (u < 0.0f || u > 1.0f) continue;
        const float qx = sy * e1z - sz * e1y;
        const float qy = sz * e1x - sx * e1z;
        const float qz = sx * e1y - sy * e1x;
        const float v = f * (dx * qx + dy * qy + dz * qz);
        if (v < 0.0f || u + v > 1.0f) continue;
        const float dist = f * (e2x * qx + e2y * qy + e2z * qz);
        if (dist > 1e-4f && dist < best) {
            best = dist;
            hit = true;
        }
    }
    if (hit) out_dist = best;
    return hit;
}

SimHudTelemetry EnforcerSimulation::hud_snapshot(ControlMode mode) const {
    SimHudTelemetry t{};
    t.control_mode = static_cast<int>(mode);
    t.health = health_;
    t.max_health = max_health_;
    t.armor = armor_;
    t.max_armor = max_armor_;
    t.ammo = ammo_;
    t.max_ammo = max_ammo_;
    t.score = score_;
    t.total_enemies = static_cast<int>(enemies_.size());
    for (const auto& e : enemies_) if (e.alive) ++t.alive_enemies;
    t.total_triggers = static_cast<int>(triggers_.size());
    for (const auto& tr : triggers_) if (tr.activated) ++t.triggers_activated;
    t.grounded = grounded_;
    t.muzzle_flash = muzzle_flash_;
    t.damage_flash = damage_flash_;
    t.recoil_kick = recoil_kick_;
    t.active_message = active_message_;
    t.map_title = has_cached_world_ ? cached_world_.level_info.title : "";
    t.game_class = has_cached_world_ ? cached_world_.game_info.game_class : "";
    t.fixed_ticks = fixed_ticks_;
    return t;
}

void EnforcerSimulation::build_overlay_lines(std::vector<OverlayLineVertex>& out) const {
    out.clear();
    for (const auto& s : spawn_markers_) {
        push_box(out, s.x, s.y + 0.5f, s.z, 0.35f, 0.5f, 0.35f, 0.1f, 0.9f, 0.85f, 0.55f);
    }
    for (const auto& e : enemies_) {
        if (!e.alive) continue;
        const float r = e.hit_flash > 0.1f ? 1.0f : 0.98f;
        const float g = e.hit_flash > 0.1f ? 0.95f : 0.28f;
        const float b = e.hit_flash > 0.1f ? 0.95f : 0.24f;
        push_box(out, e.x, e.y, e.z, e.radius, e.height * 0.5f, e.radius, r, g, b, 0.92f);
        const float hp = std::clamp(static_cast<float>(e.health) / static_cast<float>(std::max(1, e.max_health)), 0.0f, 1.0f);
        const float by = e.y + e.height * 0.5f + 0.22f;
        const float hw = e.radius * 1.1f;
        push_line(out, e.x - hw, by, e.z, e.x - hw + hw * 2.0f * hp, by, e.z, 0.2f, 1.0f, 0.45f, 0.95f);
    }
    for (const auto& tr : triggers_) {
        const float g = tr.activated ? 1.0f : 0.78f;
        const float a = tr.pulse_timer > 0.0f ? 1.0f : 0.52f;
        const float r = tr.pulse_timer > 0.0f ? 0.9f : 0.15f;
        const float rr = std::min(tr.radius, 1.4f);
        push_line(out, tr.x, tr.y + rr, tr.z, tr.x + rr, tr.y, tr.z, r, g, 0.55f, a);
        push_line(out, tr.x, tr.y + rr, tr.z, tr.x - rr, tr.y, tr.z, r, g, 0.55f, a);
        push_line(out, tr.x, tr.y + rr, tr.z, tr.x, tr.y, tr.z + rr, r, g, 0.55f, a);
        push_line(out, tr.x, tr.y + rr, tr.z, tr.x, tr.y, tr.z - rr, r, g, 0.55f, a);
        push_line(out, tr.x, tr.y - rr, tr.z, tr.x + rr, tr.y, tr.z, r, g, 0.55f, a);
        push_line(out, tr.x, tr.y - rr, tr.z, tr.x - rr, tr.y, tr.z, r, g, 0.55f, a);
        push_line(out, tr.x, tr.y - rr, tr.z, tr.x, tr.y, tr.z + rr, r, g, 0.55f, a);
        push_line(out, tr.x, tr.y - rr, tr.z, tr.x, tr.y, tr.z - rr, r, g, 0.55f, a);
    }
    const float sc = std::cos(elapsed_ * 2.2f) * 0.35f;
    const float ss = std::sin(elapsed_ * 2.2f) * 0.35f;
    for (const auto& p : pickups_) {
        if (!p.active) continue;
        const float py = p.y + std::sin(elapsed_ * 3.1f + static_cast<float>(p.id)) * 0.10f;
        const float cr = (p.kind == 0) ? 0.25f : (p.kind == 1 ? 0.25f : 1.0f);
        const float cg = (p.kind == 0) ? 0.95f : (p.kind == 1 ? 0.72f : (p.kind == 2 ? 0.85f : 0.62f));
        const float cb = (p.kind == 0) ? 0.45f : (p.kind == 1 ? 1.0f : 0.2f);
        push_line(out, p.x, py + 0.38f, p.z, p.x + sc, py, p.z + ss, cr, cg, cb, 0.9f);
        push_line(out, p.x, py + 0.38f, p.z, p.x - sc, py, p.z - ss, cr, cg, cb, 0.9f);
        push_line(out, p.x, py - 0.38f, p.z, p.x + sc, py, p.z + ss, cr, cg, cb, 0.9f);
        push_line(out, p.x, py - 0.38f, p.z, p.x - sc, py, p.z - ss, cr, cg, cb, 0.9f);
    }
    for (const auto& proj : projectiles_) {
        const float len = std::max(0.1f, std::sqrt(proj.vx * proj.vx + proj.vy * proj.vy + proj.vz * proj.vz));
        const float tail = 0.65f;
        const float tx = proj.x - (proj.vx / len) * tail;
        const float ty = proj.y - (proj.vy / len) * tail;
        const float tz = proj.z - (proj.vz / len) * tail;
        if (proj.from_player) push_line(out, tx, ty, tz, proj.x, proj.y, proj.z, 0.15f, 0.98f, 1.0f, 1.0f);
        else push_line(out, tx, ty, tz, proj.x, proj.y, proj.z, 1.0f, 0.48f, 0.12f, 1.0f);
    }
    for (const auto& sp : sparks_) {
        const float frac = std::clamp(sp.life / std::max(0.01f, sp.max_life), 0.0f, 1.0f);
        const float r = 0.15f + (1.0f - frac) * 0.45f;
        const float cr = sp.enemy_hit ? 1.0f : 0.35f;
        const float cg = sp.enemy_hit ? 0.35f : 0.98f;
        const float cb = sp.enemy_hit ? 0.2f : 1.0f;
        push_line(out, sp.x - r, sp.y, sp.z, sp.x + r, sp.y, sp.z, cr, cg, cb, frac);
        push_line(out, sp.x, sp.y - r, sp.z, sp.x, sp.y + r, sp.z, cr, cg, cb, frac);
        push_line(out, sp.x, sp.y, sp.z - r, sp.x, sp.y, sp.z + r, cr, cg, cb, frac);
    }
}

} // namespace enforcer
