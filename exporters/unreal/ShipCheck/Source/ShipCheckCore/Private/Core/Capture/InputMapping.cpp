#include "Core/Capture/InputMapping.h"

#include <algorithm>

#include "Core/Capture/Session.h"

namespace shipcheck {
namespace exporters {

InputMap InputMapping::Parse(const Value& declared, const std::map<std::string, SourceSpec>& specs) {
  InputMap found;
  if (!declared.IsArray() || declared.Size() == 0) {
    found.problems.push_back(Problem("", "", "none_declared"));
    return found;
  }
  for (std::size_t d = 0; d < declared.Size(); d++) {
    const Value& device = declared.At(d);
    if (!device.IsObject() || !device.Get("controls").IsArray() || !device.Get("id").IsString()) {
      found.problems.push_back(Problem(device.IsObject() && device.Has("id") ? Text::Str(device.Get("id")) : "", "", "device_invalid"));
      continue;
    }
    const std::string id = device.Get("id").AsString();
    Value controls = Value::Array();
    const Value& raw = device.Get("controls");
    for (std::size_t c = 0; c < raw.Size(); c++) {
      const Value& control = raw.At(c);
      std::string reason = ControlReason(control);
      if (reason.empty()) reason = Source(found.sources, control, static_cast<int>(d), static_cast<int>(c), device.Get("kind"), specs);
      if (reason.empty()) reason = AppliedOf(found.applied, control, static_cast<int>(d), static_cast<int>(c));
      if (!reason.empty()) {
        found.problems.push_back(Problem(id, control.IsObject() && control.Has("name") ? Text::Str(control.Get("name")) : "", reason));
        continue;
      }
      found.names[id + "/" + control.Get("name").AsString()] = {static_cast<int>(d), static_cast<int>(c)};
      Value member = Value::Object();
      for (const char* key : {"name", "type", "stick"}) {
        if (control.Has(key)) member.Set(key, control.Get(key));
      }
      controls.Push(member);
    }
    Value kept = Value::Object();
    kept.Set("id", Value::String(id));
    if (device.Has("kind")) kept.Set("kind", device.Get("kind"));
    kept.Set("controls", controls);
    found.devices.push_back(kept);
  }
  found.ok = found.problems.empty();
  return found;
}

std::string InputMapping::ControlReason(const Value& control) {
  if (!control.IsObject()) return "control_invalid";
  for (const std::string& key : control.Keys()) {
    if (std::find(ControlKeys.begin(), ControlKeys.end(), key) == ControlKeys.end()) return "unknown_key";
  }
  if (!control.Get("name").IsString() || !control.Get("type").IsString()) return "control_invalid";
  if (control.Has("source") && !control.Get("source").IsObject()) return "source_invalid";
  return "";
}

// Checks `source` and records it under its key; "" when fine. Two controls never share a source.
std::string InputMapping::Source(std::map<std::string, SourceAt>& sources, const Value& control, int d, int c, const Value& kind,
                                 const std::map<std::string, SourceSpec>& specs) {
  if (!control.Has("source")) return "";
  const Value& source = control.Get("source");
  std::vector<std::string> named;
  for (const std::string& key : source.Keys()) {
    if (specs.count(key) != 0) {
      named.push_back(key);
    } else if (key != Pad) {
      return "source_invalid";
    }
  }
  if (named.size() != 1 || !source.Get(named[0]).IsInt() || source.Get(named[0]).AsInt() < 0) return "source_invalid";
  const std::string& which = named[0];
  const std::int64_t code = source.Get(which).AsInt();
  const SourceSpec& spec = specs.at(which);
  if (std::find(spec.types.begin(), spec.types.end(), control.Get("type").AsString()) == spec.types.end() || !kind.IsString() ||
      spec.kind != kind.AsString()) {
    return "source_type";
  }
  std::int64_t pad = -1;
  if (source.Has(Pad)) {
    if (!spec.padded || !source.Get(Pad).IsInt() || source.Get(Pad).AsInt() < 0 ||
        source.Get(Pad).AsInt() > MaxPad) {
      return "source_invalid";
    }
    pad = source.Get(Pad).AsInt();
  }
  const std::string key = KeyOf(which, code, pad);
  const std::string basis = KeyOf(which, code, -1);
  for (const auto& taken : sources) {
    // A source for any pad and one for a named pad would both take the same event.
    if (taken.first == key || (pad == -1 && taken.first.compare(0, basis.size() + 1, basis + "@") == 0) || (pad >= 0 && taken.first == basis)) {
      return "source_duplicate";
    }
  }
  sources[key] = SourceAt{d, c, static_cast<int>(pad)};
  return "";
}

std::string InputMapping::KeyOf(const std::string& which, std::int64_t code, std::int64_t pad) {
  return which + ":" + Text::Str(code) + (pad >= 0 ? "@" + Text::Str(pad) : "");
}

// Checks `applied` and records it; "" when fine. An axis reads two actions, a trigger or button one.
std::string InputMapping::AppliedOf(std::vector<AppliedSpec>& applied, const Value& control, int d, int c) {
  if (!control.Has("applied")) return "";
  const Value& spec = control.Get("applied");
  if (!spec.IsObject()) return "applied_invalid";
  AppliedSpec made;
  made.device = d;
  made.control = c;
  if (spec.Size() == 1 && spec.Has("call") && spec.Get("call").IsBool() && spec.Get("call").AsBool()) {
    made.call = true;
    applied.push_back(made);
    return "";
  }
  if (control.Get("type").AsString() == "axis") {
    if (spec.Size() != 2 || !spec.Get("negative").IsString() || !spec.Get("positive").IsString()) return "applied_invalid";
    made.negative = spec.Get("negative").AsString();
    made.positive = spec.Get("positive").AsString();
    applied.push_back(made);
    return "";
  }
  if (spec.Size() != 1 || !spec.Get("action").IsString()) return "applied_invalid";
  made.action = spec.Get("action").AsString();
  applied.push_back(made);
  return "";
}

Value InputMapping::Problem(const std::string& device, const std::string& control, const std::string& reason) {
  return Conf::Problem("exporter.input_mapping_invalid", {{"device", Value::String(Text::Left(device, 64))},
                                                          {"control", Value::String(Text::Left(control, 64))},
                                                          {"reason", Value::String(reason)}});
}

}  // namespace exporters
}  // namespace shipcheck
