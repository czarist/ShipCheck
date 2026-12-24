// Drift control between the trees (docs/exporters.md 12.4, 13.4): the Godot 4.8 core and the Godot 3 core are read as
// TEXT (the repository mounts them read-only, as the other runners do) and the Unreal core must say the same: the same
// `exporter.*` codes with the same English texts in the same order, the same limits and grammars (constants), the same
// file names and the same public function names. A difference is allowed only in the table below, with its reason, and
// an entry there that no longer differs fails too, so the list cannot rot.

#include <map>
#include <regex>
#include <set>
#include <string>
#include <vector>

#include "Core/Messages.h"
#include "Core/Version.h"
#include "doctest/doctest.h"
#include "support.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;

namespace {

const char* const kCore = "/exporters/unreal/ShipCheck/Source/ShipCheckCore/Public/Core/";
const char* const kGodot = "/exporters/godot/addons/shipcheck/core/";
const char* const kGodot3 = "/exporters/godot3/addons/shipcheck/core/";

struct Pair {
  const char* header;  // under kCore
  const char* klass;
  const char* script;  // under the Godot core
  bool functions = true;  // false: the class is an object with instance methods, which this reader does not list
  bool constants = true;  // false: a class with no constants of its own
};

// The C++ classes that have a GDScript twin.
const Pair kPairs[] = {
    {"Check.h", "Check", "check.gd"},
    {"Exporter.h", "Exporter", "exporter.gd"},
    {"Exporter.h", "FormatTable", "formats.gd"},
    {"Hash.h", "Hash", "hash.gd"},
    {"Messages.h", "Messages", "messages.gd"},
    {"Model.h", "Model", "model.gd"},
    {"Problems.h", "Problems", "problems.gd"},
    {"Sink.h", "Sink", "sink.gd"},
    {"Text.h", "Text", "text.gd"},
    {"Formats/Manifest.h", "Manifest", "formats/manifest.gd"},
    {"Formats/InputSequence.h", "InputSequence", "formats/input_sequence.gd"},
    {"Formats/PerformanceBudget.h", "PerformanceBudget", "formats/performance_budget.gd"},
    {"Formats/AudioCues.h", "AudioCues", "formats/audio_cues.gd"},
    {"Formats/UiContrast.h", "UiContrast", "formats/ui_contrast.gd"},
    {"Formats/LayoutStress.h", "LayoutStress", "formats/layout_stress.gd"},
    {"Formats/SessionStability.h", "SessionStability", "formats/session_stability.gd"},
    {"Capture/Rollover.h", "Rollover", "capture/rollover.gd"},
    {"Capture/Guard.h", "Guard", "capture/guard.gd"},
    {"Capture/Direction.h", "Direction", "capture/direction.gd"},
    {"Capture/Session.h", "Session", "capture/session.gd", false},
    {"Capture/Spool.h", "Spool", "capture/spool.gd", false},
    {"Capture/Counters.h", "Counters", "capture/counters.gd"},
    {"Capture/InputMapping.h", "InputMapping", "capture/input_mapping.gd"},
    {"Capture/PerfCapture.h", "PerfCapture", "capture/perf_capture.gd", false},
    {"Capture/StabilityCapture.h", "StabilityCapture", "capture/stability_capture.gd", false},
    {"Capture/InputCapture.h", "InputCapture", "capture/input_capture.gd", false},
    {"Capture/AudioCapture.h", "AudioCapture", "capture/audio_capture.gd", false},
    {"Build/Builder.h", "Builder", "build/builder.gd"},
    {"Build/Notes.h", "Notes", "build/notes.gd", false, false},
    {"Build/Pattern.h", "Pattern", "build/pattern.gd", true, false},
    {"Build/Platform.h", "Platform", "build/platform.gd"},
    {"Build/Walk.h", "Walk", "build/walk.gd", true, false},
    {"Ui/Background.h", "Background", "ui/background.gd", true, false},
    {"Ui/Classify.h", "Classify", "ui/classify.gd"},
    {"Ui/Colour.h", "Colour", "ui/colour.gd"},
    {"Ui/ContrastBuilder.h", "ContrastBuilder", "ui/contrast.gd"},
    {"Ui/LayoutBuilder.h", "LayoutBuilder", "ui/layout.gd"},
    {"Ui/UiExport.h", "UiExport", "ui/export.gd"},
    {"Ui/Ledger.h", "Ledger", "ui/ledger.gd", false, false},
};

struct Allowed {
  const char* kind;  // "constant_only_in_cpp", "constant_only_in_gd", "constant_differs", "function_only_in_cpp", "function_only_in_gd"
  const char* script;
  const char* name;  // the GDScript spelling
  const char* reason;
};

// A constant that has another name in C++ (its twin is looked up by the GDScript spelling in `gd`; the values must be equal).
struct Alias {
  const char* script;
  const char* cpp;
  const char* gd;
  const char* reason;
};

const Alias kAliases[] = {
    {"capture/guard.gd", "SESSION_ARG", "SESSION", "Session is a class of this core"},
    {"capture/stability_capture.gd", "LIST_HEAD", "LIST", "named like the other heads of the captures"},
    {"capture/input_capture.gd", "EVENTS_HEAD", "EVENTS", "Applied() is a method of the C++ class"},
    {"capture/input_capture.gd", "APPLIED_HEAD", "APPLIED", "Applied() is a method of the C++ class"},
    {"capture/audio_capture.gd", "AUDIO_HEAD", "AUDIO", "Audio is the name of this core's capture"},
    {"capture/audio_capture.gd", "VISUAL_HEAD", "VISUAL", "named like AUDIO_HEAD"},
    {"ui/colour.gd", "HEX_TEXT", "HEX", "Hex is a function of the C++ class"},
    {"ui/export.gd", "CONTRAST_ID", "CONTRAST", "Contrast is a function of the C++ class"},
    {"ui/export.gd", "LAYOUT_ID", "LAYOUT", "Layout is a function of the C++ class"},
};

const Alias* AliasOf(const std::string& script, const std::string& cpp) {
  for (const Alias& alias : kAliases) {
    if (script == alias.script && cpp == alias.cpp) return &alias;
  }
  return nullptr;
}

bool IsAliasTarget(const std::string& script, const std::string& gd) {
  for (const Alias& alias : kAliases) {
    if (script == alias.script && gd == alias.gd) return true;
  }
  return false;
}

// What the C++ core and the 4.8 core may differ in, each with its reason.
const Allowed kAllowed[] = {
    {"function_only_in_gd", "formats.gd", "script", "GDScript loads a format's script by id; C++ calls the class through FormatTable::Validate and Write"},
    {"constant_only_in_gd", "formats.gd", "SCRIPTS", "the table of GDScript classes by id; see script()"},
    {"constant_only_in_cpp", "formats.gd", "IDS", "the C++ table names the format ids; GDScript lists them in ids() from its SCRIPTS table"},
    {"function_only_in_cpp", "formats.gd", "known", "C++ calls through the FormatTable struct; GDScript looks the id up in its SCRIPTS table"},
    {"function_only_in_cpp", "formats.gd", "validate", "C++ calls through the FormatTable struct; GDScript loads the script by id"},
    {"function_only_in_cpp", "formats.gd", "write", "C++ calls through the FormatTable struct; GDScript loads the script by id"},
    {"function_only_in_gd", "formats.gd", "ids", "GDScript lists the ids of its SCRIPTS table; C++ has the IDS constant"},
    {"constant_only_in_gd", "messages.gd", "TEXTS", "the texts live in a table of the .cpp file, read by Text()"},
    {"function_only_in_gd", "problems.gd", "add", "C++ has Add as an instance method; this reader lists only static members"},
    {"constant_only_in_gd", "build/platform.gd", "ARCHITECTURES", "the C++ table of the architectures is in the .cpp file"},
    {"function_only_in_cpp", "sink.gd", "failed", "GDScript keeps it private (`_failure`); C++ makes it public so that a test can reach a removal that fails (E31)"},
    {"function_only_in_cpp", "ui/contrast.gd", "own", "GDScript keeps it private (a leading underscore) or inlines it"},
    {"function_only_in_cpp", "ui/contrast.gd", "skip", "GDScript keeps it private (a leading underscore) or inlines it"},
    {"constant_only_in_gd", "ui/classify.gd", "MARKS", "the class tables are data of the seam in C++ (UiOptions), not constants of the core"},
    {"constant_only_in_gd", "ui/classify.gd", "CONTRAST_CLASSES", "the class tables are data of the seam in C++ (UiOptions), not constants of the core"},
    {"constant_only_in_gd", "ui/classify.gd", "LAYOUT_CLASSES", "the class tables are data of the seam in C++ (UiOptions), not constants of the core"},
    {"constant_only_in_gd", "ui/export.gd", "SCENE", "the scene and theme grammars are options of the C++ seam (UiOptions), not constants"},
    {"constant_only_in_gd", "ui/export.gd", "THEME", "the scene and theme grammars are options of the C++ seam (UiOptions), not constants"},
    {"function_only_in_gd", "problems.gd", "ok", "C++ has Ok as an instance method; this reader lists only static members"},
    {"function_only_in_cpp", "sink.gd", "is_absolute", "GDScript keeps it private (a leading underscore)"},
    {"function_only_in_cpp", "sink.gd", "join", "GDScript keeps it private (a leading underscore)"},
    {"function_only_in_gd", "text.gd", "boolean", "GDScript prints a bool with str(); C++ prints it with Text::Scalar"},
    {"constant_only_in_gd", "formats/input_sequence.gd", "TYPES_OF", "the C++ table of the event types is in the .cpp file"},
    {"constant_only_in_gd", "formats/performance_budget.gd", "METRICS", "the C++ table of the metrics is in the .cpp file"},
    {"constant_only_in_gd", "formats/performance_budget.gd", "RANGES", "the C++ table of the ranges is in the .cpp file"},
    {"function_only_in_cpp", "formats/performance_budget.gd", "metric_max", "GDScript reads RANGES directly"},
    {"constant_only_in_cpp", "formats/session_stability.gd", "KINDS", "GDScript takes the kinds from the keys of UNITS_OF"},
    {"constant_only_in_gd", "formats/session_stability.gd", "UNITS_OF", "the C++ table of the units is in the .cpp file"},
    {"function_only_in_cpp", "formats/session_stability.gd", "unit_fits", "GDScript reads UNITS_OF directly"},
    {"function_only_in_gd", "check.gd", "regex", "GDScript compiles a RegEx; C++ has its own grammar matcher, Check::Matches"},
    {"function_only_in_cpp", "check.gd", "n", "GDScript reads an integer as an int; C++ reads it out of a Value"},
    {"function_only_in_gd", "model.gd", "integers", "the 4.8 reader turns the floats of JSON.parse_string back into ints; the C++ reader reads 64-bit integers exactly"},
    {"constant_only_in_gd", "model.gd", "MAX_SAFE", "only integers() uses it"},
    {"constant_only_in_cpp", "model.gd", "MAX_DEPTH", "the C++ reader bounds its own recursion; JSON.parse_string has its own limit"},
    {"function_only_in_gd", "text.gd", "bytes", "GDScript turns a String into a PackedByteArray; a C++ document is already UTF-8 bytes"},
    {"function_only_in_cpp", "text.gd", "str", "GDScript has str()"},
    {"function_only_in_cpp", "text.gd", "decode", "UTF-8 is native in GDScript Strings; C++ decodes it by hand"},
    {"function_only_in_cpp", "text.gd", "append", "UTF-8 is native in GDScript Strings; C++ encodes it by hand"},
    {"function_only_in_cpp", "text.gd", "code_points", "GDScript has to_utf32; C++ decodes by hand"},
    {"function_only_in_cpp", "text.gd", "length", "GDScript has String.length()"},
    {"function_only_in_cpp", "text.gd", "left", "GDScript has String.left()"},
    {"function_only_in_cpp", "text.gd", "lower", "GDScript has String.to_lower()"},
    {"function_only_in_cpp", "text.gd", "join", "GDScript has String.join()"},
    {"constant_differs", "capture/rollover.gd", "SOFT_BYTES", "the same expression, spelled with the C++ constant (Bytes) instead of the GDScript one (BYTES)"},
    {"constant_only_in_gd", "capture/rollover.gd", "SEGMENTS", "C++ has the table as Rollover::Segments(), a function over the format id"},
    {"function_only_in_cpp", "capture/rollover.gd", "segments", "GDScript reads its SEGMENTS table directly"},
    {"function_only_in_cpp", "capture/direction.gd", "from_forward_right", "the Unreal frame (forward is -Y, right is +X after the engine's own conversion); the GDScript and Unity cores take the vectors of their own engines"},
    {"constant_only_in_gd", "capture/counters.gd", "RENDERER", "the C++ table of the renderer counters is in the .cpp file"},
    {"constant_only_in_gd", "capture/counters.gd", "SOURCES", "the C++ table of the sources is in the .cpp file"},
    {"constant_only_in_cpp", "capture/input_mapping.gd", "PAD", "GDScript writes the joypad device name where it uses it"},
    {"constant_only_in_gd", "capture/input_mapping.gd", "ONE", "C++ has it as Conversion::One"},
    {"constant_only_in_gd", "capture/input_mapping.gd", "UNREPRESENTABLE", "C++ has it as Conversion::Unrepresentable"},
    {"constant_only_in_gd", "capture/input_mapping.gd", "SOURCE_KEYS", "the C++ table of the source members is in the .cpp file"},
    {"constant_only_in_gd", "capture/input_mapping.gd", "SOURCE_KINDS", "the C++ table of the source kinds is in the .cpp file"},
    {"constant_only_in_gd", "capture/input_mapping.gd", "SOURCE_TYPES", "the C++ table of the source types is in the .cpp file"},
    {"function_only_in_gd", "capture/input_mapping.gd", "button", "C++ has it as Conversion::Button"},
    {"function_only_in_gd", "capture/input_mapping.gd", "millionths", "C++ has it as Conversion::Millionths"},
};

// ---- reading source text -------------------------------------------------------------------------------------

std::string Squash(const std::string& text) {
  std::string out;
  char quote = 0;
  for (std::size_t i = 0; i < text.size(); i++) {
    const char c = text[i];
    if (quote != 0) {
      out.push_back(c);
      if (c == '\\' && i + 1 < text.size()) out.push_back(text[++i]);
      else if (c == quote) quote = 0;
    } else if (c == '"' || c == '\'') {
      quote = c;
      out.push_back(c);
    } else if (c != ' ' && c != '\t') {
      out.push_back(c);
    }
  }
  return out;
}

std::string Trim(const std::string& text) {
  const std::size_t from = text.find_first_not_of(" \t\r");
  if (from == std::string::npos) return "";
  return text.substr(from, text.find_last_not_of(" \t\r") - from + 1);
}

std::vector<std::string> Lines(const std::string& text) {
  std::vector<std::string> lines;
  std::size_t at = 0;
  while (at <= text.size()) {
    const std::size_t end = text.find('\n', at);
    lines.push_back(text.substr(at, end == std::string::npos ? std::string::npos : end - at));
    if (end == std::string::npos) break;
    at = end + 1;
  }
  return lines;
}

// `line` without its trailing `#` comment (a `#` inside a string stays).
std::string GdCode(const std::string& line) {
  char quote = 0;
  for (std::size_t i = 0; i < line.size(); i++) {
    const char c = line[i];
    if (quote != 0) {
      if (c == '\\') i++;
      else if (c == quote) quote = 0;
    } else if (c == '"' || c == '\'') {
      quote = c;
    } else if (c == '#') {
      return line.substr(0, i);
    }
  }
  return line;
}

int Depth(const std::string& line) {
  int depth = 0;
  char quote = 0;
  for (std::size_t i = 0; i < line.size(); i++) {
    const char c = line[i];
    if (quote != 0) {
      if (c == '\\') i++;
      else if (c == quote) quote = 0;
    } else if (c == '"' || c == '\'') {
      quote = c;
    } else if (c == '(' || c == '[' || c == '{') {
      depth++;
    } else if (c == ')' || c == ']' || c == '}') {
      depth--;
    }
  }
  return depth;
}

std::string Replace(std::string text, const std::string& from, const std::string& to) {
  for (std::size_t at = text.find(from); at != std::string::npos; at = text.find(from, at + to.size())) text.replace(at, from.size(), to);
  return text;
}

// {name: value text} of the public top-level constants of a GDScript file that are not a preload.
std::map<std::string, std::string> GdConstants(const std::string& source) {
  static const std::regex header("^const\\s+([A-Za-z0-9_]+)\\s*(?::\\s*[A-Za-z]+)?\\s*:?=\\s*(.*)$");
  std::map<std::string, std::string> found;
  const std::vector<std::string> lines = Lines(source);
  std::size_t at = 0;
  while (at < lines.size()) {
    std::smatch match;
    const std::string line = lines[at++];
    if (!std::regex_search(line, match, header)) continue;
    std::string value = Trim(GdCode(match[2].str()));
    int depth = Depth(value);
    while (depth > 0 && at < lines.size()) {
      const std::string more = Trim(GdCode(lines[at++]));
      value += " " + more;
      depth += Depth(more);
    }
    const std::string name = match[1].str();
    if (name[0] == '_' || value.find("preload(") != std::string::npos) continue;
    std::string squashed = Squash(value);
    squashed = Replace(squashed, "\\\\z\"", "$\"");  // the GDScript spelling of the end of the text
    squashed = Replace(squashed, ",]", "]");
    found[name] = squashed;
  }
  return found;
}

std::vector<std::string> GdFunctions(const std::string& source) {
  static const std::regex header("^(?:static\\s+)?func\\s+([a-z][A-Za-z0-9_]*)\\s*\\(");
  std::vector<std::string> found;
  for (const std::string& line : Lines(source)) {
    std::smatch match;
    if (std::regex_search(line, match, header)) found.push_back(match[1].str());
  }
  return found;
}

// `FileSha256` is `file_sha256`; `MaxFiles` is `MAX_FILES`.
std::string Snake(const std::string& name, bool upper) {
  std::string out;
  for (std::size_t i = 0; i < name.size(); i++) {
    const char c = name[i];
    const bool capital = c >= 'A' && c <= 'Z';
    if (capital && i > 0 && !(name[i - 1] >= 'A' && name[i - 1] <= 'Z')) out.push_back('_');
    const bool lower = c >= 'a' && c <= 'z';
    out.push_back(upper ? (lower ? static_cast<char>(c - 'a' + 'A') : c) : (capital ? static_cast<char>(c - 'A' + 'a') : c));
  }
  return out;
}

struct CppClass {
  std::map<std::string, std::string> constants;  // GDScript spelling of the name to the squashed value
  std::vector<std::string> functions;            // GDScript spelling
};

// The public part of `class <klass> {` of a header: one-line constants and the names of the public functions.
CppClass ReadClass(const std::string& source, const std::string& klass) {
  CppClass out;
  const std::vector<std::string> lines = Lines(source);
  bool inside = false;
  bool isPublic = false;
  for (const std::string& line : lines) {
    if (!inside) {
      if (line.rfind("class " + klass + " {", 0) == 0) {
        inside = true;
        isPublic = false;
      }
      continue;
    }
    if (line == "};") break;
    if (line == " public:") isPublic = true;
    if (line == " private:") isPublic = false;
    if (!isPublic || (line.rfind("  static ", 0) != 0 && line.rfind("  inline static ", 0) != 0)) continue;
    const std::size_t equals = line.find(" = ");
    const std::size_t open = line.find('(');
    if (equals != std::string::npos && (open == std::string::npos || equals < open)) {
      static const std::regex name("([A-Z][A-Za-z0-9]*)$");
      std::smatch match;
      const std::string before = line.substr(0, equals);
      if (!std::regex_search(before, match, name)) continue;
      std::string value = line.substr(equals + 3);
      value = Trim(value.substr(0, value.rfind(';')));
      value = Squash(value);
      if (!value.empty() && value[0] == '{') value = "[" + value.substr(1, value.size() - 2) + "]";
      out.constants[Snake(match[1].str(), true)] = value;
    } else if (open != std::string::npos) {
      static const std::regex name("([A-Z][A-Za-z0-9]*)$");
      std::smatch match;
      const std::string before = line.substr(0, open);
      if (std::regex_search(before, match, name)) out.functions.push_back(Snake(match[1].str(), false));
    }
  }
  return out;
}

const Allowed* Find(const std::string& kind, const std::string& script, const std::string& name) {
  for (const Allowed& entry : kAllowed) {
    if (kind == entry.kind && script == entry.script && name == entry.name) return &entry;
  }
  return nullptr;
}

std::map<std::string, std::string> TextsOf(const std::string& source, std::vector<std::string>& order) {
  static const std::regex entry("^\\t\"(exporter\\.[a-z_.]+)\": \"(.*)\",$");
  std::map<std::string, std::string> found;
  for (const std::string& line : Lines(source)) {
    std::smatch match;
    if (!std::regex_search(line, match, entry)) continue;
    found[match[1].str()] = Replace(match[2].str(), "\\\"", "\"");
    order.push_back(match[1].str());
  }
  return found;
}

}  // namespace

TEST_CASE("the message table is the one of the godot cores, text for text and in the same order") {
  for (const char* tree : {kGodot, kGodot3}) {
    std::vector<std::string> order;
    const std::map<std::string, std::string> godot = TextsOf(Env::Read(Env::Repo() + tree + "messages.gd"), order);
    CHECK_MESSAGE(godot.size() > 40, tree << ": codes found " << godot.size());
    const std::vector<std::string> ours = Messages::Codes();
    CHECK_MESSAGE(ours == order, tree << ": the codes in the same order");
    for (const std::string& code : ours) {
      REQUIRE_MESSAGE(godot.count(code) == 1, code << " is in " << tree);
      Value problem = Value::Object();
      problem.Set("code", Value::String(code));
      CHECK_MESSAGE(Messages::Text(problem) == code + ": " + godot.at(code), code);
    }
  }
}

TEST_CASE("the limits, grammars, file names and member lists are the same as the godot core's") {
  std::size_t compared = 0;
  for (const Pair& pair : kPairs) {
    const CppClass cpp = ReadClass(Env::Read(Env::Repo() + kCore + pair.header), pair.klass);
    const std::map<std::string, std::string> gd = GdConstants(Env::Read(Env::Repo() + kGodot + pair.script));
    CHECK_MESSAGE((!cpp.constants.empty() || std::string(pair.klass) == "Messages" || std::string(pair.klass) == "Text" || std::string(pair.klass) == "Exporter" || !pair.constants), std::string(pair.klass) << " constants found");
    for (const auto& constant : cpp.constants) {
      const Alias* alias = AliasOf(pair.script, constant.first);
      const auto twin = gd.find(alias != nullptr ? alias->gd : constant.first);
      if (twin == gd.end()) {
        const Allowed* allowed = Find("constant_only_in_cpp", pair.script, constant.first);
        CHECK_MESSAGE(allowed != nullptr, std::string(pair.script) << ": " << constant.first << " is only in the C++ core");
      } else {
        if (constant.second != twin->second && Find("constant_differs", pair.script, constant.first) != nullptr) continue;
        CHECK_MESSAGE(constant.second == twin->second,
                      std::string(pair.script) << ": " << constant.first << " is " << constant.second << " in C++ and " << twin->second << " in GDScript");
        compared++;
      }
    }
    for (const auto& constant : gd) {
      if (cpp.constants.count(constant.first) != 0) continue;
      if (IsAliasTarget(pair.script, constant.first)) continue;
      const Allowed* allowed = Find("constant_only_in_gd", pair.script, constant.first);
      CHECK_MESSAGE(allowed != nullptr, std::string(pair.script) << ": " << constant.first << " is only in the 4.8 core");
    }
  }
  CHECK_MESSAGE(compared >= 80, "the limits compared: " << compared);
}

TEST_CASE("the public functions are the same as the godot core's") {
  std::size_t compared = 0;
  for (const Pair& pair : kPairs) {
    const CppClass cpp = ReadClass(Env::Read(Env::Repo() + kCore + pair.header), pair.klass);
    if (!pair.functions) continue;
    const std::vector<std::string> gd = GdFunctions(Env::Read(Env::Repo() + kGodot + pair.script));
    const std::set<std::string> ours(cpp.functions.begin(), cpp.functions.end());
    const std::set<std::string> theirs(gd.begin(), gd.end());
    for (const std::string& name : ours) {
      if (theirs.count(name) != 0) {
        compared++;
      } else {
        CHECK_MESSAGE(Find("function_only_in_cpp", pair.script, name) != nullptr, std::string(pair.script) << ": " << name << "() is only in the C++ core");
      }
    }
    for (const std::string& name : theirs) {
      if (ours.count(name) == 0) {
        CHECK_MESSAGE(Find("function_only_in_gd", pair.script, name) != nullptr, std::string(pair.script) << ": " << name << "() is only in the 4.8 core");
      }
    }
  }
  CHECK_MESSAGE(compared >= 50, "the functions compared: " << compared);
}

TEST_CASE("every allowed difference still exists, in the direction it says") {
  for (const Allowed& entry : kAllowed) {
    CHECK_MESSAGE(std::string(entry.reason).size() > 10, std::string(entry.script) << " " << entry.name << " has no reason");
    const std::string kind = entry.kind;
    const Pair* pair = nullptr;
    for (const Pair& candidate : kPairs) {
      if (std::string(candidate.script) == entry.script) pair = &candidate;
    }
    REQUIRE_MESSAGE(pair != nullptr, entry.script);
    const CppClass cpp = ReadClass(Env::Read(Env::Repo() + kCore + pair->header), pair->klass);
    const std::string gdSource = Env::Read(Env::Repo() + kGodot + entry.script);
    const std::map<std::string, std::string> constants = GdConstants(gdSource);
    const std::vector<std::string> functions = GdFunctions(gdSource);
    const std::string name = entry.name;
    const bool inCppConstant = cpp.constants.count(name) != 0;
    const bool inGdConstant = constants.count(name) != 0;
    bool inCppFunction = false;
    for (const std::string& f : cpp.functions) inCppFunction = inCppFunction || f == name;
    bool inGdFunction = false;
    for (const std::string& f : functions) inGdFunction = inGdFunction || f == name;
    if (kind == "constant_only_in_cpp") CHECK_MESSAGE((inCppConstant && !inGdConstant), std::string(entry.script) << " " << name);
    else if (kind == "constant_only_in_gd") CHECK_MESSAGE((!inCppConstant && inGdConstant), std::string(entry.script) << " " << name);
    else if (kind == "function_only_in_cpp") CHECK_MESSAGE((inCppFunction && !inGdFunction), std::string(entry.script) << " " << name);
    else if (kind == "function_only_in_gd") CHECK_MESSAGE((!inCppFunction && inGdFunction), std::string(entry.script) << " " << name);
    else if (kind == "constant_differs") CHECK_MESSAGE((inCppConstant && inGdConstant && cpp.constants.at(name) != constants.at(name)), std::string(entry.script) << " " << name);
    else FAIL("unknown kind " << kind);
  }
}

TEST_CASE("the version is the same in the three trees that carry it") {
  const std::string ours = Version::Value;
  static const std::regex gd("VERSION\\s*:?=\\s*\"([0-9.]+)\"");
  std::smatch match;
  const std::string source = Env::Read(Env::Repo() + kGodot + "version.gd");
  REQUIRE(std::regex_search(source, match, gd));
  CHECK(match[1].str() == ours);
  const std::string third = Env::Read(Env::Repo() + kGodot3 + "version.gd");
  REQUIRE(std::regex_search(third, match, gd));
  CHECK(match[1].str() == ours);
}

TEST_CASE("the parity reader itself finds a changed constant, text or function") {
  const CppClass a = ReadClass("class K {\n public:\n  static constexpr int MaxThing = 20;\n  inline static const Names Kinds = {\"a\", \"b\"};\n"
                               "  static bool DoIt(int x);\n  static constexpr const char* Grammar = \"^a(b)?$\";\n private:\n  static int Hidden();\n};\n",
                               "K");
  CHECK(a.constants.at("MAX_THING") == "20");
  CHECK(a.constants.at("KINDS") == "[\"a\",\"b\"]");
  CHECK(a.constants.at("GRAMMAR") == "\"^a(b)?$\"");
  REQUIRE(a.functions.size() == 1);
  CHECK(a.functions[0] == "do_it");
  const std::map<std::string, std::string> g = GdConstants("const MAX_THING := 20\nconst KINDS := [\n\t\"a\", \"b\",\n]  # why\nconst GRAMMAR := \"^a(b)?\\\\z\"\n"
                                                           "const P = preload(\"res://x.gd\")\nconst _D = 1\nconst C: int = 3\n");
  CHECK(g.at("MAX_THING") == "20");
  CHECK(g.at("KINDS") == "[\"a\",\"b\"]");
  CHECK(g.at("GRAMMAR") == "\"^a(b)?$\"");
  CHECK(g.at("C") == "3");
  CHECK(g.count("P") == 0);
  CHECK(g.count("_D") == 0);
  CHECK(GdFunctions("static func ok() -> bool:\n\treturn true\nfunc _hidden():\n\tpass\nfunc extra():\n\tpass\n") == std::vector<std::string>{"ok", "extra"});
  CHECK(Snake("FileSha256", false) == "file_sha256");
  CHECK(Snake("MaxAllReferences", true) == "MAX_ALL_REFERENCES");
}
