// The build manifest exporter core (docs/exporters.md 3.1, E22), the same cases as the Godot and Unity cores: the walk,
// the hashes, the rules, the references, the limits, the labels, the refusals, the links, and the sample of
// docs/manifest.md 8.2 built from the Starfall build folder and compared as parsed content.

#include <algorithm>
#include <map>
#include <regex>
#include <chrono>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

#ifdef __linux__
#include <sys/stat.h>
#endif

#include "Core/Build/Builder.h"
#include "Core/Build/Notes.h"
#include "Core/Build/Pattern.h"
#include "Core/Build/Platform.h"
#include "Core/Build/Walk.h"
#include "Core/Exporter.h"
#include "Core/Formats/Manifest.h"
#include "Core/Hash.h"
#include "Core/Model.h"
#include "capture_support.h"
#include "doctest/doctest.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;

namespace {

namespace fs = std::filesystem;

void Put(const std::string& root, const std::string& relative, const std::string& content = "") {
  const fs::path path = fs::path(root) / fs::path(relative);
  fs::create_directories(path.parent_path());
  Env::Write(path.generic_string(), content);
}

// `sha256sum` of a file, run in the container: the independent value that the streaming hash must equal.
std::string Sha256Sum(const std::string& path) {
  FILE* pipe = popen(("sha256sum '" + path + "'").c_str(), "r");
  REQUIRE(pipe != nullptr);
  char buffer[65] = {0};
  const std::size_t got = fread(buffer, 1, 64, pipe);
  pclose(pipe);
  return std::string(buffer, got);
}

std::vector<std::string> Listing(const std::string& folder) {
  std::vector<std::string> names;
  for (const auto& entry : fs::directory_iterator(folder)) names.push_back(entry.path().filename().generic_string());
  std::sort(names.begin(), names.end());
  return names;
}

std::vector<std::string> PathsOf(const BuildResult& result) {
  std::vector<std::string> paths;
  const Value& files = result.model.Get("files");
  for (std::size_t i = 0; i < files.Size(); i++) paths.push_back(files.At(i).Get("path").AsString());
  return paths;
}

Value Cfg(const std::string& root, const std::string& extra = "") {
  return J("{\"root\": \"" + root + "\"" + (extra.empty() ? "" : ", " + extra) + "}");
}


// The problems of a result are exactly `expected` (a JSON text of one problem).
void OneProblem(const BuildResult& result, const std::string& expected) {
  REQUIRE_MESSAGE(result.problems.size() == 1, "problems: " << result.problems.size());
  CHECK_MESSAGE(result.problems[0].Equals(J(expected)), expected);
}

void Starfall(const std::string& root) {
  Put(root, "Starfall.exe", "MZ-starfall-executable\n");
  Put(root, "Starfall_Data/level0", "level0 needs textures/hero.png audio/theme.ogg audio/sfx_jump.ogg shaders/lit.shader\n");
  Put(root, "Starfall_Data/textures/hero.png", "PNG-hero-sprite-v1\n");
  Put(root, "Starfall_Data/audio/theme.ogg", "OGG-theme-music\n");
  Put(root, "Starfall_Data/audio/sfx_jump.ogg", "OGG-jump\n");
  Put(root, "Starfall_Data/shaders/lit.shader", "shader-lit\n");
  Put(root, "Starfall_Data/credits.txt", "Thanks for playing\n");
  Put(root, "Starfall_Data/Logs/player.log", "a log the game writes at run time\n");
}

Value StarfallConfig(const std::string& root) {
  return Cfg(root,
             "\"build\": {\"name\": \"Starfall\", \"version\": \"0.3.1\", \"platform\": \"windows-x64\"}, \"unexpected_report\": true, "
             "\"ignore\": [\"Starfall_Data/Logs\"], \"rules\": ["
             "{\"match\": \"Starfall.exe\", \"group\": \"executable\", \"critical\": true}, {\"match\": \"Starfall_Data/level0\", \"group\": \"data\"}, "
             "{\"match\": \"Starfall_Data/textures\", \"group\": \"graphics\"}, {\"match\": \"Starfall_Data/audio\", \"group\": \"audio\"}, "
             "{\"match\": \"Starfall_Data/shaders\", \"group\": \"shaders\"}, {\"match\": \"Starfall_Data/credits.txt\", \"group\": \"data\", \"required\": false}], "
             "\"references\": [{\"match\": \"Starfall_Data/level0\", \"paths\": [\"Starfall_Data/textures/hero.png\", \"Starfall_Data/audio/theme.ogg\", "
             "\"Starfall_Data/audio/sfx_jump.ogg\", \"Starfall_Data/shaders/lit.shader\"]}]");
}

}  // namespace

// ---- the sample ----------------------------------------------------------------------------------------------------

TEST_CASE("the starfall build gives the manifest of section 8.2, as parsed content") {
  const std::string root = Env::Scratch("starfall");
  Starfall(root);
  const BuildResult result = Builder::Write(StarfallConfig(root));
  CHECK(result.problems.empty());
  REQUIRE(result.ok);
  CHECK(result.path == root + "/shipcheck.manifest.json");
  const Model::Parsed written = Model::FromJson(Env::Read(result.path));
  REQUIRE(written.ok);
  Value content = written.value;
  Value expected = Vectors::Load(Env::Conformance() + "/manifest/starfall.expected.json");
  CHECK(content.Get("x-exporter").AsString() == Exporter::Signature());
  content.Erase("x-exporter");
  // The sample lists its files in the order of its table, the exporter in the order of the code points of the paths.
  std::vector<std::pair<std::string, Value>> sorted;
  for (std::size_t i = 0; i < expected.Get("files").Size(); i++) sorted.emplace_back(expected.Get("files").At(i).Get("path").AsString(), expected.Get("files").At(i));
  std::sort(sorted.begin(), sorted.end(), [](const auto& a, const auto& b) { return a.first < b.first; });
  Value files = Value::Array();
  for (const auto& pair : sorted) files.Push(pair.second);
  expected.Set("files", files);
  CHECK(content.Equals(expected));
  CHECK(result.summary.Equals(J("{\"walked\": 8, \"listed\": 7, \"ignored\": 1, \"unlisted\": 0, \"bytes\": 182}")));
  CHECK(result.notes.empty());
  CHECK(Manifest::Validate(written.value).empty());
  const std::string bytes = Env::Read(result.path);
  CHECK(bytes == Exporter::Encode("manifest", result.model).bytes);
  CHECK(bytes.back() == '\n');
  CHECK(bytes.find('\r') == std::string::npos);
  Env::Remove(root);
}

TEST_CASE("every hash equals sha256sum and a file over the read chunk is streamed") {
  const std::string root = Env::Scratch("hash");
  Put(root, "small.txt", "hello\n");
  Put(root, "empty.bin", "");
  std::string big(1048576 + 5000, '\0');
  for (std::size_t i = 0; i < big.size(); i++) big[i] = static_cast<char>((i * 31 + i / 251) % 256);
  Put(root, "Data/big.bin", big);
  for (const int chunk : {1048576, 1000, 7}) {
    const BuildResult built = Builder::Build(Cfg(root, "\"chunk\": " + std::to_string(chunk)));
    CHECK(built.problems.empty());
    const Value& files = built.model.Get("files");
    REQUIRE(files.Size() == 3);
    for (std::size_t i = 0; i < files.Size(); i++) {
      const std::string path = root + "/" + files.At(i).Get("path").AsString();
      CHECK(files.At(i).Get("sha256").AsString() == Sha256Sum(path));
      CHECK(files.At(i).Get("size").AsInt() == static_cast<std::int64_t>(fs::file_size(path)));
    }
  }
  Env::Remove(root);
}

TEST_CASE("the run is deterministic, sorted by code point, and holds no path or time") {
  const std::vector<std::string> names = {"alpha.txt", "Zed.txt", "\xC3\xA9.txt", "Data/b.bin", "Data/B.bin", "Data/a/z.bin", "a-b/c", "a/b", "\xF0\x9F\x98\x80.txt", "\xEF\xBD\x9E.txt"};
  const std::string one = Env::Scratch("det");
  const std::string two = Env::Scratch("det");
  for (const std::string& name : names) Put(one, name, name + "\n");
  for (auto name = names.rbegin(); name != names.rend(); ++name) Put(two, *name, *name + "\n");
  const std::string labels = "\"build\": {\"name\": \"Det\", \"version\": \"1\"}";
  const BuildResult first = Builder::Write(Cfg(one, labels));
  const BuildResult second = Builder::Write(Cfg(two, labels));
  REQUIRE(first.ok);
  REQUIRE(second.ok);
  CHECK(Env::Read(first.path) == Env::Read(second.path));
  const std::vector<std::string> listed = PathsOf(first);
  CHECK(listed.front() == "Data/B.bin");
  CHECK(listed.back() == "\xF0\x9F\x98\x80.txt");
  CHECK(listed[listed.size() - 2] == "\xEF\xBD\x9E.txt");
  CHECK(std::is_sorted(listed.begin(), listed.end()));
  const std::string text = Env::Read(first.path);
  CHECK(text.find(one) == std::string::npos);
  CHECK_FALSE(std::regex_search(text, std::regex("20[0-9]{2}-[0-9]{2}-[0-9]{2}")));
  Env::Remove(one);
  Env::Remove(two);
}

TEST_CASE("the walk lists hidden files, skips the manifest at the root and what ignore covers") {
  const std::string root = Env::Scratch("walk");
  Put(root, ".hidden", "h\n");
  Put(root, ".cache/entry", "c\n");
  Put(root, "shipcheck.manifest.json", "{}\n");
  Put(root, "sub/shipcheck.manifest.json", "{}\n");
  Put(root, "Logs/a.log", "l\n");
  Put(root, "Logs/deep/b.log", "l\n");
  Put(root, "Logs.txt", "not a log folder\n");
  Put(root, "keep.bin", "k\n");
  fs::create_directories(root + "/empty-folder");
  const BuildResult built = Builder::Build(Cfg(root, "\"ignore\": [\"Logs\"]"));
  CHECK(built.problems.empty());
  CHECK(PathsOf(built) == std::vector<std::string>{".cache/entry", ".hidden", "Logs.txt", "keep.bin", "sub/shipcheck.manifest.json"});
  CHECK(built.summary.Get("ignored").AsInt() == 2);
  CHECK(built.summary.Get("walked").AsInt() == 7);
  CHECK(built.model.Get("unexpected").Equals(J("{\"report\": false, \"ignore\": [\"Logs\"]}")));
  Env::Remove(root);
}

TEST_CASE("unexpected is left out by default and report is written when asked") {
  const std::string root = Env::Scratch("unexpected");
  Put(root, "a", "a\n");
  CHECK_FALSE(Builder::Build(Cfg(root)).model.Has("unexpected"));
  CHECK_FALSE(Builder::Build(Cfg(root, "\"unexpected_report\": false")).model.Has("unexpected"));
  CHECK(Builder::Build(Cfg(root, "\"unexpected_report\": true")).model.Get("unexpected").Equals(J("{\"report\": true}")));
  Env::Remove(root);
}

TEST_CASE("rules apply in order and the format's defaults are left out") {
  const std::string root = Env::Scratch("rules");
  for (const char* name : {"Game.exe", "data/a.pck", "data/b.pck", "data/opt/c.pck", "readme.txt"}) Put(root, name, name);
  const BuildResult built = Builder::Build(Cfg(root,
                                               "\"rules\": [{\"match\": \"data\", \"group\": \"data\"}, {\"match\": \"**/*.pck\", \"critical\": true}, "
                                               "{\"match\": \"data/opt\", \"required\": false, \"critical\": false}, "
                                               "{\"match\": \"Game.exe\", \"group\": \"default\", \"required\": true}, {\"match\": \"nothing/*\"}]"));
  CHECK(built.problems.empty());
  std::map<std::string, Value> files;
  for (std::size_t i = 0; i < built.model.Get("files").Size(); i++) files[built.model.Get("files").At(i).Get("path").AsString()] = built.model.Get("files").At(i);
  CHECK(files["Game.exe"].Size() == 3);  // path, size, sha256 only
  CHECK(files["data/a.pck"].Get("group").AsString() == "data");
  CHECK(files["data/a.pck"].Get("critical").AsBool());
  CHECK_FALSE(files["data/opt/c.pck"].Get("required").AsBool());
  CHECK_FALSE(files["data/opt/c.pck"].Has("critical"));
  CHECK_FALSE(files["readme.txt"].Has("group"));
  REQUIRE(built.notes.size() == 1);
  CHECK(built.notes[0].Equals(J("{\"code\": \"exporter.pattern_unmatched\", \"count\": 1, \"pattern\": \"nothing/*\"}")));
  Env::Remove(root);
}

TEST_CASE("a reference must exist in the build folder and a missing one refuses everything") {
  const std::string root = Env::Scratch("refs");
  Put(root, "level0", "l\n");
  Put(root, "other", "o\n");
  Put(root, "tex/hero.png", "h\n");
  const BuildResult result = Builder::Write(
      Cfg(root, "\"references\": [{\"match\": \"level0\", \"paths\": [\"tex/hero.png\", \"tex/gone.png\", \"tex/Hero.png\"]}, {\"match\": \"other\", \"paths\": [\"audio/gone.ogg\"]}]"));
  CHECK_FALSE(result.ok);
  OneProblem(result, "{\"code\": \"exporter.reference_missing\", \"file\": \"level0\", \"target\": \"tex/gone.png\", \"count\": 3}");
  CHECK(Listing(root) == std::vector<std::string>{"level0", "other", "tex"});
  CHECK(result.path.empty());
  Env::Remove(root);
}

TEST_CASE("a reference is checked against the folder, not against the list written") {
  const std::string root = Env::Scratch("refs-folder");
  Put(root, "main.pck", "p\n");
  Put(root, "Logs/trace.log", "t\n");
  Put(root, "extra/notlisted.dat", "n\n");
  const BuildResult result = Builder::Build(Cfg(
      root, "\"ignore\": [\"Logs\"], \"list\": [\"main.pck\"], \"references\": [{\"match\": \"main.pck\", \"paths\": [\"Logs/trace.log\", \"extra/notlisted.dat\", \"shipcheck.manifest.json\"]}]"));
  CHECK(result.problems.empty());
  REQUIRE(result.model.Get("files").Size() == 1);
  CHECK(result.model.Get("files").At(0).Get("references").Equals(J("[\"Logs/trace.log\", \"extra/notlisted.dat\", \"shipcheck.manifest.json\"]")));
  CHECK(result.summary.Get("unlisted").AsInt() == 1);
  Env::Remove(root);
}

TEST_CASE("over the file limit with nothing named is refused and a named subset is listed") {
  const std::string root = Env::Scratch("limit");
  for (int i = 0; i < 5; i++) Put(root, "data/f" + std::to_string(i) + ".bin", std::to_string(i));
  Put(root, "Game.exe", "x");
  OneProblem(Builder::Write(Cfg(root, "\"max_files\": 4")), "{\"code\": \"exporter.limit_files\", \"limit\": 4}");
  CHECK(Listing(root) == std::vector<std::string>{"Game.exe", "data"});
  const BuildResult subset = Builder::Write(Cfg(root, "\"max_files\": 4, \"list\": [\"Game.exe\", \"data/f1.bin\", \"data/f3.*\", \"no/such\"]"));
  CHECK(subset.problems.empty());
  CHECK(PathsOf(subset) == std::vector<std::string>{"Game.exe", "data/f1.bin", "data/f3.bin"});
  CHECK(subset.summary.Equals(J("{\"walked\": 6, \"listed\": 3, \"ignored\": 0, \"unlisted\": 3, \"bytes\": 3}")));
  REQUIRE(subset.notes.size() == 1);
  CHECK(subset.notes[0].Equals(J("{\"code\": \"exporter.pattern_unmatched\", \"count\": 1, \"pattern\": \"no/such\"}")));
  OneProblem(Builder::Build(Cfg(root, "\"max_files\": 4, \"list\": [\"data\"]")), "{\"code\": \"exporter.limit_files\", \"limit\": 4}");
  OneProblem(Builder::Build(Cfg(root, "\"list\": [\"Game.exe\"], \"unexpected_report\": true")), "{\"code\": \"exporter.config_invalid\", \"key\": \"unexpected_report\"}");
  OneProblem(Builder::Build(Cfg(root, "\"max_files\": 100001")), "{\"code\": \"exporter.config_invalid\", \"key\": \"max_files\"}");
  Env::Remove(root);
}

TEST_CASE("more references than the format allows stop before the memory is spent") {
  const std::string root = Env::Scratch("many-refs");
  for (int i = 0; i < 501; i++) {
    const std::string name = "f" + std::string(i < 10 ? "00" : i < 100 ? "0" : "") + std::to_string(i);
    Put(root, name, "");
  }
  std::string targets;
  for (int i = 0; i < 1000; i++) targets += std::string(i == 0 ? "" : ", ") + "\"t" + std::to_string(i) + "\"";
  const BuildResult result = Builder::Build(Cfg(root, "\"references\": [{\"match\": \"f*\", \"paths\": [" + targets + "]}]"));
  OneProblem(result, "{\"code\": \"exporter.model_invalid\", \"problem\": \"too_many_items\", \"pointer\": \"/files/500/references\"}");
  Env::Remove(root);
}

TEST_CASE("labels are cleaned and cut and an empty or invalid one is left out") {
  const std::string root = Env::Scratch("labels");
  Put(root, "a", "a");
  std::string version;
  for (int i = 0; i < 30; i++) version += "1.0";
  const BuildResult built = Builder::Build(
      Cfg(root, "\"build\": {\"name\": \"Star\\tfall\\n" + std::string(130, 'N') + "\", \"version\": \"" + version + "\", \"platform\": \"Windows x64\"}"));
  CHECK(built.problems.empty());
  const Value& build = built.model.Get("build");
  CHECK(Text::Length(build.Get("name").AsString()) == 120);
  CHECK(build.Get("name").AsString().find('\t') == std::string::npos);
  CHECK(Text::Length(build.Get("version").AsString()) == 64);
  CHECK_FALSE(build.Has("platform"));
  REQUIRE(built.notes.size() == 1);
  CHECK(built.notes[0].Equals(J("{\"code\": \"exporter.platform_omitted\", \"count\": 1, \"platform\": \"Windows x64\"}")));
  CHECK_FALSE(Builder::Build(Cfg(root, "\"build\": {\"name\": \"\\t\\n\", \"version\": \"\", \"platform\": \"\"}")).model.Has("build"));
  CHECK(Builder::Build(Cfg(root, "\"build\": {\"platform\": \"linux-x64\"}")).model.Get("build").Equals(J("{\"platform\": \"linux-x64\"}")));
  CHECK_FALSE(Builder::Build(Cfg(root, "\"signature\": \"\"")).model.Has("x-exporter"));
  CHECK(Builder::Build(Cfg(root, "\"signature\": \"mine 1\"")).model.Get("x-exporter").AsString() == "mine 1");
  CHECK(Builder::Build(Cfg(root)).model.Get("x-exporter").AsString() == Exporter::Signature());
  Env::Remove(root);
}

// ---- refusals --------------------------------------------------------------------------------------------------------

TEST_CASE("a file that cannot be read refuses and says which") {
  const std::string root = Env::Scratch("unreadable");
  Put(root, "a.bin", "a");
  Put(root, "b.bin", "b");
  Put(root, "locked/c.bin", "c");
  fs::permissions(root + "/b.bin", fs::perms::none, fs::perm_options::replace);
  OneProblem(Builder::Write(Cfg(root)), "{\"code\": \"exporter.file_unreadable\", \"path\": \"b.bin\"}");
  CHECK(Listing(root) == std::vector<std::string>{"a.bin", "b.bin", "locked"});
  fs::permissions(root + "/b.bin", fs::perms::owner_read | fs::perms::owner_write, fs::perm_options::replace);
  fs::permissions(root + "/locked", fs::perms::none, fs::perm_options::replace);
  OneProblem(Builder::Build(Cfg(root)), "{\"code\": \"exporter.file_unreadable\", \"path\": \"locked\"}");
  fs::permissions(root + "/locked", fs::perms::owner_all, fs::perm_options::replace);
  Env::Remove(root);
}

#ifdef __linux__
TEST_CASE("a FIFO in the build is refused by name, never opened") {
  const std::string root = Env::Scratch("fifo");
  Put(root, "a.bin", "a");
  REQUIRE(mkfifo((root + "/pipe").c_str(), 0600) == 0);
  OneProblem(Builder::Build(Cfg(root)), "{\"code\": \"exporter.file_unreadable\", \"path\": \"pipe\"}");
  Env::Remove(root);
}
#endif

#ifdef __linux__
TEST_CASE("a name that is not UTF-8 never reaches a problem or a note as it is") {
  const std::string root = Env::Scratch("not-utf8-file");
  Put(root, "fine.bin", "f");
  Env::Write(root + "/\xff.bin", "");
  OneProblem(Builder::Build(Cfg(root)), "{\"code\": \"exporter.path_invalid\", \"path\": \"\xEF\xBF\xBD.bin\"}");
  Env::Remove(root);
  const std::string links = Env::Scratch("not-utf8-link");
  Put(links, "fine.bin", "f");
  std::error_code ec;
  fs::create_symlink(links + "/fine.bin", links + "/\xc3(.bin", ec);
  REQUIRE_FALSE(ec);
  const BuildResult built = Builder::Build(Cfg(links));
  CHECK(built.problems.empty());
  REQUIRE(built.notes.size() == 1);
  CHECK(built.notes[0].Get("path").AsString() == "\xEF\xBF\xBD(.bin");
  CHECK(Exporter::Encode("manifest", built.model).ok);
  Env::Remove(links);
  const std::string pipes = Env::Scratch("not-utf8-fifo");
  REQUIRE(mkfifo((pipes + "/\xfe\xff").c_str(), 0600) == 0);
  OneProblem(Builder::Build(Cfg(pipes)), "{\"code\": \"exporter.file_unreadable\", \"path\": \"\xEF\xBF\xBD\xEF\xBF\xBD\"}");
  Env::Remove(pipes);
}
#endif

TEST_CASE("a path that cannot be listed is refused, never rewritten") {
  const std::string root = Env::Scratch("paths");
  Put(root, "fine.bin", "f");
  Env::Write(root + "/bad\nname", "");
  OneProblem(Builder::Build(Cfg(root)), "{\"code\": \"exporter.path_invalid\", \"path\": \"bad\\nname\"}");
  OneProblem(Builder::Build(Cfg(root, "\"ignore\": [\"bad\\nname\"]")), "{\"code\": \"exporter.config_invalid\", \"key\": \"ignore\"}");
  const std::string deep = Env::Scratch("deep");
  std::string folder = deep;
  for (int i = 0; i < 6; i++) folder += "/" + std::string(200, 'd');
  fs::create_directories(folder);
  Put(folder, "f", "f");
  CHECK(Builder::Build(Cfg(deep)).problems[0].Get("code").AsString() == "exporter.path_invalid");
  CHECK(Builder::Build(Cfg(deep, "\"ignore\": [\"" + std::string(200, 'd') + "\"]")).problems.empty());
  Env::Remove(root);
  Env::Remove(deep);
}

TEST_CASE("a build folder that is missing or a config that is wrong is refused") {
  const std::string root = Env::Scratch("config");
  Put(root, "a", "a");
  const std::string missing = (fs::temp_directory_path() / "no-such-folder-shipcheck").generic_string();
  OneProblem(Builder::Build(Cfg(missing)), "{\"code\": \"exporter.build_folder_missing\", \"folder\": \"" + missing + "\"}");
  std::string many;
  for (int i = 0; i < 1001; i++) many += std::string(i == 0 ? "" : ", ") + "\"a\"";
  const std::vector<std::pair<std::string, std::string>> wrong = {
      {"root", "{\"root\": 5}"}, {"root", "{\"root\": \"relative/folder\"}"}, {"root", "{}"},
      {"unknown", "\"unknown\": 1"},
      {"build", "\"build\": {\"name\": 5}"}, {"build", "\"build\": {\"colour\": \"x\"}"}, {"build", "\"build\": \"x\""},
      {"rules", "\"rules\": \"x\""}, {"rules", "\"rules\": [5]"}, {"rules", "\"rules\": [{\"group\": \"x\"}]"}, {"rules", "\"rules\": [{\"match\": \"../x\"}]"},
      {"rules", "\"rules\": [{\"match\": \"a\", \"group\": \"Upper\"}]"}, {"rules", "\"rules\": [{\"match\": \"a\", \"group\": 5}]"},
      {"rules", "\"rules\": [{\"match\": \"a\", \"critical\": 1}]"}, {"rules", "\"rules\": [{\"match\": \"a\", \"required\": \"no\"}]"},
      {"rules", "\"rules\": [{\"match\": \"a\", \"other\": 1}]"}, {"rules", "\"rules\": [{\"match\": \"a\\\\b\"}]"},
      {"list", "\"list\": [\"a\", \"/abs\"]"}, {"list", "\"list\": [5]"}, {"list", "\"list\": [\"a//b\"]"}, {"list", "\"list\": [" + many + "]"},
      {"ignore", "\"ignore\": [\"a/\"]"}, {"ignore", "\"ignore\": [\"\"]"}, {"ignore", "\"ignore\": [3]"},
      {"references", "\"references\": [{\"match\": \"a\"}]"}, {"references", "\"references\": [{\"match\": \"a\", \"paths\": []}]"},
      {"references", "\"references\": [{\"match\": \"a\", \"paths\": [\"../x\"]}]"}, {"references", "\"references\": [{\"match\": \"a\", \"paths\": [1]}]"},
      {"references", "\"references\": [{\"match\": \"a\", \"paths\": \"x\"}]"}, {"references", "\"references\": [\"a\"]"},
      {"unexpected_report", "\"unexpected_report\": 1"},
      {"signature", "\"signature\": 3"}, {"signature", "\"signature\": \"a\\nb\""},
      {"max_files", "\"max_files\": 0"}, {"max_files", "\"max_files\": \"5\""}, {"chunk", "\"chunk\": 0"}};
  for (const auto& pair : wrong) {
    const Value config = pair.second.rfind("{", 0) == 0 ? J(pair.second) : Cfg(root, pair.second);
    OneProblem(Builder::Build(config), "{\"code\": \"exporter.config_invalid\", \"key\": \"" + pair.first + "\"}");
  }
  const BuildResult full = Builder::Build(Cfg(root,
                                              "\"rules\": [{\"match\": \"a\"}], \"list\": [\"a/**\"], \"ignore\": [\"x\"], \"references\": [{\"match\": \"a\", \"paths\": [\"a\"]}], "
                                              "\"build\": {\"name\": \"n\"}, \"unexpected_report\": false, \"signature\": \"s 1\", \"max_files\": 10, \"chunk\": 5"));
  CHECK(full.problems.empty());
  Env::Remove(root);
}

TEST_CASE("the manifest is never overwritten and a failed write leaves nothing") {
  const std::string root = Env::Scratch("write");
  Put(root, "a", "a\n");
  const BuildResult first = Builder::Write(Cfg(root));
  REQUIRE(first.ok);
  const std::string before = Env::Read(first.path);
  Put(root, "b", "b\n");
  const BuildResult second = Builder::Write(Cfg(root));
  CHECK_FALSE(second.ok);
  OneProblem(second, "{\"code\": \"exporter.file_exists\", \"name\": \"shipcheck.manifest.json\"}");
  CHECK(Env::Read(first.path) == before);
  CHECK(Listing(root) == std::vector<std::string>{"a", "b", "shipcheck.manifest.json"});
  CHECK(Model::FromJson(before).value.Get("files").Size() == 1);
  Env::Remove(root);
}

TEST_CASE("an empty build folder is a valid empty manifest") {
  const std::string root = Env::Scratch("empty");
  const BuildResult result = Builder::Write(Cfg(root, "\"signature\": \"\""));
  CHECK(result.problems.empty());
  CHECK(Model::FromJson(Env::Read(result.path)).value.Equals(J("{\"format\": \"shipcheck.manifest\", \"formatVersion\": 1, \"files\": []}")));
  Env::Remove(root);
}

// ---- links (the 4.8 tree skips every link; so does this one, with symlink_status, and never follows one) ----------------

TEST_CASE("links are not followed and not listed: to an outside folder, to an outside file, inside, and in a loop") {
  const std::string root = Env::Scratch("links");
  const std::string outside = Env::Scratch("outside");
  Put(outside, "secret/inside.txt", "must never be read\n");
  Put(outside, "file.txt", "outside file\n");
  Put(root, "real/file.bin", "r");
  std::error_code ec;
  fs::create_directory_symlink(outside + "/secret", root + "/link-to-outside-folder", ec);
  REQUIRE_FALSE(ec);
  fs::create_symlink(outside + "/file.txt", root + "/link-to-outside-file", ec);
  REQUIRE_FALSE(ec);
  fs::create_symlink(root + "/real/file.bin", root + "/link-to-inside-file", ec);
  REQUIRE_FALSE(ec);
  fs::create_directory_symlink(root + "/real", root + "/link-to-inside-folder", ec);
  REQUIRE_FALSE(ec);
  fs::create_directory_symlink(root, root + "/real/loop", ec);
  REQUIRE_FALSE(ec);
  fs::create_symlink(root + "/does-not-exist", root + "/dangling", ec);
  REQUIRE_FALSE(ec);
  const BuildResult built = Builder::Build(Cfg(root));
  CHECK(built.problems.empty());
  CHECK(PathsOf(built) == std::vector<std::string>{"real/file.bin"});
  REQUIRE(built.notes.size() == 1);
  CHECK(built.notes[0].Get("code").AsString() == "exporter.link_skipped");
  CHECK(built.notes[0].Get("count").AsInt() == 6);
  CHECK(built.notes[0].Get("path").AsString() == "dangling");  // the first by code point, not by what the disk lists first
  // A reference to a file behind a link is not found: the link was not followed.
  const BuildResult behind = Builder::Build(Cfg(root, "\"references\": [{\"match\": \"real\", \"paths\": [\"link-to-inside-file\"]}]"));
  OneProblem(behind, "{\"code\": \"exporter.reference_missing\", \"file\": \"real/file.bin\", \"target\": \"link-to-inside-file\", \"count\": 1}");
  // The build root itself may be a link the developer chose: its entries are still walked.
  const std::string viaLink = Env::Scratch("via");
  fs::create_directory_symlink(root, viaLink + "/build", ec);
  REQUIRE_FALSE(ec);
  CHECK(PathsOf(Builder::Build(Cfg(viaLink + "/build"))) == std::vector<std::string>{"real/file.bin"});
  Env::Remove(root);
  Env::Remove(outside);
  Env::Remove(viaLink);
}

// ---- patterns, platform, notes ---------------------------------------------------------------------------------------

TEST_CASE("a pattern is a relative path with wildcards in its segments") {
  for (const std::string& good : std::vector<std::string>{"a", "a/b", "a/*", "**/*.pck", "a?/b*", "Data/", "\xC3\xA9/\xC3\xBC", "a b/c", "**", std::string(1024, 'x')}) CHECK_MESSAGE(Pattern::Valid(Value::String(good)), good);
  for (const std::string& bad : std::vector<std::string>{"", "/", "/a", "a//b", "./a", "a/../b", "..", "a\\b", "a\nb", std::string(1025, 'x')}) CHECK_MESSAGE(!Pattern::Valid(Value::String(bad)), bad);
  CHECK_FALSE(Pattern::Valid(Value::Int(5)));
  CHECK_FALSE(Pattern::Valid(Value()));
  CHECK_FALSE(Pattern::Valid(Value::Array()));
}

TEST_CASE("an exact path or a folder covers what is below it") {
  CHECK(Pattern::Covers("a", "a"));
  CHECK(Pattern::Covers("a", "a/b/c"));
  CHECK_FALSE(Pattern::Covers("a", "ab"));
  CHECK_FALSE(Pattern::Covers("a/b", "a"));
  CHECK_FALSE(Pattern::Covers("A", "a"));
}

TEST_CASE("wildcards work inside one segment and double star crosses segments") {
  struct Case {
    const char* pattern;
    const char* path;
    bool expected;
  };
  const Case cases[] = {{"Data/audio", "Data/audio/theme.ogg", true},
                        {"Data/audio/", "Data/audio/theme.ogg", true},
                        {"Data/audio/theme.ogg", "Data/audio/theme.ogg", true},
                        {"Data/audio", "Data/audios/x", false},
                        {"data", "Data/x", false},
                        {"*.exe", "Game.exe", true},
                        {"*.exe", "bin/Game.exe", false},
                        {"**/*.exe", "bin/Game.exe", true},
                        {"**/*.exe", "Game.exe", true},
                        {"**/*.exe", "a/b/c/Game.exe", true},
                        {"Data/*/theme.ogg", "Data/audio/theme.ogg", true},
                        {"Data/*/theme.ogg", "Data/theme.ogg", false},
                        {"Data/**", "Data/a/b", true},
                        {"Data/a*", "Data/audio/theme.ogg", true},
                        {"**", "x/y", true},
                        {"sfx_?.ogg", "sfx_1.ogg", true},
                        {"sfx_?.ogg", "sfx_10.ogg", false},
                        {"a*", "b/a", false},
                        {"\xC3\xA9*", "\xC3\xA9p/x", true}};
  for (const Case& item : cases) CHECK_MESSAGE(Pattern::Matches(item.pattern, item.path) == item.expected, item.pattern << " on " << item.path);
}

TEST_CASE("glob of one segment") {
  const std::pair<const char*, const char*> yes[] = {{"*", ""}, {"*", "abc"}, {"a*c", "abc"}, {"a*c", "ac"}, {"a*b*c", "aXbYbZc"}, {"*.pck", "x.pck"},
                                                     {"??", "ab"}, {"a**", "abc"}, {"*a", "bbba"}, {"", ""}, {"?", "\xF0\x9F\x98\x80"}};
  const std::pair<const char*, const char*> no[] = {{"a*c", "ab"}, {"??", "a"}, {"??", "abc"}, {"*.pck", "x.pckx"}, {"a", "A"}, {"", "a"}, {"*a", "ab"}};
  for (const auto& pair : yes) CHECK_MESSAGE(Pattern::Glob(pair.first, pair.second), pair.first << " matches " << pair.second);
  for (const auto& pair : no) CHECK_MESSAGE(!Pattern::Glob(pair.first, pair.second), pair.first << " does not match " << pair.second);
}

TEST_CASE("a trailing zero-width space is a character, not a slash, and the comparison is ordinal") {
  const std::string zws = "\xE2\x80\x8B";
  CHECK(Pattern::Matches("a/" + zws, "a/" + zws));
  CHECK(Pattern::Matches("a/" + zws + "/", "a/" + zws + "/x"));
  CHECK_FALSE(Pattern::Matches("a/" + zws, "a/x"));
  CHECK(Pattern::Covers("a/" + zws, "a/" + zws + "/y"));
  CHECK(Pattern::Valid(Value::String("a/" + zws)));
}

TEST_CASE("the work of a hostile pattern stays bounded") {
  const auto start = std::chrono::steady_clock::now();
  CHECK_FALSE(Pattern::Glob("*a*a*a*a*a*a*a*a*a*a*c", std::string(1000, 'a') + "b"));
  CHECK_FALSE(Pattern::Matches("**/**/**/**/**/x", "a/b/c/d/e/f/g/h/i/j/k/l/m/n/o/p"));
  CHECK(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count() < 2000);
}

TEST_CASE("the platform comes from the export features") {
  CHECK(Platform::FromFeatures({"pc", "windows", "x86_64", "template_release"}) == "windows-x64");
  CHECK(Platform::FromFeatures({"pc", "linux", "linuxbsd", "x86_64"}) == "linux-x64");
  CHECK(Platform::FromFeatures({"linux", "arm64"}) == "linux-arm64");
  CHECK(Platform::FromFeatures({"macos", "arm64"}) == "macos-arm64");
  CHECK(Platform::FromFeatures({"windows", "x86_32"}) == "windows-x86");
  CHECK(Platform::FromFeatures({"linux", "arm32"}) == "linux-arm32");
  CHECK(Platform::FromFeatures({"web"}).empty());
  CHECK(Platform::FromFeatures({"windows"}).empty());
  CHECK(Platform::FromFeatures({}).empty());
}

TEST_CASE("notes keep the first value and count the rest") {
  Notes notes;
  CHECK(notes.All().empty());
  notes.Note("exporter.link_skipped", "path", "a");
  notes.Note("exporter.link_skipped", "path", "b");
  notes.Note("exporter.platform_omitted");
  REQUIRE(notes.All().size() == 2);
  CHECK(notes.All()[0].Equals(J("{\"code\": \"exporter.link_skipped\", \"count\": 2, \"path\": \"a\"}")));
  CHECK(notes.All()[1].Equals(J("{\"code\": \"exporter.platform_omitted\", \"count\": 1}")));
}

TEST_CASE("names compare by code point: a fullwidth tilde sorts before an emoji, as in UTF-8 bytes") {
  CHECK(std::string("\xEF\xBD\x9E") < std::string("\xF0\x9F\x98\x80"));
  CHECK(std::string("a") < std::string("ab"));
}
