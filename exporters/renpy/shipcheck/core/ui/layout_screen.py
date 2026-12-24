"""One layout of the layout stress export (docs/exporters.md 14.6, EX-53, docs/layout-stress.md 2.5, 2.6): the elements of a screen laid
out at the game's virtual size, from the node records of a walk (uiwalk.py) in tree order, a parent always before its children as
the format needs. The boxes are the engine's, in whole pixels, already rounded outward by the seam; `parent` is the nearest exported
ancestor; `clip` is the node's own box when it clips its children; `z` is left out because the document order is the engine's draw
order (a later sibling is drawn above, the format's own rule). No text-overflow member is written: Ren'Py wraps text and reports no
truncation, and the exporter never measures text itself (docs/exporters.md 14.2). The twin of the Godot core's ui/layout.gd.

A record is the one of contrast_screen.py; a node of a layout needs only `path`, `classes`, `parent`, `visible`, `box`, `clips`,
`tint`, `marks` and `disabled`."""

from . import marks as marks_module

MARK_KEYS = ["layout", "interactive", "scrolls", "id", "skip", "decor"]
COORD = 1000000
MAX_PROBLEMS = 20


def screen(nodes, ledger, classes_table):
    """{"elements", "problems", "counts", "interactive"}."""
    found = {"elements": [], "problems": [], "interactive": 0,
             "counts": {"hidden": 0, "skipped": 0, "structure": 0, "omitted": 0, "assumed": 0}}
    dead = [0] * len(nodes)
    exported = {}
    seen = {}
    for i in range(len(nodes)):
        node = nodes[i]
        bad = marks_module.bad_mark(node, MARK_KEYS)
        if bad != "":
            found["problems"].append({"code": "exporter.mark_invalid", "path": node["path"], "key": bad})
            if len(found["problems"]) >= MAX_PROBLEMS:
                break
            continue
        counts = found["counts"]
        parent = node["parent"]
        if node["marks"].get("skip", False) or (parent >= 0 and dead[parent] == 1):
            dead[i] = 1
            counts["skipped"] += 1
            continue
        if not node["visible"] or node["tint"][3] == 0 or node["box"][2] < 1 or node["box"][3] < 1:
            dead[i] = 2
            counts["hidden"] += 1
            continue
        verdict = marks_module.layout(node, classes_table)
        if node.get("cropped", False) and verdict["state"] == "export":
            # below a Viewport the engine hands crop pieces, whose size is what is left of the viewport, not the element's own
            ledger.add("exporter.element_unresolved", "scrolled", {"element": node["path"], "reason": "scrolled"})
            counts["omitted"] += 1
        elif verdict["state"] == "structure":
            counts["structure"] += 1
        elif verdict["state"] == "unmarked":
            ledger.add("exporter.element_unmarked", node["classes"][0], {"element": node["path"], "class": node["classes"][0]})
            counts["omitted"] += 1
        else:
            _export(nodes, i, verdict, exported, ledger, found, seen)
        if len(found["problems"]) >= MAX_PROBLEMS:
            break
    return found


def _export(nodes, i, verdict, exported, ledger, found, seen):
    node = nodes[i]
    named = marks_module.element_id(node)
    if "problem" in named:
        found["problems"].append(named["problem"])
        return
    box = node["box"]
    if not _in_range(box):
        ledger.add("exporter.element_unresolved", "box_range", {"element": node["path"], "reason": "box_range"})
        found["counts"]["omitted"] += 1
        return
    element = {"id": named["id"], "kind": verdict["kind"], "interactive": verdict["interactive"],
               "x": box[0], "y": box[1], "w": box[2], "h": box[3]}
    parent = _parent(nodes, i, exported)
    if parent != "":
        element["parent"] = parent
    if node["clips"]:
        element["clip"] = {"x": box[0], "y": box[1], "w": box[2], "h": box[3]}
    # `scrolls` is the mark, else true for a `Viewport` that clips; a `scrolls` mark on a node that does not clip is a wrong mark.
    marks = node["marks"]
    scrolls = marks["scrolls"] if "scrolls" in marks else "Viewport" in node["classes"]
    if scrolls and not node["clips"]:
        if "scrolls" in marks:
            found["problems"].append({"code": "exporter.mark_invalid", "path": node["path"], "key": "scrolls"})
            return
        scrolls = False
    if scrolls:
        element["scrolls"] = True
    if verdict["assumed"]:
        ledger.add("exporter.element_assumed", node["classes"][0] + "|" + verdict["kind"], {"class": node["classes"][0], "kind": verdict["kind"]})
        found["counts"]["assumed"] += 1
    if verdict["interactive"]:
        found["interactive"] += 1
    taken = marks_module.claim(seen, named["id"], node)
    if "problem" in taken:
        found["problems"].append(taken["problem"])
        return
    exported[i] = named["id"]
    found["elements"].append(element)


def _in_range(box):
    return abs(box[0]) <= COORD and abs(box[1]) <= COORD and box[2] <= COORD and box[3] <= COORD


def _parent(nodes, i, exported):
    """The id of the nearest exported ancestor, "" when there is none."""
    at = nodes[i]["parent"]
    while at >= 0 and at not in exported:
        at = nodes[at]["parent"]
    return exported[at] if at >= 0 else ""
