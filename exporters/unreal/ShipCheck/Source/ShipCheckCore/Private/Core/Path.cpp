#include "Core/Path.h"

#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

#if defined(_WIN32)

std::filesystem::path Path::From(std::string_view utf8) {
  std::wstring wide;
  std::size_t at = 0;
  while (at < utf8.size()) {
    std::int32_t code = 0;
    const std::size_t used = Text::Decode(utf8, at, code, true);
    if (used == 0) {
      wide.push_back(static_cast<wchar_t>(0xFFFD));
      at++;
      continue;
    }
    at += used;
    if (code >= 0x10000) {
      const std::int32_t offset = code - 0x10000;
      wide.push_back(static_cast<wchar_t>(0xD800 + (offset >> 10)));
      wide.push_back(static_cast<wchar_t>(0xDC00 + (offset & 0x3FF)));
    } else {
      wide.push_back(static_cast<wchar_t>(code));
    }
  }
  return std::filesystem::path(wide);
}

std::string Path::ToUtf8(const std::filesystem::path& path) {
  const std::wstring wide = path.wstring();
  std::string out;
  for (std::size_t i = 0; i < wide.size(); i++) {
    std::int32_t code = static_cast<std::int32_t>(wide[i]);
    if (code >= 0xD800 && code <= 0xDBFF && i + 1 < wide.size() && wide[i + 1] >= 0xDC00 && wide[i + 1] <= 0xDFFF) {
      code = 0x10000 + ((code - 0xD800) << 10) + (static_cast<std::int32_t>(wide[i + 1]) - 0xDC00);
      i++;
    }
    Text::Append(out, code);
  }
  return out;
}

#else

std::filesystem::path Path::From(std::string_view utf8) { return std::filesystem::path(std::string(utf8)); }

std::string Path::ToUtf8(const std::filesystem::path& path) { return path.string(); }

#endif

}  // namespace exporters
}  // namespace shipcheck
