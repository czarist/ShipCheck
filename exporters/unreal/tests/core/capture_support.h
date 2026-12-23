#pragma once

// What the capture tests share (E21): configs written as JSON text, the files a capture left, the counted notes, and a
// driver that plays a conformance model through a capture with a synthetic clock. Test code only: it may throw.

#include <algorithm>
#include <filesystem>
#include <string>
#include <vector>

#include "Core/Capture/AudioCapture.h"
#include "Core/Capture/InputCapture.h"
#include "Core/Capture/PerfCapture.h"
#include "Core/Capture/StabilityCapture.h"
#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Model.h"
#include "doctest/doctest.h"
#include "support.h"

namespace shipcheck {
namespace exporters {
namespace tests {

// Parses JSON text; the tests write small documents by hand.
inline Value J(const std::string& text) {
  const Model::Parsed parsed = Model::FromJson(text);
  REQUIRE_MESSAGE(parsed.ok, "test JSON is invalid: " << text);
  return parsed.value;
}

// The keys every capture needs to start in a debug build; `extra` are further members of the config.
inline Value Config(const std::string& folder, const std::string& extra = "", const std::string& stem = "s") {
  Value config = J("{\"requested\": true, \"debug_build\": true, \"stem\": \"" + stem + "\"}");
  config.Set("folder", Value::String(folder));
  if (!extra.empty()) {
    const Value more = J(extra);
    for (const std::string& key : more.Keys()) config.Set(key, more.Get(key));
  }
  return config;
}

// The names in a folder that end with `suffix`, sorted.
inline std::vector<std::string> FilesWith(const std::string& folder, const std::string& suffix) {
  std::vector<std::string> names;
  for (const auto& entry : std::filesystem::directory_iterator(folder)) {
    const std::string name = entry.path().filename().generic_string();
    if (name.size() >= suffix.size() && name.compare(name.size() - suffix.size(), suffix.size(), suffix) == 0) names.push_back(name);
  }
  std::sort(names.begin(), names.end());
  return names;
}

// The canonical bytes of a model: the file a capture must have written.
inline std::string Canonical(const std::string& id, const Value& model) {
  const Encoded encoded = Exporter::Encode(id, model);
  REQUIRE_MESSAGE(encoded.ok, id << " model is invalid");
  return encoded.bytes;
}

// The count of the notes with `code` and, when given, a parameter equal to `reason`.
inline std::int64_t Count(const Summary& summary, const std::string& code, const std::string& reason = "") {
  std::int64_t total = 0;
  for (const Value& note : summary.notes) {
    if (note.Get("code").AsString() != code) continue;
    if (!reason.empty()) {
      bool found = false;
      for (const std::string& key : note.Keys()) {
        if (key != "code" && key != "count" && Text::Str(note.Get(key)) == reason) found = true;
      }
      if (!found) continue;
    }
    total += note.Get("count").AsInt();
  }
  return total;
}

inline std::string Code(const std::vector<Value>& problems) { return problems.empty() ? "" : problems[0].Get("code").AsString(); }

inline std::string FileOf(const Summary& summary, std::size_t index) { return Env::Read(summary.files.at(index)); }

// The sample sessions of the format documents, played from their conformance models with a synthetic clock (no wall
// clock exists in the core). Each returns the summary of the stopped capture; the config's signature is "" (the model
// files carry no x-exporter).
inline Summary PlayPerf(const std::string& folder, const std::string& profile) {
  const Value model = Vectors::Load(Env::Conformance() + "/performance-budget/" + profile + ".model.json");
  Value config = Config(folder, "{\"signature\": \"\"}");
  Value scenes = Value::Object();
  for (std::size_t i = 0; i < model.Get("scenes").Size(); i++) scenes.Set(model.Get("scenes").At(i).AsString(), model.Get("scenes").At(i));
  config.Set("scenes", scenes);
  config.Set("metrics", model.Get("metrics"));
  config.Set("budget", model.Get("budget"));
  for (const char* key : {"name", "engine", "hardware"}) {
    if (model.Get("capture").Has(key)) config.Set(key, model.Get("capture").Get(key));
  }
  PerfCapture capture;
  REQUIRE(capture.Start(config).empty());
  const Value& markers = model.Get("markers");
  std::size_t next = 0;
  for (std::size_t f = 0; f < model.Get("frames").Size(); f++) {
    const Value& frame = model.Get("frames").At(f);
    while (next < markers.Size() && markers.At(next).At(0).AsInt() <= frame.At(0).AsInt()) {
      const Value& marker = markers.At(next++);
      capture.Scene(marker.At(0).AsInt(), model.Get("scenes").At(static_cast<std::size_t>(marker.At(1).AsInt())).AsString());
    }
    capture.Frame(frame.At(0).AsInt(), frame.At(1).AsInt(), frame.Size() > 2 ? frame.At(2).AsInt() : 0, frame.Size() > 3 ? frame.At(3).AsInt() : 0);
  }
  return capture.Stop();
}

inline Summary PlayStability(const std::string& folder, const std::string& profile) {
  const Value model = Vectors::Load(Env::Conformance() + "/session-stability/" + profile + ".model.json");
  Value config = Config(folder, "{\"signature\": \"\"}");
  Value resources = Value::Array();
  for (std::size_t r = 0; r < model.Get("resources").Size(); r++) {
    Value item = model.Get("resources").At(r);
    item.Erase("samples");
    resources.Push(item);
  }
  config.Set("resources", resources);
  if (model.Get("session").Has("name")) config.Set("name", model.Get("session").Get("name"));
  if (model.Get("session").Has("engine")) config.Set("engine", model.Get("session").Get("engine"));
  if (model.Get("session").Has("build")) config.Set("build", model.Get("session").Get("build"));
  if (model.Get("session").Has("warmupMs")) config.Set("warmup_ms", model.Get("session").Get("warmupMs"));
  StabilityCapture capture;
  REQUIRE(capture.Start(config).empty());
  for (std::size_t r = 0; r < model.Get("resources").Size(); r++) {
    const Value& samples = model.Get("resources").At(r).Get("samples");
    for (std::size_t s = 0; s < samples.Size(); s++) capture.Sample(static_cast<int>(r), samples.At(s).At(0).AsInt(), samples.At(s).At(1).AsInt());
  }
  return capture.Stop();
}

inline Summary PlayInput(const std::string& folder, const std::string& profile) {
  const Value model = Vectors::Load(Env::Conformance() + "/input-sequence/" + profile + ".model.json");
  Value config = Config(folder, "{\"signature\": \"\"}");
  config.Set("devices", model.Get("devices"));
  if (model.Get("recording").Has("name")) config.Set("name", model.Get("recording").Get("name"));
  if (model.Get("recording").Has("profile")) config.Set("profile", model.Get("recording").Get("profile"));
  Value pairs = Value::Array();
  if (model.Has("applied")) {
    std::vector<std::pair<std::int64_t, std::int64_t>> seen;
    for (std::size_t i = 0; i < model.Get("applied").Size(); i++) {
      const Value& row = model.Get("applied").At(i);
      const std::pair<std::int64_t, std::int64_t> key(row.At(1).AsInt(), row.At(2).AsInt());
      if (std::find(seen.begin(), seen.end(), key) != seen.end()) continue;
      seen.push_back(key);
      Value pair = Value::Array();
      pair.Push(Value::Int(key.first));
      pair.Push(Value::Int(key.second));
      pairs.Push(pair);
    }
  }
  config.Set("applied", pairs);
  InputCapture capture;
  REQUIRE(capture.Start(config).empty());
  const Value& events = model.Get("events");
  capture.Begin(events.At(0).At(0).AsInt());
  for (std::size_t i = 0; i < events.Size(); i++) {
    const Value& row = events.At(i);
    capture.Event(row.At(0).AsInt(), static_cast<int>(row.At(1).AsInt()), static_cast<int>(row.At(2).AsInt()), row.At(3).AsInt());
  }
  if (model.Has("applied")) {
    for (std::size_t i = 0; i < model.Get("applied").Size(); i++) {
      const Value& row = model.Get("applied").At(i);
      capture.Applied(row.At(0).AsInt(), static_cast<int>(row.At(1).AsInt()), static_cast<int>(row.At(2).AsInt()), row.At(3).AsInt());
    }
  }
  return capture.Stop();
}

inline Summary PlayAudio(const std::string& folder, const std::string& profile) {
  const Value model = Vectors::Load(Env::Conformance() + "/audio-cues/" + profile + ".model.json");
  Value config = Config(folder, "{\"signature\": \"\"}");
  config.Set("cues", model.Get("cues"));
  config.Set("visuals", model.Get("visuals"));
  if (model.Get("log").Has("name")) config.Set("name", model.Get("log").Get("name"));
  AudioCapture capture;
  REQUIRE(capture.Start(config).empty());
  for (std::size_t i = 0; i < model.Get("audioEvents").Size(); i++) {
    const Value& row = model.Get("audioEvents").At(i);
    capture.Cue(row.At(0).AsInt(), model.Get("cues").At(static_cast<std::size_t>(row.At(1).AsInt())).Get("id").AsString(), static_cast<int>(row.At(2).AsInt()));
  }
  for (std::size_t i = 0; i < model.Get("visualEvents").Size(); i++) {
    const Value& row = model.Get("visualEvents").At(i);
    capture.Visual(row.At(0).AsInt(), model.Get("visuals").At(static_cast<std::size_t>(row.At(1).AsInt())).AsString(), static_cast<int>(row.At(2).AsInt()));
  }
  return capture.Stop();
}

}  // namespace tests
}  // namespace exporters
}  // namespace shipcheck
