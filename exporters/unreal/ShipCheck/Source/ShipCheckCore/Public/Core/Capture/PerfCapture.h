#pragma once

#include <cstdint>
#include <set>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Capture/Session.h"
#include "Core/Capture/Spool.h"
#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// The performance capture (docs/exporters.md 3.4, docs/performance-budget.md 2): rows `[t, ft, ...metrics]` go into a
// bounded spool, scene markers into two small lists, and a file is finished before a cap of the format and at the end.
// Written through the canonical writer: the header (and the empty frame list) is PerformanceBudget::Write, the rows are
// streamed in between, so the bytes are the writer's bytes and the memory held is the spool buffer plus one file of at
// most 6 MiB, whatever the session length.
//
// Every number is an integer. The caller passes the session clock `t` in microseconds (never wall-clock time: the file
// is the same for the same input), the engine's frame time as `ft` in microseconds (Conversion::Usec converts seconds,
// one rounding) and the counters as integers. Game thread only (docs/exporters.md 13.7).
class PerfCapture {
 public:
  static constexpr int BufferRows = 4096;
  static constexpr int ChunkRows = 2048;
  static constexpr const char* Tail = "]\n}\n";
  static constexpr const char* DrawCalls = "drawCalls";
  static constexpr const char* Memory = "memoryBytes";
  static constexpr const char* SessionScene = "session";

  // Starts a capture. Besides the keys of Session::Begin: `metrics` (any of "drawCalls", "memoryBytes", the ones the
  // engine gives), `scenes` (scene path -> scene id; none: the whole session is the scene "session"), `budget` (the
  // developer's table, copied as given), `name`, `engine`, `hardware` (labels: cleaned, and left out when empty) and
  // `max_frames` (rows per file, 1 to 225000). Returns the problems.
  std::vector<Value> Start(const Value& config);
  // The scene `path` (its table entry) is running from `t`. A path that is not in the table is not a marker: its frames
  // stay under the previous one, and that is said once (`exporter.scene_unmapped`).
  bool Scene(std::int64_t t, std::string_view path);
  // One frame: `t` its start and `ft` its duration in microseconds, `drawCalls` and `memory` the counters (only the ones
  // named in `metrics` are kept). A row the format would refuse is dropped and counted (`exporter.frame_dropped`), never
  // edited. Returns whether the row was taken.
  bool Frame(std::int64_t t, std::int64_t ft, std::int64_t drawCalls, std::int64_t memory);
  // Ends the capture: the last file is written (a capture with no frame writes none) and the summary is returned. Safe to
  // call twice and when nothing runs.
  Summary Stop();

  Session session;
  std::int64_t framesWritten = 0;

 private:
  std::vector<Value> Refuse(std::vector<Value> problems);
  std::vector<Value> Declare(const Value& config);
  int KindOf(std::size_t index) const;
  Value Header(const Value& markers) const;
  void BeginSegment(bool continued);
  std::string Refused(std::int64_t t, std::int64_t ft, std::int64_t v2, std::int64_t v3) const;
  bool Roll();
  void Finish();

  Spool spool_;
  Value metrics_ = Value::Array();
  int cols_ = 2;
  int kind2_ = 0;  // what column 2 holds: 1 draw calls, 2 memory (0: none)
  int kind3_ = 0;
  std::vector<std::string> scenes_;
  Value table_ = Value::Object();
  Value labels_ = Value::Object();
  Value budget_ = Value::Object();
  std::int64_t maxFrames_ = 0;
  std::int64_t frames_ = 0;
  std::int64_t bytes_ = 0;
  std::vector<std::int64_t> markerT_;
  std::vector<std::int64_t> markerS_;
  std::int64_t lastT_ = -1;
  int current_ = -1;
  bool needMarker_ = false;
  std::set<std::string> unmapped_;
};

}  // namespace exporters
}  // namespace shipcheck
