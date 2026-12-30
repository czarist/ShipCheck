// The wiring of the captures to a host (docs/exporters.md 13.4, 13.7): the plain glue of the Unreal runtime module, driven by
// a fake host with a synthetic clock. What the real host reads from Unreal is not tested here (the seam is compiled against
// stubs only; docs/manual-tests.md section 3 lists what a real editor must show).
#include <fstream>
#include <sstream>

#include "Plain/Backend.h"
#include "Plain/Tables.h"
#include "doctest/doctest.h"
#include "seam_support.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::seam;
using namespace shipcheck::exporters::tests;

namespace {

std::string Slurp(const std::string& path) {
  std::ifstream in(path, std::ios::binary);
  std::ostringstream text;
  text << in.rdbuf();
  return text.str();
}

bool Has(const std::string& text, const std::string& part) { return text.find(part) != std::string::npos; }

void Run(Backend& backend, FakeHost& host, int frames, std::int64_t step) {
  for (int i = 0; i < frames; i++) {
    host.time += step;
    backend.Frame(host.time);
  }
}

const char* kAllKinds =
    "{\"kinds\": [\"performance\", \"stability\", \"input\", \"audio\"],"
    "\"stability\": {\"resources\": [{\"id\": \"mem\", \"source\": \"memory_physical\"}, {\"id\": \"mine\", \"kind\": \"objects\", \"unit\": \"count\"}], \"interval_ms\": 100},"
    "\"input\": {\"devices\": [{\"id\": \"kb\", \"kind\": \"keyboard\", \"controls\": ["
    "{\"name\": \"jump\", \"type\": \"button\", \"source\": {\"key\": 8}, \"applied\": {\"action\": \"Jump\"}},"
    "{\"name\": \"fire\", \"type\": \"button\", \"applied\": {\"call\": true}}]}]},"
    "\"scenes\": {\"/Game/Maps/Other\": \"other\"},"
    "\"audio\": {\"cues\": [{\"id\": \"step\", \"role\": \"gameplay\", \"alternatives\": []}], \"visuals\": []}}";

}  // namespace

TEST_CASE("a performance session writes its file from the host's clock and map") {
  FakeHost host;
  host.map = "/Game/Maps/Main";
  host.counters["memory_physical"] = 4096;
  Logged log;
  Backend backend(host, "{\"scenes\": {\"/Game/Maps/Main\": \"main\"}, \"name\": \"Run\"}", false, log.Sink());
  CHECK(backend.Start("").empty());
  CHECK(backend.recorder().Running());
  Run(backend, host, 5, 16667);
  CHECK(backend.Stop().empty());
  CHECK_FALSE(backend.recorder().Running());
  const std::vector<std::string> files = Files(host.folder + "/ShipCheck", ".perf-capture.json");
  REQUIRE(files.size() == 1);
  CHECK(Has(files[0], "session-20261223T120000-001"));
  const std::string text = Slurp(files[0]);
  CHECK(Has(text, "\"memoryBytes\""));
  CHECK_FALSE(Has(text, "drawCalls"));
  CHECK(Has(text, "\"main\""));
  CHECK(Has(text, "unreal 5.9.0"));
  CHECK_FALSE(Has(text, host.folder));
  CHECK_FALSE(Has(text, "20261223"));  // the stamp is a file name, never file content
  CHECK(log.Has("wrote session-"));
}

TEST_CASE("a frame is the clock between two ends of frame, not an engine delta") {
  FakeHost host;
  Logged log;
  Backend backend(host, "", false, log.Sink());
  REQUIRE(backend.Start("").empty());
  backend.Frame(1000000);
  backend.Frame(1016667);
  backend.Frame(1100000);
  backend.Stop();
  const std::string text = Slurp(Files(host.folder + "/ShipCheck", ".perf-capture.json").at(0));
  CHECK(Has(text, "16667"));
  CHECK(Has(text, "83333"));
}

TEST_CASE("a refused start leaves no folder behind") {
  FakeHost host;
  Logged log;
  Backend backend(host, "", false, log.Sink());
  CHECK(StartsWith(backend.Start("{\"folder\": \"refused-stem\", \"stem\": 5}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"folder\": \"refused-name\", \"session_name\": 5}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"folder\": \"refused-audio\", \"audio\": 5}").at(0), "exporter.config_invalid:"));
  CHECK_FALSE(std::filesystem::exists(host.folder + "/refused-stem"));
  CHECK_FALSE(std::filesystem::exists(host.folder + "/refused-name"));
  CHECK_FALSE(std::filesystem::exists(host.folder + "/refused-audio"));
}

TEST_CASE("e55: a folder with a null character is refused and no other folder is made") {
  // The file system stops at the null character: "sub" would be created and written into.
  FakeHost host;
  Logged log;
  Backend backend(host, "", false, log.Sink());
  const std::vector<std::string> said = backend.Start("{\"folder\": \"sub\\u0000x\"}");
  REQUIRE(said.size() == 1);
  CHECK(StartsWith(said.at(0), "exporter.destination_refused:"));
  CHECK_FALSE(backend.recorder().Running());
  CHECK_FALSE(std::filesystem::exists(host.folder + "/sub"));
}

TEST_CASE("a release build starts nothing without the explicit allow") {
  FakeHost host;
  host.debug = false;
  Logged log;
  const std::vector<std::string> blocked = Backend(host, "", false, log.Sink()).Start("");
  REQUIRE(blocked.size() == 1);
  CHECK(StartsWith(blocked[0], "exporter.capture_release_blocked:"));
  Backend allowed(host, "", true, log.Sink());
  CHECK(allowed.Start("").empty());
  allowed.Stop();
}

TEST_CASE("a wrong option, a folder outside the data folder and a second start are refused") {
  FakeHost host;
  Logged log;
  Backend backend(host, "", false, log.Sink());
  CHECK(StartsWith(backend.Start("{\"surprise\": 1}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"kinds\": [\"video\"]}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"kinds\": \"performance\"}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"kinds\": [5]}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"kinds\": [\"input\", \"input\"]}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"max_segments\": 0}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"max_segments\": \"2\"}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"kinds\": [\"stability\"], \"stability\": {\"nope\": 1}}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"folder\": 4}").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("[1]").at(0), "exporter.config_invalid:"));
  CHECK(StartsWith(backend.Start("{\"folder\": \"../x\"}").at(0), "exporter.destination_refused:"));
  CHECK(backend.Start("{\"folder\": \"sub/ok\"}").empty());
  CHECK(StartsWith(backend.Start("").at(0), "exporter.capture_already_running:"));
  CHECK(std::filesystem::exists(host.folder + "/sub/ok"));
  backend.Stop();
}

TEST_CASE("a settings text that is not an object is refused with the name of the setting") {
  FakeHost host;
  Logged log;
  Backend backend(host, "{bad", false, log.Sink());
  const std::vector<std::string> said = backend.Start("");
  REQUIRE(said.size() == 1);
  CHECK(StartsWith(said[0], "exporter.config_invalid:"));
  CHECK(Has(said[0], "captureJson"));
  CHECK(log.Has("shipcheck: exporter.config_invalid"));
}

TEST_CASE("all four captures run in one session and start all or nothing") {
  FakeHost host;
  host.counters["memory_physical"] = 1000000;
  host.applied["Jump"] = 1.0;
  Logged log;
  Backend backend(host, kAllKinds, false, log.Sink());
  REQUIRE(backend.Start("").empty());
  CHECK(backend.recorder().Kinds().size() == 4);
  host.time = 1000;
  Run(backend, host, 4, 100000);
  backend.recorder().Counter("mine", 7);
  CHECK(backend.recorder().Cue(host.time, "step", 0));
  CHECK_FALSE(backend.recorder().Cue(host.time, "missing", 0));
  CHECK_FALSE(backend.recorder().Visual(host.time, "none", 0));
  host.time += 1000;
  CHECK(backend.recorder().RecordApplied(host.time, "kb", "fire", 1.0));
  CHECK_FALSE(backend.recorder().InputValue(host.time, "kb", "nope", 1.0));
  CHECK(backend.recorder().InputValue(host.time, "kb", "jump", 1.0));
  CHECK(backend.recorder().MarkScene(host.time, "/Game/Maps/Other"));
  Run(backend, host, 3, 100000);
  backend.Stop();
  const std::string folder = host.folder + "/ShipCheck";
  for (const char* suffix : {".perf-capture.json", ".session-stability.json", ".input-sequence.json", ".audio-cues.json"}) CHECK(Files(folder, suffix).size() == 1);
  CHECK(Files(folder, ".shipcheck-spool").empty());
  const std::string input = Slurp(Files(folder, ".input-sequence.json").at(0));
  CHECK(Has(input, "\"applied\""));
  const std::string stability = Slurp(Files(folder, ".session-stability.json").at(0));
  CHECK(Has(stability, "\"mine\""));
  CHECK(Has(stability, "\"mem\""));
  // A bad capture refuses the whole start and leaves nothing running.
  FakeHost other;
  Backend second(other, "{\"kinds\": [\"performance\", \"audio\"]}", false, log.Sink());
  CHECK(StartsWith(second.Start("").at(0), "exporter.config_invalid:"));
  CHECK_FALSE(second.recorder().Running());
  CHECK_FALSE(second.recorder().Started());
}

TEST_CASE("a counter nobody can read is a dropped sample and never a made-up number") {
  FakeHost host;
  host.counters.clear();  // no memory_physical answer: -1
  Logged log;
  Backend backend(host, kAllKinds, false, log.Sink());
  REQUIRE(backend.Start("").empty());
  Run(backend, host, 6, 100000);
  const std::vector<std::string> said = backend.Stop();
  bool dropped = false;
  for (const std::string& line : said) dropped = dropped || StartsWith(line, "exporter.sample_dropped");
  CHECK(dropped);
}

TEST_CASE("applied values come from the host and a button is read as pressed or not") {
  FakeHost host;
  Logged log;
  const char* settings =
      "{\"kinds\": [\"input\"], \"input\": {\"devices\": [{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": ["
      "{\"name\": \"fire\", \"type\": \"button\", \"applied\": {\"action\": \"Fire\"}},"
      "{\"name\": \"move\", \"type\": \"trigger\", \"applied\": {\"action\": \"Move\"}},"
      "{\"name\": \"strafe\", \"type\": \"axis\", \"applied\": {\"negative\": \"Left\", \"positive\": \"Right\"}}]}]}}";
  Backend backend(host, settings, false, log.Sink());
  REQUIRE(backend.Start("").empty());
  host.applied["Fire"] = 0.25;
  host.applied["Move"] = 0.5;
  host.applied["Left"] = 0.5;
  host.applied["Right"] = 1.0;
  Run(backend, host, 3, 10000);
  host.applied["Fire"] = 0.0;
  host.applied["Move"] = 0.0;
  host.applied["Left"] = 1.0;
  host.applied["Right"] = 0.5;
  Run(backend, host, 2, 10000);
  backend.Stop();
  const std::string input = Slurp(Files(host.folder + "/ShipCheck", ".input-sequence.json").at(0));
  CHECK(Has(input, "\"applied\""));
  CHECK(Has(input, ",-0.5]"));
  CHECK(Has(input, ",0.5]"));
}

TEST_CASE("an input source needs a host that can see raw input") {
  FakeHost host;
  host.raw = false;
  Logged log;
  const char* settings =
      "{\"kinds\": [\"input\"], \"input\": {\"devices\": [{\"id\": \"kb\", \"kind\": \"keyboard\", \"controls\": ["
      "{\"name\": \"jump\", \"type\": \"button\", \"source\": {\"key\": 8}}]}]}}";
  const std::vector<std::string> said = Backend(host, settings, false, log.Sink()).Start("");
  REQUIRE(said.size() == 1);
  CHECK(StartsWith(said[0], "exporter.input_mapping_invalid:"));
}

TEST_CASE("raw keys, buttons and axes reach the capture through the key table") {
  FakeHost host;
  Logged log;
  std::string which;
  int space = 0;
  int axis = 0;
  int button = 0;
  REQUIRE(Tables::KeySource("SpaceBar", which, space));
  CHECK(which == "key");
  REQUIRE(Tables::KeySource("Gamepad_LeftX", which, axis));
  CHECK(which == "pad_axis");
  REQUIRE(Tables::KeySource("Gamepad_FaceButton_Bottom", which, button));
  CHECK(which == "pad_button");
  const std::string settings =
      "{\"kinds\": [\"input\"], \"input\": {\"devices\": ["
      "{\"id\": \"kb\", \"kind\": \"keyboard\", \"controls\": [{\"name\": \"jump\", \"type\": \"button\", \"source\": {\"key\": " + std::to_string(space) + "}}]},"
      "{\"id\": \"pad\", \"kind\": \"gamepad\", \"controls\": ["
      "{\"name\": \"a\", \"type\": \"button\", \"source\": {\"pad_button\": " + std::to_string(button) + "}},"
      "{\"name\": \"lx\", \"type\": \"axis\", \"source\": {\"pad_axis\": " + std::to_string(axis) + "}}]}]}}";
  Backend backend(host, settings, false, log.Sink());
  REQUIRE(backend.Start("").empty());
  Recorder& recorder = backend.recorder();
  CHECK(recorder.RawKey(1000, "SpaceBar", -1, true));
  CHECK(recorder.RawKey(2000, "SpaceBar", -1, false));
  CHECK_FALSE(recorder.RawKey(3000, "Q", -1, true));             // a key nothing of the mapping names
  CHECK_FALSE(recorder.RawKey(3000, "NotAKeyAtAll", -1, true));  // a key the exporter does not offer
  CHECK_FALSE(recorder.RawKey(3000, "Gamepad_LeftX", 0, true));  // an axis is moved, not pressed
  CHECK_FALSE(recorder.RawAxis(3000, "SpaceBar", -1, 1.0));      // a button is pressed, not moved
  CHECK(recorder.RawKey(4000, "Gamepad_FaceButton_Bottom", 0, true));
  CHECK(recorder.RawAxis(5000, "Gamepad_LeftX", 1, 0.5));
  CHECK(recorder.RawAxis(6000, "Gamepad_LeftX", -1, -1.0));
  backend.Stop();
  const std::string input = Slurp(Files(host.folder + "/ShipCheck", ".input-sequence.json").at(0));
  CHECK(Has(input, ",0.5]"));
  CHECK(Has(input, ",-1]"));
}

TEST_CASE("calls do nothing when no capture runs and a stop with no session says nothing") {
  FakeHost host;
  Logged log;
  Backend backend(host, "", false, log.Sink());
  Recorder& recorder = backend.recorder();
  CHECK_FALSE(recorder.Cue(0, "a", 0));
  CHECK_FALSE(recorder.Visual(0, "a", 0));
  CHECK_FALSE(recorder.InputValue(0, "a", "b", 1.0));
  CHECK_FALSE(recorder.RecordApplied(0, "a", "b", 1.0));
  CHECK_FALSE(recorder.MarkScene(0, "/Game/x"));
  CHECK_FALSE(recorder.RawKey(0, "SpaceBar", -1, true));
  CHECK_FALSE(recorder.Frame(10));
  recorder.NoteQueueFull(3);
  backend.Frame(10);
  CHECK(backend.Stop().empty());
  CHECK(log.lines.empty());
}

TEST_CASE("the queue's dropped count is noted in the first capture, never silent") {
  FakeHost host;
  Logged log;
  Backend backend(host, "", false, log.Sink());
  REQUIRE(backend.Start("").empty());
  backend.NoteDropped(0);
  backend.NoteDropped(5);
  Run(backend, host, 2, 16667);
  const std::vector<std::string> said = backend.Stop();
  bool noted = false;
  for (const std::string& line : said) noted = noted || (StartsWith(line, "exporter.event_dropped") && Has(line, "queue_full"));
  CHECK(noted);
}

TEST_CASE("a segment cap is passed to the capture") {
  FakeHost host;
  Logged log;
  Backend backend(host, "{\"max_segments\": 1}", false, log.Sink());
  REQUIRE(backend.Start("").empty());
  CHECK(backend.recorder().perf.session.maxSegments == 1);
  Run(backend, host, 10, 16667);
  backend.Stop();
  CHECK(Files(host.folder + "/ShipCheck", ".perf-capture.json").size() == 1);
}

TEST_CASE("Apply runs every kind of call the game can queue") {
  FakeHost host;
  host.counters["memory_physical"] = 1000;
  host.applied["Jump"] = 1.0;
  Logged log;
  Backend backend(host, "", false, log.Sink());
  Call start;
  start.kind = Call::Kind::Start;
  start.a = kAllKinds;
  backend.Apply(start);
  REQUIRE(backend.recorder().Started());
  Call call;
  call.t = 5000;
  call.kind = Call::Kind::Cue;
  call.a = "step";
  backend.Apply(call);
  call.kind = Call::Kind::Visual;
  call.a = "none";
  backend.Apply(call);
  call.kind = Call::Kind::Counter;
  call.a = "mine";
  call.value = 9;
  backend.Apply(call);
  call.kind = Call::Kind::Input;
  call.a = "kb";
  call.b = "jump";
  call.real = 1.0;
  backend.Apply(call);
  call.kind = Call::Kind::Applied;
  call.b = "fire";
  backend.Apply(call);
  call.kind = Call::Kind::Scene;
  call.a = "/Game/Maps/Two";
  backend.Apply(call);
  Run(backend, host, 5, 100000);
  Call stop;
  stop.kind = Call::Kind::Stop;
  backend.Apply(stop);
  CHECK_FALSE(backend.recorder().Started());
  CHECK(Files(host.folder + "/ShipCheck", ".audio-cues.json").size() == 1);
  CHECK(log.Has("file(s) written"));
}

TEST_CASE("the switch starts a session with its own options over the settings") {
  FakeHost host;
  Logged log;
  Backend backend(host, "{\"folder\": \"settings\"}", false, log.Sink());
  CHECK(backend.Boot("Game.exe -ShipCheckCapture -ShipCheckOut=sw -ShipCheckSession=run1 -ShipCheckMaxSegments=2 -ShipCheckKinds=performance", false));
  Run(backend, host, 3, 16667);
  backend.Stop();
  CHECK(Files(host.folder + "/sw", "run1-001.perf-capture.json").size() == 1);
  CHECK_FALSE(std::filesystem::exists(host.folder + "/settings"));
  CHECK(backend.recorder().perf.session.maxSegments == 2);
}

TEST_CASE("a quoted switch value keeps its space and a mistyped switch starts nothing") {
  FakeHost host;
  Logged log;
  Backend typo(host, "", false, log.Sink());
  CHECK_FALSE(typo.Boot("Game -ShipCheckCaptur", false));
  CHECK_FALSE(typo.recorder().Started());
  CHECK(log.Has("exporter.switch_invalid"));
  Backend wrongKind(host, "", false, log.Sink());
  CHECK_FALSE(wrongKind.Boot("Game -ShipCheckCapture -ShipCheckKinds=video", false));
  Backend quoted(host, "", false, log.Sink());
  CHECK(quoted.Boot("Game -ShipCheckCapture \"-ShipCheckOut=two words\"", false));
  quoted.Stop();
  CHECK(std::filesystem::exists(host.folder + "/two words"));
}

TEST_CASE("without a switch the start follows the autostart setting alone") {
  FakeHost host;
  Logged log;
  Backend off(host, "", false, log.Sink());
  CHECK_FALSE(off.Boot("Game -log", false));
  CHECK(log.lines.empty());
  CHECK_FALSE(off.recorder().Started());
  Backend on(host, "", false, log.Sink());
  CHECK(on.Boot("Game -log", true));
  on.Stop();
}

TEST_CASE("a Shipping build with no opt-in starts nothing, with a switch and with autostart") {
  FakeHost host;
  host.debug = false;
  Logged log;
  Backend backend(host, "", false, log.Sink());
  CHECK_FALSE(backend.Boot("Game -ShipCheckCapture", true));
  CHECK(log.Has("exporter.capture_release_blocked"));
  CHECK_FALSE(backend.recorder().Started());
  CHECK_FALSE(std::filesystem::exists(host.folder + "/ShipCheck"));
  Backend allowed(host, "", true, log.Sink());
  CHECK(allowed.Boot("Game -ShipCheckCapture", false));
  allowed.Stop();
}
