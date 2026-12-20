#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <span>
#include <string>
#include <vector>

namespace enforcer {

using FGuid = std::array<std::uint8_t, 16>;

/// Bounds-checked little-endian binary reader matching Unreal Engine 1 FArchive semantics.
class BinaryReader final {
public:
    explicit BinaryReader(std::span<const std::uint8_t> data) noexcept;

    [[nodiscard]] std::size_t size() const noexcept { return data_.size(); }
    [[nodiscard]] std::size_t position() const noexcept { return pos_; }
    [[nodiscard]] std::size_t remaining() const noexcept { return data_.size() - pos_; }
    [[nodiscard]] bool has_error() const noexcept { return error_; }
    [[nodiscard]] const std::string& error_message() const noexcept { return error_msg_; }

    bool seek(std::size_t offset) noexcept;

    bool read_bytes(std::span<std::uint8_t> out) noexcept;
    bool read_u8(std::uint8_t& out) noexcept;
    bool read_i16(std::int16_t& out) noexcept;
    bool read_u16(std::uint16_t& out) noexcept;
    bool read_i32(std::int32_t& out) noexcept;
    bool read_u32(std::uint32_t& out) noexcept;
    bool read_f32(float& out) noexcept;
    bool read_guid(FGuid& out) noexcept;

    /// UE1 variable-length signed integer (FCompactIndex):
    /// byte 0: [sign:1][more:1][bits0..5:6]
    /// byte 1..3: [more:1][bits:7]
    /// byte 4: [bits:5]
    bool read_compact_index(std::int32_t& out) noexcept;

    /// UE1 FString: for package version >= 64 uses CompactIndex length prefix;
    /// negative length encodes UTF-16LE characters, positive length encodes ANSI/Latin-1.
    bool read_fstring(std::string& out, std::uint16_t package_version = 69) noexcept;

    [[nodiscard]] static std::string guid_to_string(const FGuid& guid);

private:
    bool set_error(const char* message) noexcept;

    std::span<const std::uint8_t> data_;
    std::size_t pos_ = 0;
    bool error_ = false;
    std::string error_msg_;
};

} // namespace enforcer
