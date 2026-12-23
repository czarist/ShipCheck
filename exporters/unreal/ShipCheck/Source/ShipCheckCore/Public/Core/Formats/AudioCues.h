#pragma once

#include <string>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// Audio cue log, `docs/audio-cues.md` sections 2 and 3: validator and canonical writer.
// Model: `log` {`name`, `engine`, `build`} (optional), `cues` [{`id`, `role`, `alternatives`, `directional`,
// `windowMs`}], `visuals` [ids], `audioEvents` [[t, c, d]], `visualEvents` [[t, v, d]].
class AudioCues {
 public:
  static constexpr const char* Format = "shipcheck.audio-cues";
  static constexpr const char* Suffix = ".audio-cues.json";
  static constexpr const char* Id = "^[a-z][a-z0-9_]{0,39}$";
  inline static const Names Roles = {"gameplay", "flavor"};
  static constexpr int MaxCues = 64;
  static constexpr int MaxVisuals = 64;
  static constexpr int MaxAlternatives = 16;
  static constexpr int MaxAudio = 100000;
  static constexpr int MaxVisual = 150000;
  static constexpr int MaxWindowMs = 10000;
  static constexpr int Sectors = 8;
  inline static const Names Top = {"format", "formatVersion", "x-exporter", "log", "cues", "visuals", "audioEvents", "visualEvents"};
  inline static const Names Cue = {"id", "role", "alternatives", "directional", "windowMs"};

  static std::vector<Value> Validate(const Value& model);

  // The canonical text of a valid model: the layout of docs/audio-cues.md 8.2.
  static std::string Write(const Value& model);
};

}  // namespace exporters
}  // namespace shipcheck
