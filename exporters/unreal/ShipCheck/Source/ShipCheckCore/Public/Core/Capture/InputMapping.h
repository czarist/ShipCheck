#pragma once

#include <cstdint>
#include <map>
#include <string>
#include <utility>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// What one kind of raw source (an engine's axis, button, key or mouse button) may feed: the control types, the device
// kind it belongs to, and whether it may name one device of several (`joy_device`).
struct SourceSpec {
  std::vector<std::string> types;
  std::string kind;
  bool padded = false;
};

// The position of a control and the raw device it reads from; -1 reads any device.
struct SourceAt {
  int device = 0;
  int control = 0;
  int pad = -1;
};

// What the game used for a control: an action, two actions for an axis, or a call.
struct AppliedSpec {
  int device = 0;
  int control = 0;
  std::string action;
  std::string negative;
  std::string positive;
  bool call = false;
};

// A declaration read.
struct InputMap {
  bool ok = false;
  std::vector<Value> problems;
  // The format's devices, no engine members.
  std::vector<Value> devices;
  std::map<std::string, SourceAt> sources;
  std::vector<AppliedSpec> applied;
  // "device/control" to its position {device, control}.
  std::map<std::string, std::pair<int, int>> names;
};

// The developer's mapping of the engine's input to the devices and controls of an input sequence recording
// (docs/exporters.md 3.5, docs/input-sequence.md 3.4). The format has no default for any of it, so the exporter takes it
// from the developer and never uses a vendor string as an id. A declaration is an array of devices in the format's own
// shape (`id`, `kind`, `controls` with `name`, `type`, optional `stick`), and each control may add two members that are
// not part of the format: `source` (an object with exactly one key of the engine's source table, whose value is a
// non-negative integer, and for a padded source an optional `joy_device`) and `applied` (`{"action": name}`,
// `{"negative": name, "positive": name}`, or `{"call": true}`). The table of sources is the seam's: the core checks the
// shape and the duplicates.
class InputMapping {
 public:
  inline static const Names ControlKeys = {"name", "type", "stick", "source", "applied"};
  static constexpr const char* Pad = "joy_device";
  static constexpr std::int64_t MaxPad = 2147483647;  // the engine takes a 32-bit device number

  static InputMap Parse(const Value& declared, const std::map<std::string, SourceSpec>& specs);
  // The lookup key of a source: `joy_axis:0`, `physical_key:32`. A pad-specific source has `@<pad>` after it.
  static std::string KeyOf(const std::string& which, std::int64_t code, std::int64_t pad);

 private:
  static std::string ControlReason(const Value& value);
  static std::string Source(std::map<std::string, SourceAt>& sources, const Value& control, int d, int c, const Value& kind,
                            const std::map<std::string, SourceSpec>& specs);
  static std::string AppliedOf(std::vector<AppliedSpec>& applied, const Value& control, int d, int c);
  static Value Problem(const std::string& device, const std::string& control, const std::string& reason);
};

}  // namespace exporters
}  // namespace shipcheck
