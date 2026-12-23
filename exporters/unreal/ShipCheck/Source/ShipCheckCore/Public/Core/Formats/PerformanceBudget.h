#pragma once

#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// Performance capture, `docs/performance-budget.md` sections 2 and 3: validator and canonical writer.
// Model: `capture` {`name`, `engine`, `hardware`} (optional), `scenes` [ids], `metrics` (optional, `drawCalls` and
// `memoryBytes`), `budget` {`default`, `scenes` [entry with `id`]} (optional), `markers` [[t, s]] (optional with one
// scene), `frames` [[t, ft, ...metrics]].
class PerformanceBudget {
 public:
  static constexpr const char* Format = "shipcheck.perf-capture";
  static constexpr const char* Suffix = ".perf-capture.json";
  static constexpr const char* Id = "^[a-z][a-z0-9_]{0,31}$";
  static constexpr int MaxScenes = 32;
  static constexpr int MaxMarkers = 10000;
  static constexpr int MaxFrames = 250000;
  static constexpr std::int64_t MaxFt = 60000000;
  inline static const Names Top = {"format", "formatVersion", "x-exporter", "capture", "scenes", "metrics", "budget", "markers", "frames"};

  // The members of a budget entry, in the order the writer uses (section 3.2).
  inline static const Names Entry = {"minFps", "sustainMs", "spikeMs", "maxSpikes", "maxDrawCalls", "maxMemoryMiB", "maxMemoryGrowthMiBPerMin"};

  // The upper bound of a metric column, -1 for a name that is not a metric.
  static std::int64_t MetricMax(std::string_view name);

  static std::vector<Value> Validate(const Value& model);

  // The canonical text of a valid model: the layout of docs/performance-budget.md 8.2.
  static std::string Write(const Value& model);
};

}  // namespace exporters
}  // namespace shipcheck
