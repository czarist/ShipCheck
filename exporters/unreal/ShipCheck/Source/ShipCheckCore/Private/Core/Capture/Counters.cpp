#include "Core/Capture/Counters.h"

#include <algorithm>

#include "Core/Capture/Session.h"

namespace shipcheck {
namespace exporters {

CounterSet Counters::Parse(const Value& declared, const std::map<std::string, SourceInfo>& sources) {
  CounterSet found;
  if (!declared.IsArray() || declared.Size() == 0) {
    found.problems.push_back(Problem(0, "", "none_declared"));
    return found;
  }
  for (std::size_t position = 0; position < declared.Size(); position++) {
    const Value& entry = declared.At(position);
    const std::string id = entry.IsObject() && entry.Has("id") ? Text::Str(entry.Get("id")) : "";
    if (!entry.IsObject()) {
      found.problems.push_back(Problem(position, id, "not_an_object"));
      continue;
    }
    const std::string reason = Reason(entry, sources);
    if (!reason.empty()) {
      found.problems.push_back(Problem(position, id, reason));
      continue;
    }
    Value resource = Value::Object();
    resource.Set("id", entry.Get("id"));
    const std::string source = entry.Has("source") ? entry.Get("source").AsString() : "";
    resource.Set("kind", !source.empty() ? Value::String(sources.at(source).kind) : entry.Get("kind"));
    resource.Set("unit", !source.empty() ? Value::String(sources.at(source).unit) : entry.Get("unit"));
    if (entry.Has("maxGrowthPerMinute")) resource.Set("maxGrowthPerMinute", entry.Get("maxGrowthPerMinute"));
    found.resources.push_back(resource);
    found.sources.push_back(source);
    found.polled.push_back(entry.Has("callable"));
  }
  found.ok = found.problems.empty();
  return found;
}

// Why a declaration is refused, "" when it is fine. The id grammar and the kind and unit pairs are checked later by the
// format's own validator, so there is one rule for them.
std::string Counters::Reason(const Value& entry, const std::map<std::string, SourceInfo>& sources) {
  for (const std::string& key : entry.Keys()) {
    if (std::find(Keys.begin(), Keys.end(), key) == Keys.end()) return "unknown_key";
  }
  if (!entry.Get("id").IsString()) return "id_missing";
  if (entry.Has("source")) {
    if (!entry.Get("source").IsString() || sources.count(entry.Get("source").AsString()) == 0) return "source_unknown";
    if (entry.Has("kind") || entry.Has("unit") || entry.Has("callable")) return "source_with_kind";
    return "";
  }
  if (!entry.Get("kind").IsString() || !entry.Get("unit").IsString()) return "kind_missing";
  if (entry.Has("callable") && !(entry.Get("callable").IsBool() && entry.Get("callable").AsBool())) return "callable_invalid";
  return "";
}

Value Counters::Problem(std::size_t position, const std::string& id, const std::string& reason) {
  return Conf::Problem("exporter.counter_invalid", {{"position", Value::Int(static_cast<std::int64_t>(position))},
                                                    {"id", Value::String(Text::Left(id, 64))},
                                                    {"reason", Value::String(reason)}});
}

bool Counters::IntervalOk(const Value& value) { return value.IsInt() && value.AsInt() >= 100 && value.AsInt() <= 60000; }

}  // namespace exporters
}  // namespace shipcheck
