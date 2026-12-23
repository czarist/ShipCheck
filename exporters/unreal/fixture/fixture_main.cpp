// The SCRIPTED fixture of the Unreal exporter (E24, docs/exporters.md 13.7, EX-37). Test-only C++, built in the image by
// tools/fixture.sh; it ships in no package.
//
//   fixture <out> <conformance> <godot fixture project> <this fixture folder>
//
// No Unreal Engine takes part. The play sessions are the rows of the conformance models (the same rows the Godot fixture
// replays), fed one at a time to the core's captures with a synthetic clock; the manifest is the core's builder run over the
// Starfall build folder through the editor module's own `ManifestRun`; the UI files come from a hand-written scene
// description (scenes.json) handed to the editor module's own `UiRun` through a reader that serves it. So the core, the
// captures, the writers and the editor module's plain glue are exercised, and nothing says the seam produces these inputs
// from real Unreal data: a green round trip proves nothing about Unreal.
//
// After writing, the program checks what the document promises, and exits 1 with the reason when any check fails:
//   - every non-UI file equals the conformance sample byte for byte once its `x-exporter` line is taken out (which is the
//     Godot 4.8 fixture's file, so the non-UI output is the same as the Godot fixture's apart from the signature);
//   - the manifest equals docs/manifest.md 8.2 as parsed content, apart from `x-exporter`;
//   - the contrast screens main_menu, hud and settings equal the broken sample of docs/ui-contrast.md 8.4 element for element;
//   - the contrast file (all four screens) and the layout file equal committed copies of the Godot 4.8 fixture's files (godot48/)
//     as content, apart from the signature, the engine label and the contrast export name;
//   - the file counts of the UI expectations;
//   - the non-UI expectations equal the Godot 4.8 ones, member for member (the UI ones differ only in their `note`).
// Exit 0 every file written and every check passed, 1 a failure, 2 a wrong argument.

#include <algorithm>
#include <array>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

#include "Core/Capture/AudioCapture.h"
#include "Core/Capture/InputCapture.h"
#include "Core/Capture/PerfCapture.h"
#include "Core/Capture/StabilityCapture.h"
#include "Core/Model.h"
#include "Core/Ui/Colour.h"
#include "Core/Ui/Node.h"
#include "EditorPlain/ManifestRun.h"
#include "EditorPlain/UiRun.h"
#include "Plain/Tables.h"

namespace fs = std::filesystem;
using namespace shipcheck::exporters;  // NOLINT: a test program

namespace {

std::vector<std::string> failures;

void Fail(const std::string& text) {
  failures.push_back(text);
  std::cerr << "fixture: " << text << "\n";
}

std::string Slurp(const std::string& path) {
  std::ifstream file(path, std::ios::binary);
  std::ostringstream text;
  text << file.rdbuf();
  return text.str();
}

Value Json(const std::string& path) {
  const Model::Parsed parsed = Model::FromJson(Slurp(path));
  if (!parsed.ok) {
    Fail(path + " is not readable JSON (line " + std::to_string(parsed.line) + ")");
    return Value::Object();
  }
  return parsed.value;
}

void MakeFolder(const std::string& path) { fs::create_directories(path); }

Value Base(const std::string& folder, const std::string& stem) {
  Value config = Value::Object();
  config.Set("requested", Value::Bool(true));
  config.Set("debug_build", Value::Bool(true));
  config.Set("folder", Value::String(folder));
  config.Set("stem", Value::String(stem));
  return config;
}

// A capture's end: no file or a counted note is a failure of the fixture.
void Done(const std::string& label, const Summary& summary) {
  if (summary.state == "failed" || summary.files.empty()) Fail(label + " capture wrote no file (state " + summary.state + ")");
  if (!summary.notes.empty()) Fail(label + " capture counted a note: a row was dropped");
}

void Performance(const std::string& conformance, const std::string& folder) {
  const Value model = Json(conformance + "/performance-budget/broken.model.json");
  Value table = Value::Object();
  for (std::size_t i = 0; i < model.Get("scenes").Size(); i++) {
    const std::string id = model.Get("scenes").At(i).AsString();
    table.Set("/Game/Maps/" + id, Value::String(id));
  }
  Value config = Base(folder, "session");
  config.Set("metrics", model.Get("metrics"));
  config.Set("scenes", table);
  config.Set("budget", model.Get("budget"));
  config.Set("name", model.Get("capture").Get("name"));
  PerfCapture capture;
  if (!capture.Start(config).empty()) return Fail("the performance capture was refused");
  const Value& markers = model.Get("markers");
  std::size_t next = 0;
  for (std::size_t i = 0; i < model.Get("frames").Size(); i++) {
    const Value& row = model.Get("frames").At(i);
    while (next < markers.Size() && markers.At(next).At(0).AsInt() <= row.At(0).AsInt()) {
      const std::string id = model.Get("scenes").At(static_cast<std::size_t>(markers.At(next).At(1).AsInt())).AsString();
      capture.Scene(markers.At(next).At(0).AsInt(), "/Game/Maps/" + id);
      next++;
    }
    capture.Frame(row.At(0).AsInt(), row.At(1).AsInt(), row.At(2).AsInt(), row.At(3).AsInt());
  }
  Done("performance", capture.Stop());
}

void Stability(const std::string& conformance, const std::string& folder) {
  const Value model = Json(conformance + "/session-stability/broken.model.json");
  Value declared = Value::Array();
  for (std::size_t r = 0; r < model.Get("resources").Size(); r++) {
    const Value& resource = model.Get("resources").At(r);
    Value item = Value::Object();
    item.Set("id", resource.Get("id"));
    item.Set("kind", resource.Get("kind"));
    item.Set("unit", resource.Get("unit"));
    declared.Push(item);
  }
  Value config = Base(folder, "session");
  config.Set("resources", declared);
  config.Set("name", model.Get("session").Get("name"));
  StabilityCapture capture;
  if (!capture.Start(config).empty()) return Fail("the stability capture was refused");
  for (std::size_t r = 0; r < model.Get("resources").Size(); r++) {
    const Value& samples = model.Get("resources").At(r).Get("samples");
    for (std::size_t s = 0; s < samples.Size(); s++) capture.Sample(static_cast<int>(r), samples.At(s).At(0).AsInt(), samples.At(s).At(1).AsInt());
  }
  Done("stability", capture.Stop());
}

void Input(const std::string& conformance, const std::string& folder, const std::string& profile) {
  const Value model = Json(conformance + "/input-sequence/" + profile + ".model.json");
  Value applied = Value::Array();
  for (int control = 0; control < 4; control++) {
    Value pair = Value::Array();
    pair.Push(Value::Int(0));
    pair.Push(Value::Int(control));
    applied.Push(pair);
  }
  Value config = Base(folder, "session-" + profile);
  config.Set("devices", model.Get("devices"));
  config.Set("applied", applied);
  config.Set("name", model.Get("recording").Get("name"));
  config.Set("profile", model.Get("recording").Get("profile"));
  InputCapture capture;
  if (!capture.Start(config).empty()) return Fail("the input capture " + profile + " was refused");
  capture.Begin(1000000);
  const Value& events = model.Get("events");
  const Value& rows = model.Get("applied");
  std::size_t e = 0;
  std::size_t a = 0;
  while (e < events.Size() || a < rows.Size()) {
    if (a >= rows.Size() || (e < events.Size() && events.At(e).At(0).AsInt() <= rows.At(a).At(0).AsInt())) {
      const Value& row = events.At(e++);
      capture.Event(row.At(0).AsInt(), static_cast<int>(row.At(1).AsInt()), static_cast<int>(row.At(2).AsInt()), row.At(3).AsInt());
    } else {
      const Value& row = rows.At(a++);
      capture.Applied(row.At(0).AsInt(), static_cast<int>(row.At(1).AsInt()), static_cast<int>(row.At(2).AsInt()), row.At(3).AsInt());
    }
  }
  Done("input " + profile, capture.Stop());
}

void Audio(const std::string& conformance, const std::string& folder) {
  const Value model = Json(conformance + "/audio-cues/broken.model.json");
  Value config = Base(folder, "session");
  config.Set("cues", model.Get("cues"));
  config.Set("visuals", model.Get("visuals"));
  config.Set("name", model.Get("log").Get("name"));
  AudioCapture capture;
  if (!capture.Start(config).empty()) return Fail("the audio capture was refused");
  const Value& sounds = model.Get("audioEvents");
  const Value& shown = model.Get("visualEvents");
  std::size_t s = 0;
  std::size_t v = 0;
  while (s < sounds.Size() || v < shown.Size()) {
    if (v >= shown.Size() || (s < sounds.Size() && sounds.At(s).At(0).AsInt() <= shown.At(v).At(0).AsInt())) {
      const Value& row = sounds.At(s++);
      capture.Cue(row.At(0).AsInt(), model.Get("cues").At(static_cast<std::size_t>(row.At(1).AsInt())).Get("id").AsString(), static_cast<int>(row.At(2).AsInt()));
    } else {
      const Value& row = shown.At(v++);
      capture.Visual(row.At(0).AsInt(), model.Get("visuals").At(static_cast<std::size_t>(row.At(1).AsInt())).AsString(), static_cast<int>(row.At(2).AsInt()));
    }
  }
  Done("audio", capture.Stop());
}

// The Starfall build folder and the settings the Godot fixture's project.godot holds, through the editor module's `ManifestRun`.
void Manifest(const std::string& godotProject, const std::string& folder) {
  fs::create_directories(folder);
  fs::copy(godotProject + "/builds/starfall", folder, fs::copy_options::recursive | fs::copy_options::overwrite_existing);
  seam::ManifestArgs args;
  args.root = folder;
  args.settingsJson = R"json({
    "build": {"name": "Starfall", "version": "0.3.1", "platform": "windows-x64"},
    "unexpected_report": true,
    "ignore": ["Starfall_Data/Logs"],
    "rules": [
      {"match": "Starfall.exe", "group": "executable", "critical": true},
      {"match": "Starfall_Data/level0", "group": "data"},
      {"match": "Starfall_Data/textures", "group": "graphics"},
      {"match": "Starfall_Data/audio", "group": "audio"},
      {"match": "Starfall_Data/shaders", "group": "shaders"},
      {"match": "Starfall_Data/credits.txt", "group": "data", "required": false}],
    "references": [{"match": "Starfall_Data/level0", "paths": ["Starfall_Data/textures/hero.png", "Starfall_Data/audio/theme.ogg",
      "Starfall_Data/audio/sfx_jump.ogg", "Starfall_Data/shaders/lit.shader"]}]})json";
  const int code = seam::ManifestRun::Run(args, [](const std::string& line) { std::cerr << line << "\n"; });
  if (code != 0) Fail("the manifest run exited " + std::to_string(code));
}

// The scene description, served as the editor module's widget reader would serve what it found.
class ScriptedScreens : public seam::ScreenReader {
 public:
  explicit ScriptedScreens(Value scenes) : scenes_(std::move(scenes)) {}

  bool Read(const std::string& scene, int width, int height, int frames, std::vector<Node>& nodes, std::vector<Node>& next, std::vector<Value>&) override {
    const Value& all = scenes_.Get("scenes");
    for (std::size_t i = 0; i < all.Size(); i++) {
      if (all.At(i).Get("scene").AsString() != scene) continue;
      nodes.clear();
      for (std::size_t n = 0; n < all.At(i).Get("nodes").Size(); n++) nodes.push_back(ToNode(all.At(i).Get("nodes").At(n), width, height));
      if (frames > 0) next = nodes;
      return true;
    }
    Fail("the scene description has no scene " + scene);
    return false;
  }

 private:
  static Rgba Hex(const Value& text) {
    const std::optional<Rgba> colour = Colour::Parse(text);
    if (!colour.has_value()) {
      Fail("a colour of the scene description is not valid");
      return {0, 0, 0, 255};
    }
    return *colour;
  }

  static Node ToNode(const Value& item, int width, int height) {
    Node node;
    node.path = item.Get("path").AsString();
    for (std::size_t i = 0; i < item.Get("classes").Size(); i++) node.classes.push_back(item.Get("classes").At(i).AsString());
    if (item.Has("parent")) node.parent = static_cast<int>(item.Get("parent").AsInt());
    if (item.Has("viewport") && item.Get("viewport").AsBool()) {
      node.box = {0, 0, width, height};
    } else {
      for (std::size_t i = 0; i < 4; i++) node.box[i] = static_cast<int>(item.Get("box").At(i).AsInt());
    }
    node.clips = item.Has("clips") && item.Get("clips").AsBool();
    if (item.Has("marks")) node.marks = item.Get("marks");
    if (item.Has("layer")) {
      node.layer.state = Layer::Flat;
      node.layer.rgba = Hex(item.Get("layer"));
    }
    if (item.Has("text")) {
      TextInfo text;
      text.fg = Hex(item.Get("text").Get("fg"));
      text.size = static_cast<int>(item.Get("text").Get("size").AsInt());
      text.weight = static_cast<int>(item.Get("text").Get("weight").AsInt());
      node.text = text;
    }
    if (item.Has("overflow")) {
      const Value& o = item.Get("overflow");
      Overflow overflow;
      overflow.lines = static_cast<int>(o.Get("lines").AsInt());
      overflow.visible = static_cast<int>(o.Get("visible").AsInt());
      overflow.trims = o.Get("trims").AsBool();
      overflow.wraps = o.Get("wraps").AsBool();
      overflow.textW = o.Get("textW").AsInt();
      overflow.boxW = o.Get("boxW").AsInt();
      node.overflow = overflow;
    }
    return node;
  }

  Value scenes_;
};

void Ui(const std::string& fixtureFolder, const std::string& out) {
  ScriptedScreens screens(Json(fixtureFolder + "/scenes.json"));
  const std::string settings = R"json({
    "screens": [
      {"id": "main_menu", "scene": "/Game/UI/WBP_MainMenu", "backdrop": "#202020"},
      {"id": "hud", "scene": "/Game/UI/WBP_Hud", "backdrop": "#000000"},
      {"id": "settings", "scene": "/Game/UI/WBP_Settings", "backdrop": "#ffffff"},
      {"id": "stress", "scene": "/Game/UI/WBP_Stress", "backdrop": "#202020"}],
    "resolutions": [{"width": 1280, "height": 720}, {"width": 3440, "height": 1440}],
    "frames": 2, "stem": "fixture", "name": "Menu, HUD and settings"})json";
  for (const char* format : {"ui_contrast", "layout_stress"}) {
    seam::UiArgs args;
    args.settingsJson = settings;
    args.base = out;
    args.out = format;
    args.engine = "unreal 5.9 scripted";
    args.formats = {format};
    const int code = seam::UiRun::Run(args, screens, [](const std::string& line) { std::cerr << line << "\n"; });
    if (code != 0) Fail(std::string("the UI run for ") + format + " exited " + std::to_string(code));
  }
}

std::vector<std::string> Names(const std::string& folder, const std::string& suffix) {
  std::vector<std::string> found;
  std::error_code error;
  for (const auto& entry : fs::directory_iterator(folder, error)) {
    const std::string name = entry.path().filename().string();
    if (name.size() > suffix.size() && name.compare(name.size() - suffix.size(), suffix.size(), suffix) == 0) found.push_back(name);
  }
  std::sort(found.begin(), found.end());
  return found;
}

// `text` without the line that carries the `x-exporter` member.
std::string WithoutSignature(const std::string& text) {
  std::istringstream lines(text);
  std::string line;
  std::string out;
  while (std::getline(lines, line)) {
    if (line.find("\"x-exporter\"") == std::string::npos) out += line + "\n";
  }
  return out;
}

void SameAsSample(const std::string& file, const std::string& sample) {
  if (!fs::exists(file)) return Fail(file + " was not written");
  if (WithoutSignature(Slurp(file)) != Slurp(sample)) Fail(file + " differs from " + sample + " (apart from its x-exporter line)");
  if (Slurp(file).find("\"x-exporter\": \"shipcheck-unreal ") == std::string::npos) Fail(file + " does not carry the shipcheck-unreal signature");
}

// The manifest lists its files in path order and the sample of docs/manifest.md 8.2 lists them in the order of its prose, so
// they are compared as parsed content with `files` ordered by path (the format gives the order no meaning).
Value ByPath(const Value& manifest) {
  std::vector<Value> files;
  for (std::size_t i = 0; i < manifest.Get("files").Size(); i++) files.push_back(manifest.Get("files").At(i));
  std::sort(files.begin(), files.end(), [](const Value& a, const Value& b) { return a.Get("path").AsString() < b.Get("path").AsString(); });
  Value sorted = Value::Array();
  for (const Value& file : files) sorted.Push(file);
  Value copy = manifest;
  copy.Set("files", sorted);
  copy.Erase("x-exporter");
  return copy;
}

void Check(const std::string& out, const std::string& conformance, const std::string& godotProject, const std::string& fixtureFolder) {
  SameAsSample(out + "/performance_budget/session-001.perf-capture.json", conformance + "/performance-budget/broken.expected.json");
  SameAsSample(out + "/session_stability/session-001.session-stability.json", conformance + "/session-stability/broken.expected.json");
  SameAsSample(out + "/input_sequence/session-a-001.input-sequence.json", conformance + "/input-sequence/a.expected.json");
  SameAsSample(out + "/input_sequence/session-b-001.input-sequence.json", conformance + "/input-sequence/b.expected.json");
  SameAsSample(out + "/audio_cues/session-001.audio-cues.json", conformance + "/audio-cues/broken.expected.json");

  const Value manifest = ByPath(Json(out + "/build_integrity/shipcheck.manifest.json"));
  const Value sample = ByPath(Json(conformance + "/manifest/starfall.expected.json"));
  if (!manifest.Equals(sample)) Fail("the manifest differs from docs/manifest.md 8.2 as parsed content");

  const std::vector<std::string> contrast = Names(out + "/ui_contrast", ".ui-contrast.json");
  const std::vector<std::string> layout = Names(out + "/layout_stress", ".layout-stress.json");
  if (contrast != std::vector<std::string>{"fixture-default-001.ui-contrast.json"}) return Fail("the contrast file is not fixture-default-001.ui-contrast.json");
  if (layout != std::vector<std::string>{"fixture-001.layout-stress.json"}) return Fail("the layout file is not fixture-001.layout-stress.json");
  const Value shown = Json(out + "/ui_contrast/" + contrast[0]);
  const Value broken = Json(conformance + "/ui-contrast/broken.model.json");
  if (shown.Get("screens").Size() != 4) return Fail("the contrast file does not have four screens");
  std::int64_t elements = 0;
  std::int64_t exempt = 0;
  for (std::size_t s = 0; s < 4; s++) {
    const Value& screen = shown.Get("screens").At(s);
    if (s < 3 && !screen.Equals(broken.Get("screens").At(s))) Fail("the contrast screen " + screen.Get("id").AsString() + " differs from docs/ui-contrast.md 8.4");
    for (std::size_t e = 0; e < screen.Get("elements").Size(); e++) {
      elements++;
      if (screen.Get("elements").At(e).Get("kind").AsString() == "exempt") exempt++;
    }
  }
  if (elements != 11 || exempt != 2) Fail("the contrast file has " + std::to_string(elements) + " elements, " + std::to_string(exempt) + " exempt (expected 11 and 2)");
  const Value drawn = Json(out + "/layout_stress/" + layout[0]);
  std::int64_t boxes = 0;
  for (std::size_t l = 0; l < drawn.Get("layouts").Size(); l++) boxes += static_cast<std::int64_t>(drawn.Get("layouts").At(l).Get("elements").Size());
  if (drawn.Get("layouts").Size() != 8 || boxes != 30) Fail("the layout file has " + std::to_string(drawn.Get("layouts").Size()) + " layouts and " + std::to_string(boxes) + " elements (expected 8 and 30)");
  // Both UI files as content against the committed copies of the Godot 4.8 fixture's files (godot48/, taken from its output):
  // only the signature and the engine label differ, and the contrast file has no export name here (`themes` are refused).
  const auto asContent = [](Value file, bool dropName) {
    file.Erase("x-exporter");
    if (file.Has("export")) {
      Value info = file.Get("export");
      info.Erase("engine");
      if (dropName) info.Erase("name");
      file.Set("export", info);
    }
    return file;
  };
  if (!asContent(shown, true).Equals(asContent(Json(fixtureFolder + "/godot48/ui-contrast.json"), true))) Fail("the contrast file differs from the Godot 4.8 fixture's (all four screens, stress included)");
  if (!asContent(drawn, false).Equals(asContent(Json(fixtureFolder + "/godot48/layout-stress.json"), false))) Fail("the layout file differs from the Godot 4.8 fixture's");

  // The expectations: the non-UI modules are the Godot 4.8 ones member for member, the UI ones differ only in their note.
  const Value ours = Json(fixtureFolder + "/expectations.json");
  const Value theirs = Json(godotProject + "/expectations.json");
  if (theirs.Get("modules").Keys().empty() || ours.Get("modules").Keys().empty()) Fail("an expectations file lists no module");
  for (const std::string& id : theirs.Get("modules").Keys()) {
    if (!ours.Get("modules").Has(id)) {
      Fail("the Unreal expectations lack the module " + id);
      continue;
    }
    Value a = ours.Get("modules").Get(id);
    Value b = theirs.Get("modules").Get(id);
    if (id == "ui_contrast" || id == "layout_stress") {
      a.Erase("note");
      b.Erase("note");
    }
    if (!a.Equals(b)) Fail("the expectations of " + id + " differ from the Godot 4.8 ones");
  }
  if (ours.Get("modules").Keys().size() != theirs.Get("modules").Keys().size()) Fail("the Unreal expectations list other modules than the Godot 4.8 ones");
}

}  // namespace

int main(int argc, char** argv) {
  if (argc != 5) {
    std::cerr << "usage: fixture <out> <conformance> <godot fixture project> <fixture folder>\n";
    return 2;
  }
  const std::string out = argv[1];
  const std::string conformance = argv[2];
  const std::string godotProject = argv[3];
  const std::string fixtureFolder = argv[4];
  for (const char* module : {"performance_budget", "session_stability", "input_sequence", "audio_cues", "ui_contrast", "layout_stress"}) MakeFolder(out + "/" + module);
  Performance(conformance, out + "/performance_budget");
  Stability(conformance, out + "/session_stability");
  Input(conformance, out + "/input_sequence", "a");
  Input(conformance, out + "/input_sequence", "b");
  Audio(conformance, out + "/audio_cues");
  Manifest(godotProject, out + "/build_integrity");
  Ui(fixtureFolder, out);
  if (failures.empty()) Check(out, conformance, godotProject, fixtureFolder);
  if (failures.empty()) {
    fs::copy_file(fixtureFolder + "/expectations.json", out + "/expectations.json", fs::copy_options::overwrite_existing);
  }
  return failures.empty() ? 0 : 1;
}
