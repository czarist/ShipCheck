#pragma once

#include <functional>
#include <string>
#include <vector>

#include "Core/Capture/Guard.h"
#include "Core/Model.h"
#include "Plain/CallQueue.h"
#include "Plain/Host.h"
#include "Plain/Recorder.h"

namespace shipcheck {
namespace exporters {
namespace seam {

// The one object the Unreal runtime module talks to (docs/exporters.md 4.3, 13.4): the settings' capture JSON under the start
// options, the problems of every call as English texts that start with their stable code (EX-8), the log lines, and the one
// place that decides whether a start was asked for. No engine type: the log is a function (Unreal: UE_LOG). Game thread only;
// calls from other threads reach it through a CallQueue and `Apply`.
class Backend {
 public:
  using Log = std::function<void(const std::string&)>;

  Backend(Host& host, std::string captureJson, bool allowRelease, Log log);

  Recorder& recorder() { return recorder_; }

  // The text of a problem or a counted note: its stable code, a colon, its English text.
  static std::string Line(const Value& problem);

  // The start at process start: the command line of the process (Unreal's own spelling, translated by Switches) and the
  // `autostart` setting decide. A wrong switch starts nothing and says so, so a typo never starts a capture with other
  // options than the developer typed; no switch and no autostart starts nothing and says nothing. Returns whether it started.
  bool Boot(const std::string& commandLine, bool autostart);

  // Starts with `options` laid over the capture settings (an option beats the settings). Returns the problem texts, none when
  // the captures run.
  std::vector<std::string> Start(const Value& options);
  std::vector<std::string> Start(const std::string& optionsJson);
  std::vector<std::string> Start(const SwitchArgs& args);
  std::vector<std::string> Stop();

  // One frame of the engine at `t` microseconds: runs the captures and, when none writes any more (the segment cap, a failed
  // write), ends them and says what was written.
  void Frame(std::int64_t t);

  // One call from the game that waited in the queue.
  void Apply(const Call& call);
  // The calls a full queue refused since the last frame.
  void NoteDropped(std::int64_t dropped);

 private:
  std::vector<std::string> Say(const std::vector<Value>& problems);
  std::vector<std::string> Finish();

  Recorder recorder_;
  std::string settings_;
  Log log_;
};

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
