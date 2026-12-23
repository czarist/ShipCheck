#include "Core/Ui/Colour.h"

#include <cmath>

#include "Core/Check.h"

namespace shipcheck {
namespace exporters {

namespace {

int Div255(int n) { return n / 255; }

int Digit(char c) { return c <= '9' ? c - '0' : (c | 0x20) - 'a' + 10; }

int Pair(const std::string& text, std::size_t at) { return Digit(text[at]) * 16 + Digit(text[at + 1]); }

void Put(std::string& out, int value) {
  static const char digits[] = "0123456789abcdef";
  out.push_back(digits[(value >> 4) & 15]);
  out.push_back(digits[value & 15]);
}

}  // namespace

int Colour::Channel(double value) {
  const double scaled = std::floor(value * 255.0 + 0.5);
  if (std::isnan(scaled) || scaled < 0) return 0;
  return scaled > 255 ? 255 : static_cast<int>(scaled);
}

Rgba Colour::Pack(double red, double green, double blue, double alpha) { return {Channel(red), Channel(green), Channel(blue), Channel(alpha)}; }

int Colour::Scale(int x, int y) { return Div255(x * y + 127); }

Rgba Colour::Tint(const Rgba& colour, const Rgba& by) {
  return {Scale(colour[0], by[0]), Scale(colour[1], by[1]), Scale(colour[2], by[2]), Scale(colour[3], by[3])};
}

Rgb Colour::Over(const Rgba& top, const Rgb& base) {
  const int a = top[3];
  Rgb result{};
  for (std::size_t i = 0; i < 3; i++) result[i] = Div255(a * top[i] + (255 - a) * base[i] + 127);
  return result;
}

std::string Colour::Hex(const Rgba& colour) {
  std::string text = "#";
  for (std::size_t i = 0; i < 3; i++) Put(text, colour[i]);
  if (colour[3] < 255) Put(text, colour[3]);
  return text;
}

std::optional<Rgba> Colour::Parse(const Value& text) {
  if (!text.IsString() || !Check::Matches(HexText, text.AsString())) return std::nullopt;
  const std::string& value = text.AsString();
  Rgba result{};
  for (std::size_t i = 0; i < 3; i++) result[i] = Pair(value, 1 + 2 * i);
  result[3] = value.size() == 9 ? Pair(value, 7) : 255;
  return result;
}

}  // namespace exporters
}  // namespace shipcheck
