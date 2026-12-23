// The boundary and source scans of the Unreal seam (docs/exporters.md 13.3 and 13.9, E23): the stubs, the ledger and the seam
// sources checked against each other, the Epic boilerplate scan, the network and process scan, the descriptor and the
// Build.cs files, and the checklist the ledger points to. Reads the tree below /repo/exporters/unreal (mounted read-only).
#include <algorithm>
#include <cctype>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <map>
#include <regex>
#include <set>
#include <sstream>

#include "Core/Model.h"
#include "doctest/doctest.h"
#include "support.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;
namespace fs = std::filesystem;

namespace {

constexpr int kStubLineBudget = 800;
const char* kProvenance =
    "// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only";

std::string Root() { return Env::Repo() + "/exporters/unreal"; }

std::vector<std::string> Files(const std::string& folder, const std::vector<std::string>& extensions) {
  std::vector<std::string> found;
  for (const auto& entry : fs::recursive_directory_iterator(folder)) {
    if (!entry.is_regular_file()) continue;
    const std::string extension = entry.path().extension().string();
    if (std::find(extensions.begin(), extensions.end(), extension) != extensions.end()) found.push_back(entry.path().generic_string());
  }
  std::sort(found.begin(), found.end());
  return found;
}

std::vector<std::string> Lines(const std::string& text) {
  std::vector<std::string> lines;
  std::istringstream in(text);
  std::string line;
  while (std::getline(in, line)) lines.push_back(line);
  return lines;
}

std::string Trim(const std::string& text) {
  const std::size_t first = text.find_first_not_of(" \t\r");
  if (first == std::string::npos) return "";
  return text.substr(first, text.find_last_not_of(" \t\r") - first + 1);
}

// The text without comments and without the inside of string and character literals.
std::string Code(const std::string& text) {
  std::string out;
  for (std::size_t i = 0; i < text.size(); i++) {
    if (text.compare(i, 2, "//") == 0) {
      while (i < text.size() && text[i] != '\n') i++;
      out += '\n';
    } else if (text.compare(i, 2, "/*") == 0) {
      const std::size_t end = text.find("*/", i + 2);
      i = end == std::string::npos ? text.size() : end + 1;
    } else if (text[i] == '"' || text[i] == '\'') {
      const char quote = text[i];
      out += quote;
      for (i++; i < text.size() && text[i] != quote && text[i] != '\n'; i++) {
        if (text[i] == '\\') i++;
      }
      out += quote;
    } else {
      out += text[i];
    }
  }
  return out;
}

bool IsWordChar(char c) { return std::isalnum(static_cast<unsigned char>(c)) || c == '_'; }

// The index just past the template prefix `template <...>` of `line`, or 0 when it has none.
std::size_t AfterTemplate(const std::string& line) {
  if (line.compare(0, 8, "template") != 0) return 0;
  std::size_t at = line.find('<');
  int depth = 0;
  for (; at < line.size(); at++) {
    if (line[at] == '<') depth++;
    if (line[at] == '>' && --depth == 0) return at + 1;
  }
  return 0;
}

std::string Word(const std::string& text, std::size_t from) {
  while (from < text.size() && !IsWordChar(text[from]) && text[from] != '~') from++;
  std::size_t to = from;
  while (to < text.size() && (IsWordChar(text[to]) || text[to] == '~')) to++;
  return text.substr(from, to - from);
}

std::string BeforeParen(const std::string& declaration) {
  const std::size_t paren = declaration.find('(');
  const std::size_t op = declaration.find("operator");
  if (op != std::string::npos && op < paren) return Trim(declaration.substr(op, paren - op));
  std::size_t end = paren;
  while (end > 0 && declaration[end - 1] == ' ') end--;
  std::size_t begin = end;
  while (begin > 0 && (IsWordChar(declaration[begin - 1]) || declaration[begin - 1] == '~')) begin--;
  return declaration.substr(begin, end - begin);
}

bool OursOnly(const std::string& name) { return name.find("ShipCheckStub") != std::string::npos; }

struct Scope {
  std::string name;
  bool type;
  int depth;
};

// The symbols a stub file declares, one per type, member, enum value, function, global and macro, as the ledger names them
// (`Type::member`). The stubs are written one declaration per line, which this reads.
std::set<std::string> StubSymbols(const std::string& text) {
  std::set<std::string> symbols;
  std::vector<Scope> scopes;
  int depth = 0;
  for (std::string line : Lines(Code(text))) {
    line = Trim(line);
    if (line.empty() || line == "#pragma once" || (line[0] == '#' && line.compare(0, 8, "#define ") != 0)) continue;
    if (line.compare(0, 8, "#define ") == 0) {
      const std::string name = Word(line, 8);
      if (!OursOnly(name)) symbols.insert(name);
      continue;
    }
    std::string declaration = line.substr(AfterTemplate(line));
    declaration = Trim(declaration);
    for (const char* prefix : {"extern ", "static ", "friend ", "virtual ", "explicit ", "inline ", "constexpr "}) {
      const std::string text_prefix = prefix;
      while (declaration.compare(0, text_prefix.size(), text_prefix) == 0) declaration = Trim(declaration.substr(text_prefix.size()));
    }
    const std::string qualifier = [&] {
      std::string joined;
      for (const Scope& scope : scopes) joined += scope.name + "::";
      return joined;
    }();
    const bool inType = !scopes.empty() && scopes.back().type;
    const int opens = static_cast<int>(std::count(line.begin(), line.end(), '{'));
    const int closes = static_cast<int>(std::count(line.begin(), line.end(), '}'));
    if (declaration.compare(0, 10, "namespace ") == 0) {
      symbols.insert(qualifier + Word(declaration, 10));
      scopes.push_back({Word(declaration, 10), false, depth});
    } else if (declaration.compare(0, 6, "using ") == 0) {
      symbols.insert(qualifier + Word(declaration, 6));
    } else if (declaration.compare(0, 5, "enum ") == 0) {
      std::size_t at = 5;
      const bool scoped = declaration.compare(5, 6, "class ") == 0;
      if (scoped) at = 11;
      const std::string name = Word(declaration, at);
      symbols.insert(qualifier + name);
      const std::size_t open = declaration.find('{');
      const std::size_t close = declaration.find('}');
      std::string values = declaration.substr(open + 1, close - open - 1);
      std::istringstream parts(values);
      std::string value;
      while (std::getline(parts, value, ',')) {
        const std::string label = Word(value, 0);
        if (!label.empty()) symbols.insert(qualifier + (scoped ? name + "::" : "") + label);
      }
    } else if ((declaration.compare(0, 6, "class ") == 0 || declaration.compare(0, 7, "struct ") == 0) && declaration.find('(') == std::string::npos) {
      const std::string name = Word(declaration, declaration[0] == 'c' ? 6 : 7);
      if (!OursOnly(name) && (declaration.find('{') != std::string::npos || declaration.back() == ';')) symbols.insert(qualifier + name);  // also a forward declaration
      if (declaration.find('{') != std::string::npos && opens > closes && !OursOnly(name)) scopes.push_back({name, true, depth});
    } else if (inType) {
      if (declaration.compare(0, 7, "public:") != 0 && declaration.compare(0, 8, "private:") != 0 && declaration != "}" && declaration != "};") {
        std::string member;
        if (declaration.find('(') != std::string::npos) {
          member = BeforeParen(declaration);
        } else {
          std::size_t cut = declaration.find_first_of(";={");
          const std::size_t bitfield = declaration.find(" : ");  // `uint32 Flag : 1;`; `::` is not a bitfield
          if (bitfield != std::string::npos && bitfield < cut) cut = bitfield;
          const std::string head = Trim(declaration.substr(0, cut));
          std::size_t begin = head.size();
          while (begin > 0 && IsWordChar(head[begin - 1])) begin--;
          member = head.substr(begin);
        }
        if (!member.empty()) symbols.insert(qualifier + member);
      }
    } else if (declaration.find('(') != std::string::npos && declaration[0] != '}') {
      const std::string name = BeforeParen(declaration);
      if (!OursOnly(name) && !name.empty()) symbols.insert(qualifier + name);
    } else if (declaration.compare(0, 1, "}") != 0 && declaration.find(';') != std::string::npos) {
      // a global variable
      std::string head = Trim(declaration.substr(0, declaration.find(';')));
      std::size_t begin = head.size();
      while (begin > 0 && IsWordChar(head[begin - 1])) begin--;
      symbols.insert(qualifier + head.substr(begin));
    }
    depth += opens - closes;
    while (!scopes.empty() && depth <= scopes.back().depth && closes > 0) scopes.pop_back();
  }
  return symbols;
}

struct Row {
  std::string symbol, page, version, date, step, state;
};

// The rows of a ledger table: the lines under the heading that starts with `heading`, up to the next heading.
std::vector<Row> Table(const std::string& ledger, const std::string& heading) {
  std::vector<Row> rows;
  bool inside = false;
  for (const std::string& line : Lines(ledger)) {
    if (line.compare(0, 3, "## ") == 0) inside = line.compare(3, heading.size(), heading) == 0;
    if (!inside || line.compare(0, 3, "| `") != 0) continue;
    std::vector<std::string> cells;
    std::istringstream in(line.substr(1));
    std::string cell;
    while (std::getline(in, cell, '|')) cells.push_back(Trim(cell));
    if (!cells.empty() && cells.back().empty()) cells.pop_back();
    if (cells.size() != 6) {
      FAIL("a ledger row does not have six cells: " << line);
      continue;
    }
    std::string symbol = cells[0];
    symbol = symbol.substr(1, symbol.size() - 2);  // the backticks
    rows.push_back({symbol, cells[1], cells[2], cells[3], cells[4], cells[5]});
  }
  return rows;
}

std::string LedgerText() { return Env::Read(Root() + "/tests/stubs/LEDGER.md"); }

std::string SeamSources() {
  std::string all;
  for (const std::string& path : Files(Root() + "/ShipCheck/Source/ShipCheckRuntime", {".h", ".cpp"})) all += Env::Read(path) + "\n";
  for (const std::string& path : Files(Root() + "/ShipCheck/Source/ShipCheckEditor", {".h", ".cpp"})) all += Env::Read(path) + "\n";
  return all;
}

std::set<std::string> OwnNames(const std::string& code) {
  std::set<std::string> own;
  static const std::regex declared("\\b(?:class|struct|enum class|enum|using|namespace)\\s+(?:[A-Z_]+_API\\s+)?([A-Za-z_][A-Za-z0-9_]*)");
  for (std::sregex_iterator it(code.begin(), code.end(), declared), end; it != end; ++it) own.insert((*it)[1]);
  return own;
}

}  // namespace

TEST_CASE("every stub file starts with the provenance line and the stubs stay within the line budget") {
  int lines = 0;
  int files = 0;
  for (const std::string& path : Files(Root() + "/tests/stubs", {".h"})) {
    const std::string text = Env::Read(path);
    CHECK_MESSAGE(text.compare(0, std::string(kProvenance).size(), kProvenance) == 0, path);
    lines += static_cast<int>(Lines(text).size());
    files++;
  }
  CHECK(files >= 40);
  CHECK_MESSAGE(lines <= kStubLineBudget, "the stubs hold " << lines << " lines; the budget of docs/exporters.md 13.3 is " << kStubLineBudget);
}

TEST_CASE("no Epic text or boilerplate is anywhere in the Unreal tree") {
  const std::vector<std::string> banned = {"Copyright Epic Games", "Epic Games, Inc.", "Copyright (c) Epic", "EPIC GAMES"};
  static const std::regex engineApi("\\b(CORE|ENGINE|COREUOBJECT|SLATE|SLATECORE|UMG|ENHANCEDINPUT|UNREALED|DEVELOPERSETTINGS|INPUTCORE|APPLICATIONCORE|MODULEMANAGER)_API\\b");
  int scanned = 0;
  for (const std::string& path : Files(Root(), {".h", ".cpp", ".cs", ".uplugin", ".md", ".sh", ".txt", ".yml"})) {
    if (path.find("/tests/seam/scan_tests.cpp") != std::string::npos || path.find("/tests/core/security_tests.cpp") != std::string::npos) continue;  // they name the strings they scan for
    const std::string text = Env::Read(path);
    scanned++;
    for (const std::string& needle : banned) CHECK_MESSAGE(text.find(needle) == std::string::npos, path << " holds " << needle);
    CHECK_MESSAGE(!std::regex_search(text, engineApi), path << " declares an engine module's export macro");
    if (path.find("/tests/stubs/") != std::string::npos) {
      for (const std::string& line : Lines(text)) {
        if (line.compare(0, 8, "#define ") == 0) continue;  // a stub defines the macro as nothing
        CHECK_MESSAGE(line.find("GENERATED_BODY()") == std::string::npos, path << " has GENERATED_BODY() outside a #define");
        CHECK_MESSAGE(line.find("UCLASS(") == std::string::npos, path << " has UCLASS( outside a #define");
      }
    }
  }
  CHECK(scanned > 100);
}

TEST_CASE("the ledger has one row per stubbed symbol and no row without a stub") {
  std::set<std::string> stubbed;
  for (const std::string& path : Files(Root() + "/tests/stubs", {".h"})) {
    for (const std::string& symbol : StubSymbols(Env::Read(path))) stubbed.insert(symbol);
  }
  std::set<std::string> rows;
  for (const Row& row : Table(LedgerText(), "Stubbed symbols")) {
    CHECK_MESSAGE(rows.insert(row.symbol).second, "twice in the ledger: " << row.symbol);
  }
  std::string missing, extra;
  for (const std::string& symbol : stubbed) {
    if (rows.count(symbol) == 0) missing += symbol + "\n";
  }
  for (const std::string& symbol : rows) {
    if (stubbed.count(symbol) == 0) extra += symbol + "\n";
  }
  CHECK_MESSAGE(missing.empty(), "stubbed and not in the ledger:\n" << missing);
  CHECK_MESSAGE(extra.empty(), "in the ledger and not stubbed:\n" << extra);
  CHECK(stubbed.size() > 100);
}

TEST_CASE("every ledger row names a page, the engine version, a date and a checklist step that exists") {
  const std::string manual = Env::Read(Env::Repo() + "/docs/manual-tests.md");
  const std::size_t section = manual.find("\n## 3. Unreal");
  REQUIRE(section != std::string::npos);
  const std::string unreal = manual.substr(section);
  static const std::regex date("^2026-[0-9]{2}-[0-9]{2}$");
  static const std::regex state("^(not seen in a real engine|seen on 5\\.9 on 20[0-9]{2}-[0-9]{2}-[0-9]{2})$");
  std::set<std::string> steps;
  std::vector<Row> all = Table(LedgerText(), "Stubbed symbols");
  for (const Row& row : Table(LedgerText(), "Names that are not stubbed")) all.push_back(row);
  CHECK(all.size() > 100);
  for (const Row& row : all) {
    CHECK_MESSAGE(!row.page.empty(), row.symbol << " has no page");
    CHECK_MESSAGE(row.version == "5.9", row.symbol << " version " << row.version);
    CHECK_MESSAGE(std::regex_match(row.date, date), row.symbol << " date " << row.date);
    CHECK_MESSAGE(std::regex_match(row.state, state), row.symbol << " state " << row.state);
    CHECK_MESSAGE(unreal.find("| " + row.step + " |") != std::string::npos, row.symbol << " names the step " << row.step << " that the checklist does not have");
    steps.insert(row.step);
  }
  CHECK(steps.size() >= 8);
}

TEST_CASE("the seam names no Unreal symbol that is neither stubbed nor in the ledger") {
  std::set<std::string> known;
  for (const Row& row : Table(LedgerText(), "Stubbed symbols")) known.insert(row.symbol.substr(0, row.symbol.find("::")));
  for (const Row& row : Table(LedgerText(), "Names that are not stubbed")) known.insert(row.symbol);
  std::string code;
  for (const std::string& path : Files(Root() + "/ShipCheck/Source/ShipCheckRuntime", {".h", ".cpp"})) code += Code(Env::Read(path)) + "\n";
  for (const std::string& path : Files(Root() + "/ShipCheck/Source/ShipCheckEditor", {".h", ".cpp"})) code += Code(Env::Read(path)) + "\n";
  std::string raw = SeamSources();
  const std::set<std::string> own = OwnNames(code);
  static const std::regex unreal("\\b[UAFEIST][A-Z][A-Za-z0-9_]*\\b");
  std::set<std::string> unknown;
  for (std::sregex_iterator it(code.begin(), code.end(), unreal), end; it != end; ++it) {
    const std::string name = (*it).str();
    if (name.compare(0, 9, "SHIPCHECK") == 0 || name.find("ShipCheck") != std::string::npos || own.count(name) != 0 || known.count(name) != 0) continue;
    unknown.insert(name);
  }
  std::string list;
  for (const std::string& name : unknown) list += name + "\n";
  CHECK_MESSAGE(unknown.empty(), "named by the seam, in neither the stubs nor the ledger:\n" << list);
  // The specifiers of the reflection macros and the log tokens are not stubbed (the macros swallow them); each one is a ledger row.
  static const std::regex specifiers("\\b(?:UCLASS|UPROPERTY|UFUNCTION)\\(([^)]*)\\)");
  std::set<std::string> used;
  for (std::sregex_iterator it(raw.begin(), raw.end(), specifiers), end; it != end; ++it) {
    std::istringstream parts((*it)[1].str());
    std::string part;
    while (std::getline(parts, part, ',')) {
      const std::string word = Word(Trim(part), 0);
      if (!word.empty()) used.insert(word);
    }
  }
  static const std::regex logTokens("UE_LOG\\(\\w+,\\s*(\\w+)|DEFINE_LOG_CATEGORY_STATIC\\(\\w+,\\s*(\\w+),\\s*(\\w+)\\)");
  for (std::sregex_iterator it(raw.begin(), raw.end(), logTokens), end; it != end; ++it) {
    for (std::size_t group = 1; group < it->size(); group++) {
      if ((*it)[group].matched) used.insert((*it)[group].str());
    }
  }
  CHECK(used.size() >= 6);
  std::set<std::string> listed;
  for (const Row& row : Table(LedgerText(), "Names that are not stubbed")) listed.insert(row.symbol);
  for (const std::string& name : used) CHECK_MESSAGE(listed.count(name) != 0, "a reflection specifier or log token not in the ledger: " << name);
}

TEST_CASE("the names the build supplies are the ones the compile check defines") {
  const std::string script = Env::Read(Root() + "/tools/run-tests.sh");
  for (const char* name : {"UE_BUILD_DEBUG", "UE_BUILD_DEVELOPMENT", "UE_BUILD_TEST", "UE_BUILD_SHIPPING", "WITH_EDITOR"}) {
    CHECK_MESSAGE(script.find(std::string("-D") + name) != std::string::npos, name << " is not defined by the compile check");
  }
  std::set<std::string> listed;
  for (const Row& row : Table(LedgerText(), "Names that are not stubbed")) listed.insert(row.symbol);
  for (const char* name : {"UE_BUILD_SHIPPING", "UE_BUILD_DEVELOPMENT", "WITH_EDITOR"}) CHECK_MESSAGE(listed.count(name) != 0, name);
}

TEST_CASE("no network, process or telemetry API is named anywhere in the plugin") {
  const std::vector<std::string> names = {"<winsock", "<sys/socket", "<netinet", "<curl", "CreateProcess", "ShellExecute", "FSocket", "ISocketSubsystem",
                                          "FHttpModule", "IHttpRequest", "FHttpManager", "FPlatformProcess::CreateProc", "FPlatformProcess::LaunchURL",
                                          "FTcpSocketBuilder", "FUdpSocketBuilder", "FWebSocketsModule", "FPlatformMisc::RequestExit"};
  static const std::regex calls("(^|[^A-Za-z0-9_])(system|popen|fork)\\(");
  int scanned = 0;
  for (const std::string& path : Files(Root() + "/ShipCheck", {".h", ".cpp", ".cs", ".uplugin"})) {
    const std::string text = Env::Read(path);
    const std::string code = path.find(".cs") != std::string::npos ? text : Code(text);
    scanned++;
    for (const std::string& needle : names) CHECK_MESSAGE(code.find(needle) == std::string::npos, path << " names " << needle);
    CHECK_MESSAGE(!std::regex_search(code, calls), path << " calls system, popen or fork");
    if (path.find("/ShipCheckCore/") != std::string::npos) {
      CHECK_MESSAGE(code.find("<thread>") == std::string::npos, path << " includes <thread> in the core");
      CHECK_MESSAGE(code.find("<future>") == std::string::npos, path << " includes <future> in the core");
    }
  }
  CHECK(scanned > 90);
}

TEST_CASE("the descriptor lists three modules for Win64 and Linux and the Build.cs files depend on no network module") {
  const Model::Parsed parsed = Model::FromJson(Env::Read(Root() + "/ShipCheck/ShipCheck.uplugin"));
  REQUIRE(parsed.ok);
  const Value& plugin = parsed.value;
  CHECK(plugin.Get("EngineVersion").AsString() == "5.9.0");
  REQUIRE(plugin.Get("SupportedTargetPlatforms").Size() == 2);
  CHECK(plugin.Get("SupportedTargetPlatforms").At(0).AsString() == "Win64");
  CHECK(plugin.Get("SupportedTargetPlatforms").At(1).AsString() == "Linux");
  REQUIRE(plugin.Get("Modules").Size() == 3);
  const char* expected[3][2] = {{"ShipCheckCore", "Runtime"}, {"ShipCheckRuntime", "Runtime"}, {"ShipCheckEditor", "Editor"}};
  for (std::size_t i = 0; i < 3; i++) {
    const Value& module = plugin.Get("Modules").At(i);
    CHECK(module.Get("Name").AsString() == expected[i][0]);
    CHECK(module.Get("Type").AsString() == expected[i][1]);
    REQUIRE(module.Get("PlatformAllowList").Size() == 2);
    CHECK(module.Get("PlatformAllowList").At(0).AsString() == "Win64");
    CHECK(module.Get("PlatformAllowList").At(1).AsString() == "Linux");
  }
  CHECK(plugin.Get("Plugins").At(0).Get("Name").AsString() == "EnhancedInput");
  CHECK(plugin.Get("Description").AsString().find("Unreal Engine 5.9 target; core tested in CI; not verified in Unreal") != std::string::npos);
  static const std::set<std::string> allowed = {"Core",     "CoreUObject", "Engine",          "DeveloperSettings", "ShipCheckCore", "ShipCheckRuntime", "Slate",
                                                "SlateCore", "InputCore",   "ApplicationCore", "EnhancedInput",     "UMG",           "UnrealEd"};
  static const std::regex quoted("\"([A-Za-z0-9_]+)\"");
  int builds = 0;
  for (const std::string& path : Files(Root() + "/ShipCheck/Source", {".cs"})) {
    builds++;
    for (const std::string& line : Lines(Env::Read(path))) {
      if (line.find("DependencyModuleNames") == std::string::npos) continue;
      for (std::sregex_iterator it(line.begin(), line.end(), quoted), end; it != end; ++it) {
        CHECK_MESSAGE(allowed.count((*it)[1]) != 0, path << " depends on " << (*it)[1]);
      }
    }
    for (const char* banned : {"HTTP", "Sockets", "Networking", "WebSockets", "OnlineSubsystem"}) {
      for (const std::string& line : Lines(Env::Read(path))) {
        if (line.find("DependencyModuleNames") != std::string::npos) CHECK_MESSAGE(line.find(std::string("\"") + banned + "\"") == std::string::npos, path << " depends on " << banned);
      }
    }
  }
  CHECK(builds == 3);
}

TEST_CASE("the descriptor's version carries the root VERSION file") {
  std::string version = Env::Read(Env::Repo() + "/VERSION");
  while (!version.empty() && (version.back() == '\n' || version.back() == '\r')) version.pop_back();
  int parts[4] = {0, 0, 0, 0};
  REQUIRE(std::sscanf(version.c_str(), "%d.%d.%d.%d", &parts[0], &parts[1], &parts[2], &parts[3]) == 4);
  const Model::Parsed parsed = Model::FromJson(Env::Read(Root() + "/ShipCheck/ShipCheck.uplugin"));
  REQUIRE(parsed.ok);
  CHECK(parsed.value.Get("VersionName").AsString() == std::to_string(parts[0]) + "." + std::to_string(parts[1]) + "." + std::to_string(parts[2]));
  CHECK(parsed.value.Get("Version").AsInt() == parts[0] * 1000000 + parts[1] * 10000 + parts[2] * 100 + parts[3]);
}

TEST_CASE("the capture is compiled in only by the two opt-ins of a Shipping build") {
  const std::string gate = Env::Read(Root() + "/ShipCheck/Source/ShipCheckRuntime/Public/Plain/Gate.h");
  CHECK(gate.find("UE_BUILD_SHIPPING") != std::string::npos);
  CHECK(gate.find("SHIPCHECK_RELEASE_CAPTURE") != std::string::npos);
  const std::string build = Env::Read(Root() + "/ShipCheck/Source/ShipCheckRuntime/ShipCheckRuntime.Build.cs");
  CHECK(build.find("UnrealTargetConfiguration.Shipping") != std::string::npos);
  CHECK(build.find("GetEnvironmentVariable(\"SHIPCHECK_RELEASE_CAPTURE\") == \"1\"") != std::string::npos);
  // Every plain runtime source and every glue source that holds capture code is inside the guard.
  for (const std::string& path : Files(Root() + "/ShipCheck/Source/ShipCheckRuntime/Private/Plain", {".cpp"})) {
    const std::string text = Env::Read(path);
    CHECK_MESSAGE(text.find("#if SHIPCHECK_CAPTURE") != std::string::npos, path);
    CHECK_MESSAGE(text.rfind("#endif") != std::string::npos, path);
  }
  const std::string settings = Env::Read(Root() + "/ShipCheck/Source/ShipCheckRuntime/Public/ShipCheckSettings.h");
  CHECK(settings.find("bCaptureAutostart = false") != std::string::npos);
  CHECK(settings.find("bAllowInRelease = false") != std::string::npos);
}

TEST_CASE("the Unreal section of the checklist covers the ledger, the label and the guard") {
  const std::string manual = Env::Read(Env::Repo() + "/docs/manual-tests.md");
  const std::size_t section = manual.find("\n## 3. Unreal");
  REQUIRE(section != std::string::npos);
  const std::string unreal = manual.substr(section);
  CHECK(unreal.find("not verified in Unreal") != std::string::npos);
  CHECK(unreal.find("Result of a run") != std::string::npos);
  CHECK(unreal.find("(none yet)") != std::string::npos);
  for (const char* topic : {"ShipCheckManifest", "ShipCheck.ExportUi", "-ShipCheckCapture", "SHIPCHECK_RELEASE_CAPTURE", "Enhanced Input", "PlatformAllowList", "Headless layout", "DPI"}) {
    CHECK_MESSAGE(unreal.find(topic) != std::string::npos, "the Unreal checklist does not mention " << topic);
  }
}

namespace {

// The lines of a stub that hold more than one declaration (more than one `;` outside a comment): StubSymbols reads one
// declaration per line and would miss the others.
std::vector<std::string> CrowdedLines(const std::string& text) {
  std::vector<std::string> crowded;
  for (const std::string& line : Lines(Code(text))) {
    if (std::count(line.begin(), line.end(), ';') > 1) crowded.push_back(Trim(line));
  }
  return crowded;
}

}  // namespace

TEST_CASE("a stub line holds one declaration, so the symbol scan cannot miss one") {
  for (const std::string& path : Files(Root() + "/tests/stubs", {".h"})) CHECK_MESSAGE(CrowdedLines(Env::Read(path)).empty(), path << " has a line with two declarations");
  // Planted cases: two declarations on one line are found; a comment or a string with a semicolon is not a declaration.
  CHECK(CrowdedLines("class X { int A; int B; };\n").size() == 1);
  CHECK(CrowdedLines("int A; int B;\n").size() == 1);
  CHECK(CrowdedLines("int A; // x; y;\n").empty());
  CHECK(CrowdedLines("/* a; b; */ int A;\n").empty());
  CHECK(CrowdedLines("#define S \";;\"\n").empty());
  CHECK(CrowdedLines("int A;\nint B;\n").empty());
}
