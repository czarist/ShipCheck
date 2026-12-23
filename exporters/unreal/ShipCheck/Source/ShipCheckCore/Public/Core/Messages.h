#pragma once

#include <string>
#include <vector>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// The English text of every problem code of the core (DECISIONS.md #53: plugin texts stay English, and every
// message carries a stable `exporter.*` code with its parameters, so a later task can translate it). The same
// table, text for text, as the Godot 4.8 core's messages.gd (a test compares them).
class Messages {
 public:
  static std::vector<std::string> Codes();

  // The English sentence of one problem, its code in front: `exporter.file_exists: "a.json" already exists...`.
  static std::string Text(const Value& problem);

 private:
  // Replaces each `{name}` with the problem's member of that name; an unknown name is left as written.
  static std::string Fill(const std::string& text, const Value& problem);
};

}  // namespace exporters
}  // namespace shipcheck
