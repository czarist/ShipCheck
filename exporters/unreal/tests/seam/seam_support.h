#pragma once

// What the seam tests share: the fake host (docs/exporters.md 13.4, 13.7) with a synthetic clock, a log that keeps its lines,
// and a helper that lists a folder. Test code only.

#include <algorithm>
#include <cstdint>
#include <filesystem>
#include <map>
#include <string>
#include <vector>

#include "Plain/Backend.h"
#include "Plain/Host.h"
#include "support.h"

namespace shipcheck {
namespace exporters {
namespace tests {

class FakeHost : public seam::Host {
 public:
  std::int64_t time = 0;
  bool debug = true;
  std::string folder = Env::Scratch("unreal-seam");
  std::string map;
  bool raw = true;
  std::map<std::string, double> applied;
  std::map<std::string, std::int64_t> counters = {{"memory_physical", 1000000}};

  std::int64_t Now() override { return time; }
  bool DebugBuild() const override { return debug; }
  std::string DataFolder() const override { return folder; }
  std::string MapPath() override { return map; }
  std::string Engine() const override { return "unreal 5.9.0"; }
  std::string Stamp() override { return "20261223T120000"; }
  bool RawInput() const override { return raw; }
  std::int64_t Counter(const std::string& source) override {
    const auto found = counters.find(source);
    return found == counters.end() ? -1 : found->second;
  }
  double Applied(const std::string& action) override {
    const auto found = applied.find(action);
    return found == applied.end() ? 0.0 : found->second;
  }
};

struct Logged {
  std::vector<std::string> lines;
  seam::Backend::Log Sink() {
    return [this](const std::string& line) { lines.push_back(line); };
  }
  bool Has(const std::string& part) const {
    return std::any_of(lines.begin(), lines.end(), [&](const std::string& line) { return line.find(part) != std::string::npos; });
  }
};

// The file names in `folder` that end with `suffix`.
inline std::vector<std::string> Files(const std::string& folder, const std::string& suffix) {
  std::vector<std::string> found;
  std::error_code error;
  for (const auto& entry : std::filesystem::directory_iterator(folder, error)) {
    const std::string name = entry.path().filename().string();
    if (name.size() >= suffix.size() && name.compare(name.size() - suffix.size(), suffix.size(), suffix) == 0) found.push_back(entry.path().string());
  }
  std::sort(found.begin(), found.end());
  return found;
}

inline bool StartsWith(const std::string& text, const std::string& prefix) { return text.compare(0, prefix.size(), prefix) == 0; }

}  // namespace tests
}  // namespace exporters
}  // namespace shipcheck
