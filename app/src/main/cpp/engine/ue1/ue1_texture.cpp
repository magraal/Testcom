#include "engine/ue1/ue1_texture.hpp"

#include "engine/common/binary_reader.hpp"
#include "engine/common/log.hpp"

#include <algorithm>
#include <cstdint>
#include <limits>
#include <unordered_map>

namespace enforcer {

namespace {

constexpr std::uint8_t kTexFormatP8 = 0;
constexpr std::uint32_t kPfMasked = 0x00000002U;
constexpr std::uint32_t kPfTranslucent = 0x00000004U;
constexpr std::uint32_t kPfModulated = 0x00000040U;
constexpr std::uint32_t kPfTwoSided = 0x00000100U;
constexpr std::uint32_t kPfNoSmooth = 0x00000800U;
constexpr std::uint32_t kPfUnlit = 0x00400000U;
constexpr std::int32_t kMaxTexDim = 2048;
constexpr int kMaxDecodeWarnPerPkg = 16;

bool is_valid_slice(std::size_t total_size, std::int32_t offset, std::int32_t size) noexcept {
    if (offset < 0 || size <= 0) return false;
    const std::size_t start = static_cast<std::size_t>(offset);
    const std::size_t len = static_cast<std::size_t>(size);
    return start < total_size && len <= (total_size - start);
}

std::string to_lower_ascii(std::string_view sv) {
    std::string out;
    out.reserve(sv.size());
    for (unsigned char c : sv) {
        out.push_back((c >= 'A' && c <= 'Z') ? static_cast<char>(c - 'A' + 'a') : static_cast<char>(c));
    }
    return out;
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

struct TextureTagMeta {
    std::int32_t palette_ref = 0;
    std::uint8_t format = 0;
    std::int32_t u_size = 0;
    std::int32_t v_size = 0;
    std::uint32_t poly_flags = 0;
};

bool skip_tagged_props_and_extract_texture_meta(
    BinaryReader& reader,
    const Ue1Package& pkg,
    TextureTagMeta* meta_out
) {
    for (int iter = 0; iter < 4096; ++iter) {
        std::int32_t name_idx = 0;
        if (!reader.read_compact_index(name_idx)) return false;
        if (name_idx < 0 || static_cast<std::size_t>(name_idx) >= pkg.names().size()) return false;
        const std::string prop_name = pkg.resolve_name(name_idx);
        if (prop_name == "None") return true;

        std::uint8_t info = 0;
        if (!reader.read_u8(info)) return false;
        const std::uint8_t type = info & 0x0FU;
        const std::uint8_t size_type = (info >> 4U) & 0x07U;
        const bool array_flag = (info & 0x80U) != 0;

        if (type == 10) {
            std::int32_t struct_idx = 0;
            if (!reader.read_compact_index(struct_idx)) return false;
            if (struct_idx < 0 || static_cast<std::size_t>(struct_idx) >= pkg.names().size()) return false;
        }

        std::uint32_t size = 0;
        switch (size_type) {
            case 0: size = 1; break;
            case 1: size = 2; break;
            case 2: size = 4; break;
            case 3: size = 12; break;
            case 4: size = 16; break;
            case 5: {
                std::uint8_t s = 0;
                if (!reader.read_u8(s)) return false;
                size = s;
                break;
            }
            case 6: {
                std::uint16_t s = 0;
                if (!reader.read_u16(s)) return false;
                size = s;
                break;
            }
            case 7:
                if (!reader.read_u32(size)) return false;
                break;
            default: break;
        }

        if (array_flag && type != 3) {
            std::uint32_t arr_idx = 0;
            if (!read_array_index(reader, arr_idx)) return false;
        }

        if (type == 3) {
            if (meta_out && array_flag) {
                const std::string lower = to_lower_ascii(prop_name);
                if (lower == "bmasked") meta_out->poly_flags |= kPfMasked;
                else if (lower == "bnosmooth") meta_out->poly_flags |= kPfNoSmooth;
                else if (lower == "btwosided") meta_out->poly_flags |= kPfTwoSided;
                else if (lower == "bmodulated") meta_out->poly_flags |= kPfModulated;
                else if (lower == "btransparent" || lower == "balphatexture") meta_out->poly_flags |= kPfTranslucent;
                else if (lower == "bunlit") meta_out->poly_flags |= kPfUnlit;
            }
            continue;
        }
        if (size > reader.remaining()) return false;

        std::vector<std::uint8_t> payload(size);
        if (size > 0 && !reader.read_bytes(payload)) return false;

        if (meta_out) {
            const std::string lower = to_lower_ascii(prop_name);
            BinaryReader p_reader(payload);
            if (lower == "palette" && type == 5) {
                p_reader.read_compact_index(meta_out->palette_ref);
            } else if (lower == "format" && type == 1) {
                p_reader.read_u8(meta_out->format);
            } else if (lower == "usize" && type == 2) {
                p_reader.read_i32(meta_out->u_size);
            } else if (lower == "vsize" && type == 2) {
                p_reader.read_i32(meta_out->v_size);
            } else if (lower == "polyflags" && type == 2) {
                std::int32_t pf = 0;
                if (p_reader.read_i32(pf)) meta_out->poly_flags = static_cast<std::uint32_t>(pf);
            }
        }
    }
    return false;
}

} // namespace

bool decode_ue1_palette(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    const Ue1ExportEntry& exp,
    Ue1Palette& out_palette
) {
    if (!is_valid_slice(raw_bytes.size(), exp.serial_offset, exp.serial_size)) return false;
    const std::size_t start = static_cast<std::size_t>(exp.serial_offset);
    const std::size_t size = static_cast<std::size_t>(exp.serial_size);

    BinaryReader reader(raw_bytes.subspan(start, size));
    if (!skip_tagged_props_and_extract_texture_meta(reader, pkg, nullptr)) {
        return false;
    }

    std::int32_t color_count = 0;
    if (!reader.read_compact_index(color_count) || color_count <= 0 || color_count > 1024) {
        return false;
    }
    const std::size_t needed_bytes = static_cast<std::size_t>(color_count) * 4U;
    if (reader.remaining() < needed_bytes) {
        return false;
    }

    out_palette.name = exp.object_name;
    out_palette.colors.resize(static_cast<std::size_t>(color_count));
    for (auto& c : out_palette.colors) {
        if (!reader.read_u8(c.r) || !reader.read_u8(c.g) ||
            !reader.read_u8(c.b) || !reader.read_u8(c.a)) {
            out_palette.colors.clear();
            return false;
        }
    }
    return true;
}

bool decode_ue1_p8_texture(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    const Ue1ExportEntry& exp,
    const std::unordered_map<std::int32_t, Ue1Palette>& local_palettes,
    Ue1DecodedTexture& out_texture,
    std::string& out_error
) {
    if (!is_valid_slice(raw_bytes.size(), exp.serial_offset, exp.serial_size)) {
        out_error = "Empty or out-of-bounds UTexture export.";
        return false;
    }
    const std::size_t start = static_cast<std::size_t>(exp.serial_offset);
    const std::size_t size = static_cast<std::size_t>(exp.serial_size);

    BinaryReader reader(raw_bytes.subspan(start, size));
    TextureTagMeta meta{};
    if (!skip_tagged_props_and_extract_texture_meta(reader, pkg, &meta)) {
        out_error = "Failed parsing UTexture properties.";
        return false;
    }

    if (meta.format != kTexFormatP8) {
        out_error = "Texture format is not TEXF_P8.";
        return false;
    }

    std::int32_t mip_count = 0;
    if (!reader.read_compact_index(mip_count) || mip_count <= 0 || mip_count > 16) {
        out_error = "Invalid UTexture mipmap count.";
        return false;
    }

    const Ue1Palette* pal = nullptr;
    if (meta.palette_ref > 0) {
        if (const auto it = local_palettes.find(meta.palette_ref); it != local_palettes.end()) {
            pal = &it->second;
        }
    }
    if (!pal) {
        const std::string lower_tex = to_lower_ascii(exp.object_name);
        if (!lower_tex.empty()) {
            for (const auto& [_, candidate] : local_palettes) {
                const std::string lower_pal = to_lower_ascii(candidate.name);
                if (lower_pal == lower_tex ||
                    lower_pal.rfind(lower_tex, 0) == 0 ||
                    lower_tex.rfind(lower_pal, 0) == 0) {
                    pal = &candidate;
                    break;
                }
            }
        }
    }
    if (!pal && !local_palettes.empty()) {
        pal = &local_palettes.begin()->second;
    }

    const bool masked = (meta.poly_flags & kPfMasked) != 0;
    const bool no_smooth = (meta.poly_flags & kPfNoSmooth) != 0;
    const bool two_sided = (meta.poly_flags & kPfTwoSided) != 0;
    const bool modulated = (meta.poly_flags & kPfModulated) != 0;
    const bool translucent = (meta.poly_flags & kPfTranslucent) != 0;
    const bool unlit = (meta.poly_flags & kPfUnlit) != 0;

    std::vector<Ue1MipLevel> mip_levels;
    mip_levels.reserve(static_cast<std::size_t>(mip_count));
    std::int32_t prev_w = std::numeric_limits<std::int32_t>::max();
    std::int32_t prev_h = std::numeric_limits<std::int32_t>::max();

    for (int m = 0; m < mip_count; ++m) {
        if (pkg.header().package_version >= 63) {
            std::uint32_t lazy_offset = 0;
            if (!reader.read_u32(lazy_offset)) {
                out_error = "Truncated mip lazy offset.";
                return false;
            }
        }
        std::int32_t data_len = 0;
        if (!reader.read_compact_index(data_len) || data_len < 0 ||
            static_cast<std::size_t>(data_len) > reader.remaining()) {
            out_error = "Invalid mipmap data length.";
            return false;
        }
        std::vector<std::uint8_t> mip_bytes(static_cast<std::size_t>(data_len));
        if (data_len > 0 && !reader.read_bytes(mip_bytes)) {
            out_error = "Truncated mipmap pixels.";
            return false;
        }
        std::int32_t u_sz = 0, v_sz = 0;
        std::uint8_t u_bits = 0, v_bits = 0;
        if (!reader.read_i32(u_sz) || !reader.read_i32(v_sz) ||
            !reader.read_u8(u_bits) || !reader.read_u8(v_bits)) {
            out_error = "Truncated mipmap dimensions.";
            return false;
        }

        const std::int32_t mw = u_sz > 0 ? u_sz : (m == 0 ? meta.u_size : 0);
        const std::int32_t mh = v_sz > 0 ? v_sz : (m == 0 ? meta.v_size : 0);
        if (mw <= 0 || mh <= 0 || mw > kMaxTexDim || mh > kMaxTexDim) {
            continue;
        }
        const std::size_t w_sz = static_cast<std::size_t>(mw);
        const std::size_t h_sz = static_cast<std::size_t>(mh);
        if (w_sz > std::numeric_limits<std::size_t>::max() / h_sz) continue;
        const std::size_t pixel_count = w_sz * h_sz;
        if (pixel_count > std::numeric_limits<std::size_t>::max() / 4U) continue;
        if (mip_bytes.size() < pixel_count) continue;

        if (mip_levels.empty() ||
            (mw == std::max<std::int32_t>(1, prev_w / 2) &&
             mh == std::max<std::int32_t>(1, prev_h / 2))) {
            Ue1MipLevel level;
            level.width = mw;
            level.height = mh;
            level.rgba_pixels.resize(pixel_count * 4U);
            for (std::size_t i = 0; i < pixel_count; ++i) {
                const std::uint8_t idx = mip_bytes[i];
                RgbaColor c{idx, idx, idx, static_cast<std::uint8_t>((masked && idx == 0) ? 0 : 255)};
                if (pal && idx < pal->colors.size()) {
                    c = pal->colors[idx];
                    c.a = (masked && idx == 0) ? 0 : 255;
                }
                level.rgba_pixels[i * 4U + 0] = c.r;
                level.rgba_pixels[i * 4U + 1] = c.g;
                level.rgba_pixels[i * 4U + 2] = c.b;
                level.rgba_pixels[i * 4U + 3] = c.a;
            }
            mip_levels.push_back(std::move(level));
            prev_w = mw;
            prev_h = mh;
        }
    }

    if (mip_levels.empty()) {
        out_error = "No valid mipmap levels decoded (missing/empty pixel buffer or bad dimensions).";
        return false;
    }

    out_texture.name = exp.object_name;
    out_texture.width = mip_levels[0].width;
    out_texture.height = mip_levels[0].height;
    out_texture.format = meta.format;
    out_texture.masked = masked;
    out_texture.no_smooth = no_smooth;
    out_texture.two_sided = two_sided;
    out_texture.modulated = modulated;
    out_texture.translucent = translucent;
    out_texture.unlit = unlit;
    out_texture.poly_flags = meta.poly_flags;
    out_texture.rgba_pixels = mip_levels[0].rgba_pixels;
    out_texture.mip_levels = std::move(mip_levels);
    return true;
}

std::vector<Ue1DecodedTexture> decode_all_p8_textures(
    std::span<const std::uint8_t> raw_bytes,
    const Ue1Package& pkg,
    std::string_view package_prefix
) {
    std::unordered_map<std::int32_t, Ue1Palette> palettes;
    for (std::size_t i = 0; i < pkg.exports().size(); ++i) {
        const auto& exp = pkg.exports()[i];
        if (exp.class_label == "Palette") {
            Ue1Palette pal;
            if (decode_ue1_palette(raw_bytes, pkg, exp, pal)) {
                palettes[static_cast<std::int32_t>(i + 1)] = std::move(pal);
            }
        }
    }

    std::vector<Ue1DecodedTexture> decoded;
    int warn_count = 0;
    for (std::size_t i = 0; i < pkg.exports().size(); ++i) {
        const auto& exp = pkg.exports()[i];
        if (exp.class_label == "Texture") {
            Ue1DecodedTexture tex;
            std::string err;
            if (decode_ue1_p8_texture(raw_bytes, pkg, exp, palettes, tex, err)) {
                tex.key = to_lower_ascii(std::string(package_prefix) + "." + exp.object_name);
                decoded.push_back(std::move(tex));
            } else if (warn_count < kMaxDecodeWarnPerPkg) {
                ++warn_count;
                ENF_LOGW("Texture decode skipped: pkg='%s' tex='%s' export=%zu reason='%s'",
                         std::string(package_prefix).c_str(),
                         exp.object_name.c_str(),
                         i,
                         err.c_str());
            }
        }
    }
    if (warn_count >= kMaxDecodeWarnPerPkg) {
        ENF_LOGW("Texture decode warnings throttled for pkg='%s' (limit=%d)",
                 std::string(package_prefix).c_str(), kMaxDecodeWarnPerPkg);
    }
    return decoded;
}

} // namespace enforcer
