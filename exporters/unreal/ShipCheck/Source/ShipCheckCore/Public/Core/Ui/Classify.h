#pragma once

#include <map>
#include <string>
#include <vector>

#include "Core/Text.h"
#include "Core/Ui/Node.h"

namespace shipcheck {
namespace exporters {

// The class tables of an engine (docs/exporters.md 3.2, 3.3, EX-7). The mechanism is the core's; the table keyed by the
// engine's own class names is data that the seam fills (the developer edits it). The first class of a node's chain
// (the most specific) that is listed decides: `structure` is a node with nothing to judge, `unmarked` a class the table
// will not decide. A class that is not listed and has no listed parent is `unmarked`; the plain base class (`plain`)
// is `structure`.
struct ClassTable {
  std::map<std::string, std::string> contrast;
  std::map<std::string, std::string> layout;
  // A node whose most specific class is this one is `structure` (a plain base class that draws nothing). "" for none.
  std::string plain;
  // The class of a node that scrolls its children (`scrolls` defaults to true for it). "" for none.
  std::string scroll;
};

// The verdict on one node.
struct Verdict {
  static constexpr const char* Export = "export";
  static constexpr const char* Structure = "structure";
  static constexpr const char* Unmarked = "unmarked";

  std::string state = Unmarked;
  std::string kind;
  bool interactive = false;
  bool assumed = false;
};

// Marks and the class table of the UI exports. `kind` and `interactive` are the developer's to state; a mark on the node
// wins, else the table gives a value that the run says it assumed, and a node that neither covers is left out and
// counted, never written as `exempt`.
class Classify {
 public:
  static constexpr const char* Id = "^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$";
  static constexpr int IdMax = 64;
  inline static const Names ContrastKinds = {"text", "component", "exempt"};
  inline static const Names LayoutKinds = {"button", "text", "image", "container", "decor"};

  // What the table says of a class chain: a kind, `structure` or `unmarked`.
  static std::string Lookup(const std::map<std::string, std::string>& table, const std::vector<std::string>& classes, const std::string& plain);
  // The first of `keys` whose mark is wrong (a wrong type, a kind of the other list, a colour that is not one, a `bg` with
  // alpha, a weight outside 1 to 1000, `interactive` true on a decor), "" when all are right.
  static std::string BadMark(const Node& record, const Names& keys);
  // The id of an exported element: the mark `id`, else the node path. Returns the id, or "" with the problem; an id that
  // does not fit the grammar of the formats is refused, never shortened or rewritten. `problem` is null when it fits.
  static std::string ElementId(const Node& record, Value& problem);
  // UI contrast: export (with its kind), structure or unmarked.
  static Verdict Contrast(const Node& record, const ClassTable& table);
  // Layout stress: export (kind, interactive, assumed), structure or unmarked. A container that clips is exported even when
  // the table calls it structure, so a clip is never lost.
  static Verdict Layout(const Node& record, const ClassTable& table);
};

}  // namespace exporters
}  // namespace shipcheck
