"""One screen of the UI contrast export (docs/exporters.md 3.2, 14.6, docs/ui-contrast.md 2.5 to 2.7) from the node records of a
rendered screen, in tree order. Nothing is guessed: a colour is the one the engine resolved (the style colour of a Text, the flat
fill of the nearest backgrounds, both times the node's alpha) or the one the developer declared on the node; what cannot be
resolved is left out and counted. The twin of the Godot core's ui/contrast.gd.

A record is {"path", "classes", "parent" (index of the nearest ancestor that is a node, -1), "visible", "box" [x, y, w, h],
"clips", "tint" [r, g, b, a] (the product of the alpha of the node's renders and of its ancestors'), "marks", "disabled",
"layer" {"state", "rgba"} (what the node itself draws behind its content), and when it shows text "text" {"fg" [r, g, b, a] of
the style colour, "size" (pixels), "weight", "tagged" (the markup holds a tag that changes how it looks), "shaped" (a tag that can change its size or weight)}}."""

from . import backdrop as backdrop_module
from . import colours
from . import marks as marks_module

MARK_KEYS = ["contrast", "fg", "bg", "weight", "id", "skip", "decor"]
MAX_PROBLEMS = 20
DEFAULT_WEIGHT = 400


def screen(nodes, backdrop, ledger, classes_table):
    """{"elements", "problems", "counts"}. `backdrop` is the declared colour behind the root ([r, g, b] or []); `ledger` collects
    what was assumed, left out or unresolved."""
    elements = []
    seen = {}
    problems = []
    counts = {"hidden": 0, "skipped": 0, "structure": 0, "omitted": 0, "assumed": 0}
    dead = [0] * len(nodes)
    for i in range(len(nodes)):
        node = nodes[i]
        bad = marks_module.bad_mark(node, MARK_KEYS)
        if bad != "":
            problems.append({"code": "exporter.mark_invalid", "path": node["path"], "key": bad})
            if len(problems) >= MAX_PROBLEMS:
                break
            continue
        parent = node["parent"]
        if node["marks"].get("skip", False) or (parent >= 0 and dead[parent] == 1):
            dead[i] = 1
            counts["skipped"] += 1
            continue
        if not node["visible"] or node["tint"][3] == 0 or node["box"][2] < 1 or node["box"][3] < 1:
            dead[i] = 2
            counts["hidden"] += 1
            continue
        verdict = marks_module.contrast(node, classes_table)
        if verdict["state"] == "structure":
            counts["structure"] += 1
        elif verdict["state"] == "unmarked":
            ledger.add("exporter.element_unmarked", node["classes"][0], {"element": node["path"], "class": node["classes"][0]})
            counts["omitted"] += 1
        else:
            _export(nodes, i, verdict, backdrop, ledger, {"elements": elements, "problems": problems, "counts": counts, "seen": seen})
        if len(problems) >= MAX_PROBLEMS:
            break
    return {"elements": elements, "problems": problems, "counts": counts}


def _export(nodes, i, verdict, backdrop, ledger, into):
    node = nodes[i]
    named = marks_module.element_id(node)
    if "problem" in named:
        into["problems"].append(named["problem"])
        return
    element = {"id": named["id"], "kind": verdict["kind"]}
    if verdict["kind"] != "exempt":
        made = _colours(nodes, i, verdict["kind"], backdrop)
        if not made["ok"]:
            ledger.add(made["code"], made["reason"], {"element": node["path"], "reason": made["reason"]})
            into["counts"]["omitted"] += 1
            return
        element.update(made["members"])
    if verdict["assumed"]:
        ledger.add("exporter.element_assumed", node["classes"][0] + "|" + verdict["kind"], {"class": node["classes"][0], "kind": verdict["kind"]})
        into["counts"]["assumed"] += 1
    taken = marks_module.claim(into["seen"], named["id"], node)
    if "problem" in taken:
        into["problems"].append(taken["problem"])
        return
    into["elements"].append(element)


def _colours(nodes, i, kind, backdrop):
    """`fg` and `bg` and, for text, `sizePx` and `weight` of a `text` or `component` element, or the code and reason that left
    it out. A text whose markup changes how it looks (a colour, size, font, bold or alpha tag, 14.6) has no single colour: it
    is left out as `tagged_text` unless the developer declares `fg` and the markup holds colour tags only; a tag that can change the
    size or weight (`shaped`) leaves it out whatever `fg` says."""
    node = nodes[i]
    marks = node["marks"]
    if kind == "text" and node.get("text", {}).get("shaped", False):
        return _unresolved("exporter.element_unresolved", "tagged_text")  # a size or weight tag: no declared colour can stand for it
    if kind == "text" and "fg" not in marks and node.get("text", {}).get("tagged", False):
        return _unresolved("exporter.element_unresolved", "tagged_text")
    fg = _foreground(node, kind)
    if fg == []:
        return _unresolved("exporter.element_unresolved", "foreground")
    members = {}
    if kind == "text":
        size = node["text"]["size"] if "text" in node else 0
        if size < 1 or size > 1000:
            return _unresolved("exporter.element_unresolved", "size")
        members["sizePx"] = size
        weight = marks["weight"] if "weight" in marks else node["text"]["weight"] if "text" in node else DEFAULT_WEIGHT
        if weight != DEFAULT_WEIGHT:
            members["weight"] = weight
    if "bg" in marks:
        behind = colours.parse(marks["bg"])[0:3]
    else:
        found = backdrop_module.resolve(_layers(nodes, i if kind == "text" else node["parent"]), backdrop)
        if not found["ok"]:
            return _unresolved("exporter.background_unknown", found["reason"])
        behind = found["rgb"]
    members["fg"] = colours.to_hex(fg)
    members["bg"] = colours.to_hex(behind + [255])
    return {"ok": True, "members": members}


def _unresolved(code, reason):
    return {"ok": False, "code": code, "reason": reason}


def _foreground(node, kind):
    """The colour the element is drawn in: the declared one, else the node's style colour (a text) or its own flat fill (a
    component), times the node's alpha. [] when the engine gives none; a colour that the player cannot see (alpha 0) is [] too."""
    marks = node["marks"]
    colour = []
    if "fg" in marks:
        colour = colours.parse(marks["fg"])
    elif kind == "text" and "text" in node:
        colour = colours.tint(node["text"]["fg"], node["tint"])
    elif kind == "component" and node["layer"]["state"] == "flat":
        colour = colours.tint(node["layer"]["rgba"], node["tint"])
    if colour == [] or colour[3] == 0:
        return []
    return colour


def _layers(nodes, start):
    """The backgrounds from `start` outward through the ancestors, nearest first, each with its tint."""
    layers = []
    at = start
    while at >= 0:
        layer = nodes[at]["layer"]
        layers.append({"state": layer["state"], "rgba": colours.tint(layer["rgba"], nodes[at]["tint"])})
        at = nodes[at]["parent"]
    return layers
