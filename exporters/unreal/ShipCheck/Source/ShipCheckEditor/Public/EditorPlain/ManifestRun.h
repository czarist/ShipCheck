#pragma once

#include <functional>
#include <string>

namespace shipcheck {
namespace exporters {
namespace seam {

// What the manifest command knows (docs/exporters.md 3.1, 13.6): the folder of the packaged build, the labels the project
// gives, and the settings text (JSON) of the manifest rules.
struct ManifestArgs {
  std::string root;
  std::string settingsJson;
  std::string name;
  std::string version;
  std::string platform;
};

// One manifest run for the commandlet and the tests: the settings, the core builder, the messages on the log. A hook that never
// fails the build is not offered (EX-33): a CI that needs a failure runs the commandlet and reads its exit code.
class ManifestRun {
 public:
  using Log = std::function<void(const std::string&)>;

  // 0 the manifest was written, 1 it was refused (nothing was written), 2 a wrong argument (no absolute build folder).
  static int Run(const ManifestArgs& args, const Log& log);
};

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
