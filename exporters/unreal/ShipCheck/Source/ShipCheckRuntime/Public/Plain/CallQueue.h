#pragma once

#include <atomic>
#include <cstdint>
#include <string>
#include <utility>

namespace shipcheck {
namespace exporters {
namespace seam {

// What a call of the game leaves when it comes from any thread (docs/exporters.md 13.7, EX-36): plain data only, no pointer into
// the caller, the time taken on the calling thread. The game thread applies it in arrival order.
struct Call {
  enum class Kind { Cue, Visual, Counter, Input, Applied, Scene, Start, Stop };
  Kind kind = Kind::Cue;
  std::string a;  // the id of a cue, visual or counter; the device of an input value; a map path; the options JSON of a start
  std::string b;  // the control of an input value
  std::int64_t t = 0;
  std::int64_t value = 0;
  double real = 0;
  int direction = 0;
};

// The bound of the queue of calls from other threads: any thread pushes, the game thread pops, a full queue drops the new call
// and counts it (`exporter.event_dropped`, reason `queue_full`), never blocks. The storage is the engine's lock-free queue
// (Unreal: TQueue in Mpsc mode), given as `Storage`: `bool Enqueue(Call)` from any thread and `bool Dequeue(Call&)` from the
// game thread. The bound itself and the count are here, with no engine type, so the tests drive them with threads.
template <class Storage>
class CallQueue {
 public:
  static constexpr std::int64_t Capacity = 4096;

  explicit CallQueue(std::int64_t capacity = Capacity) : capacity_(capacity) {}

  // Any thread. False (and counted) when the queue is full; the call is not kept.
  bool Push(Call call) {
    if (size_.fetch_add(1) >= capacity_) {
      size_.fetch_sub(1);
      dropped_.fetch_add(1);
      return false;
    }
    if (!storage_.Enqueue(std::move(call))) {
      size_.fetch_sub(1);
      dropped_.fetch_add(1);
      return false;
    }
    return true;
  }

  // The game thread only: the oldest call, false when empty.
  bool Pop(Call& call) {
    if (!storage_.Dequeue(call)) return false;
    size_.fetch_sub(1);
    return true;
  }

  // The calls dropped since the last time, reset to 0.
  std::int64_t TakeDropped() { return dropped_.exchange(0); }

  Storage& storage() { return storage_; }

  // Game thread, with no producer running (a subsystem opening or closing): drops every call still queued and the dropped count,
  // so a call made after the last frame of one session never reaches the next one with the old clock.
  void Clear() {
    Call call;
    while (storage_.Dequeue(call)) {
    }
    size_.store(0);
    dropped_.store(0);
  }

 private:
  Storage storage_;
  std::int64_t capacity_;
  std::atomic<std::int64_t> size_{0};
  std::atomic<std::int64_t> dropped_{0};
};

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck
