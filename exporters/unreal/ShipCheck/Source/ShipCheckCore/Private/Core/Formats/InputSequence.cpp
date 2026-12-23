#include "Core/Formats/InputSequence.h"

#include <algorithm>
#include <map>
#include <unordered_set>

#include "Core/Check.h"

namespace shipcheck {
namespace exporters {

namespace {

// The type of each control of each device ("" for a control that is not valid).
using DeviceTypes = std::vector<std::vector<std::string>>;

Names TypesOf(std::string_view kind) {
  if (kind == "gamepad") return InputSequence::Types;
  if (kind == "keyboard") return {"button"};
  return {"axis", "button"};
}

// The pointers of the controls that use each stick label, labels in the order they first appear.
using Sticks = std::vector<std::pair<std::string, std::vector<std::string>>>;

// A `stick` label, only on an axis; a label shared by exactly two controls (a third is refused at the third).
void Stick(Problems& report, const Value& control, const std::string& at, Sticks& sticks) {
  if (!Check::Token(report, control.Get("stick"), at + "/stick", InputSequence::Id)) return;
  if (control.Get("type").AsString() != "axis") {
    report.Add("invalid_value", at + "/stick");
    return;
  }
  const std::string& label = control.Get("stick").AsString();
  auto found = std::find_if(sticks.begin(), sticks.end(), [&](const auto& entry) { return entry.first == label; });
  if (found == sticks.end()) {
    sticks.emplace_back(label, std::vector<std::string>());
    found = sticks.end() - 1;
  }
  found->second.push_back(at + "/stick");
  if (found->second.size() == 3) report.Add("invalid_value", at + "/stick");
}

std::vector<std::string> Controls(Problems& report, const Value& controls, const std::string& pointer, std::string_view kind) {
  std::vector<std::string> types;
  if (!Check::Array(report, controls, pointer, 1, InputSequence::MaxControls)) return types;
  std::unordered_set<std::string> names;
  Sticks sticks;
  for (std::size_t c = 0; c < controls.Size(); c++) {
    const std::string at = Problems::At(pointer, c);
    types.push_back("");
    if (!Check::Object(report, controls.At(c), at, {"name", "type", "stick"}, {"name", "type"})) continue;
    const Value& control = controls.At(c);
    if (Check::Token(report, control.Get("name"), at + "/name", InputSequence::Id)) {
      Check::Unique(report, names, control.Get("name").AsString(), at + "/name");
    }
    if (Check::Choice(report, control.Get("type"), at + "/type", InputSequence::Types)) {
      const Names allowed = TypesOf(kind);
      if (!kind.empty() && std::find(allowed.begin(), allowed.end(), control.Get("type").AsString()) == allowed.end()) {
        report.Add("invalid_value", at + "/type");
      }
      types[c] = control.Get("type").AsString();
    }
    if (control.Has("stick")) Stick(report, control, at, sticks);
  }
  for (const auto& stick : sticks) {
    if (stick.second.size() == 1) report.Add("invalid_value", stick.second[0]);
  }
  return types;
}

DeviceTypes Devices(Problems& report, const Value& devices) {
  DeviceTypes types;
  if (!Check::Array(report, devices, "/devices", 1, InputSequence::MaxDevices)) return types;
  std::unordered_set<std::string> ids;
  for (std::size_t d = 0; d < devices.Size(); d++) {
    const std::string pointer = Problems::At("/devices", d);
    types.emplace_back();
    if (!Check::Object(report, devices.At(d), pointer, {"id", "kind", "controls"}, {"id", "kind", "controls"})) continue;
    const Value& device = devices.At(d);
    if (Check::Token(report, device.Get("id"), pointer + "/id", InputSequence::Id)) {
      Check::Unique(report, ids, device.Get("id").AsString(), pointer + "/id");
    }
    const bool kindOk = Check::Choice(report, device.Get("kind"), pointer + "/kind", InputSequence::Kinds);
    types[d] = Controls(report, device.Get("controls"), pointer + "/controls", kindOk ? device.Get("kind").AsString() : "");
  }
  return types;
}

// `v` in millionths: an axis -1 to 1, a trigger 0 to 1, a button exactly 0 or 1.
void ValueCheck(Problems& report, std::int64_t value, const std::string& pointer, std::string_view type) {
  const std::int64_t low = type == "axis" ? -InputSequence::One : 0;
  if (value < low || value > InputSequence::One) report.Add("invalid_value", pointer);
  else if (type == "button" && value != 0 && value != InputSequence::One) report.Add("invalid_value", pointer);
}

// The rows of one array, checked against the devices; returns the row total so far.
std::int64_t Rows(Problems& report, const Value& rows, const std::string& pointer, const DeviceTypes& types, std::int64_t total) {
  if (!rows.IsArray()) {
    report.Add("wrong_type", pointer);
    return total;
  }
  const std::int64_t count = static_cast<std::int64_t>(rows.Size());
  if (total + count > InputSequence::MaxRows) {
    report.Add("too_many_items", pointer);
    return total + count;
  }
  std::int64_t last = -1;
  for (std::size_t r = 0; r < rows.Size(); r++) {
    if (report.Full()) break;
    const std::string at = Problems::At(pointer, r);
    if (!Check::Row(report, rows.At(r), at, 4)) continue;
    const Value& row = rows.At(r);
    if (Check::Integer(report, row.At(0), at + "/0", 0, Check::MaxSafe)) {
      if (row.At(0).AsInt() < last) report.Add("time_order", at + "/0");
      last = row.At(0).AsInt();
    }
    const std::int64_t device = row.At(1).AsInt();
    if (device < 0 || device >= static_cast<std::int64_t>(types.size())) {
      report.Add("invalid_reference", at + "/1");
      continue;
    }
    const std::vector<std::string>& controls = types[static_cast<std::size_t>(device)];
    const std::int64_t control = row.At(2).AsInt();
    if (control < 0 || control >= static_cast<std::int64_t>(controls.size())) {
      report.Add("invalid_reference", at + "/2");
      continue;
    }
    ValueCheck(report, row.At(3).AsInt(), at + "/3", controls[static_cast<std::size_t>(control)]);
  }
  return total + count;
}

std::string RowsText(const Value& rows) {
  std::vector<std::string> lines;
  lines.reserve(rows.Size());
  for (std::size_t i = 0; i < rows.Size(); i++) {
    const Value& row = rows.At(i);
    lines.push_back("[" + Text::Str(row.At(0)) + "," + Text::Str(row.At(1)) + "," + Text::Str(row.At(2)) + "," +
                    Text::Millionths(row.At(3).AsInt()) + "]");
  }
  return Text::Block(lines);
}

}  // namespace

std::vector<Value> InputSequence::Validate(const Value& model) {
  Problems report;
  if (!model.IsObject()) {
    report.Add("wrong_type", "");
    return report.Items();
  }
  Check::Header(report, model, Format);
  Check::Object(report, model, "", Top, {"devices", "events"});
  if (!Check::Present(model, {"devices", "events"})) return report.Items();
  if (model.Has("recording")) Check::Labels(report, model.Get("recording"), "/recording", {"name", "profile"});
  const DeviceTypes types = Devices(report, model.Get("devices"));
  if (!report.Ok()) return report.Items();
  std::int64_t total = 0;
  for (const char* name : {"events", "applied"}) {
    if (model.Has(name)) total = Rows(report, model.Get(name), std::string("/") + name, types, total);
  }
  return report.Items();
}

std::string InputSequence::Write(const Value& model) {
  std::string out = std::string("{\n\"format\": \"") + Format + "\",\n\"formatVersion\": 1,\n";
  if (model.Has(Check::ExporterMember)) out += "\"x-exporter\": " + Text::Quote(model.Get(Check::ExporterMember).AsString()) + ",\n";
  const Value& recording = model.Get("recording");
  if (recording.IsObject() && recording.Size() > 0) out += "\"recording\": " + Text::Spaced(recording, {"name", "profile"}) + ",\n";
  std::vector<std::string> devices;
  const Value& list = model.Get("devices");
  for (std::size_t d = 0; d < list.Size(); d++) {
    const Value& device = list.At(d);
    std::vector<std::string> controls;
    const Value& all = device.Get("controls");
    for (std::size_t c = 0; c < all.Size(); c++) controls.push_back(Text::Spaced(all.At(c), {"name", "type", "stick"}));
    devices.push_back("{ \"id\": " + Text::Quote(device.Get("id").AsString()) + ", \"kind\": " + Text::Quote(device.Get("kind").AsString()) +
                      ", \"controls\": [\n" + Text::Join(controls, ",\n") + " ] }");
  }
  out += "\"devices\": [ " + Text::Join(devices, ",\n") + " ],\n";
  out += "\"events\": [\n" + RowsText(model.Get("events"));
  if (model.Has("applied")) out += "],\n\"applied\": [\n" + RowsText(model.Get("applied"));
  out += "]\n}\n";
  return out;
}

}  // namespace exporters
}  // namespace shipcheck
