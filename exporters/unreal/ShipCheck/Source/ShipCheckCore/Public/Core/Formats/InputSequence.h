#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// Input sequence recording, `docs/input-sequence.md` section 3: validator and canonical writer.
// Model (plain data, the format's members): `recording` {`name`, `profile`} (optional), `devices`
// [{`id`, `kind`, `controls` [{`name`, `type`, `stick`}]}], `events` and the optional `applied`: rows
// [t, d, c, v] where `v` is an integer count of millionths (the writer turns it into the decimal of 3.1).
class InputSequence {
 public:
  static constexpr const char* Format = "shipcheck.input-sequence";
  static constexpr const char* Suffix = ".input-sequence.json";
  static constexpr const char* Id = "^[a-z][a-z0-9_]{0,31}$";
  inline static const Names Kinds = {"gamepad", "keyboard", "mouse"};
  inline static const Names Types = {"axis", "trigger", "button"};
  static constexpr int MaxDevices = 8;
  static constexpr int MaxControls = 64;
  static constexpr int MaxRows = 500000;
  static constexpr std::int64_t One = 1000000;
  inline static const Names Top = {"format", "formatVersion", "x-exporter", "recording", "devices", "events", "applied"};

  static std::vector<Value> Validate(const Value& model);

  // The canonical text of a valid model: the layout of docs/input-sequence.md 8.2.
  static std::string Write(const Value& model);
};

}  // namespace exporters
}  // namespace shipcheck
