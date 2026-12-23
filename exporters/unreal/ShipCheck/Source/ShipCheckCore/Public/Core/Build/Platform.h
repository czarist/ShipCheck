#pragma once

#include <string>
#include <vector>

#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// `build.platform` from the export features of the engine (docs/exporters.md 3.1): `windows-x64`, `linux-x64`,
// `linux-arm64`, `macos-arm64`. A preset that does not map gives "" and the member is left out.
class Platform {
 public:
  inline static const Names Systems = {"windows", "linux", "macos"};
  static std::string FromFeatures(const std::vector<std::string>& features);
};

}  // namespace exporters
}  // namespace shipcheck
