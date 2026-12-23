#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "Core/Capture/Session.h"
#include "Core/Capture/Spool.h"
#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// The input sequence recording (docs/exporters.md 3.5, docs/input-sequence.md 3 and 8.2): rows `[t, d, c, v]` of the raw
// input go into `events` and, for the controls the developer mapped, the value the game used into `applied`; `t` in
// microseconds of the session clock, `v` an integer count of millionths. Each array has a bounded spool; a file is
// finished before a cap of the format (450000 rows of 500000, or 6 MiB) and at the end, and each file stands alone: its
// header repeats the devices and controls, and it starts with one row per control with the value in force (and per mapped
// control for `applied`), so a resting stick is evidence of rest. Rows are written on a change only. Written through the
// canonical writer: the document with empty arrays is split where `events` begins, so the bytes are the writer's bytes.
//
// Time is never read here: the caller passes `t`, so no wall-clock value can reach a file. A control holds the value 0
// until its first row. Game thread only (docs/exporters.md 13.7).
class InputCapture {
 public:
  static constexpr int BufferRows = 4096;
  static constexpr int ChunkRows = 2048;
  static constexpr const char* KindEvents = "input_ev";
  static constexpr const char* KindApplied = "input_ap";
  static constexpr const char* EventsHead = "\"events\": [\n";
  static constexpr const char* AppliedHead = "],\n\"applied\": [\n";
  static constexpr const char* Tail = "]\n}\n";

  // Starts a capture. Besides the keys of Session::Begin: `devices` (the format's devices, 1 to 8), `applied` (an array of
  // `[device index, control index]` pairs that have an `applied` series; none: no `applied` member), `name` and `profile`
  // (labels: cleaned, left out when empty) and `max_rows` (1 to 450000). Returns the problems.
  std::vector<Value> Start(const Value& config);
  // Starts the recording at `t`: one row per control with its value, which is 0 (and for each mapped control one
  // `applied` row). Called by the first row when the caller has not; the seam calls it at the start.
  bool Begin(std::int64_t t);
  // One raw row: control `c` of device `d` is at `v` (millionths) from `t`. A row the format would refuse is dropped and
  // counted (`exporter.event_dropped`), never edited; a value equal to the one in force is not a change and is not
  // written (counted in `unchanged`). Returns whether a row was written.
  bool Event(std::int64_t t, int d, int c, std::int64_t v);
  // One row of what the game used, for a control that has an `applied` series.
  bool Applied(std::int64_t t, int d, int c, std::int64_t v);
  Summary Stop();

  Session session;
  std::int64_t rowsWritten = 0;
  std::int64_t unchanged = 0;

 private:
  std::vector<Value> Refuse(std::vector<Value> problems);
  std::vector<Value> Declare(const Value& config);
  Value Header() const;
  int Index(std::int64_t d, std::int64_t c) const;
  bool BeginSegment();
  void DiscardSpools();
  int OpenError() const;
  void Seed(std::int64_t t);
  bool Take(bool isApplied, std::int64_t t, int d, int c, std::int64_t v);
  std::string Refused(bool isApplied, std::int64_t t, int k, std::int64_t v) const;
  bool Put(bool isApplied, std::int64_t t, int k, std::int64_t v);
  bool Roll(std::int64_t t);
  void Finish();
  static bool Stream(std::string& output, Spool& spool);

  Value devices_ = Value::Array();
  std::vector<int> deviceOf_;
  std::vector<int> controlOf_;
  std::vector<int> first_;
  std::vector<std::string> types_;
  std::vector<char> mapped_;
  std::vector<std::int64_t> raw_;
  std::vector<std::int64_t> used_;
  Value labels_ = Value::Object();
  bool hasApplied_ = false;
  Spool events_;
  Spool applied_;
  std::int64_t lastEvents_ = -1;
  std::int64_t lastApplied_ = -1;
  std::int64_t rows_ = 0;
  std::int64_t bytes_ = 0;
  std::int64_t head_ = 0;
  std::int64_t maxRows_ = 0;
  bool begun_ = false;
};

}  // namespace exporters
}  // namespace shipcheck
