#pragma once

#include <map>
#include <string>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// The kind and unit a built-in counter source stands for.
struct SourceInfo {
  std::string kind;
  std::string unit;
};

// One declaration read: the format's resources, and where each value comes from.
struct CounterSet {
  bool ok = false;
  std::vector<Value> problems;
  // id, kind, unit and, when declared, maxGrowthPerMinute.
  std::vector<Value> resources;
  // The built-in source of each resource, "" for a counter of the developer's own.
  std::vector<std::string> sources;
  // True where the declaration says the seam polls the counter (`"callable": true`); false where it is fed by a call.
  // The function itself lives in the seam: the core holds no callback.
  std::vector<bool> polled;
};

// The counters of a session stability series, built-in and the developer's own (docs/exporters.md 3.7). The built-in
// sources of an engine (the table `sources`: the id the developer names with the kind and unit it stands for) are the
// seam's; nothing is faked: a game that can count a handle or a thread itself declares a counter of its own and feeds it.
class Counters {
 public:
  inline static const Names Keys = {"id", "source", "kind", "unit", "maxGrowthPerMinute", "callable"};

  // One declaration (an array of objects of the developer) into the format's resources and their sources. A built-in
  // source fixes kind and unit; a counter of the developer's own names both. A problem names the position and the
  // reason, never rewrites an id.
  static CounterSet Parse(const Value& declared, const std::map<std::string, SourceInfo>& sources);
  // The interval of the timer in milliseconds, an integer from 100 ms to a minute.
  static bool IntervalOk(const Value& value);

 private:
  static std::string Reason(const Value& entry, const std::map<std::string, SourceInfo>& sources);
  static Value Problem(std::size_t position, const std::string& id, const std::string& reason);
};

}  // namespace exporters
}  // namespace shipcheck
