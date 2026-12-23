#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <string_view>
#include <vector>

namespace shipcheck {
namespace exporters {

// The model is plain data with the format's member names (docs/exporters.md 4.1): null, bool, 64-bit integer,
// real, string (UTF-8), array and object. An object keeps its members in the order they were added, which the
// conformance vectors and the problem lists rely on. No engine type is held here and no exception is thrown.
class Value {
 public:
  enum class Kind : std::uint8_t { Null, Bool, Int, Real, String, Array, Object };

  Value();
  Value(const Value& other);
  Value(Value&& other) noexcept;
  Value& operator=(const Value& other);
  Value& operator=(Value&& other) noexcept;
  ~Value();

  static Value Bool(bool value);
  static Value Int(std::int64_t value);
  static Value Real(double value);
  static Value String(std::string text);
  static Value Array();
  static Value Object();

  Kind kind() const;
  bool IsInt() const;
  bool IsString() const;
  bool IsBool() const;
  bool IsArray() const;
  bool IsObject() const;

  bool AsBool() const;
  std::int64_t AsInt() const;
  const std::string& AsString() const;

  // Array: the items. Object: the number of members.
  std::size_t Size() const;
  const Value& At(std::size_t index) const;
  Value& At(std::size_t index);
  void Push(Value item);
  void Remove(std::size_t index);

  // Object: `Get` is a null Value when the member is absent.
  bool Has(std::string_view key) const;
  const Value& Get(std::string_view key) const;
  Value* Find(std::string_view key);
  Value& Set(std::string key, Value value);
  bool Erase(std::string_view key);
  const std::vector<std::string>& Keys() const;

  // Deep equality; an object's members may be in any order; an integer never equals a real.
  bool Equals(const Value& other) const;

 private:
  struct Heap;
  static constexpr std::size_t kNone = static_cast<std::size_t>(-1);
  std::size_t IndexOf(std::string_view key) const;
  Kind kind_ = Kind::Null;
  union Scalar {
    bool boolean;
    std::int64_t integer;
    double real;
  } scalar_ = {};
  std::unique_ptr<Heap> heap_;
};

// Turns JSON text (a conformance vector, a developer's table) into a Value, strictly (RFC 8259) and exactly:
//   - an integer literal (no `.`, no exponent) in the range of a 64-bit integer is an Int, any other number is a
//     Real, so 9007199254740993 stays exact and `3.0` is not an integer (a validator refuses it as `wrong_type`);
//   - a duplicate key, a trailing comma, a leading zero, a control character in a string, an unknown escape, text
//     after the value, invalid UTF-8, a byte order mark and containers nested deeper than MaxDepth are errors;
//   - a lone surrogate escape is kept as that code point (three bytes), so a validator can refuse the label.
class Model {
 public:
  static constexpr int MaxDepth = 128;

  struct Parsed {
    bool ok = false;
    Value value;
    int line = 0;  // the 1-based line of the first error, 0 when ok
  };

  static Parsed FromJson(std::string_view text);
};

}  // namespace exporters
}  // namespace shipcheck
