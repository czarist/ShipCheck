#include "Core/Ui/Classify.h"

#include <algorithm>

#include "Core/Capture/Session.h"
#include "Core/Check.h"

namespace shipcheck {
namespace exporters {

namespace {

// The type of the value each mark takes: s string, b bool, i int.
struct MarkType {
  const char* key;
  char type;
};

const MarkType kMarks[] = {{"contrast", 's'}, {"layout", 's'}, {"interactive", 'b'}, {"scrolls", 'b'}, {"fg", 's'},
                           {"bg", 's'},       {"weight", 'i'}, {"id", 's'},          {"skip", 'b'},    {"decor", 'b'}};

char TypeOf(const std::string& key) {
  for (const MarkType& mark : kMarks) {
    if (key == mark.key) return mark.type;
  }
  return 0;  // not a mark of the table: nothing to check
}

bool Listed(const Names& names, const std::string& value) { return std::find(names.begin(), names.end(), value) != names.end(); }

bool Flag(const Value& marks, const char* key) { return marks.Has(key) && marks.Get(key).IsBool() && marks.Get(key).AsBool(); }

bool MarkOk(const std::string& key, const Value& value, const Value& marks) {
  const char type = TypeOf(key);
  if (type == 's' && !value.IsString()) return false;
  if (type == 'b' && !value.IsBool()) return false;
  if (type == 'i' && !value.IsInt()) return false;
  if (key == "contrast") return Listed(Classify::ContrastKinds, value.AsString());
  if (key == "layout") return Listed(Classify::LayoutKinds, value.AsString());
  if (key == "fg") return Colour::Parse(value).has_value();
  if (key == "bg") {
    const std::optional<Rgba> colour = Colour::Parse(value);
    return colour.has_value() && (*colour)[3] == 255;
  }
  if (key == "weight") return value.AsInt() >= 1 && value.AsInt() <= 1000;
  if (key == "interactive" && value.AsBool()) {
    const std::string layout = marks.Get("layout").IsString() ? marks.Get("layout").AsString() : "";
    return layout != "decor" && !Flag(marks, "decor");
  }
  return true;
}

}  // namespace

std::string Classify::Lookup(const std::map<std::string, std::string>& table, const std::vector<std::string>& classes, const std::string& plain) {
  if (!classes.empty() && !plain.empty() && classes[0] == plain) return Verdict::Structure;
  for (const std::string& name : classes) {
    const auto found = table.find(name);
    if (found != table.end()) return found->second;
  }
  return Verdict::Unmarked;
}

std::string Classify::BadMark(const Node& record, const Names& keys) {
  for (const std::string_view key : keys) {
    const std::string name(key);
    if (record.marks.Has(name) && !MarkOk(name, record.marks.Get(name), record.marks)) return name;
  }
  return "";
}

std::string Classify::ElementId(const Node& record, Value& problem) {
  problem = Value();
  const std::string id = record.marks.Get("id").IsString() ? record.marks.Get("id").AsString() : record.path;
  const std::size_t length = Text::Length(id);
  if (length > static_cast<std::size_t>(IdMax)) {
    problem = Conf::Problem("exporter.id_too_long", {{"path", Value::String(record.path)},
                                                     {"length", Value::Int(static_cast<std::int64_t>(length))},
                                                     {"limit", Value::Int(IdMax)}});
    return "";
  }
  if (!Check::Matches(Id, id)) {
    problem = Conf::Problem("exporter.id_invalid", {{"path", Value::String(record.path)}});
    return "";
  }
  return id;
}

Verdict Classify::Contrast(const Node& record, const ClassTable& table) {
  const Value& marks = record.marks;
  Verdict verdict;
  if (marks.Has("contrast")) {
    verdict.state = Verdict::Export;
    verdict.kind = marks.Get("contrast").AsString();
    return verdict;
  }
  if (Flag(marks, "decor")) {
    verdict.state = Verdict::Export;
    verdict.kind = "exempt";
    return verdict;
  }
  const std::string found = Lookup(table.contrast, record.classes, table.plain);
  if (found == Verdict::Structure) {
    verdict.state = Verdict::Structure;
    return verdict;
  }
  if (found != "text" || !record.text.has_value()) return verdict;
  // A disabled control is `exempt` (docs/ui-contrast.md 8.7 step 1): not judged, and said as assumed.
  verdict.state = Verdict::Export;
  verdict.kind = record.disabled ? "exempt" : "text";
  verdict.assumed = true;
  return verdict;
}

Verdict Classify::Layout(const Node& record, const ClassTable& table) {
  const Value& marks = record.marks;
  const std::string found = Lookup(table.layout, record.classes, table.plain);
  Verdict verdict;
  std::string kind;
  bool assumed = false;
  if (Flag(marks, "decor")) {
    kind = "decor";
  } else if (marks.Has("layout")) {
    kind = marks.Get("layout").AsString();
  } else if (found != Verdict::Structure && found != Verdict::Unmarked) {
    kind = found;
    assumed = true;
  } else if (found == Verdict::Structure && record.clips) {
    kind = "container";
    assumed = true;
  } else if (found == Verdict::Structure) {
    verdict.state = Verdict::Structure;
    return verdict;
  } else {
    return verdict;
  }
  bool interactive = false;
  if (marks.Has("interactive")) {
    interactive = marks.Get("interactive").AsBool();
  } else if (kind != "decor") {
    if (found != kind && !(found == Verdict::Structure && kind == "container")) return verdict;
    interactive = kind == "button" && !record.disabled;
    assumed = true;
  }
  verdict.state = Verdict::Export;
  verdict.kind = kind;
  verdict.interactive = interactive;
  verdict.assumed = assumed;
  return verdict;
}

}  // namespace exporters
}  // namespace shipcheck
