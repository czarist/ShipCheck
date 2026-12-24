#pragma once

#include <cstdint>
#include <set>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Build/Notes.h"
#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// The outcome of a walk.
struct WalkResult {
  bool ok = false;
  std::vector<std::string> paths;
  std::int64_t walked = 0;
  std::int64_t ignored = 0;
  std::int64_t unlisted = 0;
  std::set<std::string> found;
  std::vector<bool> hits;
  std::vector<Value> problems;
};

// The walk of an exported build folder (docs/exporters.md 3.1). It lists the files below `root` as normalised
// relative paths, in a fixed order (names sorted in each folder, depth first, then the paths sorted by code point),
// and keeps only what the manifest will list: never the manifest itself at the root, never a file that `ignore`
// covers, and, when `list` names a subset, only the files it matches. A link is not followed and not listed: it is
// found with `symlink_status` (the entry itself, never what it points to), skipped whether it points to a file, a
// folder inside the build, a folder outside it or back up (a loop), and counted in a note; on Windows a junction
// (a reparse point of another kind) counts as a link too (that branch is compiled only there and is not proved in
// CI). An entry that is neither a folder, a link nor a regular file (a FIFO, a socket, a device) cannot be hashed
// safely and refuses the walk as `exporter.file_unreadable` for its path. Memory is bounded: at most `limit` + 1
// paths are held, a file that is only counted is counted as it is met and its name is never kept, and the names of one
// folder that the manifest will list are cut to `limit` + 1 as they come (E31). Reference targets are looked up as the walk goes,
// so the check of a reference needs no list of every file.
class Walk {
 public:
  static WalkResult Run(std::string_view root, const std::vector<std::string>& ignore, const std::vector<std::string>& list,
                        const std::set<std::string>& targets, std::int64_t limit, Notes& notes);
};

}  // namespace exporters
}  // namespace shipcheck
