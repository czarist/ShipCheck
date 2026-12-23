#pragma once

#include <filesystem>
#include <string>
#include <string_view>

namespace shipcheck {
namespace exporters {

// The one place where a UTF-8 path of the core becomes a path of the platform and back (docs/exporters.md 13.5:
// paths are wide on Windows). On Linux the bytes are the path. On Windows the UTF-8 is decoded by our own Text
// functions into a wide string; that branch has no test in CI (the checklist covers it).
class Path {
 public:
  static std::filesystem::path From(std::string_view utf8);
  static std::string ToUtf8(const std::filesystem::path& path);
};

}  // namespace exporters
}  // namespace shipcheck
