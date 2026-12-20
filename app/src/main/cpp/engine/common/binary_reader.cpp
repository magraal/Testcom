#include "engine/common/binary_reader.hpp"

#include <cstdio>
#include <cstring>

namespace enforcer {

BinaryReader::BinaryReader(std::span<const std::uint8_t> data) noexcept
    : data_(data) {}

bool BinaryReader::set_error(const char* message) noexcept {
    if (!error_) {
        error_ = true;
        error_msg_ = message;
    }
    return false;
}

bool BinaryReader::seek(std::size_t offset) noexcept {
    if (offset > data_.size()) {
        return set_error("Seek out of bounds");
    }
    pos_ = offset;
    return true;
}

bool BinaryReader::read_bytes(std::span<std::uint8_t> out) noexcept {
    if (out.size() > remaining()) {
        return set_error("Unexpected EOF while reading bytes");
    }
    std::memcpy(out.data(), data_.data() + pos_, out.size());
    pos_ += out.size();
    return true;
}

bool BinaryReader::read_u8(std::uint8_t& out) noexcept {
    if (remaining() < 1) {
        return set_error("Unexpected EOF while reading u8");
    }
    out = data_[pos_++];
    return true;
}

bool BinaryReader::read_u16(std::uint16_t& out) noexcept {
    if (remaining() < 2) {
        return set_error("Unexpected EOF while reading u16");
    }
    out = static_cast<std::uint16_t>(
        static_cast<std::uint16_t>(data_[pos_]) |
        (static_cast<std::uint16_t>(data_[pos_ + 1]) << 8U)
    );
    pos_ += 2;
    return true;
}

bool BinaryReader::read_i16(std::int16_t& out) noexcept {
    std::uint16_t raw = 0;
    if (!read_u16(raw)) {
        return false;
    }
    out = static_cast<std::int16_t>(raw);
    return true;
}

bool BinaryReader::read_u32(std::uint32_t& out) noexcept {
    if (remaining() < 4) {
        return set_error("Unexpected EOF while reading u32");
    }
    out = static_cast<std::uint32_t>(data_[pos_]) |
          (static_cast<std::uint32_t>(data_[pos_ + 1]) << 8U) |
          (static_cast<std::uint32_t>(data_[pos_ + 2]) << 16U) |
          (static_cast<std::uint32_t>(data_[pos_ + 3]) << 24U);
    pos_ += 4;
    return true;
}

bool BinaryReader::read_i32(std::int32_t& out) noexcept {
    std::uint32_t raw = 0;
    if (!read_u32(raw)) {
        return false;
    }
    out = static_cast<std::int32_t>(raw);
    return true;
}

bool BinaryReader::read_f32(float& out) noexcept {
    std::uint32_t raw = 0;
    if (!read_u32(raw)) {
        return false;
    }
    std::memcpy(&out, &raw, sizeof(float));
    return true;
}

bool BinaryReader::read_guid(FGuid& out) noexcept {
    return read_bytes(std::span<std::uint8_t>(out.data(), out.size()));
}

bool BinaryReader::read_compact_index(std::int32_t& out) noexcept {
    std::uint8_t b0 = 0;
    if (!read_u8(b0)) {
        return false;
    }

    const bool negative = (b0 & 0x80U) != 0;
    std::uint32_t value = static_cast<std::uint32_t>(b0 & 0x3FU);

    if ((b0 & 0x40U) != 0) {
        std::uint8_t b1 = 0;
        if (!read_u8(b1)) {
            return false;
        }
        value |= static_cast<std::uint32_t>(b1 & 0x7FU) << 6U;

        if ((b1 & 0x80U) != 0) {
            std::uint8_t b2 = 0;
            if (!read_u8(b2)) {
                return false;
            }
            value |= static_cast<std::uint32_t>(b2 & 0x7FU) << 13U;

            if ((b2 & 0x80U) != 0) {
                std::uint8_t b3 = 0;
                if (!read_u8(b3)) {
                    return false;
                }
                value |= static_cast<std::uint32_t>(b3 & 0x7FU) << 20U;

                if ((b3 & 0x80U) != 0) {
                    std::uint8_t b4 = 0;
                    if (!read_u8(b4)) {
                        return false;
                    }
                    value |= static_cast<std::uint32_t>(b4 & 0x1FU) << 27U;
                }
            }
        }
    }

    out = negative ? -static_cast<std::int32_t>(value) : static_cast<std::int32_t>(value);
    return true;
}

bool BinaryReader::read_fstring(std::string& out, std::uint16_t package_version) noexcept {
    out.clear();

    if (package_version < 64) {
        // Legacy UE1 (<64): raw null-terminated ASCII string
        constexpr std::size_t kMaxLegacyLen = 4096;
        std::size_t count = 0;
        while (count < kMaxLegacyLen) {
            std::uint8_t ch = 0;
            if (!read_u8(ch)) {
                return false;
            }
            if (ch == 0) {
                return true;
            }
            out.push_back(static_cast<char>(ch));
            ++count;
        }
        return set_error("Legacy FString exceeded max length");
    }

    std::int32_t len = 0;
    if (!read_compact_index(len)) {
        return false;
    }

    if (len == 0) {
        return true;
    }

    constexpr std::int32_t kMaxStringChars = 16384;
    if (len > 0) {
        if (len > kMaxStringChars || static_cast<std::size_t>(len) > remaining()) {
            return set_error("Invalid ANSI FString length");
        }
        out.reserve(static_cast<std::size_t>(len));
        for (std::int32_t i = 0; i < len; ++i) {
            std::uint8_t ch = 0;
            if (!read_u8(ch)) {
                return false;
            }
            if (i == len - 1 && ch == 0) {
                break;
            }
            out.push_back(static_cast<char>(ch));
        }
        return true;
    }

    // Negative length indicates UTF-16LE characters
    const std::int64_t char_count = -static_cast<std::int64_t>(len);
    const std::int64_t byte_count = char_count * 2;
    if (char_count > kMaxStringChars || byte_count <= 0 ||
        static_cast<std::size_t>(byte_count) > remaining()) {
        return set_error("Invalid UTF-16 FString length");
    }

    out.reserve(static_cast<std::size_t>(char_count));
    for (std::int64_t i = 0; i < char_count; ++i) {
        std::uint16_t code_unit = 0;
        if (!read_u16(code_unit)) {
            return false;
        }
        if (i == char_count - 1 && code_unit == 0) {
            break;
        }
        if (code_unit < 0x80U) {
            out.push_back(static_cast<char>(code_unit));
        } else if (code_unit < 0x800U) {
            out.push_back(static_cast<char>(0xC0U | (code_unit >> 6U)));
            out.push_back(static_cast<char>(0x80U | (code_unit & 0x3FU)));
        } else {
            out.push_back(static_cast<char>(0xE0U | (code_unit >> 12U)));
            out.push_back(static_cast<char>(0x80U | ((code_unit >> 6U) & 0x3FU)));
            out.push_back(static_cast<char>(0x80U | (code_unit & 0x3FU)));
        }
    }
    return true;
}

std::string BinaryReader::guid_to_string(const FGuid& guid) {
    char buf[40] = {};
    std::snprintf(
        buf,
        sizeof(buf),
        "%02X%02X%02X%02X-%02X%02X-%02X%02X-%02X%02X-%02X%02X%02X%02X%02X%02X",
        guid[0], guid[1], guid[2], guid[3],
        guid[4], guid[5],
        guid[6], guid[7],
        guid[8], guid[9],
        guid[10], guid[11], guid[12], guid[13], guid[14], guid[15]
    );
    return std::string(buf);
}

} // namespace enforcer
