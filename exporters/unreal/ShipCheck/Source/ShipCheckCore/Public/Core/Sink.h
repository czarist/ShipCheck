#pragma once

#include <cstdint>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// The result of a sink call: the written path, or the problems (each with a stable `code` and its parameters).
struct Result {
  bool ok = false;
  std::string path;
  std::vector<Value> problems;
};

// The file sink (docs/exporters.md 4.1, 4.3): writes the bytes of one document into a temporary file in the
// destination folder, checks its size, then renames it. A name that exists is never overwritten: a series gets the
// next free counter, the manifest's fixed name is refused. The standard library has no rename that refuses to replace
// a file, so the name is checked first and renamed after; the one-capture-per-folder rule of docs/manifest.md 0.1.2
// makes that enough. A failed write removes its temporary file. A stale `<name>.partial` left by a crash blocks that
// final name: a series takes the next counter, the manifest is refused with `exporter.file_exists`; the developer
// deletes the `.partial` file. Paths are UTF-8 text.
class Sink {
 public:
  static constexpr std::int64_t MaxBytes = 8388608;  // 8 MiB, the file limit of every format
  static constexpr int MaxSerial = 999;
  static constexpr const char* Stem = "^[A-Za-z0-9_-]{1,64}$";
  static constexpr const char* Suffix = "^(\\.[a-z0-9-]+)+\\.json$";
  static constexpr const char* Partial = ".partial";

  // An absolute path: a leading `/` or a drive letter and a separator (`C:/`, `C:\`).
  static bool IsAbsolute(std::string_view path);

  // The folder `relative` below `root` (an absolute folder the developer chose). Refused, never followed: an
  // absolute `relative`, a drive letter, a backslash, an empty, `.` or `..` segment.
  static Result Inside(std::string_view root, std::string_view relative);

  // `folder` and `name` joined with one `/`.
  static std::string Join(std::string_view folder, std::string_view name);

  // A file of a series: `<stem>-<nnn><suffix>`, the first counter from 001 whose name is free.
  static Result WriteSeries(std::string_view folder, std::string_view stem, std::string_view suffix, std::string_view data);

  // A file with one fixed name (the manifest): refused when the name is taken.
  static Result WriteFixed(std::string_view folder, std::string_view name, std::string_view data);

  // Writes `<name>.partial`, checks its size, renames it to `name`; on any failure the temporary file is removed.
  // The low-level step of WriteSeries and WriteFixed, which choose a free name first.
  static Result Commit(std::string_view folder, std::string_view name, std::string_view data);

  // The failure of a commit: `exporter.write_failed`, then the temporary file is removed when it was created; a removal
  // that fails is said as `exporter.cleanup_failed` after it, naming the file, never hidden (E31).
  static Result Failed(std::string_view name, const std::string& step, std::int64_t error, const std::string& temp,
                       bool created);

 private:
  static std::vector<Value> Problem(std::string_view code, std::vector<std::pair<std::string, Value>> members);
  static Result Done(std::string path, std::vector<Value> problems);
  static std::vector<Value> Refuse(std::string_view folder, std::string_view data);
  static bool Taken(const std::string& path);
};

}  // namespace exporters
}  // namespace shipcheck
