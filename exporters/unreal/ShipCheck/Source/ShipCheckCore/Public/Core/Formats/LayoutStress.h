#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// Layout stress export, `docs/layout-stress.md` section 2: validator and canonical writer.
// Model: `export` {`name`, `engine`, `build`} (optional), `layouts` [{`screen`, `viewport` {`width`, `height`},
// `safeArea` {`x`, `y`, `w`, `h`} (optional), `elements` [{`id`, `kind`, `interactive`, `x`, `y`, `w`, `h`, and the
// optional `z`, `parent`, `clip` {`x`, `y`, `w`, `h`}, `scrolls`, `textOverflow`}]}].
// An optional member that the model holds is written, `false` included (8.2 writes `"textOverflow": false`).
class LayoutStress {
 public:
  static constexpr const char* Format = "shipcheck.layout-stress";
  static constexpr const char* Suffix = ".layout-stress.json";
  static constexpr const char* Id = "^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$";
  inline static const Names Kinds = {"button", "text", "image", "container", "decor"};
  static constexpr int MaxLayouts = 120;
  static constexpr int MaxElements = 1000;
  static constexpr int MaxElementsExport = 10000;
  static constexpr int MaxInteractive = 256;
  static constexpr int MaxAncestors = 16;
  static constexpr int MaxViewport = 32768;
  static constexpr int MaxExports = 4;
  static constexpr std::int64_t Coord = 1000000;
  inline static const Names Top = {"format", "formatVersion", "x-exporter", "export", "layouts"};
  inline static const Names Layout = {"screen", "viewport", "safeArea", "elements"};
  inline static const Names Element = {"id", "kind", "interactive", "x", "y", "w", "h", "z", "parent", "clip", "scrolls", "textOverflow"};
  inline static const Names Rect = {"x", "y", "w", "h"};

  static std::vector<Value> Validate(const Value& model);

  // The canonical text of a valid model: the layout of docs/layout-stress.md 8.2.
  static std::string Write(const Value& model);
};

}  // namespace exporters
}  // namespace shipcheck
