#pragma once

#include "engine/common/binary_reader.hpp"
#include "engine/ue1/ue1_package.hpp"

#include <cstdint>
#include <span>
#include <string>
#include <unordered_map>
#include <vector>

namespace enforcer {

struct Vec3f {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
};

struct TaggedProperty {
    std::string name;
    std::uint8_t type = 0;
    bool bool_value = false;
    std::string struct_name;
    std::span<const std::uint8_t> payload;
};

/// Reads UE1 UObject tagged properties up to the terminating "None" entry.
bool parse_tagged_properties(
    BinaryReader& reader,
    const Ue1Package& pkg,
    std::unordered_map<std::string, TaggedProperty>& out_props
);

struct BspVertex {
    float x = 0.0f;
    float y = 0.0f;
    float z = 0.0f;
    float nx = 0.0f;
    float ny = 1.0f;
    float nz = 0.0f;
    float u = 0.0f;
    float v = 0.0f;
};

struct BspMaterialBatch {
    std::string texture_key;       // lowercase "package.texture" or "local.<name>"
    std::int32_t texture_ref = 0;  // original UE1 object ref (>0 export, <0 import)
    std::uint32_t poly_flags = 0;
    bool masked = false;
    bool translucent = false;
    bool two_sided = false;
    bool unlit = false;
    bool modulated = false;
    bool uvs_normalized = false;
    std::vector<BspVertex> vertices; // triangle list (size % 3 == 0)
};

struct BspScene {
    std::string map_label;
    std::size_t vector_count = 0;
    std::size_t point_count = 0;
    std::size_t node_count = 0;
    std::size_t surf_count = 0;
    std::size_t polygon_count = 0;
    std::size_t vertex_count = 0;
    std::size_t triangle_count = 0;
    std::string format_label = "UE1 v69 UModel";
    std::string parse_diagnostics;
    Vec3f bounds_min{};
    Vec3f bounds_max{};
    Vec3f bounds_center{};
    float bounds_radius = 10.0f;
    std::vector<BspMaterialBatch> batches;
};

/// Extracts UModel BSP geometry from a parsed UE1 v69 .unr package and converts to OpenGL ES coordinates.
bool extract_bsp_scene(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    BspScene& out_scene,
    std::string& out_error,
    float world_scale = 1.0f / 64.0f
);

} // namespace enforcer
