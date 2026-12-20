#pragma once

#include "engine/ue1/ue1_bsp.hpp"
#include "engine/ue1/ue1_package.hpp"
#include "engine/vfs/ue1_vfs.hpp"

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

struct XcmParseResult {
    bool ok = false;
    XcmFormat format = XcmFormat::Unknown;
    std::string error;
    std::string diagnostic_hex;
    BspScene scene{};
    Ue1Package package{}; // populated when format is Ue1PackageBsp or Ue1PolysBrush
    std::vector<std::string> referenced_packages;
};

/// Dedicated parser for X-COM: Enforcer .xcm map files.
/// Supports:
///  1. UE1 v69 package containers (0x9E2A83C1) with UModel BSP trees.
///  2. UE1 v69 package containers with UPolys brush polygon fallback.
///  3. Standalone XCM1 binary BSP containers (magic "XCM1" / 0x314D4358).
///  4. Actionable header diagnostics when an unrecognized binary variant is opened.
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
    static bool extract_ue1_polys(
        std::span<const std::uint8_t> raw_bytes,
        const Ue1Package& pkg,
        BspScene& out_scene,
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
