#pragma once

// The coverage gate of the Unreal core (docs/exporters.md 13.5, DECISIONS.md #52). It reads the JSON that
// `gcov --json-format` writes and applies the coverage rule of AGENTS.md to the engine-free core:
//
//   Lines    executed lines over all lines of the core (a line of a lambda counts here)
//   Methods  methods with at least one executed line, over the methods that have a line
//   Classes  a class counts when at least one of its methods ran and at least 80% of its methods ran every line
//
// Each measure must be at least 80%. A method is a function the compiler named in the report: lambdas, static
// initialisers and anything else the compiler made have no method of their own, their lines belong to the lines
// measure only. A function with no line (an inline one that was optimised away) is left out, and so is a class with
// no method. The class of a function is read from its demangled name: the last qualifier that starts with a capital
// letter (`shipcheck::exporters::Check::Integer(...)` is `shipcheck::exporters::Check`); a function with no such
// qualifier (a helper in an anonymous namespace) belongs to the class of its source file. A header function that
// many files compile is one method, its lines the best of them.
//
// A source file of the core that has no line in the report cannot be measured: the gate refuses it (exit 2), so a
// file that was never compiled with coverage, or never linked, cannot read as "nothing to cover".
//
// Usage: coverage_gate --sources <folder> [--only <path part>] <gcov.json>...
// Exit 0 when the gate holds, 3 when a measure is below 80%, 2 when the report cannot be read or measured.

#include <iosfwd>
#include <string>
#include <vector>

namespace shipcheck {
namespace tools {

class Gate {
 public:
  static constexpr int Threshold = 80;
  static int Run(const std::vector<std::string>& args, std::ostream& out, std::ostream& err);

  // The class of a demangled function name, or "file:<name>" built from `file` when it has none.
  static std::string ClassOf(const std::string& demangled, const std::string& file);
};

}  // namespace tools
}  // namespace shipcheck
