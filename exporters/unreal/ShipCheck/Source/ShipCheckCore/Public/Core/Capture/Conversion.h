#pragma once

#include <cstdint>

namespace shipcheck {
namespace exporters {

// The conversions from an engine's floats to the integers of the formats, each with its one documented rounding
// (docs/exporters.md 3, "Integers only"). A value that cannot be represented gives a value the capture refuses and
// counts, never a made-up number.
class Conversion {
 public:
  // A value that no control accepts, for a float that cannot become millionths (not a number, far too large).
  static constexpr std::int64_t Unrepresentable = 1152921504606846976LL;
  static constexpr std::int64_t One = 1000000;

  // Seconds as a float to whole microseconds, half up. A negative or non-finite value gives 0, which the row check drops.
  static std::int64_t Usec(double seconds);
  // A float of the engine to whole millionths, half away from zero: the one rounding of the recording.
  static std::int64_t Millionths(double value);
  // A button as the format writes it: exactly 0 or 1 (in millionths).
  static std::int64_t Button(bool pressed);
};

}  // namespace exporters
}  // namespace shipcheck
