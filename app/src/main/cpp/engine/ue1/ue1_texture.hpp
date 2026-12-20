#pragma once

#include "engine/ue1/ue1_package.hpp"

#include <array>
#include <cstdint>
#include <span>
#include <string>
#include <unordered_map>
#include <vector>

namespace enforcer {

struct RgbaColor {
    std::uint8_t r = 0;
    std::uint8_t g = 0;
    std::uint8_t b = 0;
    std::uint8_t a = 255;
};

struct Ue1Palette {
    std::string name;
    std::vector<RgbaColor> colors; // typically 256 RGBA entries
};

struct Ue1DecodedTexture {
    std::string name;
    std::string key;       // lowercase lookup key (e.g. "urban.brick01" or "local.brick01")
    std::int32_t width = 0;
    std::int32_t height = 0;
    bool masked = false;
    std::uint8_t format = 0; // 0 = TEXF_P8
    std::vector<std::uint8_t> rgba_pixels; // width * height * 4 bytes
};

/// Decodes a UE1 UPalette export into RGBA color entries.
bool decode_ue1_palette(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    const Ue1ExportEntry& exp,
    Ue1Palette& out_palette
);

/// Decodes a UE1 TEXF_P8 UTexture export (with palette lookup) into RGBA8 pixels.
bool decode_ue1_p8_texture(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    const Ue1ExportEntry& exp,
    const std::unordered_map<std::int32_t, Ue1Palette>& local_palettes,
    Ue1DecodedTexture& out_texture,
    std::string& out_error
);

/// Decodes all UPalette and TEXF_P8 UTexture exports present in a UE1 package.
std::vector<Ue1DecodedTexture> decode_all_p8_textures(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    std::string_view package_prefix = "local"
);

} // namespace enforcer
