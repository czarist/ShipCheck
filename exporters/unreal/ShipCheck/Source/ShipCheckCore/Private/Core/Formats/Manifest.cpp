#include "Core/Formats/Manifest.h"

#include <unordered_set>

#include "Core/Check.h"

namespace shipcheck {
namespace exporters {

namespace {

void BuildCheck(Problems& report, const Value& value) {
  if (!Check::Object(report, value, "/build", {"name", "version", "platform"}, {})) return;
  if (value.Has("name")) Check::Label(report, value.Get("name"), "/build/name", Check::LabelMax);
  if (value.Has("version")) Check::Label(report, value.Get("version"), "/build/version", Manifest::VersionMax);
  if (value.Has("platform")) Check::Token(report, value.Get("platform"), "/build/platform", Manifest::Platform);
}

void Unexpected(Problems& report, const Value& value, std::size_t prefix) {
  if (!Check::Object(report, value, "/unexpected", {"report", "ignore"}, {})) return;
  if (value.Has("report")) Check::Boolean(report, value.Get("report"), "/unexpected/report");
  if (value.Has("ignore") && Check::Array(report, value.Get("ignore"), "/unexpected/ignore", 0, Manifest::MaxIgnore)) {
    const Value& ignore = value.Get("ignore");
    for (std::size_t i = 0; i < ignore.Size(); i++) Manifest::Path(report, ignore.At(i), Problems::At("/unexpected/ignore", i), prefix);
  }
}

void Members(Problems& report, const Value& file, const std::string& at, std::unordered_set<std::string>& groups) {
  if (file.Has("size")) Check::Integer(report, file.Get("size"), at + "/size", 0, Check::MaxSafe);
  if (file.Has("sha256")) Check::Token(report, file.Get("sha256"), at + "/sha256", Manifest::Sha256);
  for (const char* key : {"required", "critical"}) {
    if (file.Has(key)) Check::Boolean(report, file.Get(key), at + "/" + key);
  }
  if (file.Has("group") && Check::Token(report, file.Get("group"), at + "/group", Manifest::Group)) {
    groups.insert(file.Get("group").AsString());
    if (groups.size() == static_cast<std::size_t>(Manifest::MaxGroups) + 1) report.Add("too_many_items", at + "/group");
  }
}

// One `references` list: at most 1000, at most 500000 in the manifest, no path twice. Returns the total.
std::int64_t References(Problems& report, const Value& value, const std::string& pointer, std::size_t prefix, std::int64_t total) {
  if (!Check::Array(report, value, pointer, 0, Manifest::MaxReferences)) return total;
  const std::int64_t count = static_cast<std::int64_t>(value.Size());
  if (total + count > Manifest::MaxAllReferences) {
    report.Add("too_many_items", pointer);
    return total + count;
  }
  std::unordered_set<std::string> seen;
  for (std::size_t r = 0; r < value.Size(); r++) {
    const std::string at = Problems::At(pointer, r);
    if (Manifest::Path(report, value.At(r), at, prefix)) Check::Unique(report, seen, value.At(r).AsString(), at, "duplicate_path");
  }
  return total + count;
}

}  // namespace

std::vector<Value> Manifest::Validate(const Value& model, std::size_t prefix) {
  Problems report;
  if (!model.IsObject()) {
    report.Add("wrong_type", "");
    return report.Items();
  }
  Check::Header(report, model, Format);
  Check::Object(report, model, "", Top, {"files"});
  if (!Check::Present(model, {"files"})) return report.Items();
  if (model.Has("build")) BuildCheck(report, model.Get("build"));
  if (model.Has("unexpected")) Unexpected(report, model.Get("unexpected"), prefix);
  const Value& files = model.Get("files");
  if (!Check::Array(report, files, "/files", 0, MaxFiles)) return report.Items();
  std::unordered_set<std::string> paths;
  std::unordered_set<std::string> groups;
  std::int64_t references = 0;
  for (std::size_t f = 0; f < files.Size(); f++) {
    if (report.Full()) break;
    const std::string at = Problems::At("/files", f);
    if (!Check::Object(report, files.At(f), at, File, {"path"})) continue;
    const Value& file = files.At(f);
    if (Path(report, file.Get("path"), at + "/path", prefix)) {
      if (file.Get("path").AsString() == Name) report.Add("invalid_value", at + "/path");
      Check::Unique(report, paths, file.Get("path").AsString(), at + "/path", "duplicate_path");
    }
    Members(report, file, at, groups);
    if (file.Has("references")) references = References(report, file.Get("references"), at + "/references", prefix, references);
  }
  return report.Items();
}

bool Manifest::Path(Problems& report, const Value& value, std::string_view pointer, std::size_t prefix) {
  if (!value.IsString()) {
    report.Add("wrong_type", pointer);
    return false;
  }
  if (!Normalized(value.AsString()) || prefix + Text::Length(value.AsString()) > static_cast<std::size_t>(MaxPath)) {
    report.Add("invalid_path", pointer);
    return false;
  }
  return true;
}

bool Manifest::Normalized(std::string_view text) {
  if (text.empty() || text.find('\\') != std::string_view::npos || !Check::Printable(text)) return false;
  std::size_t start = 0;
  while (true) {
    const std::size_t slash = text.find('/', start);
    const std::string_view segment = text.substr(start, slash == std::string_view::npos ? std::string_view::npos : slash - start);
    if (segment.empty() || segment == "." || segment == "..") return false;
    if (slash == std::string_view::npos) return true;
    start = slash + 1;
  }
}

std::string Manifest::Write(const Value& model) {
  std::string out = std::string("{\n  \"format\": \"") + Format + "\",\n  \"formatVersion\": 1,\n";
  if (model.Has(Check::ExporterMember)) out += "  \"x-exporter\": " + Text::Quote(model.Get(Check::ExporterMember).AsString()) + ",\n";
  const Value& build = model.Get("build");
  if (build.IsObject() && build.Size() > 0) out += "  \"build\": " + Text::Spaced(build, {"name", "version", "platform"}) + ",\n";
  const Value& unexpected = model.Get("unexpected");
  if (unexpected.IsObject() && unexpected.Size() > 0) {
    Raw raw;
    if (unexpected.Has("ignore")) raw["ignore"] = Text::Strings(unexpected.Get("ignore"));
    out += "  \"unexpected\": " + Text::Spaced(unexpected, {"report", "ignore"}, raw) + ",\n";
  }
  std::vector<std::string> lines;
  const Value& files = model.Get("files");
  for (std::size_t i = 0; i < files.Size(); i++) {
    const Value& file = files.At(i);
    Raw raw;
    if (file.Has("references")) raw["references"] = Text::Strings(file.Get("references"));
    lines.push_back("    " + Text::Spaced(file, File, raw));
  }
  out += "  \"files\": [\n" + Text::Block(lines) + "  ]\n}\n";
  return out;
}

}  // namespace exporters
}  // namespace shipcheck
