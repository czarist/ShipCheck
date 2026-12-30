// The capture core's pieces (docs/exporters.md 4.3, 13.7; E21): the rollover arithmetic, the release guard and the switch
// parser, the direction sectors, the conversions, the counter and input mappings, the session and the spool, and the
// queue rule of the threading design through the fake host.

#include <atomic>
#include <cmath>
#include <filesystem>
#include <limits>
#include <string>
#include <thread>
#include <vector>

#include "../seam/fake_host.h"
#include "Core/Capture/Conversion.h"
#include "Core/Capture/Counters.h"
#include "Core/Capture/Direction.h"
#include "Core/Capture/Guard.h"
#include "Core/Capture/InputMapping.h"
#include "Core/Capture/Rollover.h"
#include "Core/Capture/Session.h"
#include "Core/Capture/Spool.h"
#include "capture_support.h"
#include "doctest/doctest.h"

#if defined(__unix__)
#include <unistd.h>
#endif

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;

// ---- rollover ---------------------------------------------------------------------------------------------------

TEST_CASE("the rollover thresholds are the numbers of the other engines") {
  CHECK(Rollover::Frames == 225000);
  CHECK(Rollover::Bytes == 6 * 1024 * 1024);
  CHECK(Rollover::Markers == 9000);
  CHECK(Rollover::ResourceSamples == 45000);
  CHECK(Rollover::FileSamples == 180000);
  CHECK(Rollover::InputRows == 450000);
  CHECK(Rollover::AudioEvents == 100000);
  CHECK(Rollover::VisualEvents == 150000);
  CHECK(Rollover::SoftBytes == 5662305);
  CHECK(Rollover::Segments("session_stability") == 3);
  for (const char* id : {"performance_budget", "input_sequence", "audio_cues"}) CHECK(Rollover::Segments(id) == 6);
}

TEST_CASE("digits and decimal lengths are counted without text") {
  const std::int64_t edges[] = {0, 9, 10, 99, 100, 999, 1000, 9999, 10000, 99999, 100000, 999999, 1000000, 9999999, 10000000, 99999999, 100000000};
  const int digits[] = {1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9};
  for (std::size_t i = 0; i < sizeof(edges) / sizeof(edges[0]); i++) CHECK_MESSAGE(Rollover::Digits(edges[i]) == digits[i], edges[i]);
  std::int64_t power = 1;
  for (int d = 1; d <= 16; d++) {
    CHECK(Rollover::Digits(power) == d);
    CHECK(Rollover::Digits(power * 10 - 1) == d);
    power *= 10;
  }
  const std::int64_t millionths[] = {0, 1000000, -1000000, 5000, -5000, 123456, -1, 1500000, 1000, -1500000, 999999, 10, 2000000000};
  for (const std::int64_t value : millionths) CHECK_MESSAGE(Rollover::DecimalLength(value) == static_cast<int>(Text::Millionths(value).size()), value);
}

TEST_CASE("the fullness rules end a file before a cap") {
  CHECK_FALSE(Rollover::PerfFull(1, 100, 0, 5));
  CHECK(Rollover::PerfFull(5, 100, 0, 5));
  CHECK(Rollover::PerfFull(1, 100, Rollover::Markers, 5));
  CHECK(Rollover::PerfFull(1, Rollover::Bytes, 0, 5));
  CHECK(Rollover::PerfFull(1, 100, 1000, 5) == (Rollover::HeaderReserve + 1000 * Rollover::MarkerBytes + 100 >= Rollover::Bytes));
  CHECK_FALSE(Rollover::StabilityFull(1, 1, 10, 100, 2, 3));
  CHECK(Rollover::StabilityFull(2, 1, 10, 100, 2, 3));
  CHECK(Rollover::StabilityFull(1, 3, 10, 100, 2, 3));
  CHECK(Rollover::StabilityFull(1, 1, Rollover::Bytes - 100 - Rollover::RowReserve, 100, 2, 3));
  CHECK_FALSE(Rollover::StabilityFull(1, 1, Rollover::Bytes - 100 - Rollover::RowReserve - 1, 100, 2, 3));
  CHECK_FALSE(Rollover::InputFull(1, 10, 100, 2));
  CHECK(Rollover::InputFull(2, 10, 100, 2));
  CHECK(Rollover::InputFull(1, Rollover::Bytes, 100, 2));
}

TEST_CASE("the soft and hard cuts of the audio log") {
  CHECK(Rollover::Soft(0) == 1);
  CHECK(Rollover::Soft(1) == 1);
  CHECK(Rollover::Soft(10) == 9);
  CHECK(Rollover::Soft(100000) == 90000);
  CHECK(Rollover::AudioHard(false, 5, 0, 10, 100, 5, 7) == "audio_events");
  CHECK(Rollover::AudioHard(false, 4, 7, 10, 100, 5, 7).empty());
  CHECK(Rollover::AudioHard(true, 5, 6, 10, 100, 5, 7).empty());
  CHECK(Rollover::AudioHard(true, 0, 7, 10, 100, 5, 7) == "visual_events");
  CHECK(Rollover::AudioHard(true, 0, 0, Rollover::Bytes, 100, 5, 7) == "bytes");
  CHECK(Rollover::AudioSoft(9, 0, 0, 0, 10, 10));
  CHECK(Rollover::AudioSoft(0, 9, 0, 0, 10, 10));
  CHECK(Rollover::AudioSoft(0, 0, Rollover::SoftBytes, 0, 10, 10));
  CHECK_FALSE(Rollover::AudioSoft(8, 8, Rollover::SoftBytes - 1, 0, 10, 10));
}

// ---- guard and switches -----------------------------------------------------------------------------------------

TEST_CASE("the guard asks twice for a release build") {
  CHECK(Code(Guard::Decide(false, true, true)) == "exporter.capture_not_requested");
  CHECK(Code(Guard::Decide(true, false, false)) == "exporter.capture_release_blocked");
  CHECK(Guard::Decide(true, false, true).empty());
  CHECK(Guard::Decide(true, true, false).empty());
}

TEST_CASE("the switch parser reads the five switches and refuses a typo") {
  const SwitchArgs all = Guard::ParseSwitch({"-other", "--shipcheck-capture", "--shipcheck-out=run/one", "--shipcheck-session=play_1", "--shipcheck-max-segments=12",
                                             "--shipcheck-kinds=performance,audio"});
  CHECK(all.problems.empty());
  CHECK(all.requested);
  CHECK(all.folder == "run/one");
  CHECK(all.stem == "play_1");
  CHECK(all.maxSegments == 12);
  CHECK(all.kinds == std::vector<std::string>{"performance", "audio"});
  CHECK_FALSE(Guard::ParseSwitch({}).requested);
  for (const char* bad : {"--shipcheck-typo", "--shipcheck-capture=1", "--shipcheck-out=", "--shipcheck-out=../x", "--shipcheck-out=/abs", "--shipcheck-out=a//b",
                          "--shipcheck-session=a b", "--shipcheck-session=", "--shipcheck-max-segments=0", "--shipcheck-max-segments=1000", "--shipcheck-max-segments=x",
                          "--shipcheck-kinds=performance,performance", "--shipcheck-kinds=nope", "--shipcheck-kinds=", "--shipcheck-kinds=performance,"}) {
    const SwitchArgs found = Guard::ParseSwitch({bad});
    REQUIRE_MESSAGE(found.problems.size() == 1, bad);
    CHECK_MESSAGE(found.problems[0].Get("code").AsString() == "exporter.switch_invalid", bad);
    CHECK_MESSAGE(found.kinds.empty(), bad);
  }
  const SwitchArgs long_ = Guard::ParseSwitch({"--shipcheck-" + std::string(200, 'x')});
  CHECK(Text::Length(long_.problems[0].Get("argument").AsString()) == 64);
}

// ---- direction and conversion -----------------------------------------------------------------------------------

TEST_CASE("every sector of the direction and the boundaries between them") {
  const int expected[8][2] = {{0, 1}, {45, 2}, {90, 3}, {135, 4}, {180, 5}, {225, 6}, {270, 7}, {315, 8}};
  for (const auto& pair : expected) {
    CHECK(Direction::Sector(pair[0]) == pair[1]);
    CHECK(Direction::Sector(pair[0] + 360) == pair[1]);
    CHECK(Direction::Sector(pair[0] - 360) == pair[1]);
  }
  CHECK(Direction::Sector(22) == 1);
  CHECK(Direction::Sector(23) == 2);
  CHECK(Direction::Sector(-22) == 1);
  CHECK(Direction::Sector(-23) == 8);
  CHECK(Direction::Sector(337) == 8);
  CHECK(Direction::Sector(338) == 1);
  CHECK(Direction::Sector(67) == 2);
  CHECK(Direction::Sector(68) == 3);
  CHECK(Direction::Sector(202) == 5);
  CHECK(Direction::Sector(203) == 6);
}

TEST_CASE("the direction from a forward and a right distance in the listener's frame") {
  CHECK(Direction::FromForwardRight(1, 0) == 1);
  CHECK(Direction::FromForwardRight(1, 1) == 2);
  CHECK(Direction::FromForwardRight(0, 1) == 3);
  CHECK(Direction::FromForwardRight(-1, 1) == 4);
  CHECK(Direction::FromForwardRight(-1, 0) == 5);
  CHECK(Direction::FromForwardRight(-1, -1) == 6);
  CHECK(Direction::FromForwardRight(0, -1) == 7);
  CHECK(Direction::FromForwardRight(1, -1) == 8);
  CHECK(Direction::FromForwardRight(0, 0) == 0);
  CHECK(Direction::FromForwardRight(std::nan(""), 1) == 0);
  CHECK(Direction::Angle(0, -1, 1, 0) == 90);
  CHECK(Direction::Angle(0, -1, -1, 0) == -90);
  CHECK(Direction::Angle(0, -1, 0, 1) == 180);
  CHECK(Direction::Angle(0, 0, 1, 1) == Direction::None);
  CHECK(Direction::Angle(0, -1, 0, 0) == Direction::None);
  CHECK(Direction::FromVectors(1, 0, 1, 0) == 1);
  CHECK(Direction::FromVectors(0, 0, 1, 0) == 0);
  CHECK(Direction::Angle(0, -1, std::tan(22.4 * 3.14159265358979323846 / 180.0), -1) == 22);
  CHECK(Direction::Angle(0, -1, std::tan(22.6 * 3.14159265358979323846 / 180.0), -1) == 23);
}

TEST_CASE("conversions to integers each have one rounding") {
  CHECK(Conversion::Usec(0.016667) == 16667);
  CHECK(Conversion::Usec(0.0000005) == 1);
  CHECK(Conversion::Usec(0.0000004) == 0);
  CHECK(Conversion::Usec(-1) == 0);
  CHECK(Conversion::Usec(std::nan("")) == 0);
  CHECK(Conversion::Usec(std::numeric_limits<double>::infinity()) == 0);
  CHECK(Conversion::Usec(1e10) == 0);
  CHECK(Conversion::Millionths(0.5) == 500000);
  CHECK(Conversion::Millionths(-0.5) == -500000);
  CHECK(Conversion::Millionths(0.0000005) == 1);
  CHECK(Conversion::Millionths(-0.0000005) == -1);
  CHECK(Conversion::Millionths(0.0) == 0);
  CHECK(Conversion::Millionths(std::nan("")) == Conversion::Unrepresentable);
  CHECK(Conversion::Millionths(std::numeric_limits<double>::infinity()) == Conversion::Unrepresentable);
  CHECK(Conversion::Millionths(1e10) == Conversion::Unrepresentable);
  CHECK(Conversion::Button(true) == Conversion::One);
  CHECK(Conversion::Button(false) == 0);
}

// ---- counters and input mapping ---------------------------------------------------------------------------------

TEST_CASE("counters read built-in sources and the developer's own, and refuse the rest") {
  const std::map<std::string, SourceInfo> sources = {{"physical_memory", {"memory", "bytes"}}, {"objects", {"objects", "count"}}};
  const CounterSet good = Counters::Parse(
      J("[{\"id\": \"mem\", \"source\": \"physical_memory\"}, {\"id\": \"mine\", \"kind\": \"other\", \"unit\": \"count\", \"maxGrowthPerMinute\": 5, \"callable\": true}, "
        "{\"id\": \"fed\", \"kind\": \"other\", \"unit\": \"bytes\"}]"),
      sources);
  REQUIRE(good.ok);
  CHECK(good.resources[0].Equals(J("{\"id\": \"mem\", \"kind\": \"memory\", \"unit\": \"bytes\"}")));
  CHECK(good.resources[1].Equals(J("{\"id\": \"mine\", \"kind\": \"other\", \"unit\": \"count\", \"maxGrowthPerMinute\": 5}")));
  CHECK(good.sources == std::vector<std::string>{"physical_memory", "", ""});
  CHECK(good.polled == std::vector<bool>{false, true, false});
  const std::pair<const char*, const char*> bad[] = {
      {"5", "none_declared"},
      {"[]", "none_declared"},
      {"[5]", "not_an_object"},
      {"[{\"id\": \"a\", \"kind\": \"other\", \"unit\": \"count\", \"extra\": 1}]", "unknown_key"},
      {"[{\"kind\": \"other\", \"unit\": \"count\"}]", "id_missing"},
      {"[{\"id\": 5, \"kind\": \"other\", \"unit\": \"count\"}]", "id_missing"},
      {"[{\"id\": \"a\", \"source\": \"nope\"}]", "source_unknown"},
      {"[{\"id\": \"a\", \"source\": 5}]", "source_unknown"},
      {"[{\"id\": \"a\", \"source\": \"objects\", \"kind\": \"other\"}]", "source_with_kind"},
      {"[{\"id\": \"a\", \"source\": \"objects\", \"callable\": true}]", "source_with_kind"},
      {"[{\"id\": \"a\"}]", "kind_missing"},
      {"[{\"id\": \"a\", \"kind\": \"other\", \"unit\": 3}]", "kind_missing"},
      {"[{\"id\": \"a\", \"kind\": \"other\", \"unit\": \"count\", \"callable\": 1}]", "callable_invalid"},
      {"[{\"id\": \"a\", \"kind\": \"other\", \"unit\": \"count\", \"callable\": false}]", "callable_invalid"}};
  for (const auto& entry : bad) {
    const CounterSet found = Counters::Parse(J(entry.first), sources);
    REQUIRE_MESSAGE(found.problems.size() == 1, entry.first);
    CHECK_MESSAGE(found.problems[0].Get("code").AsString() == "exporter.counter_invalid", entry.first);
    CHECK_MESSAGE(found.problems[0].Get("reason").AsString() == entry.second, entry.first);
    CHECK_FALSE(found.ok);
  }
  CHECK(Counters::IntervalOk(Value::Int(100)));
  CHECK(Counters::IntervalOk(Value::Int(60000)));
  CHECK_FALSE(Counters::IntervalOk(Value::Int(99)));
  CHECK_FALSE(Counters::IntervalOk(Value::Int(60001)));
  CHECK_FALSE(Counters::IntervalOk(Value::String("100")));
}

TEST_CASE("the input mapping reads sources and applied actions, and refuses the rest") {
  const std::map<std::string, SourceSpec> specs = {{"joy_axis", {{"axis", "trigger"}, "gamepad", true}}, {"joy_button", {{"button"}, "gamepad", true}},
                                                   {"physical_key", {{"button"}, "keyboard", false}}};
  const InputMap good = InputMapping::Parse(
      J("[{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": ["
        "{\"name\": \"lx\", \"type\": \"axis\", \"stick\": \"left\", \"source\": {\"joy_axis\": 0}, \"applied\": {\"negative\": \"left\", \"positive\": \"right\"}}, "
        "{\"name\": \"rt\", \"type\": \"trigger\", \"source\": {\"joy_axis\": 5, \"joy_device\": 1}}, "
        "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"joy_button\": 0}, \"applied\": {\"action\": \"jump\"}}, "
        "{\"name\": \"b\", \"type\": \"button\", \"applied\": {\"call\": true}}]}, "
        "{\"id\": \"kb\", \"kind\": \"keyboard\", \"controls\": [{\"name\": \"space\", \"type\": \"button\", \"source\": {\"physical_key\": 32}}]}]"),
      specs);
  REQUIRE_MESSAGE(good.ok, Text::Str(good.problems.empty() ? Value::Int(0) : good.problems[0].Get("reason")));
  CHECK(good.devices.size() == 2);
  CHECK(good.devices[0].Get("controls").At(0).Equals(J("{\"name\": \"lx\", \"type\": \"axis\", \"stick\": \"left\"}")));
  CHECK(good.sources.at("joy_axis:0").device == 0);
  CHECK(good.sources.at("joy_axis:5@1").pad == 1);
  CHECK(good.sources.at("physical_key:32").device == 1);
  CHECK(good.names.at("pad/rt") == std::make_pair(0, 1));
  REQUIRE(good.applied.size() == 3);
  CHECK(good.applied[0].negative == "left");
  CHECK(good.applied[1].action == "jump");
  CHECK(good.applied[2].call);
  CHECK(InputMapping::KeyOf("joy_axis", 3, -1) == "joy_axis:3");
  CHECK(InputMapping::KeyOf("joy_axis", 3, 2) == "joy_axis:3@2");
  const std::string head = "[{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": [";
  const std::pair<std::string, const char*> bad[] = {
      {"5", "none_declared"},
      {"[]", "none_declared"},
      {"[5]", "device_invalid"},
      {"[{\"id\": 5, \"controls\": []}]", "device_invalid"},
      {head + "5]}]", "control_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"x\": 1}]}]", "unknown_key"},
      {head + "{\"name\": 1, \"type\": \"button\"}]}]", "control_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"source\": 5}]}]", "source_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"nope\": 1}}]}]", "source_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"joy_button\": 1, \"physical_key\": 2}}]}]", "source_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"joy_button\": -1}}]}]", "source_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"axis\", \"source\": {\"joy_button\": 1}}]}]", "source_type"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"physical_key\": 1}}]}]", "source_type"},
      {"[{\"id\": \"kb\", \"kind\": \"keyboard\", \"controls\": [{\"name\": \"a\", \"type\": \"button\", \"source\": {\"physical_key\": 1, \"joy_device\": 0}}]}]", "source_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"joy_button\": 1, \"joy_device\": \"x\"}}]}]", "source_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"joy_button\": 1}}, {\"name\": \"b\", \"type\": \"button\", \"source\": {\"joy_button\": 1}}]}]", "source_duplicate"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"joy_button\": 1}}, {\"name\": \"b\", \"type\": \"button\", \"source\": {\"joy_button\": 1, \"joy_device\": 0}}]}]", "source_duplicate"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"joy_button\": 1, \"joy_device\": 0}}, {\"name\": \"b\", \"type\": \"button\", \"source\": {\"joy_button\": 1}}]}]", "source_duplicate"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"applied\": 5}]}]", "applied_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"applied\": {\"action\": 1}}]}]", "applied_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"button\", \"applied\": {\"call\": false}}]}]", "applied_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"axis\", \"applied\": {\"action\": \"x\"}}]}]", "applied_invalid"},
      {head + "{\"name\": \"a\", \"type\": \"axis\", \"applied\": {\"negative\": \"x\"}}]}]", "applied_invalid"}};
  for (const auto& entry : bad) {
    const InputMap found = InputMapping::Parse(J(entry.first), specs);
    REQUIRE_MESSAGE(found.problems.size() == 1, entry.first);
    CHECK_MESSAGE(found.problems[0].Get("code").AsString() == "exporter.input_mapping_invalid", entry.first);
    CHECK_MESSAGE(found.problems[0].Get("reason").AsString() == entry.second, entry.first);
    CHECK_FALSE(found.ok);
  }
}

TEST_CASE("e55: a pad number past 32 bits is refused and is not pad 0") {
  const std::map<std::string, SourceSpec> specs = {{"joy_button", {{"button"}, "gamepad", true}}};
  const auto declared = [](const std::string& pad) {
    return J("[{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": [{\"name\": \"a\", \"type\": \"button\", \"source\": {\"joy_button\": 0, \"joy_device\": " + pad + "}}]}]");
  };
  for (const std::string& pad : {std::string("2147483648"), std::string("4294967296")}) {
    const InputMap found = InputMapping::Parse(declared(pad), specs);
    REQUIRE_MESSAGE(found.problems.size() == 1, pad);
    CHECK(found.problems[0].Get("reason").AsString() == "source_invalid");
  }
  const InputMap largest = InputMapping::Parse(declared("2147483647"), specs);
  REQUIRE(largest.ok);
  CHECK(largest.sources.at("joy_button:0@2147483647").pad == 2147483647);
}

// ---- session and spool ------------------------------------------------------------------------------------------

TEST_CASE("a session discards stale spool files of ours at the next start and says so") {
  const std::string folder = Env::Scratch("session");
  Env::Write(folder + "/old.perf.shipcheck-spool", "x");
  Env::Write(folder + "/odd name.shipcheck-spool", "x");
  Env::Write(folder + "/keep.txt", "x");
  Session session;
  CHECK(session.Begin(Config(folder), 6).empty());
  CHECK_FALSE(Env::Exists(folder + "/old.perf.shipcheck-spool"));
  CHECK(Env::Exists(folder + "/odd name.shipcheck-spool"));
  CHECK(Env::Exists(folder + "/keep.txt"));
  const Summary summary = session.Summarize();
  CHECK(Count(summary, "exporter.spool_discarded", "old.perf.shipcheck-spool") == 1);
  CHECK(session.state == Session::Running);
  CHECK(session.maxSegments == 6);
  CHECK(session.signature == Exporter::Signature());
  Session second;
  Env::Write(folder + "/live.perf.shipcheck-spool", "x");
  CHECK(second.Begin(Config(folder, "{\"discard_stale\": false, \"max_segments\": 7, \"signature\": \"mine\"}"), 6).empty());
  CHECK(Env::Exists(folder + "/live.perf.shipcheck-spool"));
  CHECK(second.maxSegments == 7);
  CHECK(second.signature == "mine");
  CHECK(second.SpoolPath("perf") == folder + "/s.perf.shipcheck-spool");
  Env::Remove(folder);
}

TEST_CASE("a session groups its notes by code and parameter and keeps the first-seen order") {
  Session session;
  session.Note("exporter.b", "reason", "x");
  session.Note("exporter.a");
  session.Note("exporter.b", "reason", "y");
  session.Note("exporter.b", "reason", "x", 4);
  session.NoteQueueFull(0);
  session.NoteQueueFull(3);
  session.NoteQueueFull(2);
  const std::vector<Value> notes = session.Notes();
  REQUIRE(notes.size() == 4);
  CHECK(notes[0].Equals(J("{\"code\": \"exporter.b\", \"count\": 5, \"reason\": \"x\"}")));
  CHECK(notes[1].Equals(J("{\"code\": \"exporter.b\", \"count\": 1, \"reason\": \"y\"}")));
  CHECK(notes[2].Equals(J("{\"code\": \"exporter.a\", \"count\": 1}")));
  CHECK(notes[3].Equals(J("{\"code\": \"exporter.event_dropped\", \"count\": 5, \"reason\": \"queue_full\"}")));
  session.maxSegments = 1;
  CHECK(session.MayWrite());
  session.files.push_back("f");
  CHECK_FALSE(session.MayWrite());
  session.Exhaust();
  CHECK(session.state == Session::Exhausted);
  session.Fail(J("{\"code\": \"exporter.spool_failed\", \"step\": \"write\"}"));
  CHECK(session.state == Session::Failed);
  CHECK(Count(session.Summarize(), "exporter.spool_failed", "write") == 1);
  CHECK(Count(session.Summarize(), "exporter.segments_exhausted", "1") == 1);
}

TEST_CASE("a spool buffers rows, spills them in order, reads them back and deletes its file") {
  const std::string folder = Env::Scratch("spool");
  Spool spool;
  REQUIRE(spool.Open(folder + "/a.shipcheck-spool", 3, 4));
  for (std::int64_t i = 0; i < 11; i++) CHECK(spool.Put(i, i * 10, i * 100, 999));
  CHECK(spool.rows == 11);
  REQUIRE(spool.Rewind());
  const std::vector<std::int64_t> first = spool.Chunk(4);
  REQUIRE(first.size() == 12);
  CHECK(first[0] == 0);
  CHECK(first[4] == 10);
  CHECK(first[5] == 100);
  CHECK(first[11] == 300);
  const std::vector<std::int64_t> rest = spool.Chunk(100);
  CHECK(rest.size() == 21);
  CHECK(spool.Chunk(5).empty());
  spool.Discard();
  CHECK_FALSE(Env::Exists(folder + "/a.shipcheck-spool"));
  CHECK(spool.rows == 0);
  CHECK_FALSE(spool.Open(folder + "/missing/a.shipcheck-spool", 2, 4));
  CHECK(spool.failed);
  CHECK(spool.error != 0);
  CHECK_FALSE(spool.Put(1, 2, 3, 4));
  CHECK_FALSE(spool.Rewind());
  Env::Remove(folder);
}

TEST_CASE("a spool whose disk refuses the write fails and says so") {
#if defined(__unix__)
  if (!std::filesystem::exists("/dev/full") || geteuid() == 0) return;  // never delete a device as root
  Spool spool;
  if (!spool.Open("/dev/full", 2, 2)) return;  // an environment that refuses to open it: nothing to prove
  bool lost = false;
  for (int i = 0; i < 10 && !lost; i++) lost = !spool.Put(i, i, 0, 0);
  CHECK(lost);
  CHECK(spool.failed);
  CHECK(spool.error != 0);
  CHECK_FALSE(spool.Put(1, 1, 0, 0));
  spool.Discard();
#endif
}

// ---- threading rule (13.7) --------------------------------------------------------------------------------------

TEST_CASE("a full queue drops the new call and counts it, in arrival order") {
  BoundedQueue<Call> queue(3);
  for (std::int64_t i = 0; i < 5; i++) {
    Call call;
    call.sequence = i;
    CHECK(queue.TryPush(call) == (i < 3));
  }
  CHECK(queue.Dropped() == 2);
  Call popped;
  for (std::int64_t i = 0; i < 3; i++) {
    REQUIRE(queue.TryPop(popped));
    CHECK(popped.sequence == i);
  }
  CHECK_FALSE(queue.TryPop(popped));
  Session session;
  session.NoteQueueFull(queue.Dropped());
  CHECK(Count(session.Summarize(), "exporter.event_dropped", "queue_full") == 2);
}

TEST_CASE("calls from several threads are drained by one thread in each producer's order and every call is kept or counted") {
  constexpr int kProducers = 4;
  constexpr std::int64_t kPerProducer = 5000;
  BoundedQueue<Call> queue(64);
  std::atomic<int> running{kProducers};
  std::vector<std::thread> threads;
  for (int p = 0; p < kProducers; p++) {
    threads.emplace_back([&queue, &running, p]() {
      for (std::int64_t i = 0; i < kPerProducer; i++) {
        Call call;
        call.producer = p;
        call.sequence = i;
        queue.TryPush(call);
      }
      running--;
    });
  }
  std::vector<std::int64_t> last(kProducers, -1);
  std::int64_t received = 0;
  bool ordered = true;
  Call call;
  for (;;) {
    if (!queue.TryPop(call)) {
      if (running.load() == 0) break;
      continue;
    }
    received++;
    ordered = ordered && call.sequence > last[static_cast<std::size_t>(call.producer)];
    last[static_cast<std::size_t>(call.producer)] = call.sequence;
  }
  for (std::thread& thread : threads) thread.join();
  while (queue.TryPop(call)) {
    received++;
    ordered = ordered && call.sequence > last[static_cast<std::size_t>(call.producer)];
    last[static_cast<std::size_t>(call.producer)] = call.sequence;
  }
  CHECK(ordered);
  CHECK(received + queue.Dropped() == kProducers * kPerProducer);
  Session session;
  session.NoteQueueFull(queue.Dropped());
  CHECK(Count(session.Summarize(), "exporter.event_dropped", "queue_full") == queue.Dropped());
}
