#pragma once

#include <string>
#include <vector>

namespace shipcheck {
namespace exporters {
namespace seam {

// The command line of an Unreal process into the switches of the core (docs/exporters.md 13.6). Unreal writes a switch as
// `-Name` or `-Name=value` (the value may be in double quotes); the core's own spelling, shared with the other engines, is
// `--shipcheck-name=value`. Only the arguments that start with `-ShipCheck` (any case) are translated:
//   -ShipCheckCapture            --shipcheck-capture
//   -ShipCheckOut=<folder>       --shipcheck-out=<folder>
//   -ShipCheckSession=<stem>     --shipcheck-session=<stem>
//   -ShipCheckMaxSegments=<n>    --shipcheck-max-segments=<n>
//   -ShipCheckKinds=<a,b>        --shipcheck-kinds=<a,b>
// Any other `-ShipCheck...` argument becomes `--shipcheck-<name>` unchanged in spirit, which the core refuses
// (`exporter.switch_invalid`), so a typo never silently turns a capture on or off.
class Switches {
 public:
  static std::vector<std::string> Translate(const std::string& commandLine);

  // The arguments of a command line: spaces separate them, double quotes keep a space inside one and are removed.
  static std::vector<std::string> Split(const std::string& commandLine);
};

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
