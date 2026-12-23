#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

#include "Core/Model.h"
#include "Core/Ui/Background.h"
#include "Core/Ui/Colour.h"

namespace shipcheck {
namespace exporters {

// The text a node shows: the colour of its current state, the size as the player sees it, the weight.
struct TextInfo {
  Rgba fg = {0, 0, 0, 255};
  int size = 0;
  int weight = 400;
};

// The engine's own report on a label whose text may not fit (layout stress).
struct Overflow {
  int lines = 0;
  int visible = 0;
  bool trims = false;
  bool wraps = false;
  std::int64_t textW = 0;
  std::int64_t boxW = 0;
};

// A node record: the plain data a seam takes from a laid-out widget, in tree order (a parent always comes before its
// children). This is the scene description of the UI core: nothing in it is an engine type, so the exporters and
// their tests run without an engine (docs/exporters.md 13.4).
struct Node {
  std::string path;
  // The native class first, then its ancestors.
  std::vector<std::string> classes;
  // Index of the nearest ancestor that is a widget, -1 for none.
  int parent = -1;
  bool visible = true;
  // [x, y, w, h] in viewport pixels, rounded outward by the seam.
  std::array<int, 4> box = {0, 0, 0, 0};
  bool clips = false;
  // The product of the tints of the node and its ancestors, and the node's own tint, [r, g, b, a].
  Rgba tint = {255, 255, 255, 255};
  Rgba selfTint = {255, 255, 255, 255};
  // The raw values of the node's marks (the developer's own table, an object).
  Value marks = Value::Object();
  bool disabled = false;
  Layer layer;
  std::optional<TextInfo> text;
  // The draw order the engine gives (layout stress).
  int z = 0;
  std::optional<Overflow> overflow;
};

}  // namespace exporters
}  // namespace shipcheck
