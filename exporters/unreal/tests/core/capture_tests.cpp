// The four runtime captures of the core (docs/exporters.md 3.4 to 3.7, 4.3; E21): the sample sessions of each section 8.2
// played from the conformance models with a synthetic clock write the shared expected files byte for byte; a row the
// format would refuse is dropped and counted, never edited; a capture rolls over before the caps, stops at the segment cap
// and says so; a start it cannot honour changes nothing.

#include <limits>
#include <string>

#include "Core/Capture/Rollover.h"
#include "Core/Messages.h"
#include "Core/Formats/AudioCues.h"
#include "Core/Formats/InputSequence.h"
#include "Core/Formats/PerformanceBudget.h"
#include "Core/Formats/SessionStability.h"
#include "capture_support.h"
#include "doctest/doctest.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;

namespace {

std::string Sig() { return Exporter::Signature(); }

// The file at `name` in `folder` must be the canonical writer's bytes for `model`.
void AssertFile(const std::string& folder, const std::string& name, const std::string& id, const std::string& modelText) {
  Value model = J(modelText);
  REQUIRE_MESSAGE(Env::Exists(folder + "/" + name), name << " exists");
  CHECK_MESSAGE(Env::Read(folder + "/" + name) == Canonical(id, model), name);
}

}  // namespace

// ---- the sample sessions, byte for byte --------------------------------------------------------------------------

TEST_CASE("the sample sessions of the five captures are the shared expected files byte for byte") {
  struct Sample {
    const char* dir;
    const char* profile;
    const char* suffix;
    Summary (*play)(const std::string&, const std::string&);
  };
  const Sample samples[] = {{"performance-budget", "complete", ".perf-capture.json", PlayPerf},
                            {"performance-budget", "broken", ".perf-capture.json", PlayPerf},
                            {"session-stability", "complete", ".session-stability.json", PlayStability},
                            {"session-stability", "broken", ".session-stability.json", PlayStability},
                            {"input-sequence", "a", ".input-sequence.json", PlayInput},
                            {"input-sequence", "b", ".input-sequence.json", PlayInput},
                            {"input-sequence", "complete", ".input-sequence.json", PlayInput},
                            {"audio-cues", "complete", ".audio-cues.json", PlayAudio},
                            {"audio-cues", "broken", ".audio-cues.json", PlayAudio}};
  for (const Sample& sample : samples) {
    const std::string folder = Env::Scratch("sample");
    const Summary summary = sample.play(folder, sample.profile);
    const std::string label = std::string(sample.dir) + "/" + sample.profile;
    CHECK_MESSAGE(summary.state == Session::Stopped, label);
    CHECK_MESSAGE(summary.notes.empty(), label << " says nothing");
    REQUIRE_MESSAGE(summary.files.size() == 1, label << " one file");
    CHECK_MESSAGE(FileOf(summary, 0) == Env::Read(Env::Conformance() + "/" + sample.dir + "/" + sample.profile + ".expected.json"), label << " bytes");
    CHECK_MESSAGE(FilesWith(folder, "").size() == 1, label << ": no spool or temporary file is left");
    Env::Remove(folder);
  }
}

// ---- performance ------------------------------------------------------------------------------------------------

TEST_CASE("perf writes the canonical bytes of one scene with both metrics, and cleans its labels") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture capture;
  const Value config = Config(folder, "{\"metrics\": [\"drawCalls\", \"memoryBytes\"], \"name\": \"My\\u0001 Game\", \"engine\": \"Unreal 5\", \"hardware\": \"\\u0002\", "
                                      "\"budget\": {\"default\": {\"minFps\": 30}}}");
  REQUIRE(capture.Start(config).empty());
  CHECK(capture.Frame(1000, 16000, 10, 2000));
  CHECK(capture.Frame(17000, 16000, 11, 2100));
  CHECK(capture.Frame(33000, 40000, 12, 2200));
  const Summary summary = capture.Stop();
  CHECK(summary.state == Session::Stopped);
  CHECK(summary.notes.empty());
  CHECK(capture.framesWritten == 3);
  CHECK(summary.files == std::vector<std::string>{folder + "/s-001.perf-capture.json"});
  AssertFile(folder, "s-001.perf-capture.json", "performance_budget",
             "{\"x-exporter\": \"" + Sig() + "\", \"capture\": {\"name\": \"My Game\", \"engine\": \"Unreal 5\"}, \"scenes\": [\"session\"], "
             "\"metrics\": [\"drawCalls\", \"memoryBytes\"], \"budget\": {\"default\": {\"minFps\": 30}}, "
             "\"frames\": [[1000, 16000, 10, 2000], [17000, 16000, 11, 2100], [33000, 40000, 12, 2200]]}");
  CHECK(FilesWith(folder, ".shipcheck-spool").empty());
  Env::Remove(folder);
}

TEST_CASE("perf with one metric keeps only that column, with none keeps two") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"metrics\": [\"memoryBytes\"], \"signature\": \"\"}")).empty());
  CHECK(capture.Frame(1, 2, 999, 5000));
  CHECK(capture.Frame(3, 2, 999, 5001));
  capture.Stop();
  AssertFile(folder, "s-001.perf-capture.json", "performance_budget", "{\"scenes\": [\"session\"], \"metrics\": [\"memoryBytes\"], \"frames\": [[1, 2, 5000], [3, 2, 5001]]}");
  const std::string plain = Env::Scratch("perf");
  PerfCapture bare;
  REQUIRE(bare.Start(Config(plain)).empty());
  CHECK(bare.Frame(1, 2, 0, 0));
  bare.Stop();
  AssertFile(plain, "s-001.perf-capture.json", "performance_budget", "{\"x-exporter\": \"" + Sig() + "\", \"scenes\": [\"session\"], \"frames\": [[1, 2]]}");
  Env::Remove(folder);
  Env::Remove(plain);
}

TEST_CASE("perf drops a row the format would refuse and counts it") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"metrics\": [\"drawCalls\", \"memoryBytes\"]}")).empty());
  CHECK_FALSE(capture.Frame(-1, 10, 1, 1));
  CHECK_FALSE(capture.Frame(Check::MaxSafe + 1, 10, 1, 1));
  CHECK(capture.Frame(1000, 10, 1, 1));
  CHECK_FALSE(capture.Frame(1000, 10, 1, 1));
  CHECK_FALSE(capture.Frame(900, 10, 1, 1));
  CHECK_FALSE(capture.Frame(2000, 0, 1, 1));
  CHECK_FALSE(capture.Frame(2000, PerformanceBudget::MaxFt + 1, 1, 1));
  CHECK_FALSE(capture.Frame(2000, 10, -1, 1));
  CHECK_FALSE(capture.Frame(2000, 10, 100000001, 1));
  CHECK_FALSE(capture.Frame(2000, 10, 1, -1));
  CHECK_FALSE(capture.Frame(2000, 10, 1, 1099511627776LL));
  const Summary summary = capture.Stop();
  CHECK(Count(summary, "exporter.frame_dropped", "time_range") == 2);
  CHECK(Count(summary, "exporter.frame_dropped", "time_order") == 2);
  CHECK(Count(summary, "exporter.frame_dropped", "frame_time") == 2);
  CHECK(Count(summary, "exporter.frame_dropped", "metric_range") == 4);
  CHECK(capture.framesWritten == 1);
  Env::Remove(folder);
}

TEST_CASE("perf scenes write markers and each continuation starts with the scene it is in") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"scenes\": {\"res://menu\": \"menu\", \"res://level\": \"level\"}, \"max_frames\": 2}")).empty());
  CHECK(capture.Scene(500, "res://menu"));
  CHECK(capture.Frame(1000, 10, 0, 0));
  CHECK(capture.Frame(2000, 10, 0, 0));
  CHECK(capture.Scene(2500, "res://level"));
  CHECK(capture.Frame(3000, 10, 0, 0));
  CHECK(capture.Frame(4000, 10, 0, 0));
  CHECK(capture.Frame(5000, 10, 0, 0));
  const Summary summary = capture.Stop();
  CHECK(summary.files.size() == 3);
  const std::string head = "{\"x-exporter\": \"" + Sig() + "\", \"scenes\": [\"menu\", \"level\"], ";
  AssertFile(folder, "s-001.perf-capture.json", "performance_budget", head + "\"markers\": [[500, 0], [2500, 1]], \"frames\": [[1000, 10], [2000, 10]]}");
  AssertFile(folder, "s-002.perf-capture.json", "performance_budget", head + "\"markers\": [[3000, 1]], \"frames\": [[3000, 10], [4000, 10]]}");
  AssertFile(folder, "s-003.perf-capture.json", "performance_budget", head + "\"markers\": [[5000, 1]], \"frames\": [[5000, 10]]}");
  Env::Remove(folder);
}

TEST_CASE("perf counts a scene that is not in the table once, and a marker that goes back") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"scenes\": {\"a\": \"one\", \"b\": \"two\"}}")).empty());
  CHECK_FALSE(capture.Scene(10, "unknown"));
  CHECK_FALSE(capture.Scene(20, "unknown"));
  CHECK(capture.Scene(100, "a"));
  CHECK_FALSE(capture.Scene(50, "b"));
  CHECK_FALSE(capture.Scene(-1, "b"));
  const Summary summary = capture.Stop();
  CHECK(Count(summary, "exporter.scene_unmapped") == 1);
  CHECK(Count(summary, "exporter.marker_dropped", "time_order") == 2);
  CHECK(Count(summary, "exporter.segment_empty") == 1);
  CHECK(summary.files.empty());
  Env::Remove(folder);
}

TEST_CASE("perf stops taking markers at the cap of the format and one scene only needs no marker") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"scenes\": {\"a\": \"one\", \"b\": \"two\"}}")).empty());
  for (int i = 0; i < PerformanceBudget::MaxMarkers; i++) CHECK(capture.Scene(i, i % 2 == 0 ? "a" : "b"));
  CHECK_FALSE(capture.Scene(PerformanceBudget::MaxMarkers, "a"));
  CHECK(Count(capture.Stop(), "exporter.marker_dropped", "limit") == 1);
  const std::string single = Env::Scratch("perf");
  PerfCapture one;
  REQUIRE(one.Start(Config(single, "{\"scenes\": {\"a\": \"only\"}, \"signature\": \"\"}")).empty());
  CHECK(one.Scene(5, "a"));
  CHECK(one.Frame(10, 10, 0, 0));
  one.Stop();
  AssertFile(single, "s-001.perf-capture.json", "performance_budget", "{\"scenes\": [\"only\"], \"frames\": [[10, 10]]}");
  Env::Remove(folder);
  Env::Remove(single);
}

TEST_CASE("perf never writes a file of two scenes that has no marker, and writes frames before the first marker") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"scenes\": {\"a\": \"one\", \"b\": \"two\"}}")).empty());
  CHECK(capture.Frame(1, 10, 0, 0));
  CHECK(capture.Frame(2, 10, 0, 0));
  const Summary summary = capture.Stop();
  CHECK(summary.files.empty());
  CHECK(Count(summary, "exporter.frame_dropped", "no_scene") == 2);
  CHECK(capture.framesWritten == 0);
  CHECK(FilesWith(folder, "").empty());
  const std::string second = Env::Scratch("perf");
  PerfCapture next;
  REQUIRE(next.Start(Config(second, "{\"scenes\": {\"a\": \"one\", \"b\": \"two\"}}")).empty());
  CHECK(next.Frame(1, 10, 0, 0));
  CHECK(next.Scene(5, "b"));
  CHECK(next.Frame(10, 10, 0, 0));
  next.Stop();
  AssertFile(second, "s-001.perf-capture.json", "performance_budget",
             "{\"x-exporter\": \"" + Sig() + "\", \"scenes\": [\"one\", \"two\"], \"markers\": [[5, 1]], \"frames\": [[1, 10], [10, 10]]}");
  Env::Remove(folder);
  Env::Remove(second);
}

TEST_CASE("perf stops writing after the files the backend judges and says so") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"max_frames\": 1, \"max_segments\": 2}")).empty());
  CHECK(capture.Frame(1000, 10, 0, 0));
  CHECK(capture.Frame(2000, 10, 0, 0));
  CHECK_FALSE(capture.Frame(3000, 10, 0, 0));
  CHECK_FALSE(capture.Frame(4000, 10, 0, 0));
  const Summary summary = capture.Stop();
  CHECK(summary.state == Session::Exhausted);
  CHECK(summary.files.size() == 2);
  CHECK(Count(summary, "exporter.segments_exhausted") == 1);
  CHECK(summary.ignored >= 2);
  CHECK(FilesWith(folder, ".shipcheck-spool").empty());
  Env::Remove(folder);
}

TEST_CASE("perf rolls at the byte cap and at the marker cap, and ignores rows when it does not run") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture idle;
  CHECK_FALSE(idle.Frame(1, 1, 0, 0));
  CHECK_FALSE(idle.Scene(1, "a"));
  CHECK(idle.session.ignored == 1);
  CHECK(idle.Stop().state == Session::Idle);
  REQUIRE(idle.Start(Config(folder)).empty());
  CHECK(idle.Frame(1, 1, 0, 0));
  idle.Stop();
  CHECK_FALSE(idle.Frame(2, 1, 0, 0));
  CHECK(idle.Stop().state == Session::Stopped);
  CHECK(FilesWith(folder, ".json").size() == 1);
  // 40 million microseconds a frame and two metrics: rows of about 40 bytes reach 6 MiB before 225000 frames.
  const std::string big = Env::Scratch("perf");
  PerfCapture capture;
  REQUIRE(capture.Start(Config(big, "{\"metrics\": [\"drawCalls\", \"memoryBytes\"], \"max_segments\": 9}")).empty());
  for (std::int64_t i = 1; i <= 200000; i++) capture.Frame(i * 1000000000LL, 50000000, 99999999, 1099511627775LL);
  const Summary summary = capture.Stop();
  CHECK(summary.files.size() >= 2);
  for (const std::string& path : summary.files) CHECK(std::filesystem::file_size(path) <= static_cast<std::uintmax_t>(Rollover::Bytes + 4096));
  Env::Remove(folder);
  Env::Remove(big);
}

TEST_CASE("perf refuses a start it cannot honour and stays idle") {
  const std::string folder = Env::Scratch("perf");
  PerfCapture capture;
  CHECK(Code(capture.Start(Value::Object())) == "exporter.capture_not_requested");
  CHECK(Code(capture.Start(Config(folder, "{\"debug_build\": false}"))) == "exporter.capture_release_blocked");
  for (const char* bad : {"{\"max_frames\": 0}", "{\"max_frames\": 225001}", "{\"max_frames\": \"9\"}"}) {
    CHECK(capture.Start(Config(folder, bad))[0].Get("key").AsString() == "max_frames");
  }
  CHECK(capture.Start(Config(folder, "{\"metrics\": \"drawCalls\"}"))[0].Get("key").AsString() == "metrics");
  CHECK(capture.Start(Config(folder, "{\"scenes\": []}"))[0].Get("key").AsString() == "scenes");
  CHECK(capture.Start(Config(folder, "{\"budget\": []}"))[0].Get("key").AsString() == "budget");
  CHECK(Code(capture.Start(Config(folder, "{\"scenes\": {\"a\": \"Bad Scene\"}}"))) == "exporter.scene_id_invalid");
  CHECK(Code(capture.Start(Config(folder, "{\"scenes\": {\"a\": 5}}"))) == "exporter.scene_id_invalid");
  CHECK(Code(capture.Start(Config(folder, "{\"metrics\": [\"fps\"]}"))) == "exporter.model_invalid");
  CHECK(Code(capture.Start(Config(folder, "{\"budget\": {\"default\": {\"minFps\": 0}}}"))) == "exporter.model_invalid");
  CHECK(Code(capture.Start(Config(folder, "{\"folder\": \"relative\"}"))) == "exporter.destination_missing");
  CHECK(Code(capture.Start(Config(folder, "", "bad stem"))) == "exporter.name_invalid");
  CHECK(capture.Start(Config(folder, "{\"max_segments\": 0}"))[0].Get("key").AsString() == "max_segments");
  CHECK(capture.Start(Config(folder, "{\"signature\": 5}"))[0].Get("key").AsString() == "signature");
  CHECK(capture.Start(Config(folder, "{\"signature\": \"a\\u0001\"}"))[0].Get("key").AsString() == "signature");
  CHECK(capture.session.state == Session::Idle);
  CHECK(capture.Start(Config(folder)).empty());
  CHECK(Code(capture.Start(Config(folder))) == "exporter.capture_already_running");
  CHECK(capture.session.state == Session::Running);
  capture.Stop();
  CHECK(FilesWith(folder, ".json").empty());
  Env::Remove(folder);
}

TEST_CASE("every capture fails cleanly when its spool file cannot be created") {
  const std::string folder = Env::Scratch("spoolfail");
  std::filesystem::create_directories(folder + "/s.perf.shipcheck-spool");
  std::filesystem::create_directories(folder + "/s.stab_mem.shipcheck-spool");
  std::filesystem::create_directories(folder + "/s.input_ev.shipcheck-spool");
  std::filesystem::create_directories(folder + "/s.audio_ev.shipcheck-spool");
  PerfCapture perf;
  const std::vector<Value> perfProblems = perf.Start(Config(folder));
  CHECK(Code(perfProblems) == "exporter.spool_failed");
  CHECK(perfProblems[0].Get("step").AsString() == "open");
  CHECK(perf.session.state == Session::Idle);
  StabilityCapture stability;
  CHECK(Code(stability.Start(Config(folder, "{\"resources\": [{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"bytes\"}]}"))) == "exporter.spool_failed");
  InputCapture input;
  CHECK(Code(input.Start(Config(folder, "{\"devices\": [{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": [{\"name\": \"a\", \"type\": \"button\"}]}]}"))) == "exporter.spool_failed");
  AudioCapture audio;
  CHECK(Code(audio.Start(Config(folder, "{\"cues\": [{\"id\": \"c\", \"role\": \"gameplay\", \"alternatives\": []}]}"))) == "exporter.spool_failed");
  Env::Remove(folder);
}

// ---- stability --------------------------------------------------------------------------------------------------

namespace {

const char* const kMemory = "{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"bytes\"}";

std::string Resources(const std::string& list) { return "{\"resources\": [" + list + "]"; }

}  // namespace

TEST_CASE("stability writes the canonical bytes and the timer never catches up") {
  const std::string folder = Env::Scratch("stab");
  StabilityCapture capture;
  REQUIRE(capture.Start(Config(folder, Resources(std::string(kMemory) + ", {\"id\": \"objs\", \"kind\": \"objects\", \"unit\": \"count\", \"maxGrowthPerMinute\": 10}") +
                                           ", \"name\": \"G\", \"warmup_ms\": 5000}")).empty());
  CHECK(capture.TickDue(0));
  CHECK_FALSE(capture.TickDue(999));
  CHECK(capture.TickDue(1000));
  CHECK(capture.TickDue(60000));
  CHECK_FALSE(capture.TickDue(60500));
  CHECK(capture.Sample(0, 0, 100));
  CHECK(capture.Sample(1, 0, 7));
  CHECK(capture.Sample(0, 1000, 110));
  const Summary summary = capture.Stop();
  CHECK(summary.state == Session::Stopped);
  CHECK(capture.samplesWritten == 3);
  AssertFile(folder, "s-001.session-stability.json", "session_stability",
             "{\"x-exporter\": \"" + Sig() + "\", \"session\": {\"name\": \"G\", \"warmupMs\": 5000}, \"resources\": ["
             "{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"bytes\", \"samples\": [[0, 100], [1000, 110]]}, "
             "{\"id\": \"objs\", \"kind\": \"objects\", \"unit\": \"count\", \"maxGrowthPerMinute\": 10, \"samples\": [[0, 7]]}]}");
  CHECK_FALSE(capture.TickDue(100000));
  Env::Remove(folder);
}

TEST_CASE("stability timer near the largest time does not overflow and stays due only from that time on (regression)") {
  const std::string folder = Env::Scratch("stab");
  StabilityCapture capture;
  REQUIRE(capture.Start(Config(folder, Resources(kMemory) + "}")).empty());
  const std::int64_t top = std::numeric_limits<std::int64_t>::max();
  CHECK(capture.TickDue(top - 10));  // top - 10 + 1000 would overflow; the next due time saturates at top
  CHECK_FALSE(capture.TickDue(top - 1));
  CHECK(capture.TickDue(top));
  capture.Stop();
  Env::Remove(folder);
}

TEST_CASE("stability with no label and no warm-up has no session member, and an idle capture ignores samples") {
  const std::string folder = Env::Scratch("stab");
  StabilityCapture capture;
  CHECK_FALSE(capture.Sample(0, 1, 1));
  CHECK(capture.session.ignored == 1);
  CHECK_FALSE(capture.TickDue(0));
  REQUIRE(capture.Start(Config(folder, Resources(kMemory) + ", \"signature\": \"\"}")).empty());
  CHECK(capture.Sample(0, 1, 5));
  capture.Stop();
  AssertFile(folder, "s-001.session-stability.json", "session_stability",
             "{\"resources\": [{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"bytes\", \"samples\": [[1, 5]]}]}");
  Env::Remove(folder);
}

TEST_CASE("stability drops a sample the format would refuse and counts it") {
  const std::string folder = Env::Scratch("stab");
  StabilityCapture capture;
  REQUIRE(capture.Start(Config(folder, Resources(kMemory) + "}")).empty());
  CHECK_FALSE(capture.Sample(1, 1, 1));
  CHECK_FALSE(capture.Sample(-1, 1, 1));
  CHECK_FALSE(capture.Sample(0, -1, 1));
  CHECK_FALSE(capture.Sample(0, SessionStability::MaxT + 1, 1));
  CHECK(capture.Sample(0, 100, 1));
  CHECK_FALSE(capture.Sample(0, 100, 1));
  CHECK_FALSE(capture.Sample(0, 50, 1));
  CHECK_FALSE(capture.Sample(0, 200, -1));
  CHECK_FALSE(capture.Sample(0, 200, Check::MaxSafe + 1));
  const Summary summary = capture.Stop();
  CHECK(Count(summary, "exporter.sample_dropped", "unknown_resource") == 2);
  CHECK(Count(summary, "exporter.sample_dropped", "time_range") == 2);
  CHECK(Count(summary, "exporter.sample_dropped", "time_order") == 2);
  CHECK(Count(summary, "exporter.sample_dropped", "value_range") == 2);
  CHECK(capture.samplesWritten == 1);
  Env::Remove(folder);
}

TEST_CASE("stability rolls over by the resource cap, each continuation declares a warm-up of 0, and by the file cap") {
  const std::string folder = Env::Scratch("stab");
  StabilityCapture capture;
  REQUIRE(capture.Start(Config(folder, Resources(kMemory) + ", \"max_samples\": 2, \"warmup_ms\": 900, \"signature\": \"\"}")).empty());
  for (int i = 1; i <= 5; i++) CHECK(capture.Sample(0, i, i * 10));
  const Summary summary = capture.Stop();
  REQUIRE(summary.files.size() == 3);
  const std::string tail = "\"resources\": [{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"bytes\", \"samples\": ";
  AssertFile(folder, "s-001.session-stability.json", "session_stability", "{\"session\": {\"warmupMs\": 900}, " + tail + "[[1, 10], [2, 20]]}]}");
  AssertFile(folder, "s-002.session-stability.json", "session_stability", "{\"session\": {\"warmupMs\": 0}, " + tail + "[[3, 30], [4, 40]]}]}");
  AssertFile(folder, "s-003.session-stability.json", "session_stability", "{\"session\": {\"warmupMs\": 0}, " + tail + "[[5, 50]]}]}");
  const std::string again = Env::Scratch("stab");
  StabilityCapture across;
  REQUIRE(across.Start(Config(again, Resources(std::string(kMemory) + ", {\"id\": \"b\", \"kind\": \"other\", \"unit\": \"count\"}") + ", \"max_file_samples\": 2, \"signature\": \"\"}")).empty());
  CHECK(across.Sample(0, 1, 1));
  CHECK(across.Sample(0, 2, 2));
  CHECK(across.Sample(1, 1, 9));
  across.Stop();
  AssertFile(again, "s-001.session-stability.json", "session_stability",
             "{\"resources\": [{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"bytes\", \"samples\": [[1, 1], [2, 2]]}, "
             "{\"id\": \"b\", \"kind\": \"other\", \"unit\": \"count\", \"samples\": []}]}");
  AssertFile(again, "s-002.session-stability.json", "session_stability",
             "{\"session\": {\"warmupMs\": 0}, \"resources\": [{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"bytes\", \"samples\": []}, "
             "{\"id\": \"b\", \"kind\": \"other\", \"unit\": \"count\", \"samples\": [[1, 9]]}]}");
  Env::Remove(folder);
  Env::Remove(again);
}

TEST_CASE("stability stops at the three files the backend judges") {
  const std::string folder = Env::Scratch("stab");
  StabilityCapture capture;
  REQUIRE(capture.Start(Config(folder, Resources(kMemory) + ", \"max_samples\": 1}")).empty());
  for (int i = 1; i <= 6; i++) capture.Sample(0, i, i);
  const Summary summary = capture.Stop();
  CHECK(summary.state == Session::Exhausted);
  CHECK(summary.files.size() == 3);
  CHECK(Count(summary, "exporter.segments_exhausted") == 1);
  Env::Remove(folder);
}

TEST_CASE("stability refuses a start it cannot honour") {
  const std::string folder = Env::Scratch("stab");
  StabilityCapture capture;
  CHECK(Code(capture.Start(Value::Object())) == "exporter.capture_not_requested");
  CHECK(capture.Start(Config(folder, "{\"resources\": 5}"))[0].Get("key").AsString() == "resources");
  for (const char* key : {"interval_ms", "max_samples", "max_file_samples"}) {
    CHECK(capture.Start(Config(folder, std::string("{\"") + key + "\": 0}"))[0].Get("key").AsString() == key);
    CHECK(capture.Start(Config(folder, std::string("{\"") + key + "\": 999999999}"))[0].Get("key").AsString() == key);
    CHECK(capture.Start(Config(folder, std::string("{\"") + key + "\": \"1\"}"))[0].Get("key").AsString() == key);
  }
  CHECK(Code(capture.Start(Config(folder, "{\"resources\": []}"))) == "exporter.model_invalid");
  CHECK(Code(capture.Start(Config(folder, Resources("{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"count\"}") + "}"))) == "exporter.model_invalid");
  CHECK(capture.session.state == Session::Idle);
  CHECK(capture.Start(Config(folder, Resources(kMemory) + "}")).empty());
  capture.Stop();
  Env::Remove(folder);
}

// ---- input ------------------------------------------------------------------------------------------------------

namespace {

const char* const kPad =
    "[{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": [{\"name\": \"left_x\", \"type\": \"axis\"}, "
    "{\"name\": \"trigger\", \"type\": \"trigger\"}, {\"name\": \"a\", \"type\": \"button\"}]}]";

std::string PadRows(const std::string& events, const std::string& applied = "") {
  return "\"devices\": " + std::string(kPad) + ", \"events\": [" + events + "]" + (applied.empty() ? "" : ", \"applied\": [" + applied + "]");
}

}  // namespace

TEST_CASE("input seeds every control, writes changes only and writes the applied series") {
  const std::string folder = Env::Scratch("input");
  InputCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"devices\": " + std::string(kPad) + ", \"applied\": [[0, 0], [0, 2]], \"name\": \"Pad test\", \"profile\": \"p\"}")).empty());
  CHECK(capture.Begin(1000));
  CHECK_FALSE(capture.Begin(2000));
  CHECK(capture.Event(1500, 0, 0, 250000));
  CHECK_FALSE(capture.Event(1600, 0, 0, 250000));
  CHECK(capture.Event(1700, 0, 2, 1000000));
  CHECK(capture.Applied(1800, 0, 0, -500000));
  CHECK(capture.Event(1900, 0, 0, -1000000));
  CHECK(capture.unchanged == 1);
  const Summary summary = capture.Stop();
  CHECK(summary.state == Session::Stopped);
  AssertFile(folder, "s-001.input-sequence.json", "input_sequence",
             "{\"x-exporter\": \"" + Sig() + "\", \"recording\": {\"name\": \"Pad test\", \"profile\": \"p\"}, " +
                 PadRows("[1000, 0, 0, 0], [1000, 0, 1, 0], [1000, 0, 2, 0], [1500, 0, 0, 250000], [1700, 0, 2, 1000000], [1900, 0, 0, -1000000]",
                         "[1000, 0, 0, 0], [1000, 0, 2, 0], [1800, 0, 0, -500000]") +
                 "}");
  Env::Remove(folder);
}

TEST_CASE("input without an applied mapping writes no applied member, and the first row begins the recording") {
  const std::string folder = Env::Scratch("input");
  InputCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"devices\": " + std::string(kPad) + ", \"signature\": \"\"}")).empty());
  CHECK(capture.Event(50, 0, 2, 1000000));
  CHECK_FALSE(capture.Applied(60, 0, 2, 1000000));
  const Summary summary = capture.Stop();
  CHECK(Count(summary, "exporter.event_dropped", "not_mapped") == 1);
  AssertFile(folder, "s-001.input-sequence.json", "input_sequence", "{" + PadRows("[50, 0, 0, 0], [50, 0, 1, 0], [50, 0, 2, 0], [50, 0, 2, 1000000]") + "}");
  Env::Remove(folder);
}

TEST_CASE("input begin refuses a time out of range, drops rows the format refuses, and does nothing when idle") {
  const std::string folder = Env::Scratch("input");
  InputCapture capture;
  CHECK_FALSE(capture.Begin(1));
  CHECK_FALSE(capture.Event(1, 0, 0, 0));
  CHECK(capture.session.ignored == 1);
  REQUIRE(capture.Start(Config(folder, "{\"devices\": " + std::string(kPad) + "}")).empty());
  CHECK_FALSE(capture.Begin(-5));
  CHECK_FALSE(capture.Begin(Check::MaxSafe + 1));
  CHECK_FALSE(capture.Event(10, 1, 0, 0));
  CHECK_FALSE(capture.Event(10, 0, 3, 0));
  CHECK_FALSE(capture.Event(10, 0, -1, 0));
  CHECK_FALSE(capture.Event(10, -1, 0, 0));
  CHECK_FALSE(capture.Event(-1, 0, 0, 0));
  CHECK_FALSE(capture.Event(10, 0, 0, 1000001));
  CHECK_FALSE(capture.Event(10, 0, 0, -1000001));
  CHECK_FALSE(capture.Event(10, 0, 1, -1));
  CHECK_FALSE(capture.Event(10, 0, 2, 500000));
  CHECK(capture.Event(100, 0, 2, 1000000));
  CHECK_FALSE(capture.Event(99, 0, 2, 0));
  CHECK(capture.Event(100, 0, 2, 0));
  const Summary summary = capture.Stop();
  CHECK(Count(summary, "exporter.event_dropped", "time_range") == 3);
  CHECK(Count(summary, "exporter.event_dropped", "unknown_control") == 4);
  CHECK(Count(summary, "exporter.event_dropped", "value_range") == 4);
  CHECK(Count(summary, "exporter.event_dropped", "time_order") == 1);
  Env::Remove(folder);
}

TEST_CASE("input rolls over with the values in force so that each file stands alone, and stops at the segment cap") {
  const std::string folder = Env::Scratch("input");
  InputCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"devices\": " + std::string(kPad) + ", \"max_rows\": 5, \"max_segments\": 2, \"signature\": \"\"}")).empty());
  CHECK(capture.Event(10, 0, 0, 100000));
  CHECK(capture.Event(20, 0, 0, 200000));
  CHECK(capture.Event(30, 0, 0, 300000));
  CHECK(capture.Event(40, 0, 0, 400000));  // the 5th row of the second file (3 seeds, 30, 40)
  CHECK_FALSE(capture.Event(50, 0, 0, 500000));  // would need a third file, over the cap of 2
  const Summary summary = capture.Stop();
  CHECK(summary.state == Session::Exhausted);
  REQUIRE(summary.files.size() == 2);
  CHECK(Count(summary, "exporter.segments_exhausted") == 1);
  CHECK(summary.ignored >= 1);
  AssertFile(folder, "s-001.input-sequence.json", "input_sequence", "{" + PadRows("[10, 0, 0, 0], [10, 0, 1, 0], [10, 0, 2, 0], [10, 0, 0, 100000], [20, 0, 0, 200000]") + "}");
  AssertFile(folder, "s-002.input-sequence.json", "input_sequence", "{" + PadRows("[30, 0, 0, 200000], [30, 0, 1, 0], [30, 0, 2, 0], [30, 0, 0, 300000], [40, 0, 0, 400000]") + "}");
  Env::Remove(folder);
}

TEST_CASE("input refuses a start it cannot honour") {
  const std::string folder = Env::Scratch("input");
  InputCapture capture;
  CHECK(Code(capture.Start(Value::Object())) == "exporter.capture_not_requested");
  CHECK(capture.Start(Config(folder, "{\"devices\": 5}"))[0].Get("key").AsString() == "devices");
  CHECK(capture.Start(Config(folder, "{\"devices\": [5]}"))[0].Get("key").AsString() == "devices");
  CHECK(capture.Start(Config(folder, "{\"devices\": [{\"id\": \"p\", \"controls\": [5]}]}"))[0].Get("key").AsString() == "devices");
  CHECK(capture.Start(Config(folder, "{\"devices\": " + std::string(kPad) + ", \"applied\": 5}"))[0].Get("key").AsString() == "applied");
  for (const char* bad : {"[[0]]", "[[0, 9]]", "[[1, 0]]", "[[0, -1]]", "[[\"a\", 0]]", "[5]"}) {
    CHECK(capture.Start(Config(folder, "{\"devices\": " + std::string(kPad) + ", \"applied\": " + bad + "}"))[0].Get("key").AsString() == "applied");
  }
  for (const char* bad : {"0", "450001", "\"9\""}) {
    CHECK(capture.Start(Config(folder, "{\"devices\": " + std::string(kPad) + ", \"max_rows\": " + bad + "}"))[0].Get("key").AsString() == "max_rows");
  }
  CHECK(Code(capture.Start(Config(folder, "{\"devices\": []}"))) == "exporter.model_invalid");
  CHECK(capture.session.state == Session::Idle);
  Env::Remove(folder);
}

// ---- audio ------------------------------------------------------------------------------------------------------

namespace {

const char* const kCues =
    "[{\"id\": \"step\", \"role\": \"gameplay\", \"alternatives\": [\"ping\"], \"directional\": true}, "
    "{\"id\": \"door\", \"role\": \"gameplay\", \"alternatives\": [\"anim\"], \"windowMs\": 500}, "
    "{\"id\": \"wind\", \"role\": \"flavor\", \"alternatives\": []}]";

std::string AudioConfig(const std::string& extra = "") {
  return "{\"cues\": " + std::string(kCues) + ", \"visuals\": [\"ping\", \"anim\"]" + extra + "}";
}

}  // namespace

TEST_CASE("audio writes the canonical bytes of both arrays") {
  const std::string folder = Env::Scratch("audio");
  AudioCapture capture;
  REQUIRE(capture.Start(Config(folder, AudioConfig(", \"name\": \"g\", \"build\": \"1.0\""))).empty());
  CHECK(capture.Cue(1000, "step", 3));
  CHECK(capture.Visual(1100, "ping", 3));
  CHECK(capture.Cue(2000, "door"));
  CHECK(capture.Visual(2100, "anim"));
  const Summary summary = capture.Stop();
  CHECK(summary.state == Session::Stopped);
  CHECK(capture.audioWritten == 2);
  CHECK(capture.visualWritten == 2);
  AssertFile(folder, "s-001.audio-cues.json", "audio_cues",
             "{\"x-exporter\": \"" + Sig() + "\", \"log\": {\"name\": \"g\", \"build\": \"1.0\"}, \"cues\": " + kCues +
                 ", \"visuals\": [\"ping\", \"anim\"], \"audioEvents\": [[1000, 0, 3], [2000, 1, 0]], \"visualEvents\": [[1100, 0, 3], [2100, 1, 0]]}");
  Env::Remove(folder);
}

TEST_CASE("audio drops a row the format would refuse and never edits it") {
  const std::string folder = Env::Scratch("audio");
  AudioCapture capture;
  CHECK_FALSE(capture.Cue(1, "step", 1));
  CHECK(capture.session.ignored == 1);
  REQUIRE(capture.Start(Config(folder, AudioConfig())).empty());
  CHECK_FALSE(capture.Cue(1, "nope", 0));
  CHECK_FALSE(capture.Visual(1, "nope", 0));
  CHECK_FALSE(capture.Cue(-1, "wind", 0));
  CHECK_FALSE(capture.Cue(Check::MaxSafe + 1, "wind", 0));
  CHECK_FALSE(capture.Cue(1, "step", 9));
  CHECK_FALSE(capture.Cue(1, "step", -1));
  CHECK(capture.Cue(100, "wind", 0));
  CHECK_FALSE(capture.Cue(99, "wind", 0));
  CHECK_FALSE(capture.Cue(100, "step", 0));
  CHECK_FALSE(capture.Cue(100, "wind", 4));
  CHECK(capture.Cue(100, "step", 2));
  const Summary summary = capture.Stop();
  CHECK(Count(summary, "exporter.cue_event_dropped", "unknown_cue") == 1);
  CHECK(Count(summary, "exporter.cue_event_dropped", "unknown_visual") == 1);
  CHECK(Count(summary, "exporter.cue_event_dropped", "time_range") == 2);
  CHECK(Count(summary, "exporter.cue_event_dropped", "direction_range") == 2);
  CHECK(Count(summary, "exporter.cue_event_dropped", "time_order") == 1);
  CHECK(Count(summary, "exporter.direction_mismatch", "step") == 1);
  CHECK(Count(summary, "exporter.direction_mismatch", "wind") == 1);
  CHECK(capture.audioWritten == 2);
  Env::Remove(folder);
}

TEST_CASE("audio cuts a full file at a quiet moment without saying it was forced, and forces the cut at a cap") {
  const std::string quiet = Env::Scratch("audio");
  AudioCapture capture;
  // 90% of 10 sounds is 9; the largest window is the door's 500 ms, so a quiet moment is more than 500000 us.
  REQUIRE(capture.Start(Config(quiet, "{\"cues\": " + std::string(kCues) + ", \"visuals\": [\"ping\", \"anim\"], \"max_audio\": 10, \"signature\": \"\"}")).empty());
  for (int i = 0; i < 9; i++) CHECK(capture.Cue(1000 + i * 1000, "wind", 0));
  CHECK(capture.Cue(9000 + 500000, "wind", 0));   // exactly one gap after the latest: still inside the window, no cut
  CHECK(capture.Cue(9000 + 500001 + 500000, "wind", 0));  // more than a gap: quiet, and the file is at 90%: cut
  const Summary summary = capture.Stop();
  CHECK(summary.files.size() == 2);
  CHECK(Count(summary, "exporter.rollover_forced") == 0);
  const std::string forced = Env::Scratch("audio");
  AudioCapture hard;
  REQUIRE(hard.Start(Config(forced, "{\"cues\": " + std::string(kCues) + ", \"visuals\": [\"ping\", \"anim\"], \"max_audio\": 3, \"signature\": \"\"}")).empty());
  for (int i = 0; i < 4; i++) CHECK(hard.Cue(1000 + i, "wind", 0));
  const Summary forcedSummary = hard.Stop();
  CHECK(forcedSummary.files.size() == 2);
  CHECK(Count(forcedSummary, "exporter.rollover_forced", "audio_events") == 1);
  Env::Remove(quiet);
  Env::Remove(forced);
}

namespace {

// The config of one flavor cue whose window is `windowMs`; set through the model, since a JSON number above 2^53 is not
// an integer (an engine integration can still pass any 64-bit value).
Value HugeWindowConfig(const std::string& folder, std::int64_t windowMs) {
  Value cue = J("{\"id\": \"wind\", \"role\": \"flavor\", \"alternatives\": []}");
  cue.Set("windowMs", Value::Int(windowMs));
  Value cues = Value::Array();
  cues.Push(cue);
  Value config = Config(folder, "{\"visuals\": [\"anim\"], \"max_audio\": 10, \"signature\": \"\"}");
  config.Set("cues", cues);
  return config;
}

}  // namespace

TEST_CASE("audio refuses a window beyond the format's limit without overflowing the quiet-moment gap (regression)") {
  // 9223372036854776 ms times 1000 overflows a signed 64-bit integer: that product was computed before the header was
  // validated, which is undefined behaviour (the UBSan run of tools/run-tests.sh catches it). The format refuses the window.
  for (const std::int64_t window : {std::int64_t{9223372036854776}, std::numeric_limits<std::int64_t>::max(), std::int64_t{10001}}) {
    const std::string folder = Env::Scratch("audio");
    AudioCapture capture;
    const std::vector<Value> problems = capture.Start(HugeWindowConfig(folder, window));
    REQUIRE_FALSE(problems.empty());
    CHECK(capture.session.state == Session::Idle);
    CHECK(capture.session.files.empty());
    Env::Remove(folder);
  }
  const std::string folder = Env::Scratch("audio");
  AudioCapture fine;
  CHECK(fine.Start(HugeWindowConfig(folder, 10000)).empty());  // the limit itself is valid
  fine.Stop();
  Env::Remove(folder);
}

TEST_CASE("audio stops at the number of files the backend judges and refuses starts it cannot honour") {
  const std::string folder = Env::Scratch("audio");
  AudioCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"cues\": " + std::string(kCues) + ", \"visuals\": [\"ping\", \"anim\"], \"max_audio\": 1, \"max_segments\": 2}")).empty());
  CHECK(capture.Cue(1, "wind", 0));
  CHECK(capture.Cue(2, "wind", 0));
  CHECK_FALSE(capture.Cue(3, "wind", 0));
  const Summary summary = capture.Stop();
  CHECK(summary.state == Session::Exhausted);
  CHECK(summary.files.size() == 2);
  AudioCapture other;
  CHECK(Code(other.Start(Config(folder, "{\"cues\": [{\"id\": \"c\", \"alternatives\": []}], \"visuals\": []}"))) == "exporter.cue_role_missing");
  CHECK(other.Start(Config(folder, "{\"cues\": []}"))[0].Get("key").AsString() == "cues");
  CHECK(other.Start(Config(folder, "{\"cues\": [5]}"))[0].Get("key").AsString() == "cues");
  CHECK(other.Start(Config(folder, "{\"cues\": " + std::string(kCues) + ", \"visuals\": 5}"))[0].Get("key").AsString() == "visuals");
  for (const char* key : {"window_ms", "max_audio", "max_visual"}) {
    for (const char* bad : {"0", "99999999", "\"1\""}) {
      CHECK(other.Start(Config(folder, "{\"cues\": " + std::string(kCues) + ", \"" + key + "\": " + bad + "}"))[0].Get("key").AsString() == key);
    }
  }
  CHECK(Code(other.Start(Config(folder, "{\"cues\": [{\"id\": \"Bad Id\", \"role\": \"gameplay\", \"alternatives\": []}]}"))) == "exporter.model_invalid");
  CHECK(other.session.state == Session::Idle);
  Env::Remove(folder);
}

TEST_CASE("audio rolls at the byte cap with the larger file of the two arrays") {
  const std::string folder = Env::Scratch("audio");
  AudioCapture capture;
  REQUIRE(capture.Start(Config(folder, "{\"cues\": [{\"id\": \"c\", \"role\": \"gameplay\", \"alternatives\": []}], \"visuals\": [\"v\"], \"max_segments\": 9, \"signature\": \"\"}")).empty());
  // a quiet moment (window 200 ms) between neighbours of 1 s, so the soft cut applies at 90% of a cap
  for (std::int64_t i = 0; i < 100000; i++) {
    capture.Cue(1000000000LL + i * 1000000LL, "c", 0);
    capture.Visual(1000000000LL + i * 1000000LL + 10, "v", 0);
  }
  const Summary summary = capture.Stop();
  CHECK(summary.files.size() >= 2);
  CHECK(Count(summary, "exporter.rollover_forced") == 0);
  for (const std::string& path : summary.files) CHECK(std::filesystem::file_size(path) <= static_cast<std::uintmax_t>(Rollover::Bytes + 4096));
  Env::Remove(folder);
}

namespace {

// A sink that commits nothing: the rename failed and the temporary file could not be removed either (E31 review).
Result FailedCommitThenFailedCleanup(std::string_view, std::string_view, std::string_view, std::string_view) {
  Result result;
  result.ok = false;
  result.problems.push_back(J("{\"code\": \"exporter.write_failed\", \"name\": \"x-001.json\", \"step\": \"rename\", \"error\": 18}"));
  result.problems.push_back(J("{\"code\": \"exporter.cleanup_failed\", \"name\": \"x-001.json.partial\", \"error\": 13}"));
  return result;
}

void AssertBothProblemsKept(const std::string& label, const Summary& summary) {
  INFO(label);
  CHECK(summary.state == Session::Failed);
  CHECK(summary.files.empty());
  REQUIRE(summary.notes.size() == 2);
  CHECK(summary.notes[0].Equals(J("{\"code\": \"exporter.write_failed\", \"count\": 1, \"error\": 18, \"name\": \"x-001.json\", \"step\": \"rename\"}")));
  CHECK(summary.notes[1].Equals(J("{\"code\": \"exporter.cleanup_failed\", \"count\": 1, \"error\": 13, \"name\": \"x-001.json.partial\"}")));
  for (const Value& note : summary.notes) CHECK(Messages::Text(note).find('{') == std::string::npos);
}

}  // namespace

TEST_CASE("regression: a failed commit keeps both problems of the sink with their parameters in every capture") {
  // E31 review: the captures forwarded only the first problem of the sink and the note kept only `step`, so the leftover
  // temporary file and the removal error never reached the summary
  const std::string folder = Env::Scratch("cleanup-perf");
  PerfCapture perf;
  REQUIRE(perf.Start(Config(folder)).empty());
  CHECK(perf.Frame(1000, 16000, 10, 2000));
  perf.session.writer = FailedCommitThenFailedCleanup;
  AssertBothProblemsKept("perf", perf.Stop());
  Env::Remove(folder);

  const std::string stabilityFolder = Env::Scratch("cleanup-stab");
  StabilityCapture stability;
  REQUIRE(stability.Start(Config(stabilityFolder, Resources(kMemory) + "}")).empty());
  CHECK(stability.Sample(0, 100, 1));
  stability.session.writer = FailedCommitThenFailedCleanup;
  AssertBothProblemsKept("stability", stability.Stop());
  Env::Remove(stabilityFolder);

  const std::string inputFolder = Env::Scratch("cleanup-input");
  InputCapture input;
  REQUIRE(input.Start(Config(inputFolder, "{\"devices\": " + std::string(kPad) + "}")).empty());
  CHECK(input.Event(1000, 0, 0, 500000));
  input.session.writer = FailedCommitThenFailedCleanup;
  AssertBothProblemsKept("input", input.Stop());
  Env::Remove(inputFolder);

  const std::string audioFolder = Env::Scratch("cleanup-audio");
  AudioCapture audio;
  REQUIRE(audio.Start(Config(audioFolder, "{\"cues\": [{\"id\": \"c\", \"role\": \"gameplay\", \"alternatives\": []}], \"visuals\": [\"v\"]}")).empty());
  CHECK(audio.Cue(1000, "c", 0));
  audio.session.writer = FailedCommitThenFailedCleanup;
  AssertBothProblemsKept("audio", audio.Stop());
  Env::Remove(audioFolder);
}

// ---- E60: the caller's tables, changed during a capture ----------------------------------------------------------

namespace {

// Starts `capture` on `config`, empties the caller's `key` afterwards when `change` is set, drives it and returns the files.
template <typename Capture, typename Drive>
std::string Owned(const char* extra, const char* key, bool change, Drive drive) {
  const std::string folder = Env::Scratch("owned");
  Capture capture;
  Value config = Config(folder, extra);
  REQUIRE(capture.Start(config).empty());
  if (change) REQUIRE(config.Erase(key));
  drive(capture);
  const Summary summary = capture.Stop();
  std::string text;
  for (std::size_t i = 0; i < summary.files.size(); i++) text += FileOf(summary, i);
  CHECK(summary.notes.empty());
  Env::Remove(folder);
  return text;
}

}  // namespace

TEST_CASE("a capture keeps its own copy of the tables the caller gave (E60)") {
  const char* perf = "{\"scenes\": {\"A\": \"menu\", \"B\": \"level_1\"}, \"budget\": {\"default\": {\"minFps\": 30}}, \"metrics\": [\"memoryBytes\"]}";
  auto frames = [](PerfCapture& c) {
    c.Scene(0, "A");
    c.Frame(1, 16000, 0, 2);
    c.Scene(20000, "B");
    c.Frame(20001, 16000, 0, 4);
  };
  for (const char* key : {"scenes", "budget", "metrics"}) CHECK_MESSAGE(Owned<PerfCapture>(perf, key, true, frames) == Owned<PerfCapture>(perf, key, false, frames), key);

  const char* audio = "{\"cues\": [{\"id\": \"beep\", \"role\": \"gameplay\", \"alternatives\": []}], \"visuals\": [\"icon\"]}";
  auto events = [](AudioCapture& c) {
    c.Cue(1000, "beep");
    c.Visual(1001, "icon");
  };
  for (const char* key : {"cues", "visuals"}) CHECK_MESSAGE(Owned<AudioCapture>(audio, key, true, events) == Owned<AudioCapture>(audio, key, false, events), key);

  const char* input = "{\"devices\": [{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": [{\"name\": \"a\", \"type\": \"button\"}]}]}";
  auto rows = [](InputCapture& c) {
    c.Begin(0);
    c.Event(10, 0, 0, 1000000);
  };
  CHECK(Owned<InputCapture>(input, "devices", true, rows) == Owned<InputCapture>(input, "devices", false, rows));

  const char* stability = "{\"resources\": [{\"id\": \"one\", \"kind\": \"objects\", \"unit\": \"count\"}]}";
  auto samples = [](StabilityCapture& c) { c.Sample(0, 1000, 1); };
  CHECK(Owned<StabilityCapture>(stability, "resources", true, samples) == Owned<StabilityCapture>(stability, "resources", false, samples));
}
