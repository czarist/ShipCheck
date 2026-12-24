"""Layout stress export, `docs/layout-stress.md` section 2: validator and canonical writer.

Model: `export` {`name`, `engine`, `build`} (optional), `layouts` [{`screen`, `viewport` {`width`, `height`}, `safeArea`
{`x`, `y`, `w`, `h`} (optional), `elements` [{`id`, `kind`, `interactive`, `x`, `y`, `w`, `h`, and the optional `z`,
`parent`, `clip` {`x`, `y`, `w`, `h`}, `scrolls`, `textOverflow`}]}]. An optional member that the model holds is written,
`false` included (8.2 writes `"textOverflow": false`)."""

from .. import check
from .. import problems as problems_module
from .. import text

FORMAT = "shipcheck.layout-stress"
SUFFIX = ".layout-stress.json"
ID = r"^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}\Z"
KINDS = ["button", "text", "image", "container", "decor"]
MAX_LAYOUTS = 120
MAX_ELEMENTS = 1000
MAX_ELEMENTS_EXPORT = 10000
MAX_INTERACTIVE = 256
MAX_ANCESTORS = 16
MAX_VIEWPORT = 32768
MAX_EXPORTS = 4
COORD = 1000000
TOP = ["format", "formatVersion", "x-exporter", "export", "layouts"]
LAYOUT = ["screen", "viewport", "safeArea", "elements"]
ELEMENT = ["id", "kind", "interactive", "x", "y", "w", "h", "z", "parent", "clip", "scrolls", "textOverflow"]
RECT = ["x", "y", "w", "h"]


def validate(model):
    report = problems_module.Problems()
    if type(model) is not dict:
        report.add("wrong_type", "")
        return report.items
    check.header(report, model, FORMAT)
    check.object(report, model, "", TOP, ["layouts"])
    if not check.present(model, ["layouts"]):
        return report.items
    if "export" in model:
        check.labels(report, model["export"], "/export", ["name", "engine", "build"])
    layouts = model.get("layouts")
    if not check.array(report, layouts, "/layouts", 1, MAX_LAYOUTS):
        return report.items
    keys = {}
    total = 0
    for l in range(len(layouts)):
        at = "/layouts/" + str(l)
        layout = layouts[l]
        if not check.object(report, layout, at, LAYOUT, ["screen", "viewport", "elements"]):
            continue
        size = _viewport(report, layout["viewport"], at + "/viewport")
        if check.token(report, layout["screen"], at + "/screen", ID) and len(size) == 2:
            check.unique(report, keys, "%s %dx%d" % (layout["screen"], size[0], size[1]), at + "/screen")
        if "safeArea" in layout and len(size) == 2:
            _safe_area(report, layout["safeArea"], at + "/safeArea", size)
        if type(layout["elements"]) is not list:
            report.add("wrong_type", at + "/elements")
            continue
        total += len(layout["elements"])
        if len(layout["elements"]) > MAX_ELEMENTS or total > MAX_ELEMENTS_EXPORT:
            report.add("too_many_items", at + "/elements")
            return report.items
        _elements(report, layout["elements"], at + "/elements")
    return report.items


def _viewport(report, viewport, pointer):
    """Returns [width, height] when both are valid, else []."""
    if not check.object(report, viewport, pointer, ["width", "height"], ["width", "height"]):
        return []
    w_ok = check.integer(report, viewport["width"], pointer + "/width", 1, MAX_VIEWPORT)
    h_ok = check.integer(report, viewport["height"], pointer + "/height", 1, MAX_VIEWPORT)
    return [viewport["width"], viewport["height"]] if w_ok and h_ok else []


def _safe_area(report, area, pointer, size):
    """Inside the viewport: x, y >= 0; w, h >= 1; x + w <= W; y + h <= H (the pointer names the member)."""
    if not check.object(report, area, pointer, RECT, RECT):
        return
    x_ok = check.integer(report, area["x"], pointer + "/x", 0, check.MAX_SAFE)
    y_ok = check.integer(report, area["y"], pointer + "/y", 0, check.MAX_SAFE)
    w_ok = check.integer(report, area["w"], pointer + "/w", 1, check.MAX_SAFE)
    h_ok = check.integer(report, area["h"], pointer + "/h", 1, check.MAX_SAFE)
    if x_ok and w_ok and area["x"] + area["w"] > size[0]:
        report.add("invalid_value", pointer + "/w")
    if y_ok and h_ok and area["y"] + area["h"] > size[1]:
        report.add("invalid_value", pointer + "/h")


def _elements(report, elements, pointer):
    ids = {}  # id -> the number of ancestors of that element
    interactive = 0
    for e in range(len(elements)):
        if report.full:
            return
        at = pointer + "/" + str(e)
        element = elements[e]
        if not check.object(report, element, at, ELEMENT, ["id", "kind", "interactive", "x", "y", "w", "h"]):
            continue
        kind = ""
        if check.choice(report, element["kind"], at + "/kind", KINDS):
            kind = element["kind"]
        if check.boolean(report, element["interactive"], at + "/interactive") and element["interactive"]:
            interactive += 1
            if kind == "decor":
                report.add("invalid_value", at + "/interactive")
            if interactive == MAX_INTERACTIVE + 1:
                report.add("too_many_items", pointer)
        _box(report, element, at)
        _flags(report, element, at, kind)
        depth = _parent(report, element, at, ids)
        if check.token(report, element["id"], at + "/id", ID):
            if element["id"] in ids:
                report.add("duplicate_name", at + "/id")
            else:
                ids[element["id"]] = depth


def _box(report, element, at):
    check.integer(report, element["x"], at + "/x", -COORD, COORD)
    check.integer(report, element["y"], at + "/y", -COORD, COORD)
    check.integer(report, element["w"], at + "/w", 1, COORD)
    check.integer(report, element["h"], at + "/h", 1, COORD)
    if "z" in element:
        check.integer(report, element["z"], at + "/z", -COORD, COORD)
    if "clip" in element and check.object(report, element["clip"], at + "/clip", RECT, RECT):
        check.integer(report, element["clip"]["x"], at + "/clip/x", -COORD, COORD)
        check.integer(report, element["clip"]["y"], at + "/clip/y", -COORD, COORD)
        check.integer(report, element["clip"]["w"], at + "/clip/w", 0, COORD)
        check.integer(report, element["clip"]["h"], at + "/clip/h", 0, COORD)


def _flags(report, element, at, kind):
    """`scrolls` true needs a `clip`; `textOverflow` true only on a `text`."""
    if "scrolls" in element and check.boolean(report, element["scrolls"], at + "/scrolls"):
        if element["scrolls"] and "clip" not in element:
            report.add("invalid_value", at + "/scrolls")
    if "textOverflow" in element and check.boolean(report, element["textOverflow"], at + "/textOverflow"):
        if element["textOverflow"] and kind != "" and kind != "text":
            report.add("invalid_value", at + "/textOverflow")


def _parent(report, element, at, ids):
    """`parent`: an earlier element of the same layout, at most 16 ancestors. Returns this element's ancestors."""
    if "parent" not in element:
        return 0
    if type(element["parent"]) is not str:
        report.add("wrong_type", at + "/parent")
        return 0
    if element["parent"] not in ids:
        report.add("invalid_reference", at + "/parent")
        return 0
    depth = ids[element["parent"]] + 1
    if depth > MAX_ANCESTORS:
        report.add("too_deep", at + "/parent")
    return depth


def write(model):
    """The canonical text of a valid model: the layout of docs/layout-stress.md 8.2."""
    out = ["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"]
    if check.EXPORTER_MEMBER in model:
        out.append("\"x-exporter\": " + text.quote(model[check.EXPORTER_MEMBER]) + ",\n")
    if "export" in model and model["export"]:
        out.append("\"export\": " + text.compact(model["export"], ["name", "engine", "build"]) + ",\n")
    layouts = []
    for layout in model["layouts"]:
        raw = {"viewport": text.compact(layout["viewport"], ["width", "height"]), "elements": "["}
        if "safeArea" in layout:
            raw["safeArea"] = text.compact(layout["safeArea"], RECT)
        lines = []
        for element in layout["elements"]:
            clip = {"clip": text.compact(element["clip"], RECT)} if "clip" in element else {}
            lines.append(text.compact(element, ELEMENT, clip))
        head = text.compact(layout, LAYOUT, raw)  # ends with `"elements": [}`: the `}` is dropped
        layouts.append(head[:-1] + "\n" + text.block(lines) + "]}")
    out.append("\"layouts\": [\n" + text.block(layouts) + "]\n}\n")
    return text.to_bytes("".join(out))
