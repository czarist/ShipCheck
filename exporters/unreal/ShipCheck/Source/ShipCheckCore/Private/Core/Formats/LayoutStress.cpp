#include "Core/Formats/LayoutStress.h"

#include <array>
#include <map>
#include <unordered_set>

#include "Core/Check.h"

namespace shipcheck {
namespace exporters {

namespace {

// [width, height] when both are valid.
struct Size {
  bool valid = false;
  std::int64_t width = 0;
  std::int64_t height = 0;
};

Size Viewport(Problems& report, const Value& value, const std::string& pointer) {
  Size size;
  if (!Check::Object(report, value, pointer, {"width", "height"}, {"width", "height"})) return size;
  const bool widthOk = Check::Integer(report, value.Get("width"), pointer + "/width", 1, LayoutStress::MaxViewport);
  const bool heightOk = Check::Integer(report, value.Get("height"), pointer + "/height", 1, LayoutStress::MaxViewport);
  if (widthOk && heightOk) {
    size.valid = true;
    size.width = value.Get("width").AsInt();
    size.height = value.Get("height").AsInt();
  }
  return size;
}

// Inside the viewport: x, y >= 0; w, h >= 1; x + w <= W; y + h <= H (the pointer names the member).
void SafeArea(Problems& report, const Value& value, const std::string& pointer, const Size& size) {
  if (!Check::Object(report, value, pointer, LayoutStress::Rect, LayoutStress::Rect)) return;
  const bool xOk = Check::Integer(report, value.Get("x"), pointer + "/x", 0, Check::MaxSafe);
  const bool yOk = Check::Integer(report, value.Get("y"), pointer + "/y", 0, Check::MaxSafe);
  const bool wOk = Check::Integer(report, value.Get("w"), pointer + "/w", 1, Check::MaxSafe);
  const bool hOk = Check::Integer(report, value.Get("h"), pointer + "/h", 1, Check::MaxSafe);
  if (xOk && wOk && value.Get("x").AsInt() + value.Get("w").AsInt() > size.width) report.Add("invalid_value", pointer + "/w");
  if (yOk && hOk && value.Get("y").AsInt() + value.Get("h").AsInt() > size.height) report.Add("invalid_value", pointer + "/h");
}

void Box(Problems& report, const Value& element, const std::string& at) {
  const std::int64_t coord = LayoutStress::Coord;
  Check::Integer(report, element.Get("x"), at + "/x", -coord, coord);
  Check::Integer(report, element.Get("y"), at + "/y", -coord, coord);
  Check::Integer(report, element.Get("w"), at + "/w", 1, coord);
  Check::Integer(report, element.Get("h"), at + "/h", 1, coord);
  if (element.Has("z")) Check::Integer(report, element.Get("z"), at + "/z", -coord, coord);
  if (element.Has("clip") && Check::Object(report, element.Get("clip"), at + "/clip", LayoutStress::Rect, LayoutStress::Rect)) {
    const Value& clip = element.Get("clip");
    Check::Integer(report, clip.Get("x"), at + "/clip/x", -coord, coord);
    Check::Integer(report, clip.Get("y"), at + "/clip/y", -coord, coord);
    Check::Integer(report, clip.Get("w"), at + "/clip/w", 0, coord);
    Check::Integer(report, clip.Get("h"), at + "/clip/h", 0, coord);
  }
}

// `scrolls` true needs a `clip`; `textOverflow` true only on a `text`.
void Flags(Problems& report, const Value& element, const std::string& at, const std::string& kind) {
  if (element.Has("scrolls") && Check::Boolean(report, element.Get("scrolls"), at + "/scrolls")) {
    if (element.Get("scrolls").AsBool() && !element.Has("clip")) report.Add("invalid_value", at + "/scrolls");
  }
  if (element.Has("textOverflow") && Check::Boolean(report, element.Get("textOverflow"), at + "/textOverflow")) {
    if (element.Get("textOverflow").AsBool() && !kind.empty() && kind != "text") report.Add("invalid_value", at + "/textOverflow");
  }
}

// `parent`: an earlier element of the same layout, at most 16 ancestors. Returns this element's ancestors.
std::int64_t Parent(Problems& report, const Value& element, const std::string& at, const std::map<std::string, std::int64_t>& ids) {
  if (!element.Has("parent")) return 0;
  if (!element.Get("parent").IsString()) {
    report.Add("wrong_type", at + "/parent");
    return 0;
  }
  const auto found = ids.find(element.Get("parent").AsString());
  if (found == ids.end()) {
    report.Add("invalid_reference", at + "/parent");
    return 0;
  }
  const std::int64_t depth = found->second + 1;
  if (depth > LayoutStress::MaxAncestors) report.Add("too_deep", at + "/parent");
  return depth;
}

void Elements(Problems& report, const Value& elements, const std::string& pointer) {
  std::map<std::string, std::int64_t> ids;  // id -> the number of ancestors of that element
  int interactive = 0;
  for (std::size_t e = 0; e < elements.Size(); e++) {
    if (report.Full()) return;
    const std::string at = Problems::At(pointer, e);
    if (!Check::Object(report, elements.At(e), at, LayoutStress::Element, {"id", "kind", "interactive", "x", "y", "w", "h"})) continue;
    const Value& element = elements.At(e);
    std::string kind;
    if (Check::Choice(report, element.Get("kind"), at + "/kind", LayoutStress::Kinds)) kind = element.Get("kind").AsString();
    if (Check::Boolean(report, element.Get("interactive"), at + "/interactive") && element.Get("interactive").AsBool()) {
      interactive++;
      if (kind == "decor") report.Add("invalid_value", at + "/interactive");
      if (interactive == LayoutStress::MaxInteractive + 1) report.Add("too_many_items", pointer);
    }
    Box(report, element, at);
    Flags(report, element, at, kind);
    const std::int64_t depth = Parent(report, element, at, ids);
    if (Check::Token(report, element.Get("id"), at + "/id", LayoutStress::Id)) {
      const std::string& id = element.Get("id").AsString();
      if (ids.count(id) > 0) report.Add("duplicate_name", at + "/id");
      else ids[id] = depth;
    }
  }
}

}  // namespace

std::vector<Value> LayoutStress::Validate(const Value& model) {
  Problems report;
  if (!model.IsObject()) {
    report.Add("wrong_type", "");
    return report.Items();
  }
  Check::Header(report, model, Format);
  Check::Object(report, model, "", Top, {"layouts"});
  if (!Check::Present(model, {"layouts"})) return report.Items();
  if (model.Has("export")) Check::Labels(report, model.Get("export"), "/export", {"name", "engine", "build"});
  const Value& layouts = model.Get("layouts");
  if (!Check::Array(report, layouts, "/layouts", 1, MaxLayouts)) return report.Items();
  std::unordered_set<std::string> keys;
  std::int64_t total = 0;
  for (std::size_t l = 0; l < layouts.Size(); l++) {
    const std::string at = Problems::At("/layouts", l);
    if (!Check::Object(report, layouts.At(l), at, Layout, {"screen", "viewport", "elements"})) continue;
    const Value& layout = layouts.At(l);
    const Size size = Viewport(report, layout.Get("viewport"), at + "/viewport");
    if (Check::Token(report, layout.Get("screen"), at + "/screen", Id) && size.valid) {
      Check::Unique(report, keys, layout.Get("screen").AsString() + " " + Text::Str(size.width) + "x" + Text::Str(size.height), at + "/screen");
    }
    if (layout.Has("safeArea") && size.valid) SafeArea(report, layout.Get("safeArea"), at + "/safeArea", size);
    const Value& elements = layout.Get("elements");
    if (!elements.IsArray()) {
      report.Add("wrong_type", at + "/elements");
      continue;
    }
    total += static_cast<std::int64_t>(elements.Size());
    if (elements.Size() > static_cast<std::size_t>(MaxElements) || total > MaxElementsExport) {
      report.Add("too_many_items", at + "/elements");
      return report.Items();
    }
    Elements(report, elements, at + "/elements");
  }
  return report.Items();
}

std::string LayoutStress::Write(const Value& model) {
  std::string out = std::string("{\n\"format\": \"") + Format + "\",\n\"formatVersion\": 1,\n";
  if (model.Has(Check::ExporterMember)) out += "\"x-exporter\": " + Text::Quote(model.Get(Check::ExporterMember).AsString()) + ",\n";
  const Value& exported = model.Get("export");
  if (exported.IsObject() && exported.Size() > 0) out += "\"export\": " + Text::Compact(exported, {"name", "engine", "build"}) + ",\n";
  std::vector<std::string> layouts;
  const Value& list = model.Get("layouts");
  for (std::size_t l = 0; l < list.Size(); l++) {
    const Value& layout = list.At(l);
    Raw raw;
    raw["viewport"] = Text::Compact(layout.Get("viewport"), {"width", "height"});
    raw["elements"] = "[";
    if (layout.Has("safeArea")) raw["safeArea"] = Text::Compact(layout.Get("safeArea"), Rect);
    std::vector<std::string> lines;
    const Value& elements = layout.Get("elements");
    for (std::size_t e = 0; e < elements.Size(); e++) {
      Raw clip;
      if (elements.At(e).Has("clip")) clip["clip"] = Text::Compact(elements.At(e).Get("clip"), Rect);
      lines.push_back(Text::Compact(elements.At(e), Element, clip));
    }
    // The head ends with `"elements": [}`: the `}` is dropped, the rows and the closing `]}` follow.
    const std::string head = Text::Compact(layout, Layout, raw);
    layouts.push_back(head.substr(0, head.size() - 1) + "\n" + Text::Block(lines) + "]}");
  }
  out += "\"layouts\": [\n" + Text::Block(layouts) + "]\n}\n";
  return out;
}

}  // namespace exporters
}  // namespace shipcheck
