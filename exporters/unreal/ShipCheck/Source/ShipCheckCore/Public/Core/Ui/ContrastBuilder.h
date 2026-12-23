#pragma once

#include <optional>
#include <vector>

#include "Core/Text.h"
#include "Core/Ui/Classify.h"
#include "Core/Ui/Ledger.h"
#include "Core/Ui/Node.h"
#include "Core/Ui/Screen.h"

namespace shipcheck {
namespace exporters {

// One screen of the UI contrast export (docs/exporters.md 3.2, docs/ui-contrast.md 2.5 to 2.7) from the node records of
// a laid-out scene, in tree order. Nothing is guessed: a colour is the one the engine resolved (the colour of the
// node's state, the flat fill of the nearest backgrounds, both times the node's tint) or the one the developer
// declared on the node; what cannot be resolved is left out and counted.
class ContrastBuilder {
 public:
  inline static const Names MarkKeys = {"contrast", "fg", "bg", "weight", "id", "skip", "decor"};
  static constexpr int MaxProblems = 20;
  static constexpr int DefaultWeight = 400;

  // `backdrop` is the declared colour behind the root or nothing; `ledger` collects what was assumed, left out or unresolved.
  static ScreenResult Screen(const std::vector<Node>& nodes, const std::optional<Rgb>& backdrop, Ledger& ledger, const ClassTable& table);
  // The node asked to be skipped with its subtree (the mark `skip`).
  static bool Skip(const Node& node);
  // The tint of the node times its own tint.
  static Rgba Own(const Node& node);
};

}  // namespace exporters
}  // namespace shipcheck
