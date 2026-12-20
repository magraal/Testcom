#include "engine/vfs/ue1_vfs.hpp"

#include "engine/common/log.hpp"

#include <algorithm>
#include <array>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <sstream>

namespace enforcer {
namespace fs = std::filesystem;

namespace {
constexpr std::array<std::string_view, 6> kUe1Extensions = {
    ".u", ".unr", ".xcm", ".utx", ".uax", ".umx"
};
constexpr std::array<std::string_view, 5> kUe1Folders = {
    "system", "maps", "textures", "sounds", "music"
};
} // namespace

std::string Ue1Vfs::to_lower_ascii(std::string_view value) {
    std::string result;
    result.reserve(value.size());
    for (unsigned char c : value) {
        if (c >= 'A' && c <= 'Z') {
            result.push_back(static_cast<char>(c - 'A' + 'a'));
        } else {
            result.push_back(static_cast<char>(c));
        }
    }
    return result;
}

std::string Ue1Vfs::normalize_path(std::string_view raw_path) {
    std::string replaced;
    replaced.reserve(raw_path.size());
    for (char ch : raw_path) {
        replaced.push_back(ch == '\\' ? '/' : ch);
    }

    std::vector<std::string> segments;
    std::size_t i = 0;
    while (i < replaced.size()) {
        while (i < replaced.size() && replaced[i] == '/') {
            ++i;
        }
        if (i >= replaced.size()) {
            break;
        }
        const std::size_t start = i;
        while (i < replaced.size() && replaced[i] != '/') {
            ++i;
        }
        const std::string seg = to_lower_ascii(std::string_view(replaced).substr(start, i - start));
        if (seg == "." || seg.empty()) {
            continue;
        }
        if (seg == "..") {
            if (!segments.empty()) {
                segments.pop_back();
            }
            continue;
        }
        segments.push_back(seg);
    }

    std::string normalized;
    for (std::size_t s = 0; s < segments.size(); ++s) {
        if (s > 0) {
            normalized.push_back('/');
        }
        normalized += segments[s];
    }
    return normalized;
}

std::size_t Ue1Vfs::mount(std::string_view root_dir) {
    std::lock_guard<std::mutex> lock(mutex_);
    by_virtual_path_.clear();
    by_stem_and_ext_.clear();
    root_dir_ = std::string(root_dir);

    std::error_code ec;
    const fs::path root_path(root_dir_);
    if (!fs::exists(root_path, ec) || !fs::is_directory(root_path, ec)) {
        ENF_LOGW("VFS mount path missing or not a directory: %s", root_dir_.c_str());
        return 0;
    }

    const fs::directory_options opts = fs::directory_options::skip_permission_denied;
    for (const auto& dir_entry : fs::recursive_directory_iterator(root_path, opts, ec)) {
        if (ec) {
            ENF_LOGW("VFS iteration error: %s", ec.message().c_str());
            ec.clear();
            continue;
        }
        if (!dir_entry.is_regular_file(ec)) {
            continue;
        }

        const fs::path rel = fs::relative(dir_entry.path(), root_path, ec);
        if (ec) {
            ec.clear();
            continue;
        }

        VfsEntry entry;
        entry.real_path = dir_entry.path().string();
        entry.file_name = dir_entry.path().filename().string();
        entry.virtual_path = normalize_path(rel.generic_string());
        entry.extension = to_lower_ascii(dir_entry.path().extension().string());

        const std::size_t slash_pos = entry.virtual_path.find('/');
        if (slash_pos != std::string::npos) {
            entry.folder = entry.virtual_path.substr(0, slash_pos);
        } else {
            entry.folder = "root";
        }

        entry.size_bytes = static_cast<std::uint64_t>(dir_entry.file_size(ec));
        if (ec) {
            entry.size_bytes = 0;
            ec.clear();
        }

        const std::string lower_name = to_lower_ascii(entry.file_name);
        by_stem_and_ext_[lower_name] = entry.virtual_path;
        by_virtual_path_[entry.virtual_path] = std::move(entry);
    }

    ENF_LOGI("VFS mounted %zu files from %s", by_virtual_path_.size(), root_dir_.c_str());
    return by_virtual_path_.size();
}

void Ue1Vfs::clear() {
    std::lock_guard<std::mutex> lock(mutex_);
    root_dir_.clear();
    by_virtual_path_.clear();
    by_stem_and_ext_.clear();
}

std::string Ue1Vfs::root_directory() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return root_dir_;
}

std::size_t Ue1Vfs::file_count() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return by_virtual_path_.size();
}

std::optional<VfsEntry> Ue1Vfs::resolve(std::string_view requested_path) const {
    std::lock_guard<std::mutex> lock(mutex_);
    const std::string normalized = normalize_path(requested_path);

    if (const auto it = by_virtual_path_.find(normalized); it != by_virtual_path_.end()) {
        return it->second;
    }

    // Fallback: match filename only if caller passed bare filename (common in UE1 ini references)
    const std::size_t slash_pos = normalized.rfind('/');
    const std::string base = slash_pos == std::string::npos ? normalized : normalized.substr(slash_pos + 1);
    if (const auto name_it = by_stem_and_ext_.find(base); name_it != by_stem_and_ext_.end()) {
        if (const auto entry_it = by_virtual_path_.find(name_it->second); entry_it != by_virtual_path_.end()) {
            return entry_it->second;
        }
    }

    return std::nullopt;
}

std::optional<VfsEntry> Ue1Vfs::resolve_package(std::string_view package_name) const {
    const std::string lower = normalize_path(package_name);
    if (auto exact = resolve(lower)) {
        return exact;
    }

    for (std::string_view folder : kUe1Folders) {
        for (std::string_view ext : kUe1Extensions) {
            std::string candidate;
            candidate.reserve(folder.size() + 1 + lower.size() + ext.size());
            candidate.append(folder);
            candidate.push_back('/');
            candidate.append(lower);
            candidate.append(ext);
            if (auto found = resolve(candidate)) {
                return found;
            }
        }
    }
    return std::nullopt;
}

namespace {
bool is_ascii_digit(char c) {
    return c >= '0' && c <= '9';
}

bool is_all_digits(std::string_view s) {
    if (s.empty()) return false;
    for (char c : s) {
        if (!is_ascii_digit(c)) return false;
    }
    return true;
}

int natural_compare(std::string_view a, std::string_view b) {
    std::size_t i = 0;
    std::size_t j = 0;
    while (i < a.size() && j < b.size()) {
        if (is_ascii_digit(a[i]) && is_ascii_digit(b[j])) {
            const std::size_t i_start = i;
            const std::size_t j_start = j;
            while (i < a.size() && is_ascii_digit(a[i])) ++i;
            while (j < b.size() && is_ascii_digit(b[j])) ++j;

            std::size_t ai = i_start;
            std::size_t bj = j_start;
            while (ai < i && a[ai] == '0') ++ai;
            while (bj < j && b[bj] == '0') ++bj;

            const std::size_t a_len = i - ai;
            const std::size_t b_len = j - bj;
            if (a_len != b_len) return a_len < b_len ? -1 : 1;
            for (std::size_t k = 0; k < a_len; ++k) {
                if (a[ai + k] != b[bj + k]) return a[ai + k] < b[bj + k] ? -1 : 1;
            }
            const std::size_t a_raw = i - i_start;
            const std::size_t b_raw = j - j_start;
            if (a_raw != b_raw) return a_raw < b_raw ? -1 : 1;
        } else {
            const char raw_a = a[i];
            const char raw_b = b[j];
            const unsigned char ca = static_cast<unsigned char>(
                (raw_a >= 'A' && raw_a <= 'Z') ? (raw_a - 'A' + 'a') : raw_a);
            const unsigned char cb = static_cast<unsigned char>(
                (raw_b >= 'A' && raw_b <= 'Z') ? (raw_b - 'A' + 'a') : raw_b);
            if (ca != cb) return ca < cb ? -1 : 1;
            ++i;
            ++j;
        }
    }
    if (i == a.size() && j == b.size()) return 0;
    return i < a.size() ? 1 : -1;
}
} // namespace

std::optional<VfsEntry> Ue1Vfs::resolve_map(std::string_view map_name) const {
    if (auto exact = resolve(map_name)) {
        return exact;
    }
    const std::string normalized = normalize_path(map_name);
    const std::size_t slash_pos = normalized.rfind('/');
    const std::string base = slash_pos == std::string::npos ? normalized : normalized.substr(slash_pos + 1);
    const std::size_t dot_pos = base.rfind('.');
    const std::string stem = dot_pos == std::string::npos ? base : base.substr(0, dot_pos);
    if (stem.empty()) {
        return std::nullopt;
    }

    std::vector<std::string> candidates = {
        "maps/" + stem + ".xcm",
        stem + ".xcm",
        "maps/" + stem + ".unr",
        stem + ".unr"
    };
    if (is_all_digits(stem)) {
        std::vector<std::string> stems;
        if (stem.size() == 1) stems.push_back("0" + stem);
        stems.push_back(stem);
        for (const auto& s : stems) {
            candidates.push_back("maps/map" + s + ".xcm");
            candidates.push_back("map" + s + ".xcm");
            candidates.push_back("maps/level" + s + ".xcm");
            candidates.push_back("level" + s + ".xcm");
            candidates.push_back("maps/map" + s + ".unr");
            candidates.push_back("map" + s + ".unr");
            candidates.push_back("maps/level" + s + ".unr");
            candidates.push_back("level" + s + ".unr");
        }
    }
    for (const auto& candidate : candidates) {
        if (auto found = resolve(candidate)) {
            return found;
        }
    }
    return std::nullopt;
}

std::vector<VfsEntry> Ue1Vfs::list_maps() const {
    std::lock_guard<std::mutex> lock(mutex_);
    std::vector<VfsEntry> out;
    out.reserve(by_virtual_path_.size());
    for (const auto& [_, entry] : by_virtual_path_) {
        if (entry.extension == ".xcm" || entry.extension == ".unr") {
            out.push_back(entry);
        }
    }
    std::sort(out.begin(), out.end(), [](const VfsEntry& a, const VfsEntry& b) {
        const int a_prio = a.extension == ".xcm" ? 0 : 1;
        const int b_prio = b.extension == ".xcm" ? 0 : 1;
        if (a_prio != b_prio) return a_prio < b_prio;
        return natural_compare(a.virtual_path, b.virtual_path) < 0;
    });
    return out;
}

bool Ue1Vfs::read_all_bytes(std::string_view requested_path,
                            std::vector<std::uint8_t>& out_bytes,
                            std::string& out_error) const {
    const auto entry = resolve(requested_path);
    if (!entry.has_value()) {
        out_error = "VFS entry not found: " + std::string(requested_path);
        return false;
    }

    std::ifstream file(entry->real_path, std::ios::binary | std::ios::ate);
    if (!file.is_open()) {
        out_error = "Failed to open file: " + entry->real_path;
        return false;
    }

    const std::streamsize size = file.tellg();
    if (size < 0) {
        out_error = "Failed to determine file size: " + entry->real_path;
        return false;
    }
    file.seekg(0, std::ios::beg);

    out_bytes.resize(static_cast<std::size_t>(size));
    if (size > 0 && !file.read(reinterpret_cast<char*>(out_bytes.data()), size)) {
        out_bytes.clear();
        out_error = "Failed to read file bytes: " + entry->real_path;
        return false;
    }
    return true;
}

std::vector<VfsEntry> Ue1Vfs::list_entries(std::string_view folder_filter) const {
    std::lock_guard<std::mutex> lock(mutex_);
    const std::string lower_filter = to_lower_ascii(folder_filter);

    std::vector<VfsEntry> out;
    out.reserve(by_virtual_path_.size());
    for (const auto& [key, entry] : by_virtual_path_) {
        if (lower_filter.empty() || entry.folder == lower_filter) {
            out.push_back(entry);
        }
    }
    std::sort(out.begin(), out.end(), [](const VfsEntry& a, const VfsEntry& b) {
        return a.virtual_path < b.virtual_path;
    });
    return out;
}

std::string Ue1Vfs::escape_json(std::string_view value) {
    std::string out;
    out.reserve(value.size() + 8);
    for (unsigned char c : value) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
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

std::string Ue1Vfs::to_json() const {
    const auto entries = list_entries();
    std::ostringstream oss;
    oss << "{\"root\":\"" << escape_json(root_directory()) << "\",\"count\":" << entries.size() << ",\"entries\":[";
    for (std::size_t i = 0; i < entries.size(); ++i) {
        const auto& e = entries[i];
        if (i > 0) oss << ',';
        oss << "{\"virtualPath\":\"" << escape_json(e.virtual_path) << "\","
            << "\"fileName\":\"" << escape_json(e.file_name) << "\","
            << "\"extension\":\"" << escape_json(e.extension) << "\","
            << "\"folder\":\"" << escape_json(e.folder) << "\","
            << "\"sizeBytes\":" << e.size_bytes << '}';
    }
    oss << "]}";
    return oss.str();
}

} // namespace enforcer
