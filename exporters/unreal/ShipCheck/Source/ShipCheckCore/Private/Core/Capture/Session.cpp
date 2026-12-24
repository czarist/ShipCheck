#include "Core/Capture/Session.h"

#include <algorithm>
#include <filesystem>
#include <system_error>

#include "Core/Capture/Guard.h"
#include "Core/Capture/Spool.h"
#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Path.h"
#include "Core/Sink.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

bool Conf::Bool(const Value& config, std::string_view key, bool fallback) {
  return config.Has(key) && config.Get(key).IsBool() ? config.Get(key).AsBool() : fallback;
}

std::string Conf::Str(const Value& config, std::string_view key, const std::string& fallback) {
  return config.Has(key) && config.Get(key).IsString() ? config.Get(key).AsString() : fallback;
}

bool Conf::Int(const Value& config, std::string_view key, std::int64_t fallback, std::int64_t& value) {
  if (!config.Has(key)) {
    value = fallback;
    return true;
  }
  if (!config.Get(key).IsInt()) return false;
  value = config.Get(key).AsInt();
  return true;
}

Value Conf::Problem(std::string_view code, std::vector<std::pair<std::string, Value>> members) {
  Value problem = Value::Object();
  problem.Set("code", Value::String(std::string(code)));
  for (auto& member : members) problem.Set(member.first, std::move(member.second));
  return problem;
}

Value Conf::Invalid(std::string_view key) { return Problem("exporter.config_invalid", {{"key", Value::String(std::string(key))}}); }

std::vector<Value> Conf::One(Value problem) {
  std::vector<Value> list;
  list.push_back(std::move(problem));
  return list;
}

std::vector<Value> Session::Begin(const Value& config, int defaultSegments) {
  if (state == Running) return Conf::One(Conf::Problem("exporter.capture_already_running"));
  std::vector<Value> problems = Guard::Decide(Conf::Bool(config, "requested", false), Conf::Bool(config, "debug_build", false),
                                              Conf::Bool(config, "allow_release", false));
  if (!problems.empty()) return problems;
  folder = Conf::Str(config, "folder", "");
  stem = Conf::Str(config, "stem", "");
  std::error_code ignoredError;
  if (!Sink::IsAbsolute(folder) || !std::filesystem::is_directory(Path::From(folder), ignoredError)) {
    return Conf::One(Conf::Problem("exporter.destination_missing", {{"folder", Value::String(folder)}}));
  }
  if (!Check::Matches(Sink::Stem, stem)) {
    return Conf::One(Conf::Problem("exporter.name_invalid", {{"stem", Value::String(stem)}, {"suffix", Value::String("")}}));
  }
  std::int64_t segments = 0;
  if (!Conf::Int(config, "max_segments", defaultSegments, segments) || segments < 1 || segments > Sink::MaxSerial) {
    return Conf::One(Conf::Invalid("max_segments"));
  }
  maxSegments = static_cast<int>(segments);
  const bool signatureGiven = config.Has("signature");
  const bool signatureText = !signatureGiven || config.Get("signature").IsString();
  signature = signatureGiven ? (signatureText ? config.Get("signature").AsString() : "") : Exporter::Signature();
  if (!signatureText || (!signature.empty() && !Check::Printable(signature))) return Conf::One(Conf::Invalid("signature"));
  files.clear();
  ignored = 0;
  notes_.clear();
  if (Conf::Bool(config, "discard_stale", true)) DiscardStale();
  state = Running;
  return {};
}

// The documented rule for what a killed process leaves: every spool file of ours in the capture folder is deleted at the
// next start, and said (`exporter.spool_discarded`). One capture runs per folder at a time.
void Session::DiscardStale() {
  std::vector<std::string> names;
  std::error_code ignoredError;
  for (const auto& entry : std::filesystem::directory_iterator(Path::From(folder), ignoredError)) {
    if (entry.is_regular_file(ignoredError)) names.push_back(Path::ToUtf8(entry.path().filename()));
  }
  std::sort(names.begin(), names.end());
  const std::string_view suffix = Spool::Suffix;
  for (const std::string& name : names) {
    if (name.size() < suffix.size() || name.compare(name.size() - suffix.size(), suffix.size(), suffix) != 0 || !Check::Matches(Stale, name)) continue;
    if (std::filesystem::remove(Path::From(Sink::Join(folder, name)), ignoredError)) Note("exporter.spool_discarded", "name", name);
  }
}

std::string Session::SpoolPath(std::string_view kind) const { return Sink::Join(folder, stem + "." + std::string(kind) + Spool::Suffix); }

Result Session::WriteSeries(std::string_view suffix, std::string_view data) const {
  return writer ? writer(folder, stem, suffix, data) : Sink::WriteSeries(folder, stem, suffix, data);
}

void Session::Note(std::string_view code, std::string_view name, std::string_view value, std::int64_t times) {
  auto group = std::find_if(notes_.begin(), notes_.end(), [&](const Group& g) { return g.code == code; });
  if (group == notes_.end()) {
    notes_.push_back({std::string(code), {}});
    group = notes_.end() - 1;
  }
  for (auto& entry : group->entries) {
    if (entry.first == value) {
      Value* count = entry.second.Find("count");
      *count = Value::Int(count->AsInt() + times);
      return;
    }
  }
  Value entry = Value::Object();
  entry.Set("code", Value::String(std::string(code)));
  entry.Set("count", Value::Int(times));
  if (!name.empty()) entry.Set(std::string(name), Value::String(std::string(value)));
  group->entries.emplace_back(std::string(value), std::move(entry));
}

std::vector<Value> Session::Notes() const {
  std::vector<Value> all;
  for (const Group& group : notes_) {
    for (const auto& entry : group.entries) all.push_back(entry.second);
  }
  return all;
}

bool Session::MayWrite() const { return static_cast<int>(files.size()) < maxSegments; }

void Session::Exhaust() {
  state = Exhausted;
  Note("exporter.segments_exhausted", "max", std::to_string(maxSegments));
}

void Session::Fail(const Value& problem) { FailAll({problem}); }

void Session::FailAll(const std::vector<Value>& problems) {
  state = Failed;
  for (const Value& problem : problems) Record(problem);
}

void Session::Record(const Value& problem) {
  const std::string code = problem.Get("code").AsString();
  auto group = std::find_if(notes_.begin(), notes_.end(), [&](const Group& g) { return g.code == code; });
  if (group == notes_.end()) {
    notes_.push_back({code, {}});
    group = notes_.end() - 1;
  }
  std::vector<std::string> names;
  for (const std::string& name : problem.Keys()) {
    if (name != "code") names.push_back(name);
  }
  std::sort(names.begin(), names.end());
  std::string key;
  for (const std::string& name : names) key += name + "=" + Text::Str(problem.Get(name)) + ";";
  for (auto& entry : group->entries) {
    if (entry.first == key) {
      Value* count = entry.second.Find("count");
      *count = Value::Int(count->AsInt() + 1);
      return;
    }
  }
  Value entry = Value::Object();
  entry.Set("code", Value::String(code));
  entry.Set("count", Value::Int(1));
  for (const std::string& name : names) entry.Set(name, problem.Get(name));
  group->entries.emplace_back(key, std::move(entry));
}

void Session::NoteQueueFull(std::int64_t dropped) {
  if (dropped > 0) Note("exporter.event_dropped", "reason", "queue_full", dropped);
}

Summary Session::Summarize() const { return {state, files, ignored, Notes()}; }

}  // namespace exporters
}  // namespace shipcheck
