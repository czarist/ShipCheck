#include "Core/Formats/UiContrast.h"

#include <unordered_set>

#include "Core/Check.h"

namespace shipcheck {
namespace exporters {

namespace {

// `fg` and `bg`: required unless the element is `exempt`; `bg` opaque (no alpha, or `ff`).
void Colours(Problems& report, const Value& element, const std::string& at, const std::string& kind) {
  for (const char* key : {"fg", "bg"}) {
    if (!element.Has(key)) {
      if (kind == "text" || kind == "component") report.Add("missing_member", at + "/" + key);
      continue;
    }
    if (!Check::Token(report, element.Get(key), at + "/" + key, UiContrast::Colour)) continue;
    const std::string& colour = element.Get(key).AsString();
    if (std::string_view(key) == "bg" && colour.size() == 9 && Text::Lower(colour.substr(7)) != "ff") report.Add("invalid_value", at + "/bg");
  }
}

// `sizePx` required for `text`, `sizePx` and `weight` refused on a `component`; both 1 to 1000.
void Size(Problems& report, const Value& element, const std::string& at, const std::string& kind) {
  if (kind == "text" && !element.Has("sizePx")) report.Add("missing_member", at + "/sizePx");
  for (const char* key : {"sizePx", "weight"}) {
    if (!element.Has(key)) continue;
    if (kind == "component") report.Add("invalid_value", at + "/" + key);
    else Check::Integer(report, element.Get(key), at + "/" + key, 1, 1000);
  }
}

void Elements(Problems& report, const Value& elements, const std::string& pointer) {
  std::unordered_set<std::string> ids;
  for (std::size_t e = 0; e < elements.Size(); e++) {
    if (report.Full()) return;
    const std::string at = Problems::At(pointer, e);
    if (!Check::Object(report, elements.At(e), at, UiContrast::Element, {"id", "kind"})) continue;
    const Value& element = elements.At(e);
    if (Check::Token(report, element.Get("id"), at + "/id", UiContrast::Id)) Check::Unique(report, ids, element.Get("id").AsString(), at + "/id");
    std::string kind;
    if (Check::Choice(report, element.Get("kind"), at + "/kind", UiContrast::Kinds)) kind = element.Get("kind").AsString();
    Colours(report, element, at, kind);
    Size(report, element, at, kind);
  }
}

}  // namespace

std::vector<Value> UiContrast::Validate(const Value& model) {
  Problems report;
  if (!model.IsObject()) {
    report.Add("wrong_type", "");
    return report.Items();
  }
  Check::Header(report, model, Format);
  Check::Object(report, model, "", Top, {"screens"});
  if (!Check::Present(model, {"screens"})) return report.Items();
  if (model.Has("export")) Check::Labels(report, model.Get("export"), "/export", {"name", "engine", "build"});
  const Value& screens = model.Get("screens");
  if (!Check::Array(report, screens, "/screens", 1, MaxScreens)) return report.Items();
  std::unordered_set<std::string> ids;
  std::int64_t total = 0;
  for (std::size_t s = 0; s < screens.Size(); s++) {
    const std::string at = Problems::At("/screens", s);
    if (!Check::Object(report, screens.At(s), at, {"id", "elements"}, {"id", "elements"})) continue;
    const Value& screen = screens.At(s);
    if (Check::Token(report, screen.Get("id"), at + "/id", Id)) Check::Unique(report, ids, screen.Get("id").AsString(), at + "/id");
    const Value& elements = screen.Get("elements");
    if (!elements.IsArray()) {
      report.Add("wrong_type", at + "/elements");
      continue;
    }
    total += static_cast<std::int64_t>(elements.Size());
    if (total > MaxElements) {
      report.Add("too_many_items", at + "/elements");
      return report.Items();
    }
    Elements(report, elements, at + "/elements");
  }
  return report.Items();
}

std::string UiContrast::Write(const Value& model) {
  std::string out = std::string("{\n\"format\": \"") + Format + "\",\n\"formatVersion\": 1,\n";
  if (model.Has(Check::ExporterMember)) out += "\"x-exporter\": " + Text::Quote(model.Get(Check::ExporterMember).AsString()) + ",\n";
  const Value& exported = model.Get("export");
  if (exported.IsObject() && exported.Size() > 0) out += "\"export\": " + Text::Compact(exported, {"name", "engine", "build"}) + ",\n";
  std::vector<std::string> screens;
  const Value& list = model.Get("screens");
  for (std::size_t s = 0; s < list.Size(); s++) {
    const Value& screen = list.At(s);
    std::vector<std::string> lines;
    const Value& elements = screen.Get("elements");
    for (std::size_t e = 0; e < elements.Size(); e++) {
      const Value& element = elements.At(e);
      Raw raw;
      for (const char* key : {"fg", "bg"}) {
        if (element.Has(key)) raw[key] = Text::Quote(Text::Lower(element.Get(key).AsString()));
      }
      lines.push_back(Text::Compact(element, Element, raw));
    }
    screens.push_back("{\"id\": " + Text::Quote(screen.Get("id").AsString()) + ", \"elements\": [\n" + Text::Block(lines) + "]}");
  }
  out += "\"screens\": [\n" + Text::Block(screens) + "]\n}\n";
  return out;
}

}  // namespace exporters
}  // namespace shipcheck
