#include "Core/Build/Platform.h"

#include <algorithm>
#include <utility>

namespace shipcheck {
namespace exporters {

namespace {

bool Has(const std::vector<std::string>& features, std::string_view name) {
  return std::find(features.begin(), features.end(), name) != features.end();
}

}  // namespace

std::string Platform::FromFeatures(const std::vector<std::string>& features) {
  static const std::pair<const char*, const char*> architectures[] = {{"x86_64", "x64"}, {"arm64", "arm64"}, {"x86_32", "x86"}, {"arm32", "arm32"}};
  std::string system;
  for (const std::string_view candidate : Systems) {
    if (Has(features, candidate)) {
      system = std::string(candidate);
      break;
    }
  }
  if (system.empty()) return "";
  for (const auto& pair : architectures) {
    if (Has(features, pair.first)) return system + "-" + pair.second;
  }
  return "";
}

}  // namespace exporters
}  // namespace shipcheck
