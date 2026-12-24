// The file sink (docs/exporters.md 4.1, 4.3): temp file and rename, never overwrite, no partial file left.

#include <filesystem>
#include <string>

#include "Core/Formats/Manifest.h"
#include "Core/Sink.h"
#include "doctest/doctest.h"
#include "support.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;

namespace {

std::string Code(const Result& result) { return result.problems.at(0).Get("code").AsString(); }

std::size_t CountEntries(const std::string& folder) {
  std::size_t count = 0;
  for (const auto& entry : std::filesystem::directory_iterator(folder)) {
    (void)entry;
    count++;
  }
  return count;
}

}  // namespace

TEST_CASE("a series takes the first free counter and never overwrites") {
  const std::string folder = Env::Scratch("sink");
  const Result first = Sink::WriteSeries(folder, "run", ".perf-capture.json", "one");
  CHECK(first.ok);
  CHECK(first.path == folder + "/run-001.perf-capture.json");
  Env::Write(folder + "/run-002.perf-capture.json", "keep");
  const Result third = Sink::WriteSeries(folder, "run", ".perf-capture.json", "three");
  CHECK(third.path == folder + "/run-003.perf-capture.json");
  CHECK(Env::Read(folder + "/run-002.perf-capture.json") == "keep");
  CHECK(Env::Read(first.path) == "one");
  CHECK_FALSE(Env::Exists(first.path + ".partial"));
  CHECK(CountEntries(folder) == 3);
  Env::Remove(folder);
}

TEST_CASE("a stale partial file blocks its name and a folder with the name too") {
  const std::string folder = Env::Scratch("sink");
  Env::Write(folder + "/run-001.ui-contrast.json.partial", "stale");
  std::filesystem::create_directory(folder + "/run-002.ui-contrast.json");
  const Result result = Sink::WriteSeries(folder, "run", ".ui-contrast.json", "x");
  CHECK(result.path == folder + "/run-003.ui-contrast.json");
  CHECK(Env::Read(folder + "/run-001.ui-contrast.json.partial") == "stale");
  Env::Write(folder + "/" + Manifest::Name + ".partial", "stale");
  CHECK(Code(Sink::WriteFixed(folder, Manifest::Name, "m")) == "exporter.file_exists");
  Env::Remove(folder);
}

TEST_CASE("the fixed name is written once") {
  const std::string folder = Env::Scratch("sink");
  const Result written = Sink::WriteFixed(folder, "shipcheck.manifest.json", "m");
  CHECK(written.ok);
  CHECK(Env::Read(written.path) == "m");
  const Result again = Sink::WriteFixed(folder, "shipcheck.manifest.json", "n");
  CHECK_FALSE(again.ok);
  CHECK(again.problems[0].Get("name").AsString() == "shipcheck.manifest.json");
  CHECK(Env::Read(written.path) == "m");
  Env::Remove(folder);
}

TEST_CASE("the names the sink refuses") {
  const std::string folder = Env::Scratch("sink");
  CHECK(Code(Sink::WriteSeries(folder, "bad name", ".perf-capture.json", "x")) == "exporter.name_invalid");
  CHECK(Code(Sink::WriteSeries(folder, "", ".perf-capture.json", "x")) == "exporter.name_invalid");
  CHECK(Code(Sink::WriteSeries(folder, std::string(65, 'a'), ".perf-capture.json", "x")) == "exporter.name_invalid");
  CHECK(Code(Sink::WriteSeries(folder, "run", ".exe", "x")) == "exporter.name_invalid");
  CHECK(Code(Sink::WriteSeries(folder, "run", ".json", "x")) == "exporter.name_invalid");
  CHECK(Code(Sink::WriteSeries(folder, "../run", ".perf-capture.json", "x")) == "exporter.name_invalid");
  CHECK(Code(Sink::WriteSeries(folder, "run", ".perf-capture.json\n", "x")) == "exporter.name_invalid");
  CHECK(CountEntries(folder) == 0);
  Env::Remove(folder);
}

TEST_CASE("a missing or relative folder and a file over eight mib are refused before any write") {
  CHECK(Code(Sink::WriteSeries("/nowhere/at/all", "run", ".perf-capture.json", "x")) == "exporter.destination_missing");
  CHECK(Code(Sink::WriteSeries("relative", "run", ".perf-capture.json", "x")) == "exporter.destination_missing");
  CHECK(Code(Sink::WriteFixed("/nowhere/at/all", "a.json", "x")) == "exporter.destination_missing");
  const std::string folder = Env::Scratch("sink");
  Env::Write(folder + "/a-file", "x");
  CHECK(Code(Sink::WriteFixed(folder + "/a-file", "a.json", "x")) == "exporter.destination_missing");
  const std::size_t limit = static_cast<std::size_t>(Sink::MaxBytes);
  const Result big = Sink::WriteSeries(folder, "run", ".perf-capture.json", std::string(limit + 1, 'z'));
  CHECK(Code(big) == "exporter.file_too_large");
  CHECK(big.problems[0].Get("size").AsInt() == Sink::MaxBytes + 1);
  CHECK(big.problems[0].Get("limit").AsInt() == Sink::MaxBytes);
  CHECK(CountEntries(folder) == 1);
  CHECK(Sink::WriteSeries(folder, "run", ".perf-capture.json", std::string(limit, 'z')).ok);
  Env::Remove(folder);
}

TEST_CASE("the counters run out after 999 names") {
  const std::string folder = Env::Scratch("sink");
  for (int serial = 1; serial <= Sink::MaxSerial; serial++) {
    std::string digits = std::to_string(serial);
    digits.insert(0, 3 - digits.size(), '0');
    Env::Write(folder + "/s-" + digits + ".audio-cues.json", "");
  }
  const Result result = Sink::WriteSeries(folder, "s", ".audio-cues.json", "x");
  CHECK(Code(result) == "exporter.names_exhausted");
  CHECK(result.problems[0].Get("first").AsString() == "s-001.audio-cues.json");
  CHECK(result.problems[0].Get("last").AsString() == "s-999.audio-cues.json");
  Env::Remove(folder);
}

TEST_CASE("a failed write leaves no partial file") {
  const std::string folder = Env::Scratch("sink");
  const Result noFolder = Sink::Commit(folder + "/missing", "a.json", "x");
  CHECK(Code(noFolder) == "exporter.write_failed");
  CHECK(noFolder.problems[0].Get("step").AsString() == "open");

  std::filesystem::create_directory(folder + "/taken.d");
  Env::Write(folder + "/taken.d/inside", "x");
  const Result renamed = Sink::Commit(folder, "taken.d", "new");  // a folder with content cannot be replaced
  CHECK(renamed.problems[0].Get("step").AsString() == "rename");
  CHECK(renamed.problems[0].Get("error").AsInt() != 0);
  CHECK_FALSE(Env::Exists(folder + "/taken.d.partial"));
  CHECK(Env::Read(folder + "/taken.d/inside") == "x");

  Env::Write(folder + "/busy.json.partial", "someone else's");
  const Result busy = Sink::Commit(folder, "busy.json", "x");
  CHECK(busy.problems[0].Get("step").AsString() == "open");
  CHECK(Env::Read(folder + "/busy.json.partial") == "someone else's");
  Env::Remove(folder);
}

TEST_CASE("a folder that cannot be written to fails at the open step") {
  const std::string folder = Env::Scratch("sink");
  std::filesystem::permissions(folder, std::filesystem::perms::owner_read | std::filesystem::perms::owner_exec,
                               std::filesystem::perm_options::replace);
  const Result result = Sink::Commit(folder, "a.json", "x");
  std::filesystem::permissions(folder, std::filesystem::perms::owner_all, std::filesystem::perm_options::replace);
  CHECK(Code(result) == "exporter.write_failed");
  CHECK(result.problems[0].Get("step").AsString() == "open");
  CHECK(CountEntries(folder) == 0);
  Env::Remove(folder);
}

TEST_CASE("inside refuses every way out of the chosen folder") {
  CHECK(Sink::Inside("/data", "out").path == "/data/out");
  CHECK(Sink::Inside("/data/", "a/b/").path == "/data/a/b");
  CHECK(Sink::Inside("/data", "").path == "/data");
  CHECK(Sink::Inside("C:/data", "out").ok);
  for (const std::string bad : {"..", "../x", "a/../b", "/abs", "C:/x", "a\\b", "a//b", "./a", "a/.", "c:d", "\\\\host\\share"}) {
    const Result result = Sink::Inside("/data", bad);
    CHECK_MESSAGE(!result.ok, bad);
    CHECK(Code(result) == "exporter.destination_refused");
    CHECK(result.problems[0].Get("destination").AsString() == bad);
  }
  CHECK_FALSE(Sink::Inside("relative", "out").ok);
  CHECK(Sink::IsAbsolute("D:\\x"));
  CHECK_FALSE(Sink::IsAbsolute("1:/x"));
  CHECK_FALSE(Sink::IsAbsolute("C:"));
  CHECK_FALSE(Sink::IsAbsolute(""));
  CHECK(Sink::Join("/a/", "b") == "/a/b");
  CHECK(Sink::Join("/a", "b") == "/a/b");
}

TEST_CASE("a temporary file that cannot be removed is said as cleanup_failed") {
  // E31: the removal failed silently; a folder with content where the temporary file should be cannot be removed as a file
  const std::string folder = Env::Scratch("sink");
  std::filesystem::create_directory(folder + "/x.json.partial");
  Env::Write(folder + "/x.json.partial/inside", "x");
  const Result result = Sink::Failed("x.json", "rename", 5, folder + "/x.json.partial", true);
  REQUIRE(result.problems.size() == 2);
  CHECK(result.problems[0].Get("code").AsString() == "exporter.write_failed");
  CHECK(result.problems[1].Get("code").AsString() == "exporter.cleanup_failed");
  CHECK(result.problems[1].Get("name").AsString() == "x.json.partial");
  CHECK(result.problems[1].Get("error").AsInt() != 0);
  CHECK(Sink::Failed("x.json", "open", 5, folder + "/none", false).problems.size() == 1);
  Env::Remove(folder);
}
