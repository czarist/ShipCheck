#pragma once

#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {
namespace seam {

// The settings text (JSON) into the plain configs the core takes (docs/exporters.md 4.2). Nothing here knows the engine. A text
// that is not a JSON object, or has a member the core does not know, is refused with `exporter.config_invalid` and the name of
// the setting; nothing is corrected.
class SeamConfig {
 public:
  static constexpr const char* ManifestKeys[] = {"build", "rules", "list", "ignore", "unexpected_report", "references"};

  // The JSON object in `text` (blank means `{}`), or false with the problem added under the setting `key`.
  static bool Read(const std::string& text, const std::string& key, Value& config, std::vector<Value>& problems);

  // The members of `over` laid over those of `basis` (shallow): a start option beats the settings.
  static Value Merge(const Value& basis, const Value& over);

  // The config of Builder for the build folder `root`: the settings' members plus the labels the project gives (`name`,
  // `version`, `platform`, each used only when the settings do not set it and it is not empty). False, with the problem added,
  // when a member is not one of the manifest settings.
  static bool Manifest(const Value& settings, const std::string& root, const std::string& name, const std::string& version, const std::string& platform,
                       Value& config, std::vector<Value>& problems);

  // The config of UiExport from the settings: the members as given, `engine` filled with the engine label when the settings do
  // not name one. `themes` is refused: a widget has no theme object to lay it out with, so each look is its own run with its own
  // `stem` (docs/exporters.md 13.6). False, with the problem added, on a refused member.
  static bool Ui(const Value& settings, const std::string& engine, Value& config, std::vector<Value>& problems);
};

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
