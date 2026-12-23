// The engine-free core of the UI exports (docs/exporters.md 3.2, 3.3, E22), the same cases as the Godot and Unity cores:
// colours, backgrounds, marks and the class table mechanism, the contrast and layout builders, the config, split and
// strict rules, and the section 8.2 samples of both formats rebuilt from node records, byte for byte. The class names
// below are test data (the table is the seam's); they are the ones of the Godot and Unity tests, so the cores are
// driven by the same cases.

#include <cmath>
#include <filesystem>
#include <functional>
#include <string>
#include <vector>

#include "Core/Check.h"
#include "Core/Exporter.h"
#include "Core/Ui/Background.h"
#include "Core/Ui/Classify.h"
#include "Core/Ui/Colour.h"
#include "Core/Ui/ContrastBuilder.h"
#include "Core/Ui/LayoutBuilder.h"
#include "Core/Ui/Ledger.h"
#include "Core/Ui/Node.h"
#include "Core/Ui/UiExport.h"
#include "capture_support.h"
#include "doctest/doctest.h"

using namespace shipcheck::exporters;
using namespace shipcheck::exporters::tests;
namespace fs = std::filesystem;

namespace {

using Strs = std::vector<std::string>;

const Strs kButton = {"Button", "BaseButton", "Control", "CanvasItem", "Node", "Object"};
const Strs kPanel = {"Panel", "Control", "CanvasItem", "Node", "Object"};
const Strs kPlain = {"Control", "CanvasItem", "Node", "Object"};
const Rgba kWhite = {255, 255, 255, 255};

UiOptions MakeOptions() {
  UiOptions options;
  options.scene = "^res://[^\\\\:]{1,240}\\.tscn$";
  options.theme = "^res://[^\\\\:]{1,240}\\.tres$";
  options.classes.plain = "Control";
  options.classes.scroll = "ScrollContainer";
  for (const auto& pair : std::vector<std::pair<const char*, const char*>>{{"Label", "text"}, {"Button", "text"}, {"LinkButton", "text"}, {"LineEdit", "text"},
                                                                          {"TextureButton", "unmarked"}, {"Container", "structure"}, {"Panel", "structure"}, {"ColorRect", "structure"}}) {
    options.classes.contrast[pair.first] = pair.second;
  }
  for (const auto& pair : std::vector<std::pair<const char*, const char*>>{{"Label", "text"}, {"RichTextLabel", "text"}, {"Button", "button"}, {"LinkButton", "button"},
                                                                          {"TextureButton", "button"}, {"TextureRect", "image"}, {"NinePatchRect", "image"},
                                                                          {"ScrollContainer", "container"}, {"Container", "structure"}, {"Panel", "structure"}}) {
    options.classes.layout[pair.first] = pair.second;
  }
  return options;
}

const UiOptions kOpt = MakeOptions();

Node N(const std::string& path, const Strs& classes, const std::function<void(Node&)>& init = nullptr) {
  Node node;
  node.path = path;
  node.classes = classes;
  node.box = {0, 0, 100, 20};
  if (init) init(node);
  return node;
}

Node Label(const std::string& path, int parent, Rgba colour, const std::function<void(Node&)>& init = nullptr) {
  Node node = N(path, {"Label", "Control", "CanvasItem", "Node", "Object"}, [&](Node& n) {
    n.parent = parent;
    TextInfo text;
    text.fg = colour;
    text.size = 16;
    text.weight = 400;
    n.text = text;
  });
  if (init) init(node);
  return node;
}

Node Panel(const std::string& path, int parent, Rgba rgba, const std::function<void(Node&)>& init = nullptr) {
  Node node = N(path, kPanel, [&](Node& n) {
    n.parent = parent;
    n.layer.state = Layer::Flat;
    n.layer.rgba = rgba;
  });
  if (init) init(node);
  return node;
}

Layer Flat(int r, int g, int b, int a) {
  Layer layer;
  layer.state = Layer::Flat;
  layer.rgba = {r, g, b, a};
  return layer;
}

ScreenResult Contrasted(const std::vector<Node>& nodes, Ledger& ledger, std::optional<Rgb> backdrop = std::nullopt) {
  return ContrastBuilder::Screen(nodes, backdrop, ledger, kOpt.classes);
}

ScreenResult Laid(const std::vector<Node>& nodes, Ledger& ledger) { return LayoutBuilder::Screen(nodes, ledger, kOpt.classes); }

Strs Codes(const Ledger& ledger) {
  Strs out;
  for (const Value& entry : ledger.All()) out.push_back(entry.Get("code").AsString() + ":" + Text::Str(entry.Get("count").AsInt()));
  return out;
}

void SameElements(const ScreenResult& result, std::initializer_list<const char*> expected) {
  REQUIRE_MESSAGE(result.elements.size() == expected.size(), "elements: " << result.elements.size());
  std::size_t at = 0;
  for (const char* json : expected) CHECK_MESSAGE(result.elements[at++].Equals(J(json)), json);
}

std::vector<Node> Menu() {
  return {Panel("Menu/P", -1, {48, 48, 48, 255}), Label("Menu/P/T", 0, kWhite, [](Node& n) {
            n.text->size = 32;
            n.text->weight = 700;
          })};
}

Node Inv(const std::string& path, const Strs& classes, int parent, std::array<int, 4> box, const std::function<void(Node&)>& init = nullptr) {
  return N(path, classes, [&](Node& n) {
    n.parent = parent;
    n.box = box;
    if (init) init(n);
  });
}

std::vector<Node> Inventory() {
  return {Inv("Inv/Panel", kPanel, -1, {360, 140, 1200, 800}, [](Node& n) { n.clips = true; }),
          Inv("Inv/Panel/Col", {"VBoxContainer", "BoxContainer", "Container", "Control"}, 0, {360, 140, 1200, 800}),
          Inv("Inv/Panel/Col/Title", {"Label", "Control", "CanvasItem"}, 1, {380, 150, 400, 48}),
          Inv("Inv/Panel/Col/Use", kButton, 1, {1360, 860, 180, 56}, [](Node& n) { n.z = 1; })};
}


}  // namespace

// ---- colours ---------------------------------------------------------------------------------------------------------

TEST_CASE("colour channels round to the nearest and a half rounds up") {
  CHECK(Colour::Channel(0.0) == 0);
  CHECK(Colour::Channel(1.0) == 255);
  CHECK(Colour::Channel(0.5) == 128);
  CHECK(Colour::Channel(0.1) == 26);
  CHECK(Colour::Channel(1.5) == 255);
  CHECK(Colour::Channel(-0.2) == 0);
  CHECK(Colour::Channel(std::nan("")) == 0);
  CHECK(Colour::Pack(1.0, 0.0, 0.5, 0.6) == Rgba{255, 0, 128, 153});
}

TEST_CASE("colour tint scales each channel with rounding") {
  CHECK(Colour::Scale(255, 255) == 255);
  CHECK(Colour::Scale(200, 128) == 100);
  CHECK(Colour::Scale(255, 0) == 0);
  CHECK(Colour::Tint({255, 128, 0, 200}, kWhite) == Rgba{255, 128, 0, 200});
  CHECK(Colour::Tint({200, 200, 200, 255}, {128, 128, 128, 128}) == Rgba{100, 100, 100, 128});
}

TEST_CASE("colour over is the composite of the format") {
  CHECK(Colour::Over({255, 0, 0, 128}, {0, 0, 255}) == Rgb{128, 0, 127});
  CHECK(Colour::Over({10, 20, 30, 255}, {1, 2, 3}) == Rgb{10, 20, 30});
  CHECK(Colour::Over({10, 20, 30, 0}, {1, 2, 3}) == Rgb{1, 2, 3});
}

TEST_CASE("colour hex and parse round trip and refuse other texts") {
  CHECK(Colour::Hex({255, 0, 16, 255}) == "#ff0010");
  CHECK(Colour::Hex({255, 0, 16, 128}) == "#ff001080");
  CHECK(*Colour::Parse(Value::String("#FF0010")) == Rgba{255, 0, 16, 255});
  CHECK(*Colour::Parse(Value::String("#ff001080")) == Rgba{255, 0, 16, 128});
  CHECK(*Colour::Parse(Value::String("#a1B2c3")) == Rgba{161, 178, 195, 255});
  for (const char* bad : {"#fff", "red", "#ff00101", "ff0010", "#gg0010", "", "#ff0010\n"}) CHECK_MESSAGE(!Colour::Parse(Value::String(bad)).has_value(), bad);
  CHECK_FALSE(Colour::Parse(Value::Int(5)).has_value());
}

TEST_CASE("compositing equals an independent integer computation at these alphas") {
  for (const int alpha : {1, 127, 204, 254}) {
    for (const int f : {0, 1, 64, 127, 128, 200, 254, 255}) {
      for (const int b : {0, 1, 64, 127, 128, 200, 254, 255}) {
        // Independent of Colour::Over: the same rule spelled with a remainder, floor((a*f + (255-a)*b + 127) / 255).
        const long numerator = static_cast<long>(alpha) * f + static_cast<long>(255 - alpha) * b + 127;
        long expected = numerator / 255;
        if (numerator % 255 < 0) expected--;
        CHECK(Colour::Over({f, f, f, alpha}, {b, b, b})[1] == static_cast<int>(expected));
      }
    }
    const Behind flat = Background::Resolve({Flat(100, 100, 100, alpha), Flat(40, 40, 40, 255)}, std::nullopt);
    CHECK(flat.rgb[0] == static_cast<int>((alpha * 100L + (255 - alpha) * 40L + 127) / 255));
  }
}

// ---- backgrounds -----------------------------------------------------------------------------------------------------

TEST_CASE("background: the first opaque flat layer is the colour") {
  CHECK(Background::Resolve({Flat(48, 48, 48, 255), Flat(1, 2, 3, 255)}, std::nullopt).rgb == Rgb{48, 48, 48});
  const Behind skipped = Background::Resolve({Layer(), Flat(10, 10, 10, 0), Flat(5, 6, 7, 255)}, std::nullopt);
  CHECK(skipped.ok);
  CHECK(skipped.rgb == Rgb{5, 6, 7});
}

TEST_CASE("background: translucent layers are flattened farthest first") {
  const Layer button = Flat(26, 26, 26, 153);
  CHECK(Background::Resolve({button, Flat(32, 32, 32, 255)}, std::nullopt).rgb == Rgb{28, 28, 28});
  const Behind two = Background::Resolve({Flat(255, 0, 0, 128), Flat(0, 255, 0, 128), Flat(0, 0, 255, 255)}, std::nullopt);
  CHECK(two.rgb == Colour::Over({255, 0, 0, 128}, Colour::Over({0, 255, 0, 128}, {0, 0, 255})));
  CHECK(Background::Resolve({button}, Rgb{32, 32, 32}).rgb == Rgb{28, 28, 28});
}

TEST_CASE("background: an unknown layer or no opaque layer is not guessed") {
  Layer unknownLayer;
  unknownLayer.state = Layer::Unknown;
  const Behind unknown = Background::Resolve({unknownLayer, Flat(1, 1, 1, 255)}, Rgb{9, 9, 9});
  CHECK_FALSE(unknown.ok);
  CHECK(unknown.reason == "unknown_layer");
  CHECK(Background::Resolve({Flat(26, 26, 26, 153)}, std::nullopt).reason == "no_opaque_layer");
  CHECK(Background::Resolve({}, std::nullopt).reason == "no_opaque_layer");
  CHECK(Background::Resolve({Flat(1, 1, 1, 255), unknownLayer}, std::nullopt).ok);
}

// ---- marks and the table ---------------------------------------------------------------------------------------------

TEST_CASE("the class table decides by the most specific listed class") {
  const auto contrast = [](const Strs& classes) { return Classify::Lookup(kOpt.classes.contrast, classes, "Control"); };
  CHECK(contrast({"CheckBox", "Button", "BaseButton", "Control"}) == "text");
  CHECK(contrast({"TextureButton", "BaseButton", "Control"}) == "unmarked");
  CHECK(contrast({"VBoxContainer", "BoxContainer", "Container", "Control"}) == "structure");
  CHECK(contrast({"Control", "CanvasItem"}) == "structure");
  CHECK(contrast({"TextureRect", "Control", "CanvasItem"}) == "unmarked");
  CHECK(Classify::Lookup(kOpt.classes.layout, {"ScrollContainer", "Container", "Control"}, "Control") == "container");
  CHECK(Classify::Lookup(kOpt.classes.contrast, {}, "") == "unmarked");
  CHECK(Classify::Lookup({}, {"Control"}, "") == "unmarked");
}

TEST_CASE("marks are checked for type and value") {
  const Names keys = {"contrast", "layout", "interactive", "scrolls", "fg", "bg", "weight", "id", "skip", "decor"};
  const std::vector<std::pair<const char*, const char*>> cases = {
      {"{\"contrast\": \"text\"}", ""}, {"{\"contrast\": \"button\"}", "contrast"}, {"{\"contrast\": 3}", "contrast"},
      {"{\"layout\": \"decor\"}", ""}, {"{\"layout\": \"exempt\"}", "layout"},
      {"{\"fg\": \"#11223344\"}", ""}, {"{\"fg\": \"red\"}", "fg"}, {"{\"bg\": \"#112233\"}", ""}, {"{\"bg\": \"#11223380\"}", "bg"}, {"{\"bg\": \"#112233ff\"}", ""},
      {"{\"weight\": 700}", ""}, {"{\"weight\": 0}", "weight"}, {"{\"weight\": 1001}", "weight"}, {"{\"weight\": 700.5}", "weight"},
      {"{\"interactive\": true}", ""}, {"{\"interactive\": \"yes\"}", "interactive"},
      {"{\"interactive\": true, \"layout\": \"decor\"}", "interactive"}, {"{\"interactive\": true, \"decor\": true}", "interactive"}, {"{\"interactive\": false, \"layout\": \"decor\"}", ""},
      {"{\"skip\": 1}", "skip"}, {"{\"scrolls\": true, \"decor\": false}", ""}, {"{\"id\": 5}", "id"}, {"{\"other\": 5}", ""}};
  for (const auto& item : cases) {
    const Node node = N("A", kPlain, [&](Node& n) { n.marks = J(item.first); });
    CHECK_MESSAGE(Classify::BadMark(node, keys) == item.second, item.first);
  }
}

TEST_CASE("element ids are refused, never rewritten") {
  Value problem;
  CHECK(Classify::ElementId(N("Menu/Play", kPlain), problem) == "Menu/Play");
  CHECK_FALSE(problem.IsObject());
  CHECK(Classify::ElementId(N("Menu/Play", kPlain, [](Node& n) { n.marks = J("{\"id\": \"PlayButton\"}"); }), problem) == "PlayButton");
  const std::string longPath = "Menu/" + std::string(60, 'x');
  CHECK(Classify::ElementId(N(longPath, kPlain), problem).empty());
  CHECK(problem.Equals(J("{\"code\": \"exporter.id_too_long\", \"path\": \"" + longPath + "\", \"length\": 65, \"limit\": 64}")));
  const std::string limit = "a" + std::string(63, 'b');
  CHECK(Classify::ElementId(N(limit, kPlain), problem) == limit);
  CHECK(Classify::ElementId(N("Menu/Play Now", kPlain), problem).empty());
  CHECK(problem.Equals(J("{\"code\": \"exporter.id_invalid\", \"path\": \"Menu/Play Now\"}")));
  Classify::ElementId(N("Menu/Pla\xC3\xA7", kPlain), problem);
  CHECK(problem.Get("code").AsString() == "exporter.id_invalid");
  Classify::ElementId(N("_a", kPlain), problem);
  CHECK(problem.Get("code").AsString() == "exporter.id_invalid");
}

namespace {

void Verdicted(const Verdict& v, const char* state, const char* kind = "", bool assumed = false, bool interactive = false) {
  CHECK(v.state == state);
  CHECK(v.kind == kind);
  CHECK(v.assumed == assumed);
  CHECK(v.interactive == interactive);
}

}  // namespace

TEST_CASE("contrast kinds from marks and the table") {
  Node label = Label("L", -1, kWhite);
  Verdicted(Classify::Contrast(label, kOpt.classes), "export", "text", true);
  label.marks = J("{\"contrast\": \"component\"}");
  Verdicted(Classify::Contrast(label, kOpt.classes), "export", "component");
  label.marks = J("{\"decor\": true}");
  Verdicted(Classify::Contrast(label, kOpt.classes), "export", "exempt");
  const Node button = N("B", kButton, [](Node& n) {
    TextInfo text;
    text.size = 16;
    n.text = text;
    n.disabled = true;
  });
  Verdicted(Classify::Contrast(button, kOpt.classes), "export", "exempt", true);
  Verdicted(Classify::Contrast(N("B", kButton), kOpt.classes), "unmarked");
  Verdicted(Classify::Contrast(Panel("P", -1, kWhite), kOpt.classes), "structure");
  Verdicted(Classify::Contrast(N("C", kPlain), kOpt.classes), "structure");
  Verdicted(Classify::Contrast(N("I", {"TextureRect", "Control"}), kOpt.classes), "unmarked");
}

TEST_CASE("layout kinds and interactive from marks and the table") {
  Node button = N("B", kButton);
  Verdicted(Classify::Layout(button, kOpt.classes), "export", "button", true, true);
  button.disabled = true;
  CHECK_FALSE(Classify::Layout(button, kOpt.classes).interactive);
  button.marks = J("{\"layout\": \"button\", \"interactive\": true}");
  Verdicted(Classify::Layout(button, kOpt.classes), "export", "button", false, true);
  Verdicted(Classify::Layout(N("D", kPanel, [](Node& n) { n.marks = J("{\"decor\": true}"); }), kOpt.classes), "export", "decor");
  CHECK(Classify::Layout(N("T", {"Label", "Control"}), kOpt.classes).kind == "text");
  CHECK(Classify::Layout(N("T", {"TextureRect", "Control"}), kOpt.classes).kind == "image");
  CHECK(Classify::Layout(N("S", {"ScrollContainer", "Container", "Control"}), kOpt.classes).kind == "container");
  Verdicted(Classify::Layout(N("P", kPanel), kOpt.classes), "structure");
  Verdicted(Classify::Layout(N("P", kPanel, [](Node& n) { n.clips = true; }), kOpt.classes), "export", "container", true);
  Verdicted(Classify::Layout(N("R", {"Range", "Control"}), kOpt.classes), "unmarked");
  Verdicted(Classify::Layout(N("R", {"Range", "Control"}, [](Node& n) { n.marks = J("{\"layout\": \"button\"}"); }), kOpt.classes), "unmarked");
  CHECK(Classify::Layout(N("R", {"Range", "Control"}, [](Node& n) { n.marks = J("{\"layout\": \"button\", \"interactive\": true}"); }), kOpt.classes).interactive);
  Verdicted(Classify::Layout(N("L", {"Label", "Control"}, [](Node& n) { n.marks = J("{\"layout\": \"button\"}"); }), kOpt.classes), "unmarked");
  Verdicted(Classify::Layout(N("Q", kPanel, [](Node& n) { n.marks = J("{\"layout\": \"container\"}"); }), kOpt.classes), "export", "container", true);
}

// ---- the contrast builder --------------------------------------------------------------------------------------------

TEST_CASE("contrast: a text on a panel has the resolved colours and size") {
  Ledger ledger;
  const ScreenResult built = Contrasted(Menu(), ledger);
  SameElements(built, {"{\"id\": \"Menu/P/T\", \"kind\": \"text\", \"sizePx\": 32, \"weight\": 700, \"fg\": \"#ffffff\", \"bg\": \"#303030\"}"});
  CHECK(built.counts.structure == 1);
  CHECK(Codes(ledger) == Strs{"exporter.element_assumed:1"});
}

TEST_CASE("contrast: weight 400 is left out and a mark overrides the engine") {
  std::vector<Node> nodes = Menu();
  nodes[1].text->weight = 400;
  Ledger a;
  CHECK_FALSE(Contrasted(nodes, a).elements[0].Has("weight"));
  nodes[1].marks = J("{\"weight\": 900}");
  Ledger b;
  CHECK(Contrasted(nodes, b).elements[0].Get("weight").AsInt() == 900);
  nodes[1].marks = J("{\"weight\": 400}");
  Ledger c;
  CHECK_FALSE(Contrasted(nodes, c).elements[0].Has("weight"));
}

TEST_CASE("contrast: tint and translucency are applied in integers") {
  std::vector<Node> nodes = Menu();
  nodes[1].text->fg = {255, 255, 255, 204};
  nodes[1].tint = {128, 128, 128, 255};
  nodes[0].layer.rgba = {200, 200, 200, 255};
  nodes[0].tint = {128, 128, 128, 255};
  Ledger a;
  const ScreenResult first = Contrasted(nodes, a);
  CHECK(first.elements[0].Get("fg").AsString() == "#808080cc");
  CHECK(first.elements[0].Get("bg").AsString() == "#646464");
  nodes[1].selfTint = {255, 255, 255, 128};
  Ledger b;
  CHECK(Contrasted(nodes, b).elements[0].Get("fg").AsString() == "#80808066");
}

TEST_CASE("contrast: marks declare the colours and win") {
  std::vector<Node> nodes = Menu();
  nodes[1].marks = J("{\"fg\": \"#11223380\", \"bg\": \"#445566\"}");
  Ledger a;
  const ScreenResult built = Contrasted(nodes, a);
  CHECK(built.elements[0].Get("fg").AsString() == "#11223380");
  CHECK(built.elements[0].Get("bg").AsString() == "#445566");
  const std::vector<Node> declared = {N("Menu/X", kPlain, [](Node& n) {
    n.marks = J("{\"contrast\": \"text\", \"fg\": \"#112233\", \"bg\": \"#445566\"}");
    TextInfo text;
    text.fg = kWhite;
    text.size = 20;
    n.text = text;
  })};
  Ledger b;
  CHECK(Contrasted(declared, b).elements[0].Get("bg").AsString() == "#445566");
}

TEST_CASE("contrast: a translucent button is flattened over the panel and the backdrop") {
  std::vector<Node> nodes = {Panel("M/P", -1, {32, 32, 32, 255}), N("M/P/B", kButton, [](Node& n) {
                               n.parent = 0;
                               n.layer = Flat(26, 26, 26, 153);
                               TextInfo text;
                               text.fg = {223, 223, 223, 255};
                               text.size = 16;
                               n.text = text;
                             })};
  Ledger a;
  CHECK(Contrasted(nodes, a).elements[0].Get("bg").AsString() == "#1c1c1c");
  nodes[0].layer.rgba = {32, 32, 32, 0};
  Ledger ledger;
  CHECK(Contrasted(nodes, ledger).elements.empty());
  CHECK(Codes(ledger) == Strs{"exporter.background_unknown:1"});
  CHECK(ledger.All()[0].Get("reason").AsString() == "no_opaque_layer");
  Ledger b;
  CHECK(Contrasted(nodes, b, Rgb{32, 32, 32}).elements[0].Get("bg").AsString() == "#1c1c1c");
}

TEST_CASE("contrast: an image behind the text makes the background unknown") {
  const std::vector<Node> nodes = {N("M/Img", {"TextureRect", "Control"}, [](Node& n) { n.layer.state = Layer::Unknown; }), Label("M/Img/T", 0, kWhite)};
  Ledger ledger;
  const ScreenResult built = Contrasted(nodes, ledger, Rgb{1, 2, 3});
  CHECK(built.elements.empty());
  CHECK(ledger.All()[1].Get("reason").AsString() == "unknown_layer");
  CHECK(built.counts.omitted == 2);
}

TEST_CASE("contrast: a component takes its own fill and the colour behind") {
  std::vector<Node> nodes = {Panel("M/P", -1, {32, 32, 32, 255}), Panel("M/P/Border", 0, {224, 224, 224, 255}, [](Node& n) { n.marks = J("{\"contrast\": \"component\"}"); })};
  Ledger a;
  SameElements(Contrasted(nodes, a), {"{\"id\": \"M/P/Border\", \"kind\": \"component\", \"fg\": \"#e0e0e0\", \"bg\": \"#202020\"}"});
  nodes[1].layer = Layer();
  Ledger ledger;
  CHECK(Contrasted(nodes, ledger).elements.empty());
  CHECK(ledger.All()[0].Get("reason").AsString() == "foreground");
  nodes[1].marks.Set("fg", Value::String("#ff0000"));
  Ledger b;
  CHECK(Contrasted(nodes, b).elements[0].Get("fg").AsString() == "#ff0000");
}

TEST_CASE("contrast: exempt is id and kind only") {
  const std::vector<Node> nodes = {N("M/Old", kPanel, [](Node& n) { n.marks = J("{\"contrast\": \"exempt\"}"); })};
  Ledger ledger;
  SameElements(Contrasted(nodes, ledger), {"{\"id\": \"M/Old\", \"kind\": \"exempt\"}"});
}

TEST_CASE("contrast: hidden, skipped and empty nodes are left out without a code") {
  const std::vector<Node> nodes = {Label("A", -1, kWhite, [](Node& n) { n.visible = false; }),
                                   Label("B", -1, kWhite, [](Node& n) { n.tint = {255, 255, 255, 0}; }),
                                   Label("C", -1, kWhite, [](Node& n) { n.selfTint = {255, 255, 255, 0}; }),
                                   Label("D", -1, kWhite, [](Node& n) { n.box = {0, 0, 0, 20}; }),
                                   Label("E", -1, kWhite, [](Node& n) { n.marks = J("{\"skip\": true}"); }),
                                   Label("F", 4, kWhite),
                                   Label("G", -1, kWhite, [](Node& n) { n.text->fg = {255, 255, 255, 0}; })};
  Ledger ledger;
  const ScreenResult built = Contrasted(nodes, ledger, Rgb{0, 0, 0});
  CHECK(built.elements.empty());
  CHECK(built.counts.hidden == 4);
  CHECK(built.counts.skipped == 2);
  CHECK(built.counts.omitted == 1);
  CHECK(Codes(ledger) == Strs{"exporter.element_unresolved:1"});
}

TEST_CASE("contrast: unmarked nodes are counted by class and never written") {
  const std::vector<Node> nodes = {N("A", {"TextureRect", "Control"}), N("B", {"TextureRect", "Control"}), N("C", {"RichTextLabel", "Control"})};
  Ledger ledger;
  const ScreenResult built = Contrasted(nodes, ledger);
  CHECK(built.elements.empty());
  CHECK(Codes(ledger) == Strs{"exporter.element_unmarked:2", "exporter.element_unmarked:1"});
  CHECK(ledger.All()[0].Get("element").AsString() == "A");
  CHECK(built.counts.omitted == 3);
}

TEST_CASE("contrast: a size outside the format is refused, not clamped") {
  for (const int size : {0, 1001}) {
    std::vector<Node> nodes = Menu();
    nodes[1].text->size = size;
    Ledger ledger;
    CHECK(Contrasted(nodes, ledger).elements.empty());
    CHECK(ledger.All()[0].Get("reason").AsString() == "size");
  }
  const std::vector<Node> declared = {N("X", kPlain, [](Node& n) { n.marks = J("{\"contrast\": \"text\", \"fg\": \"#ffffff\", \"bg\": \"#000000\"}"); })};
  Ledger none;
  Contrasted(declared, none);
  CHECK(none.All()[0].Get("reason").AsString() == "size");
}

TEST_CASE("contrast: wrong marks and ids refuse the export") {
  std::vector<Node> nodes = Menu();
  nodes[1].marks = J("{\"contrast\": \"bogus\"}");
  Ledger a;
  const ScreenResult bad = Contrasted(nodes, a);
  REQUIRE(bad.problems.size() == 1);
  CHECK(bad.problems[0].Equals(J("{\"code\": \"exporter.mark_invalid\", \"path\": \"Menu/P/T\", \"key\": \"contrast\"}")));
  nodes = Menu();
  nodes[1].path = "Menu/" + std::string(70, 'n');
  Ledger b;
  CHECK(Contrasted(nodes, b).problems[0].Get("code").AsString() == "exporter.id_too_long");
  nodes[1].path = "Menu/a b";
  Ledger c;
  CHECK(Contrasted(nodes, c).problems[0].Get("code").AsString() == "exporter.id_invalid");
}

TEST_CASE("a node record with no class is counted under the empty class, never a crash") {
  const std::vector<Node> nodes = {N("A", {})};
  Ledger ledger;
  CHECK(Contrasted(nodes, ledger).counts.omitted == 1);
  CHECK(Laid(nodes, ledger).counts.omitted == 1);
  CHECK(ledger.All()[0].Get("class").AsString().empty());
}

// ---- the layout builder ----------------------------------------------------------------------------------------------

TEST_CASE("layout: boxes, parents, clips and z follow the records") {
  Ledger ledger;
  const ScreenResult built = Laid(Inventory(), ledger);
  SameElements(built, {"{\"id\": \"Inv/Panel\", \"kind\": \"container\", \"interactive\": false, \"x\": 360, \"y\": 140, \"w\": 1200, \"h\": 800, \"clip\": {\"x\": 360, \"y\": 140, \"w\": 1200, \"h\": 800}}",
                       "{\"id\": \"Inv/Panel/Col/Title\", \"kind\": \"text\", \"interactive\": false, \"x\": 380, \"y\": 150, \"w\": 400, \"h\": 48, \"parent\": \"Inv/Panel\"}",
                       "{\"id\": \"Inv/Panel/Col/Use\", \"kind\": \"button\", \"interactive\": true, \"x\": 1360, \"y\": 860, \"w\": 180, \"h\": 56, \"z\": 1, \"parent\": \"Inv/Panel\"}"});
  CHECK(built.interactive == 1);
  CHECK(built.counts.structure == 1);
}

TEST_CASE("layout: scroll containers scroll and a scrolls mark needs a clip") {
  std::vector<Node> nodes = {N("S", {"ScrollContainer", "Container", "Control"}, [](Node& n) {
    n.clips = true;
    n.box = {64, 120, 320, 240};
  })};
  Ledger a;
  CHECK(Laid(nodes, a).elements[0].Get("scrolls").AsBool());
  nodes[0].clips = false;
  Ledger b;
  const ScreenResult loose = Laid(nodes, b);
  CHECK_FALSE(loose.elements[0].Has("scrolls"));
  CHECK_FALSE(loose.elements[0].Has("clip"));
  nodes = {N("C", kPanel, [](Node& n) {
    n.marks = J("{\"layout\": \"container\", \"scrolls\": true}");
    n.clips = true;
  })};
  Ledger c;
  CHECK(Laid(nodes, c).elements[0].Get("scrolls").AsBool());
  nodes[0].clips = false;
  Ledger d;
  const ScreenResult refused = Laid(nodes, d);
  REQUIRE(refused.problems.size() == 1);
  CHECK(refused.problems[0].Equals(J("{\"code\": \"exporter.mark_invalid\", \"path\": \"C\", \"key\": \"scrolls\"}")));
  ClassTable noScroll;
  noScroll.plain = "Control";
  noScroll.layout["Container"] = "container";
  Ledger e;
  const ScreenResult plain = LayoutBuilder::Screen({N("K", {"Container"}, [](Node& n) { n.clips = true; })}, e, noScroll);
  CHECK_FALSE(plain.elements[0].Has("scrolls"));
}

TEST_CASE("layout: text overflow is the engine's report only") {
  Overflow cut;
  cut.lines = 3;
  cut.visible = 1;
  cut.wraps = true;
  cut.textW = 90;
  cut.boxW = 100;
  Overflow wide;
  wide.lines = 1;
  wide.visible = 1;
  wide.trims = true;
  wide.textW = 471;
  wide.boxW = 100;
  Overflow fits = wide;
  fits.textW = 100;
  Overflow plain = wide;
  plain.trims = false;
  CHECK(LayoutBuilder::Overflows(cut));
  CHECK(LayoutBuilder::Overflows(wide));
  CHECK_FALSE(LayoutBuilder::Overflows(fits));
  CHECK_FALSE(LayoutBuilder::Overflows(plain));
  const std::vector<Node> nodes = {N("A", {"Label", "Control"}, [&](Node& n) { n.overflow = cut; }), N("B", {"Label", "Control"}, [&](Node& n) { n.overflow = fits; }),
                                   N("C", kButton, [&](Node& n) { n.overflow = cut; })};
  Ledger ledger;
  const ScreenResult built = Laid(nodes, ledger);
  CHECK(built.elements[0].Get("textOverflow").AsBool());
  REQUIRE(built.elements[1].Has("textOverflow"));
  CHECK_FALSE(built.elements[1].Get("textOverflow").AsBool());
  CHECK_FALSE(built.elements[2].Has("textOverflow"));
}

TEST_CASE("layout: unstable names the boxes that moved between two frames") {
  const std::vector<Node> first = Inventory();
  std::vector<Node> second = Inventory();
  CHECK(LayoutBuilder::Unstable(first, second).empty());
  second[2].box = {380, 150, 401, 48};
  second[3].z = 2;
  CHECK(LayoutBuilder::Unstable(first, second) == Strs{"Inv/Panel/Col/Title", "Inv/Panel/Col/Use"});
  CHECK(LayoutBuilder::Unstable(first, std::vector<Node>(first.begin(), first.begin() + 3)) == Strs{"Inv/Panel/Col/Use"});
  CHECK(LayoutBuilder::Unstable(std::vector<Node>(first.begin(), first.begin() + 2), first) == Strs{"Inv/Panel/Col/Title", "Inv/Panel/Col/Use"});
  std::vector<Node> renamed = Inventory();
  renamed[1].path = "Inv/Panel/Other";
  CHECK(LayoutBuilder::Unstable(first, renamed) == Strs{"Inv/Panel/Col"});
}

TEST_CASE("layout: nodes the format would refuse are counted, not clamped") {
  const std::vector<Node> nodes = {N("A", kButton, [](Node& n) { n.box = {2000000, 0, 10, 10}; }), N("B", kButton, [](Node& n) {
                                     n.box = {0, 0, 10, 10};
                                     n.z = 2000000;
                                   }),
                                   N("C", kButton, [](Node& n) { n.box = {-1000000, 0, 1000000, 10}; })};
  Ledger ledger;
  const ScreenResult built = Laid(nodes, ledger);
  CHECK(built.elements.size() == 1);
  const Strs codes = Codes(ledger);
  CHECK(std::find(codes.begin(), codes.end(), "exporter.element_unresolved:2") != codes.end());
}

TEST_CASE("layout: hidden, skipped and unmarked follow the contrast rules") {
  const std::vector<Node> nodes = {N("A", kButton, [](Node& n) { n.visible = false; }), N("B", kButton, [](Node& n) { n.marks = J("{\"skip\": true}"); }),
                                   N("C", kButton, [](Node& n) { n.parent = 1; }), N("D", {"Range", "Control"}),
                                   N("E", kButton, [](Node& n) { n.box = {0, 0, 5, 0}; }), N("F", kButton, [](Node& n) { n.marks = J("{\"layout\": \"bogus\"}"); })};
  Ledger ledger;
  const ScreenResult built = Laid(nodes, ledger);
  CHECK(built.elements.empty());
  CHECK(built.counts.hidden == 2);
  CHECK(built.counts.skipped == 2);
  CHECK(built.counts.omitted == 1);
  REQUIRE(built.problems.size() == 1);
  CHECK(built.problems[0].Equals(J("{\"code\": \"exporter.mark_invalid\", \"path\": \"F\", \"key\": \"layout\"}")));
  CHECK(Codes(ledger) == Strs{"exporter.element_unmarked:1"});
}

TEST_CASE("layout: ids are refused and the assumed values are said") {
  Ledger a;
  CHECK(Laid({N("a b", kButton)}, a).problems[0].Get("code").AsString() == "exporter.id_invalid");
  Ledger ledger;
  Laid({N("Ok", kButton), N("Ok2", kButton)}, ledger);
  CHECK(Codes(ledger) == Strs{"exporter.element_assumed:2"});
  CHECK(ledger.All()[0].Get("kind").AsString() == "button");
}

TEST_CASE("the problems of a screen stop at twenty") {
  std::vector<Node> labels;
  std::vector<Node> buttons;
  for (int i = 0; i < 30; i++) {
    labels.push_back(Label("bad id " + std::to_string(i), -1, kWhite));
    buttons.push_back(N("bad id " + std::to_string(i), kButton));
  }
  Ledger a;
  CHECK(Contrasted(labels, a, Rgb{0, 0, 0}).problems.size() == 20);
  Ledger b;
  CHECK(Laid(buttons, b).problems.size() == 20);
}

// ---- config, build, write --------------------------------------------------------------------------------------------

namespace {

Value ContrastConfig() { return J("{\"screens\": [{\"id\": \"menu\"}], \"signature\": \"\"}"); }

Value LayoutConfig() { return J("{\"screens\": [{\"id\": \"inv\"}], \"resolutions\": [{\"width\": 1920, \"height\": 1080}], \"signature\": \"\"}"); }

LayoutShot Shot(const std::string& screen, int width, int height, std::vector<Node> nodes, std::vector<Node> next = {}) {
  LayoutShot shot;
  shot.screen = screen;
  shot.width = width;
  shot.height = height;
  shot.nodes = std::move(nodes);
  shot.next = std::move(next);
  return shot;
}

ContrastShot CShot(const std::string& theme, const std::string& screen, std::vector<Node> nodes) {
  ContrastShot shot;
  shot.theme = theme;
  shot.screen = screen;
  shot.nodes = std::move(nodes);
  return shot;
}

std::string With(const std::string& extra) { return "{\"screens\": [{\"id\": \"a\"}], " + extra + "}"; }

std::vector<Node> Exempts(int count) {
  std::vector<Node> nodes;
  for (int i = 0; i < count; i++) nodes.push_back(N("M/E" + std::to_string(i), kPanel, [](Node& n) { n.marks = J("{\"contrast\": \"exempt\"}"); }));
  return nodes;
}

std::string Why(const UiResult& result) {
  std::string out;
  for (const Value& problem : result.problems) out += problem.Get("code").AsString() + ",";
  return out;
}

}  // namespace

TEST_CASE("config: every wrong member is named") {
  const std::vector<std::pair<std::string, const char*>> cases = {
      {"{\"bogus\": 1}", "bogus"}, {"{}", "screens"}, {"{\"screens\": []}", "screens"}, {"{\"screens\": [{\"id\": \"a b\"}]}", "screens"},
      {"{\"screens\": [{\"id\": \"a\"}, {\"id\": \"a\"}]}", "screens"}, {"{\"screens\": [{\"id\": \"a\", \"scene\": \"/abs/x.tscn\"}]}", "screens"},
      {"{\"screens\": [{\"id\": \"a\", \"scene\": \"res://../x.tscn\"}]}", "screens"}, {"{\"screens\": [{\"id\": \"a\", \"scene\": \"res://x.txt\"}]}", "screens"},
      {"{\"screens\": [{\"id\": \"a\", \"scene\": 5}]}", "screens"}, {"{\"screens\": [{\"id\": \"a\", \"backdrop\": \"#11223380\"}]}", "screens"},
      {"{\"screens\": [{\"id\": \"a\", \"extra\": 1}]}", "screens"}, {"{\"screens\": [\"a\"]}", "screens"}, {"{\"screens\": \"a\"}", "screens"},
      {With("\"themes\": []"), "themes"}, {With("\"themes\": [{\"id\": \"x y\"}]"), "themes"}, {With("\"themes\": [{\"id\": \"x\"}, {\"id\": \"x\"}]"), "themes"},
      {With("\"themes\": [{\"id\": \"x\", \"theme\": \"res://t.txt\"}]"), "themes"}, {With("\"themes\": [{\"id\": \"x\", \"name\": 5}]"), "themes"},
      {With("\"themes\": [{\"id\": \"x\", \"bogus\": 1}]"), "themes"}, {With("\"themes\": [1]"), "themes"}, {With("\"themes\": \"x\""), "themes"},
      {With("\"reference\": [0, 10]"), "reference"}, {With("\"reference\": [1920]"), "reference"}, {With("\"reference\": \"x\""), "reference"},
      {With("\"frames\": 0"), "frames"}, {With("\"frames\": 61"), "frames"}, {With("\"frames\": \"2\""), "frames"},
      {With("\"backdrop\": \"#fff\""), "backdrop"}, {With("\"strict\": 1"), "strict"},
      {With("\"stem\": \"a b\""), "stem"}, {With("\"stem\": 4"), "stem"}, {With("\"name\": 5"), "name"}, {With("\"engine\": 5"), "engine"}, {With("\"build\": 5"), "build"},
      {With("\"signature\": \"a\\nb\""), "signature"}, {With("\"signature\": 5"), "signature"}};
  for (const auto& item : cases) CHECK_MESSAGE(UiExport::Check(J(item.first), UiExport::ContrastId, kOpt) == item.second, item.first);
  const std::vector<std::pair<std::string, const char*>> layoutCases = {
      {With("\"x\": 1").substr(0, 0) + "{\"screens\": [{\"id\": \"a\"}]}", "resolutions"},
      {With("\"resolutions\": []"), "resolutions"}, {With("\"resolutions\": [{\"width\": 0, \"height\": 5}]"), "resolutions"}, {With("\"resolutions\": [5]"), "resolutions"},
      {With("\"resolutions\": [{\"width\": 5, \"height\": 5, \"x\": 1}]"), "resolutions"},
      {With("\"resolutions\": [{\"width\": 5, \"height\": 5}, {\"width\": 5, \"height\": 5}]"), "resolutions"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100, \"safe_area\": {\"left\": 100}}]"), "resolutions"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100}], \"safe_area\": {\"left\": 100}"), "safe_area"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100}], \"safe_area\": {\"left\": 9000000000000000000, \"right\": 9000000000000000000}"), "safe_area"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100, \"safe_area\": {\"left\": 9000000000000000000, \"right\": 9000000000000000000}}]"), "resolutions"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100}], \"safe_area\": {\"top\": 9223372036854775807, \"bottom\": 9223372036854775807}"), "safe_area"},
      {With("\"resolutions\": [{\"width\": 32768, \"height\": 32768}], \"safe_area\": {\"left\": 32769}"), "safe_area"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100}], \"safe_area\": {\"left\": -1}"), "safe_area"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100}], \"safe_area\": {\"middle\": 1}"), "safe_area"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100}], \"safe_area\": 5"), "safe_area"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100}], \"safe_area\": {\"left\": \"x\"}"), "safe_area"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 100, \"safe_area\": 5}]"), "resolutions"},
      {With("\"resolutions\": [{\"width\": 100, \"height\": 40000}]"), "resolutions"}};
  for (const auto& item : layoutCases) CHECK_MESSAGE(UiExport::Check(J(item.first), UiExport::LayoutId, kOpt) == item.second, item.first);
  const Value good = J("{\"screens\": [{\"id\": \"a\", \"scene\": \"res://x.tscn\", \"backdrop\": \"#102030\"}], \"themes\": [{\"id\": \"dark\", \"name\": \"Dark\", \"theme\": \"res://t.tres\"}], "
                       "\"reference\": [1920, 1080], \"frames\": 2, \"strict\": true, \"stem\": \"ui\", \"name\": \"n\", \"engine\": \"e\", \"build\": \"b\", \"backdrop\": \"#000000\"}");
  CHECK(UiExport::Check(good, UiExport::ContrastId, kOpt).empty());
  CHECK(UiExport::Check(J(With("\"resolutions\": [{\"width\": 100, \"height\": 100}, {\"width\": 200, \"height\": 200, \"safe_area\": {\"left\": 5}}], \"safe_area\": {\"top\": 5}")),
                        UiExport::LayoutId, kOpt).empty());
  CHECK(UiExport::Contrast(J("{\"bogus\": 1}"), {}, kOpt).problems[0].Get("code").AsString() == "exporter.config_invalid");
  CHECK(UiExport::Layout(J(With("\"signature\": \"\"")), {}, kOpt).problems[0].Get("key").AsString() == "resolutions");
  const UiOptions defaults;
  CHECK(UiExport::Check(J("{\"screens\": [{\"id\": \"a\", \"scene\": \"Assets/a.unity\"}]}"), UiExport::ContrastId, defaults).empty());
  CHECK(UiExport::Check(J("{\"screens\": [{\"id\": \"a\", \"scene\": \"Assets\\\\a.unity\"}]}"), UiExport::ContrastId, defaults) == "screens");
}

TEST_CASE("contrast: one file per theme named by the theme with labels cleaned") {
  const Value config = J("{\"screens\": [{\"id\": \"menu\"}], \"themes\": [{\"id\": \"dark\", \"name\": \"Dark\\u0007 theme\"}, {\"id\": \"bright\"}], "
                         "\"engine\": \"godot 4.8 stable\", \"build\": \"\\u0001\"}");
  const UiResult built = UiExport::Contrast(config, {CShot("dark", "menu", Menu()), CShot("bright", "menu", Menu())}, kOpt);
  REQUIRE_MESSAGE(built.ok, Why(built));
  REQUIRE(built.files.size() == 2);
  CHECK(built.files[0].stem == "ui-dark");
  CHECK(built.files[1].stem == "ui-bright");
  CHECK(built.files[0].model.Get("export").Equals(J("{\"name\": \"Dark theme\", \"engine\": \"godot 4.8 stable\"}")));
  CHECK(built.files[1].model.Get("export").Equals(J("{\"name\": \"bright\", \"engine\": \"godot 4.8 stable\"}")));
  CHECK(built.files[0].model.Get("x-exporter").AsString() == Exporter::Signature());
  CHECK(built.summary.Get("files").AsInt() == 2);
  const UiResult bare = UiExport::Contrast(ContrastConfig(), {CShot("default", "menu", Menu())}, kOpt);
  CHECK(bare.files[0].model.Keys() == Strs{"screens"});
}

TEST_CASE("contrast: a screen over the element cap and a split over four files") {
  const std::vector<Node> big = Exempts(3000);
  const UiResult one = UiExport::Contrast(J("{\"screens\": [{\"id\": \"a\"}, {\"id\": \"b\"}], \"signature\": \"\"}"), {CShot("default", "a", big), CShot("default", "b", big)}, kOpt);
  REQUIRE(one.ok);
  CHECK(one.files.size() == 2);
  CHECK(one.files[0].model.Get("screens").Size() == 1);
  CHECK(one.files[1].model.Get("screens").Size() == 1);
  std::vector<ContrastShot> shots;
  for (const char* theme : {"x", "y", "z"}) {
    shots.push_back(CShot(theme, "a", big));
    shots.push_back(CShot(theme, "b", big));
  }
  const UiResult many = UiExport::Contrast(
      J("{\"screens\": [{\"id\": \"a\"}, {\"id\": \"b\"}], \"themes\": [{\"id\": \"x\"}, {\"id\": \"y\"}, {\"id\": \"z\"}], \"signature\": \"\"}"), shots, kOpt);
  CHECK_FALSE(many.ok);
  REQUIRE(many.problems.size() == 1);
  CHECK(many.problems[0].Equals(J("{\"code\": \"exporter.limit_exports\", \"count\": 6, \"limit\": 4}")));
  const UiResult refused = UiExport::Contrast(J("{\"screens\": [{\"id\": \"a\"}], \"signature\": \"\"}"), {CShot("default", "a", Exempts(5001))}, kOpt);
  REQUIRE_FALSE(refused.problems.empty());
  CHECK(refused.problems[0].Equals(J("{\"code\": \"exporter.limit_elements\", \"screen\": \"a\", \"count\": 5001, \"limit\": 5000}")));
}

TEST_CASE("layout: one layout per screen and resolution with the safe area from insets") {
  const Value config = J("{\"screens\": [{\"id\": \"inv\"}], \"resolutions\": [{\"width\": 1920, \"height\": 1080}, "
                         "{\"width\": 3440, \"height\": 1440, \"safe_area\": {\"left\": 120, \"right\": 120}}, {\"width\": 800, \"height\": 600, \"safe_area\": {}}], "
                         "\"safe_area\": {\"top\": 10}, \"name\": \"Inventory\", \"signature\": \"\"}");
  const UiResult built = UiExport::Layout(config, {Shot("inv", 1920, 1080, Inventory()), Shot("inv", 3440, 1440, Inventory()), Shot("inv", 800, 600, Inventory())}, kOpt);
  REQUIRE_MESSAGE(built.ok, Why(built));
  const Value& layouts = built.files[0].model.Get("layouts");
  CHECK(layouts.At(0).Get("safeArea").Equals(J("{\"x\": 0, \"y\": 10, \"w\": 1920, \"h\": 1070}")));
  CHECK(layouts.At(1).Get("safeArea").Equals(J("{\"x\": 120, \"y\": 0, \"w\": 3200, \"h\": 1440}")));
  CHECK_FALSE(layouts.At(2).Has("safeArea"));
  CHECK(built.files[0].model.Get("export").Equals(J("{\"name\": \"Inventory\"}")));
  CHECK(built.files[0].stem == "ui");
}

TEST_CASE("layout: limits per layout and a split by the export caps") {
  const auto thousand = [](int n) {
    std::vector<Node> nodes;
    for (int i = 0; i < n; i++) nodes.push_back(N("E" + std::to_string(i), {"Label", "Control"}));
    return nodes;
  };
  const auto sizes = [](int n) {
    std::string list = "[";
    for (int i = 0; i < n; i++) list += std::string(i == 0 ? "" : ", ") + "{\"width\": " + std::to_string(1000 + i) + ", \"height\": 600}";
    return list + "]";
  };
  std::vector<LayoutShot> shots;
  for (int i = 0; i < 11; i++) shots.push_back(Shot("a", 1000 + i, 600, thousand(1000)));
  const UiResult split = UiExport::Layout(J("{\"screens\": [{\"id\": \"a\"}], \"resolutions\": " + sizes(11) + ", \"signature\": \"\"}"), shots, kOpt);
  REQUIRE_MESSAGE(split.ok, Why(split));
  CHECK(split.files.size() == 2);
  CHECK(split.files[0].model.Get("layouts").Size() == 10);
  CHECK(split.files[1].model.Get("layouts").Size() == 1);
  const std::string one = "[{\"width\": 640, \"height\": 360}]";
  const UiResult refused = UiExport::Layout(J("{\"screens\": [{\"id\": \"a\"}], \"resolutions\": " + one + ", \"signature\": \"\"}"), {Shot("a", 640, 360, thousand(1001))}, kOpt);
  CHECK(refused.problems[0].Equals(J("{\"code\": \"exporter.limit_elements\", \"screen\": \"a 640x360\", \"count\": 1001, \"limit\": 1000}")));
  std::vector<Node> buttons;
  for (int i = 0; i < 257; i++) buttons.push_back(N("B" + std::to_string(i), kButton));
  const UiResult many = UiExport::Layout(J("{\"screens\": [{\"id\": \"a\"}], \"resolutions\": " + one + ", \"signature\": \"\"}"), {Shot("a", 640, 360, buttons)}, kOpt);
  CHECK(many.problems[0].Equals(J("{\"code\": \"exporter.limit_interactive\", \"screen\": \"a 640x360\", \"count\": 257, \"limit\": 256}")));
  std::vector<LayoutShot> forty;
  for (int i = 0; i < 41; i++) forty.push_back(Shot("a", 1000 + i, 600, thousand(1000)));
  const UiResult five = UiExport::Layout(J("{\"screens\": [{\"id\": \"a\"}], \"resolutions\": " + sizes(41) + ", \"signature\": \"\"}"), forty, kOpt);
  REQUIRE(five.problems.size() == 1);
  CHECK(five.problems[0].Equals(J("{\"code\": \"exporter.limit_exports\", \"count\": 5, \"limit\": 4}")));
}

TEST_CASE("layout: a deep parent chain is the validator's to refuse") {
  std::vector<Node> nodes;
  for (int i = 0; i < 18; i++) nodes.push_back(N("N" + std::to_string(i), {"Panel", "Control"}, [&](Node& n) {
    n.parent = static_cast<int>(nodes.size()) - 1;
    n.clips = true;
  }));
  const UiResult built = UiExport::Layout(LayoutConfig(), {Shot("inv", 1920, 1080, nodes)}, kOpt);
  CHECK_FALSE(built.ok);
  CHECK(built.problems[0].Get("code").AsString() == "exporter.model_invalid");
  CHECK(built.problems[0].Get("problem").AsString() == "too_deep");
}

TEST_CASE("layout: a moving layout is said and strict refuses it") {
  std::vector<Node> second = Inventory();
  second[2].box = {380, 150, 401, 48};
  const std::vector<LayoutShot> shots = {Shot("inv", 1920, 1080, Inventory(), second)};
  const UiResult built = UiExport::Layout(LayoutConfig(), shots, kOpt);
  CHECK(built.ok);
  int unstable = 0;
  for (const Value& note : built.notes) unstable += note.Get("code").AsString() == "exporter.layout_unstable" ? 1 : 0;
  CHECK(unstable == 1);
  Value strictConfig = LayoutConfig();
  strictConfig.Set("strict", Value::Bool(true));
  const UiResult strict = UiExport::Layout(strictConfig, shots, kOpt);
  CHECK_FALSE(strict.ok);
  REQUIRE(strict.problems.size() == 1);
  CHECK(strict.problems[0].Equals(J("{\"code\": \"exporter.strict_failed\", \"count\": 1}")));
  CHECK(strict.files.empty());
}

TEST_CASE("strict refuses any omission but not an assumption") {
  Value config = ContrastConfig();
  const std::vector<ContrastShot> shots = {CShot("default", "menu", Menu())};
  CHECK(UiExport::Contrast(config, shots, kOpt).ok);
  config.Set("strict", Value::Bool(true));
  CHECK(UiExport::Contrast(config, shots, kOpt).ok);
  std::vector<Node> nodes = Menu();
  nodes.push_back(N("Menu/Img", {"TextureRect", "Control"}));
  const std::vector<ContrastShot> withImage = {CShot("default", "menu", nodes)};
  const UiResult refused = UiExport::Contrast(config, withImage, kOpt);
  CHECK_FALSE(refused.ok);
  REQUIRE(refused.problems.size() == 1);
  CHECK(refused.problems[0].Equals(J("{\"code\": \"exporter.strict_failed\", \"count\": 1}")));
  CHECK(refused.files.empty());
  config.Erase("strict");
  CHECK(UiExport::Contrast(config, withImage, kOpt).ok);
}

TEST_CASE("strict refuses a background that is unknown and an element that is unresolved") {
  Value config = ContrastConfig();
  config.Set("strict", Value::Bool(true));
  const std::vector<Node> unknownBackground = {Panel("M/P", -1, {32, 32, 32, 0}), Label("M/P/T", 0, kWhite)};
  const UiResult refused = UiExport::Contrast(config, {CShot("default", "menu", unknownBackground)}, kOpt);
  CHECK_FALSE(refused.ok);
  CHECK(refused.problems[0].Equals(J("{\"code\": \"exporter.strict_failed\", \"count\": 1}")));
  CHECK(refused.notes[0].Get("code").AsString() == "exporter.background_unknown");
  CHECK(UiExport::Contrast(ContrastConfig(), {CShot("default", "menu", unknownBackground)}, kOpt).ok);
  std::vector<Node> noSize = Menu();
  noSize[1].text->size = 0;
  const UiResult unresolved = UiExport::Contrast(config, {CShot("default", "menu", noSize)}, kOpt);
  CHECK_FALSE(unresolved.ok);
  CHECK(unresolved.problems[0].Equals(J("{\"code\": \"exporter.strict_failed\", \"count\": 1}")));
  Value layoutConfig = LayoutConfig();
  layoutConfig.Set("strict", Value::Bool(true));
  const UiResult layout = UiExport::Layout(layoutConfig, {Shot("inv", 1920, 1080, {N("A", kButton, [](Node& n) { n.box = {2000000, 0, 10, 10}; })})}, kOpt);
  CHECK_FALSE(layout.ok);
  CHECK(layout.problems[0].Get("count").AsInt() == 1);
}

TEST_CASE("write writes every file or none and never overwrites") {
  const std::string folder = Env::Scratch("ui-write");
  const UiResult built = UiExport::Contrast(J("{\"screens\": [{\"id\": \"menu\"}], \"themes\": [{\"id\": \"dark\"}, {\"id\": \"bright\"}], \"signature\": \"\"}"),
                                            {CShot("dark", "menu", Menu()), CShot("bright", "menu", Menu())}, kOpt);
  REQUIRE(built.ok);
  const UiResult written = UiExport::Write(built, folder);
  CHECK(written.ok);
  CHECK(written.paths.size() == 2);
  CHECK(FilesWith(folder, ".json") == Strs{"ui-bright-001.ui-contrast.json", "ui-dark-001.ui-contrast.json"});
  CHECK(UiExport::Write(built, folder).ok);
  CHECK(FilesWith(folder, ".json") == Strs{"ui-bright-001.ui-contrast.json", "ui-bright-002.ui-contrast.json", "ui-dark-001.ui-contrast.json", "ui-dark-002.ui-contrast.json"});
  UiResult bad;
  bad.ok = true;
  UiFile broken;
  broken.id = "ui_contrast";
  broken.stem = "x";
  broken.model = J("{\"screens\": []}");
  bad.files.push_back(broken);
  const UiResult refused = UiExport::Write(bad, folder);
  CHECK_FALSE(refused.ok);
  CHECK(refused.problems[0].Get("code").AsString() == "exporter.model_invalid");
  CHECK(FilesWith(folder, ".json").size() == 4);
  UiResult notBuilt;
  notBuilt.problems.push_back(J("{\"code\": \"x\"}"));
  CHECK(UiExport::Write(notBuilt, folder).problems[0].Get("code").AsString() == "x");
  const UiResult missing = UiExport::Write(built, (fs::temp_directory_path() / "shipcheck-none-e22").generic_string());
  CHECK_FALSE(missing.ok);
  CHECK(missing.problems[0].Get("code").AsString() == "exporter.destination_missing");
  UiResult second;
  second.ok = true;
  second.files.push_back(built.files[0]);
  second.files.push_back(broken);
  const std::string other = Env::Scratch("ui-write2");
  CHECK_FALSE(UiExport::Write(second, other).ok);
  CHECK(FilesWith(other, ".json").empty());
  Env::Remove(folder);
  Env::Remove(other);
}

TEST_CASE("a file that cannot be written after others were checked is reported with its problem") {
  const std::string folder = Env::Scratch("ui-write3");
  const UiResult built = UiExport::Contrast(J("{\"screens\": [{\"id\": \"menu\"}], \"themes\": [{\"id\": \"dark\"}, {\"id\": \"bright\"}], \"signature\": \"\"}"),
                                            {CShot("dark", "menu", Menu()), CShot("bright", "menu", Menu())}, kOpt);
  REQUIRE(built.ok);
  fs::permissions(folder, fs::perms::owner_read | fs::perms::owner_exec, fs::perm_options::replace);
  const UiResult refused = UiExport::Write(built, folder);
  CHECK_FALSE(refused.ok);
  CHECK_FALSE(refused.problems.empty());
  fs::permissions(folder, fs::perms::owner_all, fs::perm_options::replace);
  Env::Remove(folder);
}

TEST_CASE("the build is deterministic") {
  const std::vector<ContrastShot> shots = {CShot("default", "menu", Menu())};
  const Encoded a = Exporter::Encode("ui_contrast", UiExport::Contrast(ContrastConfig(), shots, kOpt).files[0].model);
  const Encoded b = Exporter::Encode("ui_contrast", UiExport::Contrast(ContrastConfig(), shots, kOpt).files[0].model);
  CHECK(a.ok);
  CHECK(a.bytes == b.bytes);
}

TEST_CASE("more than twenty problems over many screens are cut at twenty") {
  std::vector<Node> bad;
  for (int i = 0; i < 30; i++) bad.push_back(Label("bad id " + std::to_string(i), -1, kWhite));
  const UiResult built = UiExport::Contrast(J("{\"screens\": [{\"id\": \"a\"}, {\"id\": \"b\"}], \"signature\": \"\"}"), {CShot("default", "a", bad), CShot("default", "b", bad)}, kOpt);
  CHECK_FALSE(built.ok);
  CHECK(built.problems.size() == 20);
}

// ---- the section 8.2 samples -----------------------------------------------------------------------------------------

namespace {

// The node records that give `screen` of a sample contrast export: a flat panel of the element's `bg` behind a text or a
// component (the fill of the component is its `fg`), a plain node for an exempt one.
std::vector<Node> ContrastRecords(const Value& screen) {
  std::vector<Node> nodes;
  const Value& elements = screen.Get("elements");
  for (std::size_t i = 0; i < elements.Size(); i++) {
    const Value& element = elements.At(i);
    Value marks = Value::Object();
    marks.Set("contrast", element.Get("kind"));
    const std::string id = element.Get("id").AsString();
    const std::string kind = element.Get("kind").AsString();
    if (kind == "exempt") {
      nodes.push_back(N(id, kPlain, [&](Node& n) { n.marks = marks; }));
      continue;
    }
    nodes.push_back(Panel(id + "/behind", -1, *Colour::Parse(element.Get("bg"))));
    const int parent = static_cast<int>(nodes.size()) - 1;
    if (kind == "text") {
      nodes.push_back(N(id, {"Label", "Control"}, [&](Node& n) {
        n.parent = parent;
        n.marks = marks;
        TextInfo text;
        text.fg = *Colour::Parse(element.Get("fg"));
        text.size = static_cast<int>(element.Get("sizePx").AsInt());
        text.weight = element.Has("weight") ? static_cast<int>(element.Get("weight").AsInt()) : 400;
        n.text = text;
      }));
    } else {
      nodes.push_back(Panel(id, parent, *Colour::Parse(element.Get("fg")), [&](Node& n) { n.marks = marks; }));
    }
  }
  return nodes;
}

// The node records of one layout of a sample: marks give the kind and the flag, the box is the sample's.
std::vector<Node> LayoutRecords(const Value& layout) {
  std::vector<Node> nodes;
  std::map<std::string, int> index;
  const Value& elements = layout.Get("elements");
  for (std::size_t i = 0; i < elements.Size(); i++) {
    const Value& element = elements.At(i);
    Value marks = Value::Object();
    marks.Set("layout", element.Get("kind"));
    marks.Set("interactive", element.Get("interactive"));
    if (element.Has("scrolls") && element.Get("scrolls").AsBool()) marks.Set("scrolls", Value::Bool(true));
    const std::array<int, 4> box = {static_cast<int>(element.Get("x").AsInt()), static_cast<int>(element.Get("y").AsInt()), static_cast<int>(element.Get("w").AsInt()),
                                    static_cast<int>(element.Get("h").AsInt())};
    const int parent = element.Has("parent") ? index.at(element.Get("parent").AsString()) : -1;
    nodes.push_back(N(element.Get("id").AsString(), kPlain, [&](Node& n) {
      n.parent = parent;
      n.box = box;
      n.z = element.Has("z") ? static_cast<int>(element.Get("z").AsInt()) : 0;
      n.marks = marks;
      n.clips = element.Has("clip");
      if (element.Has("textOverflow")) {
        Overflow overflow;
        overflow.lines = element.Get("textOverflow").AsBool() ? 2 : 1;
        overflow.visible = 1;
        overflow.wraps = true;
        overflow.textW = 10;
        overflow.boxW = 20;
        n.overflow = overflow;
      }
    }));
    index[element.Get("id").AsString()] = static_cast<int>(nodes.size()) - 1;
  }
  return nodes;
}

}  // namespace

TEST_CASE("the section 8.2 contrast samples rebuilt from records equal the vectors byte for byte") {
  for (const char* profile : {"complete", "broken"}) {
    const std::string path = Env::Conformance() + "/ui-contrast/" + profile + ".expected.json";
    const Value expected = Vectors::Load(path);
    Value screens = Value::Array();
    std::vector<ContrastShot> shots;
    for (std::size_t i = 0; i < expected.Get("screens").Size(); i++) {
      const Value& screen = expected.Get("screens").At(i);
      Value entry = Value::Object();
      entry.Set("id", screen.Get("id"));
      screens.Push(entry);
      shots.push_back(CShot("sample", screen.Get("id").AsString(), ContrastRecords(screen)));
    }
    Value config = Value::Object();
    config.Set("screens", screens);
    Value theme = Value::Object();
    theme.Set("id", Value::String("sample"));
    theme.Set("name", expected.Get("export").Get("name"));
    Value themes = Value::Array();
    themes.Push(theme);
    config.Set("themes", themes);
    config.Set("signature", Value::String(""));
    const UiResult built = UiExport::Contrast(config, shots, kOpt);
    REQUIRE_MESSAGE(built.ok, profile << ": " << Why(built));
    REQUIRE(built.files.size() == 1);
    CHECK_MESSAGE(Env::Read(path) == Exporter::Encode("ui_contrast", built.files[0].model).bytes, profile);
  }
}

TEST_CASE("the section 8.2 layout samples rebuilt from records equal the vectors byte for byte") {
  for (const char* profile : {"complete", "broken"}) {
    const std::string path = Env::Conformance() + "/layout-stress/" + profile + ".expected.json";
    const Value expected = Vectors::Load(path);
    Value layouts = Value::Array();
    for (std::size_t i = 0; i < expected.Get("layouts").Size(); i++) {
      const Value& layout = expected.Get("layouts").At(i);
      const Value& viewport = layout.Get("viewport");
      Value size = Value::Object();
      size.Set("width", viewport.Get("width"));
      size.Set("height", viewport.Get("height"));
      if (layout.Has("safeArea")) {
        const Value& area = layout.Get("safeArea");
        Value insets = Value::Object();
        insets.Set("left", area.Get("x"));
        insets.Set("top", area.Get("y"));
        insets.Set("right", Value::Int(viewport.Get("width").AsInt() - area.Get("x").AsInt() - area.Get("w").AsInt()));
        insets.Set("bottom", Value::Int(viewport.Get("height").AsInt() - area.Get("y").AsInt() - area.Get("h").AsInt()));
        size.Set("safe_area", insets);
      }
      Value screen = Value::Object();
      screen.Set("id", layout.Get("screen"));
      Value screenList = Value::Array();
      screenList.Push(screen);
      Value sizes = Value::Array();
      sizes.Push(size);
      Value config = Value::Object();
      config.Set("screens", screenList);
      config.Set("resolutions", sizes);
      config.Set("name", expected.Get("export").Get("name"));
      config.Set("signature", Value::String(""));
      const LayoutShot shot = Shot(layout.Get("screen").AsString(), static_cast<int>(viewport.Get("width").AsInt()), static_cast<int>(viewport.Get("height").AsInt()), LayoutRecords(layout));
      const UiResult built = UiExport::Layout(config, {shot}, kOpt);
      REQUIRE_MESSAGE(built.ok, profile << ": " << Why(built));
      layouts.Push(built.files[0].model.Get("layouts").At(0));
    }
    Value model = Value::Object();
    Value labels = Value::Object();
    labels.Set("name", expected.Get("export").Get("name"));
    model.Set("export", labels);
    model.Set("layouts", layouts);
    CHECK_MESSAGE(Env::Read(path) == Exporter::Encode("layout_stress", model).bytes, profile);
  }
}

TEST_CASE("an inset beyond the largest viewport is refused before any sum is made") {
  // Regression: insets of 9e18 made `width - left - right` and the sum of the four insets overflow int64 (UBSan).
  const Value config = J("{\"screens\": [{\"id\": \"a\"}], \"resolutions\": [{\"width\": 100, \"height\": 100}], "
                         "\"safe_area\": {\"left\": 9000000000000000000, \"right\": 9000000000000000000, \"top\": 9000000000000000000, \"bottom\": 9000000000000000000}, \"signature\": \"\"}");
  CHECK(UiExport::Check(config, UiExport::LayoutId, kOpt) == "safe_area");
  const UiResult built = UiExport::Layout(config, {Shot("a", 100, 100, {})}, kOpt);
  CHECK_FALSE(built.ok);
  CHECK(built.problems[0].Equals(J("{\"code\": \"exporter.config_invalid\", \"key\": \"safe_area\"}")));
  Value own = J("{\"screens\": [{\"id\": \"a\"}], \"resolutions\": [{\"width\": 100, \"height\": 100, \"safe_area\": {\"left\": 9000000000000000000, \"right\": 9000000000000000000}}], \"signature\": \"\"}");
  CHECK(UiExport::Check(own, UiExport::LayoutId, kOpt) == "resolutions");
  // The largest viewport with the largest insets that still leave a pixel is accepted.
  CHECK(UiExport::Check(J("{\"screens\": [{\"id\": \"a\"}], \"resolutions\": [{\"width\": 32768, \"height\": 32768}], \"safe_area\": {\"left\": 32767}}"), UiExport::LayoutId, kOpt).empty());
}

TEST_CASE("a parent that is not an earlier record is refused, never followed") {
  // Regression: a parent past the end read out of bounds and a parent listed after its child looped forever.
  for (const int parent : {1, 2, 5, 1000000, 0}) {
    std::vector<Node> nodes = Menu();
    nodes[0].parent = parent == 0 ? 0 : parent;  // 0: a node that is its own parent
    Ledger a;
    const ScreenResult contrast = Contrasted(nodes, a, Rgb{0, 0, 0});
    REQUIRE_MESSAGE(contrast.problems.size() >= 1, parent);
    CHECK(contrast.problems[0].Equals(J("{\"code\": \"exporter.mark_invalid\", \"path\": \"Menu/P\", \"key\": \"parent\"}")));
    Ledger b;
    std::vector<Node> boxes = {N("A", kButton), N("B", kButton)};
    boxes[0].parent = parent;
    const ScreenResult layout = Laid(boxes, b);
    REQUIRE_MESSAGE(layout.problems.size() >= 1, parent);
    CHECK(layout.problems[0].Equals(J("{\"code\": \"exporter.mark_invalid\", \"path\": \"A\", \"key\": \"parent\"}")));
  }
  // A child listed before its parent: the child is refused, the parent is judged on its own.
  std::vector<Node> nodes = {Label("Child", 1, kWhite), Panel("Parent", -1, {0, 0, 0, 255})};
  Ledger ledger;
  const ScreenResult built = Contrasted(nodes, ledger, Rgb{0, 0, 0});
  CHECK(built.problems.size() == 1);
  // A node whose parent was itself refused does not make the walk loop.
  std::vector<Node> chain = {Panel("A", -1, {0, 0, 0, 255}), Panel("B", 3, {0, 0, 0, 255}), Label("C", 1, kWhite), Label("D", 2, kWhite)};
  Ledger other;
  const ScreenResult walked = Contrasted(chain, other, Rgb{0, 0, 0});
  CHECK(walked.problems.size() >= 1);
  std::vector<Node> layers = {N("A", kButton), N("B", kPanel, [](Node& n) { n.parent = 3; }), N("C", kButton, [](Node& n) { n.parent = 1; }), N("D", kButton, [](Node& n) { n.parent = 2; })};
  Ledger third;
  CHECK(Laid(layers, third).problems.size() >= 1);
}
