#pragma once

#include <cstdint>
#include <vector>

#include "Core/Model.h"

namespace shipcheck {
namespace exporters {

// What a screen build left out and why, counted.
struct Counts {
  std::int64_t hidden = 0;
  std::int64_t skipped = 0;
  std::int64_t structure = 0;
  std::int64_t omitted = 0;
  std::int64_t assumed = 0;

  void Add(const Counts& other) {
    hidden += other.hidden;
    skipped += other.skipped;
    structure += other.structure;
    omitted += other.omitted;
    assumed += other.assumed;
  }

  Value ToValue() const {
    Value out = Value::Object();
    out.Set("hidden", Value::Int(hidden));
    out.Set("skipped", Value::Int(skipped));
    out.Set("structure", Value::Int(structure));
    out.Set("omitted", Value::Int(omitted));
    out.Set("assumed", Value::Int(assumed));
    return out;
  }
};

// The outcome of one screen (or one layout).
struct ScreenResult {
  std::vector<Value> elements;
  std::vector<Value> problems;
  Counts counts;
  std::int64_t interactive = 0;
};

}  // namespace exporters
}  // namespace shipcheck
