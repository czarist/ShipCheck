#pragma once

#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"
#include "Core/Sink.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// The seven formats an exporter writes (docs/exporters.md 1), each `formatVersion` 1: the id the plugin uses, the
// validator and writer, and the file name each gets. Six are series of files named `<stem>-<nnn><suffix>`; the
// manifest has one fixed name inside the build folder.
class FormatTable {
 public:
  inline static const Names Ids = {"manifest",    "input_sequence", "performance_budget", "audio_cues",
                                   "ui_contrast", "layout_stress",  "session_stability"};

  static bool Known(std::string_view id);

  // The problems of `model` in the format `id` (the id must be known).
  static std::vector<Value> Validate(std::string_view id, const Value& model);

  // The canonical bytes of a valid model in the format `id` (the id must be known).
  static std::string Write(std::string_view id, const Value& model);

  // The file name suffix of a series format; "" for the manifest, which has a fixed name, and for an unknown id.
  static std::string Suffix(std::string_view id);
};

// The outcome of Exporter::Encode.
struct Encoded {
  bool ok = false;
  std::string bytes;
  std::vector<Value> problems;
};

// The engine-free entry of the core (docs/exporters.md 4.1): model, validator, canonical writer, file sink. A model
// that fails is never written; nothing is written whole that breaks a limit.
class Exporter {
 public:
  // The one top-level `x-exporter` label an exporter may write (docs/exporters.md 3): `shipcheck-unreal <VERSION>`.
  static std::string Signature();

  // The bytes of `model` in the format `id`, or the problems that stop it.
  static Encoded Encode(std::string_view id, const Value& model);

  // Encodes `model` and writes it into `folder` (absolute): the manifest as `shipcheck.manifest.json`, every other
  // format as the next free `<stem>-<nnn><suffix>`.
  static Result Write(std::string_view id, const Value& model, std::string_view folder, std::string_view stem = "");
};

}  // namespace exporters
}  // namespace shipcheck
