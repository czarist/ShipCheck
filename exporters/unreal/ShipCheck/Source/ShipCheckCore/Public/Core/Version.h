#pragma once

namespace shipcheck {
namespace exporters {

// The exporter version: the root VERSION file, written here by `make -C exporters version`
// (DECISIONS.md #12, #21, docs/exporters.md 7). Not edited by hand.
class Version {
 public:
  static constexpr const char* Value = "0.10.0.0";
};

}  // namespace exporters
}  // namespace shipcheck
