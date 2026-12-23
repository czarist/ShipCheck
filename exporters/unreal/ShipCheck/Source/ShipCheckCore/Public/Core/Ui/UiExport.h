#pragma once

#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"
#include "Core/Ui/Classify.h"
#include "Core/Ui/Node.h"

namespace shipcheck {
namespace exporters {

// What the engine seam decides for the UI exporters: the class tables (data) and the grammar of its scene and theme
// references. The grammars are in the subset of Check::Matches (a negated class is allowed); the default accepts any
// relative-looking text without a backslash or a colon, up to 240 bytes.
struct UiOptions {
  ClassTable classes;
  std::string scene = "^[^\\\\:]{1,240}$";
  std::string theme = "^[^\\\\:]{1,240}$";
};

// A node set the seam read for UI contrast: one theme, one screen.
struct ContrastShot {
  std::string theme = "default";
  std::string screen;
  std::vector<Node> nodes;
};

// A node set the seam read for layout stress: one screen at one resolution; `next` is the same scene one frame later (or empty).
struct LayoutShot {
  std::string screen;
  int width = 0;
  int height = 0;
  std::vector<Node> nodes;
  std::vector<Node> next;
};

// One file built: the format id, the stem and the model.
struct UiFile {
  std::string id;
  std::string stem;
  Value model = Value::Object();
};

// The outcome of a UI build or write.
struct UiResult {
  bool ok = false;
  std::vector<UiFile> files;
  std::vector<Value> problems;
  std::vector<Value> notes;
  Value summary = Value::Object();
  std::vector<std::string> paths;
};

// The UI exporters over the node records (docs/exporters.md 3.2, 3.3): the config check, the build of the models of the
// UI contrast and layout stress exports (one file per theme, up to four files, split by the format's caps), the `strict`
// rule, and the write through the validator, writer and sink. Plain data in, plain data out.
//
// Config (an object; every member optional unless said):
//   screens      [{id, scene, backdrop}]  the screen states to export (required)
//   themes       [{id, name, theme}]      contrast only: one file per theme (default one, `default`)
//   reference    [width, height]          contrast only: the resolution the scene is laid out at (the seam's)
//   resolutions  [{width, height, safe_area}]  layout only (required): the matrix, one layout per screen and entry
//   safe_area    {left, top, right, bottom}    layout only: insets in pixels for every entry that has none of its own
//   frames       1 to 60: the frames the seam waits for the layout to settle
//   backdrop     "#rrggbb": the colour behind every screen that declares none
//   strict       bool: any omission or unstable layout refuses the whole export
//   stem         file name stem (default `ui`); name, engine, build: labels; signature: the `x-exporter` label
class UiExport {
 public:
  static constexpr const char* ContrastId = "ui_contrast";
  static constexpr const char* LayoutId = "layout_stress";
  inline static const Names Keys = {"screens", "themes", "reference", "resolutions", "safe_area", "frames", "backdrop", "strict", "stem", "name", "engine", "build", "signature"};
  static constexpr const char* Name = "^[A-Za-z0-9_-]{1,24}$";
  static constexpr int MaxViewport = 32768;
  inline static const Names Insets = {"left", "top", "right", "bottom"};
  // What `strict` refuses: the codes that name an omission or a half-finished layout.
  inline static const Names Strict = {"exporter.element_unmarked", "exporter.background_unknown", "exporter.element_unresolved", "exporter.layout_unstable"};

  // The first key of the config that is wrong for the export `kind` (ContrastId or LayoutId), "" when right.
  static std::string Check(const Value& config, std::string_view kind, const UiOptions& options);
  // The models of the UI contrast export, one file per theme (more when a theme passes a cap of the format).
  static UiResult Contrast(const Value& config, const std::vector<ContrastShot>& shots, const UiOptions& options);
  // The models of the layout stress export: one layout per screen and resolution, in files of at most 120 layouts and 10000 elements.
  static UiResult Layout(const Value& config, const std::vector<LayoutShot>& shots, const UiOptions& options);
  // Writes every file of a built result into `folder` (absolute, existing). All are validated and encoded first, so a model
  // that fails writes nothing; a file that exists is never overwritten (the next counter is taken).
  static UiResult Write(const UiResult& built, std::string_view folder);
};

}  // namespace exporters
}  // namespace shipcheck
