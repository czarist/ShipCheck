#include "Core/Formats/SessionStability.h"

#include <unordered_set>

#include "Core/Check.h"

namespace shipcheck {
namespace exporters {

namespace {

void SessionCheck(Problems& report, const Value& session) {
  if (!Check::Object(report, session, "/session", SessionStability::Session, {})) return;
  for (const char* key : {"name", "engine", "build"}) {
    if (session.Has(key)) Check::Label(report, session.Get(key), std::string("/session/") + key, Check::LabelMax);
  }
  if (session.Has("warmupMs")) Check::Integer(report, session.Get("warmupMs"), "/session/warmupMs", 0, SessionStability::MaxWarmup);
}

// The samples of one resource: at most 50000, `[t, v]`, `t` strictly increasing.
void Samples(Problems& report, const Value& rows, const std::string& pointer) {
  if (rows.Size() > static_cast<std::size_t>(SessionStability::MaxSamples)) {
    report.Add("too_many_items", pointer);
    return;
  }
  std::int64_t last = -1;
  for (std::size_t s = 0; s < rows.Size(); s++) {
    if (report.Full()) return;
    const std::string at = Problems::At(pointer, s);
    if (!Check::Row(report, rows.At(s), at, 2)) continue;
    const Value& row = rows.At(s);
    if (Check::Integer(report, row.At(0), at + "/0", 0, SessionStability::MaxT)) {
      if (row.At(0).AsInt() <= last) report.Add("time_order", at + "/0");
      last = row.At(0).AsInt();
    }
    Check::Integer(report, row.At(1), at + "/1", 0, Check::MaxSafe);
  }
}

}  // namespace

bool SessionStability::UnitFits(std::string_view kind, std::string_view unit) {
  if (kind == "memory" || kind == "gpu_memory") return unit == "bytes";
  if (kind == "handles" || kind == "threads" || kind == "objects") return unit == "count";
  return unit == "bytes" || unit == "count";
}

std::vector<Value> SessionStability::Validate(const Value& model) {
  Problems report;
  if (!model.IsObject()) {
    report.Add("wrong_type", "");
    return report.Items();
  }
  Check::Header(report, model, Format);
  Check::Object(report, model, "", Top, {"resources"});
  if (!Check::Present(model, {"resources"})) return report.Items();
  if (model.Has("session")) SessionCheck(report, model.Get("session"));
  const Value& resources = model.Get("resources");
  if (!Check::Array(report, resources, "/resources", 1, MaxResources)) return report.Items();
  std::unordered_set<std::string> ids;
  std::int64_t total = 0;
  for (std::size_t r = 0; r < resources.Size(); r++) {
    const std::string at = Problems::At("/resources", r);
    if (!Check::Object(report, resources.At(r), at, Resource, {"id", "kind", "unit", "samples"})) continue;
    const Value& resource = resources.At(r);
    if (Check::Token(report, resource.Get("id"), at + "/id", Id)) Check::Unique(report, ids, resource.Get("id").AsString(), at + "/id");
    const bool kindOk = Check::Choice(report, resource.Get("kind"), at + "/kind", Kinds);
    if (Check::Choice(report, resource.Get("unit"), at + "/unit", Units) && kindOk) {
      if (!UnitFits(resource.Get("kind").AsString(), resource.Get("unit").AsString())) report.Add("invalid_value", at + "/unit");
    }
    if (resource.Has("maxGrowthPerMinute")) {
      Check::Integer(report, resource.Get("maxGrowthPerMinute"), at + "/maxGrowthPerMinute", 1, MaxGrowth);
    }
    const Value& samples = resource.Get("samples");
    if (!samples.IsArray()) {
      report.Add("wrong_type", at + "/samples");
      continue;
    }
    total += static_cast<std::int64_t>(samples.Size());
    if (total > MaxFileSamples) {
      report.Add("too_many_items", "/resources");
      return report.Items();
    }
  }
  if (report.Ok()) {
    for (std::size_t r = 0; r < resources.Size(); r++) {
      Samples(report, resources.At(r).Get("samples"), Problems::At("/resources", r) + "/samples");
    }
  }
  return report.Items();
}

std::string SessionStability::Write(const Value& model) {
  std::string out = std::string("{\n\"format\": \"") + Format + "\",\n\"formatVersion\": 1,\n";
  if (model.Has(Check::ExporterMember)) out += "\"x-exporter\": " + Text::Quote(model.Get(Check::ExporterMember).AsString()) + ",\n";
  const Value& session = model.Get("session");
  if (session.IsObject() && session.Size() > 0) out += "\"session\": " + Text::Compact(session, Session) + ",\n";
  std::vector<std::string> resources;
  const Value& list = model.Get("resources");
  for (std::size_t r = 0; r < list.Size(); r++) {
    const Value& samples = list.At(r).Get("samples");
    std::vector<std::string> lines;
    lines.reserve(samples.Size());
    for (std::size_t s = 0; s < samples.Size(); s++) lines.push_back(Text::Row(samples.At(s)));
    // The head ends with `"samples": [}`: the `}` is dropped, the rows and the closing `]}` follow.
    Raw raw;
    raw["samples"] = "[";
    const std::string head = Text::Compact(list.At(r), Resource, raw);
    resources.push_back(head.substr(0, head.size() - 1) + "\n" + Text::Block(lines) + "]}");
  }
  out += "\"resources\": [\n" + Text::Block(resources) + "]\n}\n";
  return out;
}

}  // namespace exporters
}  // namespace shipcheck
