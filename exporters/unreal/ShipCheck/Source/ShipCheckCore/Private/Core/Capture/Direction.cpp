#include "Core/Capture/Direction.h"

#include <cmath>

namespace shipcheck {
namespace exporters {

int Direction::Sector(int degrees) {
  const int turn = ((degrees % Turn) + Turn) % Turn;
  return (turn + Half) % Turn / Width + 1;
}

int Direction::Angle(double facingX, double facingY, double targetX, double targetY) {
  if ((facingX == 0.0 && facingY == 0.0) || (targetX == 0.0 && targetY == 0.0)) return None;
  const double radians = std::atan2(facingX * targetY - facingY * targetX, facingX * targetX + facingY * targetY);
  if (std::isnan(radians)) return None;
  return static_cast<int>(std::round(radians * (180.0 / 3.14159265358979323846)));
}

int Direction::FromVectors(double facingX, double facingY, double targetX, double targetY) {
  const int degrees = Angle(facingX, facingY, targetX, targetY);
  return degrees == None ? 0 : Sector(degrees);
}

int Direction::FromForwardRight(double forward, double right) { return FromVectors(0.0, -1.0, right, -forward); }

}  // namespace exporters
}  // namespace shipcheck
