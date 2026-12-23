#include "Core/Formats/PerformanceBudget.h"

#include <unordered_set>

#include "Core/Check.h"

namespace shipcheck {
namespace exporters {

namespace {

struct Range {
  std::int64_t low;
  std::int64_t high;
};

// The range of each budget entry member, in the order of PerformanceBudget::Entry.
const Range kRanges[] = {{1, 1000}, {0, 600000}, {1, 60000}, {0, 1000000}, {1, 100000000}, {1, 1048576}, {1, 1048576}};

// The scene ids (empty when the list is not valid).
std::unordered_set<std::string> Scenes(Problems& report, const Value& scenes) {
  std::unordered_set<std::string> ids;
  if (!Check::Array(report, scenes, "/scenes", 1, PerformanceBudget::MaxScenes)) return ids;
  std::unordered_set<std::string> seen;
  for (std::size_t s = 0; s < scenes.Size(); s++) {
    const std::string at = Problems::At("/scenes", s);
    if (Check::Token(report, scenes.At(s), at, PerformanceBudget::Id)) {
      Check::Unique(report, seen, scenes.At(s).AsString(), at);
      ids.insert(scenes.At(s).AsString());
    }
  }
  return ids;
}

// The metric columns; returns the upper bound of each column, in order.
std::vector<std::int64_t> Metrics(Problems& report, const Value& metrics) {
  std::vector<std::int64_t> highs;
  if (!Check::Array(report, metrics, "/metrics", 0, 16)) return highs;
  std::unordered_set<std::string> seen;
  for (std::size_t m = 0; m < metrics.Size(); m++) {
    const std::string at = Problems::At("/metrics", m);
    if (Check::Choice(report, metrics.At(m), at, {"drawCalls", "memoryBytes"})) {
      Check::Unique(report, seen, metrics.At(m).AsString(), at);
      highs.push_back(PerformanceBudget::MetricMax(metrics.At(m).AsString()));
    }
  }
  return highs;
}

// One budget entry; `scene` entries need an `id`. Returns whether the object shape passed.
bool EntryCheck(Problems& report, const Value& value, const std::string& at, bool scene) {
  Names allowed = PerformanceBudget::Entry;
  if (scene) allowed.push_back("id");
  if (!Check::Object(report, value, at, allowed, scene ? Names{"id"} : Names{})) return false;
  for (std::size_t k = 0; k < PerformanceBudget::Entry.size(); k++) {
    const std::string_view key = PerformanceBudget::Entry[k];
    if (value.Has(key)) Check::Integer(report, value.Get(key), at + "/" + std::string(key), kRanges[k].low, kRanges[k].high);
  }
  return true;
}

void Budget(Problems& report, const Value& budget, const std::unordered_set<std::string>& scenes) {
  if (!Check::Object(report, budget, "/budget", {"default", "scenes"}, {})) return;
  if (budget.Has("default")) EntryCheck(report, budget.Get("default"), "/budget/default", false);
  if (!budget.Has("scenes") || !Check::Array(report, budget.Get("scenes"), "/budget/scenes", 0, PerformanceBudget::MaxScenes)) return;
  std::unordered_set<std::string> seen;
  const Value& list = budget.Get("scenes");
  for (std::size_t e = 0; e < list.Size(); e++) {
    const std::string at = Problems::At("/budget/scenes", e);
    if (!EntryCheck(report, list.At(e), at, true)) continue;
    const Value& entry = list.At(e);
    if (!Check::Token(report, entry.Get("id"), at + "/id", PerformanceBudget::Id)) continue;
    const std::string& id = entry.Get("id").AsString();
    if (scenes.count(id) == 0) report.Add("invalid_reference", at + "/id");
    Check::Unique(report, seen, id, at + "/id");
  }
}

// `markers`: required and not empty with two or more scenes, `[t, s]` rows in time order.
void Markers(Problems& report, const Value& model, std::size_t scenes) {
  const bool several = scenes > 1;
  if (!model.Has("markers")) {
    if (several) report.Add("missing_member", "/markers");
    return;
  }
  const Value& markers = model.Get("markers");
  if (!Check::Array(report, markers, "/markers", several ? 1 : 0, PerformanceBudget::MaxMarkers)) return;
  std::int64_t last = -1;
  for (std::size_t m = 0; m < markers.Size(); m++) {
    const std::string at = Problems::At("/markers", m);
    if (!Check::Row(report, markers.At(m), at, 2)) continue;
    const Value& row = markers.At(m);
    if (Check::Integer(report, row.At(0), at + "/0", 0, Check::MaxSafe)) {
      if (row.At(0).AsInt() < last) report.Add("time_order", at + "/0");
      last = row.At(0).AsInt();
    }
    if (row.At(1).AsInt() < 0 || row.At(1).AsInt() >= static_cast<std::int64_t>(scenes)) report.Add("invalid_reference", at + "/1");
  }
}

// The frame rows: `[t, ft, ...metrics]`, `t` strictly increasing, `ft` 1 to 60000000.
void Frames(Problems& report, const Value& frames, const std::vector<std::int64_t>& highs) {
  if (!Check::Array(report, frames, "/frames", 0, PerformanceBudget::MaxFrames)) return;
  std::int64_t last = -1;
  for (std::size_t f = 0; f < frames.Size(); f++) {
    if (report.Full()) return;
    const std::string at = Problems::At("/frames", f);
    if (!Check::Row(report, frames.At(f), at, 2 + highs.size())) continue;
    const Value& row = frames.At(f);
    if (Check::Integer(report, row.At(0), at + "/0", 0, Check::MaxSafe)) {
      if (row.At(0).AsInt() <= last) report.Add("time_order", at + "/0");
      last = row.At(0).AsInt();
    }
    Check::Integer(report, row.At(1), at + "/1", 1, PerformanceBudget::MaxFt);
    for (std::size_t m = 0; m < highs.size(); m++) Check::Integer(report, row.At(2 + m), Problems::At(at, 2 + m), 0, highs[m]);
  }
}

std::string BudgetText(const Value& budget) {
  Raw raw;
  if (budget.Has("default")) raw["default"] = Text::Compact(budget.Get("default"), PerformanceBudget::Entry);
  if (budget.Has("scenes")) {
    Names order = {"id"};
    order.insert(order.end(), PerformanceBudget::Entry.begin(), PerformanceBudget::Entry.end());
    std::vector<std::string> entries;
    const Value& list = budget.Get("scenes");
    for (std::size_t e = 0; e < list.Size(); e++) entries.push_back(Text::Compact(list.At(e), order));
    raw["scenes"] = "[" + Text::Join(entries, ", ") + "]";
  }
  return Text::Compact(budget, {"default", "scenes"}, raw);
}

}  // namespace

std::int64_t PerformanceBudget::MetricMax(std::string_view name) {
  if (name == "drawCalls") return 100000000;
  if (name == "memoryBytes") return 1099511627775;
  return -1;
}

std::vector<Value> PerformanceBudget::Validate(const Value& model) {
  Problems report;
  if (!model.IsObject()) {
    report.Add("wrong_type", "");
    return report.Items();
  }
  Check::Header(report, model, Format);
  Check::Object(report, model, "", Top, {"scenes", "frames"});
  if (!Check::Present(model, {"scenes", "frames"})) return report.Items();
  if (model.Has("capture")) Check::Labels(report, model.Get("capture"), "/capture", {"name", "engine", "hardware"});
  const std::unordered_set<std::string> scenes = Scenes(report, model.Get("scenes"));
  const Value none = Value::Array();
  const std::vector<std::int64_t> highs = Metrics(report, model.Has("metrics") ? model.Get("metrics") : none);
  if (model.Has("budget")) Budget(report, model.Get("budget"), scenes);
  if (!scenes.empty()) Markers(report, model, model.Get("scenes").Size());
  if (report.Ok()) Frames(report, model.Get("frames"), highs);
  return report.Items();
}

std::string PerformanceBudget::Write(const Value& model) {
  std::string out = std::string("{\n\"format\": \"") + Format + "\",\n\"formatVersion\": 1,\n";
  if (model.Has(Check::ExporterMember)) out += "\"x-exporter\": " + Text::Quote(model.Get(Check::ExporterMember).AsString()) + ",\n";
  const Value& capture = model.Get("capture");
  if (capture.IsObject() && capture.Size() > 0) out += "\"capture\": " + Text::Compact(capture, {"name", "engine", "hardware"}) + ",\n";
  out += "\"scenes\": " + Text::Strings(model.Get("scenes")) + ",\n";
  if (model.Has("metrics")) out += "\"metrics\": " + Text::Strings(model.Get("metrics")) + ",\n";
  if (model.Has("budget")) out += "\"budget\": " + BudgetText(model.Get("budget")) + ",\n";
  if (model.Has("markers")) out += "\"markers\": " + Text::SpacedRows(model.Get("markers")) + ",\n";
  const Value& frames = model.Get("frames");
  std::vector<std::string> lines;
  lines.reserve(frames.Size());
  for (std::size_t f = 0; f < frames.Size(); f++) lines.push_back(Text::Row(frames.At(f)));
  out += "\"frames\": [\n" + Text::Block(lines) + "]\n}\n";
  return out;
}

}  // namespace exporters
}  // namespace shipcheck
