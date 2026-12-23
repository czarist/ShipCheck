#pragma once

#include <array>
#include <optional>
#include <string>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

using Rgba = std::array<int, 4>;
using Rgb = std::array<int, 3>;

// Colours of the UI exports as integers (docs/ui-contrast.md 2.7 and 4.2). The engine gives floats from 0 to 1; the
// first thing the seam does is `Pack` them into four ints from 0 to 255 (red, green, blue, alpha), and from then on
// every step is integer arithmetic, so the same scene gives the same bytes on any machine.
class Colour {
 public:
  static constexpr const char* HexText = "^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$";

  // One channel of the engine, 0.0 to 1.0, as 0 to 255: the nearest integer, a half rounds up; not a number is 0.
  static int Channel(double value);
  static Rgba Pack(double red, double green, double blue, double alpha);
  // x * y / 255 rounded to the nearest integer: how a tint (the modulate of a node) scales a channel.
  static int Scale(int x, int y);
  // A colour times a tint, channel by channel (a tint of 255 everywhere changes nothing).
  static Rgba Tint(const Rgba& colour, const Rgba& by);
  // `top` (with its alpha) composited over the opaque `base` (three channels), in the encoded sRGB values as the
  // format says (4.2): c = floor((a * f + (255 - a) * b + 127) / 255).
  static Rgb Over(const Rgba& top, const Rgb& base);
  // `#rrggbb`, or `#rrggbbaa` when the alpha is below 255 (lower case: the writer's one spelling).
  static std::string Hex(const Rgba& colour);
  // The four channels of a `#rrggbb` or `#rrggbbaa` text; nothing when it is not one (any other kind of value too).
  static std::optional<Rgba> Parse(const Value& text);
};

}  // namespace exporters
}  // namespace shipcheck
