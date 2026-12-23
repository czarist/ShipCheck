#pragma once

#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// What a UI run says besides its refusals (docs/exporters.md 3, "What the exporter says it did"): one counted entry
// per code and key, with the parameters of the first occurrence. A scene of ten thousand unmarked nodes costs one
// entry per class. Each entry is {code, count, ...the parameters of its first occurrence}.
class Ledger {
 public:
  void Add(std::string_view code, std::string_view key, const std::vector<std::pair<std::string, std::string>>& params);
  // Every entry, in the order each was first seen.
  const std::vector<Value>& All() const { return order_; }

 private:
  std::vector<std::string> keys_;
  std::vector<Value> order_;
};

}  // namespace exporters
}  // namespace shipcheck
