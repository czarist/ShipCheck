#pragma once

#include <string>
#include <string_view>
#include <vector>

#include "Core/Model.h"
#include "Core/Text.h"

namespace shipcheck {
namespace exporters {

// The user arguments of the command line, read by Guard::ParseSwitch.
struct SwitchArgs {
  bool requested = false;
  std::string folder;
  std::string stem;
  int maxSegments = 0;
  std::vector<std::string> kinds;
  std::vector<Value> problems;
};

// The opt-in rules of a runtime capture (docs/exporters.md 4.3 and 9, EX-13): nothing starts unless it is asked for,
// and a release build asks twice. Decide is the one place that answers, from plain booleans (the seam translates
// UE_BUILD_SHIPPING and the settings); ParseSwitch reads the command-line switch, which the seam takes from
// FCommandLine and passes as plain strings.
class Guard {
 public:
  static constexpr const char* Switch = "--shipcheck-capture";
  static constexpr const char* Out = "--shipcheck-out=";
  static constexpr const char* SessionArg = "--shipcheck-session=";
  static constexpr const char* Segments = "--shipcheck-max-segments=";
  static constexpr const char* Kinds = "--shipcheck-kinds=";
  inline static const Names KindNames = {"performance", "stability", "input", "audio"};
  static constexpr const char* Count = "^[1-9][0-9]{0,2}$";

  // The problems that stop a start, none when it may go ahead.
  static std::vector<Value> Decide(bool requested, bool debugBuild, bool allowRelease);
  // An argument that starts with `--shipcheck-` and is not one of the five, or whose value is wrong, is a problem, so a
  // typo never silently turns a capture on or off.
  static SwitchArgs ParseSwitch(const std::vector<std::string>& args);

 private:
  static void Refuse(SwitchArgs& found, const std::string& arg);
};

}  // namespace exporters
}  // namespace shipcheck
