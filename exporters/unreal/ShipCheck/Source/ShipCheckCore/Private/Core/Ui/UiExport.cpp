#include "Core/Ui/UiExport.h"

#include <algorithm>
#include <map>
#include <set>

#include "Core/Capture/Session.h"
#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Formats/LayoutStress.h"
#include "Core/Formats/UiContrast.h"
#include "Core/Ui/ContrastBuilder.h"
#include "Core/Ui/LayoutBuilder.h"

namespace shipcheck {
namespace exporters {

namespace {

using Validator = std::vector<Value> (*)(const Value&);

bool InNames(const Names& names, const std::string& key) { return std::find(names.begin(), names.end(), key) != names.end(); }

bool ListOf(const Value& value, std::size_t least, std::size_t most) { return value.IsArray() && value.Size() >= least && value.Size() <= most; }

bool Opaque(const Value& value) {
  const std::optional<Rgba> colour = Colour::Parse(value);
  return colour.has_value() && (*colour)[3] == 255;
}

bool Reference(const Value& value, const std::string& pattern) {
  return value.IsString() && Check::Matches(pattern, value.AsString()) && value.AsString().find("..") == std::string::npos;
}

bool Dimension(const Value& value) { return value.IsInt() && value.AsInt() >= 1 && value.AsInt() <= UiExport::MaxViewport; }

bool Size(const Value& value) { return ListOf(value, 2, 2) && Dimension(value.At(0)) && Dimension(value.At(1)); }

std::int64_t Inset(const Value& insets, const char* key) { return insets.Has(key) ? insets.Get(key).AsInt() : 0; }

// Insets with room left: no inset is negative or beyond the largest viewport (no inset that large can leave a pixel, so the
// other engines refuse it too, and the sums below cannot overflow) and each is a whole number.
bool InsetsOk(const Value& insets) {
  if (!insets.IsObject()) return false;
  for (const std::string& key : insets.Keys()) {
    if (!InNames(UiExport::Insets, key) || !insets.Get(key).IsInt() || insets.Get(key).AsInt() < 0 || insets.Get(key).AsInt() > UiExport::MaxViewport) return false;
  }
  return true;
}

bool Fits(const Value& insets, const Value& size) {
  if (!InsetsOk(insets)) return false;
  return size.Get("width").AsInt() - Inset(insets, "left") - Inset(insets, "right") >= 1 && size.Get("height").AsInt() - Inset(insets, "top") - Inset(insets, "bottom") >= 1;
}

// The global insets leave room in every entry that has no insets of its own.
bool AllFit(const Value& insets, const Value& sizes) {
  for (std::size_t i = 0; i < sizes.Size(); i++) {
    if (!sizes.At(i).Has("safe_area") && !Fits(insets, sizes.At(i))) return false;
  }
  return InsetsOk(insets);
}

bool Screens(const Value& value, std::size_t most, const UiOptions& options) {
  if (!ListOf(value, 1, most)) return false;
  std::set<std::string> seen;
  for (std::size_t i = 0; i < value.Size(); i++) {
    const Value& screen = value.At(i);
    if (!screen.IsObject()) return false;
    for (const std::string& key : screen.Keys()) {
      if (key != "id" && key != "scene" && key != "backdrop") return false;
    }
    if (!screen.Get("id").IsString() || !Check::Matches(UiContrast::Id, screen.Get("id").AsString()) || seen.count(screen.Get("id").AsString()) != 0) return false;
    seen.insert(screen.Get("id").AsString());
    if (screen.Has("scene") && !Reference(screen.Get("scene"), options.scene)) return false;
    if (screen.Has("backdrop") && !Opaque(screen.Get("backdrop"))) return false;
  }
  return true;
}

bool Themes(const Value& value, const UiOptions& options) {
  if (!ListOf(value, 1, UiContrast::MaxExports)) return false;
  std::set<std::string> seen;
  for (std::size_t i = 0; i < value.Size(); i++) {
    const Value& theme = value.At(i);
    if (!theme.IsObject()) return false;
    for (const std::string& key : theme.Keys()) {
      if (key != "id" && key != "name" && key != "theme") return false;
    }
    if (!theme.Get("id").IsString() || !Check::Matches(UiExport::Name, theme.Get("id").AsString()) || seen.count(theme.Get("id").AsString()) != 0) return false;
    seen.insert(theme.Get("id").AsString());
    if (theme.Has("name") && !theme.Get("name").IsString()) return false;
    if (theme.Has("theme") && !Reference(theme.Get("theme"), options.theme)) return false;
  }
  return true;
}

bool Resolutions(const Value& value) {
  if (!ListOf(value, 1, LayoutStress::MaxLayouts)) return false;
  std::set<std::string> seen;
  for (std::size_t i = 0; i < value.Size(); i++) {
    const Value& entry = value.At(i);
    if (!entry.IsObject()) return false;
    for (const std::string& key : entry.Keys()) {
      if (key != "width" && key != "height" && key != "safe_area") return false;
    }
    if (!Dimension(entry.Get("width")) || !Dimension(entry.Get("height"))) return false;
    const std::string at = Text::Str(entry.Get("width").AsInt()) + "x" + Text::Str(entry.Get("height").AsInt());
    if (seen.count(at) != 0 || (entry.Has("safe_area") && !Fits(entry.Get("safe_area"), entry))) return false;
    seen.insert(at);
  }
  return true;
}

std::string CheckConfig(const Value& config, std::string_view kind, const UiOptions& options) {
  const bool layout = kind == UiExport::LayoutId;
  for (const std::string& key : config.Keys()) {
    if (!InNames(UiExport::Keys, key)) return key;
  }
  if (!Screens(config.Get("screens"), layout ? LayoutStress::MaxLayouts : UiContrast::MaxScreens, options)) return "screens";
  if (!layout && config.Has("themes") && !Themes(config.Get("themes"), options)) return "themes";
  if (!layout && config.Has("reference") && !Size(config.Get("reference"))) return "reference";
  if (layout && !Resolutions(config.Get("resolutions"))) return "resolutions";
  if (layout && config.Has("safe_area") && !AllFit(config.Get("safe_area"), config.Get("resolutions"))) return "safe_area";
  if (config.Has("frames") && (!config.Get("frames").IsInt() || config.Get("frames").AsInt() < 1 || config.Get("frames").AsInt() > 60)) return "frames";
  if (config.Has("backdrop") && !Opaque(config.Get("backdrop"))) return "backdrop";
  if (config.Has("strict") && !config.Get("strict").IsBool()) return "strict";
  if (config.Has("stem") && (!config.Get("stem").IsString() || !Check::Matches(UiExport::Name, config.Get("stem").AsString()))) return "stem";
  for (const char* key : {"name", "engine", "build"}) {
    if (config.Has(key) && !config.Get(key).IsString()) return key;
  }
  if (config.Has("signature") && (!config.Get("signature").IsString() || !Check::Printable(config.Get("signature").AsString()))) return "signature";
  return "";
}

struct Found {
  std::vector<UiFile> files;
  std::vector<Value> problems;
  Counts counts;
  std::int64_t screens = 0;
  std::int64_t elements = 0;
};

UiResult Failed(Value problem, const Ledger& ledger) {
  UiResult result;
  result.problems.push_back(std::move(problem));
  result.notes = ledger.All();
  return result;
}

// The `export` labels of a file: cleaned, and left out when empty (never an empty string).
Value Labels(const Value& config, const std::string& name) {
  Value labels = Value::Object();
  const std::pair<const char*, std::string> given[] = {
      {"name", name}, {"engine", config.Has("engine") ? config.Get("engine").AsString() : ""}, {"build", config.Has("build") ? config.Get("build").AsString() : ""}};
  for (const auto& pair : given) {
    const std::string text = Check::CleanLabel(pair.second);
    if (!text.empty()) labels.Set(pair.first, Value::String(text));
  }
  return labels;
}

std::int64_t ElementsOf(const Value& unit) { return static_cast<std::int64_t>(unit.Get("elements").Size()); }

// Splits `units` (screens or layouts, in order) into files by the caps of the format and appends them.
void Files(Found& found, const Value& config, const std::string& id, const std::string& stem, const Value& labels, const std::vector<Value>& units) {
  const bool contrast = id == UiExport::ContrastId;
  const std::size_t maxUnits = static_cast<std::size_t>(contrast ? UiContrast::MaxScreens : LayoutStress::MaxLayouts);
  const std::int64_t maxItems = contrast ? UiContrast::MaxElements : LayoutStress::MaxElementsExport;
  std::vector<std::vector<Value>> groups;
  std::vector<Value> current;
  std::int64_t items = 0;
  for (const Value& unit : units) {
    const std::int64_t size = ElementsOf(unit);
    if (!current.empty() && (current.size() + 1 > maxUnits || items + size > maxItems)) {
      groups.push_back(std::move(current));
      current.clear();
      items = 0;
    }
    current.push_back(unit);
    items += size;
  }
  if (!current.empty()) groups.push_back(std::move(current));
  const std::string signature = config.Has("signature") ? config.Get("signature").AsString() : Exporter::Signature();
  for (const std::vector<Value>& group : groups) {
    Value model = Value::Object();
    if (!signature.empty()) model.Set(Check::ExporterMember, Value::String(signature));
    if (labels.Size() > 0) model.Set("export", labels);
    Value list = Value::Array();
    for (const Value& unit : group) {
      list.Push(unit);
      found.elements += ElementsOf(unit);
    }
    model.Set(contrast ? "screens" : "layouts", std::move(list));
    found.screens += static_cast<std::int64_t>(group.size());
    UiFile file;
    file.id = id;
    file.stem = stem;
    file.model = std::move(model);
    found.files.push_back(std::move(file));
  }
}

Value Area(std::int64_t x, std::int64_t y, std::int64_t w, std::int64_t h) {
  Value area = Value::Object();
  area.Set("x", Value::Int(x));
  area.Set("y", Value::Int(y));
  area.Set("w", Value::Int(w));
  area.Set("h", Value::Int(h));
  return area;
}

// The safe area of an entry from its insets (its own, else the global ones); null when every inset is 0.
Value SafeArea(const Value& size, const Value& config) {
  const Value none = Value::Object();
  const Value& insets = size.Has("safe_area") ? size.Get("safe_area") : config.Has("safe_area") ? config.Get("safe_area") : none;
  std::int64_t sum = 0;
  for (const std::string_view key : UiExport::Insets) sum += Inset(insets, std::string(key).c_str());
  if (sum == 0) return Value();
  const std::int64_t left = Inset(insets, "left");
  const std::int64_t top = Inset(insets, "top");
  return Area(left, top, size.Get("width").AsInt() - left - Inset(insets, "right"), size.Get("height").AsInt() - top - Inset(insets, "bottom"));
}

// One layout of a screen at a size.
Value LayoutOf(const std::string& screen, const Value& size, const Value& config, const LayoutShot& shot, Ledger& ledger, Found& found, const UiOptions& options) {
  const std::string where = screen + " " + Text::Str(size.Get("width").AsInt()) + "x" + Text::Str(size.Get("height").AsInt());
  const ScreenResult built = LayoutBuilder::Screen(shot.nodes, ledger, options.classes);
  for (const Value& problem : built.problems) found.problems.push_back(problem);
  found.counts.Add(built.counts);
  if (static_cast<int>(built.elements.size()) > LayoutStress::MaxElements) {
    found.problems.push_back(Conf::Problem("exporter.limit_elements", {{"screen", Value::String(where)},
                                                                      {"count", Value::Int(static_cast<std::int64_t>(built.elements.size()))},
                                                                      {"limit", Value::Int(LayoutStress::MaxElements)}}));
  }
  if (built.interactive > LayoutStress::MaxInteractive) {
    found.problems.push_back(Conf::Problem("exporter.limit_interactive", {{"screen", Value::String(where)},
                                                                         {"count", Value::Int(built.interactive)},
                                                                         {"limit", Value::Int(LayoutStress::MaxInteractive)}}));
  }
  if (!shot.next.empty()) {
    for (const std::string& path : LayoutBuilder::Unstable(shot.nodes, shot.next)) ledger.Add("exporter.layout_unstable", where, {{"screen", where}, {"element", path}});
  }
  Value viewport = Value::Object();
  viewport.Set("width", size.Get("width"));
  viewport.Set("height", size.Get("height"));
  Value elements = Value::Array();
  for (const Value& element : built.elements) elements.Push(element);
  Value made = Value::Object();
  made.Set("screen", Value::String(screen));
  made.Set("viewport", std::move(viewport));
  made.Set("elements", std::move(elements));
  const Value area = SafeArea(size, config);
  if (area.IsObject()) made.Set("safeArea", area);
  return made;
}

// The caps on the number of files, the validator, `strict`, and the result.
UiResult Finish(Found& found, const Ledger& ledger, const Value& config, int maxExports, Validator validate) {
  std::vector<Value> problems = found.problems;
  if (problems.size() > 20) problems.resize(20);
  if (static_cast<int>(found.files.size()) > maxExports) {
    problems.push_back(Conf::Problem("exporter.limit_exports", {{"count", Value::Int(static_cast<std::int64_t>(found.files.size()))}, {"limit", Value::Int(maxExports)}}));
  }
  if (problems.empty()) {
    for (const UiFile& file : found.files) {
      for (const Value& problem : validate(file.model)) problems.push_back(problem);
    }
  }
  UiResult result;
  result.notes = ledger.All();
  result.summary.Set("files", Value::Int(static_cast<std::int64_t>(found.files.size())));
  result.summary.Set("screens", Value::Int(found.screens));
  result.summary.Set("elements", Value::Int(found.elements));
  result.summary.Set("counts", found.counts.ToValue());
  if (problems.empty() && config.Has("strict") && config.Get("strict").AsBool()) {
    std::int64_t refused = 0;
    for (const Value& note : ledger.All()) {
      if (InNames(UiExport::Strict, note.Get("code").AsString())) refused += note.Get("count").AsInt();
    }
    if (refused > 0) problems.push_back(Conf::Problem("exporter.strict_failed", {{"count", Value::Int(refused)}}));
  }
  if (!problems.empty()) {
    result.problems = std::move(problems);
    return result;
  }
  result.ok = true;
  result.files = std::move(found.files);
  return result;
}

Value SingleTheme() {
  Value theme = Value::Object();
  theme.Set("id", Value::String("default"));
  theme.Set("name", Value::String(""));
  Value list = Value::Array();
  list.Push(std::move(theme));
  return list;
}

}  // namespace

std::string UiExport::Check(const Value& config, std::string_view kind, const UiOptions& options) { return CheckConfig(config, kind, options); }

UiResult UiExport::Contrast(const Value& config, const std::vector<ContrastShot>& shots, const UiOptions& options) {
  const std::string bad = CheckConfig(config, ContrastId, options);
  if (!bad.empty()) return Failed(Conf::Invalid(bad), Ledger());
  Ledger ledger;
  Found found;
  std::map<std::string, const std::vector<Node>*> index;
  for (const ContrastShot& shot : shots) index[shot.theme + "|" + shot.screen] = &shot.nodes;
  const std::vector<Node> noNodes;
  const Value themes = config.Has("themes") ? config.Get("themes") : SingleTheme();
  for (std::size_t t = 0; t < themes.Size(); t++) {
    const Value& theme = themes.At(t);
    std::vector<Value> screens;
    for (std::size_t s = 0; s < config.Get("screens").Size(); s++) {
      const Value& screen = config.Get("screens").At(s);
      const auto at = index.find(theme.Get("id").AsString() + "|" + screen.Get("id").AsString());
      const std::vector<Node>& nodes = at != index.end() ? *at->second : noNodes;
      const Value& declared = screen.Has("backdrop") ? screen.Get("backdrop") : config.Get("backdrop");
      const std::optional<Rgba> color = Colour::Parse(declared);
      std::optional<Rgb> backdrop;
      if (color.has_value()) backdrop = Rgb{(*color)[0], (*color)[1], (*color)[2]};
      const ScreenResult built = ContrastBuilder::Screen(nodes, backdrop, ledger, options.classes);
      for (const Value& problem : built.problems) found.problems.push_back(problem);
      found.counts.Add(built.counts);
      if (static_cast<int>(built.elements.size()) > UiContrast::MaxElements) {
        found.problems.push_back(Conf::Problem("exporter.limit_elements", {{"screen", screen.Get("id")},
                                                                          {"count", Value::Int(static_cast<std::int64_t>(built.elements.size()))},
                                                                          {"limit", Value::Int(UiContrast::MaxElements)}}));
      }
      Value elements = Value::Array();
      for (const Value& element : built.elements) elements.Push(element);
      Value made = Value::Object();
      made.Set("id", screen.Get("id"));
      made.Set("elements", std::move(elements));
      screens.push_back(std::move(made));
    }
    const std::string stem = (config.Has("stem") ? config.Get("stem").AsString() : "ui") + "-" + theme.Get("id").AsString();
    Files(found, config, ContrastId, stem, Labels(config, theme.Has("name") ? theme.Get("name").AsString() : theme.Get("id").AsString()), screens);
  }
  return Finish(found, ledger, config, UiContrast::MaxExports, &UiContrast::Validate);
}

UiResult UiExport::Layout(const Value& config, const std::vector<LayoutShot>& shots, const UiOptions& options) {
  const std::string bad = CheckConfig(config, LayoutId, options);
  if (!bad.empty()) return Failed(Conf::Invalid(bad), Ledger());
  Ledger ledger;
  Found found;
  std::map<std::string, const LayoutShot*> index;
  for (const LayoutShot& shot : shots) index[shot.screen + "|" + Text::Str(shot.width) + "x" + Text::Str(shot.height)] = &shot;
  const LayoutShot none;
  std::vector<Value> layouts;
  for (std::size_t s = 0; s < config.Get("screens").Size(); s++) {
    const std::string screen = config.Get("screens").At(s).Get("id").AsString();
    for (std::size_t r = 0; r < config.Get("resolutions").Size(); r++) {
      const Value& size = config.Get("resolutions").At(r);
      const auto at = index.find(screen + "|" + Text::Str(size.Get("width").AsInt()) + "x" + Text::Str(size.Get("height").AsInt()));
      layouts.push_back(LayoutOf(screen, size, config, at != index.end() ? *at->second : none, ledger, found, options));
    }
  }
  Files(found, config, LayoutId, config.Has("stem") ? config.Get("stem").AsString() : "ui", Labels(config, config.Has("name") ? config.Get("name").AsString() : ""), layouts);
  return Finish(found, ledger, config, LayoutStress::MaxExports, &LayoutStress::Validate);
}

UiResult UiExport::Write(const UiResult& built, std::string_view folder) {
  UiResult result;
  result.notes = built.notes;
  result.summary = built.summary;
  if (!built.ok) {
    result.problems = built.problems;
    return result;
  }
  for (const UiFile& file : built.files) {
    const Encoded encoded = Exporter::Encode(file.id, file.model);
    if (!encoded.ok) {
      result.problems = encoded.problems;
      return result;
    }
  }
  for (const UiFile& file : built.files) {
    const Result written = Exporter::Write(file.id, file.model, folder, file.stem);
    if (!written.ok) {
      result.problems = written.problems;
      return result;
    }
    result.paths.push_back(written.path);
  }
  result.ok = true;
  return result;
}

}  // namespace exporters
}  // namespace shipcheck
