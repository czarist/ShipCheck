#include "Plain/Backend.h"

#include "Plain/Gate.h"
#if SHIPCHECK_CAPTURE

#include <utility>

#include "Core/Messages.h"
#include "Core/Text.h"
#include "Plain/SeamConfig.h"
#include "Plain/Switches.h"

namespace shipcheck {
namespace exporters {
namespace seam {

Backend::Backend(Host& host, std::string captureJson, bool allowRelease, Log log)
    : recorder_(host, allowRelease), settings_(std::move(captureJson)), log_(std::move(log)) {}

std::string Backend::Line(const Value& problem) { return Messages::Text(problem); }

std::vector<std::string> Backend::Say(const std::vector<Value>& problems) {
  std::vector<std::string> lines;
  for (const Value& problem : problems) {
    lines.push_back(Line(problem));
    log_("shipcheck: " + lines.back());
  }
  return lines;
}

bool Backend::Boot(const std::string& commandLine, bool autostart) {
  const SwitchArgs args = Guard::ParseSwitch(Switches::Translate(commandLine));
  Say(args.problems);
  if (!args.problems.empty()) return false;
  if (!args.requested && !autostart) return false;
  return Start(args).empty();
}

std::vector<std::string> Backend::Start(const std::string& optionsJson) {
  std::vector<Value> problems;
  Value options;
  if (!SeamConfig::Read(optionsJson, "options", options, problems)) return Say(problems);
  return Start(options);
}

std::vector<std::string> Backend::Start(const Value& options) {
  std::vector<Value> problems;
  Value settings;
  if (!SeamConfig::Read(settings_, "captureJson", settings, problems)) return Say(problems);
  problems = recorder_.Start(SeamConfig::Merge(settings, options));
  if (problems.empty()) log_("shipcheck: capture started");
  return Say(problems);
}

std::vector<std::string> Backend::Start(const SwitchArgs& args) {
  Value options = Value::Object();
  if (!args.folder.empty()) options.Set("folder", Value::String(args.folder));
  if (!args.stem.empty()) options.Set("stem", Value::String(args.stem));
  if (args.maxSegments > 0) options.Set("max_segments", Value::Int(args.maxSegments));
  if (!args.kinds.empty()) {
    Value kinds = Value::Array();
    for (const std::string& kind : args.kinds) kinds.Push(Value::String(kind));
    options.Set("kinds", kinds);
  }
  return Start(options);
}

std::vector<std::string> Backend::Stop() {
  if (!recorder_.Started()) return {};
  return Finish();
}

void Backend::Frame(std::int64_t t) {
  if (recorder_.Started() && !recorder_.Frame(t)) Finish();
}

std::vector<std::string> Backend::Finish() {
  const Summary summary = recorder_.Stop();
  for (const std::string& path : summary.files) {
    const std::size_t slash = path.find_last_of('/');
    log_("shipcheck: wrote " + (slash == std::string::npos ? path : path.substr(slash + 1)));
  }
  log_("shipcheck: " + Text::Str(static_cast<std::int64_t>(summary.files.size())) + " file(s) written, " + Text::Str(summary.ignored) + " row(s) ignored");
  return Say(summary.notes);
}

void Backend::NoteDropped(std::int64_t dropped) { recorder_.NoteQueueFull(dropped); }

void Backend::Apply(const Call& call) {
  switch (call.kind) {
    case Call::Kind::Cue:
      recorder_.Cue(call.t, call.a, call.direction);
      break;
    case Call::Kind::Visual:
      recorder_.Visual(call.t, call.a, call.direction);
      break;
    case Call::Kind::Counter:
      recorder_.Counter(call.a, call.value);
      break;
    case Call::Kind::Input:
      recorder_.InputValue(call.t, call.a, call.b, call.real);
      break;
    case Call::Kind::Applied:
      recorder_.RecordApplied(call.t, call.a, call.b, call.real);
      break;
    case Call::Kind::Scene:
      recorder_.MarkScene(call.t, call.a);
      break;
    case Call::Kind::Start:
      Start(call.a);
      break;
    case Call::Kind::Stop:
      Stop();
      break;
  }
}

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck

#endif  // SHIPCHECK_CAPTURE
