#pragma once

#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// Session stability series, `docs/session-stability.md` section 2: validator and canonical writer.
// Model: `session` {`name`, `engine`, `build`, `warmupMs`} (optional), `resources` [{`id`, `kind`, `unit`,
// `maxGrowthPerMinute` (optional), `samples` [[t, v]]}], `t` in milliseconds.
class SessionStability {
 public:
  static constexpr const char* Format = "shipcheck.session-stability";
  static constexpr const char* Suffix = ".session-stability.json";
  static constexpr const char* Id = "^[a-z][a-z0-9_]{0,39}$";
  inline static const Names Kinds = {"memory", "gpu_memory", "handles", "threads", "objects", "other"};
  inline static const Names Units = {"bytes", "count"};
  static constexpr int MaxResources = 16;
  static constexpr int MaxSamples = 50000;
  static constexpr int MaxFileSamples = 200000;
  static constexpr int MaxFiles = 3;
  static constexpr std::int64_t MaxT = 1099511627775;       // 2^40 - 1
  static constexpr std::int64_t MaxGrowth = 1099511627776;  // 2^40
  static constexpr int MaxWarmup = 3600000;
  inline static const Names Top = {"format", "formatVersion", "x-exporter", "session", "resources"};
  inline static const Names Session = {"name", "engine", "build", "warmupMs"};
  inline static const Names Resource = {"id", "kind", "unit", "maxGrowthPerMinute", "samples"};

  // Whether a kind may have a unit (2.5: `other` is either).
  static bool UnitFits(std::string_view kind, std::string_view unit);

  static std::vector<Value> Validate(const Value& model);

  // The canonical text of a valid model: the layout of docs/session-stability.md 8.2.
  static std::string Write(const Value& model);
};

}  // namespace exporters
}  // namespace shipcheck
