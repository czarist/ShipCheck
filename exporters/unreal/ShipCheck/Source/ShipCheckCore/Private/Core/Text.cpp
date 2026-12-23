#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

std::string Text::Str(std::int64_t value) {
  if (value == 0) return "0";
  const bool negative = value < 0;
  // The magnitude as unsigned, so the smallest 64-bit integer needs no special case.
  std::uint64_t magnitude = negative ? (~static_cast<std::uint64_t>(value) + 1) : static_cast<std::uint64_t>(value);
  std::string digits;
  while (magnitude > 0) {
    digits.insert(digits.begin(), static_cast<char>('0' + magnitude % 10));
    magnitude /= 10;
  }
  return negative ? "-" + digits : digits;
}

std::string Text::Str(const Value& value) {
  switch (value.kind()) {
    case Value::Kind::String:
      return value.AsString();
    case Value::Kind::Bool:
      return value.AsBool() ? "true" : "false";
    case Value::Kind::Int:
      return Str(value.AsInt());
    default:
      return "";
  }
}

std::size_t Text::Decode(std::string_view text, std::size_t at, std::int32_t& code, bool surrogates) {
  const auto byte = [&](std::size_t i) { return static_cast<std::uint32_t>(static_cast<unsigned char>(text[i])); };
  const std::uint32_t first = byte(at);
  if (first < 0x80) {
    code = static_cast<std::int32_t>(first);
    return 1;
  }
  std::size_t length = 0;
  std::uint32_t value = 0;
  std::uint32_t least = 0;
  if (first >= 0xC2 && first <= 0xDF) {
    length = 2;
    value = first & 0x1F;
    least = 0x80;
  } else if (first >= 0xE0 && first <= 0xEF) {
    length = 3;
    value = first & 0x0F;
    least = 0x800;
  } else if (first >= 0xF0 && first <= 0xF4) {
    length = 4;
    value = first & 0x07;
    least = 0x10000;
  } else {
    return 0;
  }
  if (at + length > text.size()) return 0;
  for (std::size_t i = 1; i < length; i++) {
    const std::uint32_t next = byte(at + i);
    if ((next & 0xC0) != 0x80) return 0;
    value = (value << 6) | (next & 0x3F);
  }
  if (value < least || value > 0x10FFFF) return 0;
  if (!surrogates && value >= 0xD800 && value <= 0xDFFF) return 0;
  code = static_cast<std::int32_t>(value);
  return length;
}

void Text::Append(std::string& out, std::int32_t code) {
  auto put = [&out](std::uint32_t byte) { out.push_back(static_cast<char>(static_cast<unsigned char>(byte))); };
  std::uint32_t value = static_cast<std::uint32_t>(code);
  if (code < 0 || value > 0x10FFFF) value = 0xFFFD;
  if (value < 0x80) {
    put(value);
  } else if (value < 0x800) {
    put(0xC0 | (value >> 6));
    put(0x80 | (value & 0x3F));
  } else if (value < 0x10000) {
    put(0xE0 | (value >> 12));
    put(0x80 | ((value >> 6) & 0x3F));
    put(0x80 | (value & 0x3F));
  } else {
    put(0xF0 | (value >> 18));
    put(0x80 | ((value >> 12) & 0x3F));
    put(0x80 | ((value >> 6) & 0x3F));
    put(0x80 | (value & 0x3F));
  }
}

std::vector<std::int32_t> Text::CodePoints(std::string_view text) {
  std::vector<std::int32_t> points;
  points.reserve(text.size());
  std::size_t at = 0;
  while (at < text.size()) {
    std::int32_t code = 0;
    const std::size_t used = Decode(text, at, code, true);
    if (used == 0) {
      points.push_back(-1);
      at++;
    } else {
      points.push_back(code);
      at += used;
    }
  }
  return points;
}

std::size_t Text::Length(std::string_view text) {
  std::size_t count = 0;
  std::size_t at = 0;
  while (at < text.size()) {
    std::int32_t code = 0;
    const std::size_t used = Decode(text, at, code, true);
    at += used == 0 ? 1 : used;
    count++;
  }
  return count;
}

std::string Text::Left(std::string_view text, std::size_t count) {
  std::size_t at = 0;
  std::size_t seen = 0;
  while (at < text.size() && seen < count) {
    std::int32_t code = 0;
    const std::size_t used = Decode(text, at, code, true);
    at += used == 0 ? 1 : used;
    seen++;
  }
  return std::string(text.substr(0, at));
}

std::string Text::Quote(std::string_view text) {
  std::string out = "\"";
  for (const char c : text) {
    if (c == '"' || c == '\\') out.push_back('\\');
    out.push_back(c);
  }
  out.push_back('"');
  return out;
}

std::string Text::Lower(std::string_view text) {
  std::string out(text);
  for (char& c : out) {
    if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
  }
  return out;
}

std::string Text::Millionths(std::int64_t value) {
  const std::uint64_t magnitude = value < 0 ? (~static_cast<std::uint64_t>(value) + 1) : static_cast<std::uint64_t>(value);
  const std::string sign = value < 0 ? "-" : "";
  const std::uint64_t whole = magnitude / 1000000;
  const std::uint64_t fraction = magnitude % 1000000;
  const std::string wholeText = Str(static_cast<std::int64_t>(whole));
  if (fraction == 0) return whole != 0 ? sign + wholeText : "0";
  std::string digits = Str(static_cast<std::int64_t>(fraction));
  digits.insert(0, 6 - digits.size(), '0');
  while (digits.back() == '0') digits.pop_back();
  return sign + wholeText + "." + digits;
}

std::string Text::Scalar(const Value& value) {
  if (value.IsString()) return Quote(value.AsString());
  return Str(value);
}

std::vector<std::string> Text::Members(const Value& source, const Names& order, const Raw& raw) {
  std::vector<std::string> parts;
  for (const std::string_view key : order) {
    const auto found = raw.find(std::string(key));
    if (found != raw.end()) {
      parts.push_back(Quote(key) + ": " + found->second);
    } else if (source.Has(key)) {
      parts.push_back(Quote(key) + ": " + Scalar(source.Get(key)));
    }
  }
  return parts;
}

std::string Text::Compact(const Value& source, const Names& order, const Raw& raw) {
  return "{" + Join(Members(source, order, raw), ", ") + "}";
}

std::string Text::Spaced(const Value& source, const Names& order, const Raw& raw) {
  return "{ " + Join(Members(source, order, raw), ", ") + " }";
}

std::string Text::Strings(const Value& list) {
  std::vector<std::string> parts;
  for (std::size_t i = 0; i < list.Size(); i++) parts.push_back(Quote(list.At(i).AsString()));
  return "[" + Join(parts, ", ") + "]";
}

std::string Text::Row(const Value& row) {
  std::string out = "[";
  for (std::size_t i = 0; i < row.Size(); i++) {
    if (i > 0) out.push_back(',');
    out += Str(row.At(i));
  }
  out.push_back(']');
  return out;
}

std::string Text::SpacedRows(const Value& rows) {
  std::vector<std::string> parts;
  for (std::size_t r = 0; r < rows.Size(); r++) {
    std::vector<std::string> items;
    const Value& row = rows.At(r);
    for (std::size_t i = 0; i < row.Size(); i++) items.push_back(Str(row.At(i)));
    parts.push_back("[" + Join(items, ", ") + "]");
  }
  return "[" + Join(parts, ", ") + "]";
}

std::string Text::Block(const std::vector<std::string>& lines) {
  if (lines.empty()) return "";
  return Join(lines, ",\n") + "\n";
}

std::string Text::Join(const std::vector<std::string>& parts, std::string_view separator) {
  std::string out;
  for (std::size_t i = 0; i < parts.size(); i++) {
    if (i > 0) out.append(separator);
    out += parts[i];
  }
  return out;
}

}  // namespace exporters
}  // namespace shipcheck
