#include "engine/ue1/xcm_bsp_parser.hpp"

#include "engine/common/binary_reader.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdio>
#include <limits>
#include <sstream>
#include <unordered_map>
#include <unordered_set>
#include <utility>

namespace enforcer {

namespace {

constexpr std::uint32_t kUe1Magic = 0x9E2A83C1U;
constexpr std::uint32_t kRfHasStack = 0x02000000U;
constexpr std::uint32_t kPfInvisible = 0x00000001U;
constexpr std::uint32_t kPfMasked = 0x00000002U;
constexpr std::uint32_t kPfTranslucent = 0x00000004U;
constexpr std::uint32_t kPfModulated = 0x00000040U;
constexpr std::uint32_t kPfTwoSided = 0x00000100U;
constexpr std::uint32_t kPfUnlit = 0x00400000U;

constexpr std::array<XcmModelProfile, 11> kProfiles = {{
    {"UE1 v69 (Standard)",             TransOwnerMode::None,   false, false, true,  false},
    {"UE1 v69 (TTrans Suffix)",        TransOwnerMode::Suffix, false, false, true,  false},
    {"UE1 v69 (TTrans Suffix+Leaf16)", TransOwnerMode::Suffix, true,  false, true,  false},
    {"UE1 v69 (TTrans Owner)",         TransOwnerMode::Prefix, false, false, true,  false},
    {"UE1 v69 (Leaf16)",               TransOwnerMode::None,   true,  false, true,  false},
    {"UE1 v69 (TTrans + Leaf16)",      TransOwnerMode::Prefix, true,  false, true,  false},
    {"UE1 v69 (Int32 Refs)",           TransOwnerMode::None,   false, true,  true,  false},
    {"UE1 v69 (TTrans Suffix+Int32)",  TransOwnerMode::Suffix, false, true,  true,  false},
    {"UE1 v69 (No RenderBound)",       TransOwnerMode::None,   false, false, true,  true },
    {"UE1 v69 (No Surf Actor)",        TransOwnerMode::None,   false, false, false, false},
    {"UE1 v69 (TTrans Suffix+NoAct)",  TransOwnerMode::Suffix, false, false, false, false},
}};

std::string to_lower_ascii(std::string_view sv) {
    std::string out;
    out.reserve(sv.size());
    for (unsigned char c : sv) {
        out.push_back((c >= 'A' && c <= 'Z') ? static_cast<char>(c - 'A' + 'a') : static_cast<char>(c));
    }
    return out;
}

float dot3(const Vec3f& a, const Vec3f& b) noexcept {
    return a.x * b.x + a.y * b.y + a.z * b.z;
}

Vec3f cross3(const Vec3f& a, const Vec3f& b) noexcept {
    return {
        a.y * b.z - a.z * b.y,
        a.z * b.x - a.x * b.z,
        a.x * b.y - a.y * b.x
    };
}

Vec3f normalize3(const Vec3f& v) noexcept {
    const float len = std::sqrt(v.x * v.x + v.y * v.y + v.z * v.z);
    if (len < 1e-6f || !std::isfinite(len)) {
        return {0.0f, 1.0f, 0.0f};
    }
    return {v.x / len, v.y / len, v.z / len};
}

bool is_finite_vec3(const Vec3f& v) noexcept {
    return std::isfinite(v.x) && std::isfinite(v.y) && std::isfinite(v.z);
}

Vec3f ue_to_gl(const Vec3f& ue, float scale) noexcept {
    return {ue.y * scale, ue.z * scale, -ue.x * scale};
}

bool read_vec3(BinaryReader& r, Vec3f& out) noexcept {
    return r.read_f32(out.x) && r.read_f32(out.y) && r.read_f32(out.z);
}

bool read_index(BinaryReader& r, bool int32_mode, std::int32_t& out) noexcept {
    return int32_mode ? r.read_i32(out) : r.read_compact_index(out);
}

bool skip_has_stack(BinaryReader& reader, std::uint32_t obj_flags) noexcept {
    if ((obj_flags & kRfHasStack) == 0) {
        return true;
    }
    std::int32_t node = 0, state_node = 0, latent = 0, offset = 0;
    std::uint32_t probe_lo = 0, probe_hi = 0;
    if (!reader.read_compact_index(node) ||
        !reader.read_compact_index(state_node) ||
        !reader.read_u32(probe_lo) ||
        !reader.read_u32(probe_hi) ||
        !reader.read_i32(latent)) {
        return false;
    }
    if (node != 0 && !reader.read_compact_index(offset)) {
        return false;
    }
    return true;
}

bool read_array_count(BinaryReader& reader, TransOwnerMode owner_mode, std::int32_t max_count, std::int32_t& out_count) noexcept {
    if (owner_mode == TransOwnerMode::Prefix) {
        std::int32_t owner_ref = 0;
        if (!reader.read_compact_index(owner_ref)) {
            return false;
        }
    }
    if (!reader.read_compact_index(out_count) || out_count < 0 || out_count > max_count) {
        return false;
    }
    return true;
}

bool skip_array_owner_suffix(BinaryReader& reader, TransOwnerMode owner_mode) noexcept {
    if (owner_mode != TransOwnerMode::Suffix) {
        return true;
    }
    std::int32_t owner_ref = 0;
    return reader.read_compact_index(owner_ref);
}

std::string resolve_ue1_texture_key(const Ue1Package& pkg, std::int32_t tex_ref) {
    if (tex_ref == 0) {
        return "";
    }
    if (tex_ref > 0) {
        const std::size_t idx = static_cast<std::size_t>(tex_ref - 1);
        if (idx < pkg.exports().size()) {
            return "local." + to_lower_ascii(pkg.exports()[idx].object_name);
        }
        return "";
    }
    const std::size_t idx = static_cast<std::size_t>(-tex_ref - 1);
    if (idx >= pkg.imports().size()) {
        return "";
    }
    const auto& imp = pkg.imports()[idx];
    std::string pkg_name;
    std::int32_t outer = imp.package_ref;
    int guard = 0;
    while (outer < 0 && guard++ < 8) {
        const std::size_t o_idx = static_cast<std::size_t>(-outer - 1);
        if (o_idx >= pkg.imports().size()) break;
        const auto& o_imp = pkg.imports()[o_idx];
        if (o_imp.package_ref == 0 || o_imp.class_name == "Package") {
            pkg_name = o_imp.object_name;
            if (o_imp.package_ref == 0) break;
        }
        outer = o_imp.package_ref;
    }
    if (!pkg_name.empty()) {
        return to_lower_ascii(pkg_name + "." + imp.object_name);
    }
    return to_lower_ascii(imp.object_name);
}

void update_bounds(const Vec3f& p, Vec3f& bmin, Vec3f& bmax) noexcept {
    bmin.x = std::min(bmin.x, p.x);
    bmin.y = std::min(bmin.y, p.y);
    bmin.z = std::min(bmin.z, p.z);
    bmax.x = std::max(bmax.x, p.x);
    bmax.y = std::max(bmax.y, p.y);
    bmax.z = std::max(bmax.z, p.z);
}

void finalize_bounds(BspScene& scene, const Vec3f& bmin, const Vec3f& bmax) noexcept {
    if (scene.triangle_count == 0) return;
    scene.bounds_min = bmin;
    scene.bounds_max = bmax;
    scene.bounds_center = {
        (bmin.x + bmax.x) * 0.5f,
        (bmin.y + bmax.y) * 0.5f,
        (bmin.z + bmax.z) * 0.5f
    };
    const float dx = bmax.x - bmin.x;
    const float dy = bmax.y - bmin.y;
    const float dz = bmax.z - bmin.z;
    const float radius = std::sqrt(dx * dx + dy * dy + dz * dz) * 0.5f;
    scene.bounds_radius = std::isfinite(radius) ? std::max(1.0f, radius) : 10.0f;
}

std::string sanitize_material_key(std::string_view raw) {
    if (raw.empty()) {
        return "__untextured__";
    }
    std::string lower = to_lower_ascii(raw);
    std::replace(lower.begin(), lower.end(), '\\', '/');
    std::replace(lower.begin(), lower.end(), ':', '.');
    if (lower.rfind("textures/", 0) == 0) {
        lower.erase(0, 9);
    }
    const std::size_t utx_pos = lower.find(".utx.");
    if (utx_pos != std::string::npos) {
        lower.erase(utx_pos, 4);
    }
    return lower;
}

struct RawNode {
    std::int32_t i_vert_pool = 0;
    std::int32_t i_surf = 0;
    std::uint8_t num_vertices = 0;
};

struct RawSurf {
    std::int32_t texture_ref = 0;
    std::uint32_t poly_flags = 0;
    std::int32_t p_base = 0;
    std::int32_t v_normal = 0;
    std::int32_t v_texture_u = 0;
    std::int32_t v_texture_v = 0;
    std::int16_t pan_u = 0;
    std::int16_t pan_v = 0;
};

std::vector<const Ue1ExportEntry*> find_candidate_model_exports(const Ue1Package& pkg) {
    std::vector<const Ue1ExportEntry*> models;
    for (const auto& exp : pkg.exports()) {
        if (exp.serial_size <= 0 || exp.serial_offset < 0) continue;
        const std::string lower_cls = to_lower_ascii(exp.class_label);
        const std::string lower_name = to_lower_ascii(exp.object_name);
        if (lower_cls == "model" || lower_name == "mylevel" || lower_name == "levelmodel") {
            models.push_back(&exp);
        }
    }
    std::sort(models.begin(), models.end(), [](const Ue1ExportEntry* a, const Ue1ExportEntry* b) {
        const bool a_lvl = to_lower_ascii(a->object_name) == "mylevel";
        const bool b_lvl = to_lower_ascii(b->object_name) == "mylevel";
        if (a_lvl != b_lvl) return a_lvl;
        return a->serial_size > b->serial_size;
    });
    return models;
}

} // namespace

XcmFormat XcmBspParser::detect_format(std::span<const std::uint8_t> bytes) noexcept {
    if (bytes.size() < 4) {
        return XcmFormat::Unknown;
    }
    BinaryReader r(bytes);
    std::uint32_t magic = 0;
    if (!r.read_u32(magic)) {
        return XcmFormat::Unknown;
    }
    if (magic == kUe1Magic) {
        return XcmFormat::Ue1PackageBsp;
    }
    if (magic == kXcm1Magic) {
        return XcmFormat::XcmStandaloneBsp;
    }
    return XcmFormat::Unknown;
}

std::string XcmBspParser::format_name(XcmFormat fmt) noexcept {
    switch (fmt) {
        case XcmFormat::Ue1PackageBsp: return "UE1 v69 UModel";
        case XcmFormat::Ue1PolysBrush: return "UE1 Polys Brush";
        case XcmFormat::XcmStandaloneBsp: return "XCM1 Standalone";
        case XcmFormat::Unknown:
        default: return "Unknown";
    }
}

std::string XcmBspParser::hex_preview(std::span<const std::uint8_t> bytes, std::size_t max_bytes) {
    const std::size_t count = std::min(bytes.size(), max_bytes);
    std::string out;
    out.reserve(count * 3);
    char buf[4];
    for (std::size_t i = 0; i < count; ++i) {
        if (i > 0) out.push_back(' ');
        std::snprintf(buf, sizeof(buf), "%02X", bytes[i]);
        out += buf;
    }
    return out;
}

void XcmBspParser::collect_referenced_packages(
    const BspScene& scene,
    std::vector<std::string>& out_packages
) {
    std::unordered_set<std::string> seen;
    out_packages.clear();
    for (const auto& batch : scene.batches) {
        const std::size_t dot = batch.texture_key.find('.');
        if (dot == std::string::npos || dot == 0) continue;
        const std::string prefix = batch.texture_key.substr(0, dot);
        if (prefix != "local" && prefix != "__untextured__" && seen.insert(prefix).second) {
            out_packages.push_back(prefix);
        }
    }
}

bool XcmBspParser::try_decode_umodel_profile(
    std::span<const std::uint8_t> export_slice,
    const Ue1Package& pkg,
    const Ue1ExportEntry& exp,
    const XcmModelProfile& profile,
    BspScene& out_scene,
    double& out_score,
    std::string& out_error,
    float world_scale
) {
    out_scene = {};
    out_scene.map_label = pkg.file_label();
    out_scene.format_label = profile.name;
    out_score = -1.0;

    BinaryReader reader(export_slice);
    if (!skip_has_stack(reader, exp.object_flags)) {
        out_error = "truncated RF_HasStack";
        return false;
    }

    std::unordered_map<std::string, TaggedProperty> props;
    if (!parse_tagged_properties(reader, pkg, props)) {
        out_error = "tagged properties failed";
        return false;
    }

    // UPrimitive bounding box (25 B) + bounding sphere (16 B)
    Vec3f box_min{}, box_max{};
    std::uint8_t box_valid = 0;
    float sph[4] = {};
    if (!read_vec3(reader, box_min) || !read_vec3(reader, box_max) || !reader.read_u8(box_valid) ||
        !reader.read_f32(sph[0]) || !reader.read_f32(sph[1]) ||
        !reader.read_f32(sph[2]) || !reader.read_f32(sph[3])) {
        out_error = "truncated UPrimitive bounds";
        return false;
    }
    if (!is_finite_vec3(box_min) || !is_finite_vec3(box_max) || !std::isfinite(sph[3])) {
        out_error = "non-finite UPrimitive bounds";
        return false;
    }

    // Vectors (FVector[])
    std::int32_t vec_count = 0;
    if (!read_array_count(reader, profile.trans_owner_mode, 250000, vec_count)) {
        out_error = "invalid Vectors count";
        return false;
    }
    std::vector<Vec3f> vectors(static_cast<std::size_t>(vec_count));
    for (auto& v : vectors) {
        if (!read_vec3(reader, v) || !is_finite_vec3(v)) {
            out_error = "truncated/non-finite Vectors";
            return false;
        }
    }
    if (!skip_array_owner_suffix(reader, profile.trans_owner_mode)) {
        out_error = "truncated Vectors owner suffix";
        return false;
    }

    // Points (FVector[])
    std::int32_t pt_count = 0;
    if (!read_array_count(reader, profile.trans_owner_mode, 250000, pt_count)) {
        out_error = "invalid Points count";
        return false;
    }
    std::vector<Vec3f> points(static_cast<std::size_t>(pt_count));
    for (auto& p : points) {
        if (!read_vec3(reader, p) || !is_finite_vec3(p)) {
            out_error = "truncated/non-finite Points";
            return false;
        }
    }
    if (!skip_array_owner_suffix(reader, profile.trans_owner_mode)) {
        out_error = "truncated Points owner suffix";
        return false;
    }

    // Nodes (FBspNode[])
    std::int32_t node_count = 0;
    if (!read_array_count(reader, profile.trans_owner_mode, 250000, node_count)) {
        out_error = "invalid Nodes count";
        return false;
    }
    std::vector<RawNode> nodes(static_cast<std::size_t>(node_count));
    for (auto& n : nodes) {
        float plane[4] = {};
        std::uint32_t zone_lo = 0, zone_hi = 0;
        std::uint8_t flags = 0, zone0 = 0, zone1 = 0, num_verts = 0;
        std::int32_t i_back = 0, i_front = 0, i_plane = 0, i_col = 0, i_ren = 0;
        if (!reader.read_f32(plane[0]) || !reader.read_f32(plane[1]) ||
            !reader.read_f32(plane[2]) || !reader.read_f32(plane[3]) ||
            !reader.read_u32(zone_lo) || !reader.read_u32(zone_hi) ||
            !reader.read_u8(flags) ||
            !read_index(reader, profile.int32_indices, n.i_vert_pool) ||
            !read_index(reader, profile.int32_indices, n.i_surf) ||
            !read_index(reader, profile.int32_indices, i_back) ||
            !read_index(reader, profile.int32_indices, i_front) ||
            !read_index(reader, profile.int32_indices, i_plane) ||
            !read_index(reader, profile.int32_indices, i_col)) {
            out_error = "truncated FBspNode";
            return false;
        }
        if (!profile.omit_render_bound && !read_index(reader, profile.int32_indices, i_ren)) {
            out_error = "truncated FBspNode render bound";
            return false;
        }
        if (!reader.read_u8(zone0) || !reader.read_u8(zone1) || !reader.read_u8(num_verts)) {
            out_error = "truncated FBspNode zone/verts";
            return false;
        }
        if (profile.leaf_i16) {
            std::int16_t l0 = 0, l1 = 0;
            if (!reader.read_i16(l0) || !reader.read_i16(l1)) {
                out_error = "truncated FBspNode iLeaf16";
                return false;
            }
        } else {
            std::int32_t l0 = 0, l1 = 0;
            if (!reader.read_i32(l0) || !reader.read_i32(l1)) {
                out_error = "truncated FBspNode iLeaf32";
                return false;
            }
        }
        n.num_vertices = num_verts;
    }
    if (!skip_array_owner_suffix(reader, profile.trans_owner_mode)) {
        out_error = "truncated Nodes owner suffix";
        return false;
    }

    // Surfs (FBspSurf[])
    std::int32_t surf_count = 0;
    if (!read_array_count(reader, profile.trans_owner_mode, 150000, surf_count)) {
        out_error = "invalid Surfs count";
        return false;
    }
    std::vector<RawSurf> surfs(static_cast<std::size_t>(surf_count));
    for (auto& s : surfs) {
        std::int32_t i_light = 0, i_brush = 0, actor_ref = 0;
        if (!read_index(reader, profile.int32_indices, s.texture_ref) ||
            !reader.read_u32(s.poly_flags) ||
            !read_index(reader, profile.int32_indices, s.p_base) ||
            !read_index(reader, profile.int32_indices, s.v_normal) ||
            !read_index(reader, profile.int32_indices, s.v_texture_u) ||
            !read_index(reader, profile.int32_indices, s.v_texture_v) ||
            !read_index(reader, profile.int32_indices, i_light) ||
            !read_index(reader, profile.int32_indices, i_brush) ||
            !reader.read_i16(s.pan_u) ||
            !reader.read_i16(s.pan_v)) {
            out_error = "truncated FBspSurf";
            return false;
        }
        if (profile.has_surf_actor && !read_index(reader, profile.int32_indices, actor_ref)) {
            out_error = "truncated FBspSurf Actor";
            return false;
        }
    }
    if (!skip_array_owner_suffix(reader, profile.trans_owner_mode)) {
        out_error = "truncated Surfs owner suffix";
        return false;
    }

    // Verts (FVert[])
    std::int32_t vert_count = 0;
    if (!read_array_count(reader, profile.trans_owner_mode, 600000, vert_count)) {
        out_error = "invalid Verts count";
        return false;
    }
    std::vector<std::int32_t> vert_points(static_cast<std::size_t>(vert_count));
    for (auto& vp : vert_points) {
        std::int32_t i_side = 0;
        if (!read_index(reader, profile.int32_indices, vp) ||
            !read_index(reader, profile.int32_indices, i_side)) {
            out_error = "truncated FVert";
            return false;
        }
    }
    if (!skip_array_owner_suffix(reader, profile.trans_owner_mode)) {
        out_error = "truncated Verts owner suffix";
        return false;
    }

    // Structural validation & triangle emission
    std::unordered_map<std::string, std::size_t> batch_index;
    Vec3f bmin{std::numeric_limits<float>::max(), std::numeric_limits<float>::max(), std::numeric_limits<float>::max()};
    Vec3f bmax{std::numeric_limits<float>::lowest(), std::numeric_limits<float>::lowest(), std::numeric_limits<float>::lowest()};

    std::size_t valid_nodes = 0;
    std::size_t checked_nodes = 0;
    std::size_t visible_polys = 0;
    std::size_t emitted_verts = 0;

    for (const auto& node : nodes) {
        if (node.num_vertices < 3) continue;
        ++checked_nodes;

        if (node.i_surf < 0 || static_cast<std::size_t>(node.i_surf) >= surfs.size()) {
            continue;
        }
        if (node.i_vert_pool < 0 || node.num_vertices > 128) {
            continue;
        }
        const std::size_t v_start = static_cast<std::size_t>(node.i_vert_pool);
        const std::size_t v_end = v_start + static_cast<std::size_t>(node.num_vertices);
        if (v_end < v_start || v_end > vert_points.size()) {
            continue;
        }

        const auto& surf = surfs[static_cast<std::size_t>(node.i_surf)];
        if ((surf.poly_flags & kPfInvisible) != 0) {
            ++valid_nodes;
            continue;
        }

        const Vec3f base = (surf.p_base >= 0 && static_cast<std::size_t>(surf.p_base) < points.size())
                               ? points[static_cast<std::size_t>(surf.p_base)]
                               : Vec3f{};
        const Vec3f raw_n = (surf.v_normal >= 0 && static_cast<std::size_t>(surf.v_normal) < vectors.size())
                                ? vectors[static_cast<std::size_t>(surf.v_normal)]
                                : Vec3f{0.0f, 0.0f, 1.0f};
        const Vec3f tex_u = (surf.v_texture_u >= 0 && static_cast<std::size_t>(surf.v_texture_u) < vectors.size())
                                ? vectors[static_cast<std::size_t>(surf.v_texture_u)]
                                : Vec3f{1.0f, 0.0f, 0.0f};
        const Vec3f tex_v = (surf.v_texture_v >= 0 && static_cast<std::size_t>(surf.v_texture_v) < vectors.size())
                                ? vectors[static_cast<std::size_t>(surf.v_texture_v)]
                                : Vec3f{0.0f, 1.0f, 0.0f};

        std::vector<BspVertex> poly;
        poly.reserve(node.num_vertices);
        bool poly_ok = true;
        const Vec3f gl_n = normalize3(ue_to_gl(raw_n, 1.0f));
        for (std::size_t k = v_start; k < v_end; ++k) {
            const std::int32_t pt_idx = vert_points[k];
            if (pt_idx < 0 || static_cast<std::size_t>(pt_idx) >= points.size()) {
                poly_ok = false;
                break;
            }
            const Vec3f p_ue = points[static_cast<std::size_t>(pt_idx)];
            const Vec3f p_gl = ue_to_gl(p_ue, world_scale);
            const Vec3f delta{p_ue.x - base.x, p_ue.y - base.y, p_ue.z - base.z};
            const float u = (dot3(delta, tex_u) + static_cast<float>(surf.pan_u)) / 256.0f;
            const float v = (dot3(delta, tex_v) + static_cast<float>(surf.pan_v)) / 256.0f;
            if (!is_finite_vec3(p_gl) || !std::isfinite(u) || !std::isfinite(v)) {
                poly_ok = false;
                break;
            }
            update_bounds(p_gl, bmin, bmax);
            poly.push_back({p_gl.x, p_gl.y, p_gl.z, gl_n.x, gl_n.y, gl_n.z, u, v});
        }
        if (!poly_ok || poly.size() < 3) continue;

        ++valid_nodes;
        const std::string resolved = resolve_ue1_texture_key(pkg, surf.texture_ref);
        const std::string batch_key = resolved.empty() ? "__untextured__" : resolved;
        std::size_t b_idx = 0;
        if (const auto it = batch_index.find(batch_key); it != batch_index.end()) {
            b_idx = it->second;
        } else {
            b_idx = out_scene.batches.size();
            batch_index[batch_key] = b_idx;
            BspMaterialBatch batch;
            batch.texture_key = batch_key;
            batch.texture_ref = surf.texture_ref;
            batch.poly_flags = surf.poly_flags;
            batch.masked = (surf.poly_flags & kPfMasked) != 0;
            batch.translucent = (surf.poly_flags & kPfTranslucent) != 0;
            batch.two_sided = (surf.poly_flags & kPfTwoSided) != 0;
            batch.unlit = (surf.poly_flags & kPfUnlit) != 0;
            batch.modulated = (surf.poly_flags & kPfModulated) != 0;
            batch.uvs_normalized = false;
            out_scene.batches.push_back(std::move(batch));
        }

        auto& out_verts = out_scene.batches[b_idx].vertices;
        for (std::size_t k = 1; k + 1 < poly.size(); ++k) {
            out_verts.push_back(poly[0]);
            out_verts.push_back(poly[k]);
            out_verts.push_back(poly[k + 1]);
            ++out_scene.triangle_count;
            emitted_verts += 3;
        }
        ++visible_polys;
    }

    if (out_scene.triangle_count == 0 || checked_nodes == 0) {
        out_error = "0 valid visible triangles";
        return false;
    }

    const double valid_ratio = static_cast<double>(valid_nodes) / static_cast<double>(checked_nodes);
    if (valid_ratio < 0.5) {
        out_error = "low structural index validity ratio";
        return false;
    }

    out_scene.vector_count = vectors.size();
    out_scene.point_count = points.size();
    out_scene.node_count = nodes.size();
    out_scene.surf_count = surfs.size();
    out_scene.polygon_count = visible_polys;
    out_scene.vertex_count = emitted_verts;
    finalize_bounds(out_scene, bmin, bmax);

    const double consumed_ratio = export_slice.empty()
                                      ? 0.0
                                      : static_cast<double>(reader.position()) / static_cast<double>(export_slice.size());
    out_score = valid_ratio * 100.0 + std::min(consumed_ratio, 1.0) * 20.0 +
                std::min(static_cast<double>(out_scene.triangle_count) * 0.001, 10.0);

    std::ostringstream diag;
    diag << profile.name << " | nodes=" << nodes.size() << " surfs=" << surfs.size()
         << " verts=" << vert_points.size() << " pts=" << points.size()
         << " vecs=" << vectors.size() << " valid=" << static_cast<int>(valid_ratio * 100.0)
         << "% consumed=" << static_cast<int>(consumed_ratio * 100.0) << "%";
    out_scene.parse_diagnostics = diag.str();
    return true;
}

bool XcmBspParser::extract_umodel_multi_profile(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    BspScene& out_scene,
    std::string& out_profile_name,
    std::string& out_diagnostics,
    std::string& out_error,
    float world_scale
) {
    const auto candidates = find_candidate_model_exports(pkg);
    if (candidates.empty()) {
        out_error = "No UModel BSP export found in .xcm package.";
        return false;
    }

    double best_score = -1.0;
    std::ostringstream diag;

    for (const auto* exp : candidates) {
        const std::size_t start = static_cast<std::size_t>(exp->serial_offset);
        const std::size_t size = static_cast<std::size_t>(exp->serial_size);
        if (start >= raw_bytes.size() || start + size > raw_bytes.size()) {
            diag << "export '" << exp->object_name << "' out of bounds; ";
            continue;
        }
        const auto slice = raw_bytes.subspan(start, size);

        for (const auto& profile : kProfiles) {
            BspScene candidate_scene{};
            double score = -1.0;
            std::string p_err;
            if (try_decode_umodel_profile(slice, pkg, *exp, profile, candidate_scene, score, p_err, world_scale)) {
                if (score > best_score) {
                    best_score = score;
                    out_scene = std::move(candidate_scene);
                    out_profile_name = profile.name;
                    out_diagnostics = out_scene.parse_diagnostics;
                }
            } else {
                diag << "[" << profile.name << ": " << p_err << "] ";
            }
        }
        if (best_score >= 95.0 && to_lower_ascii(exp->object_name) == "mylevel") {
            return true;
        }

        if (best_score < 0.0) {
            // Append raw post-property hex diagnostic for reverse engineering custom UE1 builds
            BinaryReader probe(slice);
            skip_has_stack(probe, exp->object_flags);
            std::unordered_map<std::string, TaggedProperty> props;
            const bool props_ok = parse_tagged_properties(probe, pkg, props);
            const std::size_t after_props = probe.position();
            diag << "ver=" << pkg.header().package_version
                 << " lic=" << pkg.header().licensee_version
                 << " tables(n=" << pkg.names().size() << ",i=" << pkg.imports().size()
                 << ",e=" << pkg.exports().size() << ") "
                 << "Export='" << exp->object_name << "' class='" << exp->class_label
                 << "' off=" << exp->serial_offset << " sz=" << exp->serial_size
                 << " propsOk=" << (props_ok ? "true" : "false")
                 << " hex@" << after_props << "="
                 << hex_preview(slice.subspan(std::min(after_props, slice.size())), 32) << "; ";
        }
    }

    if (best_score > 0.0) {
        return true;
    }

    out_diagnostics = diag.str();
    out_error = "All UModel binary profiles failed on .xcm export. " + out_diagnostics;
    return false;
}

bool XcmBspParser::extract_ue1_polys(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    BspScene& out_scene,
    std::string& out_profile_name,
    std::string& out_error,
    float world_scale
) {
    std::vector<const Ue1ExportEntry*> poly_exports;
    for (const auto& exp : pkg.exports()) {
        if (to_lower_ascii(exp.class_label) == "polys" && exp.serial_size > 0 && exp.serial_offset >= 0) {
            poly_exports.push_back(&exp);
        }
    }
    if (poly_exports.empty()) {
        out_error = "No UModel or UPolys geometry exports found in UE1 .xcm package.";
        return false;
    }

    for (TransOwnerMode owner_mode : {TransOwnerMode::None, TransOwnerMode::Suffix, TransOwnerMode::Prefix}) {
        BspScene attempt{};
        attempt.map_label = pkg.file_label();
        attempt.format_label = (owner_mode == TransOwnerMode::None)
                                   ? format_name(XcmFormat::Ue1PolysBrush)
                                   : (owner_mode == TransOwnerMode::Suffix ? "UE1 Polys Brush (TTrans Suffix)"
                                                                           : "UE1 Polys Brush (TTrans)");

        std::unordered_map<std::string, std::size_t> batch_index;
        Vec3f bmin{std::numeric_limits<float>::max(), std::numeric_limits<float>::max(), std::numeric_limits<float>::max()};
        Vec3f bmax{std::numeric_limits<float>::lowest(), std::numeric_limits<float>::lowest(), std::numeric_limits<float>::lowest()};
        std::size_t total_polys = 0;
        std::size_t total_verts = 0;

        for (const auto* exp : poly_exports) {
            const std::size_t start = static_cast<std::size_t>(exp->serial_offset);
            const std::size_t size = static_cast<std::size_t>(exp->serial_size);
            if (start >= raw_bytes.size() || size > raw_bytes.size() - start) continue;

            BinaryReader reader(raw_bytes.subspan(start, size));
            if (!skip_has_stack(reader, exp->object_flags)) continue;

            std::unordered_map<std::string, TaggedProperty> props;
            if (!parse_tagged_properties(reader, pkg, props)) continue;

            if (owner_mode == TransOwnerMode::Prefix) {
                std::int32_t owner_ref = 0;
                if (!reader.read_compact_index(owner_ref)) continue;
            }
            std::int32_t num_polys = 0, max_polys = 0;
            if (!reader.read_i32(num_polys) || !reader.read_i32(max_polys) ||
                num_polys <= 0 || num_polys > 200000) {
                continue;
            }
            if (owner_mode == TransOwnerMode::Suffix) {
                std::int32_t owner_ref = 0;
                if (!reader.read_compact_index(owner_ref)) continue;
            }

            for (std::int32_t p = 0; p < num_polys; ++p) {
                std::int32_t num_verts = 0;
                if (!reader.read_compact_index(num_verts) || num_verts < 0 || num_verts > 64) break;
                Vec3f base{}, normal{}, tex_u{}, tex_v{};
                if (!read_vec3(reader, base) || !read_vec3(reader, normal) ||
                    !read_vec3(reader, tex_u) || !read_vec3(reader, tex_v)) {
                    break;
                }
                std::vector<Vec3f> ue_verts(static_cast<std::size_t>(num_verts));
                bool ok_verts = true;
                for (auto& v : ue_verts) {
                    if (!read_vec3(reader, v) || !is_finite_vec3(v)) {
                        ok_verts = false;
                        break;
                    }
                }
                if (!ok_verts) break;

                std::uint32_t poly_flags = 0;
                std::int32_t actor_ref = 0, tex_ref = 0, item_name = 0, i_link = 0, i_brush_poly = 0;
                std::int16_t pan_u = 0, pan_v = 0;
                if (!reader.read_u32(poly_flags) ||
                    !reader.read_compact_index(actor_ref) ||
                    !reader.read_compact_index(tex_ref) ||
                    !reader.read_compact_index(item_name) ||
                    !reader.read_compact_index(i_link) ||
                    !reader.read_compact_index(i_brush_poly) ||
                    !reader.read_i16(pan_u) ||
                    !reader.read_i16(pan_v)) {
                    break;
                }

                if (num_verts < 3 || (poly_flags & kPfInvisible) != 0) continue;

                const std::string resolved = resolve_ue1_texture_key(pkg, tex_ref);
                const std::string batch_key = resolved.empty() ? "__untextured__" : resolved;
                std::size_t b_idx = 0;
                if (const auto it = batch_index.find(batch_key); it != batch_index.end()) {
                    b_idx = it->second;
                } else {
                    b_idx = attempt.batches.size();
                    batch_index[batch_key] = b_idx;
                    BspMaterialBatch batch;
                    batch.texture_key = batch_key;
                    batch.texture_ref = tex_ref;
                    batch.poly_flags = poly_flags;
                    batch.masked = (poly_flags & kPfMasked) != 0;
                    batch.translucent = (poly_flags & kPfTranslucent) != 0;
                    batch.two_sided = (poly_flags & kPfTwoSided) != 0;
                    batch.unlit = (poly_flags & kPfUnlit) != 0;
                    batch.modulated = (poly_flags & kPfModulated) != 0;
                    batch.uvs_normalized = false;
                    attempt.batches.push_back(std::move(batch));
                }

                const Vec3f gl_n = normalize3(ue_to_gl(normal, 1.0f));
                std::vector<BspVertex> poly;
                poly.reserve(ue_verts.size());
                for (const auto& p_ue : ue_verts) {
                    const Vec3f p_gl = ue_to_gl(p_ue, world_scale);
                    const Vec3f delta{p_ue.x - base.x, p_ue.y - base.y, p_ue.z - base.z};
                    const float u = (dot3(delta, tex_u) + static_cast<float>(pan_u)) / 256.0f;
                    const float v = (dot3(delta, tex_v) + static_cast<float>(pan_v)) / 256.0f;
                    update_bounds(p_gl, bmin, bmax);
                    poly.push_back({p_gl.x, p_gl.y, p_gl.z, gl_n.x, gl_n.y, gl_n.z, u, v});
                }

                auto& out_verts = attempt.batches[b_idx].vertices;
                for (std::size_t k = 1; k + 1 < poly.size(); ++k) {
                    out_verts.push_back(poly[0]);
                    out_verts.push_back(poly[k]);
                    out_verts.push_back(poly[k + 1]);
                    ++attempt.triangle_count;
                    total_verts += 3;
                }
                ++total_polys;
            }
        }

        if (attempt.triangle_count > 0) {
            attempt.polygon_count = total_polys;
            attempt.node_count = total_polys;
            attempt.vertex_count = total_verts;
            attempt.surf_count = attempt.batches.size();
            finalize_bounds(attempt, bmin, bmax);
            out_profile_name = attempt.format_label;
            out_scene = std::move(attempt);
            return true;
        }
    }

    out_error = "UPolys exports were found, but produced 0 visible triangles.";
    return false;
}

bool XcmBspParser::parse_xcm1_standalone(
    std::span<const std::uint8_t> raw_bytes,
    std::string_view map_label,
    BspScene& out_scene,
    std::string& out_error,
    float world_scale
) {
    out_scene = {};
    out_scene.map_label = std::string(map_label);
    out_scene.format_label = format_name(XcmFormat::XcmStandaloneBsp);

    if (raw_bytes.size() < 48) {
        out_error = "XCM1 file shorter than 48-byte header.";
        return false;
    }

    BinaryReader r(raw_bytes);
    std::uint32_t magic = 0, version = 0, flags = 0;
    std::uint32_t material_count = 0, vertex_count = 0, polygon_count = 0;
    Vec3f hdr_min{}, hdr_max{};
    if (!r.read_u32(magic) || magic != kXcm1Magic ||
        !r.read_u32(version) || !r.read_u32(flags) ||
        !r.read_u32(material_count) || !r.read_u32(vertex_count) ||
        !r.read_u32(polygon_count) ||
        !read_vec3(r, hdr_min) || !read_vec3(r, hdr_max)) {
        out_error = "Truncated XCM1 BSP header.";
        return false;
    }

    if (version == 0 || version > 16) {
        out_error = "Unsupported XCM1 header version: " + std::to_string(version);
        return false;
    }
    if (version >= 2 && r.remaining() >= 8) {
        // Optional v2 extended header fields (map index + reserved flags)
        std::uint32_t ext_map_index = 0, ext_flags = 0;
        r.read_u32(ext_map_index);
        r.read_u32(ext_flags);
    }

    if (material_count > 16384 || vertex_count > 500000 || polygon_count > 500000) {
        out_error = "XCM1 table counts exceed safe parser bounds.";
        return false;
    }

    struct MatDef {
        std::string key;
        std::uint32_t poly_flags = 0;
    };
    std::vector<MatDef> materials;
    materials.reserve(material_count);
    for (std::uint32_t i = 0; i < material_count; ++i) {
        std::uint16_t name_len = 0;
        if (!r.read_u16(name_len) || name_len > 512 || name_len > r.remaining()) {
            out_error = "Truncated XCM1 material name.";
            return false;
        }
        std::vector<std::uint8_t> name_bytes(name_len);
        if (name_len > 0 && !r.read_bytes(name_bytes)) {
            out_error = "Failed reading XCM1 material name.";
            return false;
        }
        std::string raw_name(reinterpret_cast<const char*>(name_bytes.data()), name_bytes.size());
        std::uint32_t poly_flags = 0;
        float rgb[3] = {};
        if (!r.read_u32(poly_flags) ||
            !r.read_f32(rgb[0]) || !r.read_f32(rgb[1]) || !r.read_f32(rgb[2])) {
            out_error = "Truncated XCM1 material metadata.";
            return false;
        }
        materials.push_back({sanitize_material_key(raw_name), poly_flags});
    }

    const bool ue_z_up = (flags & kXcmFlagUeZUp) != 0;
    std::vector<BspVertex> vertices(vertex_count);
    for (std::uint32_t i = 0; i < vertex_count; ++i) {
        Vec3f pos{}, norm{};
        float u = 0.0f, v = 0.0f;
        if (!read_vec3(r, pos) || !read_vec3(r, norm) || !r.read_f32(u) || !r.read_f32(v)) {
            out_error = "Truncated XCM1 vertex table.";
            return false;
        }
        const Vec3f out_p = ue_z_up ? ue_to_gl(pos, world_scale) : pos;
        const Vec3f out_n = ue_z_up ? normalize3(ue_to_gl(norm, 1.0f)) : norm;
        vertices[i] = {out_p.x, out_p.y, out_p.z, out_n.x, out_n.y, out_n.z, u, v};
    }

    std::unordered_map<std::string, std::size_t> batch_index;
    Vec3f bmin{std::numeric_limits<float>::max(), std::numeric_limits<float>::max(), std::numeric_limits<float>::max()};
    Vec3f bmax{std::numeric_limits<float>::lowest(), std::numeric_limits<float>::lowest(), std::numeric_limits<float>::lowest()};
    std::size_t visible_polys = 0;
    std::size_t emitted_verts = 0;

    for (std::uint32_t p = 0; p < polygon_count; ++p) {
        std::uint32_t mat_idx = 0, poly_flags = 0;
        std::uint16_t poly_vert_count = 0;
        if (!r.read_u32(mat_idx) || !r.read_u32(poly_flags) || !r.read_u16(poly_vert_count)) {
            out_error = "Truncated XCM1 polygon header.";
            return false;
        }
        if (poly_vert_count > 256) {
            out_error = "Invalid XCM1 polygon vertex count.";
            return false;
        }
        std::vector<std::uint32_t> indices(poly_vert_count);
        for (std::uint16_t k = 0; k < poly_vert_count; ++k) {
            if (!r.read_u32(indices[k])) {
                out_error = "Truncated XCM1 polygon index buffer.";
                return false;
            }
        }
        if (poly_vert_count < 3) continue;

        const std::string mat_key = (mat_idx < materials.size()) ? materials[mat_idx].key : "__untextured__";
        const std::uint32_t combined_flags = poly_flags | ((mat_idx < materials.size()) ? materials[mat_idx].poly_flags : 0U);
        if ((combined_flags & kPfInvisible) != 0) continue;

        bool valid_poly = true;
        for (std::uint32_t idx : indices) {
            if (idx >= vertices.size()) {
                valid_poly = false;
                break;
            }
        }
        if (!valid_poly) continue;

        std::size_t b_idx = 0;
        if (const auto it = batch_index.find(mat_key); it != batch_index.end()) {
            b_idx = it->second;
        } else {
            b_idx = out_scene.batches.size();
            batch_index[mat_key] = b_idx;
            BspMaterialBatch batch;
            batch.texture_key = mat_key;
            batch.texture_ref = static_cast<std::int32_t>(mat_idx + 1);
            batch.poly_flags = combined_flags;
            batch.masked = (combined_flags & kPfMasked) != 0;
            batch.translucent = (combined_flags & kPfTranslucent) != 0;
            batch.two_sided = (combined_flags & kPfTwoSided) != 0;
            batch.unlit = (combined_flags & kPfUnlit) != 0;
            batch.modulated = (combined_flags & kPfModulated) != 0;
            batch.uvs_normalized = true;
            out_scene.batches.push_back(std::move(batch));
        }

        const auto& v0 = vertices[indices[0]];
        const auto& v1 = vertices[indices[1]];
        const auto& v2 = vertices[indices[2]];
        const Vec3f face_n = normalize3(cross3(
            {v1.x - v0.x, v1.y - v0.y, v1.z - v0.z},
            {v2.x - v0.x, v2.y - v0.y, v2.z - v0.z}
        ));

        auto& out_verts = out_scene.batches[b_idx].vertices;
        for (std::size_t k = 1; k + 1 < indices.size(); ++k) {
            const std::uint32_t tri_idx[3] = {indices[0], indices[k], indices[k + 1]};
            for (std::uint32_t vi : tri_idx) {
                BspVertex v = vertices[vi];
                const float n_len = v.nx * v.nx + v.ny * v.ny + v.nz * v.nz;
                if (n_len < 1e-6f) {
                    v.nx = face_n.x;
                    v.ny = face_n.y;
                    v.nz = face_n.z;
                }
                update_bounds({v.x, v.y, v.z}, bmin, bmax);
                out_verts.push_back(v);
                ++emitted_verts;
            }
            ++out_scene.triangle_count;
        }
        ++visible_polys;
    }

    out_scene.point_count = vertices.size();
    out_scene.polygon_count = visible_polys;
    out_scene.node_count = visible_polys;
    out_scene.surf_count = out_scene.batches.size();
    out_scene.vertex_count = emitted_verts;
    finalize_bounds(out_scene, bmin, bmax);

    if (out_scene.triangle_count == 0) {
        out_error = "XCM1 file parsed cleanly, but produced 0 visible triangles.";
        return false;
    }
    return true;
}

XcmParseResult XcmBspParser::parse_bytes(
    std::span<const std::uint8_t> bytes,
    std::string_view map_label,
    float world_scale
) {
    XcmParseResult result;
    const XcmFormat fmt = detect_format(bytes);
    result.format = fmt;
    result.diagnostic_hex = hex_preview(bytes, 32);

    if (fmt == XcmFormat::Ue1PackageBsp) {
        if (!result.package.parse(bytes, map_label)) {
            result.error = "Invalid UE1 .xcm package: " + result.package.error();
            return result;
        }

        std::string bsp_err;
        if (extract_umodel_multi_profile(
                bytes, result.package, result.scene,
                result.profile_name, result.diagnostics, bsp_err, world_scale)) {
            collect_referenced_packages(result.scene, result.referenced_packages);
            result.ok = true;
            return result;
        }

        std::string poly_err;
        std::string poly_profile;
        if (extract_ue1_polys(bytes, result.package, result.scene, poly_profile, poly_err, world_scale)) {
            result.format = XcmFormat::Ue1PolysBrush;
            result.profile_name = poly_profile;
            collect_referenced_packages(result.scene, result.referenced_packages);
            result.ok = true;
            return result;
        }

        result.error = bsp_err + " | Polys fallback: " + poly_err;
        return result;
    }

    if (fmt == XcmFormat::XcmStandaloneBsp) {
        if (parse_xcm1_standalone(bytes, map_label, result.scene, result.error, world_scale)) {
            result.profile_name = format_name(XcmFormat::XcmStandaloneBsp);
            collect_referenced_packages(result.scene, result.referenced_packages);
            result.ok = true;
        }
        return result;
    }

    result.error = "Unrecognized .xcm header (expected UE1 0x9E2A83C1 or XCM1 0x314D4358). First bytes: " +
                   result.diagnostic_hex;
    return result;
}

XcmParseResult XcmBspParser::load_from_vfs(
    const Ue1Vfs& vfs,
    std::string_view map_query,
    std::vector<std::uint8_t>& out_raw_bytes,
    float world_scale
) {
    XcmParseResult result;
    const auto entry = vfs.resolve_map(map_query);
    if (!entry.has_value()) {
        result.error = "Map not found in case-insensitive VFS: " + std::string(map_query);
        return result;
    }

    std::string read_err;
    if (!vfs.read_all_bytes(entry->virtual_path, out_raw_bytes, read_err)) {
        result.error = read_err;
        return result;
    }
    return parse_bytes(out_raw_bytes, entry->virtual_path, world_scale);
}

} // namespace enforcer
