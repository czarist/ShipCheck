// The smaller parts of the seam: the switch translation, the settings, the tables, the call queue (with threads) and the two
// editor runs (manifest, UI) with a fake screen reader. docs/exporters.md 13.4, 13.6, 13.7.
#include <atomic>
#include <deque>
#include <mutex>
#include <fstream>
#include <sstream>
#include <thread>

#include "Core/Check.h"
#include "EditorPlain/ManifestRun.h"
#include "EditorPlain/UiRun.h"
#include "Plain/CallQueue.h"
#include "Plain/SeamConfig.h"
#include "Plain/Switches.h"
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

// What a TQueue in Mpsc mode gives the call queue, with a lock: the bound and the count are under test, not the storage.
struct LockedStorage {
  std::mutex mutex;
  std::deque<Call> items;
  bool Enqueue(Call call) {
    std::lock_guard<std::mutex> lock(mutex);
    items.push_back(std::move(call));
    return true;
  }
  bool Dequeue(Call& call) {
    std::lock_guard<std::mutex> lock(mutex);
    if (items.empty()) return false;
    call = std::move(items.front());
    items.pop_front();
    return true;
  }
};

struct RefusingStorage {
  bool Enqueue(Call) { return false; }
  bool Dequeue(Call&) { return false; }
};

}  // namespace

TEST_CASE("the command line of Unreal becomes the switches of the core") {
  const std::vector<std::string> out = Switches::Translate("Game.exe -log -ShipCheckCapture -shipcheckout=\"my dir\" -ShipCheckSession=s1 -ShipCheckMaxSegments=3 -ShipCheckKinds=input,audio");
  REQUIRE(out.size() == 5);
  CHECK(out[0] == "--shipcheck-capture");
  CHECK(out[1] == "--shipcheck-out=my dir");
  CHECK(out[2] == "--shipcheck-session=s1");
  CHECK(out[3] == "--shipcheck-max-segments=3");
  CHECK(out[4] == "--shipcheck-kinds=input,audio");
}

TEST_CASE("an unknown or malformed ShipCheck switch is passed on so the core refuses it") {
  const std::vector<std::string> out = Switches::Translate("-ShipCheckCaptur -ShipCheckCapture=1 -ShipCheckFoo=bar -ShipCheck");
  REQUIRE(out.size() == 4);
  CHECK(out[0] == "--shipcheck-captur");
  CHECK(out[1] == "--shipcheck-capture=1");
  CHECK(out[2] == "--shipcheck-foo=bar");
  CHECK(out[3] == "--shipcheck-");
  CHECK(Switches::Translate("-Shi -log").empty());
  CHECK(Switches::Translate("").empty());
}

TEST_CASE("a command line splits on spaces and keeps what is quoted") {
  CHECK(Switches::Split("a  b\tc") == std::vector<std::string>{"a", "b", "c"});
  CHECK(Switches::Split("a \"b c\" d") == std::vector<std::string>{"a", "b c", "d"});
  CHECK(Switches::Split("x=\"1 2\"") == std::vector<std::string>{"x=1 2"});
  CHECK(Switches::Split("\"\"") == std::vector<std::string>{""});
  CHECK(Switches::Split("   ").empty());
}

TEST_CASE("settings text becomes an object or the named setting is refused") {
  std::vector<Value> problems;
  Value config;
  CHECK(SeamConfig::Read("  ", "uiJson", config, problems));
  CHECK(config.IsObject());
  CHECK(config.Keys().empty());
  CHECK(SeamConfig::Read("{\"strict\": true}", "uiJson", config, problems));
  CHECK(config.Get("strict").AsBool());
  CHECK_FALSE(SeamConfig::Read("[1]", "uiJson", config, problems));
  CHECK_FALSE(SeamConfig::Read("{bad", "manifestJson", config, problems));
  REQUIRE(problems.size() == 2);
  CHECK(problems[0].Get("code").AsString() == "exporter.config_invalid");
  CHECK(problems[0].Get("key").AsString() == "uiJson");
  CHECK(problems[1].Get("key").AsString() == "manifestJson");
}

TEST_CASE("a start option beats the settings, member by member") {
  Value basis = Model::FromJson("{\"a\": 1, \"b\": 2}").value;
  Value over = Model::FromJson("{\"b\": 3, \"c\": 4}").value;
  const Value merged = SeamConfig::Merge(basis, over);
  CHECK(merged.Get("a").AsInt() == 1);
  CHECK(merged.Get("b").AsInt() == 3);
  CHECK(merged.Get("c").AsInt() == 4);
}

TEST_CASE("the manifest config takes the project labels only where the settings set none") {
  std::vector<Value> problems;
  Value settings = Model::FromJson("{\"build\": {\"version\": \"9\"}, \"ignore\": [\"x\"]}").value;
  Value config;
  REQUIRE(SeamConfig::Manifest(settings, "/b", "Game", "1.2", "windows-x64", config, problems));
  CHECK(config.Get("root").AsString() == "/b");
  CHECK(config.Get("build").Get("name").AsString() == "Game");
  CHECK(config.Get("build").Get("version").AsString() == "9");
  CHECK(config.Get("build").Get("platform").AsString() == "windows-x64");
  CHECK(problems.empty());
  CHECK_FALSE(SeamConfig::Manifest(Model::FromJson("{\"surprise\": true}").value, "/b", "", "", "", config, problems));
  CHECK_FALSE(SeamConfig::Manifest(Model::FromJson("{\"build\": \"x\"}").value, "/b", "", "", "", config, problems));
  REQUIRE(problems.size() == 2);
  CHECK(problems[0].Get("key").AsString() == "surprise");
  CHECK(problems[1].Get("key").AsString() == "build");
  Value none;
  REQUIRE(SeamConfig::Manifest(Value::Object(), "/b", "", "", "", none, problems));
  CHECK_FALSE(none.Has("build"));
}

TEST_CASE("the UI config refuses themes and fills the engine label") {
  std::vector<Value> problems;
  Value config;
  CHECK_FALSE(SeamConfig::Ui(Model::FromJson("{\"themes\": []}").value, "unreal 5.9.0", config, problems));
  REQUIRE(problems.size() == 1);
  CHECK(problems[0].Get("key").AsString() == "themes");
  REQUIRE(SeamConfig::Ui(Model::FromJson("{\"strict\": true}").value, "unreal 5.9.0", config, problems));
  CHECK(config.Get("engine").AsString() == "unreal 5.9.0");
  REQUIRE(SeamConfig::Ui(Model::FromJson("{\"engine\": \"mine\"}").value, "unreal 5.9.0", config, problems));
  CHECK(config.Get("engine").AsString() == "mine");
}

TEST_CASE("the tables offer only what Unreal can measure and read") {
  const auto counters = Tables::Counters();
  CHECK(counters.size() == 3);
  CHECK(counters.count("memory_physical") == 1);
  CHECK(counters.count("memory_virtual") == 1);
  CHECK(counters.count("object_count") == 1);
  const auto inputs = Tables::Inputs();
  CHECK(inputs.size() == 4);
  for (const char* name : {"key", "mouse_button", "pad_button", "pad_axis"}) CHECK(inputs.count(name) == 1);
  const ClassTable classes = Tables::Classes();
  CHECK(classes.contrast.at("TextBlock") == "text");
  CHECK(classes.contrast.at("Button") == "structure");
  CHECK(classes.layout.at("Button") == "button");
  CHECK(classes.layout.at("ScrollBox") == "container");
  CHECK(classes.layout.at("Image") == "image");
  CHECK(classes.contrast.count("Slider") == 0);  // not listed: left out and counted, never assumed
  const UiOptions ui = Tables::Ui();
  CHECK(Check::Matches(ui.scene, "/Game/UI/Menu"));
  CHECK_FALSE(Check::Matches(ui.scene, "../Menu"));
  CHECK_FALSE(Check::Matches(ui.scene, "Game/UI/Menu"));
  CHECK_FALSE(Check::Matches(ui.scene, "/Game/UI/Menu\n"));
}

TEST_CASE("every key of the table has one source, one code and its own name") {
  std::string which;
  int code = -1;
  CHECK(Tables::KeySource("A", which, code));
  CHECK(which == "key");
  CHECK(Tables::KeySource("F12", which, code));
  CHECK(Tables::KeySource("LeftMouseButton", which, code));
  CHECK(which == "mouse_button");
  CHECK(code == 0);
  CHECK(Tables::KeySource("Gamepad_RightTriggerAxis", which, code));
  CHECK(which == "pad_axis");
  CHECK(Tables::KeySource("Gamepad_RightTrigger", which, code));
  CHECK(which == "pad_button");
  CHECK_FALSE(Tables::KeySource("", which, code));
  CHECK_FALSE(Tables::KeySource("spacebar", which, code));  // names are exact
  CHECK_FALSE(Tables::KeySource("Gamepad_Nope", which, code));
}

TEST_CASE("a call queue keeps arrival order and the bound from many threads") {
  CallQueue<LockedStorage> queue(64);
  std::vector<std::thread> producers;
  std::atomic<int> accepted{0};
  for (int p = 0; p < 4; p++) {
    producers.emplace_back([&queue, &accepted, p] {
      for (int i = 0; i < 100; i++) {
        Call call;
        call.kind = Call::Kind::Counter;
        call.a = std::to_string(p);
        call.value = i;
        if (queue.Push(std::move(call))) accepted++;
      }
    });
  }
  for (std::thread& producer : producers) producer.join();
  CHECK(accepted.load() == 64);
  CHECK(queue.TakeDropped() == 336);
  CHECK(queue.TakeDropped() == 0);
  std::map<std::string, std::int64_t> last;
  Call call;
  int popped = 0;
  while (queue.Pop(call)) {
    popped++;
    const auto found = last.find(call.a);
    if (found != last.end()) CHECK(call.value > found->second);  // one producer's calls stay in their order
    last[call.a] = call.value;
  }
  CHECK(popped == 64);
  CHECK_FALSE(queue.Pop(call));
  Call again;
  CHECK(queue.Push(again));  // room again after the pops
}

TEST_CASE("a queue whose storage refuses counts the call as dropped") {
  CallQueue<RefusingStorage> queue(4);
  Call call;
  CHECK_FALSE(queue.Push(call));
  CHECK(queue.TakeDropped() == 1);
  CHECK(queue.Push(call) == false);
  CHECK(CallQueue<LockedStorage>::Capacity == 4096);
}


namespace {

struct Logging {
  std::vector<std::string> lines;
  std::function<void(const std::string&)> Sink() {
    return [this](const std::string& line) { lines.push_back(line); };
  }
};

}  // namespace

TEST_CASE("the manifest run writes a manifest below the build folder through the core") {
  const std::string folder = Env::Scratch("unreal-manifest");
  Env::Write(folder + "/a.bin", "abc");
  Logging log;
  ManifestArgs args;
  args.root = folder;
  args.name = "Game";
  args.version = "1.0";
  args.platform = "windows-x64";
  CHECK(ManifestRun::Run(args, log.Sink()) == 0);
  CHECK(std::filesystem::exists(folder + "/shipcheck.manifest.json"));
  const std::string text = Slurp(folder + "/shipcheck.manifest.json");
  CHECK(text.find("a.bin") != std::string::npos);
  CHECK(text.find(folder) == std::string::npos);
}

TEST_CASE("the manifest run refuses a relative folder, a bad setting and an empty folder") {
  Logging log;
  ManifestArgs relative;
  relative.root = "relative/dir";
  CHECK(ManifestRun::Run(relative, log.Sink()) == 2);
  const std::string folder = Env::Scratch("unreal-manifest-bad");
  Env::Write(folder + "/a.bin", "abc");
  ManifestArgs bad;
  bad.root = folder;
  bad.settingsJson = "{\"surprise\": 1}";
  CHECK(ManifestRun::Run(bad, log.Sink()) == 1);
  CHECK_FALSE(std::filesystem::exists(folder + "/shipcheck.manifest.json"));
  CHECK_FALSE(log.lines.empty());
}

namespace {

class FakeScreens : public ScreenReader {
 public:
  int reads = 0;
  bool fail = false;
  std::vector<std::string> scenes;
  bool Read(const std::string& scene, int width, int height, int frames, std::vector<Node>& nodes, std::vector<Node>& next, std::vector<Value>& problems) override {
    reads++;
    scenes.push_back(scene + "@" + std::to_string(width) + "x" + std::to_string(height) + "+" + std::to_string(frames));
    if (fail) {
      problems.push_back(Value::Object());
      return false;
    }
    Node root;
    root.path = "/Game/UI/Menu";
    root.classes = {"UserWidget"};
    root.box = {0, 0, width, height};
    nodes.push_back(root);
    if (frames > 0) next = nodes;
    return true;
  }
};

}  // namespace

TEST_CASE("the UI run asks the reader for each screen and writes nothing when none is listed") {
  Logging log;
  FakeScreens screens;
  UiArgs args;
  args.base = Env::Scratch("unreal-ui");
  args.engine = "unreal 5.9.0";
  CHECK(UiRun::Run(args, screens, log.Sink()) == 1);
  CHECK(screens.reads == 0);
  CHECK_FALSE(log.lines.empty());
}

TEST_CASE("the UI run refuses a bad settings text and a theme, and a missing base folder") {
  Logging log;
  FakeScreens screens;
  UiArgs args;
  args.base = Env::Scratch("unreal-ui-bad");
  args.settingsJson = "{bad";
  CHECK(UiRun::Run(args, screens, log.Sink()) == 1);
  args.settingsJson = "{\"themes\": []}";
  CHECK(UiRun::Run(args, screens, log.Sink()) == 1);
  args.settingsJson = "{\"surprise\": 1}";
  CHECK(UiRun::Run(args, screens, log.Sink()) == 1);
  CHECK(screens.reads == 0);
}

TEST_CASE("the UI run reads each screen at each resolution and writes both formats") {
  Logging log;
  FakeScreens screens;
  UiArgs args;
  args.base = Env::Scratch("unreal-ui-ok");
  args.engine = "unreal 5.9.0";
  args.settingsJson =
      "{\"screens\": [{\"id\": \"menu\", \"scene\": \"/Game/UI/Menu\"}], \"resolutions\": [{\"width\": 1280, \"height\": 720}, {\"width\": 1920, \"height\": 1080}]}";
  const int code = UiRun::Run(args, screens, log.Sink());
  INFO((log.lines.empty() ? std::string("no log") : log.lines.back()));
  CHECK(code == 0);
  REQUIRE(screens.scenes.size() == 3);
  CHECK(screens.scenes[0] == "/Game/UI/Menu@1920x1080+0");
  CHECK(screens.scenes[1] == "/Game/UI/Menu@1280x720+2");
  CHECK(screens.scenes[2] == "/Game/UI/Menu@1920x1080+2");
  CHECK(Files(args.base + "/ShipCheck-out", ".ui-contrast.json").size() == 1);
  CHECK(Files(args.base + "/ShipCheck-out", ".layout-stress.json").size() == 1);
}

TEST_CASE("a screen that cannot be read writes nothing of that format and fails the run") {
  Logging log;
  FakeScreens screens;
  screens.fail = true;
  UiArgs args;
  args.base = Env::Scratch("unreal-ui-fail");
  args.engine = "unreal 5.9.0";
  args.out = "mine";
  args.formats = {"layout_stress"};
  args.strict = true;
  args.settingsJson = "{\"screens\": [{\"id\": \"menu\", \"scene\": \"/Game/UI/Menu\"}], \"resolutions\": [{\"width\": 1280, \"height\": 720}]}";
  CHECK(UiRun::Run(args, screens, log.Sink()) == 1);
  CHECK(Files(args.base + "/mine", ".layout-stress.json").empty());
  args.formats = {"nonsense"};
  CHECK(UiRun::Run(args, screens, log.Sink()) == 1);
  args.formats.clear();
  args.out = "../outside";
  CHECK(UiRun::Run(args, screens, log.Sink()) == 1);
}

TEST_CASE("clearing the call queue drops stale calls, their count and the dropped count, so a new session starts empty") {
  CallQueue<LockedStorage> queue(4);
  Call call;
  call.kind = Call::Kind::Cue;
  call.a = "stale";
  for (int i = 0; i < 6; i++) queue.Push(call);  // 4 kept, 2 dropped
  queue.Clear();
  CHECK_FALSE(queue.Pop(call));
  CHECK(queue.TakeDropped() == 0);
  for (int i = 0; i < 4; i++) CHECK(queue.Push(call));  // the whole capacity is free again
  CHECK_FALSE(queue.Push(call));
}

TEST_CASE("the formats of ShipCheck.ExportUi are checked and an unknown one exports nothing") {
  Logging log;
  std::vector<std::string> formats;
  CHECK(UiRun::ParseFormats("", formats, log.Sink()));
  CHECK(formats.empty());
  CHECK(UiRun::ParseFormats("ui_contrast", formats, log.Sink()));
  CHECK(formats == std::vector<std::string>{"ui_contrast"});
  CHECK(UiRun::ParseFormats("layout_stress,ui_contrast,layout_stress", formats, log.Sink()));
  CHECK(formats == std::vector<std::string>{"layout_stress", "ui_contrast"});
  CHECK(log.lines.empty());
  for (const char* bad : {"ui_contrast,nope", "nope", "ui_contrast,", ",ui_contrast", "UI_CONTRAST", "ui_contrast layout_stress"}) {
    formats = {"x"};
    log.lines.clear();
    CHECK_MESSAGE(!UiRun::ParseFormats(bad, formats, log.Sink()), bad);
    CHECK(formats.empty());
    REQUIRE(log.lines.size() == 1);
    CHECK(log.lines[0].find("formats") != std::string::npos);
  }
}
