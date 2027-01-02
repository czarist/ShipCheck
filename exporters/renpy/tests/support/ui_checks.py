"""The checks of the Ren'Py UI contrast export and the manifest command (docs/exporters.md 14.2, 14.6, E29) that run twice, as the
checks of shared.py do: as `unittest` tests at level 1 (tests/unit/test_ui.py wraps each `check_*` function) and as plain calls on
the interpreter inside the Ren'Py SDK at level 2 (tools/run_level2.py). A check raises AssertionError. The engine is a set of fake
renders and displayables whose attributes are the ones measured in the real engine (shipcheck/uiwalk.py); the real engine is
level 4."""

import os
import sys

from shipcheck import manifest_command
from shipcheck import ui as ui_module
from shipcheck import uiwalk
from shipcheck import watchdog
from shipcheck import wire
from shipcheck.core import exporter
from shipcheck.core import messages
from shipcheck.core.formats import layout_stress
from shipcheck.core.formats import ui_contrast
from shipcheck.core.ui import backdrop
from shipcheck.core.ui import colours
from shipcheck.core.ui import contrast_export
from shipcheck.core.ui import contrast_screen
from shipcheck.core.ui import layout_screen
from shipcheck.core.ui import ledger as ledger_module
from shipcheck.core.ui import marks

from . import vectors
from .capture_checks import MS, Host, Settings
from .shared import eq, ok, put, scratch


# ---------------------------------------------------------------- fake engine objects (the attributes measured in 8.6.2)

class Style:
    def __init__(self, **members):
        self.color = (255, 255, 255, 255)
        self.size = 22
        self.bold = False
        self.background = None
        self.__dict__.update(members)


class Displayable:
    def __init__(self, **style):
        self.style = Style(**style)


class ScreenDisplayable(Displayable):
    pass


class MultiBox(Displayable):
    pass


class Window(Displayable):
    pass


class Button(Window):
    pass


class Solid(Displayable):
    def __init__(self, color):
        Displayable.__init__(self)
        self.color = color


class Image(Displayable):
    pass


class Text(Displayable):
    def __init__(self, words, **style):
        Displayable.__init__(self, **style)
        self.text = [words]


class Render:
    def __init__(self, shown=(), children=(), width=100, height=20, alpha=1.0, clips=False):
        self.render_of = list(shown)
        self.children = list(children)
        self.width = width
        self.height = height
        self.alpha = alpha
        self.xclipping = clips
        self.yclipping = False


class Texture:
    """A `GL2Model` of the real engine: a child that is not a `Render` and has no `render_of`."""


def child(render, x=0, y=0):
    return (render, x, y, None, None)


def text_render(words, x=0, y=0, width=120.0, height=29.0, **style):
    displayable = Text(words, **style)
    return displayable, child(Render([displayable], [child(Texture())], width, height), x, y)


def hud():
    """A screen like the measured one: a Frame with a flat fill holding a vbox of a text, a textbutton, a flat patch and a tagged
    text. Returns (root render, widgets by id, the displayables by name)."""
    score, score_render = text_render("Score 100", 10, 10, color=(128, 128, 128, 255), size=24)
    start_text, start_inner = text_render("Start", 0, 0, 57.0, 27.0)
    button = Button()
    button_render = child(Render([button], [start_inner], 57.0, 27.0), 10, 39)
    patch = Solid((255, 0, 0, 255))
    patch_render = child(Render([patch], [child(Texture())], 50.0, 20.0), 10, 66)
    tagged, tagged_render = text_render("{color=#f00}red{/color} tail", 10, 86, 79.0, 27.0)
    frame = Window(background=Solid((32, 32, 32, 255)))
    inner = MultiBox()
    box_render = child(Render([inner], [score_render, button_render, patch_render, tagged_render], 120.0, 130.0), 10, 10)
    frame_render = child(Render([frame], [child(Render([frame.style.background], [child(Texture())], 140.0, 150.0)), box_render], 140.0, 150.0))
    root_box = MultiBox()
    root = Render([ScreenDisplayable()], [child(Render([root_box], [frame_render], 1280.0, 720.0))], 1280.0, 720.0)
    widgets = {"score": score, "go": start_text, "tagged": tagged}
    return root, widgets, {"score": score, "start": start_text, "button": button, "patch": patch, "tagged": tagged, "frame": frame}


def walked(declared=None):
    root, widgets, _ = hud()
    return uiwalk.walk(root, Render, widgets, "hud", declared or {})


def node_named(found, path):
    for node in found["nodes"]:
        if node["path"] == path:
            return node
    raise AssertionError("no node " + path + " in " + str([node["path"] for node in found["nodes"]]))


# ---------------------------------------------------------------- the core pieces

def check_colours_are_integers_and_compose_the_way_the_format_says():
    eq(colours.scale(255, 255), 255, "full times full")
    eq(colours.scale(255, 0), 0, "full times nothing")
    eq(colours.scale(100, 128), 50, "a half rounds to the nearest")
    eq(colours.tint([10, 20, 30, 255], [255, 255, 255, 128]), [10, 20, 30, 128], "alpha scaled")
    eq(colours.over([255, 0, 0, 128], [0, 0, 255]), [128, 0, 127], "a translucent red over blue, c = floor((a*f + (255-a)*b + 127)/255)")
    eq(colours.over([9, 9, 9, 255], [200, 200, 200]), [9, 9, 9, 255][0:3], "opaque covers")
    eq(colours.to_hex([1, 171, 255, 255]), "#01abff", "lower case, no alpha at 255")
    eq(colours.to_hex([1, 171, 255, 128]), "#01abff80", "alpha below 255 is written")
    eq(colours.parse("#01ABff"), [1, 171, 255, 255], "either case")
    eq(colours.parse("#01abff80"), [1, 171, 255, 128], "with alpha")
    for bad in ["01abff", "#01abf", "#01abff8", "#01abff\n", "#gggggg", 5, None]:
        eq(colours.parse(bad), [], "not a colour: " + repr(bad))
    ok(colours.valid_channels((1, 2, 3, 4)) and colours.valid_channels([0, 0, 0, 255]), "four channels")
    for bad in [(1, 2, 3), (1, 2, 3, 256), (1, 2, 3, -1), (1, 2, 3, True), "abcd", (1, 2, 3, 4, 5)]:
        ok(not colours.valid_channels(bad), "not four channels: " + repr(bad))


def check_the_colour_behind_an_element_is_flat_or_unknown_never_guessed():
    flat = {"state": "flat", "rgba": [10, 20, 30, 255]}
    eq(backdrop.resolve([flat], []), {"ok": True, "rgb": [10, 20, 30]}, "the nearest opaque fill")
    eq(backdrop.resolve([{"state": "none", "rgba": [0, 0, 0, 0]}, flat], []), {"ok": True, "rgb": [10, 20, 30]}, "a layer that draws nothing is passed")
    eq(backdrop.resolve([{"state": "flat", "rgba": [1, 1, 1, 0]}, flat], [])["rgb"], [10, 20, 30], "a clear layer is passed")
    eq(backdrop.resolve([{"state": "unknown", "rgba": [0, 0, 0, 0]}, flat], []), {"ok": False, "reason": "unknown_layer"}, "an image before the fill: unknown")
    half = {"state": "flat", "rgba": [255, 255, 255, 128]}
    eq(backdrop.resolve([half, flat], [])["rgb"], colours.over([255, 255, 255, 128], [10, 20, 30]), "a translucent layer over the fill")
    eq(backdrop.resolve([half], [0, 0, 0]), {"ok": True, "rgb": colours.over([255, 255, 255, 128], [0, 0, 0])}, "over the declared backdrop")
    eq(backdrop.resolve([], [1, 2, 3]), {"ok": True, "rgb": [1, 2, 3]}, "the backdrop alone")
    eq(backdrop.resolve([half], []), {"ok": False, "reason": "no_opaque_layer"}, "no opaque layer and no backdrop")


def check_the_ledger_counts_each_code_and_key_once_with_the_first_parameters():
    ledger = ledger_module.Ledger()
    ledger.add("exporter.element_unmarked", "Image", {"element": "a", "class": "Image"})
    ledger.add("exporter.element_unmarked", "Image", {"element": "b", "class": "Image"})
    ledger.add("exporter.element_unmarked", "Movie", {"element": "c", "class": "Movie"})
    eq(ledger.all(), [{"code": "exporter.element_unmarked", "count": 2, "element": "a", "class": "Image"},
                      {"code": "exporter.element_unmarked", "count": 1, "element": "c", "class": "Movie"}], "one entry per key, first parameters")


def check_the_class_table_is_data_the_game_extends_and_the_most_specific_class_wins():
    eq(marks.table({})["table"], marks.CONTRAST_CLASSES, "the defaults")
    merged = marks.table({"Label": {"contrast": "text"}, "Text": {"contrast": "unmarked"}})["table"]
    eq(merged["Label"], "text", "an own class added")
    eq(merged["Text"], "unmarked", "a default overridden")
    for bad in [[], {"X": 1}, {"X": {"layout": "nothing"}}, {"X": {"layout": 1}}, {"X": {"layout": "text", "nothing": "text"}}, {"X": {"contrast": "button"}}, {"X": {"layout": "exempt"}}, {"X": {"contrast": "nothing"}}, {"X": {"contrast": 1}}, {"1x": {"contrast": "text"}}, {5: {}}]:
        eq(marks.table(bad), {"problem": "ui_classes"}, "refused: " + repr(bad))
    laid = marks.table({"Panel": {"layout": "container"}, "Text": {"layout": "unmarked", "contrast": "text"}})
    eq(laid["layout"]["Panel"], "container", "an own layout class added")
    eq(laid["layout"]["Text"], "unmarked", "a default layout entry overridden")
    eq(marks.table({})["layout"], marks.LAYOUT_CLASSES, "the layout defaults")
    eq(laid["table"]["Text"], "text", "the contrast column of the same entry is its own")
    eq(marks.lookup(marks.CONTRAST_CLASSES, ["Button", "Window", "Container"]), "structure", "a Button is listed before the Window it is")
    eq(marks.lookup(marks.CONTRAST_CLASSES, ["Gadget", "Text"]), "text", "the first listed class of the chain")
    eq(marks.lookup(marks.CONTRAST_CLASSES, ["Gadget"]), "unmarked", "an unknown class is unmarked")


def check_marks_are_checked_by_type_and_by_the_values_the_format_takes():
    def bad(**given):
        return marks.bad_mark({"marks": given}, list(marks.MARKS))
    eq(bad(), "", "no mark, no problem")
    eq(bad(contrast="text", fg="#102030", bg="#ffffff", weight=700, id="x", skip=True, decor=False), "", "good marks")
    eq(bad(contrast="button"), "contrast", "a kind of the other format")
    eq(bad(layout="text"), "", "a layout kind")
    eq(bad(layout="text2"), "layout", "not a layout kind")
    eq(bad(fg="red"), "fg", "not a colour")
    eq(bad(bg="#ffffff80"), "bg", "a background with alpha")
    eq(bad(weight=0), "weight", "weight below 1")
    eq(bad(weight=1001), "weight", "weight over 1000")
    eq(bad(weight=True), "weight", "a bool is never a number")
    eq(bad(skip=1), "skip", "an int is not a bool")
    eq(bad(interactive=True, decor=True), "interactive", "interactive on a decor")
    eq(bad(interactive=True, layout="decor"), "interactive", "interactive on a decor layout")
    eq(bad(interactive=True), "", "interactive on its own")
    eq(marks.element_id({"marks": {}, "path": "Window.0/Text.1"}), {"id": "Window.0/Text.1"}, "the path is the default id")
    eq(marks.element_id({"marks": {"id": "title"}, "path": "x"}), {"id": "title"}, "a mark id wins")
    eq(marks.element_id({"marks": {}, "path": "x" * 65})["problem"], {"code": "exporter.id_too_long", "path": "x" * 65, "length": 65, "limit": 64}, "too long: refused, never cut")
    eq(marks.element_id({"marks": {}, "path": "a b"})["problem"], {"code": "exporter.id_invalid", "path": "a b"}, "a space: refused, never rewritten")
    eq(marks.element_id({"marks": {}, "path": "a\n"})["problem"]["code"], "exporter.id_invalid", "a trailing line feed is not part of the grammar")


def check_the_verdict_of_a_node_is_a_mark_then_the_table_and_otherwise_unmarked():
    table = marks.CONTRAST_CLASSES
    base = {"marks": {}, "classes": ["Text", "Displayable"], "disabled": False, "path": "p", "text": {}}
    eq(marks.contrast(base, table), {"state": "export", "kind": "text", "assumed": True}, "a text by the table is assumed")
    eq(marks.contrast(dict(base, disabled=True), table), {"state": "export", "kind": "exempt", "assumed": True}, "a disabled one is exempt")
    eq(marks.contrast(dict(base, marks={"contrast": "component"}), table), {"state": "export", "kind": "component", "assumed": False}, "a mark is not assumed")
    eq(marks.contrast(dict(base, marks={"decor": True}), table), {"state": "export", "kind": "exempt", "assumed": False}, "a decor is exempt")
    eq(marks.contrast(dict(base, classes=["Window"]), table), {"state": "structure"}, "a window has nothing to judge")
    eq(marks.contrast(dict(base, classes=["Image"]), table), {"state": "unmarked"}, "an image is unmarked")
    no_text = dict(base)
    del no_text["text"]
    eq(marks.contrast(no_text, table), {"state": "unmarked"}, "a Text the engine gave no style for is unmarked")


def contrast_node(path, parent=-1, classes=("Text",), **members):
    node = {"path": path, "classes": list(classes), "parent": parent, "visible": True, "box": [0, 0, 100, 20], "clips": False,
            "tint": [255, 255, 255, 255], "marks": {}, "disabled": False, "layer": {"state": "none", "rgba": [0, 0, 0, 0]}}
    node.update(members)
    return node


def text_of(fg=(255, 255, 255, 255), size=22, weight=400, tagged=False, shaped=False):
    return {"fg": list(fg), "size": size, "weight": weight, "tagged": tagged, "shaped": shaped}


def flat_layer(r, g, b, a=255):
    return {"state": "flat", "rgba": [r, g, b, a]}


def build(nodes, backdrop_colour=(), table=None):
    ledger = ledger_module.Ledger()
    return contrast_screen.screen(nodes, list(backdrop_colour), ledger, table or marks.CONTRAST_CLASSES), ledger


def check_a_text_over_a_flat_fill_is_an_element_with_its_colours_size_and_weight():
    nodes = [contrast_node("Window.0", classes=("Window",), layer=flat_layer(32, 32, 32)),
             contrast_node("Window.0/Text.0", 0, text=text_of((128, 128, 128, 255), 24, 700))]
    built, ledger = build(nodes)
    eq(built["elements"], [{"id": "Window.0/Text.0", "kind": "text", "sizePx": 24, "weight": 700, "fg": "#808080", "bg": "#202020"}], "the element")
    eq(built["counts"], {"hidden": 0, "skipped": 0, "structure": 1, "omitted": 0, "assumed": 1}, "counts")
    eq(ledger.all(), [{"code": "exporter.element_assumed", "count": 1, "class": "Text", "kind": "text"}], "the assumption is said")


def check_an_element_whose_background_is_not_flat_is_left_out_and_counted_never_guessed():
    nodes = [contrast_node("Window.0", classes=("Window",), layer={"state": "unknown", "rgba": [0, 0, 0, 0]}),
             contrast_node("Window.0/Text.0", 0, text=text_of())]
    built, ledger = build(nodes)
    eq(built["elements"], [], "no element")
    eq(built["counts"]["omitted"], 1, "counted")
    eq(ledger.all()[0]["code"], "exporter.background_unknown", "said as unknown background")
    eq(ledger.all()[0]["reason"], "unknown_layer", "with its reason")
    again, _ = build(nodes, (1, 1, 1))
    eq(again["elements"], [], "a declared backdrop does not hide an image in front of it")
    declared = [contrast_node("Text.0", text=text_of(), marks={"bg": "#000000"})]
    eq(build(declared)[0]["elements"][0]["bg"], "#000000", "a declared bg is used")
    eq(build([contrast_node("Text.0", text=text_of())], (9, 9, 9))[0]["elements"][0]["bg"], "#090909", "the declared backdrop is used when nothing is in front")
    eq(build([contrast_node("Text.0", text=text_of())])[1].all()[0]["reason"], "no_opaque_layer", "no layer, no backdrop")


def check_a_tagged_text_is_left_out_as_tagged_text_unless_the_developer_declares_the_colour():
    node = contrast_node("Text.0", text=text_of(tagged=True), marks={"bg": "#000000"})
    built, ledger = build([node])
    eq(built["elements"], [], "a text with a colour tag has no single colour")
    eq(ledger.all(), [{"code": "exporter.element_unresolved", "count": 1, "element": "Text.0", "reason": "tagged_text"}], "the reason is tagged_text")
    declared = contrast_node("Text.0", text=text_of(tagged=True), marks={"bg": "#000000", "fg": "#ffffff"})
    eq(build([declared])[0]["elements"], [{"id": "Text.0", "kind": "text", "sizePx": 22, "fg": "#ffffff", "bg": "#000000"}], "a declared fg judges it")


def check_the_marks_decide_kind_weight_id_skip_and_exempt():
    layer = flat_layer(0, 0, 0)
    nodes = [contrast_node("Window.0", classes=("Window",), layer=layer, marks={"skip": True}),
             contrast_node("Window.0/Text.0", 0, text=text_of()),
             contrast_node("Text.1", text=text_of(), marks={"id": "title", "weight": 300, "bg": "#101010"}),
             contrast_node("Image.2", classes=("Image",), marks={"decor": True}),
             contrast_node("Image.3", classes=("Image",), marks={"contrast": "component", "fg": "#ffffff", "bg": "#000000"}),
             contrast_node("Image.4", classes=("Image",)),
             contrast_node("Text.5", text=text_of(), visible=False),
             contrast_node("Text.6", text=text_of(), box=[0, 0, 0, 5]),
             contrast_node("Text.7", text=text_of(), tint=[255, 255, 255, 0])]
    built, ledger = build(nodes)
    eq(built["counts"], {"hidden": 3, "skipped": 2, "structure": 0, "omitted": 1, "assumed": 1}, "the skipped parent skips its child; hidden ones are counted")
    eq(built["elements"], [
        {"id": "title", "kind": "text", "sizePx": 22, "weight": 300, "fg": "#ffffff", "bg": "#101010"},
        {"id": "Image.2", "kind": "exempt"},
        {"id": "Image.3", "kind": "component", "fg": "#ffffff", "bg": "#000000"}], "weight, id, decor and component")
    eq([note["code"] for note in ledger.all()], ["exporter.element_assumed", "exporter.element_unmarked"], "assumed and unmarked are said")


def check_a_component_takes_its_own_flat_fill_and_a_tint_scales_the_alpha():
    parent = contrast_node("Window.0", classes=("Window",), layer=flat_layer(0, 0, 0))
    comp = contrast_node("Solid.0", 0, classes=("Solid",), layer=flat_layer(255, 0, 0), marks={"contrast": "component"})
    built, _ = build([parent, comp])
    eq(built["elements"], [{"id": "Solid.0", "kind": "component", "fg": "#ff0000", "bg": "#000000"}], "a component: its fill over its parent's")
    faded = contrast_node("Text.0", text=text_of((255, 255, 255, 255)), tint=[255, 255, 255, 128], marks={"bg": "#000000"})
    eq(build([faded])[0]["elements"][0]["fg"], "#ffffff80", "a render with half alpha gives a translucent foreground")
    clear = contrast_node("Text.0", text=text_of((255, 255, 255, 0)), marks={"bg": "#000000"})
    built, ledger = build([clear])
    eq(ledger.all()[0]["reason"], "foreground", "a foreground the player cannot see is unresolved")
    big = contrast_node("Text.0", text=text_of(size=1001), marks={"bg": "#000000"})
    eq(build([big])[1].all()[0]["reason"], "size", "a size the format refuses is unresolved")
    nofg = contrast_node("Image.0", classes=("Image",), layer={"state": "none", "rgba": [0, 0, 0, 0]}, marks={"contrast": "component", "bg": "#000000"})
    eq(build([nofg])[1].all()[0]["reason"], "foreground", "a component with no flat fill has no foreground")


def check_a_wrong_mark_or_an_id_over_the_grammar_is_a_problem_and_the_problems_are_capped():
    built, _ = build([contrast_node("Text.0", text=text_of(), marks={"fg": "red"})])
    eq(built["problems"], [{"code": "exporter.mark_invalid", "path": "Text.0", "key": "fg"}], "a mark that is not valid")
    built, _ = build([contrast_node("a b", text=text_of(), marks={"bg": "#000000"})])
    eq(built["problems"][0]["code"], "exporter.id_invalid", "an id is refused")
    many = [contrast_node("Text.%d" % i, text=text_of(), marks={"fg": "red"}) for i in range(30)]
    built, _ = build(many)
    eq(len(built["problems"]), contrast_screen.MAX_PROBLEMS, "capped")


# ---------------------------------------------------------------- the export

def declared_screen(**extra):
    base = {"id": "hud", "screen": "hud"}
    base.update(extra)
    return base


def check_the_config_of_the_export_is_checked_by_member_name():
    def bad(**changes):
        config = {"screens": [declared_screen()]}
        config.update(changes)
        return contrast_export.check_config(config)
    eq(bad(), "", "a good config")
    eq(contrast_export.check_config([]), "ui", "not a dictionary")
    eq(bad(nothing=1), "nothing", "an unknown key")
    eq(bad(screens=[]), "screens", "no screens")
    eq(bad(screens=[declared_screen(), declared_screen()]), "screens", "duplicate id")
    eq(bad(screens=[{"id": "hud"}]), "screens", "no screen name")
    eq(bad(screens=[declared_screen(screen="1x")]), "screens", "not a screen name")
    eq(bad(screens=[declared_screen(extra=1)]), "screens", "an unknown member")
    eq(bad(screens=[declared_screen(id="a b")]), "screens", "an id outside the grammar")
    eq(bad(screens=[declared_screen(backdrop="#00000080")]), "screens", "a backdrop with alpha")
    eq(bad(screens=[declared_screen(args=[1, "a", True, None], kwargs={"n": 1}, set={"score": 5}, backdrop="#000000")]), "", "shown with")
    eq(bad(screens=[declared_screen(args=[[1]])]), "screens", "an argument that is not plain")
    eq(bad(screens=[declared_screen(args=[0] * 17)]), "screens", "too many arguments")
    eq(bad(screens=[declared_screen(kwargs={"_layer": 1})]), "screens", "a keyword of the engine's own")
    eq(bad(screens=[declared_screen(kwargs={"n": [1]})]), "screens", "a keyword value that is not plain")
    eq(bad(screens=[declared_screen(set={"a b": 1})]), "screens", "a variable that is not a name")
    eq(bad(screens=[declared_screen(set=[])]), "screens", "set is not a dictionary")
    eq(bad(screens=["x"]), "screens", "a screen that is not a dictionary")
    eq(bad(backdrop="#12"), "backdrop", "backdrop")
    eq(bad(strict=1), "strict", "strict is a bool")
    eq(bad(stem="a b"), "stem", "stem")
    eq(bad(name=3), "name", "label type")
    eq(bad(signature="a\x01"), "signature", "signature printable")
    eq(bad(signature="mine"), "", "signature given")
    eq(contrast_export.check_config({"screens": [declared_screen()], 99999999999999999999999999: 1}), "99999999999999999999999999", "an integer key is named")


def shot_for(nodes):
    return [{"screen": "hud", "nodes": nodes}]


def good_nodes():
    return [contrast_node("Window.0", classes=("Window",), layer=flat_layer(32, 32, 32)), contrast_node("Window.0/Text.0", 0, text=text_of((128, 128, 128, 255), 24))]


def check_the_export_builds_the_model_of_the_format_and_writes_it_byte_for_byte():
    config = {"screens": [declared_screen()], "name": "My\x01 Game", "engine": "Ren'Py 8.6.2", "build": ""}
    built = contrast_export.contrast(config, shot_for(good_nodes()))
    eq(built["problems"], [], "no problem")
    eq(built["summary"], {"files": 1, "screens": 1, "elements": 1, "counts": {"hidden": 0, "skipped": 0, "structure": 1, "omitted": 0, "assumed": 1}}, "summary")
    model = built["files"][0]["model"]
    eq(model["export"], {"name": "My Game", "engine": "Ren'Py 8.6.2"}, "labels cleaned, an empty one left out")
    eq(model["x-exporter"], exporter.signature(), "the label")
    folder = scratch("uiwrite")
    written = contrast_export.write(built, folder)
    eq(written["ok"], True, "written")
    eq([os.path.basename(path) for path in written["paths"]], ["ui-001.ui-contrast.json"], "the next free name of the series")
    with open(written["paths"][0], "rb") as stream:
        data = stream.read()
    eq(exporter.encode("ui_contrast", vectors.parse(data.decode("utf-8")))["bytes"], data, "the canonical bytes")
    second = contrast_export.write(built, folder)
    eq(os.path.basename(second["paths"][0]), "ui-002.ui-contrast.json", "never overwritten")
    refused = contrast_export.write(contrast_export.contrast({"screens": []}, []), folder)
    eq(refused["ok"], False, "a refused build writes nothing")
    eq(os.listdir(folder).__len__(), 2, "only the two files")


def check_the_export_without_a_signature_or_labels_leaves_them_out():
    config = {"screens": [declared_screen()], "signature": ""}
    model = contrast_export.contrast(config, shot_for(good_nodes()))["files"][0]["model"]
    eq(sorted(model), ["screens"], "no x-exporter and no export member")


def check_a_screen_with_no_shot_is_an_empty_screen_and_the_walk_problems_refuse_the_export():
    built = contrast_export.contrast({"screens": [declared_screen()]}, [])
    eq(built["ok"], True, "an empty screen is a valid screen")
    eq(built["files"][0]["model"]["screens"], [{"id": "hud", "elements": []}], "no elements")
    bad = contrast_export.contrast({"screens": [declared_screen()]}, shot_for([contrast_node("Text.0", text=text_of(), marks={"fg": "red"})]))
    eq(bad["ok"], False, "refused")
    eq(bad["problems"][0]["code"], "exporter.mark_invalid", "on the mark")
    wrong = contrast_export.contrast({"screens": []}, [])
    eq(wrong["problems"], [{"code": "exporter.config_invalid", "key": "screens"}], "a wrong config")


def check_strict_refuses_the_whole_export_on_any_omission():
    nodes = good_nodes() + [contrast_node("Image.1", classes=("Image",))]
    eq(contrast_export.contrast({"screens": [declared_screen()]}, shot_for(nodes))["ok"], True, "an omission is only counted by default")
    strict = contrast_export.contrast({"screens": [declared_screen()], "strict": True}, shot_for(nodes))
    eq(strict["ok"], False, "strict refuses")
    eq(strict["problems"], [{"code": "exporter.strict_failed", "count": 1}], "with the count")
    eq(contrast_export.contrast({"screens": [declared_screen()], "strict": True}, shot_for(good_nodes()))["ok"], True, "assumptions are not omissions")


def many_texts(count):
    nodes = [contrast_node("Window.0", classes=("Window",), layer=flat_layer(0, 0, 0))]
    return nodes + [contrast_node("Window.0/Text.%d" % i, 0, text=text_of(), marks={"id": "t%d" % i}) for i in range(count)]


def check_the_caps_of_the_format_split_the_files_or_refuse_the_export():
    many = [{"id": "s%d" % i, "screen": "hud"} for i in range(101)]
    eq(contrast_export.contrast({"screens": many}, [])["problems"], [{"code": "exporter.config_invalid", "key": "screens"}], "a file holds 100 screens at most")
    over = contrast_export.contrast({"screens": [declared_screen()]}, shot_for(many_texts(ui_contrast.MAX_ELEMENTS + 1)))
    eq(over["ok"], False, "a screen over the element cap is refused")
    eq(over["problems"][0]["code"], "exporter.limit_elements", "with its code")
    two = [{"id": "a", "screen": "hud"}, {"id": "b", "screen": "hud"}]
    shots = [{"screen": "a", "nodes": many_texts(3000)}, {"screen": "b", "nodes": many_texts(3000)}]
    split = contrast_export.contrast({"screens": two}, shots)
    eq([len(file["model"]["screens"]) for file in split["files"]], [1, 1], "two screens that together pass the element cap are two files")
    eq([file["stem"] for file in split["files"]], ["ui", "ui"], "in the same series")
    five = [{"id": "s%d" % i, "screen": "hud"} for i in range(5)]
    refused = contrast_export.contrast({"screens": five}, [{"screen": "s%d" % i, "nodes": many_texts(5000)} for i in range(5)])
    eq(refused["ok"], False, "more files than the format allows are refused")
    eq(refused["problems"], [{"code": "exporter.limit_exports", "count": 5, "limit": 4}], "with the limit")


# ---------------------------------------------------------------- the layout export over node records

def layout_node(path, parent=-1, classes=("Text",), box=(0, 0, 100, 20), **members):
    node = contrast_node(path, parent, classes, **members)
    node["box"] = list(box)
    return node


def laid(nodes, table=None):
    ledger = ledger_module.Ledger()
    return layout_screen.screen(nodes, ledger, table or marks.LAYOUT_CLASSES), ledger


def check_the_layout_verdict_of_a_node_is_a_mark_then_the_table_and_otherwise_unmarked():
    table = marks.LAYOUT_CLASSES
    base = {"marks": {}, "classes": ["Text", "Displayable"], "disabled": False, "clips": False, "path": "p"}
    eq(marks.layout(base, table), {"state": "export", "kind": "text", "interactive": False, "assumed": True}, "a text by the table is assumed")
    button = dict(base, classes=["Button", "Window"])
    eq(marks.layout(button, table), {"state": "export", "kind": "button", "interactive": True, "assumed": True}, "a button is interactive (Button before Window)")
    eq(marks.layout(dict(button, disabled=True), table)["interactive"], False, "a disabled button is not interactive")
    eq(marks.layout(dict(base, classes=["Image"]), table)["kind"], "image", "an image")
    eq(marks.layout(dict(base, classes=["Window"]), table), {"state": "structure"}, "a window has nothing to judge")
    eq(marks.layout(dict(base, classes=["Window"], clips=True), table), {"state": "export", "kind": "container", "interactive": False, "assumed": True}, "a structure that clips is a container, so the clip is kept")
    eq(marks.layout(dict(base, classes=["Viewport", "Container"]), table)["kind"], "container", "a viewport is a container")
    eq(marks.layout(dict(base, classes=["Gadget"]), table), {"state": "unmarked"}, "an unknown class is unmarked")
    eq(marks.layout(dict(base, marks={"layout": "button"}), table), {"state": "unmarked"}, "a button mark on a text class needs `interactive` too")
    eq(marks.layout(dict(base, marks={"layout": "button", "interactive": True}), table), {"state": "export", "kind": "button", "interactive": True, "assumed": False}, "both marks: nothing assumed")
    eq(marks.layout(dict(base, classes=["Gadget"], marks={"decor": True}), table), {"state": "export", "kind": "decor", "interactive": False, "assumed": False}, "a decor mark")
    eq(marks.layout(dict(button, marks={"interactive": False}), table)["interactive"], False, "an interactive mark overrides the class")
    own = marks.table({"Gadget": {"layout": "button"}})["layout"]
    eq(marks.layout(dict(base, classes=["Gadget"]), own)["kind"], "button", "the game's own class table")


def check_a_layout_element_has_its_box_kind_parent_and_clip_and_no_z_or_overflow():
    nodes = [
        layout_node("", classes=("ScreenDisplayable",), box=(0, 0, 800, 600)),
        layout_node("Window.0", 0, ("Window",), (0, 0, 300, 200)),
        layout_node("Window.0/Button.0", 1, ("Button", "Window"), (10, 20, 120, 40)),
        layout_node("Window.0/Button.0/Text.0", 2, ("Text",), (14, 22, 57, 27), marks={"id": "go"}),
        layout_node("Window.0/Viewport.1", 1, ("Viewport", "Container"), (0, 100, 300, 100), clips=True),
        layout_node("Window.0/Viewport.1/Image.0", 4, ("Image",), (0, 100, 300, 400)),
    ]
    found, ledger = laid(nodes)
    eq(found["problems"], [], "no problem")
    eq(found["elements"], [
        {"id": "Window.0/Button.0", "kind": "button", "interactive": True, "x": 10, "y": 20, "w": 120, "h": 40},
        {"id": "go", "kind": "text", "interactive": False, "x": 14, "y": 22, "w": 57, "h": 27, "parent": "Window.0/Button.0"},
        {"id": "Window.0/Viewport.1", "kind": "container", "interactive": False, "x": 0, "y": 100, "w": 300, "h": 100,
         "clip": {"x": 0, "y": 100, "w": 300, "h": 100}, "scrolls": True},
        {"id": "Window.0/Viewport.1/Image.0", "kind": "image", "interactive": False, "x": 0, "y": 100, "w": 300, "h": 400, "parent": "Window.0/Viewport.1"},
    ], "the boxes as the walk gave them, the nearest exported ancestor as parent (the structure above is skipped), a clip, scrolls")
    eq(found["counts"], {"hidden": 0, "skipped": 0, "structure": 2, "omitted": 0, "assumed": 4}, "counts")
    eq(found["interactive"], 1, "one interactive element")
    for element in found["elements"]:
        ok("z" not in element and "textOverflow" not in element, "no z (the document order is the draw order) and no overflow member")


def check_a_layout_node_that_is_hidden_skipped_unmarked_or_marked_wrongly_is_counted_never_guessed():
    nodes = [
        layout_node("Window.0", classes=("Window",)),
        layout_node("Window.0/Text.0", 0, box=(0, 0, 0, 20)),
        layout_node("Window.0/Text.1", 0, tint=[255, 255, 255, 0]),
        layout_node("Window.0/Text.2", 0, visible=False),
        layout_node("Window.0/Text.3", 0, marks={"skip": True}),
        layout_node("Window.0/Text.3/Text.0", 4),
        layout_node("Window.0/Text.4/Gadget.0", 0, classes=("Gadget",)),
        layout_node("Window.0/Text.5", 0),
    ]
    found, ledger = laid(nodes)
    eq([element["id"] for element in found["elements"]], ["Window.0/Text.5"], "only the plain text is an element")
    eq(found["counts"], {"hidden": 3, "skipped": 2, "structure": 1, "omitted": 1, "assumed": 1}, "empty box, zero alpha and invisible are hidden; skip takes its children")
    eq([note["code"] for note in ledger.all()], ["exporter.element_unmarked", "exporter.element_assumed"], "the unknown class is said, never exempted")
    wrong = laid([layout_node("Text.0", marks={"layout": "exempt"})])[0]
    eq(wrong["problems"], [{"code": "exporter.mark_invalid", "path": "Text.0", "key": "layout"}], "a kind of the other format")
    scroll = laid([layout_node("Text.0", marks={"scrolls": True})])[0]
    eq(scroll["problems"], [{"code": "exporter.mark_invalid", "path": "Text.0", "key": "scrolls"}], "scrolls declared on a node that does not clip")
    unclipped = laid([layout_node("Viewport.0", classes=("Viewport",))])[0]
    eq(unclipped["elements"][0].get("scrolls"), None, "a viewport that does not clip does not scroll")
    far = laid([layout_node("Text.0", box=(0, 0, 1000001, 20))])
    eq(far[0]["elements"], [], "a box over the format's range is left out")
    eq([note["code"] for note in far[1].all()], ["exporter.element_unresolved"], "and said")
    eq(laid([layout_node("Text.0", marks={"id": "a b"})])[0]["problems"], [{"code": "exporter.id_invalid", "path": "Text.0"}], "an id that is not the grammar is refused, never rewritten")
    many = laid([layout_node("Text.%d" % i, marks={"layout": "exempt"}) for i in range(60)])[0]
    eq(len(many["problems"]), 20, "the problems are capped")


def layout_config(**extra):
    base = {"screens": [declared_screen()]}
    base.update(extra)
    return base


def layout_shots():
    nodes = [layout_node("Window.0", classes=("Window",), box=(0, 0, 300, 200)), layout_node("Window.0/Button.0", 0, ("Button", "Window"), (10, 20, 120, 40))]
    return [{"screen": "hud", "nodes": nodes}]


def check_the_layout_export_builds_the_model_of_the_format_and_writes_it_byte_for_byte():
    built = contrast_export.layout(layout_config(name="My\x01 Game", engine="Ren'Py 8.6.2"), layout_shots(), [800, 600])
    eq(built["problems"], [], "no problem")
    eq(built["summary"], {"files": 1, "screens": 1, "elements": 1, "counts": {"hidden": 0, "skipped": 0, "structure": 1, "omitted": 0, "assumed": 1}}, "summary")
    model = built["files"][0]["model"]
    eq(built["files"][0]["id"], "layout_stress", "the format")
    eq(model["layouts"], [{"screen": "hud", "viewport": {"width": 800, "height": 600}, "elements": [
        {"id": "Window.0/Button.0", "kind": "button", "interactive": True, "x": 10, "y": 20, "w": 120, "h": 40}]}], "one layout at the given size, no safe area")
    eq(model["export"], {"name": "My Game", "engine": "Ren'Py 8.6.2"}, "labels cleaned")
    eq(model["x-exporter"], exporter.signature(), "the label")
    eq(layout_stress.validate(model), [], "the format's own validator accepts it")
    folder = scratch("uilayout")
    written = contrast_export.write(built, folder)
    eq([os.path.basename(path) for path in written["paths"]], ["ui-001.layout-stress.json"], "the next free name of the series")
    with open(written["paths"][0], "rb") as stream:
        data = stream.read()
    eq(exporter.encode("layout_stress", vectors.parse(data.decode("utf-8")))["bytes"], data, "the canonical bytes")


def check_the_layout_safe_area_comes_from_the_insets_and_is_refused_when_it_does_not_fit():
    shots = layout_shots()

    def first(config, size=(800, 600)):
        return contrast_export.layout(config, shots, list(size))

    area = first(layout_config(safe_area={"left": 10, "top": 20, "right": 30, "bottom": 40}))["files"][0]["model"]["layouts"][0]
    eq(area["safeArea"], {"x": 10, "y": 20, "w": 760, "h": 540}, "the insets give the rectangle")
    eq("safeArea" in first(layout_config(safe_area={}))["files"][0]["model"]["layouts"][0], False, "no inset, no safe area")
    eq("safeArea" in first(layout_config(safe_area={"left": 0, "top": 0}))["files"][0]["model"]["layouts"][0], False, "all zero, none")
    refused = [{"code": "exporter.config_invalid", "key": "safe_area"}]
    for bad in [{"left": -1}, {"middle": 1}, {"left": True}, {"left": 1.5}, [], "10"]:
        eq(first(layout_config(safe_area=bad))["problems"], refused, "refused: " + repr(bad))
    eq(first(layout_config(safe_area={"left": 400, "right": 400}))["problems"], refused, "no pixel left in the width")
    eq(first(layout_config(safe_area={"top": 300, "bottom": 300}))["problems"], refused, "no pixel left in the height")
    for size in [(0, 600), (800,), (800, 600, 1), (800.0, 600), (True, 600), (32769, 600)]:
        eq(first(layout_config(), size)["problems"], [{"code": "exporter.config_invalid", "key": "size"}], "a size that is not two whole pixel counts: " + repr(size))
    eq(contrast_export.layout(layout_config(), shots, "800x600")["problems"], [{"code": "exporter.config_invalid", "key": "size"}], "a size that is not a list")
    eq(contrast_export.layout({"screens": []}, shots, [800, 600])["problems"], [{"code": "exporter.config_invalid", "key": "screens"}], "a wrong config")
    eq(contrast_export.contrast(layout_config(safe_area={"left": 1}), shots)["ok"], True, "the contrast export does not use the insets")


def check_regression_a_failed_second_write_removes_the_first_file_and_a_failed_removal_is_reported():
    config = layout_config()
    first = contrast_export.contrast(config, shot_for(good_nodes()))
    second = contrast_export.layout(config, layout_shots(), [800, 600])
    merged = {"ok": True, "files": first["files"] + second["files"], "problems": [], "notes": [], "summary": {}}
    eq([file["id"] for file in merged["files"]], ["ui_contrast", "layout_stress"], "two files, the contrast first")
    real_publish = contrast_export.sink.publish
    real_remove = os.remove
    calls = []

    def fail_second(staged):
        calls.append(staged["name"])
        if len(calls) == 2:
            # a name taken since it was chosen: the real publish refuses it and removes its own temporary file
            descriptor = os.open(staged["final"], os.O_WRONLY | os.O_CREAT, 0o644)
            os.close(descriptor)
        return real_publish(staged)

    def refuse(path):
        raise OSError(13, "denied")

    try:
        contrast_export.sink.publish = fail_second
        folder = scratch("uifail1")
        result = contrast_export.write(merged, folder)
        eq(result["ok"], False, "the second rename failed")
        eq(result["problems"][0]["code"], "exporter.write_failed", "its own problem first")
        eq(len(result["problems"]), 1, "and nothing else when the first file could be removed")
        eq(os.listdir(folder), ["ui-001.layout-stress.json"], "the contrast file was removed again: only the name the other process took is left")
        eq(result["paths"], [], "and no path is reported")
        calls.clear()
        os.remove = refuse
        folder = scratch("uifail2")
        stuck = contrast_export.write(merged, folder)
    finally:
        contrast_export.sink.publish = real_publish
        os.remove = real_remove
    eq([problem["code"] for problem in stuck["problems"]], ["exporter.write_failed", "exporter.cleanup_failed", "exporter.cleanup_failed"],
       "a removal that fails is reported, never silent: the temporary file of the failed rename, then the published file")
    eq([problem.get("name") for problem in stuck["problems"][1:]], ["ui-001.layout-stress.json.partial", "ui-001.ui-contrast.json"], "each file left behind is named")


def check_regression_a_write_that_fails_never_leaves_a_final_named_file_even_when_cleanup_fails():
    config = layout_config()
    first = contrast_export.contrast(config, shot_for(good_nodes()))
    second = contrast_export.layout(config, layout_shots(), [800, 600])
    merged = {"ok": True, "files": first["files"] + second["files"], "problems": [], "notes": [], "summary": {}}
    real_open = os.open
    real_remove = os.remove

    def open_unless_layout(path, *rest):
        if "layout-stress" in path:
            raise OSError(28, "no space")
        return real_open(path, *rest)

    def refuse(path):
        raise OSError(13, "denied")

    folder = scratch("uifail3")
    try:
        os.open = open_unless_layout
        os.remove = refuse
        result = contrast_export.write(merged, folder)
    finally:
        os.open = real_open
        os.remove = real_remove
    eq(result["ok"], False, "the layout file could not be opened")
    eq([problem["code"] for problem in result["problems"]], ["exporter.write_failed", "exporter.cleanup_failed"], "the failure, then the file that could not be removed")
    finals = [name for name in os.listdir(folder) if not name.endswith(".partial")]
    eq(finals, [], "nothing with a final name: the contrast file was only staged, never published")
    eq(result["problems"][1]["name"], "ui-001.ui-contrast.json.partial", "the staged file left behind is named")
    clean = scratch("uifail4")
    try:
        os.open = open_unless_layout
        gone = contrast_export.write(merged, clean)
    finally:
        os.open = real_open
    eq(os.listdir(clean), [], "and with a working cleanup the folder is empty")
    eq([problem["code"] for problem in gone["problems"]], ["exporter.write_failed"], "with the one problem")


def check_regression_a_size_or_weight_tag_is_shaped_text_and_only_colour_tags_are_not():
    for markup in ["{size=40}x{/size}", "{b}x{/b}", "{font=a.ttf}x{/font}", "{plain}x{/plain}", "{=style}x{/=style}", "{k=2}x", "{a=x}x{/a}", "{rt}x{/rt}", "{color=#f00}{size=40}x"]:
        ok(uiwalk.shaped([markup]), "can change size or weight: " + markup)
    for markup in ["{color=#f00}x{/color}", "{alpha=0.5}x{/alpha}", "{i}x{/i}", "{u}x{/u}", "{s}x{/s}", "plain", "{{size=40}}", "{color=#f00}a{/color}{i}b{/i}"]:
        ok(not uiwalk.shaped([markup]), "leaves size and weight alone: " + markup)
    ok(uiwalk.shaped([Displayable()]), "an inline displayable is not text")
    ok(uiwalk.tagged(["{color=#f00}x{/color}"]), "a colour tag is still tagged: its colour is not the style's")


def check_regression_a_declared_colour_does_not_let_a_size_or_weight_tag_through():
    marks_fg = {"fg": "#ffffff"}
    sized = contrast_node("Window.0/Text.0", 0, text=text_of(tagged=True, shaped=True), marks=marks_fg)
    found, ledger = build([contrast_node("Window.0", classes=("Window",), layer=flat_layer(0, 0, 0)), sized])
    eq(found["elements"], [], "{size=40} on a base size of 22 with a declared fg is not an element of size 22")
    eq([(note["code"], note.get("reason")) for note in ledger.all() if note["code"] == "exporter.element_unresolved"], [("exporter.element_unresolved", "tagged_text")], "it is left out as tagged_text")
    coloured = contrast_node("Window.0/Text.0", 0, text=text_of(tagged=True, shaped=False), marks=marks_fg)
    found, ledger = build([contrast_node("Window.0", classes=("Window",), layer=flat_layer(0, 0, 0)), coloured])
    eq([element["sizePx"] for element in found["elements"]], [22], "a colour tag only: the declared fg is the colour and the size is the style's")
    undeclared = contrast_node("Window.0/Text.0", 0, text=text_of(tagged=True, shaped=False))
    found, ledger = build([contrast_node("Window.0", classes=("Window",), layer=flat_layer(0, 0, 0)), undeclared])
    eq(found["elements"], [], "a colour tag without a declared fg is still left out")
    eq(node_named(walked(), "MultiBox.0/Window.0/MultiBox.1/Text.0")["text"]["shaped"], False, "the walk gives the flag")


def check_regression_a_component_or_exempt_table_value_is_honoured():
    table = marks.table({"Gadget": {"contrast": "component"}, "Dummy": {"contrast": "exempt"}, "Label": {"contrast": "text"}})["table"]
    base = {"marks": {}, "disabled": False, "path": "p"}
    eq(marks.contrast(dict(base, classes=["Gadget"]), table), {"state": "export", "kind": "component", "assumed": True}, "a class the table calls a component is one, with no text record needed")
    eq(marks.contrast(dict(base, classes=["Dummy"]), table), {"state": "export", "kind": "exempt", "assumed": True}, "and one it calls exempt is exempt")
    eq(marks.contrast(dict(base, classes=["Label"]), table), {"state": "unmarked"}, "a class called text still needs a text record")
    eq(marks.contrast(dict(base, classes=["Label"], text={}), table), {"state": "export", "kind": "text", "assumed": True}, "and has one")
    nodes = [contrast_node("Window.0", classes=("Window",), layer=flat_layer(10, 10, 10)),
             contrast_node("Window.0/Gadget.0", 0, classes=("Gadget",), layer=flat_layer(200, 200, 200)),
             contrast_node("Window.0/Dummy.1", 0, classes=("Dummy",))]
    found, ledger = build(nodes, table=table)
    eq([(element["id"], element["kind"]) for element in found["elements"]], [("Window.0/Gadget.0", "component"), ("Window.0/Dummy.1", "exempt")], "both are exported")
    eq(found["counts"]["omitted"], 0, "and neither is counted as left out")


def check_regression_the_notes_of_a_refused_or_failed_export_are_logged():
    out = scratch("ui12")
    host = Host()
    refused = ui_for(host, out_dir=out, ui_strict=True).run(lambda: None)
    eq(refused["state"], "failed", "strict refuses")
    ok(any("exporter.element_unresolved" in line for line in host.lines), "the element the strict refusal counts is named in the log: %r" % host.lines)
    ok(any("exporter.strict_failed" in line for line in host.lines), "and so is the refusal")
    real_open = os.open

    def open_unless_layout(path, *rest):
        if "layout-stress" in path:
            raise OSError(28, "no space")
        return real_open(path, *rest)

    failing = Host()
    try:
        os.open = open_unless_layout
        failed = ui_for(failing, out_dir=out).run(lambda: None)
    finally:
        os.open = real_open
    eq(failed["state"], "failed", "a write failure")
    said = [line for line in failing.lines if "exporter.element_" in line]
    eq(len(said), len([note for note in failed["notes"] if note["code"].startswith("exporter.element_")]), "each note once, after a write failure too")
    ok(any("exporter.write_failed" in line for line in failing.lines), "and the failure")




def check_the_layout_caps_of_the_format_refuse_the_export_and_strict_refuses_an_omission():
    many = [layout_node("Window.0", classes=("Window",), box=(0, 0, 300, 200))] + [
        layout_node("Window.0/Text.%d" % i, 0, box=(0, 0, 10, 10), marks={"id": "t%d" % i}) for i in range(layout_stress.MAX_ELEMENTS + 1)]
    over = contrast_export.layout(layout_config(), [{"screen": "hud", "nodes": many}], [800, 600])
    eq(over["ok"], False, "a layout over the element cap is refused")
    eq(over["problems"][0]["code"], "exporter.limit_elements", "with its code")
    buttons = [layout_node("Button.%d" % i, -1, ("Button", "Window"), (0, 0, 10, 10), marks={"id": "b%d" % i}) for i in range(layout_stress.MAX_INTERACTIVE + 1)]
    pressed = contrast_export.layout(layout_config(), [{"screen": "hud", "nodes": buttons}], [800, 600])
    eq(pressed["problems"][0]["code"], "exporter.limit_interactive", "more interactive elements than the format allows")
    eq(pressed["problems"][0]["limit"], layout_stress.MAX_INTERACTIVE, "with the limit")
    wide = [layout_node("Text.%d" % i, box=(0, 0, 10, 10), marks={"id": "t%d" % i}) for i in range(layout_stress.MAX_ELEMENTS)]
    six = [{"id": "s%d" % i, "screen": "hud"} for i in range(11)]
    split = contrast_export.layout({"screens": six}, [{"screen": "s%d" % i, "nodes": wide} for i in range(11)], [800, 600])
    eq([len(file["model"]["layouts"]) for file in split["files"]], [10, 1], "layouts that together pass the cap of 10000 elements are two files")
    eq([file["stem"] for file in split["files"]], ["ui", "ui"], "in the same series")
    gadget = layout_shots()[0]["nodes"] + [layout_node("Gadget.1", classes=("Gadget",))]
    eq(contrast_export.layout(layout_config(), [{"screen": "hud", "nodes": gadget}], [800, 600])["ok"], True, "an omission is only counted by default")
    strict = contrast_export.layout(layout_config(strict=True), [{"screen": "hud", "nodes": gadget}], [800, 600])
    eq(strict["problems"], [{"code": "exporter.strict_failed", "count": 1}], "strict refuses it, with the count")
    eq(contrast_export.layout(layout_config(strict=True), layout_shots(), [800, 600])["ok"], True, "assumptions are not omissions")
    eq(contrast_export.layout(layout_config(), [], [800, 600])["files"][0]["model"]["layouts"], [{"screen": "hud", "viewport": {"width": 800, "height": 600}, "elements": []}], "no shot is an empty layout")


# ---------------------------------------------------------------- the walk

def check_the_walk_gives_boxes_in_whole_pixels_classes_most_specific_first_and_paths():
    found = walked()
    paths = [node["path"] for node in found["nodes"]]
    eq(paths, ["", "MultiBox.0", "MultiBox.0/Window.0", "MultiBox.0/Window.0/Solid.0", "MultiBox.0/Window.0/MultiBox.1",
               "MultiBox.0/Window.0/MultiBox.1/Text.0", "MultiBox.0/Window.0/MultiBox.1/Button.1", "MultiBox.0/Window.0/MultiBox.1/Button.1/Text.0",
               "MultiBox.0/Window.0/MultiBox.1/Solid.2", "MultiBox.0/Window.0/MultiBox.1/Text.3"], "the first node has no path, the others the classes and positions down")
    eq(found["nodes"][0]["parent"], -1, "the root")
    score = node_named(found, "MultiBox.0/Window.0/MultiBox.1/Text.0")
    eq(score["box"], [20, 20, 120, 29], "offsets sum down the tree")
    eq(score["classes"][0:2], ["Text", "Displayable"], "the class first, then its ancestors")
    button = node_named(found, "MultiBox.0/Window.0/MultiBox.1/Button.1")
    eq(button["classes"][0:2], ["Button", "Window"], "a Button is a Window, most specific first")
    eq(button["parent"], 4, "the nearest node above")
    eq(len([node for node in found["nodes"] if node["classes"][0] == "Solid"]), 2, "a texture is not a node, a Solid is")
    eq(walked()["problems"], [], "no problem")


def check_a_fractional_box_is_the_floor_of_the_origin_and_the_ceiling_of_the_far_edge():
    eq(uiwalk.box(1.5, 2.25, 3.0, 4.5), [1, 2, 4, 5], "1.5 to 4.5 is 1 to 5; 2.25 to 6.75 is 2 to 7")
    eq(uiwalk.box(-0.5, -0.5, 1, 1), [-1, -1, 2, 2], "negative origins floor")
    eq(uiwalk.box(0, 0, 0, 0), [0, 0, 0, 0], "an empty box")
    eq([uiwalk.alpha255(value) for value in [0.0, 1.0, 0.5, 2.0, -1.0]], [0, 255, 128, 255, 0], "an alpha is an integer from 0 to 255")


class Viewport(MultiBox):
    pass


class Frame(Displayable):
    pass


class Side(Displayable):
    pass


class Grid(Displayable):
    pass


class Fixed(Displayable):
    pass


def idents(found):
    return [node["ident"] for node in found["nodes"]]


def check_a_derived_id_leaves_out_the_structure_only_segments_and_keeps_the_rest():
    """EX-54: `MultiBox`, `Window`, `Side`, `Viewport`, `Fixed` and `Grid` carry no id of their own, so a descendant's id does not repeat them; the
    position of a node counts the nodes under the same kept ancestor in tree order, so the id stays unique through the boxes."""
    found = walked()
    eq(idents(found), ["", "MultiBox.0", "Window.1", "Solid.2", "MultiBox.3", "score", "Button.5", "go", "Solid.6", "tagged"],
       "a widget id is kept, the rest are the node's class and its position under the kept ancestor, with no box in front")
    eq(found["nodes"][5]["path"], "MultiBox.0/Window.0/MultiBox.1/Text.0", "the path is what it was: the key of a mark and the name in a message")
    names = [Side(), Grid(), Fixed(), Viewport(), Window(), MultiBox()]
    leaf, leaf_render = text_render("deep", 0, 0, 50.0, 20.0)
    render = Render([names[5]], [leaf_render], 100.0, 100.0)
    for box in names[0:5]:
        render = Render([box], [child(render)], 100.0, 100.0)
    found = uiwalk.walk(Render([ScreenDisplayable()], [child(render)], 100.0, 100.0), Render, {}, "s", {})
    eq(idents(found)[-1], "Text.6", "six boxes of the structure set, and the id of the text is its class and its position")
    ok(len(found["nodes"][-1]["path"]) > len(idents(found)[-1]) * 4, "the path is much longer")
    eq(len(found["nodes"][-1]["path"].split("/")), 7, "and still has every segment")
    button = Button()
    inner, inner_render = text_render("x", 0, 0, 20.0, 10.0)
    found = uiwalk.walk(Render([ScreenDisplayable()], [child(Render([button], [inner_render], 20.0, 10.0))], 100.0, 100.0), Render, {}, "s", {})
    eq(idents(found), ["", "Button.0", "Button.0/Text.0"], "a Button is not structure-only (its class is first): its segment stays in the ids below it")


def check_a_node_with_an_id_is_the_anchor_of_the_ids_below_it():
    """The id of the screen language or the mark `id` of an ancestor stays at the front of its descendants' ids."""
    inner, inner_render = text_render("deep", 0, 0, 50.0, 20.0)
    other, other_render = text_render("deeper", 0, 20, 50.0, 20.0)
    box, nested = MultiBox(), MultiBox()
    nested_render = Render([nested], [other_render], 50.0, 20.0)
    root = Render([ScreenDisplayable()], [child(Render([box], [inner_render, child(nested_render, 0, 20)], 100.0, 100.0))], 100.0, 100.0)
    found = uiwalk.walk(root, Render, {"panel": box}, "s", {})
    eq(idents(found), ["", "panel", "panel/Text.0", "panel/MultiBox.1", "panel/Text.2"], "a widget id on the box: the texts below it are numbered from it")
    found = uiwalk.walk(root, Render, {}, "s", {"s/MultiBox.0": {"id": "pane"}})
    eq(idents(found), ["", "pane", "pane/Text.0", "pane/MultiBox.1", "pane/Text.2"], "the mark id on the box does the same")
    eq(found["used"], ["s/MultiBox.0"], "and the mark was found by the full path")
    found = uiwalk.walk(root, Render, {"panel": box}, "s", {"s/MultiBox.0": {"id": "pane"}})
    eq(idents(found)[1], "pane", "the mark id wins over the widget id, as it did")
    labelled = uiwalk.walk(root, Render, {"inner": other}, "s", {})
    eq(idents(labelled), ["", "MultiBox.0", "Text.1", "MultiBox.2", "inner"], "a widget id on a text below boxes is the id as it is")


def check_the_key_of_a_mark_is_still_the_full_path_and_a_mark_id_changes_only_the_id():
    found = walked({"hud/MultiBox.0/Window.0/MultiBox.1/Button.1": {"id": "play", "layout": "button"}})
    eq(found["used"], ["hud/MultiBox.0/Window.0/MultiBox.1/Button.1"], "the compact id is not a key: a mark keyed by the path is found")
    node = node_named(found, "MultiBox.0/Window.0/MultiBox.1/Button.1")
    eq((node["ident"], node["marks"]["id"], node["path"]), ("play", "play", "MultiBox.0/Window.0/MultiBox.1/Button.1"), "the id changed, the path did not")
    missing = walked({"hud/Button.5": {"id": "play"}})
    eq(missing["used"], [], "a key made from the compact id matches nothing: the run says so with exporter.mark_invalid")


def check_the_derived_id_is_the_same_on_every_walk_of_the_same_tree():
    eq(idents(walked()), idents(walked()), "two walks, the same ids")


def check_a_derived_id_over_the_limit_is_still_refused_and_never_cut():
    long_id = "/".join(["Button.%d" % i for i in range(9)])
    ok(len(long_id) > 64, "the id is over 64 characters")
    got = marks.element_id({"marks": {}, "path": "p", "ident": long_id})
    eq(got["problem"], {"code": "exporter.id_too_long", "path": "p", "length": len(long_id), "limit": 64}, "refused with the same code, naming the path")
    eq(marks.element_id({"marks": {}, "path": "a/b", "ident": "short"}), {"id": "short"}, "a short ident is the id")
    eq(marks.element_id({"marks": {"id": "own"}, "path": "a/b", "ident": "short"}), {"id": "own"}, "the mark wins")


def check_regression_two_texts_in_two_boxes_do_not_get_the_same_compact_id():
    """Dropping the boxes and keeping each box's own count would give both texts `Text.0`; the count runs through the boxes."""
    first, first_render = text_render("a", 0, 0, 20.0, 10.0)
    second, second_render = text_render("b", 0, 0, 20.0, 10.0)
    boxes = [child(Render([MultiBox()], [first_render], 20.0, 10.0)), child(Render([MultiBox()], [second_render], 20.0, 10.0), 0, 10)]
    found = uiwalk.walk(Render([ScreenDisplayable()], boxes, 100.0, 100.0), Render, {}, "s", {})
    eq(idents(found), ["", "MultiBox.0", "Text.1", "MultiBox.2", "Text.3"], "no two ids are the same")
    eq(len(set(idents(found))), len(idents(found)), "all different")


def check_regression_two_elements_with_one_compact_id_are_refused_never_merged_or_numbered():
    """Two elements of one screen with the same id are `exporter.id_collision` (EX-54), in both files; a collision between a widget id and a
    derived id is the likely one. Nothing is renumbered."""
    first = contrast_node("A.0", text=text_of(), marks={"id": "same"})
    second = contrast_node("B.0", text=text_of(), marks={"id": "same"})
    built, _ = build([first, second], (0, 0, 0))
    eq(built["problems"], [{"code": "exporter.id_collision", "id": "same", "path": "B.0", "other": "A.0"}], "contrast: the second is refused, naming the first")
    eq(len(built["elements"]), 1, "and nothing was numbered or merged")
    built, _ = laid([layout_node("A.0", marks={"id": "same"}), layout_node("B.0", marks={"id": "same"})])
    eq(built["problems"], [{"code": "exporter.id_collision", "id": "same", "path": "B.0", "other": "A.0"}], "layout: the same")
    clash = contrast_node("Window.0/Text.0", ident="Text.1", text=text_of())
    again = contrast_node("Text.1", ident="Text.1", text=text_of())
    built, _ = build([clash, again], (0, 0, 0))
    eq([p["code"] for p in built["problems"]], ["exporter.id_collision"], "a derived id equal to another is refused as well")
    ok("exporter.id_collision" in messages.ENGINE_TEXTS and "exporter.id_collision" not in messages.TEXTS, "a code of the Ren'Py exporter's own")
    said = messages.text(built["problems"][0])
    ok("Text.1" in said and "Window.0/Text.0" in said and "never merged or numbered" in said, "the text names both elements")


def check_regression_a_mark_id_that_is_not_a_string_is_no_anchor_and_stays_a_mark_invalid():
    """`ui_marks={"s/MultiBox.0": {"id": 7}}` passes the shape check; the child of that box then raised TypeError in the join of its id and the export
    ended as `exporter.internal_error`. The walk takes only a string as an anchor, so the validation says `exporter.mark_invalid`, naming the path and `id`."""
    inner, inner_render = text_render("deep", 0, 0, 50.0, 20.0)
    root = Render([ScreenDisplayable()], [child(Render([MultiBox()], [inner_render], 100.0, 100.0))], 100.0, 100.0)
    for bad in [7, True, None, ["a"], ""]:
        found = uiwalk.walk(root, Render, {}, "s", {"s/MultiBox.0": {"id": bad}})
        eq(idents(found), ["", "MultiBox.0", "Text.1"], "no anchor from %r" % (bad,))
    for bad in [7, True, None, ["a"], ""]:
        found = uiwalk.walk(root, Render, {}, "s", {"s/MultiBox.0": {"id": bad}})
        built, _ = build(found["nodes"], (0, 0, 0))
        eq(built["problems"], [{"code": "exporter.mark_invalid", "path": "MultiBox.0", "key": "id"}], "contrast: the mark %r is refused by name, as before E33" % (bad,))
        built, _ = laid(found["nodes"])
        eq(built["problems"], [{"code": "exporter.mark_invalid", "path": "MultiBox.0", "key": "id"}], "layout: the same for %r (a structure node too)" % (bad,))


def check_regression_an_empty_mark_id_is_a_mark_invalid_also_on_a_structure_node():
    """E35: `{"id": ""}` passed `bad_mark` (only the type was checked): on a text it came back as `exporter.id_invalid`, on a structure node (a
    `MultiBox`) neither builder said anything. It is `exporter.mark_invalid` with the path and the `id` key, in both builders."""
    ok(marks.bad_mark({"marks": {"id": ""}}, ["id"]) == "id", "an empty id is a wrong mark")
    ok(marks.bad_mark({"marks": {"id": "a"}}, ["id"]) == "", "a non-empty one is not")
    inner, inner_render = text_render("deep", 0, 0, 50.0, 20.0)
    root = Render([ScreenDisplayable()], [child(Render([MultiBox()], [inner_render], 100.0, 100.0))], 100.0, 100.0)
    for path, key in [("MultiBox.0", "s/MultiBox.0"), ("MultiBox.0/Text.0", "s/MultiBox.0/Text.0")]:
        found = uiwalk.walk(root, Render, {}, "s", {key: {"id": ""}})
        want = [{"code": "exporter.mark_invalid", "path": path, "key": "id"}]
        built, _ = build(found["nodes"], (0, 0, 0))
        eq(built["problems"], want, "contrast, " + path)
        built, _ = laid(found["nodes"])
        eq(built["problems"], want, "layout, " + path)


def check_a_viewport_clips_by_its_class_and_everything_below_it_is_cropped():
    inner, inner_render = text_render("one", 0, 0, 200.0, 60.0)
    beside, beside_render = text_render("beside", 0, 0, 60.0, 27.0)
    viewport = Viewport()
    view_render = child(Render([viewport], [inner_render], 200.0, 60.0), 300, 400)
    root = Render([ScreenDisplayable()], [view_render, child(beside_render[0], 0, 0)], 800.0, 600.0)
    found = uiwalk.walk(root, Render, {}, "s", {})
    nodes = {node["path"]: node for node in found["nodes"]}
    eq(sorted(nodes), ["", "Text.1", "Viewport.0", "Viewport.0/Text.0"], "the nodes")
    eq(nodes["Viewport.0"]["clips"], True, "the render of a viewport sets no clipping flag, so the class says it clips")
    eq(nodes["Viewport.0"]["cropped"], False, "the viewport itself has its own box")
    eq(nodes["Viewport.0/Text.0"]["cropped"], True, "what is below it is a crop piece")
    eq(nodes["Text.1"]["cropped"], False, "a sibling of the viewport is not")
    eq(nodes["Viewport.0/Text.0"]["clips"], False, "and the text clips nothing")


def check_the_background_a_window_draws_is_marked_so_and_a_layout_leaves_it_out():
    background = Frame()
    window = Window(background=background)
    label, label_render = text_render("hello", 5, 5, 40.0, 27.0)
    shown = Render([window], [child(Render([background], [], 80.0, 37.0)), label_render], 80.0, 37.0)
    root = Render([ScreenDisplayable()], [child(shown, 10, 10)], 800.0, 600.0)
    found = uiwalk.walk(root, Render, {}, "s", {})
    eq([(node["path"], node["background"]) for node in found["nodes"]], [("", False), ("Window.0", False), ("Window.0/Frame.0", True), ("Window.0/Text.1", False)],
       "only the style's background of the window is marked")
    built, ledger = laid(found["nodes"])
    eq([element["id"] for element in built["elements"]], ["Text.2"], "the text is the element; the Frame behind it is a layer")
    eq(built["counts"]["structure"], 3, "the screen, the window and its background are structure")
    declared = laid([dict(node, marks={"layout": "image"}) if node["path"] == "Window.0/Frame.0" else node for node in found["nodes"]])[0]
    eq("Frame.1" in [element["id"] for element in declared["elements"]], True, "a layout mark still makes it an element")


def check_what_a_frame_background_draws_inside_itself_is_part_of_the_layer_too():
    """E32 (R9, the template's `confirm`): the `Frame` of a button's background draws its nine pieces as children (a `DynamicImage` holding
    an `Image`); only the Frame was marked, so each piece became an image element with a path id over the limit and the export was refused."""
    piece = Image()
    background = Frame()
    window = Window(background=background)
    label, label_render = text_render("Yes", 5, 5, 40.0, 27.0)
    pieces = [child(Render([Image()], [], 10.0, 10.0), 0, 0), child(Render([piece], [child(Render([Image()], [], 5.0, 5.0))], 10.0, 10.0), 10, 0)]
    shown = Render([window], [child(Render([background], pieces, 80.0, 37.0)), label_render], 80.0, 37.0)
    root = Render([ScreenDisplayable()], [child(shown, 10, 10)], 800.0, 600.0)
    found = uiwalk.walk(root, Render, {}, "s", {})
    eq([(node["path"], node["background"]) for node in found["nodes"]],
       [("", False), ("Window.0", False), ("Window.0/Frame.0", True), ("Window.0/Frame.0/Image.0", True), ("Window.0/Frame.0/Image.1", True),
        ("Window.0/Frame.0/Image.1/Image.0", True), ("Window.0/Text.1", False)], "the layer's pieces are the layer, the text is not")
    built, _ = laid(found["nodes"])
    eq([element["id"] for element in built["elements"]], ["Text.2"], "only the text is an element: no image element per piece")


def check_a_layout_leaves_out_what_is_below_a_viewport_and_says_scrolled():
    inner, inner_render = text_render("one", 0, 0, 200.0, 60.0)
    view_render = child(Render([Viewport()], [inner_render], 200.0, 60.0), 300, 400)
    root = Render([ScreenDisplayable()], [view_render], 800.0, 600.0)
    nodes = uiwalk.walk(root, Render, {}, "s", {})["nodes"]
    built, ledger = laid(nodes)
    eq(built["elements"], [{"id": "Viewport.0", "kind": "container", "interactive": False, "x": 300, "y": 400, "w": 200, "h": 60,
                            "clip": {"x": 300, "y": 400, "w": 200, "h": 60}, "scrolls": True}], "the viewport is a container that clips and scrolls; its text is not an element")
    eq(built["counts"]["omitted"], 1, "the text is counted")
    notes = ledger.all()
    eq([(note["code"], note.get("reason")) for note in notes if note["code"] == "exporter.element_unresolved"], [("exporter.element_unresolved", "scrolled")], "and said, with its reason")
    strict = contrast_export.layout({"screens": [declared_screen()], "strict": True}, [{"screen": "hud", "nodes": nodes}], [800, 600])
    eq(strict["problems"], [{"code": "exporter.strict_failed", "count": 1}], "strict refuses a layout that left an element out")


def check_a_text_reads_its_style_and_a_flat_window_background_is_a_layer():
    found = walked()
    score = node_named(found, "MultiBox.0/Window.0/MultiBox.1/Text.0")
    eq(score["text"], {"fg": [128, 128, 128, 255], "size": 24, "weight": 400, "tagged": False, "shaped": False}, "style colour, size and weight")
    eq(node_named(found, "MultiBox.0/Window.0")["layer"], {"state": "flat", "rgba": [32, 32, 32, 255]}, "a Solid background is flat")
    eq(node_named(found, "MultiBox.0/Window.0/Solid.0")["layer"]["state"], "flat", "a Solid is a flat fill itself")
    eq(node_named(found, "MultiBox.0/Window.0/MultiBox.1/Button.1")["layer"]["state"], "none", "no background draws nothing")
    frame = Window(background=Image())
    unknown = uiwalk.walk(Render([ScreenDisplayable()], [child(Render([frame], [], 10, 10))]), Render, {}, "s", {})
    eq(unknown["nodes"][1]["layer"]["state"], "unknown", "an image background is not resolvable and is never decoded")
    bad = Solid(None)
    eq(uiwalk.walk(Render([bad]), Render, {}, "s", {})["nodes"][0]["layer"]["state"], "unknown", "a Solid with no colour is unknown")
    odd = Solid((1, 2, 3))
    eq(uiwalk.walk(Render([odd]), Render, {}, "s", {})["nodes"][0]["layer"]["state"], "unknown", "a colour of three numbers is unknown")


def check_the_colour_size_and_bold_tags_are_tagged_text():
    for markup in ["{color=#f00}red{/color}", "{b}bold{/b}", "{SIZE=+4}big", "{outlinecolor=#000}x", "{font=x.ttf}y", "{alpha=.5}z"]:
        ok(uiwalk.tagged([markup]), "tagged: " + markup)
    ok(uiwalk.tagged(["x", object()]), "a piece that is not text (an inline displayable)")
    found = walked()
    ok(node_named(found, "MultiBox.0/Window.0/MultiBox.1/Text.3")["text"]["tagged"], "the measured markup is tagged")
    ok(not found["nodes"][5]["text"]["tagged"], "and the plain one is not")


def check_regression_a_style_tag_is_tagged_text_not_plain_text():
    ok(uiwalk.tagged(["{=emphasis}word{/=emphasis}"]), "a style tag {=name} can change the colour: it was read as plain text")
    ok(uiwalk.tagged(["{=emphasis}word"]), "opening alone")


def check_regression_a_hyperlink_tag_is_tagged_text_not_plain_text():
    ok(uiwalk.tagged(["{a=jump:label}link{/a}"]), "a hyperlink is drawn in the hyperlink style colour: it was read as plain text")
    ok(uiwalk.tagged(["{a}x{/a}"]), "and the bare form")


def check_regression_a_ruby_tag_is_tagged_text_not_plain_text():
    ok(uiwalk.tagged(["{rb}base{/rb}{rt}top{/rt}"]), "ruby text is drawn at another size: it was read as plain text")
    ok(uiwalk.tagged(["{sub}2{/sub}"]) and uiwalk.tagged(["{sup}2{/sup}"]), "sub and superscript change the size")


def check_regression_a_custom_or_unknown_tag_is_tagged_text_not_plain_text():
    ok(uiwalk.tagged(["{mytag}x{/mytag}"]), "a tag from config.custom_text_tags or one the plugin does not know")
    ok(uiwalk.tagged(["{shader=x}y"]), "a shader tag")
    ok(uiwalk.tagged(["{i=1}x"]) and uiwalk.tagged(["{i"]) and uiwalk.tagged(["{ i}"]), "an allowed name in another form, an unclosed brace")


def check_italic_underline_and_strikethrough_tags_are_plain_text():
    ok(not uiwalk.tagged(["{i}italic{/i} {u}under{/u} {s}strike{/s}"]), "the allow-list")
    ok(not uiwalk.tagged(["plain [name]"]) and not uiwalk.tagged([]), "plain text")


def check_an_escaped_brace_is_not_a_tag():
    ok(not uiwalk.tagged(["a {{ b"]) and not uiwalk.tagged(["{{color=#f00}}"]), "a doubled brace is a literal brace")
    ok(uiwalk.tagged(["{{{color=#f00}x"]), "a tag after an escaped brace is still a tag")


def check_a_text_the_engine_cannot_describe_has_no_text_record():
    broken = Text("x")
    broken.style.color = (1, 2, 3)
    render = Render([ScreenDisplayable()], [child(Render([broken], [], 10, 10))])
    ok("text" not in uiwalk.walk(render, Render, {}, "s", {})["nodes"][1], "a colour of three numbers")
    gone = Text("x")
    del gone.text
    ok("text" not in uiwalk.walk(Render([gone]), Render, {}, "s", {})["nodes"][0], "no text attribute")
    bold = Text("x", bold=True)
    eq(uiwalk.walk(Render([bold]), Render, {}, "s", {})["nodes"][0]["text"]["weight"], 700, "bold is 700")


def check_the_alpha_of_the_renders_multiplies_down_and_a_clip_is_read():
    inner = Text("x")
    faded = Render([MultiBox()], [child(Render([inner], [], 10, 10, alpha=0.5, clips=True))], 10, 10, alpha=0.5)
    nodes = uiwalk.walk(faded, Render, {}, "s", {})["nodes"]
    eq(nodes[0]["tint"], [255, 255, 255, 128], "half alpha")
    eq(nodes[1]["tint"], [255, 255, 255, (128 * 128 + 127) // 255], "alphas multiply in integers")
    eq([node["clips"] for node in nodes], [False, True], "clipping is read")


def check_marks_are_found_by_widget_id_or_path_and_an_id_maps_to_the_inner_text():
    declared = {"hud/score": {"fg": "#ffffff"}, "hud/MultiBox.0/Window.0/MultiBox.1/Text.0": {"weight": 300}, "hud/gone": {"skip": True}}
    found = walked(declared)
    score = node_named(found, "MultiBox.0/Window.0/MultiBox.1/Text.0")
    eq(score["marks"], {"fg": "#ffffff", "weight": 300, "id": "score"}, "both keys apply, the widget id is the element's id")
    eq(found["used"], ["hud/MultiBox.0/Window.0/MultiBox.1/Text.0", "hud/score"], "the keys that matched")
    inner = node_named(found, "MultiBox.0/Window.0/MultiBox.1/Button.1/Text.0")
    eq(inner["marks"], {"id": "go"}, "the id of a textbutton is on its inner Text")
    eq(node_named(found, "MultiBox.0/Window.0/MultiBox.1/Button.1")["marks"], {}, "and not on the Button")
    own = walked({"hud/score": {"id": "mine"}})
    eq(node_named(own, "MultiBox.0/Window.0/MultiBox.1/Text.0")["marks"]["id"], "mine", "a declared id wins over the widget id")


def check_a_screen_over_the_node_cap_is_a_problem_not_a_slow_walk():
    wide = Render([MultiBox()], [child(Render([Text("x")], [], 1, 1)) for _ in range(uiwalk.MAX_NODES + 5)])
    found = uiwalk.walk(wide, Render, {}, "big", {})
    eq(found["problems"][0]["code"], "exporter.limit_elements", "refused with the format's own code")
    eq(found["problems"][0]["limit"], uiwalk.MAX_NODES, "and the limit")
    eq(len(found["nodes"]), uiwalk.MAX_NODES, "no more nodes than the cap were made")


# ---------------------------------------------------------------- the export in the seam, with a fake engine

class FakeQuit(Exception):
    """What the engine raises to quit (`renpy.game.QuitException` derives from `Exception`)."""


class FakeEngine:
    def __init__(self, missing=False, fail_capture=False, size=(1280, 720)):
        self.events = []
        self.screen_size = size
        self.missing = missing
        self.fail_capture = fail_capture

    def is_control(self, failure):
        return isinstance(failure, FakeQuit)

    def size(self):
        return self.screen_size

    def show(self, declared):
        self.events.append("show " + declared["screen"])

    def hide(self, declared, immediately=False):
        self.events.append(("remove " if immediately else "hide ") + declared["screen"])

    def capture(self, declared, width, height):
        self.events.append("capture %dx%d" % (width, height))
        if self.fail_capture:
            raise RuntimeError("the engine failed")
        if self.missing:
            return None
        root, widgets, _ = hud()
        return {"root": root, "render_type": Render, "widgets": widgets}


class UiSettings(Settings):
    ui_screens = [{"id": "hud", "screen": "hud", "backdrop": "#101010"}]
    ui_marks = {}
    ui_classes = {}
    ui_backdrop = ""
    ui_safe_area = {}
    ui_strict = False
    ui_stem = ""
    manifest = {}


def ui_for(host, engine=None, **settings):
    chosen = UiSettings()
    for key in settings:
        setattr(chosen, key, settings[key])
    return ui_module.UiExport(host, chosen, engine or FakeEngine())


def check_the_ui_export_shows_settles_walks_hides_and_writes_the_file():
    out = scratch("ui1")
    host = Host(gamedir="/nowhere/game")
    engine = FakeEngine()
    settled = []
    export = ui_for(host, engine, out_dir=out, ui_marks={"hud/tagged": {"fg": "#ffffff"}})
    result = export.run(lambda: settled.append(1))
    eq(result["problems"], [], "no problem")
    eq(result["state"], "written", "written")
    eq(settled, [1], "one interaction was let pass for the screen")
    eq(engine.events, ["show hud", "capture 1280x720", "hide hud"], "shown, rendered at the virtual size, hidden")
    ok(export.finished(), "finished")
    model = vectors.parse(vectors.read_text(result["files"][0]))
    eq(model["screens"][0]["elements"][0], {"id": "score", "kind": "text", "sizePx": 24, "fg": "#808080", "bg": "#202020"}, "the score over the frame's flat fill, by its widget id")
    eq([element["id"] for element in model["screens"][0]["elements"]], ["score", "go", "tagged"], "the textbutton's Text keeps its widget id")
    codes = [note["code"] for note in result["notes"]]
    ok("exporter.element_assumed" in codes, "the assumption is said")
    ok(any("exporter.element_assumed" in line for line in host.lines), "and logged")
    eq(sorted(os.listdir(out)), ["ui-001.layout-stress.json", "ui-001.ui-contrast.json"], "the two files, no spool")


def check_a_tagged_text_without_a_declared_colour_is_counted_and_left_out_of_the_file():
    out = scratch("ui2")
    result = ui_for(Host(), out_dir=out).run(lambda: None)
    eq(result["state"], "written", "written")
    reasons = [note.get("reason") for note in result["notes"] if note["code"] == "exporter.element_unresolved"]
    eq(reasons, ["tagged_text"], "the tagged text is reported with its reason")
    model = vectors.parse(vectors.read_text(result["files"][0]))
    ok("tagged" not in [element["id"] for element in model["screens"][0]["elements"]], "and it is not in the file")


def check_the_ui_export_is_refused_in_a_release_build_and_never_writes_inside_game():
    out = scratch("ui3")
    refused = ui_for(Host(developer=False), out_dir=out).run(lambda: None)
    eq(refused["problems"], [{"code": "exporter.release_blocked"}], "not a developer build")
    eq(os.listdir(out), [], "nothing written")
    allowed = ui_for(Host(developer=False), out_dir=out, release_capture=True).run(lambda: None)
    eq(allowed["state"], "written", "release_capture opens it")
    game = scratch("uigame")
    inside = ui_for(Host(gamedir=game), out_dir=game + "/out").run(lambda: None)
    eq(inside["problems"][0]["code"], "exporter.destination_in_game", "a folder under game/ is refused")
    unknown = ui_for(Host(gamedir=""), out_dir=out).run(lambda: None)
    eq(unknown["problems"][0]["code"], "exporter.destination_in_game", "and when the game folder is not known")
    nowhere = ui_for(Host(developer=False), release_capture=True).run(lambda: None)
    eq(nowhere["problems"], [{"code": "exporter.out_missing"}], "no folder in a build: nothing is written")


def check_the_default_output_folder_is_made_in_a_developer_build_and_removed_when_nothing_is_written():
    base = scratch("uibase")
    result = ui_for(Host(basedir=base, gamedir=base + "/game")).run(lambda: None)
    eq(result["state"], "written", "written")
    eq(sorted(os.listdir(base + "/shipcheck-out")), ["ui-001.layout-stress.json", "ui-001.ui-contrast.json"], "in shipcheck-out of the project")
    fresh = scratch("uibase2")
    bad = ui_for(Host(basedir=fresh, gamedir=fresh + "/game"), ui_stem="a b")
    eq(bad.run(lambda: None)["problems"], [{"code": "exporter.config_invalid", "key": "stem"}], "a bad setting is refused before any folder is made")
    eq(os.listdir(fresh), [], "nothing was made")
    refusing = ui_for(Host(basedir=fresh, gamedir=fresh + "/game"), ui_strict=True)
    eq(refusing.run(lambda: None)["state"], "failed", "strict refuses the file's omissions")
    eq(os.listdir(fresh), [], "and no folder is left")
    blocked = scratch("uibase3")
    put(blocked, "shipcheck-out", b"a file where the folder should be")
    made = ui_for(Host(basedir=blocked, gamedir=blocked + "/game")).run(lambda: None)
    eq(made["problems"][0]["code"], "exporter.destination_missing", "a folder that cannot be made is said")


def check_a_wrong_table_is_refused_by_its_name_and_a_mark_with_no_node_refuses_the_export():
    out = scratch("ui4")
    for name, value, key in [("ui_screens", [], "screens"), ("ui_classes", {"x": 1}, "ui_classes"), ("ui_marks", {"nokey": {}}, "ui_marks"),
                             ("ui_marks", {"a/b": {"nothing": 1}}, "ui_marks"), ("ui_marks", [], "ui_marks"), ("ui_backdrop", "red", "backdrop")]:
        result = ui_for(Host(), out_dir=out, **{name: value}).run(lambda: None)
        eq(result["problems"], [{"code": "exporter.config_invalid", "key": key}], name)
    stale = ui_for(Host(), out_dir=out, ui_marks={"hud/not_there": {"skip": True}}).run(lambda: None)
    eq(stale["problems"], [{"code": "exporter.mark_invalid", "path": "hud/not_there", "key": "node"}], "a mark with no match")
    eq(os.listdir(out), [], "nothing was written")


def check_regression_a_ui_mark_no_builder_reads_is_refused_and_the_layout_marks_are_read():
    out = scratch("ui6")
    for mark in [{"nothing": 1}, {"fg2": "#ffffff"}, {"z": 3}, {"textOverflow": True}]:
        result = ui_for(Host(), out_dir=out, ui_marks={"hud/score": mark}).run(lambda: None)
        eq(result["problems"], [{"code": "exporter.config_invalid", "key": "ui_marks"}], "refused, not silently ignored: " + repr(mark))
    eq(os.listdir(out), [], "nothing was written")
    every = {"fg": "#ffffff", "bg": "#000000", "weight": 700, "id": "s", "skip": False, "decor": False, "contrast": "text", "layout": "text", "interactive": False, "scrolls": False}
    result = ui_for(Host(), out_dir=out, ui_marks={"hud/score": every}).run(lambda: None)
    eq(result["problems"], [], "every mark of either builder is accepted")
    shown = ui_for(Host(), out_dir=out, ui_marks={"hud/score": {"layout": "button", "interactive": True, "id": "play"}}).run(lambda: None)
    eq(shown["state"], "written", "the layout marks are read")
    layout = [path for path in shown["files"] if path.endswith(".layout-stress.json")][0]
    elements = {element["id"]: element for element in vectors.parse(vectors.read_text(layout))["layouts"][0]["elements"]}
    eq((elements["play"]["kind"], elements["play"]["interactive"]), ("button", True), "the layout mark decided the element")


def check_regression_a_refused_export_is_not_a_success_for_the_testcase():
    out = scratch("ui7")
    export = ui_for(Host(), out_dir=out, ui_strict=True)
    ok(not export.succeeded(), "nothing has run")
    eq(export.run(lambda: None)["state"], "failed", "strict refuses the omissions of the screen")
    ok(export.finished() and not export.succeeded(), "finished, and not a success: the testcase must end non-zero")
    good = ui_for(Host(), out_dir=out)
    good.run(lambda: None)
    ok(good.succeeded(), "a written file is a success")
    ui_module.instance = None
    ok(not ui_module.succeeded(), "no seam, no success")
    ui_module.instance = good
    ok(ui_module.succeeded(), "the module entry point answers for the installed seam")
    ui_module.instance = None


def layout_model(result):
    paths = [path for path in result["files"] if path.endswith(".layout-stress.json")]
    eq(len(paths), 1, "one layout file")
    return vectors.parse(vectors.read_text(paths[0]))


def check_the_ui_export_writes_the_layout_beside_the_contrast_at_the_virtual_size():
    out = scratch("ui8")
    export = ui_for(Host(), FakeEngine(), out_dir=out, ui_safe_area={"left": 16, "top": 9, "right": 16, "bottom": 9})
    result = export.run(lambda: None)
    eq(result["problems"], [], "no problem")
    eq(sorted(os.path.basename(path) for path in result["files"]), ["ui-001.layout-stress.json", "ui-001.ui-contrast.json"], "both files, one run")
    eq(result["files"][0].endswith(".ui-contrast.json"), True, "the contrast first")
    ok(export.succeeded(), "a success for the testcase")
    eq(sorted(result["summary"]), ["contrast", "layout"], "a summary of each")
    layout = layout_model(result)["layouts"][0]
    eq(layout["screen"], "hud", "the screen id of the table")
    eq(layout["viewport"], {"width": 1280, "height": 720}, "the virtual size the engine gave, no other")
    eq(layout["safeArea"], {"x": 16, "y": 9, "w": 1248, "h": 702}, "the declared insets")
    elements = {element["id"]: element for element in layout["elements"]}
    eq(sorted(elements), ["Button.5", "go", "score", "tagged"], "the elements the table decides; the textbutton's text keeps its widget id")
    eq(elements["score"], {"id": "score", "kind": "text", "interactive": False, "x": 20, "y": 20, "w": 120, "h": 29}, "the box of the walk, the offsets summed down the tree")
    eq((elements["Button.5"]["kind"], elements["Button.5"]["interactive"]), ("button", True), "a button is interactive")
    eq(elements["go"]["parent"], "Button.5", "the text is the button's child")
    eq("parent" in elements["score"], False, "a root element has no parent")
    eq(elements["tagged"]["kind"], "text", "a tagged text is a box all the same: only its colour is unresolvable")
    eq(export.engine.events, ["show hud", "capture 1280x720", "hide hud"], "one capture serves both exports")


def check_a_second_run_at_another_virtual_size_writes_a_layout_at_that_size():
    out = scratch("ui9")
    sizes = []
    for size in [(1280, 720), (640, 360)]:
        result = ui_for(Host(), FakeEngine(size=size), out_dir=out).run(lambda: None)
        eq(result["state"], "written", "written at %r" % (size,))
        sizes.append(layout_model(result)["layouts"][0]["viewport"])
    eq(sizes, [{"width": 1280, "height": 720}, {"width": 640, "height": 360}], "each run is laid out at the size the engine reported")
    eq(sorted(os.listdir(out)), ["ui-001.layout-stress.json", "ui-001.ui-contrast.json", "ui-002.layout-stress.json", "ui-002.ui-contrast.json"], "never overwritten: the next number of each series")


def check_a_layout_that_is_refused_writes_neither_file_and_is_not_a_success():
    out = scratch("ui10")
    export = ui_for(Host(), out_dir=out, ui_marks={"hud/score": {"scrolls": True}})
    result = export.run(lambda: None)
    eq(result["state"], "failed", "the layout builder refuses a scrolls mark on a node that does not clip")
    eq(result["problems"][0]["code"], "exporter.mark_invalid", "with the code of the mark")
    eq(os.listdir(out), [], "the contrast file was not written either: all or nothing")
    ok(export.finished() and not export.succeeded(), "finished, not a success: the testcase ends non-zero")
    insets = ui_for(Host(), out_dir=out, ui_safe_area={"left": 1000, "right": 1000}).run(lambda: None)
    eq(insets["problems"], [{"code": "exporter.config_invalid", "key": "safe_area"}], "insets that leave no pixel at the virtual size")
    eq(os.listdir(out), [], "nothing was written")
    wrong = ui_for(Host(), out_dir=out, ui_safe_area={"left": -1}).run(lambda: None)
    eq(wrong["problems"], [{"code": "exporter.config_invalid", "key": "safe_area"}], "a negative inset")
    eq(ui_for(Host(), out_dir=out, ui_classes={"Button": {"layout": "nothing"}}).run(lambda: None)["problems"], [{"code": "exporter.config_invalid", "key": "ui_classes"}], "a wrong layout class table")
    strict = ui_for(Host(), out_dir=out, ui_strict=True).run(lambda: None)
    eq(strict["state"], "failed", "strict still refuses the omissions of the contrast file")
    eq(os.listdir(out), [], "and no layout file is left")


def check_the_game_class_table_decides_the_layout_kinds_of_its_own_classes():
    out = scratch("ui11")
    classes = {"MultiBox": {"layout": "container"}, "Text": {"layout": "unmarked"}}
    result = ui_for(Host(), out_dir=out, ui_classes=classes, ui_marks={"hud/score": {"layout": "text", "interactive": False}}).run(lambda: None)
    eq(result["state"], "written", "written")
    ids = sorted(element["id"] for element in layout_model(result)["layouts"][0]["elements"])
    eq(ids, ["Button.5", "MultiBox.0", "MultiBox.3", "score"], "the box class is now a container, the button stays one, and the texts are unmarked but the declared one")


def check_a_screen_that_is_not_shown_and_an_engine_failure_are_reported_and_the_screen_is_hidden():
    out = scratch("ui5")
    engine = FakeEngine(missing=True)
    result = ui_for(Host(), engine, out_dir=out).run(lambda: None)
    eq(result["problems"], [{"code": "exporter.resource_unreadable", "path": "hud"}], "no such screen")
    eq(engine.events[-1], "remove hud", "hidden again")
    host = Host()
    failing = FakeEngine(fail_capture=True)
    result = ui_for(host, failing, out_dir=out).run(lambda: None)
    eq(result["state"], "failed", "failed, not raised")
    eq(result["problems"], [{"code": "exporter.internal_error", "error": "RuntimeError"}], "the code of a bug")
    eq(failing.events[-1], "remove hud", "hidden again after a failure")
    ok(any(line.startswith("exporter.internal_error") for line in host.lines), "said in the log")
    eq(os.listdir(out), [], "nothing was written")
    ok(ui_for(Host(), out_dir=out).finished() is False, "not finished before a run")
    raising = Host()
    raising.log = lambda text: (_ for _ in ()).throw(OSError("log failed"))
    eq(ui_for(raising, FakeEngine(fail_capture=True), out_dir=out).run(lambda: None)["state"], "failed", "a log that fails is not a crash")


def check_a_quit_of_the_engine_during_the_export_is_not_an_internal_error_and_goes_on_to_the_engine():
    """E32 (R9, `confirm`): the quit that ended a hung export came out of the pause, was caught by the broad `except Exception` and was
    logged as `exporter.internal_error` ("QuitException"). The engine's own control flow must pass through."""
    out = scratch("ui_quit")
    host = Host()
    engine = FakeEngine()
    export = ui_for(host, engine, out_dir=out)

    def quitting():
        raise FakeQuit()

    raised = False
    try:
        export.run(quitting)
    except FakeQuit:
        raised = True
    ok(raised, "the quit went on to the engine")
    eq(export.last["state"], "interrupted", "the run is said to have ended without a file")
    eq(export.last["problems"], [], "and it is no problem")
    ok(export.finished() and not export.succeeded(), "finished, not succeeded")
    eq([line.split(":")[0] for line in host.lines], ["exporter.screen_left"], "the log names the screen it left (E59), and no error")
    eq(engine.events[-1], "remove hud", "the screen was hidden again")
    eq(os.listdir(out), [], "nothing was written")
    from shipcheck import engine as engine_module

    class Game:
        class QuitException(Exception):
            pass

        class JumpException(Exception):
            pass

    class Renpy:
        game = Game

    real = engine_module.Engine(Renpy(), None)
    ok(real.is_control(Game.QuitException()) and real.is_control(Game.JumpException()), "the engine's control flow is told by its classes")
    ok(not real.is_control(RuntimeError("a bug")), "a bug is not")
    ok(not engine_module.Engine(object(), None).is_control(FakeQuit()), "an engine object with no game module tells none")


# ---------------------------------------------------------------- E59: the time limit of one declared screen

class FakeTimer:
    """A `threading.Timer` that fires only when the test says so."""

    def __init__(self, seconds, function):
        self.seconds = seconds
        self.function = function
        self.daemon = False
        self.started = False
        self.cancelled = False

    def start(self):
        self.started = True

    def cancel(self):
        self.cancelled = True


def watch_for(host):
    timers = []

    def timer(seconds, function):
        timers.append(FakeTimer(seconds, function))
        return timers[-1]

    return watchdog.ScreenWatch(host.monotonic_ns, timer), timers


def check_the_screen_watch_raises_once_after_the_limit_and_says_stuck_only_while_armed():
    host = Host()
    watch, timers = watch_for(host)
    watch.periodic()  # nothing armed
    eq(watch.disarm(), False, "nothing armed, nothing expired")
    said = []
    watch.arm(3, lambda: said.append(1))
    eq((timers[0].seconds, timers[0].daemon, timers[0].started), (3 + watchdog.GRACE_S, True, True), "a daemon timer, after the grace")
    host.now += 2999 * MS
    watch.periodic()
    host.now += 1 * MS
    try:
        watch.periodic()
        raise AssertionError("the limit passed")
    except watchdog.ScreenTimeout:
        pass
    watch.periodic()  # raised once
    timers[0].function()
    eq(said, [1], "a screen still running after the grace is said, though periodic had raised: it may have caught that")
    del said[:]
    eq(watch.disarm(), True, "expired")
    ok(timers[0].cancelled, "the timer is cancelled")
    ok(not issubclass(watchdog.ScreenTimeout, Exception), "a game's `except Exception` does not swallow it")
    watch.arm(3, lambda: said.append(2))
    timers[1].function()
    eq(said, [2], "a screen with no interaction: only the message")
    host.now += 3000 * MS
    eq(watch.disarm(), True, "late without periodic is expired too")
    watch.arm(3, lambda: said.append(3))
    eq(watch.disarm(), False, "in time")
    timers[2].function()
    watch.periodic()
    eq(said, [2], "a timer that fires after disarm says nothing")


THREE = [{"id": name, "screen": name, "backdrop": "#101010"} for name in ["one", "two", "three"]]


def blocked_export(out, **settings):
    host = Host()
    engine = FakeEngine()
    export = ui_for(host, engine, out_dir=out, ui_screens=THREE, ui_screen_timeout=3, **settings)
    export.watch, timers = watch_for(host)
    return export, host, engine, timers


def check_a_screen_over_its_limit_is_named_the_others_are_still_handled_and_nothing_is_written():
    out = scratch("ui_timeout")
    export, host, engine, _ = blocked_export(out, ui_marks={"two/score": {"weight": 300}})
    calls = []

    def settle():
        calls.append(1)
        if len(calls) == 2:  # the second screen holds its interaction; the engine's periodic callback runs inside it
            host.now += 3000 * MS
            export.periodic()

    result = export.run(settle)
    eq(result["state"], "failed", "the run fails")
    eq(result["problems"], [{"code": "exporter.screen_timeout", "screen": "two", "limit": 3, "rest": "three"}], "the screen is named; its own unmatched mark is not")
    eq([line for line in host.lines if "screen_timeout" in line], [messages.text(result["problems"][0])], "said once")
    eq([event for event in engine.events if not event.startswith("capture")], ["show one", "hide one", "show two", "remove two", "show three", "hide three"], "removed, and the next screen handled")
    eq(os.listdir(out), [], "nothing was written")
    ok(export.finished() and not export.succeeded(), "finished, not succeeded")


def check_a_screen_that_comes_back_late_and_one_the_engine_refused_after_it_are_both_reported():
    out = scratch("ui_late")
    export, host, engine, timers = blocked_export(out)
    calls = []

    def settle():
        calls.append(1)
        if len(calls) == 1:  # no interaction runs: the timer says it, then the screen comes back by itself
            host.now += 9000 * MS
            timers[0].function()
            engine.missing = True  # the next screen is then refused

    result = export.run(settle)
    eq([line.split(":")[0] for line in host.lines][:2], ["exporter.screen_stuck", "exporter.screen_timeout"], "the message first, then the outcome")
    ok('screens still waiting: two, three.' in host.lines[0], "the screens not reached are listed")
    eq([problem["code"] for problem in result["problems"]], ["exporter.screen_timeout", "exporter.resource_unreadable"], "both")
    eq(os.listdir(out), [], "nothing was written")


def check_an_error_after_the_limit_is_the_timeout_and_before_it_names_the_screen():
    export, host, _, _ = blocked_export(scratch("ui_late_error"))

    def late():
        host.now += 3000 * MS
        raise RuntimeError("broke while being stopped")

    eq([problem["code"] for problem in export.run(late)["problems"]], ["exporter.screen_timeout"] * 3, "each screen is over its limit")

    def early():
        raise RuntimeError("a screen that raises")

    eq(export.run(early)["problems"], [{"code": "exporter.screen_failed", "screen": "one", "error": "RuntimeError", "rest": "two, three"}], "the screen that raised is named")


def check_regression_a_screen_that_catches_the_timeout_and_blocks_on_is_still_said_stuck():
    """E59 review: `periodic` raises once; a screen with a bare `except:` around its pause, or one that blocks again in its `finally`,
    swallowed it and ended with no line of the plugin, because the timer then stayed silent."""
    export, host, _, timers = blocked_export(scratch("ui_swallow"))

    def swallows():
        host.now += 3000 * MS
        try:
            export.periodic()
        except:  # noqa: E722 - the game's own bare except
            pass
        export.periodic()  # it blocks on: nothing is raised again
        timers[-1].function()  # the timer, after the grace

    export.run(swallows)
    eq([line.split(":")[0] for line in host.lines][:2], ["exporter.screen_stuck", "exporter.screen_timeout"], "said while it runs")


def check_regression_a_timer_that_cannot_start_leaves_no_limit_armed():
    """E59 review: `arm` was outside the `try`, so the limit of a screen whose timer thread did not start stayed armed and raised later."""
    host = Host()

    def no_thread(seconds, function):
        class Dead(FakeTimer):
            def start(self):
                raise RuntimeError("can't start new thread")

        return Dead(seconds, function)

    export = ui_for(host, out_dir=scratch("ui_nothread"))
    export.watch = watchdog.ScreenWatch(host.monotonic_ns, no_thread)
    eq([problem["code"] for problem in export.run(lambda: None)["problems"]], ["exporter.internal_error"], "said")
    host.now += 1000000 * MS
    export.periodic()  # raises ScreenTimeout when the limit was left armed


class HidingEngine(FakeEngine):
    """The game's `on "hide"` of the screen `two` does what the test gives."""

    def __init__(self, on_hide):
        FakeEngine.__init__(self)
        self.on_hide = on_hide

    def hide(self, declared, immediately=False):
        FakeEngine.hide(self, declared, immediately)
        if declared["screen"] == "two" and not immediately:
            self.on_hide()


def check_regression_a_screen_that_blocks_or_fails_while_it_is_hidden_is_named_and_removed():
    """E59, review of PR #74: the limit ended before the screen was hidden, so an `on "hide"` that blocked hung the export with no line."""
    out = scratch("ui_hide")
    export, host, engine, timers = blocked_export(out)

    def blocks():
        host.now += 3000 * MS
        export.periodic()

    export.engine = HidingEngine(blocks)
    result = export.run(lambda: None)
    eq(result["problems"], [{"code": "exporter.screen_timeout", "screen": "two", "limit": 3, "rest": "three"}], "named, once")
    eq([event for event in export.engine.events if not event.startswith("capture")], ["show one", "hide one", "show two", "hide two", "remove two", "show three", "hide three"], "removed at once, then the next screen")
    eq(os.listdir(out), [], "no file")

    def loops():
        host.now += 9000 * MS
        timers[-1].function()

    del host.lines[:]
    export.engine = HidingEngine(loops)
    export.run(lambda: None)
    eq([line.split(":")[0] for line in host.lines][:2], ["exporter.screen_stuck", "exporter.screen_timeout"], "a hide that never returns is said while it runs")

    def raises():
        raise RuntimeError("on hide")

    export.engine = HidingEngine(raises)
    eq(export.run(lambda: None)["problems"], [{"code": "exporter.screen_failed", "screen": "two", "error": "RuntimeError", "rest": "three"}], "an error of the hide is the screen's")

    def jumps():
        raise FakeQuit()

    del host.lines[:]
    export.engine = HidingEngine(jumps)
    try:
        export.run(lambda: None)
        raise AssertionError("the engine's control flow goes on")
    except FakeQuit:
        pass
    eq([line.split(":")[0] for line in host.lines], ["exporter.screen_left"], "and the screen it left is named")
    eq(export.engine.events[-1], "remove two", "removed")


def check_a_failed_show_is_not_hidden_by_the_hide_because_the_screen_is_removed_without_it():
    export, _, _, _ = blocked_export(scratch("ui_show_then_hide"))

    def never():
        raise AssertionError("the game's `on hide` must not run after a failed show")

    export.engine = HidingEngine(never)
    calls = []

    def settle():
        calls.append(1)
        if len(calls) == 2:
            raise RuntimeError("the show")

    eq([problem["code"] for problem in export.run(settle)["problems"]], ["exporter.screen_failed"], "the show's error")
    eq(export.engine.events[-1], "remove two", "removed")


def check_a_wrong_screen_timeout_is_refused():
    out = scratch("ui_limit")
    for value in [0, 101, 3.0, True, "3"]:
        result = ui_for(Host(), out_dir=out, ui_screen_timeout=value).run(lambda: None)
        eq(result["problems"], [{"code": "exporter.config_invalid", "key": "ui_screen_timeout"}], repr(value))
    eq(os.listdir(out), [], "nothing was written")


def check_the_module_entry_points_answer_without_an_installed_seam_and_after_one():
    ui_module.instance = None
    eq(ui_module.run(lambda: None)["problems"], [{"code": "exporter.config_invalid", "key": "host"}], "no seam")
    eq(ui_module.finished(), False, "not finished")
    installed = ui_module.install(Host(), UiSettings(), FakeEngine())
    ok(ui_module.install(Host(), UiSettings(), FakeEngine()) is installed, "a second install returns the first")
    ui_module.instance = None


# ---------------------------------------------------------------- the manifest command

class ManifestSettings:
    manifest = {}


def manifest_for(folder, **config):
    chosen = ManifestSettings()
    chosen.manifest = dict(config)
    return chosen


def check_the_manifest_command_writes_the_manifest_of_a_built_folder_and_never_overwrites():
    root = scratch("dist")
    put(root, "game/script.rpyc", b"compiled")
    put(root, "game/images/a.png", b"png")
    put(root, "renpy.sh", b"#!/bin/sh")
    host = Host(gamedir="/project/game")
    settings = manifest_for(root, build={"name": "Fixture", "version": "1.0", "platform": "linux-x64"}, rules=[{"match": "renpy.sh", "critical": True}])
    result = manifest_command.run(host, settings, {"--folder": root})
    eq(result["ok"], True, "written: " + str(result["problems"]))
    eq(result["path"], root + "/shipcheck.manifest.json", "into the folder")
    model = vectors.parse(vectors.read_text(result["path"]))
    eq([file["path"] for file in model["files"]], ["game/images/a.png", "game/script.rpyc", "renpy.sh"], "the walk, in code point order")
    eq(model["build"], {"name": "Fixture", "version": "1.0", "platform": "linux-x64"}, "labels")
    written = [line for line in host.lines if line.startswith("exporter.manifest_written")]
    eq(len(written), 1, "E32 (R4): a successful run says one line: " + str(host.lines))
    ok("shipcheck.manifest.json" in written[0] and "3 file(s) listed, 3 file(s) walked, 20 bytes" in written[0], "naming the file and the counts: " + written[0])
    again = manifest_command.run(host, settings, {"--folder": root})
    eq(again["ok"], False, "the second run is refused")
    eq(len([line for line in host.lines if line.startswith("exporter.manifest_written")]), 1, "a refused run says no written line")
    eq(again["problems"], [{"code": "exporter.file_exists", "name": "shipcheck.manifest.json"}], "never overwritten")
    ok(any(line.startswith("exporter.file_exists") for line in host.lines), "and logged")


def check_the_manifest_command_refuses_a_folder_that_is_not_a_plain_absolute_one_outside_game():
    root = scratch("dist2")
    host = Host(gamedir=root + "/game")
    for value in [None, "", "relative/dir", root + "/../x", root + "/a\x01b"]:
        result = manifest_command.run(host, ManifestSettings(), {"--folder": value})
        eq(result["problems"][0]["code"], "exporter.switch_invalid", "refused: " + repr(value))
    eq(manifest_command.run(host, ManifestSettings(), {"--folder": root + "/game"})["problems"][0]["code"], "exporter.destination_in_game", "the game folder itself")
    eq(manifest_command.run(host, ManifestSettings(), {"--folder": root + "/game/sub"})["problems"][0]["code"], "exporter.destination_in_game", "below it")
    eq(manifest_command.run(Host(gamedir=""), ManifestSettings(), {"--folder": root})["problems"][0]["code"], "exporter.destination_in_game", "no game folder known")
    missing = manifest_command.run(host, ManifestSettings(), {"--folder": root + "/nothing"})
    eq(missing["problems"], [{"code": "exporter.build_folder_missing", "folder": root + "/nothing"}], "a folder that does not exist")
    for settings in [manifest_for(root, nothing=1), manifest_for(root, root="/x")]:
        refused = manifest_command.run(host, settings, {"--folder": root})
        eq(refused["ok"], False, "a wrong setting is refused")
    wrong = ManifestSettings()
    wrong.manifest = []
    eq(manifest_command.run(host, wrong, {"--folder": root})["problems"], [{"code": "exporter.config_invalid", "key": "manifest"}], "the setting must be a dictionary")
    eq(os.listdir(root), [], "nothing was written")


def check_the_manifest_command_says_a_bug_and_never_raises():
    host = Host(gamedir="/project/game")

    class Exploding:
        @property
        def manifest(self):
            raise ValueError("boom")

    result = manifest_command.run(host, Exploding(), {"--folder": scratch("dist3")})
    eq(result["problems"], [{"code": "exporter.internal_error", "error": "ValueError"}], "a bug is a code")
    host.log = lambda text: (_ for _ in ()).throw(OSError("log failed"))
    eq(manifest_command.run(host, Exploding(), {"--folder": "/tmp"})["ok"], False, "a log that fails is not a crash")


class FakeArguments:
    def __init__(self, folder):
        self.commands = {}
        self.folder = folder

    class Parser:
        def __init__(self, folder, description=""):
            self.folder = folder

        def add_argument(self, *names, **options):
            pass

        def parse_args(self):
            class Args:
                pass
            args = Args()
            args.folder = self.folder
            return args

    def ArgumentParser(self, description=""):
        return FakeArguments.Parser(self.folder, description)

    def register_command(self, name, function, uses_display=False):
        self.commands[name] = (function, uses_display)


class FakeRenpy:
    version_only = "8.6.2"

    def __init__(self, folder):
        self.arguments = FakeArguments(folder)


class FakeConfig:
    developer = True
    basedir = "/project"
    gamedir = "/project/game"
    audio_filename_callback = None
    screen_width = 1280
    screen_height = 720

    def __init__(self):
        self.periodic_callbacks = []
        self.quit_callbacks = []


def check_the_manifest_function_of_the_engine_ends_the_run_and_carries_the_exit_status():
    root = scratch("dist4")
    put(root, "a.txt", b"a")
    host = Host(gamedir="/project/game")
    settings = manifest_for(root)
    run = wire.manifest(host, settings, FakeRenpy(root))
    eq(run(), False, "written: the run ends, true would start the game")
    try:
        wire.manifest(host, settings, FakeRenpy(root))()
        raise AssertionError("a refused manifest must end with a non-zero status")
    except SystemExit as stop:
        eq(stop.code, 1, "the status of a refusal")


def check_install_registers_the_two_commands_with_the_right_display_flag():
    from shipcheck import runtime as runtime_module
    saved = runtime_module.instance
    runtime_module.instance = None
    ui_module.instance = None
    renpy = FakeRenpy("/x")
    try:
        config = FakeConfig()
        wire.install(config, renpy, UiSettings())
        wire.install(config, renpy, UiSettings())
        eq(config.periodic_callbacks.count(ui_module.instance.periodic), 1, "the screen limit runs as a periodic callback, once (E59)")
        eq(sorted(renpy.arguments.commands), ["shipcheck_capture", "shipcheck_manifest"], "both commands")
        eq(renpy.arguments.commands["shipcheck_manifest"][1], False, "the manifest needs no display (dummy drivers)")
        eq(renpy.arguments.commands["shipcheck_capture"][1], True, "the capture does")
        ok(ui_module.instance is not None, "the UI export is installed")
    finally:
        runtime_module.instance = saved
        ui_module.instance = None


CHECKS = sorted(name for name in dir(sys.modules[__name__]) if name.startswith("check_") and callable(globals()[name]))
