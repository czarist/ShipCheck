#pragma once

#include <functional>
#include <string>
#include <vector>

#include "Core/Model.h"
#include "Core/Ui/Node.h"

namespace shipcheck {
namespace exporters {
namespace seam {

// What reads one screen (docs/exporters.md 13.6): the widget Blueprint class at `scene` laid out at `width` x `height`,
// its widgets as node records in tree order. `frames` more layout passes are run first and `next` is the layout after them
// (layout stress only; empty when `frames` is 0). The Unreal implementation is FShipCheckWidgetReader; the tests use a fake.
class ScreenReader {
 public:
  virtual ~ScreenReader() = default;
  // False, with the problem added, when the screen cannot be read. Nothing is saved and no asset is modified.
  virtual bool Read(const std::string& scene, int width, int height, int frames, std::vector<Node>& nodes, std::vector<Node>& next, std::vector<Value>& problems) = 0;
};

struct UiArgs {
  std::string settingsJson;
  // The folder every file goes below: absolute and existing or creatable (Unreal: the project's Saved folder).
  std::string base;
  // The folder below `base`, empty for the default `ShipCheck-out`.
  std::string out;
  std::string engine;
  // `ui_contrast` and `layout_stress`; empty: contrast, and layout stress when the settings name resolutions.
  std::vector<std::string> formats;
  bool strict = false;
};

// The UI contrast and layout stress exports: reads the screens the developer lists, builds the models with the core and writes
// the files below a folder of the project. Nothing is read from pixels. The command and the tests run the same code.
class UiRun {
 public:
  using Log = std::function<void(const std::string&)>;
  static constexpr const char* DefaultFolder = "ShipCheck-out";
  static constexpr int DefaultFrames = 2;

  // 0 every file written, 1 refused (nothing of that format is written, the reason is in the log).
  static int Run(const UiArgs& args, ScreenReader& reader, const Log& log);

  // The `formats=` text of the console command: a comma-separated list of `ui_contrast` and `layout_stress`, empty for the default.
  // False, with `exporter.config_invalid` for `formats` said on the log and nothing to export, for any other value.
  static bool ParseFormats(const std::string& text, std::vector<std::string>& formats, const Log& log);
};

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
