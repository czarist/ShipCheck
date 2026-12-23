// Fault injection for the coverage gate (docs/exporters.md 13.5): hand-made gcov JSON reports that are below 80% for
// the lines, for the methods and for the class rule, each alone, must end in exit 3; an empty report must fail; a
// report that cannot be read, or a source that has no data, ends in 2. Without these a gate that always passed would
// pass the real run too. Also: how the class of a function is read from its demangled name.

#define DOCTEST_CONFIG_IMPLEMENT_WITH_MAIN
#include <filesystem>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

#include "doctest/doctest.h"
#include "gate.h"
#include "../core/support.h"

using shipcheck::exporters::tests::Env;
using shipcheck::tools::Gate;

namespace {

// A function with its lines as (number, count).
struct Fn {
  std::string name;
  std::vector<std::pair<int, long long>> lines;

  // `count` lines, the first `hit` of them executed.
  Fn(std::string demangled, int count, int hit, int from = 1) : name(std::move(demangled)) {
    for (int i = 0; i < count; i++) lines.emplace_back(from + i, i < hit ? 1 : 0);
  }
};

struct Src {
  std::string file;
  std::vector<Fn> functions;
};

std::string Json(const std::vector<Src>& sources) {
  std::string out = "{\"format_version\": \"2\", \"files\": [";
  bool firstFile = true;
  for (const Src& source : sources) {
    out += std::string(firstFile ? "" : ",") + "{\"file\": \"" + source.file + "\", \"functions\": [";
    firstFile = false;
    bool first = true;
    for (const Fn& fn : source.functions) {
      out += std::string(first ? "" : ",") + "{\"name\": \"m_" + fn.name + "\", \"demangled_name\": \"" + fn.name + "\", \"start_line\": 1, \"end_line\": 2}";
      first = false;
    }
    out += "], \"lines\": [";
    first = true;
    for (const Fn& fn : source.functions) {
      for (const auto& line : fn.lines) {
        out += std::string(first ? "" : ",") + "{\"line_number\": " + std::to_string(line.first) + ", \"function_name\": \"m_" + fn.name +
               "\", \"count\": " + std::to_string(line.second) + "}";
        first = false;
      }
    }
    out += "]}";
  }
  return out + "]}";
}

struct Outcome {
  int code;
  std::string out;
  std::string err;
};

// Runs the gate over `reports` (each one a gcov JSON text), the sources folder holding the given .cpp names.
Outcome Run(const std::vector<std::string>& reports, const std::vector<std::string>& sourceNames) {
  const std::string folder = Env::Scratch("gate");
  std::filesystem::create_directories(folder + "/src");
  for (const std::string& name : sourceNames) {
    std::filesystem::create_directories(std::filesystem::path(folder + "/src/" + name).parent_path());
    Env::Write(folder + "/src/" + name, "// source");
  }
  std::vector<std::string> args = {"--sources", folder + "/src"};
  int n = 0;
  for (const std::string& report : reports) {
    const std::string path = folder + "/r" + std::to_string(n++) + ".json";
    Env::Write(path, report);
    args.push_back(path);
  }
  std::ostringstream out;
  std::ostringstream err;
  const int code = Gate::Run(args, out, err);
  Env::Remove(folder);
  return {code, out.str(), err.str()};
}

const std::string kCore = "/w/ShipCheck/Source/ShipCheckCore/Private/Core/";

std::string One(const std::vector<Fn>& functions, const std::string& file = "A.cpp") { return Json({{kCore + file, functions}}); }

Outcome RunOne(const std::vector<Fn>& functions) { return Run({One(functions)}, {"A.cpp"}); }

}  // namespace

TEST_CASE("a report that meets every measure passes") {
  const Outcome result = RunOne({Fn("ns::Alpha::a()", 5, 5), Fn("ns::Alpha::b()", 5, 5, 10), Fn("ns::Beta::c()", 3, 3, 20)});
  CHECK(result.code == 0);
  CHECK(result.out.find("Lines") != std::string::npos);
  CHECK(result.out.find("Classes") != std::string::npos);
  CHECK(result.out.find("100.00% (13 of 13)") != std::string::npos);
  CHECK(result.out.find("BELOW") == std::string::npos);
}

TEST_CASE("lines below 80 percent alone fail the gate") {
  // nine methods that ran fully, one big method that never ran: the methods (90%) and the classes (90%) hold
  std::vector<Fn> functions;
  std::vector<Src> sources;
  for (int i = 0; i < 9; i++) functions.push_back(Fn("ns::C" + std::to_string(i) + "::m()", 1, 1, 1 + i));
  functions.push_back(Fn("ns::Big::m()", 100, 0, 100));
  const Outcome result = RunOne(functions);
  CHECK(result.code == 3);
  CHECK(result.out.find("Lines") != std::string::npos);
  CHECK(result.out.find("BELOW") != std::string::npos);
  CHECK(result.out.find("Methods  90.00%") != std::string::npos);
  CHECK(result.out.find("Classes  90.00%") != std::string::npos);
}

TEST_CASE("methods below 80 percent alone fail the gate") {
  // nine classes that ran fully with 100 lines each, one class of twenty methods that never ran: lines 97.8% and
  // classes 90% hold, methods 9 of 29 do not
  std::vector<Fn> functions;
  for (int i = 0; i < 9; i++) functions.push_back(Fn("ns::C" + std::to_string(i) + "::m()", 100, 100, 1 + i * 100));
  for (int i = 0; i < 20; i++) functions.push_back(Fn("ns::Dead::m" + std::to_string(i) + "()", 1, 0, 2000 + i));
  const Outcome result = RunOne(functions);
  CHECK(result.code == 3);
  CHECK(result.out.find("Lines    97") != std::string::npos);
  CHECK(result.out.find("Methods  31.00% (9 of 29)  BELOW 80%") != std::string::npos);
  CHECK(result.out.find("Classes  90.00%") != std::string::npos);
  CHECK(result.out.find("not counted: ns::Dead (0 of 20") != std::string::npos);
}

TEST_CASE("the class rule alone fails the gate") {
  // every method ran, but two of the five in each class ran only half of their lines: lines and methods hold, the
  // classes (3 of 5 methods ran every line) do not
  std::vector<Fn> functions;
  int at = 1;
  for (int c = 0; c < 4; c++) {
    for (int m = 0; m < 3; m++, at += 100) functions.push_back(Fn("ns::K" + std::to_string(c) + "::full" + std::to_string(m) + "()", 100, 100, at));
    for (int m = 0; m < 2; m++, at += 100) functions.push_back(Fn("ns::K" + std::to_string(c) + "::half" + std::to_string(m) + "()", 2, 1, at));
  }
  const Outcome result = RunOne(functions);
  CHECK(result.code == 3);
  CHECK(result.out.find("Methods  100.00%") != std::string::npos);
  CHECK(result.out.find("Classes  0.00% (0 of 4)  BELOW 80%") != std::string::npos);
  CHECK(result.out.find("not counted: ns::K0 (3 of 5") != std::string::npos);
  CHECK(result.out.find("partial: ns::K0::half0() (1 of 2 lines)") != std::string::npos);
}

TEST_CASE("a class whose methods never ran is not counted even when it has none to fail") {
  const Outcome result = RunOne({Fn("ns::Alive::a()", 4, 4), Fn("ns::Dead::a()", 1, 0, 10)});
  CHECK(result.out.find("Classes  50.00% (1 of 2)  BELOW 80%") != std::string::npos);
  CHECK(result.code == 3);
}

TEST_CASE("an empty report fails the gate") {
  const Outcome result = Run({Json({{kCore + "A.cpp", {}}})}, {"A.cpp"});
  CHECK(result.code == 2);  // A.cpp has no line: it cannot be measured
  const Outcome none = Run({"{\"files\": []}"}, {});
  CHECK(none.code == 3);
  CHECK(none.out.find("BELOW 80%") != std::string::npos);
}

TEST_CASE("a report that cannot be read ends in 2") {
  CHECK(Run({"not json"}, {}).code == 2);
  CHECK(Run({"[]"}, {}).code == 2);
  CHECK(Run({"{\"files\": 3}"}, {}).code == 2);
  CHECK(Run({"{\"files\": [{\"file\": \"a\", \"lines\": [{\"line_number\": 1, \"count\": \"x\"}]}]}"}, {}).code == 2);
  const Outcome none = Run({}, {});
  CHECK(none.code == 2);
  CHECK(none.err.find("usage") != std::string::npos);
  std::ostringstream out;
  std::ostringstream err;
  CHECK(Gate::Run({"--sources", "/nowhere", "/nowhere/report.json"}, out, err) == 2);
  CHECK(err.str().find("cannot read /nowhere/report.json") != std::string::npos);
  const std::string folder = Env::Scratch("gate");
  Env::Write(folder + "/r.json", "{\"files\": []}");
  CHECK(Gate::Run({"--sources", folder + "/missing", folder + "/r.json"}, out, err) == 2);
  Env::Remove(folder);
}

TEST_CASE("a source with no line in the report cannot be measured") {
  const Outcome result = Run({One({Fn("ns::A::a()", 2, 2)})}, {"A.cpp", "Formats/B.cpp"});
  CHECK(result.code == 2);
  CHECK(result.err.find("cannot measure Formats/B.cpp") != std::string::npos);
  const Outcome covered = Run({Json({{kCore + "A.cpp", {Fn("ns::A::a()", 2, 2)}}, {kCore + "Formats/B.cpp", {Fn("ns::B::b()", 2, 2)}}})}, {"A.cpp", "Formats/B.cpp"});
  CHECK(covered.code == 0);
  // a file of another name that merely ends the same is not the source
  const Outcome impostor = Run({Json({{kCore + "XA.cpp", {Fn("ns::A::a()", 2, 2)}}})}, {"A.cpp"});
  CHECK(impostor.code == 2);
}

TEST_CASE("the files of other folders and the compiler's own functions are left out of the methods") {
  const std::string report = Json({{kCore + "A.cpp",
                                    {Fn("ns::A::a()", 4, 4), Fn("ns::A::a()::{lambda(int)#1}::operator()(int) const", 2, 0, 20),
                                     Fn("_GLOBAL__sub_I_A.cpp", 1, 0, 30), Fn("__static_initialization_and_destruction_0()", 1, 0, 31)}},
                                   {"/usr/include/c++/vector", {Fn("std::vector<int>::push_back(int)", 3, 0)}}});
  const Outcome result = Run({report}, {"A.cpp"});
  CHECK(result.out.find("Methods  100.00% (1 of 1)") != std::string::npos);
  CHECK(result.out.find("Lines    50.00% (4 of 8)") != std::string::npos);
  CHECK(result.code == 3);  // the lines of the lambda and the initialisers still count
}

TEST_CASE("a header function that two files compile is one method with the best of their counts") {
  const std::string header = "/w/ShipCheck/Source/ShipCheckCore/Public/Core/H.h";
  const std::string one = Json({{header, {Fn("ns::H::get()", 2, 0)}}, {kCore + "A.cpp", {Fn("ns::A::a()", 1, 1, 50)}}});
  const std::string two = Json({{header, {Fn("ns::H::get()", 2, 2)}}});
  const Outcome result = Run({one, two}, {"A.cpp"});
  CHECK(result.code == 0);
  CHECK(result.out.find("Methods  100.00% (2 of 2)") != std::string::npos);
  CHECK(result.out.find("Lines    100.00% (3 of 3)") != std::string::npos);
}

TEST_CASE("the class of a function comes from its demangled name") {
  CHECK(Gate::ClassOf("shipcheck::exporters::Check::Integer(shipcheck::exporters::Problems&, int)", "A.cpp") == "shipcheck::exporters::Check");
  CHECK(Gate::ClassOf("shipcheck::exporters::Value::operator=(shipcheck::exporters::Value const&)", "A.cpp") == "shipcheck::exporters::Value");
  CHECK(Gate::ClassOf("shipcheck::exporters::{anonymous}::Reader::Run()", "A.cpp") == "shipcheck::exporters::{anonymous}::Reader");
  CHECK(Gate::ClassOf("shipcheck::exporters::(anonymous namespace)::Reader::Run()", "A.cpp") == "shipcheck::exporters::{anonymous}::Reader");
  CHECK(Gate::ClassOf("shipcheck::exporters::(anonymous namespace)::Scenes(shipcheck::exporters::Problems&)", "/x/Formats/Pb.cpp") == "file:Pb.cpp");
  CHECK(Gate::ClassOf("shipcheck::exporters::Outer::Inner::f()", "A.cpp") == "shipcheck::exporters::Outer::Inner");
  CHECK(Gate::ClassOf("shipcheck::exporters::Box<std::pair<int, int> >::get()", "A.cpp") == "shipcheck::exporters::Box<std::pair<int, int> >");
  CHECK(Gate::ClassOf("main", "/x/m.cpp") == "file:m.cpp");
  CHECK(Gate::ClassOf("freefn(int)", "/x/m.cpp") == "file:m.cpp");
}
