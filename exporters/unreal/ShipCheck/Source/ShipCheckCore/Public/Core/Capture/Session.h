#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "Core/Model.h"
#include "Core/Sink.h"

namespace shipcheck {
namespace exporters {

// What a capture reports when it stops: its state, the files written, the rows ignored and the counted notes.
struct Summary {
  std::string state;
  std::vector<std::string> files;
  std::int64_t ignored = 0;
  std::vector<Value> notes;
};

// Reads typed values out of a capture's configuration (a Value object with the keys of each `Start`).
class Conf {
 public:
  static bool Bool(const Value& config, std::string_view key, bool fallback);
  static std::string Str(const Value& config, std::string_view key, const std::string& fallback);
  // The integer under `key` (or `fallback`); false when the member holds anything but an integer.
  static bool Int(const Value& config, std::string_view key, std::int64_t fallback, std::int64_t& value);
  // A problem object: `code` and the given members, in order.
  static Value Problem(std::string_view code, std::vector<std::pair<std::string, Value>> members = {});
  static Value Invalid(std::string_view key);
  static std::vector<Value> One(Value problem);
};

// The state every runtime capture shares (docs/exporters.md 4.3): the start rules, the destination, the files written so
// far, the segment cap (EX-14) and the counted notes. A capture holds one. Time is never read here: every call that has a
// time takes it from the caller, so a test drives a synthetic clock and no wall-clock value can reach a file.
class Session {
 public:
  static constexpr const char* Idle = "idle";
  static constexpr const char* Running = "running";
  static constexpr const char* Stopped = "stopped";
  static constexpr const char* Exhausted = "exhausted";
  static constexpr const char* Failed = "failed";
  static constexpr const char* Stale = "^[A-Za-z0-9_-]{1,64}\\.[a-z0-9_]{1,48}\\.shipcheck-spool$";

  // Checks the request and the destination. Config keys: `requested`, `debug_build`, `allow_release`, `folder` (an
  // absolute, existing folder), `stem`, `max_segments` (optional), `signature` (optional: the `x-exporter` label, "" for
  // none) and `discard_stale` (optional, default true). Returns the problems, none when the session may run.
  std::vector<Value> Begin(const Value& config, int defaultSegments);
  std::string SpoolPath(std::string_view kind) const;
  // The file of a series, written through the sink. A test sets `writer` to make the sink fail in ways a file system
  // cannot, such as a removal that fails after a write (E31); empty means Sink::WriteSeries.
  Result WriteSeries(std::string_view suffix, std::string_view data) const;
  std::function<Result(std::string_view folder, std::string_view stem, std::string_view suffix, std::string_view data)> writer;
  // Counts one occurrence of `code`; the first of each (code, value) keeps its parameter.
  void Note(std::string_view code, std::string_view name = "", std::string_view value = "", std::int64_t times = 1);
  // Every noted problem as {code, count, ...its parameter}, in the order first seen (by code, then by value).
  std::vector<Value> Notes() const;
  // One more file may be written (the number of files is below the cap).
  bool MayWrite() const;
  // The cap is reached: the capture stops writing and says so once (EX-14).
  void Exhaust();
  // The capture cannot go on: a failed write or spool.
  void Fail(const Value& problem);
  // The same with every problem of one failure, in order and with all their parameters: a commit that failed and whose
  // temporary file then could not be removed is `exporter.write_failed` then `exporter.cleanup_failed` (E31); the summary
  // keeps both, so the file left behind is named.
  void FailAll(const std::vector<Value>& problems);
  // Calls pushed from another thread that a full queue refused (docs/exporters.md 13.7): counted, never silent.
  void NoteQueueFull(std::int64_t dropped);
  Summary Summarize() const;

  std::string state = Idle;
  std::string folder;
  std::string stem;
  std::string signature;
  int maxSegments = 0;
  std::vector<std::string> files;
  std::int64_t ignored = 0;

 private:
  struct Group {
    std::string code;
    std::vector<std::pair<std::string, Value>> entries;  // by value
  };
  void DiscardStale();
  void Record(const Value& problem);

  std::vector<Group> notes_;
};

}  // namespace exporters
}  // namespace shipcheck
