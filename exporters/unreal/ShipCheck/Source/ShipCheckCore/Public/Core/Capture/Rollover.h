#pragma once

#include <cstdint>
#include <string>
#include <string_view>

namespace shipcheck {
namespace exporters {

// The rollover thresholds of a runtime capture (docs/exporters.md 3.4 and 4.3, EX-14): a file is finished before it
// reaches any cap of its format, and the number of files stops at the number the backend judges. The same numbers as
// the Godot and Unity cores.
class Rollover {
 public:
  static constexpr std::int64_t Frames = 225000;         // 90% of the 250000 frames of a capture
  static constexpr std::int64_t Bytes = 6291456;         // 6 MiB, with 2 MiB of margin to the 8 MiB of every format
  static constexpr std::int64_t Markers = 9000;          // 90% of the 10000 markers of a capture
  static constexpr std::int64_t HeaderReserve = 16384;   // more than the header of a capture holds at its limits
  static constexpr std::int64_t MarkerBytes = 28;        // `[t, s], ` with a 16-digit t, at most
  static constexpr std::int64_t RowReserve = 64;         // the largest row or sample the next write can add after the size check
  static constexpr std::int64_t ResourceSamples = 45000; // 90% of the 50000 samples of one resource
  static constexpr std::int64_t FileSamples = 180000;    // 90% of the 200000 samples of one file
  static constexpr std::int64_t InputRows = 450000;      // 90% of the 500000 rows of a recording, events and applied together
  static constexpr std::int64_t AudioEvents = 100000;    // docs/audio-cues.md 2.8
  static constexpr std::int64_t VisualEvents = 150000;
  static constexpr std::int64_t SoftPercent = 90;
  static constexpr std::int64_t SoftBytes = Bytes / 10 * 9;

  // Files per session that the backend judges in one run: 3 for a series of session stability, 6 for the others.
  static int Segments(std::string_view format);
  // The decimal digits of a non-negative integer of at most 16 digits, by comparisons: no string, no allocation.
  static int Digits(std::int64_t n);
  static bool PerfFull(std::int64_t frames, std::int64_t bytes, std::int64_t markers, std::int64_t maxFrames);
  static bool StabilityFull(std::int64_t own, std::int64_t samples, std::int64_t bytes, std::int64_t head, std::int64_t maxOwn,
                            std::int64_t maxSamples);
  static bool InputFull(std::int64_t rows, std::int64_t bytes, std::int64_t head, std::int64_t maxRows);
  // The characters of an input-sequence `v` written as the shortest decimal, counted without building the text.
  static int DecimalLength(std::int64_t millionths);
  // The count from which a file looks for a quiet moment to end at: 90% of its cap, at least 1.
  static std::int64_t Soft(std::int64_t limit);
  // `audio_events` or `visual_events` when the array the row goes into is at its cap, `bytes` when the next row could
  // take the file over 6 MiB, "" when it need not end.
  static std::string AudioHard(bool isVisual, std::int64_t audio, std::int64_t visual, std::int64_t bytes, std::int64_t head,
                               std::int64_t maxAudio, std::int64_t maxVisual);
  static bool AudioSoft(std::int64_t audio, std::int64_t visual, std::int64_t bytes, std::int64_t head, std::int64_t maxAudio,
                        std::int64_t maxVisual);
};

}  // namespace exporters
}  // namespace shipcheck
