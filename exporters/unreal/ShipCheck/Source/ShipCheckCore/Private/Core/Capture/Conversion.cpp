#include "Core/Capture/Conversion.h"

#include <cmath>

namespace shipcheck {
namespace exporters {

std::int64_t Conversion::Usec(double seconds) {
  if (std::isnan(seconds) || std::isinf(seconds) || seconds < 0.0 || seconds > 9.0e9) return 0;
  return static_cast<std::int64_t>(std::floor(seconds * 1000000.0 + 0.5));
}

std::int64_t Conversion::Millionths(double value) {
  if (std::isnan(value) || std::isinf(value)) return Unrepresentable;
  const double scaled = value * 1000000.0;
  if (std::fabs(scaled) > 1.0e15) return Unrepresentable;
  if (scaled < 0.0) return -static_cast<std::int64_t>(std::floor(-scaled + 0.5));
  return static_cast<std::int64_t>(std::floor(scaled + 0.5));
}

std::int64_t Conversion::Button(bool pressed) { return pressed ? One : 0; }

}  // namespace exporters
}  // namespace shipcheck
