"""The UI exporters over the node records (docs/exporters.md 3.2, 14.6): the config check, the build of the models of the UI contrast
and the layout stress exports (up to four files each, split by the format's caps), the `strict` rule, and the write through the
validator, writer and sink. Plain data in, plain data out: no engine state, so the seam's command and the tests all call it. The
layout is made at one size, the game's virtual size, which the seam gives (EX-53); another size is another run.

Config (every member optional unless said):
  screens   [{id, screen, args, kwargs, set, backdrop}]  the screens to export (required, at most 100): `id` in the format's id
            grammar, `screen` the screen's name, `args` and `kwargs` what it is shown with, `set` the store variables to set
            first (a screen that needs state gets it), `backdrop` the declared opaque colour behind it
  backdrop  "#rrggbb": the colour behind every screen that declares none
  safe_area {left, top, right, bottom}: insets in pixels of the layout's safe area (layout only; all 0 or none: no safe area)
  strict    bool: any omission refuses the whole export
  stem      file name stem (default `ui`); name, engine, build: labels; signature: the `x-exporter` label

Shots (what the seam read): {screen, nodes}, where `screen` is the id of a declared screen and a node is the record of
ui/contrast_screen.py; the same shots feed both builders.

Result: {"ok", "files" [{id, stem, model}], "problems", "notes", "summary"}; `write` adds "paths"."""

from .. import check
from .. import exporter
from .. import sink
from ..formats import layout_stress
from ..formats import ui_contrast
from . import colours
from . import contrast_screen
from . import layout_screen
from . import ledger as ledger_module
from . import marks as marks_module

CONTRAST = "ui_contrast"
LAYOUT = "layout_stress"
KEYS = ["screens", "backdrop", "safe_area", "strict", "stem", "name", "engine", "build", "signature"]
INSETS = ["left", "top", "right", "bottom"]
SCREEN_KEYS = ["id", "screen", "args", "kwargs", "set", "backdrop"]
NAME = r"^[A-Za-z0-9_-]{1,24}\Z"
SCREEN_NAME = r"^[A-Za-z_][A-Za-z0-9_]{0,63}\Z"
VARIABLE = r"^[A-Za-z_][A-Za-z0-9_]{0,63}\Z"
MAX_ARGS = 16
MAX_ITEMS = 16
# What `strict` refuses: the codes that name an omission.
STRICT = ["exporter.element_unmarked", "exporter.background_unknown", "exporter.element_unresolved"]
_PLAIN = (int, str, bool, type(None))


def check_config(config):
    """The first key of the config that is wrong, "" when right."""
    if type(config) is not dict:
        return "ui"
    for key in config.keys():
        if key not in KEYS:
            return _name(key)
    if not _screens(config.get("screens")):
        return "screens"
    if "backdrop" in config and not _opaque(config["backdrop"]):
        return "backdrop"
    if "safe_area" in config and not _insets(config["safe_area"]):
        return "safe_area"
    if "strict" in config and type(config["strict"]) is not bool:
        return "strict"
    if "stem" in config and (type(config["stem"]) is not str or not check.matches(NAME, config["stem"])):
        return "stem"
    for key in ["name", "engine", "build"]:
        if key in config and type(config[key]) is not str:
            return key
    if "signature" in config and (type(config["signature"]) is not str or not check.printable(config["signature"])):
        return "signature"
    return ""


def contrast(config, shots, classes_table=None):
    """The model of the UI contrast export from the shots of the declared screens."""
    bad = check_config(config)
    if bad != "":
        return _failed([{"code": "exporter.config_invalid", "key": bad}], ledger_module.Ledger())
    classes_table = marks_module.CONTRAST_CLASSES if classes_table is None else classes_table
    ledger = ledger_module.Ledger()
    found = {"problems": [], "counts": {"hidden": 0, "skipped": 0, "structure": 0, "omitted": 0, "assumed": 0}, "elements": 0}
    index = {}
    for shot in shots:
        index[shot["screen"]] = shot["nodes"]
    screens = []
    for declared in config["screens"]:
        nodes = index.get(declared["id"], [])
        behind = colours.parse(declared.get("backdrop", config.get("backdrop", "")))[0:3]
        built = contrast_screen.screen(nodes, behind, ledger, classes_table)
        found["problems"].extend(built["problems"])
        for key in found["counts"]:
            found["counts"][key] += built["counts"][key]
        if len(built["elements"]) > ui_contrast.MAX_ELEMENTS:
            found["problems"].append({"code": "exporter.limit_elements", "screen": declared["id"], "count": len(built["elements"]), "limit": ui_contrast.MAX_ELEMENTS})
        screens.append({"id": declared["id"], "elements": built["elements"]})
    files = _files(config, config.get("stem", "ui"), _labels(config), screens, CONTRAST)
    return _finish(found, files, ledger, config, len(screens), CONTRAST)


def layout(config, shots, size, classes_table=None):
    """The model of the layout stress export: one layout per declared screen, at `size` ([width, height], the game's virtual size)."""
    bad = check_config(config)
    if bad == "" and not _size(size):
        bad = "size"
    if bad == "" and "safe_area" in config and not _fits(config["safe_area"], size):
        bad = "safe_area"
    if bad != "":
        return _failed([{"code": "exporter.config_invalid", "key": bad}], ledger_module.Ledger())
    classes_table = marks_module.LAYOUT_CLASSES if classes_table is None else classes_table
    ledger = ledger_module.Ledger()
    found = {"problems": [], "counts": {"hidden": 0, "skipped": 0, "structure": 0, "omitted": 0, "assumed": 0}, "elements": 0}
    index = {}
    for shot in shots:
        index[shot["screen"]] = shot["nodes"]
    layouts = []
    for declared in config["screens"]:
        built = layout_screen.screen(index.get(declared["id"], []), ledger, classes_table)
        found["problems"].extend(built["problems"])
        for key in found["counts"]:
            found["counts"][key] += built["counts"][key]
        if len(built["elements"]) > layout_stress.MAX_ELEMENTS:
            found["problems"].append({"code": "exporter.limit_elements", "screen": declared["id"], "count": len(built["elements"]), "limit": layout_stress.MAX_ELEMENTS})
        if built["interactive"] > layout_stress.MAX_INTERACTIVE:
            found["problems"].append({"code": "exporter.limit_interactive", "screen": declared["id"], "count": built["interactive"], "limit": layout_stress.MAX_INTERACTIVE})
        made = {"screen": declared["id"], "viewport": {"width": size[0], "height": size[1]}, "elements": built["elements"]}
        area = _safe_area(size, config.get("safe_area", {}))
        if area:
            made["safeArea"] = area
        layouts.append(made)
    files = _files(config, config.get("stem", "ui"), _labels(config), layouts, LAYOUT)
    return _finish(found, files, ledger, config, len(layouts), LAYOUT)


def write(built, folder):
    """Writes every file of a built result into `folder` (absolute, existing). All are validated and encoded first, so a model
    that fails writes nothing; a file that exists is never overwritten (the next counter is taken). Every temporary file is written
    and checked before any is renamed, so a write that fails never leaves a final-named file. What remains is the window between
    the renames: if a later rename fails, the files already published are removed again, and a removal that fails is said as
    `exporter.cleanup_failed`; a crash inside that window can leave a published file without its pair."""
    result = {"ok": False, "paths": [], "problems": [], "notes": built["notes"], "summary": built["summary"]}
    if not built["ok"]:
        result["problems"] = built["problems"]
        return result
    for file in built["files"]:
        encoded = exporter.encode(file["id"], file["model"])
        if not encoded["ok"]:
            result["problems"] = encoded["problems"]
            return result
    staged = []
    for file in built["files"]:
        one = exporter.stage(file["id"], file["model"], folder, file["stem"])
        if not one["ok"]:
            result["problems"] = one["problems"]
            for done in staged:
                result["problems"] = result["problems"] + sink.discard(done)
            return result
        staged.append(one)
    for at in range(len(staged)):
        published = sink.publish(staged[at])
        if not published["ok"]:
            result["problems"] = published["problems"]
            for path in reversed(result["paths"]):
                result["problems"] = result["problems"] + sink.remove(path)
            for rest in staged[at + 1:]:
                result["problems"] = result["problems"] + sink.discard(rest)
            result["paths"] = []
            return result
        result["paths"].append(published["path"])
    result["ok"] = True
    return result


def _failed(problems, ledger):
    return {"ok": False, "files": [], "problems": problems, "notes": ledger.all(), "summary": {}}


def _name(key):
    try:
        return str(key)
    except ValueError:  # an integer too long to write
        return ""


def _labels(config):
    """The `export` labels of a file: cleaned, and left out when empty (never an empty string)."""
    labels = {}
    given = {"name": config.get("name", ""), "engine": config.get("engine", ""), "build": config.get("build", "")}
    for key in given:
        text = check.clean_label(given[key])
        if text != "":
            labels[key] = text
    return labels


def _files(config, stem, labels, screens, kind):
    """Splits `screens` (the screens or the layouts, in order) into files by the caps of the format `kind`."""
    contrast_kind = kind == CONTRAST
    max_units = ui_contrast.MAX_SCREENS if contrast_kind else layout_stress.MAX_LAYOUTS
    max_items = ui_contrast.MAX_ELEMENTS if contrast_kind else layout_stress.MAX_ELEMENTS_EXPORT
    groups = []
    current = []
    items = 0
    for unit in screens:
        size = len(unit["elements"])
        if current and (len(current) + 1 > max_units or items + size > max_items):
            groups.append(current)
            current = []
            items = 0
        current.append(unit)
        items += size
    if current:
        groups.append(current)
    files = []
    for group in groups:
        model = {}
        signature = config.get("signature", exporter.signature())
        if signature != "":
            model[check.EXPORTER_MEMBER] = signature
        if labels:
            model["export"] = labels
        model["screens" if contrast_kind else "layouts"] = group
        files.append({"id": kind, "stem": stem, "model": model})
    return files


def _finish(found, files, ledger, config, screens, kind):
    """The cap on the number of files, the validator, `strict`, and the result."""
    format_module = ui_contrast if kind == CONTRAST else layout_stress
    problems = found["problems"][0:20]
    if len(files) > format_module.MAX_EXPORTS:
        problems.append({"code": "exporter.limit_exports", "count": len(files), "limit": format_module.MAX_EXPORTS})
    if not problems:
        for file in files:
            problems.extend(format_module.validate(file["model"]))
    elements = 0
    for file in files:
        for unit in file["model"]["screens" if kind == CONTRAST else "layouts"]:
            elements += len(unit["elements"])
    summary = {"files": len(files), "screens": screens, "elements": elements, "counts": found["counts"]}
    if not problems and config.get("strict", False):
        refused = 0
        for note in ledger.all():
            if note["code"] in STRICT:
                refused += note["count"]
        if refused > 0:
            problems.append({"code": "exporter.strict_failed", "count": refused})
    if problems:
        return {"ok": False, "files": [], "problems": problems, "notes": ledger.all(), "summary": summary}
    return {"ok": True, "files": files, "problems": [], "notes": ledger.all(), "summary": summary}


def _screens(value):
    if type(value) is not list or not value or len(value) > ui_contrast.MAX_SCREENS:
        return False
    seen = {}
    for declared in value:
        if type(declared) is not dict:
            return False
        for key in declared:
            if key not in SCREEN_KEYS:
                return False
        identity = declared.get("id")
        if type(identity) is not str or not check.matches(ui_contrast.ID, identity) or identity in seen:
            return False
        seen[identity] = True
        if type(declared.get("screen")) is not str or not check.matches(SCREEN_NAME, declared["screen"]):
            return False
        if "backdrop" in declared and not _opaque(declared["backdrop"]):
            return False
        if not _shown_with(declared):
            return False
    return True


def _shown_with(declared):
    """`args` a short list and `kwargs` and `set` short dictionaries of plain values, and a name that is the engine's own
    (`_layer` and the like start with an underscore) is refused: a table is validated, never executed (14.7)."""
    if "args" in declared:
        if type(declared["args"]) is not list or len(declared["args"]) > MAX_ARGS or not all(type(a) in _PLAIN for a in declared["args"]):
            return False
    for key in ["kwargs", "set"]:
        if key not in declared:
            continue
        entries = declared[key]
        if type(entries) is not dict or len(entries) > MAX_ITEMS:
            return False
        for name in entries:
            if type(name) is not str or not check.matches(VARIABLE, name) or (key == "kwargs" and name.startswith("_")):
                return False
            if type(entries[name]) not in _PLAIN:
                return False
    return True


def _opaque(value):
    colour = colours.parse(value)
    return colour != [] and colour[3] == 255



def _size(value):
    """The game's size: two integers from 1 to the format's viewport limit."""
    if type(value) is not list or len(value) != 2:
        return False
    for dimension in value:
        if type(dimension) is not int or dimension < 1 or dimension > layout_stress.MAX_VIEWPORT:
            return False
    return True


def _insets(value):
    """Insets that name only the four sides, each a whole number of pixels from 0."""
    if type(value) is not dict:
        return False
    for key in value:
        if key not in INSETS or type(value[key]) is not int or value[key] < 0:
            return False
    return True


def _fits(insets, size):
    """A pixel remains in each direction inside the insets."""
    return size[0] - insets.get("left", 0) - insets.get("right", 0) >= 1 and size[1] - insets.get("top", 0) - insets.get("bottom", 0) >= 1


def _safe_area(size, insets):
    """The safe area of the layout from its insets; {} when every inset is 0."""
    if sum(insets.get(key, 0) for key in INSETS) == 0:
        return {}
    left = insets.get("left", 0)
    top = insets.get("top", 0)
    return {"x": left, "y": top, "w": size[0] - left - insets.get("right", 0), "h": size[1] - top - insets.get("bottom", 0)}
