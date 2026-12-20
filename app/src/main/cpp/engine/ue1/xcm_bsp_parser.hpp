#pragma once

#include "engine/ue1/ue1_bsp.hpp"
#include "engine/ue1/ue1_package.hpp"
#include "engine/vfs/ue1_vfs.hpp"

#include <cstddef>
#include <cstdint>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace enforcer {

enum class XcmFormat : int {
    Unknown = 0,
    Ue1PackageBsp = 1,
    Ue1PolysBrush = 2,
    XcmStandaloneBsp = 3,
};

/// How TTransArray<T> serializes its UObject* Owner compact-index reference.
enum class TransOwnerMode : int {
    None = 0,
    Prefix = 1, // Custom build: Owner before Num
    Suffix = 2, // Vanilla UE1 TTransArray: Owner after array elements
};

/// Wire-level serialization profile selected when decoding a UE1 / X-COM: Enforcer UModel export.
struct XcmModelProfile {
    const char* name = "UE1 v69 (Standard)";
    TransOwnerMode trans_owner_mode = TransOwnerMode::None;
    bool leaf_i16 = false;          // FBspNode::iLeaf[2] serialized as SWORD (i16) instead of INT (i32)
    bool int32_indices = false;     // Node/Surf/Vert indices serialized as fixed i32 instead of CompactIndex
    bool has_surf_actor = true;     // FBspSurf includes trailing Actor object ref
    bool omit_render_bound = false; // FBspNode omits iRenderBound index
};

struct XcmParseResult {
    bool ok = false;
    XcmFormat format = XcmFormat::Unknown;
    std::string profile_name;
    std::string error;
    std::string diagnostic_hex;
    std::string diagnostics;
    BspScene scene{};
    Ue1Package package{}; // populated when format is Ue1PackageBsp or Ue1PolysBrush
    std::vector<std::string> referenced_packages;
};

/// Direct binary parser for X-COM: Enforcer .xcm (and .unr) map packages.
/// Decodes BSP nodes, vertices, polygons, surface flags, and planar UV mappings directly from
/// custom UE1 v69 serialization layouts without relying on external UModel export:
///  1. Multi-profile UModel BSP decoder (Standard v69, TTransArray Owner, Leaf16, Int32 Refs, etc.)
///  2. UPolys brush polygon fallback (with or without TTransArray Owner prefix)
///  3. Standalone XCM1 binary BSP container ("XCM1" / 0x314D4358)
///  4. Binary layout diagnostics when an unknown variant is encountered
class XcmBspParser final {
public:
    static constexpr std::uint32_t kXcm1Magic = 0x314D4358U; // "XCM1" little-endian
    static constexpr std::uint32_t kXcmFlagUeZUp = 0x00000001U;

    [[nodiscard]] static XcmFormat detect_format(std::span<const std::uint8_t> bytes) noexcept;

    [[nodiscard]] static XcmParseResult parse_bytes(
        std::span<const std::uint8_t> bytes,
        std::string_view map_label,
        float world_scale = 1.0f / 64.0f
    );

    /// Resolves a map file (.xcm or .unr) through the case-insensitive VFS and parses its BSP geometry.
    [[nodiscard]] static XcmParseResult load_from_vfs(
        const Ue1Vfs& vfs,
        std::string_view map_query,
        std::vector<std::uint8_t>& out_raw_bytes,
        float world_scale = 1.0f / 64.0f
    );

    [[nodiscard]] static std::string format_name(XcmFormat fmt) noexcept;

private:
    static bool extract_umodel_multi_profile(
        std::span<const std::uint8_t> raw_bytes,
        const Ue1Package& pkg,
        BspScene& out_scene,
        std::string& out_profile_name,
        std::string& out_diagnostics,
        std::string& out_error,
        float world_scale
    );

    static bool try_decode_umodel_profile(
        std::span<const std::uint8_t> export_slice,
        const Ue1Package& pkg,
        const Ue1ExportEntry& exp,
        const XcmModelProfile& profile,
        BspScene& out_scene,
        double& out_score,
        std::string& out_error,
        float world_scale
    );

    static bool extract_ue1_polys(
        std::span<const std::uint8_t> raw_bytes,
        const Ue1Package& pkg,
        BspScene& out_scene,
        std::string& out_profile_name,
        std::string& out_error,
        float world_scale
    );

    static bool parse_xcm1_standalone(
        std::span<const std::uint8_t> raw_bytes,
        std::string_view map_label,
        BspScene& out_scene,
        std::string& out_error,
        float world_scale
    );

    static void collect_referenced_packages(
        const BspScene& scene,
        std::vector<std::string>& out_packages
    );

    static std::string hex_preview(std::span<const std::uint8_t> bytes, std::size_t max_bytes = 32);
};

} // namespace enforcer
