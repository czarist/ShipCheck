#include "Plain/Switches.h"

#include "Plain/Gate.h"
#if SHIPCHECK_CAPTURE

#include <cctype>

namespace shipcheck {
namespace exporters {
namespace seam {

namespace {

std::string Lower(const std::string& text) {
  std::string out = text;
  for (char& c : out) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
  return out;
}

const char* const kPrefix = "-shipcheck";

}  // namespace

std::vector<std::string> Switches::Split(const std::string& commandLine) {
  std::vector<std::string> args;
  std::string current;
  bool quoted = false;
  bool open = false;
  for (const char c : commandLine) {
    if (c == '"') {
      quoted = !quoted;
      open = true;
    } else if ((c == ' ' || c == '\t') && !quoted) {
      if (open) args.push_back(current);
      current.clear();
      open = false;
    } else {
      current += c;
      open = true;
    }
  }
  if (open) args.push_back(current);
  return args;
}

std::vector<std::string> Switches::Translate(const std::string& commandLine) {
  std::vector<std::string> out;
  const std::string prefix = kPrefix;
  for (const std::string& arg : Split(commandLine)) {
    if (Lower(arg.substr(0, prefix.size())) != prefix || arg.size() < prefix.size()) continue;
    const std::string rest = arg.substr(prefix.size());
    const std::size_t equals = rest.find('=');
    const std::string name = Lower(rest.substr(0, equals));
    const std::string value = equals == std::string::npos ? "" : rest.substr(equals + 1);
    std::string core;
    if (name == "capture") {
      core = "--shipcheck-capture";
    } else if (name == "out") {
      core = "--shipcheck-out=";
    } else if (name == "session") {
      core = "--shipcheck-session=";
    } else if (name == "maxsegments") {
      core = "--shipcheck-max-segments=";
    } else if (name == "kinds") {
      core = "--shipcheck-kinds=";
    } else {
      core = "--shipcheck-" + name + (equals == std::string::npos ? "" : "=");
    }
    // A switch that takes no value but was given one keeps it, so the core refuses the whole argument.
    if (name == "capture" && equals != std::string::npos) core += "=";
    out.push_back(core + value);
  }
  return out;
}

}  // namespace seam
}  // namespace exporters
}  // namespace shipcheck

#endif  // SHIPCHECK_CAPTURE
