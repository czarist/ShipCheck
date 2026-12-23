#include "Core/Ui/LayoutBuilder.h"

#include <algorithm>
#include <cstdlib>
#include <map>

#include "Core/Capture/Session.h"
#include "Core/Ui/ContrastBuilder.h"

namespace shipcheck {
namespace exporters {

namespace {

const std::string& First(const Node& node) {
  static const std::string none;
  return node.classes.empty() ? none : node.classes[0];
}

bool InRange(const std::array<int, 4>& box, int z) {
  const std::int64_t limit = LayoutBuilder::Coord;
  return std::llabs(static_cast<long long>(box[0])) <= limit && std::llabs(static_cast<long long>(box[1])) <= limit && box[2] <= limit && box[3] <= limit &&
         std::llabs(static_cast<long long>(z)) <= limit;
}

// The id of the nearest exported ancestor, "" when there is none.
std::string ParentId(const std::vector<Node>& nodes, std::size_t i, const std::map<std::size_t, std::string>& exported) {
  int at = nodes[i].parent;
  while (at >= 0 && exported.count(static_cast<std::size_t>(at)) == 0) {
    const int next = nodes[static_cast<std::size_t>(at)].parent;
    at = next < at ? next : -1;
  }
  return at >= 0 ? exported.at(static_cast<std::size_t>(at)) : "";
}

Value Rect(const std::array<int, 4>& box) {
  Value clip = Value::Object();
  clip.Set("x", Value::Int(box[0]));
  clip.Set("y", Value::Int(box[1]));
  clip.Set("w", Value::Int(box[2]));
  clip.Set("h", Value::Int(box[3]));
  return clip;
}

void Export(const std::vector<Node>& nodes, std::size_t i, const Verdict& verdict, std::map<std::size_t, std::string>& exported, Ledger& ledger,
            ScreenResult& found, const ClassTable& table) {
  const Node& node = nodes[i];
  Value problem;
  const std::string id = Classify::ElementId(node, problem);
  if (problem.IsObject()) {
    found.problems.push_back(problem);
    return;
  }
  const std::array<int, 4>& box = node.box;
  if (!InRange(box, node.z)) {
    ledger.Add("exporter.element_unresolved", "box_range", {{"element", node.path}, {"reason", "box_range"}});
    found.counts.omitted++;
    return;
  }
  Value element = Value::Object();
  element.Set("id", Value::String(id));
  element.Set("kind", Value::String(verdict.kind));
  element.Set("interactive", Value::Bool(verdict.interactive));
  element.Set("x", Value::Int(box[0]));
  element.Set("y", Value::Int(box[1]));
  element.Set("w", Value::Int(box[2]));
  element.Set("h", Value::Int(box[3]));
  if (node.z != 0) element.Set("z", Value::Int(node.z));
  const std::string parent = ParentId(nodes, i, exported);
  if (!parent.empty()) element.Set("parent", Value::String(parent));
  if (node.clips) element.Set("clip", Rect(box));
  bool scrolls = node.marks.Has("scrolls")
                     ? node.marks.Get("scrolls").AsBool()
                     : !table.scroll.empty() && std::find(node.classes.begin(), node.classes.end(), table.scroll) != node.classes.end();
  if (scrolls && !node.clips) {
    if (node.marks.Has("scrolls")) {
      found.problems.push_back(Conf::Problem("exporter.mark_invalid", {{"path", Value::String(node.path)}, {"key", Value::String("scrolls")}}));
      return;
    }
    scrolls = false;
  }
  if (scrolls) element.Set("scrolls", Value::Bool(true));
  if (verdict.kind == "text" && node.overflow.has_value()) element.Set("textOverflow", Value::Bool(LayoutBuilder::Overflows(*node.overflow)));
  if (verdict.assumed) {
    ledger.Add("exporter.element_assumed", First(node) + "|" + verdict.kind, {{"class", First(node)}, {"kind", verdict.kind}});
    found.counts.assumed++;
  }
  if (verdict.interactive) found.interactive++;
  exported[i] = id;
  found.elements.push_back(std::move(element));
}

bool SameBox(const std::array<int, 4>& a, const std::array<int, 4>& b) { return a == b; }

}  // namespace

ScreenResult LayoutBuilder::Screen(const std::vector<Node>& nodes, Ledger& ledger, const ClassTable& table) {
  ScreenResult found;
  std::vector<int> dead(nodes.size(), 0);
  std::map<std::size_t, std::string> exported;
  for (std::size_t i = 0; i < nodes.size(); i++) {
    const Node& node = nodes[i];
    const std::string bad = Classify::BadMark(node, MarkKeys);
    if (!bad.empty()) {
      found.problems.push_back(Conf::Problem("exporter.mark_invalid", {{"path", Value::String(node.path)}, {"key", Value::String(bad)}}));
      continue;
    }
    if (node.parent >= static_cast<int>(i)) {
      // A parent is an earlier record (the scene walk lists a parent first): anything else is a record this core cannot trust.
      found.problems.push_back(Conf::Problem("exporter.mark_invalid", {{"path", Value::String(node.path)}, {"key", Value::String("parent")}}));
      continue;
    }
    Counts& counts = found.counts;
    const int parent = node.parent;
    if (ContrastBuilder::Skip(node) || (parent >= 0 && dead[static_cast<std::size_t>(parent)] == 1)) {
      dead[i] = 1;
      counts.skipped++;
      continue;
    }
    if (!node.visible || node.tint[3] == 0 || node.selfTint[3] == 0 || node.box[2] < 1 || node.box[3] < 1) {
      dead[i] = 2;
      counts.hidden++;
      continue;
    }
    const Verdict verdict = Classify::Layout(node, table);
    if (verdict.state == Verdict::Structure) {
      counts.structure++;
    } else if (verdict.state == Verdict::Unmarked) {
      ledger.Add("exporter.element_unmarked", First(node), {{"element", node.path}, {"class", First(node)}});
      counts.omitted++;
    } else {
      Export(nodes, i, verdict, exported, ledger, found, table);
    }
    if (static_cast<int>(found.problems.size()) >= MaxProblems) break;
  }
  return found;
}

bool LayoutBuilder::Overflows(const Overflow& overflow) {
  if (overflow.lines > overflow.visible) return true;
  return overflow.trims && !overflow.wraps && overflow.textW > overflow.boxW;
}

std::vector<std::string> LayoutBuilder::Unstable(const std::vector<Node>& first, const std::vector<Node>& second) {
  std::vector<std::string> changed;
  for (std::size_t i = 0; i < std::max(first.size(), second.size()); i++) {
    if (i >= first.size()) {
      changed.push_back(second[i].path);
    } else if (i >= second.size() || first[i].path != second[i].path || !SameBox(first[i].box, second[i].box) || first[i].z != second[i].z) {
      changed.push_back(first[i].path);
    }
  }
  return changed;
}

}  // namespace exporters
}  // namespace shipcheck
