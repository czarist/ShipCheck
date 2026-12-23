#pragma once

#include <cstdint>
#include <functional>
#include <map>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Capture/Session.h"
#include "Core/Capture/Spool.h"
#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// The audio cue log capture (docs/exporters.md 3.6, docs/audio-cues.md 2 and 8.2): the developer declares the catalogue
// (the cues with their `role`, alternatives and direction, and the visual ids); the game reports each sound as
// `Cue(t, id, direction)` and each visual event as `Visual(t, id, direction)`. Rows `[t, index, d]` go into one bounded
// spool per array (`audioEvents`, `visualEvents`) and each file is written through the canonical writer, with the
// catalogue repeated in every file so that each stands alone.
//
// The exporter never classifies a cue: a cue without a `role` refuses the start (`exporter.cue_role_missing`, AC-2). Time
// is never read here: the caller passes `t` in microseconds of its session clock. Game thread only (13.7).
//
// Rollover is chosen, not forced (the backend judges a file alone, so a sound at the end of one file and its visual at the
// start of the next would be reported as uncovered): from about 90% of a cap the file ends at the first event that comes
// after a quiet moment, one longer than the largest window of the catalogue, with no sound and no visual inside it, so no
// sound has an open window across the cut. A file that reaches 100% of a cap ends at the next event whatever the gap, and
// says so (`exporter.rollover_forced`).
class AudioCapture {
 public:
  static constexpr int BufferRows = 4096;
  static constexpr int ChunkRows = 2048;
  static constexpr const char* KindAudio = "audio_ev";
  static constexpr const char* KindVisual = "audio_vi";
  static constexpr const char* AudioHead = "\"audioEvents\": [\n";
  static constexpr const char* VisualHead = "],\n\"visualEvents\": [\n";
  static constexpr const char* Tail = "]\n}\n";
  // The backend's default window (`shipcheck.audio-cues.window-ms`): a cue with no `windowMs` of its own has it.
  static constexpr int DefaultWindowMs = 200;

  // Starts a capture. Besides the keys of Session::Begin: `cues` (the catalogue, each `{id, role, alternatives,
  // directional?, windowMs?}`), `visuals` (the ids), `name`, `engine`, `build` (labels: cleaned, left out when empty),
  // `window_ms` (the backend's default window, 1 to 10000, default 200), `max_audio` and `max_visual` (the caps at which
  // a file is forced to end, 1 to 100000 and 1 to 150000). Returns the problems, none when it runs.
  std::vector<Value> Start(const Value& config);
  // The sound of the cue `id` started at `t` (microseconds) and came from `direction` (0 to 8). A row the format would
  // refuse is dropped and counted, never edited: an id that is not declared, a time out of range or back, a direction out
  // of range (`exporter.cue_event_dropped`), and a direction that disagrees with the catalogue, a directional cue with 0
  // or any other cue with a sector (`exporter.direction_mismatch`). Returns whether a row was written.
  bool Cue(std::int64_t t, std::string_view id, int direction = 0);
  // The visual event `id` started at `t`, conveying `direction` (0 when it says nothing about direction).
  bool Visual(std::int64_t t, std::string_view id, int direction = 0);
  Summary Stop();

  Session session;
  std::int64_t audioWritten = 0;
  std::int64_t visualWritten = 0;

 private:
  std::vector<Value> Declare(const Value& config);
  Value Header() const;
  bool BeginSegment();
  void DiscardSpools();
  int OpenError() const;
  bool Take(bool isVisual, std::int64_t t, std::string_view id, int direction);
  std::string Refused(bool isVisual, std::int64_t t, int k, int direction) const;
  bool MakeRoom(bool isVisual, std::int64_t t);
  bool Put(bool isVisual, std::int64_t t, int k, int direction);
  bool Roll();
  void Finish();
  static bool Stream(std::string& output, Spool& spool, std::int64_t count);

  Value cues_ = Value::Array();
  Value visuals_ = Value::Array();
  Value labels_ = Value::Object();
  std::map<std::string, int, std::less<>> cueIndex_;
  std::map<std::string, int, std::less<>> visualIndex_;
  std::vector<char> directional_;
  std::int64_t gap_ = 0;
  Spool audio_;
  Spool visual_;
  std::int64_t audioRows_ = 0;
  std::int64_t visualRows_ = 0;
  std::int64_t lastAudio_ = -1;
  std::int64_t lastVisual_ = -1;
  std::int64_t bytes_ = 0;
  std::int64_t head_ = 0;
  std::int64_t maxAudio_ = 0;
  std::int64_t maxVisual_ = 0;
};

}  // namespace exporters
}  // namespace shipcheck
