#pragma once

#include <cstdint>
#include <map>
#include <set>
#include <string>
#include <vector>

#include "Core/Capture/AudioCapture.h"
#include "Core/Capture/Counters.h"
#include "Core/Capture/InputCapture.h"
#include "Core/Capture/InputMapping.h"
#include "Core/Capture/PerfCapture.h"
#include "Core/Capture/StabilityCapture.h"
#include "Core/Model.h"
#include "Plain/Host.h"

namespace shipcheck {
namespace exporters {
namespace seam {

// The runtime capture of the Unreal exporter (docs/exporters.md 4.3, 13.4): it wires the core's performance, session stability,
// input sequence and audio cue captures to the answers of a Host. Glue only: every format rule is in the core. Plain C++ with
// no engine type, so its logic is tested without Unreal; what the host reads from Unreal is not. Game thread only.
//
// Options (an object, the capture settings JSON laid under the start options; any other member is refused):
//   kinds           ["performance", "stability", "input", "audio"] (default performance)
//   folder          relative folder below the data folder (default output_folder, `ShipCheck`; `..` and absolute refused)
//   output_folder   same, from the settings
//   stem, session_name   the file name stem, else `session_name` (default `session`) and the start stamp
//   max_segments    files per capture before it stops, 1 to 999 (default: the number the backend judges)
//   scenes, budget, name, hardware       performance (map path to scene id, the budget copied as given)
//   stability       {resources, interval_ms, warmup_ms, name, build}
//   input           {devices, name, profile}
//   audio           {cues, visuals, window_ms, name, build}
class Recorder {
 public:
  static constexpr const char* DefaultFolder = "ShipCheck";
  static constexpr const char* DefaultName = "session";
  inline static const Names Keys = {"kinds", "folder", "output_folder", "session_name", "stem", "max_segments", "scenes", "budget", "name", "hardware", "stability", "input", "audio"};

  Recorder(Host& host, bool allowRelease) : host_(host), allowRelease_(allowRelease) {}

  // Starts the captures: all or nothing. Returns the problems, none when they run.
  std::vector<Value> Start(const Value& options);
  // Ends every started capture, writes the last files and returns one summary (failed, else exhausted, else stopped).
  Summary Stop();
  // One frame, `t` the session clock in microseconds at its end: the frame row of the performance capture, the scene watch,
  // the timer of the stability series, the applied values. Returns whether any capture still writes.
  bool Frame(std::int64_t t);

  bool Started() const { return !kinds_.empty(); }
  bool Running() const;
  const std::vector<std::string>& Kinds() const { return kinds_; }

  // Calls from the game (any of them may have waited in the queue; `t` is the time the call was made).
  bool Cue(std::int64_t t, const std::string& id, int direction);
  bool Visual(std::int64_t t, const std::string& id, int direction);
  void Counter(const std::string& id, std::int64_t value);
  bool MarkScene(std::int64_t t, const std::string& path);
  bool InputValue(std::int64_t t, const std::string& device, const std::string& control, double value);
  bool RecordApplied(std::int64_t t, const std::string& device, const std::string& control, double value);

  // Raw input of the engine (the input processor): a key or button went down or up, an axis moved to `value`. `name` is the
  // engine's key name and `pad` the device number (-1 for no device). False for a key nothing of the mapping names.
  bool RawKey(std::int64_t t, const std::string& name, int pad, bool pressed);
  bool RawAxis(std::int64_t t, const std::string& name, int pad, double value);

  // Calls a full queue refused (docs/exporters.md 13.7): counted in the first capture of the session, never silent.
  void NoteQueueFull(std::int64_t dropped);

  PerfCapture perf;
  StabilityCapture stability;
  InputCapture recording;
  AudioCapture audio;

 private:
  Session& SessionOf(const std::string& kind);
  bool Has(const char* kind) const;
  std::vector<Value> StartKind(const std::string& kind, const Value& options, Value config);
  std::vector<Value> StartStability(const Value& options, Value config);
  std::vector<Value> StartInput(const Value& options, Value config);
  std::vector<Value> StartAudio(const Value& options, Value config);
  void SampleStability(std::int64_t t);
  void SampleApplied(std::int64_t t);
  bool Raw(std::int64_t t, const std::string& name, int pad, std::int64_t value, bool button);
  bool Row(bool applied, std::int64_t t, const std::string& device, const std::string& control, double value);
  Summary CaptureStop(const std::string& kind);

  Host& host_;
  bool allowRelease_;
  std::vector<std::string> kinds_;
  std::string scene_;
  std::int64_t last_ = 0;
  bool haveLast_ = false;
  std::vector<std::string> ids_;
  std::vector<std::string> sources_;
  std::map<std::string, std::int64_t> custom_;
  std::map<std::string, SourceAt> rawSources_;
  std::vector<AppliedSpec> applied_;
  std::vector<std::string> appliedTypes_;
  std::map<std::string, std::pair<int, int>> names_;
};

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
