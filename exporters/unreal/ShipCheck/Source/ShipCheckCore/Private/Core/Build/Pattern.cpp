#include "Core/Build/Pattern.h"

#include <cstdint>
#include <vector>

#include "Core/Formats/Manifest.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

namespace {

std::string_view Trim(std::string_view text) {
  if (!text.empty() && text.back() == '/') text.remove_suffix(1);
  return text;
}

std::vector<std::string_view> Split(std::string_view text) {
  std::vector<std::string_view> parts;
  std::size_t at = 0;
  for (;;) {
    const std::size_t slash = text.find('/', at);
    if (slash == std::string_view::npos) {
      parts.push_back(text.substr(at));
      return parts;
    }
    parts.push_back(text.substr(at, slash - at));
    at = slash + 1;
  }
}

}  // namespace

bool Pattern::Valid(const Value& pattern) {
  if (!pattern.IsString()) return false;
  const std::string_view text = Trim(pattern.AsString());
  return Text::Length(text) <= static_cast<std::size_t>(Manifest::MaxPath) && Manifest::Normalized(text);
}

bool Pattern::HasWildcard(std::string_view text) { return text.find_first_of("*?") != std::string_view::npos; }

bool Pattern::Covers(std::string_view base, std::string_view path) {
  return path == base || (path.size() > base.size() && path.compare(0, base.size(), base) == 0 && path[base.size()] == '/');
}

bool Pattern::Matches(std::string_view pattern, std::string_view path) {
  const std::string_view text = Trim(pattern);
  if (!HasWildcard(text)) return Covers(text, path);
  const std::vector<std::string_view> wanted = Split(text);
  const std::vector<std::string_view> parts = Split(path);
  std::vector<bool> reach(parts.size() + 1, false);
  reach[0] = true;
  for (const std::string_view segment : wanted) {
    std::vector<bool> next(parts.size() + 1, false);
    for (std::size_t at = 0; at <= parts.size(); at++) {
      if (!reach[at]) continue;
      if (segment == "**") {
        for (std::size_t to = at; to <= parts.size(); to++) next[to] = true;
      } else if (at < parts.size() && Glob(segment, parts[at])) {
        next[at + 1] = true;
      }
    }
    reach = next;
  }
  for (std::size_t at = 1; at <= parts.size(); at++) {
    if (reach[at]) return true;
  }
  return false;
}

bool Pattern::Glob(std::string_view pattern, std::string_view name) {
  const std::vector<std::int32_t> p = Text::CodePoints(pattern);
  const std::vector<std::int32_t> s = Text::CodePoints(name);
  std::size_t pi = 0;
  std::size_t n = 0;
  std::size_t mark = 0;
  bool star = false;
  std::size_t starAt = 0;
  while (n < s.size()) {
    if (pi < p.size() && p[pi] == '*') {
      star = true;
      starAt = pi;
      mark = n;
      pi++;
    } else if (pi < p.size() && (p[pi] == '?' || p[pi] == s[n])) {
      pi++;
      n++;
    } else if (star) {
      pi = starAt + 1;
      mark++;
      n = mark;
    } else {
      return false;
    }
  }
  while (pi < p.size() && p[pi] == '*') pi++;
  return pi == p.size();
}

}  // namespace exporters
}  // namespace shipcheck
