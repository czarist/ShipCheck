#include "Core/Build/Walk.h"

#include <algorithm>
#include <filesystem>

#include "Core/Build/Pattern.h"
#include "Core/Capture/Session.h"
#include "Core/Formats/Manifest.h"
#include "Core/Path.h"
#include "Core/Sink.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

namespace {

namespace fs = std::filesystem;

struct Entries {
  bool ok = false;
  bool special = false;  // a name that is neither a folder, a link nor a regular file
  std::string specialPath;
  std::vector<std::string> files;
  std::vector<std::string> folders;
  std::vector<std::string> links;
};

// An entry that the build must not follow: a symbolic link, and on Windows a junction.
bool IsLink(const fs::file_status& status) {
  if (fs::is_symlink(status)) return true;
#ifdef _WIN32
  return status.type() == fs::file_type::junction;
#else
  return false;
#endif
}

std::string Below(const std::string& folder, const std::string& name) { return folder.empty() ? name : folder + "/" + name; }

// A name of the file system shown in a note or a problem: every byte that is not part of well-formed UTF-8 becomes U+FFFD, so
// a value the format would refuse never leaves this core. The real name is still the one that is opened.
std::string Shown(const std::string& name) {
  std::string out;
  std::size_t at = 0;
  while (at < name.size()) {
    const unsigned char lead = static_cast<unsigned char>(name[at]);
    std::size_t width = lead < 0x80 ? 1 : lead >= 0xC2 && lead <= 0xDF ? 2 : lead >= 0xE0 && lead <= 0xEF ? 3 : lead >= 0xF0 && lead <= 0xF4 ? 4 : 0;
    bool good = width != 0 && at + width <= name.size();
    for (std::size_t i = 1; good && i < width; i++) good = (static_cast<unsigned char>(name[at + i]) & 0xC0) == 0x80;
    if (good && width == 3) {
      const unsigned char second = static_cast<unsigned char>(name[at + 1]);
      good = !(lead == 0xE0 && second < 0xA0) && !(lead == 0xED && second >= 0xA0);
    } else if (good && width == 4) {
      const unsigned char second = static_cast<unsigned char>(name[at + 1]);
      good = !(lead == 0xF0 && second < 0x90) && !(lead == 0xF4 && second >= 0x90);
    }
    if (good) {
      out.append(name, at, width);
      at += width;
    } else {
      out += "\xEF\xBF\xBD";
      at++;
    }
  }
  return out;
}

Value Problem(std::string_view code, std::string_view name, Value value) { return Conf::Problem(code, {{std::string(name), std::move(value)}}); }

// One file: counted, looked up as a reference target, then ignored, left out of the subset, or kept. Returns whether the
// manifest will list it (the walk then keeps its name; any other file is only counted).
bool Count(const std::string& path, const std::vector<std::string>& ignore, const std::vector<std::string>& list,
           const std::set<std::string>& targets, WalkResult& result) {
  if (path == Manifest::Name) {
    result.found.insert(path);
    return false;
  }
  result.walked++;
  if (targets.count(path) != 0) result.found.insert(path);
  for (const std::string& base : ignore) {
    if (Pattern::Covers(base, path)) {
      result.ignored++;
      return false;
    }
  }
  if (!list.empty()) {
    bool chosen = false;
    for (std::size_t i = 0; i < list.size(); i++) {
      if (!Pattern::Matches(list[i], path)) continue;
      result.hits[i] = true;
      chosen = true;
    }
    if (!chosen) {
      result.unlisted++;
      return false;
    }
  }
  return true;
}

// A file the manifest will list: its path must be listable and the limit not passed. Returns true and sets `problem` when
// the walk must stop.
bool Admit(const std::string& path, std::int64_t limit, WalkResult& result, Value& problem) {
  if (!Manifest::Normalized(path) || Text::Length(path) > static_cast<std::size_t>(Manifest::MaxPath)) {
    problem = Problem("exporter.path_invalid", "path", Value::String(Text::Left(Shown(path), 200)));
    return true;
  }
  result.paths.push_back(path);
  if (static_cast<std::int64_t>(result.paths.size()) > limit) {
    problem = Problem("exporter.limit_files", "limit", Value::Int(limit));
    return true;
  }
  return false;
}

// The sorted names of the files of one folder that the manifest will list (at most `limit` + 1, the smallest by code point:
// the walk cannot go past the limit) and the sorted folder names; links are left out and listed for a note. Every other
// file is counted as it is met and its name is not kept, so a folder of a million ignored files holds none (E31).
Entries List(std::string_view root, const std::string& folder, const std::vector<std::string>& ignore, const std::vector<std::string>& list,
             const std::set<std::string>& targets, std::int64_t limit, WalkResult& result) {
  Entries entries;
  const std::size_t room = static_cast<std::size_t>(limit) + 1;
  std::error_code ec;
  fs::directory_iterator it(Path::From(folder.empty() ? std::string(root) : Sink::Join(root, folder)), ec);
  if (ec) return entries;
  for (; it != fs::directory_iterator(); it.increment(ec)) {
    if (ec) return entries;
    const std::string name = Path::ToUtf8(it->path().filename());
    const fs::file_status status = it->symlink_status(ec);
    if (ec) return entries;
    if (IsLink(status)) {
      entries.links.push_back(Below(folder, name));
    } else if (fs::is_directory(status)) {
      entries.folders.push_back(name);
    } else if (fs::is_regular_file(status)) {
      if (Count(Below(folder, name), ignore, list, targets, result)) {
        entries.files.push_back(name);
        if (entries.files.size() >= 2 * room) {
          std::sort(entries.files.begin(), entries.files.end());
          entries.files.resize(room);
        }
      }
    } else if (!entries.special) {
      entries.special = true;
      entries.specialPath = Below(folder, name);
    }
  }
  if (ec) return entries;
  std::sort(entries.files.begin(), entries.files.end());
  if (entries.files.size() > room) entries.files.resize(room);
  std::sort(entries.folders.begin(), entries.folders.end());
  std::sort(entries.links.begin(), entries.links.end());
  entries.ok = true;
  return entries;
}

}  // namespace

WalkResult Walk::Run(std::string_view root, const std::vector<std::string>& ignore, const std::vector<std::string>& list,
                     const std::set<std::string>& targets, std::int64_t limit, Notes& notes) {
  WalkResult result;
  result.hits.assign(list.size(), false);
  std::vector<std::string> stack;
  stack.push_back("");
  while (!stack.empty()) {
    const std::string folder = stack.back();
    stack.pop_back();
    const Entries entries = List(root, folder, ignore, list, targets, limit, result);
    for (const std::string& link : entries.links) notes.Note("exporter.link_skipped", "path", Shown(link));
    if (!entries.ok || entries.special) {
      const std::string where = Shown(entries.special ? entries.specialPath : (folder.empty() ? "." : folder));
      result.problems = {Problem("exporter.file_unreadable", "path", Value::String(where))};
      return result;
    }
    for (const std::string& name : entries.files) {
      Value problem;
      if (Admit(Below(folder, name), limit, result, problem)) {
        result.problems = {problem};
        return result;
      }
    }
    for (auto name = entries.folders.rbegin(); name != entries.folders.rend(); ++name) stack.push_back(Below(folder, *name));
  }
  std::sort(result.paths.begin(), result.paths.end());
  result.ok = true;
  return result;
}

}  // namespace exporters
}  // namespace shipcheck
