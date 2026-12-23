#include "Core/Build/Builder.h"

#include <algorithm>
#include <filesystem>
#include <set>

#include "Core/Build/Notes.h"
#include "Core/Build/Pattern.h"
#include "Core/Build/Walk.h"
#include "Core/Capture/Session.h"
#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Formats/Manifest.h"
#include "Core/Hash.h"
#include "Core/Path.h"
#include "Core/Sink.h"

namespace shipcheck {
namespace exporters {

namespace {

bool InNames(const Names& names, const std::string& key) { return std::find(names.begin(), names.end(), key) != names.end(); }

const Value& Items(const Value& config, std::string_view key) {
  static const Value none = Value::Array();
  return config.Has(key) ? config.Get(key) : none;
}

std::vector<std::string> Strings(const Value& config, std::string_view key) {
  std::vector<std::string> list;
  const Value& items = Items(config, key);
  for (std::size_t i = 0; i < items.Size(); i++) list.push_back(items.At(i).AsString());
  return list;
}

BuildResult Failed(std::vector<Value> problems, const Notes& notes) {
  BuildResult result;
  result.problems = std::move(problems);
  result.notes = notes.All();
  return result;
}

Value Problem(std::string_view code, std::string_view name, Value value) { return Conf::Problem(code, {{std::string(name), std::move(value)}}); }

bool LabelsOk(const Value& labels) {
  for (const std::string& key : labels.Keys()) {
    if (!InNames(Builder::Labels, key) || !labels.Get(key).IsString()) return false;
  }
  return true;
}

bool Typed(const std::string& key, const Value& value) {
  if (key == "build") return value.IsObject() && LabelsOk(value);
  if (key == "signature") return value.IsString() && Check::Printable(value.AsString());
  if (key == "unexpected_report") return value.IsBool();
  return value.IsInt() && value.AsInt() >= 1 && (key != "max_files" || value.AsInt() <= Manifest::MaxFiles);
}

// A normalised relative path of the settings (docs/manifest.md 3.6).
bool PathOk(const Value& value) {
  return value.IsString() && Manifest::Normalized(value.AsString()) && Text::Length(value.AsString()) <= static_cast<std::size_t>(Manifest::MaxPath);
}

// An object of the allowed members only, with a valid `match` pattern.
bool Members(const Value& value, const Names& allowed) {
  if (!value.IsObject()) return false;
  for (const std::string& key : value.Keys()) {
    if (!InNames(allowed, key)) return false;
  }
  return Pattern::Valid(value.Get("match"));
}

// A rule: the allowed members, a valid `match` pattern, a group in its grammar, booleans.
bool RuleOk(const Value& value) {
  if (!Members(value, Builder::Rule)) return false;
  if (value.Has("group") && (!value.Get("group").IsString() || !Check::Matches(Manifest::Group, value.Get("group").AsString()))) return false;
  for (const char* flag : {"critical", "required"}) {
    if (value.Has(flag) && !value.Get(flag).IsBool()) return false;
  }
  return true;
}

bool ReferenceOk(const Value& value) {
  if (!Members(value, Builder::Reference)) return false;
  const Value& paths = value.Get("paths");
  if (!paths.IsArray() || paths.Size() == 0 || paths.Size() > static_cast<std::size_t>(Builder::MaxEntries)) return false;
  for (std::size_t i = 0; i < paths.Size(); i++) {
    if (!PathOk(paths.At(i))) return false;
  }
  return true;
}

// The first member of the config that is wrong, "" when it is right.
std::string CheckConfig(const Value& config) {
  for (const std::string& key : config.Keys()) {
    if (!InNames(Builder::Keys, key)) return key;
  }
  if (!config.Get("root").IsString() || !Sink::IsAbsolute(config.Get("root").AsString())) return "root";
  for (const char* key : {"build", "signature", "max_files", "chunk", "unexpected_report"}) {
    if (config.Has(key) && !Typed(key, config.Get(key))) return key;
  }
  for (const char* key : {"rules", "list", "ignore", "references"}) {
    if (!config.Has(key)) continue;
    const Value& items = config.Get(key);
    if (!items.IsArray() || items.Size() > static_cast<std::size_t>(Builder::MaxEntries)) return key;
  }
  const Value& rules = Items(config, "rules");
  for (std::size_t i = 0; i < rules.Size(); i++) {
    if (!RuleOk(rules.At(i))) return "rules";
  }
  const Value& list = Items(config, "list");
  for (std::size_t i = 0; i < list.Size(); i++) {
    if (!Pattern::Valid(list.At(i))) return "list";
  }
  const Value& ignore = Items(config, "ignore");
  for (std::size_t i = 0; i < ignore.Size(); i++) {
    if (!PathOk(ignore.At(i))) return "ignore";
  }
  if (config.Has("unexpected_report") && config.Get("unexpected_report").AsBool() && list.Size() > 0) return "unexpected_report";
  const Value& references = Items(config, "references");
  for (std::size_t i = 0; i < references.Size(); i++) {
    if (!ReferenceOk(references.At(i))) return "references";
  }
  return "";
}

// One entry per listed path, with the members the rules gave it (the last matching rule wins each).
Value Entries(const std::vector<std::string>& paths, const Value& rules, Notes& notes) {
  std::vector<bool> used(rules.Size(), false);
  Value files = Value::Array();
  for (const std::string& path : paths) {
    Value file = Value::Object();
    file.Set("path", Value::String(path));
    for (std::size_t i = 0; i < rules.Size(); i++) {
      const Value& rule = rules.At(i);
      if (!Pattern::Matches(rule.Get("match").AsString(), path)) continue;
      used[i] = true;
      for (const char* key : {"group", "critical", "required"}) {
        if (rule.Has(key)) file.Set(key, rule.Get(key));
      }
    }
    files.Push(std::move(file));
  }
  for (std::size_t i = 0; i < rules.Size(); i++) {
    if (!used[i]) notes.Note("exporter.pattern_unmatched", "pattern", rules.At(i).Get("match").AsString());
  }
  return files;
}

// Adds the declared references to the files they match. Returns true and sets `problem` for a manifest that would hold
// more references than the format allows (stopped before the memory is spent, not after).
bool References(const std::vector<std::string>& paths, Value& files, const Value& references, Notes& notes, Value& problem) {
  std::int64_t total = 0;
  std::vector<bool> used(references.Size(), false);
  for (std::size_t at = 0; at < files.Size(); at++) {
    for (std::size_t i = 0; i < references.Size(); i++) {
      const Value& reference = references.At(i);
      if (!Pattern::Matches(reference.Get("match").AsString(), paths[at])) continue;
      used[i] = true;
      const Value& targets = reference.Get("paths");
      total += static_cast<std::int64_t>(targets.Size());
      if (total > Manifest::MaxAllReferences) {
        problem = Conf::Problem(Problems::Code, {{"problem", Value::String("too_many_items")}, {"pointer", Value::String("/files/" + Text::Str(static_cast<std::int64_t>(at)) + "/references")}});
        return true;
      }
      Value& file = files.At(at);
      if (!file.Has("references")) file.Set("references", Value::Array());
      Value* list = file.Find("references");
      for (std::size_t t = 0; t < targets.Size(); t++) list->Push(targets.At(t));
    }
  }
  for (std::size_t i = 0; i < references.Size(); i++) {
    if (!used[i]) notes.Note("exporter.pattern_unmatched", "pattern", references.At(i).Get("match").AsString());
  }
  return false;
}

// The first reference whose target is in neither the walked build folder nor the manifest's own path, with the number
// of such references; false when every one exists. The check is against the folder, never against the list of listed
// files (docs/manifest.md 3.5).
bool Missing(const std::vector<std::string>& paths, const Value& files, const std::set<std::string>& found, Value& problem) {
  bool any = false;
  std::int64_t count = 0;
  for (std::size_t at = 0; at < files.Size(); at++) {
    const Value& targets = files.At(at).Get("references");
    for (std::size_t t = 0; t < targets.Size(); t++) {
      const std::string& target = targets.At(t).AsString();
      if (target == Manifest::Name || found.count(target) != 0) continue;
      count++;
      if (!any) {
        any = true;
        problem = Conf::Problem("exporter.reference_missing", {{"file", Value::String(paths[at])}, {"target", Value::String(target)}, {"count", Value::Int(0)}});
      }
    }
  }
  if (any) problem.Set("count", Value::Int(count));
  return any;
}

// The members the format has a default for are left out when they equal it.
void Defaults(Value& file) {
  if (file.Has("group") && file.Get("group").AsString() == Builder::DefaultGroup) file.Erase("group");
  if (file.Has("critical") && !file.Get("critical").AsBool()) file.Erase("critical");
  if (file.Has("required") && file.Get("required").AsBool()) file.Erase("required");
}

// Size and SHA-256 of every listed file, streamed. Returns true and sets `problem` for the first unreadable one.
bool HashAll(std::string_view root, const std::vector<std::string>& paths, Value& files, std::size_t chunk, Value& problem) {
  for (std::size_t at = 0; at < files.Size(); at++) {
    const Hash::FileHash digest = Hash::FileSha256(Sink::Join(root, paths[at]), chunk);
    if (!digest.ok) {
      problem = Problem("exporter.file_unreadable", "path", Value::String(paths[at]));
      return true;
    }
    Value& file = files.At(at);
    file.Set("size", Value::Int(digest.size));
    file.Set("sha256", Value::String(digest.sha256));
    Defaults(file);
  }
  return false;
}

// The labels of `build`: control characters removed and cut to the member's own length (a label may be altered where an
// id may not), an empty one left out; a platform outside its grammar left out, and said.
Value BuildLabels(const Value& labels, Notes& notes) {
  Value build = Value::Object();
  const std::string name = Check::CleanLabel(labels.Has("name") ? labels.Get("name").AsString() : "", Check::LabelMax);
  if (!name.empty()) build.Set("name", Value::String(name));
  const std::string version = Check::CleanLabel(labels.Has("version") ? labels.Get("version").AsString() : "", Manifest::VersionMax);
  if (!version.empty()) build.Set("version", Value::String(version));
  const std::string platform = labels.Has("platform") ? labels.Get("platform").AsString() : "";
  if (!platform.empty()) {
    if (Check::Matches(Manifest::Platform, platform)) {
      build.Set("platform", Value::String(platform));
    } else {
      notes.Note("exporter.platform_omitted", "platform", Text::Left(platform, 64));
    }
  }
  return build;
}

Value ModelOf(const Value& config, Value files, Notes& notes) {
  Value model = Value::Object();
  model.Set("files", std::move(files));
  const std::string signature = config.Has("signature") ? config.Get("signature").AsString() : Exporter::Signature();
  if (!signature.empty()) model.Set(Check::ExporterMember, Value::String(signature));
  const Value build = BuildLabels(config.Get("build").IsObject() ? config.Get("build") : Value::Object(), notes);
  if (build.Size() > 0) model.Set("build", build);
  const Value& ignore = Items(config, "ignore");
  const bool report = config.Has("unexpected_report") && config.Get("unexpected_report").AsBool();
  if (report || ignore.Size() > 0) {
    Value unexpected = Value::Object();
    unexpected.Set("report", Value::Bool(report));
    if (ignore.Size() > 0) unexpected.Set("ignore", ignore);
    model.Set("unexpected", std::move(unexpected));
  }
  return model;
}

}  // namespace

BuildResult Builder::Build(const Value& config) {
  Notes notes;
  const std::string bad = CheckConfig(config);
  if (!bad.empty()) return Failed({Problem("exporter.config_invalid", "key", Value::String(bad))}, notes);
  const std::string root = config.Get("root").AsString();
  std::error_code ec;
  if (!std::filesystem::is_directory(Path::From(root), ec)) return Failed({Problem("exporter.build_folder_missing", "folder", Value::String(root))}, notes);
  const Value& rules = Items(config, "rules");
  const Value& references = Items(config, "references");
  std::set<std::string> targets;
  for (std::size_t i = 0; i < references.Size(); i++) {
    const Value& paths = references.At(i).Get("paths");
    for (std::size_t t = 0; t < paths.Size(); t++) targets.insert(paths.At(t).AsString());
  }
  const std::vector<std::string> list = Strings(config, "list");
  const std::int64_t limit = config.Has("max_files") ? config.Get("max_files").AsInt() : Manifest::MaxFiles;
  const WalkResult walk = Walk::Run(root, Strings(config, "ignore"), list, targets, limit, notes);
  if (!walk.ok) return Failed(walk.problems, notes);
  for (std::size_t i = 0; i < list.size(); i++) {
    if (!walk.hits[i]) notes.Note("exporter.pattern_unmatched", "pattern", list[i]);
  }
  Value files = Entries(walk.paths, rules, notes);
  Value problem;
  if (References(walk.paths, files, references, notes, problem)) return Failed({problem}, notes);
  if (Missing(walk.paths, files, walk.found, problem)) return Failed({problem}, notes);
  const std::size_t chunk = config.Has("chunk") ? static_cast<std::size_t>(config.Get("chunk").AsInt()) : Hash::Chunk;
  if (HashAll(root, walk.paths, files, chunk, problem)) return Failed({problem}, notes);
  std::int64_t bytes = 0;
  for (std::size_t i = 0; i < files.Size(); i++) bytes += files.At(i).Get("size").AsInt();
  const std::int64_t listed = static_cast<std::int64_t>(files.Size());
  Value model = ModelOf(config, std::move(files), notes);
  const std::vector<Value> invalid = Manifest::Validate(model);
  if (!invalid.empty()) return Failed(invalid, notes);
  BuildResult result;
  result.ok = true;
  result.model = std::move(model);
  result.notes = notes.All();
  result.summary.Set("walked", Value::Int(walk.walked));
  result.summary.Set("listed", Value::Int(listed));
  result.summary.Set("ignored", Value::Int(walk.ignored));
  result.summary.Set("unlisted", Value::Int(walk.unlisted));
  result.summary.Set("bytes", Value::Int(bytes));
  return result;
}

BuildResult Builder::Write(const Value& config) {
  BuildResult built = Build(config);
  if (!built.ok) return built;
  const Result written = Exporter::Write("manifest", built.model, config.Get("root").AsString());
  built.ok = written.ok;
  built.path = written.path;
  built.problems = written.problems;
  return built;
}

}  // namespace exporters
}  // namespace shipcheck
