#pragma once

#include "engine/common/binary_reader.hpp"

#include <cstdint>
#include <span>
#include <string>
#include <string_view>
#include <vector>

namespace enforcer {

inline constexpr std::uint32_t kUe1PackageMagic = 0x9E2A83C1U;
inline constexpr std::uint16_t kEnforcerTargetPackageVersion = 69;

struct Ue1GenerationInfo {
    std::int32_t export_count = 0;
    std::int32_t name_count = 0;
};

struct Ue1PackageHeader {
    std::uint32_t tag = 0;
    std::uint16_t package_version = 0;
    std::uint16_t licensee_version = 0;
    std::uint32_t package_flags = 0;
    std::int32_t name_count = 0;
    std::int32_t name_offset = 0;
    std::int32_t export_count = 0;
    std::int32_t export_offset = 0;
    std::int32_t import_count = 0;
    std::int32_t import_offset = 0;
    FGuid guid{};
    std::vector<Ue1GenerationInfo> generations;
};

struct Ue1NameEntry {
    std::string name;
    std::uint32_t flags = 0;
};

struct Ue1ImportEntry {
    std::int32_t class_package_idx = 0;
    std::int32_t class_name_idx = 0;
    std::int32_t package_ref = 0;
    std::int32_t object_name_idx = 0;

    std::string class_package;
    std::string class_name;
    std::string object_name;
};

struct Ue1ExportEntry {
    std::int32_t class_ref = 0;
    std::int32_t super_ref = 0;
    std::int32_t package_ref = 0;
    std::int32_t object_name_idx = 0;
    std::uint32_t object_flags = 0;
    std::int32_t serial_size = 0;
    std::int32_t serial_offset = 0;

    std::string object_name;
    std::string class_label;
    std::string outer_name;
};

/// SurrealEngine-inspired UE1 UPackage Loader (.u, .utx, .uax, .xcm)
class Ue1Package final {
public:
    bool parse(std::span<const std::uint8_t> raw_bytes,
               std::string_view file_label = "",
               std::size_t max_table_entries = 262144);

    [[nodiscard]] bool is_valid() const noexcept { return valid_; }
    [[nodiscard]] const std::string& error() const noexcept { return error_; }
    [[nodiscard]] const std::string& file_label() const noexcept { return file_label_; }
    [[nodiscard]] std::size_t total_bytes() const noexcept { return total_bytes_; }
    [[nodiscard]] const Ue1PackageHeader& header() const noexcept { return header_; }
    [[nodiscard]] const std::vector<Ue1NameEntry>& names() const noexcept { return names_; }
    [[nodiscard]] const std::vector<Ue1ImportEntry>& imports() const noexcept { return imports_; }
    [[nodiscard]] const std::vector<Ue1ExportEntry>& exports() const noexcept { return exports_; }

    [[nodiscard]] std::string resolve_object_ref(std::int32_t ref) const;
    [[nodiscard]] std::string resolve_name(std::int32_t index) const;
    [[nodiscard]] std::span<const std::uint8_t> get_export_data(std::size_t export_index) const;

    [[nodiscard]] std::string to_json(std::size_t table_limit = 512) const;
    [[nodiscard]] static std::vector<std::string> decode_package_flags(std::uint32_t flags);

private:
    static std::string escape_json(std::string_view value);

    bool valid_ = false;
    std::string error_;
    std::string file_label_;
    std::size_t total_bytes_ = 0;
    std::vector<std::uint8_t> raw_data_;
    Ue1PackageHeader header_{};
    std::vector<Ue1NameEntry> names_;
    std::vector<Ue1ImportEntry> imports_;
    std::vector<Ue1ExportEntry> exports_;
    std::vector<std::uint8_t> header_preview_;
};

} // namespace enforcer
