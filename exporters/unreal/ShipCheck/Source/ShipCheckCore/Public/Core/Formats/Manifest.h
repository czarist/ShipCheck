#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"
#include "Core/Problems.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// Build manifest, `docs/manifest.md` section 3: validator and canonical writer. The manifest is the one format
// whose 8.2 sample is compared as parsed content, not as bytes (docs/exporters.md 4.4).
// Model: `build` {`name`, `version`, `platform`} (optional), `unexpected` {`report`, `ignore`} (optional),
// `files` [{`path`, `size`, `sha256`, `required`, `critical`, `group`, `references`}].
class Manifest {
 public:
  static constexpr const char* Format = "shipcheck.manifest";
  static constexpr const char* Name = "shipcheck.manifest.json";
  static constexpr const char* Group = "^[a-z][a-z0-9_]{0,39}$";
  static constexpr const char* Platform = "^[a-z0-9][a-z0-9_.-]{0,39}$";
  static constexpr const char* Sha256 = "^[0-9a-f]{64}$";
  static constexpr int MaxFiles = 100000;
  static constexpr int MaxReferences = 1000;
  static constexpr int MaxAllReferences = 500000;
  static constexpr int MaxGroups = 64;
  static constexpr int MaxIgnore = 1000;
  static constexpr int MaxPath = 1024;
  static constexpr int VersionMax = 64;
  inline static const Names Top = {"format", "formatVersion", "x-exporter", "build", "unexpected", "files"};
  inline static const Names File = {"path", "size", "sha256", "group", "critical", "required", "references"};

  // `prefix` is the length, in code points, of the folders above the build root in the input that ShipCheck will
  // read (docs/manifest.md 3.6: `prefix + path` is at most 1024); 0 when the manifest is at the top.
  static std::vector<Value> Validate(const Value& model, std::size_t prefix = 0);

  // A normalized relative path (docs/manifest.md 3.6): `/` separators, no leading or trailing `/`, no empty, `.` or
  // `..` segment, no backslash, no control character, `prefix + path` at most 1024 code points.
  static bool Path(Problems& report, const Value& value, std::string_view pointer, std::size_t prefix = 0);
  static bool Normalized(std::string_view text);

  // The canonical text of a valid model: the layout of docs/manifest.md 8.2 (two-space indent, one file per line).
  static std::string Write(const Value& model);
};

}  // namespace exporters
}  // namespace shipcheck
