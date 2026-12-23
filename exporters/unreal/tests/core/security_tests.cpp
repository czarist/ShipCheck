// What the core must never contain (docs/exporters.md 13.3 and 13.9, DECISIONS.md #54): no network, no process, no
// engine, no thread, no wall clock, no exception, and nothing of Epic's. A source scan, because the core is compiled
// without the engine on purpose.

#include <algorithm>
#include <filesystem>
#include <set>
#include <string>
#include <vector>

#include "doctest/doctest.h"
#include "support.h"

using namespace shipcheck::exporters::tests;

namespace {

std::string UnrealRoot() { return Env::Repo() + "/exporters/unreal"; }
std::string CoreRoot() { return UnrealRoot() + "/ShipCheck/Source/ShipCheckCore"; }

std::vector<std::string> Files(const std::string& root, bool sourcesOnly) {
  std::vector<std::string> found;
  for (const auto& entry : std::filesystem::recursive_directory_iterator(root)) {
    if (!entry.is_regular_file()) continue;
    const std::string name = entry.path().generic_string();
    const std::string ext = entry.path().extension().string();
    if (!sourcesOnly || ext == ".h" || ext == ".cpp") found.push_back(name);
  }
  std::sort(found.begin(), found.end());
  return found;
}

}  // namespace

TEST_CASE("the core sources exist") {
  const std::vector<std::string> sources = Files(CoreRoot(), true);
  CHECK_MESSAGE(sources.size() >= 30, "sources found: " << sources.size());
}

// The needles are written in two parts so that this file does not contain them either.
TEST_CASE("the core never names a network, process, thread, clock or engine API") {
  const std::vector<std::string> needles = {
      "<winsock",      "<sys/socket",  "<netinet",    "<netdb",       "<arpa/inet",       "<curl",         "<thread>",
      "<future>",      "<mutex>",      "<atomic>",    "<chrono>",     "<ctime>",          "<time.h>",      "<regex>",
      "<windows.h>",   "<unistd.h>",   "<spawn.h>",   "<sys/wait.h>", "<signal.h>",       "<dlfcn.h>",     "<iostream>",
      "sys" "tem(",    "po" "pen(",    "for" "k(",    "exec" "v",     "exec" "l(",        "CreateProcess", "ShellExecute",
      "WinExec",       "LoadLibrary",  "dlopen",      "getenv",       "gettimeofday",     "clock_gettime", "std::time",
      "time(nullptr)", "time(NULL)",   "std::thread", "std::async",   "FSocket",          "ISocketSubsystem", "FHttpModule",
      "IHttpRequest",  "FHttpManager", "CreateProc",  "LaunchURL",    "FTcpSocketBuilder", "FUdpSocketBuilder", "FWebSocketsModule",
      "FString",       "TArray",       "FName",       "UObject",      "CoreMinimal",      "UE_LOG",        "typeid",
      "dynamic_cast",  "thr" "ow ",    "thr" "ow;",   " tr" "y {",     "cat" "ch (",
  };
  for (const std::string& path : Files(CoreRoot(), true)) {
    const std::string text = Env::Read(path);
    for (const std::string& needle : needles) {
      CHECK_MESSAGE(text.find(needle) == std::string::npos, path << " names " << needle);
    }
  }
}

// The include directives of a text: `#`, optional blanks, `include`, optional blanks, then `<` or `"`. Each is the
// opener and the name up to the closer.
std::vector<std::string> IncludesOf(const std::string& text) {
  std::vector<std::string> found;
  std::size_t at = 0;
  while (at < text.size()) {
    std::size_t end = text.find('\n', at);
    if (end == std::string::npos) end = text.size();
    std::size_t i = at;
    const auto blanks = [&]() { while (i < end && (text[i] == ' ' || text[i] == '\t')) i++; };
    blanks();
    if (i < end && text[i] == '#') {
      i++;
      blanks();
      if (text.compare(i, 7, "include") == 0) {
        i += 7;
        blanks();
        if (i < end && (text[i] == '<' || text[i] == '"')) {
          const char closer = text[i] == '<' ? '>' : '"';
          const std::size_t stop = text.find(closer, i + 1);
          found.push_back(stop == std::string::npos || stop > end ? text.substr(i, end - i) : text.substr(i, stop - i + 1));
        }
      }
    }
    at = end + 1;
  }
  return found;
}

TEST_CASE("the include scan sees every spelling of an include") {
  const std::vector<std::string> found = IncludesOf("#include<cstdlib>\n# include <x>\n  #\tinclude\t\"Core/A.h\"\n#include <a>");
  REQUIRE(found.size() == 4);
  CHECK(found[0] == "<cstdlib>");
  CHECK(found[1] == "<x>");
  CHECK(found[2] == "\"Core/A.h\"");
  CHECK(found[3] == "<a>");
  CHECK(IncludesOf("#include ").empty());
  CHECK(IncludesOf("#include <broken").size() == 1);
  CHECK(IncludesOf("// #include <x>\n#define include <x>\n").empty());
}

TEST_CASE("the core includes only the standard library and its own headers") {
  const std::set<std::string> allowed = {"algorithm", "array",  "bitset",   "cerrno",        "charconv", "cstddef", "cstdint",
                                         "cmath", "cstdlib", "optional", "filesystem", "fstream", "functional", "initializer_list", "limits",  "map",     "memory", "set",
                                         "string",  "string_view", "system_error", "unordered_set", "utility", "vector"};
  std::size_t includes = 0;
  for (const std::string& path : Files(CoreRoot(), true)) {
    if (path.size() >= 23 && path.compare(path.size() - 23, 23, "ShipCheckCoreModule.cpp") == 0) {
      // E23: the one engine include of the core module, outside the gate and outside Private/Core; nothing else may have one.
      const std::vector<std::string> engine = IncludesOf(Env::Read(path));
      REQUIRE(engine.size() == 1);
      CHECK(engine[0] == "\"Modules/ModuleManager.h\"");
      CHECK(path.find("/Private/Core/") == std::string::npos);
      continue;
    }
    for (const std::string& line : IncludesOf(Env::Read(path))) {
      includes++;
      if (line[0] == '<') {
        const std::string name = line.substr(1, line.size() - 2);
        CHECK_MESSAGE((allowed.count(name) == 1 && line.back() == '>'), path << " includes " << line);
      } else {
        CHECK_MESSAGE(line.rfind("\"Core/", 0) == 0, path << " includes " << line);
      }
    }
  }
  CHECK(includes > 50);
}

// docs/exporters.md 13.3 item 4: the strings Epic puts in its files, anywhere under exporters/unreal/ except this file
// (which has to name them).
TEST_CASE("no Epic text or macro is anywhere in the tree") {
  const std::vector<std::string> needles = {"Copyright " "Epic Games", "Epic Games" ", Inc.", "GENERATED" "_BODY()", "UCLASS" "(", "USTRUCT" "(", "UFUNCTION" "(",
                                            "UPROPERTY" "(", "Copyright (c) " "Epic"};
  std::size_t scanned = 0;
  for (const std::string& path : Files(UnrealRoot(), false)) {
    if (path.size() >= 18 && path.compare(path.size() - 18, 18, "security_tests.cpp") == 0) continue;
    if (path.size() >= 14 && path.compare(path.size() - 14, 14, "scan_tests.cpp") == 0) continue;  // E23: the seam scan names them too
    // E23: the seam is Unreal code, so it uses the reflection macros; the stubs only define them as nothing (tests/seam/scan_tests.cpp
    // holds the rule for both). The Epic text is banned everywhere.
    const bool seam = path.find("/ShipCheckRuntime/") != std::string::npos || path.find("/ShipCheckEditor/") != std::string::npos || path.find("/tests/stubs/") != std::string::npos;
    const std::string text = Env::Read(path);
    scanned++;
    for (const std::string& needle : needles) {
      const bool macro = needle.find("(") != std::string::npos && needle.find("Epic") == std::string::npos;
      if (seam && macro) continue;
      CHECK_MESSAGE(text.find(needle) == std::string::npos, path << " has " << needle);
    }
  }
  CHECK(scanned > 30);
}

TEST_CASE("no engine export macro is in a core declaration") {
  for (const std::string& path : Files(CoreRoot(), true)) {
    const std::string text = Env::Read(path);
    for (std::size_t at = text.find("_API"); at != std::string::npos; at = text.find("_API", at + 1)) {
      const bool macro = at > 0 && text[at - 1] >= 'A' && text[at - 1] <= 'Z';
      CHECK_MESSAGE(!macro, path << " has an export macro");
    }
  }
}

