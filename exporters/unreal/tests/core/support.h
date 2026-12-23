#pragma once

// What the tests share: where the repository parts are (mounted read-only under /repo in the container), reading
// files, and the conformance vectors of exporters/conformance (docs/exporters.md 4.4), engine-free JSON that a
// second engine reads the same way: the index, the pins printed in the format documents, the document to model
// conversion, and the patch operations of the invalid cases. Test code only: it may throw and use <regex>.

#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"
#include "Core/Problems.h"

namespace shipcheck {
namespace exporters {
namespace tests {

struct Env {
  static std::string Repo();
  static std::string Conformance();
  static std::string Read(const std::string& path);
  static bool Exists(const std::string& path);
  // A new empty folder under the temp folder, unique to the caller.
  static std::string Scratch(const std::string& name);
  static void Remove(const std::string& path);
  static void Write(const std::string& path, std::string_view content);
};

// The problems of a validator as the [problem, pointer] pairs of the invalid vectors.
Value Pairs(const std::vector<Value>& problems);

struct Pinned {
  std::int64_t size = 0;
  std::string sha256;
  int matches = 0;  // how many places printed it
};

struct Vectors {
  static Value Index();
  static Value Load(const std::string& path);
  static Pinned Printed(const std::string& document, const Value& pin);
  static std::string JsonBlock(const std::string& document, const std::string& heading);
  static Value DocumentToModel(const std::string& format, const std::string& text);
  static std::string MillionthsText(const std::string& text);
  // Applies the operations of an invalid case, in order, to a deep copy of `basis`:
  //   ["set", pointer, value]               sets a member or an item (an index equal to the size appends)
  //   ["remove", pointer]                   removes a member or an item
  //   ["fill", pointer, count, item, vary]  the array at pointer becomes `count` copies of `item`; `vary` is an
  //                                         optional list of [key, step]: an integer step adds `step * i` to
  //                                         item[key]; "suffix" appends the copy's number i; "previous" appends
  //                                         i - 1 and removes the key from copy 0. The key "" is the item itself.
  static Value Patched(const Value& basis, const Value& testCase);
};

}  // namespace tests
}  // namespace exporters
}  // namespace shipcheck
