#include "Plain/Recorder.h"

#include "Plain/Gate.h"
#if SHIPCHECK_CAPTURE

#include <algorithm>
#include <filesystem>
#include <system_error>

#include "Core/Capture/Conversion.h"
#include "Core/Capture/Guard.h"
#include "Core/Path.h"
#include "Core/Sink.h"
#include "Plain/Tables.h"

namespace shipcheck {
namespace exporters {
namespace seam {

namespace {

constexpr std::int64_t kMicrosPerMilli = 1000;

bool Contains(const std::vector<std::string>& list, const std::string& item) { return std::find(list.begin(), list.end(), item) != list.end(); }

void Label(Value& into, const Value& from, const char* key) {
  if (from.Has(key)) into.Set(key, from.Get(key));
}

// The section `key` of the options (an object, or {} when absent) and the first member it must not have.
bool Section(const Value& options, const char* key, const Names& allowed, Value& section, std::vector<Value>& problems) {
  section = Value::Object();
  if (!options.Has(key)) return true;
  if (!options.Get(key).IsObject()) {
    problems = Conf::One(Conf::Invalid(key));
    return false;
  }
  section = options.Get(key);
  for (const std::string& name : section.Keys()) {
    if (std::find(allowed.begin(), allowed.end(), name) == allowed.end()) {
      problems = Conf::One(Conf::Invalid(std::string(key) + "." + name));
      return false;
    }
  }
  return true;
}

// The captures asked for, in the order of Guard::KindNames; empty when a name is not one or repeats.
std::vector<std::string> Wanted(const Value& options) {
  std::vector<std::string> asked;
  if (options.Has("kinds")) {
    if (!options.Get("kinds").IsArray()) return {};
    for (std::size_t i = 0; i < options.Get("kinds").Size(); i++) {
      if (!options.Get("kinds").At(i).IsString()) return {};
      asked.push_back(options.Get("kinds").At(i).AsString());
    }
  } else {
    asked.push_back("performance");
  }
  for (const std::string& kind : asked) {
    if (std::find(Guard::KindNames.begin(), Guard::KindNames.end(), kind) == Guard::KindNames.end()) return {};
  }
  std::vector<std::string> wanted;
  for (const std::string_view kind : Guard::KindNames) {
    if (Contains(asked, std::string(kind))) wanted.emplace_back(kind);
  }
  return wanted.size() == asked.size() ? wanted : std::vector<std::string>{};
}

}  // namespace

Session& Recorder::SessionOf(const std::string& kind) {
  if (kind == "stability") return stability.session;
  if (kind == "input") return recording.session;
  if (kind == "audio") return audio.session;
  return perf.session;
}

bool Recorder::Has(const char* kind) const { return Contains(kinds_, kind); }

bool Recorder::Running() const {
  for (const std::string& kind : kinds_) {
    if (const_cast<Recorder*>(this)->SessionOf(kind).state == Session::Running) return true;
  }
  return false;
}

std::vector<Value> Recorder::Start(const Value& options) {
  if (Started() && Running()) return Conf::One(Conf::Problem("exporter.capture_already_running"));
  kinds_.clear();
  for (const std::string& key : options.Keys()) {
    if (std::find(Keys.begin(), Keys.end(), key) == Keys.end()) return Conf::One(Conf::Invalid(key));
  }
  const std::vector<std::string> wanted = Wanted(options);
  if (wanted.empty()) return Conf::One(Conf::Invalid("kinds"));
  std::int64_t segments = 0;
  if (options.Has("max_segments")) {
    if (!Conf::Int(options, "max_segments", 0, segments) || segments < 1 || segments > Sink::MaxSerial) return Conf::One(Conf::Invalid("max_segments"));
  }
  const Value& relative = options.Has("folder") ? options.Get("folder") : options.Has("output_folder") ? options.Get("output_folder") : Value::String(DefaultFolder);
  if (!relative.IsString()) return Conf::One(Conf::Invalid("folder"));
  // The release guard answers before anything is created: a blocked start leaves no folder behind.
  const std::vector<Value> refused = Guard::Decide(true, host_.DebugBuild(), allowRelease_);
  if (!refused.empty()) return refused;
  const Result inside = Sink::Inside(host_.DataFolder(), relative.AsString());
  if (!inside.ok) return inside.problems;
  if (options.Has("stem") && !options.Get("stem").IsString()) return Conf::One(Conf::Invalid("stem"));
  if (options.Has("session_name") && !options.Get("session_name").IsString()) return Conf::One(Conf::Invalid("session_name"));
  for (const char* section : {"stability", "input", "audio"}) {
    if (options.Has(section) && !options.Get(section).IsObject()) return Conf::One(Conf::Invalid(section));
  }
  std::error_code error;
  std::filesystem::create_directories(Path::From(inside.path), error);
  if (error) return Conf::One(Conf::Problem("exporter.destination_missing", {{"folder", Value::String(inside.path)}}));
  const std::string stem = options.Has("stem") ? options.Get("stem").AsString()
                                               : (options.Has("session_name") ? options.Get("session_name").AsString() : std::string(DefaultName)) + "-" + host_.Stamp();
  Value basis = Value::Object();
  basis.Set("requested", Value::Bool(true));
  basis.Set("debug_build", Value::Bool(host_.DebugBuild()));
  basis.Set("allow_release", Value::Bool(allowRelease_));
  basis.Set("folder", Value::String(inside.path));
  basis.Set("stem", Value::String(stem));
  if (segments > 0) basis.Set("max_segments", Value::Int(segments));
  std::vector<std::string> started;
  for (const std::string& kind : wanted) {
    std::vector<Value> problems = StartKind(kind, options, basis);
    if (!problems.empty()) {
      for (const std::string& earlier : started) CaptureStop(earlier);
      return problems;
    }
    started.push_back(kind);
    basis.Set("discard_stale", Value::Bool(false));  // the first capture cleared the folder; the others' spool files are live
  }
  kinds_ = started;
  scene_.clear();
  haveLast_ = false;
  custom_.clear();
  return {};
}

std::vector<Value> Recorder::StartKind(const std::string& kind, const Value& options, Value config) {
  if (kind == "stability") return StartStability(options, std::move(config));
  if (kind == "input") return StartInput(options, std::move(config));
  if (kind == "audio") return StartAudio(options, std::move(config));
  Value metrics = Value::Array();
  metrics.Push(Value::String(PerfCapture::Memory));  // no per-frame draw-call counter is read: left out, never faked
  config.Set("metrics", metrics);
  config.Set("scenes", options.Has("scenes") ? options.Get("scenes") : Value::Object());
  config.Set("budget", options.Has("budget") ? options.Get("budget") : Value::Object());
  Label(config, options, "name");
  Label(config, options, "hardware");
  config.Set("engine", Value::String(host_.Engine()));
  return perf.Start(config);
}

std::vector<Value> Recorder::StartStability(const Value& options, Value config) {
  Value given;
  std::vector<Value> bad;
  static const Names allowed = {"resources", "interval_ms", "warmup_ms", "name", "build"};
  if (!Section(options, "stability", allowed, given, bad)) return bad;
  const CounterSet parsed = Counters::Parse(given.Get("resources"), Tables::Counters());
  if (!parsed.ok) return parsed.problems;
  Value resources = Value::Array();
  for (const Value& resource : parsed.resources) resources.Push(resource);
  config.Set("resources", resources);
  Label(config, given, "interval_ms");
  Label(config, given, "warmup_ms");
  Label(config, given, "name");
  Label(config, given, "build");
  config.Set("engine", Value::String(host_.Engine()));
  std::vector<Value> problems = stability.Start(config);
  if (!problems.empty()) return problems;
  ids_.clear();
  for (const Value& resource : parsed.resources) ids_.push_back(resource.Get("id").AsString());
  sources_ = parsed.sources;
  return problems;
}

std::vector<Value> Recorder::StartInput(const Value& options, Value config) {
  Value given;
  std::vector<Value> bad;
  static const Names allowed = {"devices", "name", "profile"};
  if (!Section(options, "input", allowed, given, bad)) return bad;
  const InputMap map = InputMapping::Parse(given.Get("devices"), Tables::Inputs());
  if (!map.ok) return map.problems;
  if (!map.sources.empty() && !host_.RawInput()) {
    return Conf::One(Conf::Problem("exporter.input_mapping_invalid",
                                   {{"device", Value::String("")}, {"control", Value::String("")}, {"reason", Value::String("source_unavailable")}}));
  }
  Value pairs = Value::Array();
  std::vector<std::string> types;
  for (const AppliedSpec& spec : map.applied) {
    Value pair = Value::Array();
    pair.Push(Value::Int(spec.device));
    pair.Push(Value::Int(spec.control));
    pairs.Push(pair);
    const Value& controls = map.devices[static_cast<std::size_t>(spec.device)].Get("controls");
    types.push_back(controls.At(static_cast<std::size_t>(spec.control)).Get("type").AsString());
  }
  Value devices = Value::Array();
  for (const Value& device : map.devices) devices.Push(device);
  config.Set("devices", devices);
  config.Set("applied", pairs);
  Label(config, given, "name");
  Label(config, given, "profile");
  std::vector<Value> problems = recording.Start(config);
  if (!problems.empty()) return problems;
  rawSources_ = map.sources;
  applied_ = map.applied;
  appliedTypes_ = types;
  names_ = map.names;
  recording.Begin(host_.Now());
  return problems;
}

std::vector<Value> Recorder::StartAudio(const Value& options, Value config) {
  Value given;
  std::vector<Value> bad;
  static const Names allowed = {"cues", "visuals", "window_ms", "name", "build"};
  if (!Section(options, "audio", allowed, given, bad)) return bad;
  Label(config, given, "cues");
  Label(config, given, "visuals");
  Label(config, given, "window_ms");
  Label(config, given, "name");
  Label(config, given, "build");
  config.Set("engine", Value::String(host_.Engine()));
  return audio.Start(config);
}

bool Recorder::Frame(std::int64_t t) {
  if (kinds_.empty()) return false;
  if (Has("performance")) {
    const std::string path = host_.MapPath();
    if (!path.empty() && path != scene_) {
      scene_ = path;
      perf.Scene(t, path);
    }
    // The wall clock between two ends of frame is the frame time: it is not the engine's delta, which the engine may clamp.
    if (haveLast_) perf.Frame(last_, t - last_, 0, host_.Counter("memory_physical"));
    last_ = t;
    haveLast_ = true;
  }
  if (Has("stability")) SampleStability(t);
  if (Has("input")) SampleApplied(t);
  return Running();
}

void Recorder::SampleStability(std::int64_t t) {
  const std::int64_t at = t / kMicrosPerMilli;
  if (!stability.TickDue(at)) return;
  for (std::size_t i = 0; i < ids_.size(); i++) {
    std::int64_t value = -1;
    if (!sources_[i].empty()) {
      value = host_.Counter(sources_[i]);
    } else {
      const auto found = custom_.find(ids_[i]);
      if (found != custom_.end()) value = found->second;
    }
    if (value < 0) {
      stability.session.Note("exporter.sample_dropped", "reason", "no_value");
      continue;
    }
    stability.Sample(static_cast<int>(i), at, value);
  }
}

void Recorder::SampleApplied(std::int64_t t) {
  for (std::size_t i = 0; i < applied_.size(); i++) {
    const AppliedSpec& spec = applied_[i];
    if (spec.call) continue;
    std::int64_t value = 0;
    if (!spec.action.empty() && appliedTypes_[i] == "button") {
      value = Conversion::Button(host_.Applied(spec.action) > 0.0);
    } else if (!spec.action.empty()) {
      value = Conversion::Millionths(host_.Applied(spec.action));
    } else if (spec.negative == spec.positive) {
      value = Conversion::Millionths(host_.Applied(spec.positive));
    } else {
      const double both = host_.Applied(spec.positive) - host_.Applied(spec.negative);
      value = Conversion::Millionths(std::max(-1.0, std::min(1.0, both)));
    }
    recording.Applied(t, spec.device, spec.control, value);
  }
}

bool Recorder::Cue(std::int64_t t, const std::string& id, int direction) { return Has("audio") && audio.Cue(t, id, direction); }

bool Recorder::Visual(std::int64_t t, const std::string& id, int direction) { return Has("audio") && audio.Visual(t, id, direction); }

void Recorder::Counter(const std::string& id, std::int64_t value) { custom_[id] = value; }

bool Recorder::MarkScene(std::int64_t t, const std::string& path) {
  if (!Has("performance")) return false;
  scene_ = path;
  return perf.Scene(t, path);
}

bool Recorder::Row(bool applied, std::int64_t t, const std::string& device, const std::string& control, double value) {
  if (!Has("input")) return false;
  const auto target = names_.find(device + "/" + control);
  if (target == names_.end()) {
    recording.session.Note("exporter.event_dropped", "reason", "unknown_control");
    return false;
  }
  const std::int64_t millionths = Conversion::Millionths(value);
  return applied ? recording.Applied(t, target->second.first, target->second.second, millionths)
                 : recording.Event(t, target->second.first, target->second.second, millionths);
}

bool Recorder::InputValue(std::int64_t t, const std::string& device, const std::string& control, double value) { return Row(false, t, device, control, value); }

bool Recorder::RecordApplied(std::int64_t t, const std::string& device, const std::string& control, double value) { return Row(true, t, device, control, value); }

bool Recorder::Raw(std::int64_t t, const std::string& name, int pad, std::int64_t value, bool button) {
  if (!Has("input") || recording.session.state != Session::Running) return false;
  std::string which;
  int code = 0;
  if (!Tables::KeySource(name, which, code)) return false;
  if ((which == "pad_axis") == button) return false;  // an axis is moved, a button is pressed
  auto target = pad >= 0 ? rawSources_.find(InputMapping::KeyOf(which, code, pad)) : rawSources_.end();
  if (target == rawSources_.end()) target = rawSources_.find(InputMapping::KeyOf(which, code, -1));
  if (target == rawSources_.end()) return false;  // a key of nothing the developer mapped
  return recording.Event(t, target->second.device, target->second.control, value);
}

bool Recorder::RawKey(std::int64_t t, const std::string& name, int pad, bool pressed) { return Raw(t, name, pad, Conversion::Button(pressed), true); }

bool Recorder::RawAxis(std::int64_t t, const std::string& name, int pad, double value) { return Raw(t, name, pad, Conversion::Millionths(value), false); }

void Recorder::NoteQueueFull(std::int64_t dropped) {
  if (dropped > 0 && !kinds_.empty()) SessionOf(kinds_[0]).NoteQueueFull(dropped);
}

Summary Recorder::CaptureStop(const std::string& kind) {
  if (kind == "stability") return stability.Stop();
  if (kind == "input") return recording.Stop();
  if (kind == "audio") return audio.Stop();
  return perf.Stop();
}

Summary Recorder::Stop() {
  std::vector<Summary> parts;
  for (const std::string& kind : kinds_) parts.push_back(CaptureStop(kind));
  kinds_.clear();
  Summary summary;
  summary.state = parts.empty() ? Session::Idle : parts[0].state;
  bool failed = false;
  bool exhausted = false;
  for (const Summary& part : parts) {
    failed = failed || part.state == Session::Failed;
    exhausted = exhausted || part.state == Session::Exhausted;
    summary.files.insert(summary.files.end(), part.files.begin(), part.files.end());
    summary.ignored += part.ignored;
    summary.notes.insert(summary.notes.end(), part.notes.begin(), part.notes.end());
  }
  if (failed) {
    summary.state = Session::Failed;
  } else if (exhausted) {
    summary.state = Session::Exhausted;
  } else if (parts.size() > 1) {
    summary.state = Session::Stopped;
  }
  return summary;
}

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck

#endif  // SHIPCHECK_CAPTURE
