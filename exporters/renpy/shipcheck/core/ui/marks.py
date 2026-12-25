"""Marks and the class table of the UI exports (docs/exporters.md 3.2, 14.6, EX-7, EX-49). `kind` is the developer's to state
(the formats have no default): a mark on the node wins, else a documented table from the engine class gives a value that the run
says it assumed (`exporter.element_assumed`), and a node that neither covers is left out and counted (`exporter.element_unmarked`),
never written as `exempt`.

The class table is data: the defaults below, which a game extends or overrides with its own table of class name to value
(settings `ui_classes`). A node record (the plain data the seam takes from a displayable) holds `path`, `classes` (the
displayable's class, then its ancestors, most specific first, as names), `marks` (the declared marks of the node), `disabled`,
`clips`, and, when it shows text, `text`.

The table has two columns, `contrast` and `layout` (docs/exporters.md 14.6, EX-53): the layout export is made at the game's virtual
size only, from the same node records."""

from .. import check
from . import colours

ID = r"^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}\Z"
ID_MAX = 64
CLASS_NAME = r"^[A-Za-z_][A-Za-z0-9_]{0,63}\Z"
# The marks, with the type of the value each takes. Ren'Py has no node metadata: they are declared in the game's tables, keyed by
# `<screen id>/<widget id or node path>` (docs/exporters.md 14.6).
MARKS = {
    "contrast": str, "layout": str, "interactive": bool, "scrolls": bool,
    "fg": str, "bg": str, "weight": int, "id": str, "skip": bool, "decor": bool,
}
CONTRAST_KINDS = ["text", "component", "exempt"]
LAYOUT_KINDS = ["button", "text", "image", "container", "decor"]
# The class tables. The first class of a node's chain (the most specific) that is listed decides: `structure` is a node with
# nothing to judge (a box that lays out its children, a Window that serves as a background layer, a Button whose text is its
# own child node), `unmarked` a class the table will not decide. A class that is not listed and has no listed parent is
# `unmarked`: an Image, a Movie or any displayable the table does not know is left out and counted.
CONTRAST_CLASSES = {
    "Text": "text", "Button": "structure", "Window": "structure", "MultiBox": "structure", "Fixed": "structure",
    "Container": "structure", "ScreenDisplayable": "structure", "Viewport": "structure", "Solid": "structure",
    "Transform": "structure", "Null": "structure",
    "Image": "unmarked", "DynamicImage": "unmarked", "Movie": "unmarked", "Frame": "unmarked",
}
TABLE_VALUES = ["text", "component", "exempt", "structure", "unmarked"]
# The layout column: `button` is interactive, `container` a box that holds others (a `Viewport` scrolls), `structure` has nothing to
# judge unless it clips (then it is exported as a container, so a clip is never lost), `unmarked` is left out and counted. Names the
# running engine does not have are harmless entries.
LAYOUT_CLASSES = {
    "Text": "text", "Button": "button", "Image": "image", "DynamicImage": "image", "Frame": "image", "Movie": "image",
    "Viewport": "container", "Window": "structure", "MultiBox": "structure", "Fixed": "structure", "Container": "structure",
    "ScreenDisplayable": "structure", "Solid": "structure", "Transform": "structure", "Null": "structure",
}
LAYOUT_TABLE_VALUES = ["button", "text", "image", "container", "structure", "unmarked"]


def table(declared):
    """The class tables of a run: the defaults with the game's own entries over them, {"table" (contrast), "layout"}; or
    {"problem": "ui_classes"} for a declaration that is not a dictionary of class name to a dictionary whose only keys are
    `contrast` and `layout`, each with a value of its column."""
    merged = dict(CONTRAST_CLASSES)
    laid = dict(LAYOUT_CLASSES)
    if type(declared) is not dict:
        return {"problem": "ui_classes"}
    for name in declared:
        entry = declared[name]
        if type(name) is not str or not check.matches(CLASS_NAME, name) or type(entry) is not dict:
            return {"problem": "ui_classes"}
        for key in entry:
            if key not in ("contrast", "layout") or type(entry[key]) is not str:
                return {"problem": "ui_classes"}
            if entry[key] not in (TABLE_VALUES if key == "contrast" else LAYOUT_TABLE_VALUES):
                return {"problem": "ui_classes"}
        if "contrast" in entry:
            merged[name] = entry["contrast"]
        if "layout" in entry:
            laid[name] = entry["layout"]
    return {"table": merged, "layout": laid}


def lookup(classes_table, classes):
    """What the table says of a class chain: a kind, `structure` or `unmarked`."""
    for name in classes:
        if name in classes_table:
            return classes_table[name]
    return "unmarked"


def bad_mark(record, keys):
    """The first of `keys` whose mark is wrong (a wrong type, a kind of the other list, a colour that is not one, a `bg` with
    alpha, a weight outside 1 to 1000, `interactive` true on a decor), "" when all are right."""
    marks = record["marks"]
    for key in keys:
        if key in marks and not _mark_ok(key, marks[key], marks):
            return key
    return ""


def _mark_ok(key, value, marks):
    if type(value) is not MARKS[key]:
        return False
    if key == "id":
        return value != ""  # a mark id is a non-empty string; the grammar and the length are checked when the id is used
    if key == "contrast":
        return value in CONTRAST_KINDS
    if key == "layout":
        return value in LAYOUT_KINDS
    if key == "fg":
        return colours.parse(value) != []
    if key == "bg":
        colour = colours.parse(value)
        return colour != [] and colour[3] == 255
    if key == "weight":
        return value >= 1 and value <= 1000
    if key == "interactive" and value:
        return marks.get("layout", "") != "decor" and marks.get("decor", False) is not True
    return True


def element_id(record):
    """The id of an exported element: the mark `id`, else the node's own (the widget id of the screen, else its `ident`: the compact id
    the walk derived from the path without the structure-only segments, EX-54; a record without one, the path). {"id"} or {"problem"};
    an id that does not fit the grammar of the formats is refused, never shortened or rewritten."""
    identity = record["marks"].get("id", record.get("ident", record["path"]))
    if len(identity) > ID_MAX:
        return {"problem": {"code": "exporter.id_too_long", "path": record["path"], "length": len(identity), "limit": ID_MAX}}
    if not check.matches(ID, identity):
        return {"problem": {"code": "exporter.id_invalid", "path": record["path"]}}
    return {"id": identity}


def claim(seen, identity, record):
    """Two elements of one screen and one file with the same id are refused, never merged or numbered (EX-54): `seen` maps the ids
    taken so far to the path of the node that took them. {"problem"} for the second, else {}."""
    if identity in seen:
        return {"problem": {"code": "exporter.id_collision", "id": identity, "path": record["path"], "other": seen[identity]}}
    seen[identity] = record["path"]
    return {}


def contrast(record, classes_table):
    """UI contrast: {"state": "export", "kind", "assumed"} or {"state": "structure"} or {"state": "unmarked"}."""
    marks = record["marks"]
    if "contrast" in marks:
        return {"state": "export", "kind": marks["contrast"], "assumed": False}
    if marks.get("decor", False):
        return {"state": "export", "kind": "exempt", "assumed": False}
    found = lookup(classes_table, record["classes"])
    if found == "structure":
        return {"state": "structure"}
    if found == "component" or found == "exempt":
        return {"state": "export", "kind": found, "assumed": True}  # the game's own table says so; no text record is needed
    if found != "text" or "text" not in record:
        return {"state": "unmarked"}
    # A disabled control is `exempt` (docs/ui-contrast.md 8.7 step 1): not judged, and said as assumed.
    return {"state": "export", "kind": "exempt" if record["disabled"] else "text", "assumed": True}


def layout(record, classes_table):
    """Layout stress: {"state": "export", "kind", "interactive", "assumed"}, `structure` or `unmarked`. A container that clips is
    exported even when the table calls it structure, so a clip is never lost."""
    marks = record["marks"]
    found = lookup(classes_table, record["classes"])
    assumed = False
    if marks.get("decor", False):
        kind = "decor"
    elif "layout" in marks:
        kind = marks["layout"]
    elif record.get("background", False):
        return {"state": "structure"}  # what a Window draws behind its content (a Frame, an Image) is a layer, not an element
    elif found not in ("structure", "unmarked"):
        kind = found
        assumed = True
    elif found == "structure" and record["clips"]:
        kind = "container"
        assumed = True
    elif found == "structure":
        return {"state": "structure"}
    else:
        return {"state": "unmarked"}
    interactive = False
    if "interactive" in marks:
        interactive = marks["interactive"]
    elif kind != "decor":
        if found != kind and not (found == "structure" and kind == "container"):
            return {"state": "unmarked"}
        interactive = kind == "button" and not record["disabled"]
        assumed = True
    return {"state": "export", "kind": kind, "interactive": interactive, "assumed": assumed}
