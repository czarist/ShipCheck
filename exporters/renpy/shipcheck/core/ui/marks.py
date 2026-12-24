"""Marks and the class table of the UI exports (docs/exporters.md 3.2, 14.6, EX-7, EX-49). `kind` is the developer's to state
(the formats have no default): a mark on the node wins, else a documented table from the engine class gives a value that the run
says it assumed (`exporter.element_assumed`), and a node that neither covers is left out and counted (`exporter.element_unmarked`),
never written as `exempt`.

The class table is data: the defaults below, which a game extends or overrides with its own table of class name to value
(settings `ui_classes`). A node record (the plain data the seam takes from a displayable) holds `path`, `classes` (the
displayable's class, then its ancestors, most specific first, as names), `marks` (the declared marks of the node), `disabled`,
`clips`, and, when it shows text, `text`.

Layout stress is not fed yet (docs/exporters.md 14.6: the resolution matrix is with the owner): the layout marks are validated
here so that the seam needs no change when its builder arrives, and the table has one column, `contrast`."""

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


def table(declared):
    """The class table of a run: the defaults with the game's own entries over them, {"table"}; or {"problem": "ui_classes"} for a
    declaration that is not a dictionary of class name to a dictionary whose only key is `contrast` with a value of the table."""
    merged = dict(CONTRAST_CLASSES)
    if type(declared) is not dict:
        return {"problem": "ui_classes"}
    for name in declared:
        entry = declared[name]
        if type(name) is not str or not check.matches(CLASS_NAME, name) or type(entry) is not dict:
            return {"problem": "ui_classes"}
        for key in entry:
            if key != "contrast" or type(entry[key]) is not str or entry[key] not in TABLE_VALUES:
                return {"problem": "ui_classes"}
        if "contrast" in entry:
            merged[name] = entry["contrast"]
    return {"table": merged}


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
    """The id of an exported element: the mark `id`, else the node's own (the widget id of the screen, else the path). {"id"} or
    {"problem"}; an id that does not fit the grammar of the formats is refused, never shortened or rewritten."""
    identity = record["marks"].get("id", record["path"])
    if len(identity) > ID_MAX:
        return {"problem": {"code": "exporter.id_too_long", "path": record["path"], "length": len(identity), "limit": ID_MAX}}
    if not check.matches(ID, identity):
        return {"problem": {"code": "exporter.id_invalid", "path": record["path"]}}
    return {"id": identity}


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
    if found != "text" or "text" not in record:
        return {"state": "unmarked"}
    # A disabled control is `exempt` (docs/ui-contrast.md 8.7 step 1): not judged, and said as assumed.
    return {"state": "export", "kind": "exempt" if record["disabled"] else "text", "assumed": True}
