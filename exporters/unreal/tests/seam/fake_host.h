#pragma once

// The fake host of the seam tests (docs/exporters.md 13.7): the bounded multiple-producer queue that the Unreal seam builds
// with a TQueue (Mpsc) is modelled here with standard threads and a lock, because the core has no thread and no lock. The
// rule under test is the one the seam must keep: any thread may push a small plain record, a full queue drops the new
// record and counts it, only the game thread pops, in arrival order. Test code only.

#include <cstddef>
#include <cstdint>
#include <deque>
#include <mutex>

namespace shipcheck {
namespace exporters {
namespace tests {

// What a call from another thread leaves: plain data only, no pointer into the caller.
struct Call {
  int producer = 0;
  std::int64_t sequence = 0;
  std::int64_t t = 0;
};

template <class T>
class BoundedQueue {
 public:
  explicit BoundedQueue(std::size_t capacity) : capacity_(capacity) {}

  // Any thread. False (and counted) when the queue is full; the record is not kept.
  bool TryPush(const T& record) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (items_.size() >= capacity_) {
      dropped_++;
      return false;
    }
    items_.push_back(record);
    return true;
  }

  // The game thread only: the oldest record, false when empty.
  bool TryPop(T& record) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (items_.empty()) return false;
    record = items_.front();
    items_.pop_front();
    return true;
  }

  std::int64_t Dropped() {
    std::lock_guard<std::mutex> lock(mutex_);
    return dropped_;
  }

 private:
  std::mutex mutex_;
  std::deque<T> items_;
  std::size_t capacity_;
  std::int64_t dropped_ = 0;
};

}  // namespace tests
}  // namespace exporters
}  // namespace shipcheck
