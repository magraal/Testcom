#pragma once

#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace enforcer {

struct VfsEntry {
    std::string virtual_path;   // normalized lowercase forward-slash path (e.g. "system/core.u")
    std::string real_path;      // absolute case-sensitive filesystem path
    std::string file_name;      // original basename
    std::string extension;      // lowercase extension including dot (e.g. ".u", ".unr")
    std::string folder;         // top-level UE1 bucket ("system", "maps", "textures", etc.)
    std::uint64_t size_bytes = 0;
};

/// Case-insensitive Virtual File System mapping UE1 Windows paths onto Android POSIX storage.
class Ue1Vfs final {
public:
    /// Recursively indexes a game data root directory (e.g. getExternalFilesDir/enforcer_data).
    std::size_t mount(std::string_view root_dir);

    void clear();

    [[nodiscard]] std::string root_directory() const;
    [[nodiscard]] std::size_t file_count() const;

    /// Resolves Windows-style or mixed-case UE1 paths (e.g. "SYSTEM\\CORE.U" or "../Maps/Entry.unr").
    [[nodiscard]] std::optional<VfsEntry> resolve(std::string_view requested_path) const;

    /// Resolves a UE1 package short name across standard UE1 search paths (System, Maps, Textures, Sounds, Music).
    [[nodiscard]] std::optional<VfsEntry> resolve_package(std::string_view package_name) const;

    /// Resolves a map file (.xcm or .unr) case-insensitively across Maps/ and root directories.
    [[nodiscard]] std::optional<VfsEntry> resolve_map(std::string_view map_name) const;

    /// Lists all indexed .xcm and .unr map files (with .xcm prioritized first).
    [[nodiscard]] std::vector<VfsEntry> list_maps() const;

    /// Reads the entire contents of a resolved file into memory.
    [[nodiscard]] bool read_all_bytes(std::string_view requested_path,
                                      std::vector<std::uint8_t>& out_bytes,
                                      std::string& out_error) const;

    [[nodiscard]] std::vector<VfsEntry> list_entries(std::string_view folder_filter = "") const;

    /// Normalizes backslashes, redundant slashes, "./", and "../" segments to lowercase POSIX format.
    [[nodiscard]] static std::string normalize_path(std::string_view raw_path);

    /// Serializes indexed entries to JSON for JNI inspection.
    [[nodiscard]] std::string to_json() const;

private:
    static std::string to_lower_ascii(std::string_view value);
    static std::string escape_json(std::string_view value);

    mutable std::mutex mutex_;
    std::string root_dir_;
    std::unordered_map<std::string, VfsEntry> by_virtual_path_;
    std::unordered_map<std::string, std::string> by_stem_and_ext_;
};

} // namespace enforcer
