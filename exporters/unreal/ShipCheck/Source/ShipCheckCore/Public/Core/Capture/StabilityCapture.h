#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "Core/Capture/Session.h"
#include "Core/Capture/Spool.h"
#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// The session stability capture (docs/exporters.md 3.7, docs/session-stability.md 2 and 8.2): a timer reads the counters
// the developer declared and each reading is one sample `[t, v]` of a resource, `t` in milliseconds of the session clock
// and `v` an integer in the declared unit. Samples go into one bounded spool per resource; a file is finished before a
// cap of the format and at the end. The header and the layout come from the canonical writer (the document with empty
// sample lists, split where each list sits), the rows are streamed in between, so the bytes are the writer's bytes and
// the memory held is the buffers plus one file of at most 6 MiB.
//
// Time is never read here: the caller passes `t` (a test, a synthetic clock; the seam, the engine's clock), so no
// wall-clock value can reach a file. Game thread only (docs/exporters.md 13.7).
class StabilityCapture {
 public:
  static constexpr int BufferRows = 1024;
  static constexpr int ChunkRows = 2048;
  static constexpr const char* KindPrefix = "stab_";
  static constexpr const char* ListHead = "\"samples\": [\n";
  static constexpr const char* EmptyList = "\"samples\": [\n]}";
  static constexpr int DefaultIntervalMs = 1000;

  // Starts a capture. Besides the keys of Session::Begin: `resources` (the format's `id`, `kind`, `unit` and optional
  // `maxGrowthPerMinute`, 1 to 16), `warmup_ms` (the game's own warm-up, left out when not given; a continuation file
  // always declares 0), `name`, `engine`, `build` (labels: cleaned, left out when empty), `interval_ms` (the timer, 100
  // to 60000, default 1000), `max_samples` (per resource, 1 to 45000) and `max_file_samples` (1 to 180000).
  std::vector<Value> Start(const Value& config);
  // True once per interval (the first call always): the caller reads the counters and calls Sample for each. The timer
  // never catches up: a stall of the game gives one sample, not a burst.
  bool TickDue(std::int64_t t);
  // One reading of resource `index` (its position in `resources`): `t` in milliseconds, `v` in the declared unit. A row
  // the format would refuse is dropped and counted (`exporter.sample_dropped`), never edited.
  bool Sample(int index, std::int64_t t, std::int64_t v);
  Summary Stop();

  Session session;
  std::int64_t samplesWritten = 0;

 private:
  std::vector<Value> Refuse(std::vector<Value> problems);
  std::vector<Value> Declare(const Value& config);
  Value Header(bool continued) const;
  bool BeginSegment(bool continued);
  void DiscardSpools();
  int SpoolError() const;
  std::string Refused(int index, std::int64_t t, std::int64_t v) const;
  bool Roll();
  void Finish();
  bool Stream(std::string& output, std::size_t r);

  Value resources_ = Value::Array();
  std::vector<std::unique_ptr<Spool>> spools_;
  std::vector<std::int64_t> counts_;
  std::vector<std::int64_t> last_;
  Value labels_ = Value::Object();
  Value warmup_;
  bool hasWarmup_ = false;
  bool continued_ = false;
  std::int64_t head_ = 0;
  std::int64_t bytes_ = 0;
  std::int64_t fileSamples_ = 0;
  std::int64_t maxOwn_ = 0;
  std::int64_t maxFile_ = 0;
  std::int64_t interval_ = DefaultIntervalMs;
  std::int64_t nextDue_ = 0;
};

}  // namespace exporters
}  // namespace shipcheck
