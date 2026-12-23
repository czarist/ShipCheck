#pragma once

#include <cstdint>

namespace shipcheck {
namespace exporters {

// The direction of a sound or a visual event as the eight sectors of docs/audio-cues.md 2.7, from a whole-degree
// angle (docs/exporters.md 3.6). Sectors are numbered clockwise from the way the listener faces: 1 front, 2 front
// right, 3 right, 4 back right, 5 back, 6 back left, 7 left, 8 front left; 0 means no direction. Each sector is 45
// whole degrees wide and the front one is -22 to 22 degrees, so a boundary never falls between two whole degrees: 22 is
// the front, 23 is the front right, 337 is the front left and 338 is the front. The core takes plain numbers, never an
// engine vector type, so the engine seam only has to measure the two axes.
class Direction {
 public:
  static constexpr int Sectors = 8;
  static constexpr int Turn = 360;
  static constexpr int Width = 45;
  static constexpr int Half = 22;
  static constexpr int None = -1000;  // the `angle` of a target that has none

  // The sector 1 to 8 of an angle in whole degrees, clockwise from the facing direction (negative ones count anticlockwise).
  static int Sector(int degrees);
  // The angle in whole degrees (half away from zero), clockwise as seen from above, from the vector `facing` to the
  // vector `target`, both in a plane whose second axis points down the screen. None when it does not exist (a zero
  // vector or a value that is not a number): never a made-up direction.
  static int Angle(double facingX, double facingY, double targetX, double targetY);
  // The sector of `target` seen from a listener that faces `facing`, 0 when there is no angle.
  static int FromVectors(double facingX, double facingY, double targetX, double targetY);
  // The sector of a source at `forward` and `right` in the listener's own frame (Unreal: X forward, Y right, Z up, so
  // the seam passes the local X and Y); only the horizontal angle counts. 0 for a source at the listener.
  static int FromForwardRight(double forward, double right);
};

}  // namespace exporters
}  // namespace shipcheck
