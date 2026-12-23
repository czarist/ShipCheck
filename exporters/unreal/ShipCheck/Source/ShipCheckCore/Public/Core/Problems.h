#pragma once

#include <cstddef>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// The problems a validator finds in one model (docs/exporters.md 4.1): each is the stable code
// `exporter.model_invalid` with the format's own problem name (`invalid_value`, `too_many_items`, ...) and an
// RFC 6901 pointer into the model. Bounded like the backend's reader: at most 20, then one `more_problems`
// with pointer "" and nothing more, so a model with a million bad rows costs no memory.
class Problems {
 public:
  static constexpr const char* Code = "exporter.model_invalid";
  static constexpr int Max = 20;
  static constexpr int PointerMax = 128;

  void Add(std::string_view problem, std::string_view pointer);

  bool Ok() const;
  bool Full() const;
  const std::vector<Value>& Items() const;

  // The pointer of `key` under `base`, escaped as RFC 6901 says (`~` is `~0`, `/` is `~1`).
  static std::string At(std::string_view base, std::string_view key);
  static std::string At(std::string_view base, std::size_t index);

 private:
  static Value Make(std::string_view problem, std::string_view pointer);

  std::vector<Value> items_;
  bool full_ = false;
};

}  // namespace exporters
}  // namespace shipcheck
