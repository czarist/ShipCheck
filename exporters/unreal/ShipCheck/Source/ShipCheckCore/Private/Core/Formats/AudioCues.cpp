#include "Core/Formats/AudioCues.h"

#include <unordered_set>

#include "Core/Check.h"

namespace shipcheck {
namespace exporters {

namespace {

std::unordered_set<std::string> Visuals(Problems& report, const Value& visuals) {
  std::unordered_set<std::string> ids;
  if (!Check::Array(report, visuals, "/visuals", 0, AudioCues::MaxVisuals)) return ids;
  for (std::size_t v = 0; v < visuals.Size(); v++) {
    const std::string at = Problems::At("/visuals", v);
    if (Check::Token(report, visuals.At(v), at, AudioCues::Id)) Check::Unique(report, ids, visuals.At(v).AsString(), at);
  }
  return ids;
}

void Alternatives(Problems& report, const Value& alternatives, const std::string& pointer, const std::unordered_set<std::string>& visuals) {
  if (!Check::Array(report, alternatives, pointer, 0, AudioCues::MaxAlternatives)) return;
  std::unordered_set<std::string> seen;
  for (std::size_t a = 0; a < alternatives.Size(); a++) {
    const std::string at = Problems::At(pointer, a);
    if (!Check::Token(report, alternatives.At(a), at, AudioCues::Id)) continue;
    const std::string& id = alternatives.At(a).AsString();
    if (visuals.count(id) == 0) report.Add("invalid_reference", at);
    Check::Unique(report, seen, id, at);
  }
}

// The catalogue; returns, per cue, whether it is directional.
std::vector<bool> Cues(Problems& report, const Value& cues, const std::unordered_set<std::string>& visuals) {
  std::vector<bool> directional;
  if (!Check::Array(report, cues, "/cues", 1, AudioCues::MaxCues)) return directional;
  std::unordered_set<std::string> ids;
  for (std::size_t c = 0; c < cues.Size(); c++) {
    const std::string at = Problems::At("/cues", c);
    directional.push_back(false);
    if (!Check::Object(report, cues.At(c), at, AudioCues::Cue, {"id", "role", "alternatives"})) continue;
    const Value& cue = cues.At(c);
    if (Check::Token(report, cue.Get("id"), at + "/id", AudioCues::Id)) Check::Unique(report, ids, cue.Get("id").AsString(), at + "/id");
    Check::Choice(report, cue.Get("role"), at + "/role", AudioCues::Roles);
    Alternatives(report, cue.Get("alternatives"), at + "/alternatives", visuals);
    if (cue.Has("directional") && Check::Boolean(report, cue.Get("directional"), at + "/directional")) {
      directional[c] = cue.Get("directional").AsBool();
    }
    if (cue.Has("windowMs")) Check::Integer(report, cue.Get("windowMs"), at + "/windowMs", 1, AudioCues::MaxWindowMs);
  }
  return directional;
}

// Event rows `[t, i, d]`: `t` never goes backwards, `i` an index below `references` (the cues or the visuals), `d` 0 to
// 8. For audio events (`directional` has one entry per cue) a directional cue has `d` 1 to 8 and any other cue 0; a
// visual event (`directional` empty) may convey any direction.
void Events(Problems& report, const Value& rows, const std::string& pointer, std::size_t cap, std::size_t references,
            const std::vector<bool>& directional) {
  if (!Check::Array(report, rows, pointer, 0, cap)) return;
  std::int64_t last = -1;
  for (std::size_t r = 0; r < rows.Size(); r++) {
    if (report.Full()) return;
    const std::string at = Problems::At(pointer, r);
    if (!Check::Row(report, rows.At(r), at, 3)) continue;
    const Value& row = rows.At(r);
    if (Check::Integer(report, row.At(0), at + "/0", 0, Check::MaxSafe)) {
      if (row.At(0).AsInt() < last) report.Add("time_order", at + "/0");
      last = row.At(0).AsInt();
    }
    const std::int64_t index = row.At(1).AsInt();
    if (index < 0 || index >= static_cast<std::int64_t>(references)) {
      report.Add("invalid_reference", at + "/1");
      continue;
    }
    if (!Check::Integer(report, row.At(2), at + "/2", 0, AudioCues::Sectors)) continue;
    if (!directional.empty() && (row.At(2).AsInt() > 0) != directional[static_cast<std::size_t>(index)]) {
      report.Add("invalid_value", at + "/2");
    }
  }
}

std::string RowsText(const Value& rows) {
  std::vector<std::string> lines;
  lines.reserve(rows.Size());
  for (std::size_t i = 0; i < rows.Size(); i++) lines.push_back(Text::Row(rows.At(i)));
  return Text::Block(lines);
}

}  // namespace

std::vector<Value> AudioCues::Validate(const Value& model) {
  Problems report;
  if (!model.IsObject()) {
    report.Add("wrong_type", "");
    return report.Items();
  }
  const Names needed = {"cues", "visuals", "audioEvents", "visualEvents"};
  Check::Header(report, model, Format);
  Check::Object(report, model, "", Top, needed);
  if (!Check::Present(model, needed)) return report.Items();
  if (model.Has("log")) Check::Labels(report, model.Get("log"), "/log", {"name", "engine", "build"});
  const std::unordered_set<std::string> visuals = Visuals(report, model.Get("visuals"));
  const std::vector<bool> directional = Cues(report, model.Get("cues"), visuals);
  if (!report.Ok()) return report.Items();
  Events(report, model.Get("audioEvents"), "/audioEvents", MaxAudio, directional.size(), directional);
  Events(report, model.Get("visualEvents"), "/visualEvents", MaxVisual, visuals.size(), std::vector<bool>());
  return report.Items();
}

std::string AudioCues::Write(const Value& model) {
  std::string out = std::string("{\n\"format\": \"") + Format + "\",\n\"formatVersion\": 1,\n";
  if (model.Has(Check::ExporterMember)) out += "\"x-exporter\": " + Text::Quote(model.Get(Check::ExporterMember).AsString()) + ",\n";
  const Value& log = model.Get("log");
  if (log.IsObject() && log.Size() > 0) out += "\"log\": " + Text::Compact(log, {"name", "engine", "build"}) + ",\n";
  std::vector<std::string> cues;
  const Value& list = model.Get("cues");
  for (std::size_t c = 0; c < list.Size(); c++) {
    Raw raw;
    raw["alternatives"] = Text::Strings(list.At(c).Get("alternatives"));
    cues.push_back(Text::Compact(list.At(c), Cue, raw));
  }
  out += "\"cues\": [\n" + Text::Block(cues) + "],\n";
  out += "\"visuals\": " + Text::Strings(model.Get("visuals")) + ",\n";
  out += "\"audioEvents\": [\n" + RowsText(model.Get("audioEvents")) + "],\n";
  out += "\"visualEvents\": [\n" + RowsText(model.Get("visualEvents")) + "]\n}\n";
  return out;
}

}  // namespace exporters
}  // namespace shipcheck
