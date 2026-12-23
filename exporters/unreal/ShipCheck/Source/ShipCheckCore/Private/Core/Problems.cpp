#include "Core/Problems.h"

#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

void Problems::Add(std::string_view problem, std::string_view pointer) {
  if (full_) return;
  if (items_.size() == static_cast<std::size_t>(Max)) {
    items_.push_back(Make("more_problems", ""));
    full_ = true;
    return;
  }
  items_.push_back(Make(problem, Text::Left(pointer, PointerMax)));
}

bool Problems::Ok() const { return items_.empty(); }

bool Problems::Full() const { return full_; }

const std::vector<Value>& Problems::Items() const { return items_; }

Value Problems::Make(std::string_view problem, std::string_view pointer) {
  Value item = Value::Object();
  item.Set("code", Value::String(Code));
  item.Set("problem", Value::String(std::string(problem)));
  item.Set("pointer", Value::String(std::string(pointer)));
  return item;
}

std::string Problems::At(std::string_view base, std::string_view key) {
  std::string out(base);
  out.push_back('/');
  for (const char c : key) {
    if (c == '~') out += "~0";
    else if (c == '/') out += "~1";
    else out.push_back(c);
  }
  return out;
}

std::string Problems::At(std::string_view base, std::size_t index) {
  return At(base, Text::Str(static_cast<std::int64_t>(index)));
}

}  // namespace exporters
}  // namespace shipcheck
