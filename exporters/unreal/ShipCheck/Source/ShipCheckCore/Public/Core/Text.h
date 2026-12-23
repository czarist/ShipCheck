#pragma once

#include <cstdint>
#include <map>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// A list of names (the members a format allows, the values a choice takes). Views of string literals.
using Names = std::vector<std::string_view>;

// Members written as they are given, not as a model scalar (a nested row, a list): key to JSON text.
using Raw = std::map<std::string, std::string>;

// The pieces of the canonical writers (docs/exporters.md 4.1). Every number is written from an integer by text,
// never through a float or a locale; strings are UTF-8 with only `"` and `\` escaped (a validated model holds no
// control character). Two object styles exist because the section 8.2 layouts use both: `Compact` is
// `{"a": 1, "b": 2}` and `Spaced` is `{ "a": 1, "b": 2 }`. Strings are UTF-8 std::string; a document is the same.
class Text {
 public:
  // A whole number as text.
  static std::string Str(std::int64_t value);

  // The text of a model scalar or a problem parameter: a string as is, a bool, an integer; "" for the rest.
  static std::string Str(const Value& value);

  // Decodes the code point at `at` of UTF-8 `text`. Returns the number of bytes it takes, or 0 when the bytes there
  // are not well-formed (a stray continuation byte, a truncated or overlong sequence, over U+10FFFF, and a
  // surrogate unless `surrogates` is true: the reader keeps a lone surrogate escape as its three bytes).
  static std::size_t Decode(std::string_view text, std::size_t at, std::int32_t& code, bool surrogates);

  // Appends `code` as UTF-8 (a surrogate as its three bytes, anything above U+10FFFF as U+FFFD).
  static void Append(std::string& out, std::int32_t code);

  // The code points of a string; an ill-formed byte is -1 (one per byte).
  static std::vector<std::int32_t> CodePoints(std::string_view text);

  // The number of code points (an ill-formed byte counts as one).
  static std::size_t Length(std::string_view text);

  // The first `count` code points.
  static std::string Left(std::string_view text, std::size_t count);

  // A JSON string literal.
  static std::string Quote(std::string_view text);

  // `text` with A to Z turned into a to z (a colour; ids and labels keep their case).
  static std::string Lower(std::string_view text);

  // An integer count of millionths as the shortest decimal: 0, 1, -1, 0.005, -0.123456 (no exponent, no trailing
  // zero, never -0). The input-sequence `v` (docs/input-sequence.md 3.1).
  static std::string Millionths(std::int64_t value);

  // The JSON text of a scalar of a model: string, bool or integer.
  static std::string Scalar(const Value& value);

  // `{"a": 1, "b": 2}` from the members of `source` named in `order`, in that order, skipping absent ones.
  static std::string Compact(const Value& source, const Names& order, const Raw& raw = Raw());

  // `{ "a": 1, "b": 2 }`, the same members as Compact.
  static std::string Spaced(const Value& source, const Names& order, const Raw& raw = Raw());

  // `["a", "b"]`: a list of strings with the separator `", "` (`[]` when empty).
  static std::string Strings(const Value& list);

  // `[1,2,3]`: a row of integers with no space.
  static std::string Row(const Value& row);

  // `[[1, 2], [3, 4]]`: rows written as one line with the separator `", "` (the markers of a capture).
  static std::string SpacedRows(const Value& rows);

  // Lines joined with `,` after every one but the last, then one LF when there is any: the block between an
  // opening `[` line and its closing `]` line.
  static std::string Block(const std::vector<std::string>& lines);

  // `parts` joined with `separator`.
  static std::string Join(const std::vector<std::string>& parts, std::string_view separator);

 private:
  static std::vector<std::string> Members(const Value& source, const Names& order, const Raw& raw);
};

}  // namespace exporters
}  // namespace shipcheck
