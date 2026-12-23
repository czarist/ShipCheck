#include "Core/Build/Notes.h"

namespace shipcheck {
namespace exporters {

void Notes::Note(std::string_view code, std::string_view name, std::string_view value) {
  for (Value& entry : order_) {
    if (entry.Get("code").AsString() != code) continue;
    Value* count = entry.Find("count");
    *count = Value::Int(count->AsInt() + 1);
    return;
  }
  Value entry = Value::Object();
  entry.Set("code", Value::String(std::string(code)));
  entry.Set("count", Value::Int(1));
  if (!name.empty()) entry.Set(std::string(name), Value::String(std::string(value)));
  order_.push_back(std::move(entry));
}

}  // namespace exporters
}  // namespace shipcheck
