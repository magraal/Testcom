#include "engine/ue1/ue1_bsp.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <unordered_map>

namespace enforcer {

namespace {

constexpr std::uint32_t kRfHasStack = 0x02000000U;
constexpr std::uint32_t kPfInvisible = 0x00000001U;
constexpr std::uint32_t kPfMasked = 0x00000002U;
constexpr std::uint32_t kPfTranslucent = 0x00000004U;
constexpr std::uint32_t kPfTwoSided = 0x00000100U;

std::string to_lower_str(std::string_view sv) {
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

Vec3f ue_to_gl(const Vec3f& ue, float scale) noexcept {
    // UE1: LH Z-up (X fwd, Y right, Z up) -> GL: RH Y-up (X right, Y up, -Z fwd)
    return {ue.y * scale, ue.z * scale, -ue.x * scale};
}

Vec3f normalize3(const Vec3f& v) noexcept {
    const float len = std::sqrt(v.x * v.x + v.y * v.y + v.z * v.z);
    if (len < 1e-6f) {
        return {0.0f, 1.0f, 0.0f};
    }
    return {v.x / len, v.y / len, v.z / len};
}

bool read_vec3(BinaryReader& r, Vec3f& out) noexcept {
    return r.read_f32(out.x) && r.read_f32(out.y) && r.read_f32(out.z);
}

bool read_array_index(BinaryReader& r, std::uint32_t& out) noexcept {
    std::uint8_t b0 = 0;
    if (!r.read_u8(b0)) return false;
    if ((b0 & 0x80U) == 0) {
        out = b0;
        return true;
    }
    std::uint8_t b1 = 0;
    if (!r.read_u8(b1)) return false;
    if ((b0 & 0x40U) == 0) {
        out = (static_cast<std::uint32_t>(b0 & 0x3FU) << 8U) | b1;
        return true;
    }
    std::uint8_t b2 = 0, b3 = 0;
    if (!r.read_u8(b2) || !r.read_u8(b3)) return false;
    out = (static_cast<std::uint32_t>(b0 & 0x3FU) << 24U) |
          (static_cast<std::uint32_t>(b1) << 16U) |
          (static_cast<std::uint32_t>(b2) << 8U) |
          b3;
    return true;
}

std::string resolve_texture_key(const Ue1Package& pkg, std::int32_t tex_ref) {
    if (tex_ref == 0) {
        return "";
    }
    if (tex_ref > 0) {
        const std::size_t idx = static_cast<std::size_t>(tex_ref - 1);
        if (idx < pkg.exports().size()) {
            return "local." + to_lower_str(pkg.exports()[idx].object_name);
        }
        return "";
    }
    const std::size_t idx = static_cast<std::size_t>(-tex_ref - 1);
    if (idx < pkg.imports().size()) {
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
            return to_lower_str(pkg_name + "." + imp.object_name);
        }
        return to_lower_str(imp.object_name);
    }
    return "";
}

struct BspNodeRaw {
    std::int32_t i_vert_pool = 0;
    std::int32_t i_surf = 0;
    std::uint8_t num_vertices = 0;
};

struct BspSurfRaw {
    std::int32_t texture_ref = 0;
    std::uint32_t poly_flags = 0;
    std::int32_t p_base = 0;
    std::int32_t v_normal = 0;
    std::int32_t v_texture_u = 0;
    std::int32_t v_texture_v = 0;
    std::int16_t pan_u = 0;
    std::int16_t pan_v = 0;
};

} // namespace

bool parse_tagged_properties(
    BinaryReader& reader,
    const Ue1Package& pkg,
    std::unordered_map<std::string, TaggedProperty>& out_props
) {
    out_props.clear();
    // Safe cap prevents runaway loops on malformed exports while covering large maps
    for (int iter = 0; iter < 4096; ++iter) {
        std::int32_t name_idx = 0;
        if (!reader.read_compact_index(name_idx)) {
            return false;
        }
        if (name_idx < 0 || static_cast<std::size_t>(name_idx) >= pkg.names().size()) {
            return false;
        }
        const std::string& prop_name = pkg.names()[static_cast<std::size_t>(name_idx)].name;
        if (prop_name == "None") {
            return true;
        }

        std::uint8_t info = 0;
        if (!reader.read_u8(info)) {
            return false;
        }
        const std::uint8_t type = info & 0x0FU;
        const std::uint8_t size_type = (info >> 4U) & 0x07U;
        const bool array_flag = (info & 0x80U) != 0;

        std::string struct_name;
        if (type == 10) {
            std::int32_t struct_idx = 0;
            if (!reader.read_compact_index(struct_idx)) return false;
            if (struct_idx < 0 || static_cast<std::size_t>(struct_idx) >= pkg.names().size()) {
                return false;
            }
            struct_name = pkg.names()[static_cast<std::size_t>(struct_idx)].name;
        }

        std::uint32_t prop_size = 0;
        switch (size_type) {
            case 0: prop_size = 1; break;
            case 1: prop_size = 2; break;
            case 2: prop_size = 4; break;
            case 3: prop_size = 12; break;
            case 4: prop_size = 16; break;
            case 5: {
                std::uint8_t s = 0;
                if (!reader.read_u8(s)) return false;
                prop_size = s;
                break;
            }
            case 6: {
                std::uint16_t s = 0;
                if (!reader.read_u16(s)) return false;
                prop_size = s;
                break;
            }
            case 7: {
                if (!reader.read_u32(prop_size)) return false;
                break;
            }
            default: break;
        }

        if (array_flag && type != 3) {
            std::uint32_t arr_idx = 0;
            if (!read_array_index(reader, arr_idx)) return false;
        }

        TaggedProperty prop;
        prop.name = prop_name;
        prop.type = type;
        prop.struct_name = std::move(struct_name);

        if (type == 3) {
            prop.bool_value = array_flag;
        } else {
            if (prop_size > reader.remaining()) {
                return false;
            }
            // Skip payload safely while keeping position valid
            std::vector<std::uint8_t> tmp(prop_size);
            if (prop_size > 0 && !reader.read_bytes(tmp)) {
                return false;
            }
        }
        out_props[to_lower_str(prop_name)] = std::move(prop);
    }
    return false;
}

bool extract_bsp_scene(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    BspScene& out_scene,
    std::string& out_error,
    float world_scale
) {
    out_scene = {};
    out_scene.map_label = pkg.file_label();

    // Find main UModel export (prefer "MyLevel", otherwise largest Model export)
    const Ue1ExportEntry* model_export = nullptr;
    for (const auto& exp : pkg.exports()) {
        if (exp.class_label == "Model" && exp.serial_size > 0 && exp.serial_offset >= 0) {
            if (exp.object_name == "MyLevel") {
                model_export = &exp;
                break;
            }
            if (!model_export || exp.serial_size > model_export->serial_size) {
                model_export = &exp;
            }
        }
    }

    if (!model_export) {
        out_error = "No UModel BSP export found in package.";
        return false;
    }

    const std::size_t start = static_cast<std::size_t>(model_export->serial_offset);
    const std::size_t size = static_cast<std::size_t>(model_export->serial_size);
    if (start >= raw_bytes.size() || start + size > raw_bytes.size()) {
        out_error = "UModel export slice exceeds file size.";
        return false;
    }

    BinaryReader reader(raw_bytes.subspan(start, size));

    if ((model_export->object_flags & kRfHasStack) != 0) {
        std::int32_t node = 0, state_node = 0, latent = 0, offset = 0;
        std::uint32_t probe_lo = 0, probe_hi = 0;
        reader.read_compact_index(node);
        reader.read_compact_index(state_node);
        reader.read_u32(probe_lo);
        reader.read_u32(probe_hi);
        reader.read_i32(latent);
        if (node != 0) reader.read_compact_index(offset);
    }

    std::unordered_map<std::string, TaggedProperty> props;
    if (!parse_tagged_properties(reader, pkg, props)) {
        out_error = "Failed to parse UModel tagged properties.";
        return false;
    }

    // UPrimitive bounding box (25 bytes) + bounding sphere (16 bytes)
    Vec3f box_min{}, box_max{};
    std::uint8_t box_valid = 0;
    float sph[4] = {};
    if (!read_vec3(reader, box_min) || !read_vec3(reader, box_max) || !reader.read_u8(box_valid) ||
        !reader.read_f32(sph[0]) || !reader.read_f32(sph[1]) ||
        !reader.read_f32(sph[2]) || !reader.read_f32(sph[3])) {
        out_error = "Truncated UPrimitive bounds inside UModel.";
        return false;
    }

    // Vectors
    std::int32_t vec_count = 0;
    if (!reader.read_compact_index(vec_count) || vec_count < 0 || vec_count > 200000) {
        out_error = "Invalid UModel Vectors count.";
        return false;
    }
    std::vector<Vec3f> vectors(static_cast<std::size_t>(vec_count));
    for (auto& v : vectors) {
        if (!read_vec3(reader, v)) {
            out_error = "Truncated UModel Vectors array.";
            return false;
        }
    }

    // Points
    std::int32_t pt_count = 0;
    if (!reader.read_compact_index(pt_count) || pt_count < 0 || pt_count > 200000) {
        out_error = "Invalid UModel Points count.";
        return false;
    }
    std::vector<Vec3f> points(static_cast<std::size_t>(pt_count));
    for (auto& p : points) {
        if (!read_vec3(reader, p)) {
            out_error = "Truncated UModel Points array.";
            return false;
        }
    }

    // Nodes (FBspNode)
    std::int32_t node_count = 0;
    if (!reader.read_compact_index(node_count) || node_count < 0 || node_count > 200000) {
        out_error = "Invalid UModel Nodes count.";
        return false;
    }
    std::vector<BspNodeRaw> nodes(static_cast<std::size_t>(node_count));
    for (auto& n : nodes) {
        float plane[4] = {};
        std::uint32_t zone_lo = 0, zone_hi = 0;
        std::uint8_t flags = 0, zone0 = 0, zone1 = 0, num_verts = 0;
        std::int32_t i_back = 0, i_front = 0, i_plane = 0, i_col = 0, i_ren = 0;
        std::int32_t leaf0 = 0, leaf1 = 0;
        if (!reader.read_f32(plane[0]) || !reader.read_f32(plane[1]) ||
            !reader.read_f32(plane[2]) || !reader.read_f32(plane[3]) ||
            !reader.read_u32(zone_lo) || !reader.read_u32(zone_hi) ||
            !reader.read_u8(flags) ||
            !reader.read_compact_index(n.i_vert_pool) ||
            !reader.read_compact_index(n.i_surf) ||
            !reader.read_compact_index(i_back) ||
            !reader.read_compact_index(i_front) ||
            !reader.read_compact_index(i_plane) ||
            !reader.read_compact_index(i_col) ||
            !reader.read_compact_index(i_ren) ||
            !reader.read_u8(zone0) ||
            !reader.read_u8(zone1) ||
            !reader.read_u8(num_verts) ||
            !reader.read_i32(leaf0) ||
            !reader.read_i32(leaf1)) {
            out_error = "Truncated UModel FBspNode array.";
            return false;
        }
        n.num_vertices = num_verts;
    }

    // Surfs (FBspSurf)
    std::int32_t surf_count = 0;
    if (!reader.read_compact_index(surf_count) || surf_count < 0 || surf_count > 100000) {
        out_error = "Invalid UModel Surfs count.";
        return false;
    }
    std::vector<BspSurfRaw> surfs(static_cast<std::size_t>(surf_count));
    for (auto& s : surfs) {
        std::int32_t i_light = 0, i_brush = 0, actor_ref = 0;
        if (!reader.read_compact_index(s.texture_ref) ||
            !reader.read_u32(s.poly_flags) ||
            !reader.read_compact_index(s.p_base) ||
            !reader.read_compact_index(s.v_normal) ||
            !reader.read_compact_index(s.v_texture_u) ||
            !reader.read_compact_index(s.v_texture_v) ||
            !reader.read_compact_index(i_light) ||
            !reader.read_compact_index(i_brush) ||
            !reader.read_i16(s.pan_u) ||
            !reader.read_i16(s.pan_v) ||
            !reader.read_compact_index(actor_ref)) {
            out_error = "Truncated UModel FBspSurf array.";
            return false;
        }
    }

    // Verts (FVert)
    std::int32_t vert_count = 0;
    if (!reader.read_compact_index(vert_count) || vert_count < 0 || vert_count > 500000) {
        out_error = "Invalid UModel Verts count.";
        return false;
    }
    std::vector<std::int32_t> vert_points(static_cast<std::size_t>(vert_count));
    for (auto& vp : vert_points) {
        std::int32_t i_side = 0;
        if (!reader.read_compact_index(vp) || !reader.read_compact_index(i_side)) {
            out_error = "Truncated UModel FVert array.";
            return false;
        }
    }

    out_scene.vector_count = vectors.size();
    out_scene.point_count = points.size();
    out_scene.node_count = nodes.size();
    out_scene.surf_count = surfs.size();

    std::unordered_map<std::string, std::size_t> batch_index;
    float min_x = std::numeric_limits<float>::max();
    float min_y = std::numeric_limits<float>::max();
    float min_z = std::numeric_limits<float>::max();
    float max_x = std::numeric_limits<float>::lowest();
    float max_y = std::numeric_limits<float>::lowest();
    float max_z = std::numeric_limits<float>::lowest();

    for (const auto& node : nodes) {
        if (node.num_vertices < 3 || node.i_surf < 0 ||
            static_cast<std::size_t>(node.i_surf) >= surfs.size()) {
            continue;
        }
        const auto& surf = surfs[static_cast<std::size_t>(node.i_surf)];
        if ((surf.poly_flags & kPfInvisible) != 0) {
            continue;
        }
        if (node.i_vert_pool < 0 ||
            static_cast<std::size_t>(node.i_vert_pool + node.num_vertices) > vert_points.size()) {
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

        const Vec3f gl_n = normalize3(ue_to_gl(raw_n, 1.0f));
        const std::string key = resolve_texture_key(pkg, surf.texture_ref);
        const std::string batch_key = key.empty() ? "__untextured__" : key;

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
            out_scene.batches.push_back(std::move(batch));
        }

        std::vector<BspVertex> poly;
        poly.reserve(node.num_vertices);
        bool poly_ok = true;
        for (int k = 0; k < node.num_vertices; ++k) {
            const std::int32_t pt_idx = vert_points[static_cast<std::size_t>(node.i_vert_pool + k)];
            if (pt_idx < 0 || static_cast<std::size_t>(pt_idx) >= points.size()) {
                poly_ok = false;
                break;
            }
            const Vec3f p_ue = points[static_cast<std::size_t>(pt_idx)];
            const Vec3f p_gl = ue_to_gl(p_ue, world_scale);
            const Vec3f delta{p_ue.x - base.x, p_ue.y - base.y, p_ue.z - base.z};

            // Normalize UV against standard 256px reference; renderer can rescale per decoded texture size
            const float u = (dot3(delta, tex_u) + static_cast<float>(surf.pan_u)) / 256.0f;
            const float v = (dot3(delta, tex_v) + static_cast<float>(surf.pan_v)) / 256.0f;

            min_x = std::min(min_x, p_gl.x);
            min_y = std::min(min_y, p_gl.y);
            min_z = std::min(min_z, p_gl.z);
            max_x = std::max(max_x, p_gl.x);
            max_y = std::max(max_y, p_gl.y);
            max_z = std::max(max_z, p_gl.z);

            poly.push_back({p_gl.x, p_gl.y, p_gl.z, gl_n.x, gl_n.y, gl_n.z, u, v});
        }
        if (!poly_ok || poly.size() < 3) continue;

        auto& out_verts = out_scene.batches[b_idx].vertices;
        for (std::size_t k = 1; k + 1 < poly.size(); ++k) {
            out_verts.push_back(poly[0]);
            out_verts.push_back(poly[k]);
            out_verts.push_back(poly[k + 1]);
            ++out_scene.triangle_count;
        }
    }

    if (out_scene.triangle_count > 0) {
        out_scene.bounds_min = {min_x, min_y, min_z};
        out_scene.bounds_max = {max_x, max_y, max_z};
        out_scene.bounds_center = {
            (min_x + max_x) * 0.5f,
            (min_y + max_y) * 0.5f,
            (min_z + max_z) * 0.5f
        };
        const float dx = max_x - min_x;
        const float dy = max_y - min_y;
        const float dz = max_z - min_z;
        out_scene.bounds_radius = std::max(1.0f, std::sqrt(dx * dx + dy * dy + dz * dz) * 0.5f);
    }

    return out_scene.triangle_count > 0;
}

} // namespace enforcer
