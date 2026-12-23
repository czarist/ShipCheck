#include "Core/Capture/Guard.h"

#include <algorithm>

#include "Core/Check.h"
#include "Core/Sink.h"

namespace shipcheck {
namespace exporters {

namespace {

bool Starts(const std::string& text, std::string_view prefix) { return text.compare(0, prefix.size(), prefix) == 0; }

Value Problem(std::string_view code) {
  Value problem = Value::Object();
  problem.Set("code", Value::String(std::string(code)));
  return problem;
}

}  // namespace

std::vector<Value> Guard::Decide(bool requested, bool debugBuild, bool allowRelease) {
  std::vector<Value> problems;
  if (!requested) {
    problems.push_back(Problem("exporter.capture_not_requested"));
  } else if (!debugBuild && !allowRelease) {
    problems.push_back(Problem("exporter.capture_release_blocked"));
  }
  return problems;
}

SwitchArgs Guard::ParseSwitch(const std::vector<std::string>& args) {
  SwitchArgs found;
  for (const std::string& arg : args) {
    if (arg == Switch) {
      found.requested = true;
    } else if (Starts(arg, Out)) {
      found.folder = arg.substr(std::string_view(Out).size());
      if (found.folder.empty() || !Sink::Inside("/x", found.folder).ok) Refuse(found, arg);
    } else if (Starts(arg, SessionArg)) {
      found.stem = arg.substr(std::string_view(SessionArg).size());
      if (!Check::Matches(Sink::Stem, found.stem)) Refuse(found, arg);
    } else if (Starts(arg, Segments)) {
      const std::string count = arg.substr(std::string_view(Segments).size());
      if (!Check::Matches(Count, count)) {
        Refuse(found, arg);
      } else {
        found.maxSegments = 0;
        for (const char digit : count) found.maxSegments = found.maxSegments * 10 + (digit - '0');
      }
    } else if (Starts(arg, Kinds)) {
      std::vector<std::string> kinds;
      const std::string list = arg.substr(std::string_view(Kinds).size());
      std::size_t from = 0;
      while (true) {
        const std::size_t comma = list.find(',', from);
        kinds.push_back(list.substr(from, comma == std::string::npos ? std::string::npos : comma - from));
        if (comma == std::string::npos) break;
        from = comma + 1;
      }
      bool good = true;
      for (std::size_t i = 0; i < kinds.size() && good; i++) {
        const bool known = std::find(KindNames.begin(), KindNames.end(), kinds[i]) != KindNames.end();
        const bool repeated = std::find(kinds.begin(), kinds.begin() + static_cast<std::ptrdiff_t>(i), kinds[i]) != kinds.begin() + static_cast<std::ptrdiff_t>(i);
        good = known && !repeated;
      }
      if (!good) {
        kinds.clear();
        Refuse(found, arg);
      }
      found.kinds = kinds;
    } else if (Starts(arg, "--shipcheck-")) {
      Refuse(found, arg);
    }
  }
  return found;
}

void Guard::Refuse(SwitchArgs& found, const std::string& arg) {
  Value problem = Problem("exporter.switch_invalid");
  problem.Set("argument", Value::String(Text::Left(arg, 64)));
  found.problems.push_back(problem);
}

}  // namespace exporters
}  // namespace shipcheck
