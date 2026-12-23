#include "Core/Ui/ContrastBuilder.h"

#include "Core/Capture/Session.h"

namespace shipcheck {
namespace exporters {

namespace {

const std::string& First(const Node& node) {
  static const std::string none;
  return node.classes.empty() ? none : node.classes[0];
}

// Nothing of the node is seen: its tint is fully transparent.
bool Transparent(const Node& node) { return node.tint[3] == 0 || node.selfTint[3] == 0; }

// The colour the element is drawn in: the declared one, else the node's text colour in its state (a text) or its own flat
// fill (a component), times the node's tint. Nothing when the engine gives none; a colour that the player cannot see
// (alpha 0) is nothing too.
std::optional<Rgba> Foreground(const Node& node, const std::string& kind) {
  std::optional<Rgba> colour;
  if (node.marks.Has("fg")) {
    colour = Colour::Parse(node.marks.Get("fg"));
  } else if (kind == "text" && node.text.has_value()) {
    colour = Colour::Tint(node.text->fg, ContrastBuilder::Own(node));
  } else if (kind == "component" && node.layer.state == Layer::Flat) {
    colour = Colour::Tint(node.layer.rgba, ContrastBuilder::Own(node));
  }
  if (!colour.has_value() || (*colour)[3] == 0) return std::nullopt;
  return colour;
}

// The backgrounds from `start` outward through the widget ancestors, nearest first, each with its tint.
std::vector<Layer> Layers(const std::vector<Node>& nodes, int start) {
  std::vector<Layer> layers;
  int at = start;
  while (at >= 0) {
    const Node& node = nodes[static_cast<std::size_t>(at)];
    Layer layer;
    layer.state = node.layer.state;
    layer.rgba = Colour::Tint(node.layer.rgba, ContrastBuilder::Own(node));
    layers.push_back(layer);
    at = node.parent < at ? node.parent : -1;
  }
  return layers;
}

struct Resolved {
  bool ok = false;
  Value members = Value::Object();
  std::string code = "exporter.element_unresolved";
  std::string reason = "foreground";
};

// `fg`, `bg` and, for text, `sizePx` and `weight` of a `text` or `component` element, or the code and reason that left it out.
Resolved Colours(const std::vector<Node>& nodes, std::size_t i, const std::string& kind, const std::optional<Rgb>& backdrop) {
  const Node& node = nodes[i];
  const Value& marks = node.marks;
  Resolved out;
  const std::optional<Rgba> fg = Foreground(node, kind);
  if (!fg.has_value()) return out;
  if (kind == "text") {
    const int size = node.text.has_value() ? node.text->size : 0;
    if (size < 1 || size > 1000) {
      out.reason = "size";
      return out;
    }
    out.members.Set("sizePx", Value::Int(size));
    const int weight = marks.Has("weight") ? static_cast<int>(marks.Get("weight").AsInt()) : node.text.has_value() ? node.text->weight : ContrastBuilder::DefaultWeight;
    if (weight != ContrastBuilder::DefaultWeight) out.members.Set("weight", Value::Int(weight));
  }
  Rgb behind{};
  if (marks.Has("bg")) {
    const Rgba parsed = *Colour::Parse(marks.Get("bg"));
    behind = {parsed[0], parsed[1], parsed[2]};
  } else {
    const Behind found = Background::Resolve(Layers(nodes, kind == "text" ? static_cast<int>(i) : node.parent), backdrop);
    if (!found.ok) {
      out.code = "exporter.background_unknown";
      out.reason = found.reason;
      return out;
    }
    behind = found.rgb;
  }
  out.members.Set("fg", Value::String(Colour::Hex(*fg)));
  out.members.Set("bg", Value::String(Colour::Hex({behind[0], behind[1], behind[2], 255})));
  out.ok = true;
  return out;
}

void Export(const std::vector<Node>& nodes, std::size_t i, const Verdict& verdict, const std::optional<Rgb>& backdrop, Ledger& ledger, ScreenResult& into) {
  const Node& node = nodes[i];
  Value problem;
  const std::string id = Classify::ElementId(node, problem);
  if (problem.IsObject()) {
    into.problems.push_back(problem);
    return;
  }
  Value element = Value::Object();
  element.Set("id", Value::String(id));
  element.Set("kind", Value::String(verdict.kind));
  if (verdict.kind != "exempt") {
    const Resolved resolved = Colours(nodes, i, verdict.kind, backdrop);
    if (!resolved.ok) {
      ledger.Add(resolved.code, resolved.reason, {{"element", node.path}, {"reason", resolved.reason}});
      into.counts.omitted++;
      return;
    }
    for (const std::string& key : resolved.members.Keys()) element.Set(key, resolved.members.Get(key));
  }
  if (verdict.assumed) {
    ledger.Add("exporter.element_assumed", First(node) + "|" + verdict.kind, {{"class", First(node)}, {"kind", verdict.kind}});
    into.counts.assumed++;
  }
  into.elements.push_back(std::move(element));
}

}  // namespace

bool ContrastBuilder::Skip(const Node& node) { return node.marks.Has("skip") && node.marks.Get("skip").AsBool(); }

Rgba ContrastBuilder::Own(const Node& node) { return Colour::Tint(node.tint, node.selfTint); }

ScreenResult ContrastBuilder::Screen(const std::vector<Node>& nodes, const std::optional<Rgb>& backdrop, Ledger& ledger, const ClassTable& table) {
  ScreenResult result;
  Counts& counts = result.counts;
  std::vector<int> dead(nodes.size(), 0);
  for (std::size_t i = 0; i < nodes.size(); i++) {
    const Node& node = nodes[i];
    const std::string bad = Classify::BadMark(node, MarkKeys);
    if (!bad.empty()) {
      result.problems.push_back(Conf::Problem("exporter.mark_invalid", {{"path", Value::String(node.path)}, {"key", Value::String(bad)}}));
      continue;
    }
    if (node.parent >= static_cast<int>(i)) {
      // A parent is an earlier record (the scene walk lists a parent first): anything else is a record this core cannot trust.
      result.problems.push_back(Conf::Problem("exporter.mark_invalid", {{"path", Value::String(node.path)}, {"key", Value::String("parent")}}));
      continue;
    }
    const int parent = node.parent;
    if (Skip(node) || (parent >= 0 && dead[static_cast<std::size_t>(parent)] == 1)) {
      dead[i] = 1;
      counts.skipped++;
      continue;
    }
    if (!node.visible || Transparent(node) || node.box[2] < 1 || node.box[3] < 1) {
      dead[i] = 2;
      counts.hidden++;
      continue;
    }
    const Verdict verdict = Classify::Contrast(node, table);
    if (verdict.state == Verdict::Structure) {
      counts.structure++;
    } else if (verdict.state == Verdict::Unmarked) {
      ledger.Add("exporter.element_unmarked", First(node), {{"element", node.path}, {"class", First(node)}});
      counts.omitted++;
    } else {
      Export(nodes, i, verdict, backdrop, ledger, result);
    }
    if (static_cast<int>(result.problems.size()) >= MaxProblems) break;
  }
  return result;
}

}  // namespace exporters
}  // namespace shipcheck
