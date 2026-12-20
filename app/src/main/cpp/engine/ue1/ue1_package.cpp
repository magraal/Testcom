#include "engine/ue1/ue1_package.hpp"

#include <algorithm>
#include <cstdio>
#include <sstream>

namespace enforcer {

namespace {
constexpr std::size_t kHeaderPreviewBytes = 128;
constexpr std::int32_t kMaxGenerations = 512;
} // namespace

bool Ue1Package::parse(std::span<const std::uint8_t> raw_bytes,
                       std::string_view file_label,
                       std::size_t max_table_entries) {
    valid_ = false;
    error_.clear();
    file_label_ = std::string(file_label);
    total_bytes_ = raw_bytes.size();
    raw_data_.assign(raw_bytes.begin(), raw_bytes.end());
    header_ = {};
    names_.clear();
    imports_.clear();
    exports_.clear();
    header_preview_.assign(
        raw_bytes.begin(),
        raw_bytes.begin() + static_cast<std::ptrdiff_t>(std::min(raw_bytes.size(), kHeaderPreviewBytes))
    );

    if (raw_bytes.size() < 36) {
        error_ = "File too small to contain a UE1 package header (< 36 bytes).";
        return false;
    }

    BinaryReader reader(raw_bytes);
    if (!reader.read_u32(header_.tag) ||
        !reader.read_u16(header_.package_version) ||
        !reader.read_u16(header_.licensee_version) ||
        !reader.read_u32(header_.package_flags) ||
        !reader.read_i32(header_.name_count) ||
        !reader.read_i32(header_.name_offset) ||
        !reader.read_i32(header_.export_count) ||
        !reader.read_i32(header_.export_offset) ||
        !reader.read_i32(header_.import_count) ||
        !reader.read_i32(header_.import_offset)) {
        error_ = reader.error_message();
        return false;
    }

    if (header_.tag != kUe1PackageMagic) {
        char buf[96];
        std::snprintf(buf, sizeof(buf),
                      "Invalid UE1 magic: 0x%08X (expected 0x%08X).",
                      header_.tag, kUe1PackageMagic);
        error_ = buf;
        return false;
    }

    if (header_.package_version >= 68) {
        if (!reader.read_guid(header_.guid)) {
            error_ = "Truncated GUID in UE1 v68+ header.";
            return false;
        }
        std::int32_t gen_count = 0;
        if (!reader.read_i32(gen_count)) {
            error_ = "Truncated generation count in UE1 header.";
            return false;
        }
        if (gen_count < 0 || gen_count > kMaxGenerations ||
            static_cast<std::size_t>(gen_count) * 8U > reader.remaining()) {
            error_ = "Invalid or truncated generation count in UE1 header.";
            return false;
        }
        header_.generations.reserve(static_cast<std::size_t>(gen_count));
        for (std::int32_t i = 0; i < gen_count; ++i) {
            Ue1GenerationInfo info;
            if (!reader.read_i32(info.export_count) || !reader.read_i32(info.name_count)) {
                error_ = "Truncated generation table entry.";
                return false;
            }
            header_.generations.push_back(info);
        }
    }

    // Parse Name Table
    if (header_.name_count < 0 || header_.import_count < 0 || header_.export_count < 0) {
        error_ = "Negative table count in UE1 package header.";
        return false;
    }
    if (header_.name_count > 0) {
        if (header_.name_offset < 0 || static_cast<std::size_t>(header_.name_offset) >= raw_bytes.size() ||
            !reader.seek(static_cast<std::size_t>(header_.name_offset))) {
            error_ = "Name table offset out of bounds.";
            return false;
        }
        const std::size_t count = std::min(static_cast<std::size_t>(header_.name_count), max_table_entries);
        names_.reserve(count);
        for (std::size_t i = 0; i < count; ++i) {
            Ue1NameEntry entry;
            if (!reader.read_fstring(entry.name, header_.package_version) ||
                !reader.read_u32(entry.flags)) {
                error_ = "Name table truncated at index " + std::to_string(i) + ": " + reader.error_message();
                return false;
            }
            names_.push_back(std::move(entry));
        }
    }

    // Parse Import Table
    if (header_.import_count > 0) {
        if (header_.import_offset < 0 || static_cast<std::size_t>(header_.import_offset) >= raw_bytes.size() ||
            !reader.seek(static_cast<std::size_t>(header_.import_offset))) {
            error_ = "Import table offset out of bounds.";
            return false;
        }
        const std::size_t count = std::min(static_cast<std::size_t>(header_.import_count), max_table_entries);
        imports_.reserve(count);
        for (std::size_t i = 0; i < count; ++i) {
            Ue1ImportEntry imp;
            if (!reader.read_compact_index(imp.class_package_idx) ||
                !reader.read_compact_index(imp.class_name_idx) ||
                !reader.read_i32(imp.package_ref) ||
                !reader.read_compact_index(imp.object_name_idx)) {
                error_ = "Import table truncated at index " + std::to_string(i) + ": " + reader.error_message();
                return false;
            }
            imp.class_package = resolve_name(imp.class_package_idx);
            imp.class_name = resolve_name(imp.class_name_idx);
            imp.object_name = resolve_name(imp.object_name_idx);
            imports_.push_back(std::move(imp));
        }
    }

    // Parse Export Table
    if (header_.export_count > 0) {
        if (header_.export_offset < 0 || static_cast<std::size_t>(header_.export_offset) >= raw_bytes.size() ||
            !reader.seek(static_cast<std::size_t>(header_.export_offset))) {
            error_ = "Export table offset out of bounds.";
            return false;
        }
        const std::size_t count = std::min(static_cast<std::size_t>(header_.export_count), max_table_entries);
        exports_.reserve(count);
        for (std::size_t i = 0; i < count; ++i) {
            Ue1ExportEntry exp;
            if (!reader.read_compact_index(exp.class_ref) ||
                !reader.read_compact_index(exp.super_ref) ||
                !reader.read_i32(exp.package_ref) ||
                !reader.read_compact_index(exp.object_name_idx) ||
                !reader.read_u32(exp.object_flags) ||
                !reader.read_compact_index(exp.serial_size)) {
                error_ = "Export table truncated at index " + std::to_string(i) + ": " + reader.error_message();
                return false;
            }
            if (exp.serial_size > 0) {
                if (!reader.read_compact_index(exp.serial_offset)) {
                    error_ = "Export serial offset truncated at index " + std::to_string(i);
                    return false;
                }
            }
            exp.object_name = resolve_name(exp.object_name_idx);
            exports_.push_back(std::move(exp));
        }
        for (auto& exp : exports_) {
            exp.class_label = exp.class_ref == 0 ? "Class" : resolve_object_ref(exp.class_ref);
            if (exp.package_ref != 0) {
                exp.outer_name = resolve_object_ref(exp.package_ref);
            } else {
                exp.outer_name = "None";
            }
        }
    }

    valid_ = true;
    return true;
}

std::string Ue1Package::resolve_name(std::int32_t index) const {
    if (index >= 0 && static_cast<std::size_t>(index) < names_.size()) {
        return names_[static_cast<std::size_t>(index)].name;
    }
    return "Name#" + std::to_string(index);
}

std::string Ue1Package::resolve_object_ref(std::int32_t ref) const {
    if (ref == 0) {
        return "None";
    }
    if (ref > 0) {
        const std::size_t idx = static_cast<std::size_t>(ref - 1);
        if (idx < exports_.size()) {
            return exports_[idx].object_name;
        }
        return "Export#" + std::to_string(ref - 1);
    }
    const std::size_t idx = static_cast<std::size_t>(-ref - 1);
    if (idx < imports_.size()) {
        return imports_[idx].object_name;
    }
    return "Import#" + std::to_string(-ref - 1);
}

std::span<const std::uint8_t> Ue1Package::get_export_data(std::size_t export_index) const {
    if (export_index >= exports_.size()) return {};
    const auto& exp = exports_[export_index];
    if (exp.serial_size <= 0 || exp.serial_offset < 0) return {};
    std::size_t offset = static_cast<std::size_t>(exp.serial_offset);
    std::size_t size = static_cast<std::size_t>(exp.serial_size);
    if (offset + size > raw_data_.size()) return {};
    return std::span<const std::uint8_t>(raw_data_.data() + offset, size);
}

std::vector<std::string> Ue1Package::decode_package_flags(std::uint32_t flags) {
    struct FlagDesc { std::uint32_t bit; const char* name; };
    constexpr FlagDesc kFlags[] = {
        {0x00000001U, "AllowDownload"},
        {0x00000002U, "ClientOptional"},
        {0x00000004U, "ServerSideOnly"},
        {0x00000008U, "BrokenLinks"},
        {0x00000010U, "Unsecure"},
        {0x00008000U, "Need"},
    };
    std::vector<std::string> names;
    for (const auto& f : kFlags) {
        if ((flags & f.bit) != 0) {
            names.emplace_back(f.name);
        }
    }
    return names;
}

std::string Ue1Package::escape_json(std::string_view value) {
    std::string out;
    out.reserve(value.size() + 8);
    for (unsigned char c : value) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20U) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
                break;
        }
    }
    return out;
}

std::string Ue1Package::to_json(std::size_t table_limit) const {
    std::ostringstream oss;
    char hex_buf[16];

    oss << "{";
    oss << "\"valid\":" << (valid_ ? "true" : "false") << ",";
    oss << "\"error\":\"" << escape_json(error_) << "\",";
    oss << "\"fileLabel\":\"" << escape_json(file_label_) << "\",";
    oss << "\"totalBytes\":" << total_bytes_ << ",";

    std::snprintf(hex_buf, sizeof(hex_buf), "0x%08X", header_.tag);
    oss << "\"tagHex\":\"" << hex_buf << "\",";
    oss << "\"packageVersion\":" << header_.package_version << ",";
    oss << "\"licenseeVersion\":" << header_.licensee_version << ",";
    oss << "\"packageFlags\":" << header_.package_flags << ",";
    oss << "\"guid\":\"" << BinaryReader::guid_to_string(header_.guid) << "\",";
    oss << "\"nameCount\":" << header_.name_count << ",";
    oss << "\"nameOffset\":" << header_.name_offset << ",";
    oss << "\"exportCount\":" << header_.export_count << ",";
    oss << "\"exportOffset\":" << header_.export_offset << ",";
    oss << "\"importCount\":" << header_.import_count << ",";
    oss << "\"importOffset\":" << header_.import_offset << ",";

    oss << "\"generations\":[";
    for (std::size_t i = 0; i < header_.generations.size(); ++i) {
        if (i > 0) oss << ',';
        oss << "{\"exportCount\":" << header_.generations[i].export_count
            << ",\"nameCount\":" << header_.generations[i].name_count << '}';
    }
    oss << "],";

    const std::size_t n_lim = std::min(names_.size(), table_limit);
    oss << "\"names\":[";
    for (std::size_t i = 0; i < n_lim; ++i) {
        if (i > 0) oss << ',';
        oss << "{\"index\":" << i
            << ",\"name\":\"" << escape_json(names_[i].name)
            << "\",\"flags\":" << names_[i].flags << '}';
    }
    oss << "],";

    const std::size_t i_lim = std::min(imports_.size(), table_limit);
    oss << "\"imports\":[";
    for (std::size_t i = 0; i < i_lim; ++i) {
        if (i > 0) oss << ',';
        oss << "{\"index\":" << i
            << ",\"classPackage\":\"" << escape_json(imports_[i].class_package)
            << "\",\"className\":\"" << escape_json(imports_[i].class_name)
            << "\",\"packageRef\":" << imports_[i].package_ref
            << ",\"objectName\":\"" << escape_json(imports_[i].object_name) << "\"}";
    }
    oss << "],";

    const std::size_t e_lim = std::min(exports_.size(), table_limit);
    oss << "\"exports\":[";
    for (std::size_t i = 0; i < e_lim; ++i) {
        if (i > 0) oss << ',';
        oss << "{\"index\":" << i
            << ",\"classLabel\":\"" << escape_json(exports_[i].class_label)
            << "\",\"superRef\":" << exports_[i].super_ref
            << ",\"packageRef\":" << exports_[i].package_ref
            << ",\"objectName\":\"" << escape_json(exports_[i].object_name)
            << "\",\"objectFlags\":" << exports_[i].object_flags
            << ",\"serialSize\":" << exports_[i].serial_size
            << ",\"serialOffset\":" << exports_[i].serial_offset << '}';
    }
    oss << "],";

    oss << "\"headerPreviewHex\":\"";
    for (std::size_t i = 0; i < header_preview_.size(); ++i) {
        std::snprintf(hex_buf, sizeof(hex_buf), "%02X", header_preview_[i]);
        oss << hex_buf;
    }
    oss << "\"}";
    return oss.str();
}

} // namespace enforcer
