#include "Core/Ui/Ledger.h"

namespace shipcheck {
namespace exporters {

void Ledger::Add(std::string_view code, std::string_view key, const std::vector<std::pair<std::string, std::string>>& params) {
  const std::string at = std::string(code) + "|" + std::string(key);
  for (std::size_t i = 0; i < keys_.size(); i++) {
    if (keys_[i] != at) continue;
    Value* count = order_[i].Find("count");
    *count = Value::Int(count->AsInt() + 1);
    return;
  }
  Value entry = Value::Object();
  entry.Set("code", Value::String(std::string(code)));
  entry.Set("count", Value::Int(1));
  for (const auto& pair : params) entry.Set(pair.first, Value::String(pair.second));
  keys_.push_back(at);
  order_.push_back(std::move(entry));
}

}  // namespace exporters
}  // namespace shipcheck
