#include "Core/Model.h"

#include <charconv>
#include <limits>
#include <unordered_set>
#include <utility>

#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// The payload of a string, an array or an object, kept off the Value so a Value is three words.
struct Value::Heap {
  std::string text;
  std::vector<Value> items;
  std::vector<std::string> keys;  // an object's member names, parallel to `items`
};

Value::Value() = default;

Value::Value(const Value& other) : kind_(other.kind_), scalar_(other.scalar_) {
  if (other.heap_) heap_ = std::make_unique<Heap>(*other.heap_);
}

Value::Value(Value&& other) noexcept = default;

Value& Value::operator=(const Value& other) {
  if (this != &other) {
    Value copy(other);
    *this = std::move(copy);
  }
  return *this;
}

Value& Value::operator=(Value&& other) noexcept = default;

Value::~Value() = default;

Value Value::Bool(bool value) {
  Value v;
  v.kind_ = Kind::Bool;
  v.scalar_.boolean = value;
  return v;
}

Value Value::Int(std::int64_t value) {
  Value v;
  v.kind_ = Kind::Int;
  v.scalar_.integer = value;
  return v;
}

Value Value::Real(double value) {
  Value v;
  v.kind_ = Kind::Real;
  v.scalar_.real = value;
  return v;
}

Value Value::String(std::string text) {
  Value v;
  v.kind_ = Kind::String;
  v.heap_ = std::make_unique<Heap>();
  v.heap_->text = std::move(text);
  return v;
}

Value Value::Array() {
  Value v;
  v.kind_ = Kind::Array;
  v.heap_ = std::make_unique<Heap>();
  return v;
}

Value Value::Object() {
  Value v;
  v.kind_ = Kind::Object;
  v.heap_ = std::make_unique<Heap>();
  return v;
}

Value::Kind Value::kind() const { return kind_; }
bool Value::IsInt() const { return kind_ == Kind::Int; }
bool Value::IsString() const { return kind_ == Kind::String; }
bool Value::IsBool() const { return kind_ == Kind::Bool; }
bool Value::IsArray() const { return kind_ == Kind::Array; }
bool Value::IsObject() const { return kind_ == Kind::Object; }

bool Value::AsBool() const { return kind_ == Kind::Bool && scalar_.boolean; }
std::int64_t Value::AsInt() const { return kind_ == Kind::Int ? scalar_.integer : 0; }

const std::string& Value::AsString() const {
  static const std::string none;
  return kind_ == Kind::String ? heap_->text : none;
}

std::size_t Value::Size() const {
  if (kind_ != Kind::Array && kind_ != Kind::Object) return 0;
  return heap_->items.size();
}

const Value& Value::At(std::size_t index) const { return heap_->items[index]; }
Value& Value::At(std::size_t index) { return heap_->items[index]; }
void Value::Push(Value item) { heap_->items.push_back(std::move(item)); }

void Value::Remove(std::size_t index) {
  heap_->items.erase(heap_->items.begin() + static_cast<std::ptrdiff_t>(index));
}

std::size_t Value::IndexOf(std::string_view key) const {
  if (kind_ != Kind::Object) return kNone;
  for (std::size_t i = 0; i < heap_->keys.size(); i++) {
    if (heap_->keys[i] == key) return i;
  }
  return kNone;
}

bool Value::Has(std::string_view key) const { return IndexOf(key) != kNone; }

const Value& Value::Get(std::string_view key) const {
  static const Value none;
  const std::size_t at = IndexOf(key);
  return at == kNone ? none : heap_->items[at];
}

Value* Value::Find(std::string_view key) {
  const std::size_t at = IndexOf(key);
  return at == kNone ? nullptr : &heap_->items[at];
}

Value& Value::Set(std::string key, Value value) {
  const std::size_t at = IndexOf(key);
  if (at != kNone) {
    heap_->items[at] = std::move(value);
    return heap_->items[at];
  }
  heap_->keys.push_back(std::move(key));
  heap_->items.push_back(std::move(value));
  return heap_->items.back();
}

bool Value::Erase(std::string_view key) {
  const std::size_t at = IndexOf(key);
  if (at == kNone) return false;
  heap_->keys.erase(heap_->keys.begin() + static_cast<std::ptrdiff_t>(at));
  heap_->items.erase(heap_->items.begin() + static_cast<std::ptrdiff_t>(at));
  return true;
}

const std::vector<std::string>& Value::Keys() const {
  static const std::vector<std::string> none;
  return kind_ == Kind::Object ? heap_->keys : none;
}

bool Value::Equals(const Value& other) const {
  if (kind_ != other.kind_) return false;
  switch (kind_) {
    case Kind::Null:
      return true;
    case Kind::Bool:
      return scalar_.boolean == other.scalar_.boolean;
    case Kind::Int:
      return scalar_.integer == other.scalar_.integer;
    case Kind::Real:
      return scalar_.real == other.scalar_.real;
    case Kind::String:
      return heap_->text == other.heap_->text;
    case Kind::Array:
      if (Size() != other.Size()) return false;
      for (std::size_t i = 0; i < Size(); i++) {
        if (!At(i).Equals(other.At(i))) return false;
      }
      return true;
    case Kind::Object:
      if (Size() != other.Size()) return false;
      for (const std::string& key : heap_->keys) {
        if (!other.Has(key) || !Get(key).Equals(other.Get(key))) return false;
      }
      return true;
  }
  return false;
}

namespace {

// One pass over the text, no exception: `failed_at_` is the offset of the first error, or npos.
class Reader {
 public:
  explicit Reader(std::string_view text) : text_(text) {}

  Model::Parsed Run() {
    Model::Parsed parsed;
    if (text_.size() >= 3 && text_.substr(0, 3) == "\xEF\xBB\xBF") Fail();
    Value value = ReadValue(0);
    Space();
    if (!Failed() && at_ < text_.size()) Fail();
    if (Failed()) {
      parsed.line = 1;
      for (std::size_t i = 0; i < failed_at_ && i < text_.size(); i++) {
        if (text_[i] == '\n') parsed.line++;
      }
      return parsed;
    }
    parsed.ok = true;
    parsed.value = std::move(value);
    return parsed;
  }

 private:
  static constexpr std::size_t kNone = static_cast<std::size_t>(-1);

  bool Failed() const { return failed_at_ != kNone; }

  void Fail() {
    if (!Failed()) failed_at_ = at_;
  }

  bool AtEnd() const { return at_ >= text_.size(); }

  char Peek() const { return AtEnd() ? '\0' : text_[at_]; }

  void Space() {
    while (!AtEnd() && (text_[at_] == ' ' || text_[at_] == '\t' || text_[at_] == '\n' || text_[at_] == '\r')) at_++;
  }

  Value ReadValue(int depth) {
    Space();
    if (AtEnd()) {
      Fail();
      return Value();
    }
    const char c = text_[at_];
    if (c == '{') return ReadObject(depth);
    if (c == '[') return ReadArray(depth);
    if (c == '"') {
      std::string text;
      ReadString(text);
      return Value::String(std::move(text));
    }
    if (c == '-' || (c >= '0' && c <= '9')) return ReadNumber();
    if (Take("true")) return Value::Bool(true);
    if (Take("false")) return Value::Bool(false);
    if (Take("null")) return Value();
    Fail();
    return Value();
  }

  bool Take(std::string_view word) {
    if (text_.substr(at_, word.size()) != word) return false;
    at_ += word.size();
    return true;
  }

  Value ReadObject(int depth) {
    if (depth >= Model::MaxDepth) {
      Fail();
      return Value();
    }
    Value object = Value::Object();
    std::unordered_set<std::string> seen;
    at_++;
    Space();
    if (Peek() == '}') {
      at_++;
      return object;
    }
    while (!Failed()) {
      Space();
      if (Peek() != '"') {
        Fail();
        break;
      }
      std::string key;
      ReadString(key);
      if (Failed()) break;
      if (!seen.insert(key).second) {
        Fail();
        break;
      }
      Space();
      if (Peek() != ':') {
        Fail();
        break;
      }
      at_++;
      Value member = ReadValue(depth + 1);
      if (Failed()) break;
      object.Set(std::move(key), std::move(member));
      Space();
      const char next = Peek();
      if (next == ',') {
        at_++;
      } else if (next == '}') {
        at_++;
        return object;
      } else {
        Fail();
      }
    }
    return Value();
  }

  Value ReadArray(int depth) {
    if (depth >= Model::MaxDepth) {
      Fail();
      return Value();
    }
    Value array = Value::Array();
    at_++;
    Space();
    if (Peek() == ']') {
      at_++;
      return array;
    }
    while (!Failed()) {
      Value item = ReadValue(depth + 1);
      if (Failed()) break;
      array.Push(std::move(item));
      Space();
      const char next = Peek();
      if (next == ',') {
        at_++;
      } else if (next == ']') {
        at_++;
        return array;
      } else {
        Fail();
      }
    }
    return Value();
  }

  // Reads the string that starts at the opening quote into `out`.
  void ReadString(std::string& out) {
    at_++;
    while (!Failed()) {
      if (AtEnd()) {
        Fail();
        return;
      }
      const unsigned char c = static_cast<unsigned char>(text_[at_]);
      if (c == '"') {
        at_++;
        return;
      }
      if (c < 0x20) {
        Fail();
        return;
      }
      if (c != '\\') {
        std::int32_t code = 0;
        const std::size_t used = Text::Decode(text_, at_, code, false);
        if (used == 0) {
          Fail();
          return;
        }
        out.append(text_.substr(at_, used));
        at_ += used;
        continue;
      }
      at_++;
      ReadEscape(out);
    }
  }

  void ReadEscape(std::string& out) {
    if (AtEnd()) {
      Fail();
      return;
    }
    const char e = text_[at_++];
    switch (e) {
      case '"': out.push_back('"'); return;
      case '\\': out.push_back('\\'); return;
      case '/': out.push_back('/'); return;
      case 'b': out.push_back('\b'); return;
      case 'f': out.push_back('\f'); return;
      case 'n': out.push_back('\n'); return;
      case 'r': out.push_back('\r'); return;
      case 't': out.push_back('\t'); return;
      case 'u': break;
      default: at_--; Fail(); return;
    }
    std::int32_t code = ReadHex();
    if (Failed()) return;
      // Same as the Godot and Unity cores: a lone surrogate escape stays a code point of its own (here the 3-byte form that
    // Text::Decode reads back), every label check refuses it, so it is never written; raw surrogate bytes are refused here.
  // A high surrogate escape followed by a low one is one code point; a lone one is kept as it is.
    if (code >= 0xD800 && code <= 0xDBFF && text_.substr(at_, 2) == "\\u") {
      const std::size_t before = at_;
      at_ += 2;
      const std::int32_t low = ReadHex();
      if (!Failed() && low >= 0xDC00 && low <= 0xDFFF) {
        code = 0x10000 + ((code - 0xD800) << 10) + (low - 0xDC00);
      } else if (!Failed()) {
        at_ = before;
      }
    }
    Text::Append(out, code);
  }

  std::int32_t ReadHex() {
    if (at_ + 4 > text_.size()) {
      Fail();
      return 0;
    }
    std::int32_t code = 0;
    for (int i = 0; i < 4; i++) {
      const char c = text_[at_];
      int digit = -1;
      if (c >= '0' && c <= '9') digit = c - '0';
      else if (c >= 'a' && c <= 'f') digit = c - 'a' + 10;
      else if (c >= 'A' && c <= 'F') digit = c - 'A' + 10;
      if (digit < 0) {
        Fail();
        return 0;
      }
      code = code * 16 + digit;
      at_++;
    }
    return code;
  }

  std::size_t Digits() {
    std::size_t count = 0;
    while (!AtEnd() && text_[at_] >= '0' && text_[at_] <= '9') {
      at_++;
      count++;
    }
    return count;
  }

  Value ReadNumber() {
    const std::size_t start = at_;
    bool integral = true;
    if (Peek() == '-') at_++;
    if (Peek() == '0') {
      at_++;
    } else if (Peek() >= '1' && Peek() <= '9') {
      Digits();
    } else {
      Fail();
      return Value();
    }
    if (Peek() == '.') {
      integral = false;
      at_++;
      if (Digits() == 0) Fail();
    }
    if (Peek() == 'e' || Peek() == 'E') {
      integral = false;
      at_++;
      if (Peek() == '+' || Peek() == '-') at_++;
      if (Digits() == 0) Fail();
    }
    if (Failed()) return Value();
    const char* begin = text_.data() + start;
    const char* end = text_.data() + at_;
    if (integral) {
      std::int64_t whole = 0;
      const auto result = std::from_chars(begin, end, whole);
      if (result.ec == std::errc()) return Value::Int(whole);
    }
    double real = 0;
    const auto result = std::from_chars(begin, end, real);
    if (result.ec == std::errc::result_out_of_range) real = std::numeric_limits<double>::infinity();
    return Value::Real(real);
  }

  std::string_view text_;
  std::size_t at_ = 0;
  std::size_t failed_at_ = kNone;
};

}  // namespace

Model::Parsed Model::FromJson(std::string_view text) { return Reader(text).Run(); }

}  // namespace exporters
}  // namespace shipcheck
