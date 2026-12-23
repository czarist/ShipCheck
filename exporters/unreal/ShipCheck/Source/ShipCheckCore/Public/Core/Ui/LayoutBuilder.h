#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "Core/Text.h"
#include "Core/Ui/Classify.h"
#include "Core/Ui/Ledger.h"
#include "Core/Ui/Node.h"
#include "Core/Ui/Screen.h"

namespace shipcheck {
namespace exporters {

// One layout of the layout stress export (docs/exporters.md 3.3, docs/layout-stress.md 2.5, 2.6): the elements of a
// scene laid out at one resolution, from the node records in tree order. The boxes are the engine's, in viewport
// pixels, already rounded outward by the seam; `parent` is the nearest exported ancestor; `clip` is the node's own box
// when it clips its children; `textOverflow` is the engine's own report (see `Overflows`), written true or false for a
// text the engine reported on and left out for one it did not.
class LayoutBuilder {
 public:
  inline static const Names MarkKeys = {"layout", "interactive", "scrolls", "id", "skip", "decor"};
  static constexpr std::int64_t Coord = 1000000;
  static constexpr int MaxProblems = 20;

  static ScreenResult Screen(const std::vector<Node>& nodes, Ledger& ledger, const ClassTable& table);
  // The engine's report that a text did not fit its box: it cut lines, or it trims or clips a single line that its own
  // font measures wider than the box. The measure is the engine's, never ours.
  static bool Overflows(const Overflow& overflow);
  // The records whose box changed between two walks of the same scene, one frame apart: their paths, and the paths of the
  // nodes that exist in only one walk.
  static std::vector<std::string> Unstable(const std::vector<Node>& first, const std::vector<Node>& second);
};

}  // namespace exporters
}  // namespace shipcheck
