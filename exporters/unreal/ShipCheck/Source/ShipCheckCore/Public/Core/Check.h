#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <unordered_set>

#include "Core/Model.h"
#include "Core/Problems.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// Checks shared by the seven validators: types, ranges, member lists, ids, labels and rows. Every check reports
// into a Problems and returns whether the value passed, so a caller can skip the checks that depend on it. The
// model is plain data (docs/exporters.md 4.1): see Value.
class Check {
 public:
  static constexpr std::int64_t MaxSafe = 9007199254740991;  // 2^53 - 1, the largest integer of every format
  static constexpr int LabelMax = 120;
  static constexpr const char* ExporterMember = "x-exporter";

  // A grammar is written `^...$` and matches the whole text: `$` never allows a trailing line feed. The subset
  // of expressions the formats use: literals, `\.`, classes `[a-z_.-]` and negated classes `[^\\:]` (whole UTF-8 code points, ASCII members only), groups `( )`, and the quantifiers
  // `?`, `+`, `{n}` and `{m,n}`. A pattern outside the subset matches nothing.
  static bool Matches(std::string_view pattern, std::string_view text);

  // The integer inside a value already checked by Integer or Row.
  static std::int64_t N(const Value& value);

  // `value` is an object whose members are all in `allowed` and include every one of `required`.
  static bool Object(Problems& report, const Value& value, std::string_view pointer, const Names& allowed, const Names& required);

  // Every one of `keys` is a member of `value` (a missing one was already reported by Object, so the checks that
  // need it are skipped instead of reporting it twice).
  static bool Present(const Value& value, const Names& keys);

  // `value` is an array of `low` to `high` items: an empty one under a low of 1 is `invalid_value`.
  static bool Array(Problems& report, const Value& value, std::string_view pointer, std::size_t low, std::size_t high);

  // An integer from `low` to `high`; anything that is not an integer (a real, a string) is `wrong_type`.
  static bool Integer(Problems& report, const Value& value, std::string_view pointer, std::int64_t low, std::int64_t high);

  static bool Boolean(Problems& report, const Value& value, std::string_view pointer);

  // A string that matches `pattern` (an id grammar, a colour, a platform).
  static bool Token(Problems& report, const Value& value, std::string_view pointer, std::string_view pattern);

  // One of a fixed set of strings (`kind`, `role`, `unit`).
  static bool Choice(Problems& report, const Value& value, std::string_view pointer, const Names& allowed);

  // A free-text label: 1 to `most` code points, no control character and no lone surrogate. An empty label is
  // never written (docs/exporters.md 3), so the model leaves the member out instead.
  static bool Label(Problems& report, const Value& value, std::string_view pointer, std::size_t most);

  // No control character (category Cc: U+0000 to U+001F, U+007F to U+009F), no surrogate and no ill-formed byte.
  static bool Printable(std::string_view text);
  static bool PrintableCode(std::int32_t code);

  // The label rule a seam applies to engine text before it goes into a model (docs/exporters.md 3): the control
  // characters and surrogates removed, then cut to `most` code points. A label may be altered where an id may
  // not. The result may be "", which means "leave the member out".
  static std::string CleanLabel(std::string_view text, std::size_t most = LabelMax);

  // A row: an array of exactly `count` integers. Returns false (and reports) when it is not one.
  static bool Row(Problems& report, const Value& value, std::string_view pointer, std::size_t count);

  // The members every format shares at the top level: `format` and `formatVersion` (optional in the model, the
  // writer always writes them, but exact when given) and the one optional `x-exporter` label.
  static void Header(Problems& report, const Value& model, std::string_view format);

  // The members of a labels object (`recording`, `capture`, `log`, `export`, `session`): each a label.
  static void Labels(Problems& report, const Value& value, std::string_view pointer, const Names& names, std::size_t most = LabelMax);

  // Ids of a list are unique: the second of a pair is `duplicate_name` (the caller checked the grammar).
  static void Unique(Problems& report, std::unordered_set<std::string>& seen, const std::string& value, std::string_view pointer,
                     std::string_view problem = "duplicate_name");
};

}  // namespace exporters
}  // namespace shipcheck
