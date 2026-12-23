#pragma once

#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// What a build run says besides its refusals (docs/exporters.md 3, "What the exporter says it did"): one counted
// note per code, with the first value of its parameter. A stream of equal notes (a million links) costs one
// entry. Each is {code, count, ...its parameter}.
class Notes {
 public:
  void Note(std::string_view code, std::string_view name = "", std::string_view value = "");
  // Every note, in the order each code was first seen.
  const std::vector<Value>& All() const { return order_; }

 private:
  std::vector<Value> order_;
};

}  // namespace exporters
}  // namespace shipcheck
