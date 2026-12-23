#pragma once

#include <optional>
#include <string>
#include <vector>

#include "Core/Ui/Colour.h"

namespace shipcheck {
namespace exporters {

// What a node draws behind its content: nothing, one flat colour, or something unknown (image, gradient, script).
struct Layer {
  static constexpr const char* None = "none";
  static constexpr const char* Flat = "flat";
  static constexpr const char* Unknown = "unknown";

  std::string state = None;
  // [r, g, b, a], the node's tint already applied where the caller says so.
  Rgba rgba = {0, 0, 0, 0};
};

// The outcome of resolving the colour behind an element.
struct Behind {
  bool ok = false;
  Rgb rgb = {0, 0, 0};
  std::string reason;
};

// The colour behind an element (docs/ui-contrast.md 2.7, docs/exporters.md 3.2). The format needs one opaque colour
// immediately behind the element, and an engine knows it only when what lies behind is flat. The layers are the
// backgrounds of the node and of its ancestors, nearest first. Translucent flat layers are flattened over the first
// opaque one (or over the declared backdrop) with the format's own compositing; a layer that is not flat before an
// opaque one is reached makes the colour unknown. Never an average, never a guess.
class Background {
 public:
  // `backdrop` is the declared colour behind the root, or nothing when none is declared.
  static Behind Resolve(const std::vector<Layer>& layers, const std::optional<Rgb>& backdrop);
};

}  // namespace exporters
}  // namespace shipcheck
