"""UI contrast export, `docs/ui-contrast.md` section 2: validator and canonical writer.

Model: `export` {`name`, `engine`, `build`} (optional), `screens` [{`id`, `elements` [{`id`, `kind`, `fg`, `bg`, `sizePx`,
`weight`}]}]. Colours are `#rrggbb` or `#rrggbbaa`; the writer writes them in lower case (one spelling; the format reads
both cases as the same colour, 2.7)."""

from .. import check
from .. import problems as problems_module
from .. import text

FORMAT = "shipcheck.ui-contrast"
SUFFIX = ".ui-contrast.json"
ID = r"^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}\Z"
COLOUR = r"^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?\Z"
KINDS = ["text", "component", "exempt"]
MAX_SCREENS = 100
MAX_ELEMENTS = 5000
MAX_EXPORTS = 4
TOP = ["format", "formatVersion", "x-exporter", "export", "screens"]
ELEMENT = ["id", "kind", "fg", "bg", "sizePx", "weight"]


def validate(model):
    report = problems_module.Problems()
    if type(model) is not dict:
        report.add("wrong_type", "")
        return report.items
    check.header(report, model, FORMAT)
    check.object(report, model, "", TOP, ["screens"])
    if not check.present(model, ["screens"]):
        return report.items
    if "export" in model:
        check.labels(report, model["export"], "/export", ["name", "engine", "build"])
    screens = model.get("screens")
    if not check.array(report, screens, "/screens", 1, MAX_SCREENS):
        return report.items
    ids = {}
    total = 0
    for s in range(len(screens)):
        at = "/screens/" + str(s)
        screen = screens[s]
        if not check.object(report, screen, at, ["id", "elements"], ["id", "elements"]):
            continue
        if check.token(report, screen["id"], at + "/id", ID):
            check.unique(report, ids, screen["id"], at + "/id")
        if type(screen["elements"]) is not list:
            report.add("wrong_type", at + "/elements")
            continue
        total += len(screen["elements"])
        if total > MAX_ELEMENTS:
            report.add("too_many_items", at + "/elements")
            return report.items
        _elements(report, screen["elements"], at + "/elements")
    return report.items


def _elements(report, elements, pointer):
    ids = {}
    for e in range(len(elements)):
        if report.full:
            return
        at = pointer + "/" + str(e)
        element = elements[e]
        if not check.object(report, element, at, ELEMENT, ["id", "kind"]):
            continue
        if check.token(report, element["id"], at + "/id", ID):
            check.unique(report, ids, element["id"], at + "/id")
        kind = ""
        if check.choice(report, element["kind"], at + "/kind", KINDS):
            kind = element["kind"]
        _colours(report, element, at, kind)
        _size(report, element, at, kind)


def _colours(report, element, at, kind):
    """`fg` and `bg`: required unless the element is `exempt`; `bg` opaque (no alpha, or `ff`)."""
    for key in ["fg", "bg"]:
        if key not in element:
            if kind == "text" or kind == "component":
                report.add("missing_member", at + "/" + key)
            continue
        if not check.token(report, element[key], at + "/" + key, COLOUR):
            continue
        if key == "bg" and len(element[key]) == 9 and element[key][-2:].lower() != "ff":
            report.add("invalid_value", at + "/bg")


def _size(report, element, at, kind):
    """`sizePx` required for `text`, `sizePx` and `weight` refused on a `component`; both 1 to 1000."""
    if kind == "text" and "sizePx" not in element:
        report.add("missing_member", at + "/sizePx")
    for key in ["sizePx", "weight"]:
        if key not in element:
            continue
        if kind == "component":
            report.add("invalid_value", at + "/" + key)
        else:
            check.integer(report, element[key], at + "/" + key, 1, 1000)


def write(model):
    """The canonical text of a valid model: the layout of docs/ui-contrast.md 8.2."""
    out = ["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"]
    if check.EXPORTER_MEMBER in model:
        out.append("\"x-exporter\": " + text.quote(model[check.EXPORTER_MEMBER]) + ",\n")
    if "export" in model and model["export"]:
        out.append("\"export\": " + text.compact(model["export"], ["name", "engine", "build"]) + ",\n")
    screens = []
    for screen in model["screens"]:
        lines = []
        for element in screen["elements"]:
            raw = {}
            for key in ["fg", "bg"]:
                if key in element:
                    raw[key] = text.quote(element[key].lower())
            lines.append(text.compact(element, ELEMENT, raw))
        screens.append("{\"id\": " + text.quote(screen["id"]) + ", \"elements\": [\n" + text.block(lines) + "]}")
    out.append("\"screens\": [\n" + text.block(screens) + "]\n}\n")
    return text.to_bytes("".join(out))
