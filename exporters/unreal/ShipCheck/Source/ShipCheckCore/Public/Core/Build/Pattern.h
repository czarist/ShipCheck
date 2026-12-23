#pragma once

#include <string>
#include <string_view>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// The path patterns of the manifest settings (docs/exporters.md 3.1). The format has no globs (docs/manifest.md
// 3.4), so a pattern lives only in the developer's settings and the exporter expands it over the real file list. A
// pattern is a relative path of `/` separated segments, each an exact name or a glob (`*` any run of characters
// inside one segment, `?` one character); a whole segment `**` stands for any number of segments. A pattern matches
// a path when it matches the whole path or any folder above it. A trailing `/` changes nothing. Case is never
// folded and nothing is normalised: names are compared code point by code point.
class Pattern {
 public:
  // A pattern the settings may hold: a normalised relative path where `*` and `?` are allowed in a segment.
  static bool Valid(const Value& pattern);
  static bool HasWildcard(std::string_view text);
  // An exact path of the settings covers `path` when it equals it or is a folder above it (docs/manifest.md 3.6).
  static bool Covers(std::string_view base, std::string_view path);
  // `pattern` matches `path` (the whole path or a folder above it).
  static bool Matches(std::string_view pattern, std::string_view path);
  // One segment against one name: `*` any run (also empty), `?` one character (one code point).
  static bool Glob(std::string_view pattern, std::string_view name);
};

}  // namespace exporters
}  // namespace shipcheck
