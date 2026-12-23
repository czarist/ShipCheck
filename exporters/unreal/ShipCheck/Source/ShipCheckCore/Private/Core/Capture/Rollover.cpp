#include "Core/Capture/Rollover.h"

#include <algorithm>

namespace shipcheck {
namespace exporters {

int Rollover::Segments(std::string_view format) { return format == "session_stability" ? 3 : 6; }

int Rollover::Digits(std::int64_t n) {
  if (n < 100000000) {
    if (n < 10000) {
      if (n < 100) return n < 10 ? 1 : 2;
      return n < 1000 ? 3 : 4;
    }
    if (n < 1000000) return n < 100000 ? 5 : 6;
    return n < 10000000 ? 7 : 8;
  }
  if (n < 1000000000000LL) {
    if (n < 10000000000LL) return n < 1000000000 ? 9 : 10;
    return n < 100000000000LL ? 11 : 12;
  }
  if (n < 100000000000000LL) return n < 10000000000000LL ? 13 : 14;
  return n < 1000000000000000LL ? 15 : 16;
}

bool Rollover::PerfFull(std::int64_t frames, std::int64_t bytes, std::int64_t markers, std::int64_t maxFrames) {
  return frames >= maxFrames || markers >= Markers || HeaderReserve + markers * MarkerBytes + bytes >= Bytes;
}

bool Rollover::StabilityFull(std::int64_t own, std::int64_t samples, std::int64_t bytes, std::int64_t head, std::int64_t maxOwn,
                             std::int64_t maxSamples) {
  return own >= maxOwn || samples >= maxSamples || head + bytes + RowReserve >= Bytes;
}

bool Rollover::InputFull(std::int64_t rows, std::int64_t bytes, std::int64_t head, std::int64_t maxRows) {
  return rows >= maxRows || head + bytes + RowReserve >= Bytes;
}

int Rollover::DecimalLength(std::int64_t millionths) {
  const std::int64_t magnitude = millionths < 0 ? -millionths : millionths;
  int length = Digits(magnitude / 1000000) + (millionths < 0 ? 1 : 0);
  std::int64_t fraction = magnitude % 1000000;
  if (fraction == 0) return length;
  int places = 6;
  while (fraction % 10 == 0) {
    fraction /= 10;
    places--;
  }
  return length + 1 + places;
}

std::int64_t Rollover::Soft(std::int64_t limit) { return std::max<std::int64_t>(1, limit * SoftPercent / 100); }

std::string Rollover::AudioHard(bool isVisual, std::int64_t audio, std::int64_t visual, std::int64_t bytes, std::int64_t head,
                                std::int64_t maxAudio, std::int64_t maxVisual) {
  if (head + bytes + RowReserve >= Bytes) return "bytes";
  if (isVisual) return visual >= maxVisual ? "visual_events" : "";
  return audio >= maxAudio ? "audio_events" : "";
}

bool Rollover::AudioSoft(std::int64_t audio, std::int64_t visual, std::int64_t bytes, std::int64_t head, std::int64_t maxAudio,
                         std::int64_t maxVisual) {
  return audio >= Soft(maxAudio) || visual >= Soft(maxVisual) || head + bytes >= SoftBytes;
}

}  // namespace exporters
}  // namespace shipcheck
