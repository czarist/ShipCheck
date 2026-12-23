#pragma once

#include <string>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// UI contrast export, `docs/ui-contrast.md` section 2: validator and canonical writer.
// Model: `export` {`name`, `engine`, `build`} (optional), `screens` [{`id`, `elements` [{`id`, `kind`, `fg`, `bg`,
// `sizePx`, `weight`}]}]. Colours are `#rrggbb` or `#rrggbbaa`; the writer writes them in lower case (one spelling;
// the format reads both cases as the same colour, 2.7).
class UiContrast {
 public:
  static constexpr const char* Format = "shipcheck.ui-contrast";
  static constexpr const char* Suffix = ".ui-contrast.json";
  static constexpr const char* Id = "^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$";
  static constexpr const char* Colour = "^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$";
  inline static const Names Kinds = {"text", "component", "exempt"};
  static constexpr int MaxScreens = 100;
  static constexpr int MaxElements = 5000;
  static constexpr int MaxExports = 4;
  inline static const Names Top = {"format", "formatVersion", "x-exporter", "export", "screens"};
  inline static const Names Element = {"id", "kind", "fg", "bg", "sizePx", "weight"};

  static std::vector<Value> Validate(const Value& model);

  // The canonical text of a valid model: the layout of docs/ui-contrast.md 8.2.
  static std::string Write(const Value& model);
};

}  // namespace exporters
}  // namespace shipcheck
