#include "engine/ue1/ue1_actors.hpp"

#include "engine/common/binary_reader.hpp"
#include "engine/common/log.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <unordered_map>
#include <unordered_set>

namespace enforcer {

namespace {

constexpr std::uint32_t kRfHasStack = 0x02000000U;
constexpr float kUnrealAngleToDeg = 360.0f / 65536.0f;
constexpr std::size_t kMaxWarnings = 48;

std::string ascii_lower(std::string_view in) {
    std::string out(in);
    for (char& c : out) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return out;
}

bool contains(std::string_view haystack, std::string_view needle) {
    return haystack.find(needle) != std::string_view::npos;
}

bool is_non_actor_class(std::string_view lower) {
    static const std::unordered_set<std::string_view> kNonActors = {
        "texture", "palette", "model", "sound", "music", "font", "textbuffer",
        "class", "function", "state", "polys", "mesh", "lodmesh", "const",
        "package", "struct", "structproperty", "byteproperty", "intproperty",
        "floatproperty", "boolproperty", "objectproperty", "nameproperty",
        "strproperty", "arrayproperty", "classproperty", "objectredirect",
        "firetexture", "icetexture", "watertexture", "wavetexture", "wettexture",
        "fractaltexture", "scriptedtexture"
    };
    return kNonActors.find(lower) != kNonActors.end();
}

float read_f32_le(std::span<const std::uint8_t> bytes, std::size_t offset) {
    if (offset + 4 > bytes.size()) return 0.0f;
    float v = 0.0f;
    std::memcpy(&v, bytes.data() + offset, 4);
    return v;
}

std::int32_t read_i32_le(std::span<const std::uint8_t> bytes, std::size_t offset) {
    if (offset + 4 > bytes.size()) return 0;
    std::uint32_t u =
        static_cast<std::uint32_t>(bytes[offset]) |
        (static_cast<std::uint32_t>(bytes[offset + 1]) << 8) |
        (static_cast<std::uint32_t>(bytes[offset + 2]) << 16) |
        (static_cast<std::uint32_t>(bytes[offset + 3]) << 24);
    return static_cast<std::int32_t>(u);
}

std::string read_obj_ref_name(std::span<const std::uint8_t> payload, const Ue1Package& pkg) {
    if (payload.empty()) return {};
    BinaryReader r(payload);
    std::int32_t ref = 0;
    if (!r.read_compact_index(ref) || ref == 0) return {};
    return pkg.resolve_object_ref(ref);
}

std::string read_name_ref(std::span<const std::uint8_t> payload, const Ue1Package& pkg) {
    if (payload.empty()) return {};
    BinaryReader r(payload);
    std::int32_t idx = 0;
    if (!r.read_compact_index(idx)) return {};
    return pkg.resolve_name(idx);
}

std::string read_str_prop(std::span<const std::uint8_t> payload) {
    if (payload.empty()) return {};
    BinaryReader r(payload);
    std::int32_t len = 0;
    if (!r.read_compact_index(len) || len == 0) return {};
    if (len > 0) {
        const std::size_t take = std::min<std::size_t>(static_cast<std::size_t>(len), r.remaining());
        std::string out(take, '\0');
        for (std::size_t i = 0; i < take; ++i) {
            std::uint8_t b = 0;
            r.read_u8(b);
            out[i] = static_cast<char>(b);
        }
        while (!out.empty() && out.back() == '\0') out.pop_back();
        return out;
    }
    const std::size_t chars = static_cast<std::size_t>(-len);
    std::string out;
    out.reserve(chars);
    for (std::size_t i = 0; i < chars && r.remaining() >= 2; ++i) {
        std::uint8_t lo = 0, hi = 0;
        r.read_u8(lo);
        r.read_u8(hi);
        if (lo == 0 && hi == 0) break;
        out.push_back(hi == 0 ? static_cast<char>(lo) : '?');
    }
    return out;
}

Vec3f ue_to_gl(float x, float y, float z, float scale) noexcept {
    return {y * scale, z * scale, -x * scale};
}

std::string stem_from_label(std::string_view label) {
    const std::size_t slash = label.find_last_of('/');
    std::string_view name = (slash == std::string_view::npos) ? label : label.substr(slash + 1);
    const std::size_t dot = name.find_last_of('.');
    if (dot != std::string_view::npos) name = name.substr(0, dot);
    return name.empty() ? std::string("Enforcer Entry") : std::string(name);
}

} // namespace

ActorCategory classify_actor_class(std::string_view class_name, std::string_view object_name) {
    const std::string c = ascii_lower(class_name);
    const std::string n = ascii_lower(object_name);
    if (c == "levelinfo" || n.rfind("levelinfo", 0) == 0) return ActorCategory::LevelInfo;
    if (c == "gameinfo" || (c.size() >= 8 && c.substr(c.size() - 8) == "gameinfo") || contains(c, "enforcergame")) {
        return ActorCategory::GameInfo;
    }
    if (c == "playerstart" || contains(c, "spawnpoint") || n.rfind("playerstart", 0) == 0) {
        return ActorCategory::PlayerStart;
    }
    if (contains(c, "trigger") || c == "counter" || c == "dispatcher" || contains(c, "mover") ||
        contains(c, "switch") || contains(c, "button")) {
        return ActorCategory::Trigger;
    }
    if (contains(c, "weapon") || contains(c, "pickup") || contains(c, "medkit") ||
        contains(c, "health") || contains(c, "armor") || contains(c, "ammo") ||
        contains(c, "inventory") || contains(c, "powerup")) {
        return ActorCategory::WeaponPickup;
    }
    if (contains(c, "pawn") || contains(c, "alien") || contains(c, "sectoid") ||
        contains(c, "muton") || contains(c, "snakeman") || contains(c, "ethereal") ||
        contains(c, "drone") || contains(c, "turret") || contains(c, "enemy") ||
        contains(c, "bot") || contains(c, "monster") || contains(c, "boss") ||
        contains(c, "creature") || contains(c, "trooper")) {
        return ActorCategory::PawnEnemy;
    }
    if (c == "light" || contains(c, "spotlight") || contains(c, "sunlight")) return ActorCategory::Light;
    if (c == "brush" || contains(c, "brush")) return ActorCategory::Brush;
    if (contains(c, "sound")) return ActorCategory::SoundEmitter;
    if (contains(c, "keypoint") || contains(c, "pathnode") || contains(c, "interpolationpoint")) {
        return ActorCategory::KeyPoint;
    }
    if (contains(c, "decoration") || contains(c, "prop") || contains(c, "static") ||
        contains(c, "actor") || contains(c, "crate") || contains(c, "barrel")) {
        return ActorCategory::MeshProp;
    }
    return ActorCategory::StubUnscripted;
}

Ue1WorldSnapshot load_world_actors(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package* pkg,
    std::string_view map_label,
    const Vec3f& bounds_center,
    float world_scale
) {
    Ue1WorldSnapshot world{};
    world.level_info.title = stem_from_label(map_label);
    world.level_info.map_file = std::string(map_label);

    if (pkg == nullptr || !pkg->is_valid() || raw_bytes.empty()) {
        Ue1ActorRecord lvl{};
        lvl.export_index = -1;
        lvl.object_name = "LevelInfo0";
        lvl.class_name = "LevelInfo";
        lvl.category = ActorCategory::LevelInfo;
        lvl.location_gl = bounds_center;
        lvl.title = world.level_info.title;
        world.actors.push_back(std::move(lvl));

        Ue1ActorRecord game{};
        game.export_index = -2;
        game.object_name = "DefaultGameInfo";
        game.class_name = "GameInfo";
        game.category = ActorCategory::GameInfo;
        game.location_gl = bounds_center;
        game.default_game_type = world.game_info.game_class;
        world.actors.push_back(std::move(game));
        return world;
    }

    std::unordered_set<std::string> stubbed_set;
    auto push_warning = [&](const std::string& msg) {
        if (world.warnings.size() < 128) world.warnings.push_back(msg);
        if (world.warnings.size() <= kMaxWarnings) {
            ENF_LOGW("[Boot %s] %s", std::string(map_label).c_str(), msg.c_str());
        }
    };

    const auto& exports = pkg->exports();
    for (std::size_t i = 0; i < exports.size(); ++i) {
        const auto& exp = exports[i];
        if (is_non_actor_class(ascii_lower(exp.class_label))) continue;
        if (exp.serial_offset < 0 || exp.serial_size < 0) continue;

        Ue1ActorRecord rec{};
        rec.export_index = static_cast<std::int32_t>(i);
        rec.object_name = exp.object_name;
        rec.class_name = exp.class_label;
        rec.category = classify_actor_class(exp.class_label, exp.object_name);
        rec.is_stubbed = (rec.category == ActorCategory::StubUnscripted);

        const std::size_t start = static_cast<std::size_t>(exp.serial_offset);
        const std::size_t size = static_cast<std::size_t>(exp.serial_size);
        if (size > 0 && start <= raw_bytes.size() && size <= raw_bytes.size() - start) {
            BinaryReader reader(raw_bytes.subspan(start, size));
            bool ok = true;
            if ((exp.object_flags & kRfHasStack) != 0U) {
                std::int32_t node = 0, frame = 0, latent = 0, state_off = 0;
                std::uint32_t probe_lo = 0, probe_hi = 0;
                if (!reader.read_compact_index(node) || !reader.read_compact_index(frame) ||
                    !reader.read_u32(probe_lo) || !reader.read_u32(probe_hi) || !reader.read_i32(latent)) {
                    ok = false;
                } else if (node != 0 && !reader.read_compact_index(state_off)) {
                    ok = false;
                }
            }
            std::unordered_map<std::string, TaggedProperty> props;
            if (ok && parse_tagged_properties(reader, *pkg, props)) {
                if (auto it = props.find("location"); it != props.end() && it->second.payload.size() >= 12) {
                    rec.location_gl = ue_to_gl(
                        read_f32_le(it->second.payload, 0),
                        read_f32_le(it->second.payload, 4),
                        read_f32_le(it->second.payload, 8),
                        world_scale
                    );
                }
                if (auto it = props.find("rotation"); it != props.end() && it->second.payload.size() >= 12) {
                    rec.rotation_pitch_deg = static_cast<float>(read_i32_le(it->second.payload, 0)) * kUnrealAngleToDeg;
                    rec.rotation_yaw_deg = static_cast<float>(read_i32_le(it->second.payload, 4)) * kUnrealAngleToDeg;
                    rec.rotation_roll_deg = static_cast<float>(read_i32_le(it->second.payload, 8)) * kUnrealAngleToDeg;
                }
                if (auto it = props.find("drawscale"); it != props.end() && it->second.payload.size() >= 4) {
                    const float s = read_f32_le(it->second.payload, 0);
                    if (std::isfinite(s) && s > 0.01f && s < 64.0f) rec.draw_scale = s;
                }
                if (auto it = props.find("collisionradius"); it != props.end() && it->second.payload.size() >= 4) {
                    const float r = read_f32_le(it->second.payload, 0) * world_scale;
                    if (std::isfinite(r) && r >= 0.05f && r <= 32.0f) rec.collision_radius = r;
                }
                if (auto it = props.find("collisionheight"); it != props.end() && it->second.payload.size() >= 4) {
                    const float h = read_f32_le(it->second.payload, 0) * world_scale;
                    if (std::isfinite(h) && h >= 0.05f && h <= 32.0f) rec.collision_height = h;
                }
                if (auto it = props.find("mesh"); it != props.end()) rec.mesh_ref = read_obj_ref_name(it->second.payload, *pkg);
                if (auto it = props.find("brush"); it != props.end()) rec.brush_ref = read_obj_ref_name(it->second.payload, *pkg);
                if (auto it = props.find("texture"); it != props.end()) rec.texture_ref = read_obj_ref_name(it->second.payload, *pkg);
                if (auto it = props.find("tag"); it != props.end()) rec.tag = read_name_ref(it->second.payload, *pkg);
                if (auto it = props.find("event"); it != props.end()) rec.event = read_name_ref(it->second.payload, *pkg);
                if (auto it = props.find("group"); it != props.end()) rec.group = read_name_ref(it->second.payload, *pkg);
                if (auto it = props.find("bhidden"); it != props.end()) rec.hidden = it->second.bool_value;
                if (auto it = props.find("bcollideactors"); it != props.end()) rec.collide_actors = it->second.bool_value;
                if (auto it = props.find("bblockactors"); it != props.end()) rec.block_actors = it->second.bool_value;
                if (auto it = props.find("bcollideworld"); it != props.end()) rec.collide_world = it->second.bool_value;
                if (auto it = props.find("title"); it != props.end()) rec.title = read_str_prop(it->second.payload);
                if (auto it = props.find("author"); it != props.end()) rec.author = read_str_prop(it->second.payload);
                if (auto it = props.find("defaultgametype"); it != props.end()) {
                    rec.default_game_type = (it->second.type == 13)
                        ? read_str_prop(it->second.payload)
                        : read_obj_ref_name(it->second.payload, *pkg);
                }
                if (auto it = props.find("zonegravity"); it != props.end() && it->second.payload.size() >= 12) {
                    const float gz = read_f32_le(it->second.payload, 8) * world_scale;
                    if (std::isfinite(gz) && gz < 0.0f && gz > -200.0f) {
                        rec.has_zone_gravity = true;
                        rec.zone_gravity_z = gz;
                    }
                }
            } else {
                rec.is_stubbed = true;
            }
        } else {
            rec.is_stubbed = true;
        }

        if (rec.is_stubbed && stubbed_set.insert(rec.class_name).second) {
            world.stubbed_classes.push_back(rec.class_name);
            push_warning("Stubbed unsupported script class '" + rec.class_name + "'");
        }
        world.actors.push_back(std::move(rec));
    }

    const Ue1ActorRecord* lvl_actor = nullptr;
    const Ue1ActorRecord* game_actor = nullptr;
    for (const auto& a : world.actors) {
        if (!lvl_actor && a.category == ActorCategory::LevelInfo) lvl_actor = &a;
        if (!game_actor && a.category == ActorCategory::GameInfo) game_actor = &a;
    }

    if (lvl_actor) {
        if (!lvl_actor->title.empty()) world.level_info.title = lvl_actor->title;
        if (!lvl_actor->author.empty()) world.level_info.author = lvl_actor->author;
        if (!lvl_actor->default_game_type.empty()) world.level_info.default_game_type = lvl_actor->default_game_type;
        if (lvl_actor->has_zone_gravity) world.level_info.gravity_gl = lvl_actor->zone_gravity_z;
    }
    if (game_actor && !game_actor->class_name.empty()) {
        world.game_info.game_class = game_actor->class_name;
    } else {
        world.game_info.game_class = world.level_info.default_game_type;
    }

    if (!lvl_actor) {
        Ue1ActorRecord lvl{};
        lvl.export_index = -1;
        lvl.object_name = "LevelInfo0";
        lvl.class_name = "LevelInfo";
        lvl.category = ActorCategory::LevelInfo;
        lvl.location_gl = bounds_center;
        lvl.title = world.level_info.title;
        world.actors.insert(world.actors.begin(), std::move(lvl));
    }
    if (!game_actor) {
        Ue1ActorRecord game{};
        game.export_index = -2;
        game.object_name = "DefaultGameInfo";
        game.class_name = "GameInfo";
        game.category = ActorCategory::GameInfo;
        game.location_gl = bounds_center;
        game.default_game_type = world.game_info.game_class;
        world.actors.insert(world.actors.begin() + std::min<std::size_t>(1, world.actors.size()), std::move(game));
    }

    ENF_LOGI("Loaded world '%s': title='%s' actors=%zu stubs=%zu",
             world.level_info.map_file.c_str(),
             world.level_info.title.c_str(),
             world.actors.size(),
             world.stubbed_classes.size());
    return world;
}

} // namespace enforcer
