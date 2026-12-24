"""The screen walk (docs/exporters.md 14.6): the tree of a `Render` of a screen into the plain node records of the core's contrast
builder (core/ui/contrast_screen.py). It imports no engine module: the objects come in as arguments, so a test hands it fake
renders and the real seam hands it the engine's own. What it reads, each measured in the real engine (Ren'Py 8.6.2, E29):

* `render.children` is a list of `(child, xo, yo, focus, main)`; a child may be a texture (a `GL2Model`), which is not a `Render`
  and is skipped; `render.render_of` lists the displayables the render drew (empty for a plain texture holder, which the walk
  passes through); `width`, `height` and the offsets are floats, so the box is the floor of the origin and the ceiling of the far
  edge; `xclipping` and `yclipping` say that a render clips; `alpha` is a float from 0 to 1.
* a displayable's classes are its MRO, most specific first (a `Button` is a `Window`, so the table lists `Button` before it).
* a `Text` has `text` (a list of strings, the markup kept as written: `{color=#f00}` is not split into runs), `style.color` (a
  `Color`, a tuple of four integers), `style.size` and `style.bold`.
* a `Window` has `style.background`: a `Solid` (with `color`) is a flat fill, `None` draws nothing, anything else (a Frame, an
  Image) is not resolvable and is never decoded.
* a `Viewport` render has no `xclipping` or `yclipping` (both false) although it crops its content, so a `Viewport` is taken
  as clipping by its class; the renders of everything below it are crop pieces whose size is what is left of the viewport from
  their offset, not the size of the displayable (a one-line text read 200 by 60 in a 200 by 60 viewport), so each node below a
  `Viewport` is marked `cropped` and a layout leaves it out.
* `screen.widgets` maps the screen-language `id` to a displayable; for a `textbutton` it is the inner `Text`.

No pixel is read, and no float reaches the core: the seam rounds here."""

import math
import re

MAX_NODES = 20000
# The only tags that leave the colour, size and weight of a text as its style says (italic, underline, strikethrough; level 4
# `tags` measures that the rendered height equals the plain text's). Every other `{...}` is a text tag (a colour, size, font or bold
# tag, a style tag `{=name}`, a hyperlink, ruby, `{sub}`, a shader or a custom tag): the text then has no single colour, and it is
# left out as `tagged_text`. An allow-list, so a tag the plugin does not know is never taken for plain text.
PLAIN_TAGS = re.compile(r"\{/?(?:i|u|s)\}")
# The tags that change a colour and nothing else of the text (`{color}`, `{alpha}`) besides the three above. A declared `fg` can stand for a
# colour tag, never for a tag that can change the size or the weight (`{size}`, `{b}`, `{font}`, `{plain}`, `{=style}`, a custom tag ...):
# the format wants one size and one weight for an element (docs/ui-contrast.md), so such a text stays left out whatever `fg` says.
COLOUR_TAGS = re.compile(r"\{/?(?:i|u|s)\}|\{/?(?:color|alpha)(?:=[^{}]*)?\}")
OPAQUE = [255, 255, 255, 255]
# The classes whose segment is left out of a derived id (EX-54, docs/exporters.md 14.6): the layout boxes that carry no id of their
# own and only group their children (`vbox` and `hbox` are a `MultiBox`, `frame` and `window` a `Window`; `side`, `viewport`, `fixed`
# and `grid` have their own class). The first class of the displayable's chain decides, so a `Button` (a `Window`) keeps its segment, and
# so does a `Text`. A box that is itself exported still has its own segment in its own id; only its descendants' ids skip it.
STRUCTURE_SEGMENTS = ("MultiBox", "Window", "Side", "Viewport", "Fixed", "Grid")


def tagged(strings):
    """Whether the markup of a text holds any text tag outside `PLAIN_TAGS`, or a piece that is not text (an inline displayable). A
    doubled brace `{{` is a literal brace and is not a tag."""
    for piece in strings:
        if type(piece) is not str:
            return True
        if "{" in PLAIN_TAGS.sub("", piece.replace("{{", "")):
            return True
    return False


def _is_background(parent, displayable):
    """Whether `displayable` is the background a `Window` draws behind its content (its style's `background`): measured in the real
    engine, a `Frame` background is a child render of the window at the window's own box, so it is a layer, not an element."""
    if "Window" not in classes_of(parent):
        return False
    try:
        return parent.style.background is displayable
    except Exception:  # noqa: BLE001 - a window without a style is no window to this walk
        return False


def shaped(strings):
    """Whether the markup of a text holds any tag that can change its size or weight, or a piece that is not text: every tag but `{i}`, `{u}`,
    `{s}`, `{color}` and `{alpha}`."""
    for piece in strings:
        if type(piece) is not str:
            return True
        if "{" in COLOUR_TAGS.sub("", piece.replace("{{", "")):
            return True
    return False


def box(x, y, width, height):
    """[x, y, w, h] in whole pixels: the floor of the origin, the ceiling of the far edge."""
    left = math.floor(float(x))
    top = math.floor(float(y))
    right = math.ceil(float(x) + float(width))
    bottom = math.ceil(float(y) + float(height))
    return [left, top, right - left, bottom - top]


def alpha255(value):
    """An alpha from 0.0 to 1.0 as an integer from 0 to 255, a half rounding up."""
    return max(0, min(255, int(math.floor(float(value) * 255.0 + 0.5))))


def classes_of(displayable):
    return [kind.__name__ for kind in type(displayable).__mro__ if kind is not object]


def _layer(displayable, classes):
    """What the displayable itself draws behind its content: a `Solid` is a flat fill; a `Window` (a `Frame`, a `Button`) draws its
    style's background, flat only when that is a `Solid`."""
    none = {"state": "none", "rgba": [0, 0, 0, 0]}
    if "Solid" in classes:
        return _flat(getattr(displayable, "color", None))
    if "Window" in classes:
        background = displayable.style.background
        if background is None:
            return none
        if "Solid" in classes_of(background):
            return _flat(getattr(background, "color", None))
        return {"state": "unknown", "rgba": [0, 0, 0, 0]}
    return none


def _flat(colour):
    if colour is None:
        return {"state": "unknown", "rgba": [0, 0, 0, 0]}
    rgba = [int(channel) for channel in tuple(colour)]
    if len(rgba) != 4:
        return {"state": "unknown", "rgba": [0, 0, 0, 0]}
    return {"state": "flat", "rgba": rgba}


def _text(displayable):
    """The style colour, size and weight of a `Text`, and whether its markup changes them; None when the engine does not give
    them (the node is then left out and counted)."""
    try:
        style = displayable.style
        colour = [int(channel) for channel in tuple(style.color)]
        size = int(style.size)
        bold = bool(style.bold)
        pieces = list(displayable.text)
    except Exception:  # noqa: BLE001 - a text the engine cannot describe is left out, never a crash of the game
        return None
    if len(colour) != 4:
        return None
    return {"fg": colour, "size": size, "weight": 700 if bold else 400, "tagged": tagged(pieces), "shaped": shaped(pieces)}


def walk(root, render_type, widgets, screen_id, declared):
    """The node records of the render `root` of the screen `screen_id`, in tree order, with the marks of `declared` (a dictionary
    of `<screen id>/<widget id or path>` to marks) put on them. Returns {"nodes", "used" (the keys of `declared` that matched),
    "problems"}. A node's path is the classes and positions down from the first node (`Window.0/MultiBox.0/Text.1`); the first
    node, the screen's own displayable, has none. The path is what `declared` is keyed by and what a message names. A node's `ident`
    is the id it gets when nothing gives it one (EX-54): the nearest id above it (a widget id or a mark `id`, an anchor), then the
    segments of its ancestors that are not structure-only (`STRUCTURE_SEGMENTS`), then its own segment, whose position counts the
    nodes under the same kept ancestor in tree order, whatever boxes lie between (so two texts in two boxes never share one)."""
    names = {}
    for name in widgets:
        names[id(widgets[name])] = name
    nodes = []
    used = []
    problems = []
    # Each entry: the render, its offsets, the index and path of the nearest node above, that node's count of children so far, the
    # alpha (0 to 255) in force above.
    shown_by = []
    # `frame` is what a node's children inherit: [the anchor id above, the kept segments below it, the count of the kept ancestor's nodes].
    stack = [(root, 0, 0, -1, "", [0], 255, False, ["", (), [0]])]
    while stack:
        render, xo, yo, parent, parent_path, counter, tint, cropped, frame = stack.pop()
        shown = list(render.render_of)
        if shown:
            if len(nodes) >= MAX_NODES:
                problems.append({"code": "exporter.limit_elements", "screen": screen_id, "count": len(nodes) + 1, "limit": MAX_NODES})
                break
            displayable = shown[0]
            classes = classes_of(displayable)
            path = ""
            if parent >= 0:
                path = (parent_path + "/" if parent_path != "" else "") + classes[0] + "." + str(counter[0])
            counter[0] += 1
            node = _node(render, xo, yo, displayable, classes, path, tint, parent, names, screen_id, declared, used)
            node["cropped"] = cropped
            frame = _ident(node, classes, frame, parent)
            # a `Frame` background draws its pieces (a `DynamicImage` of an `Image` for each of the nine) as children: they are part of the layer too (E32, R9)
            node["background"] = parent >= 0 and (nodes[parent]["background"] or _is_background(shown_by[parent], displayable))
            nodes.append(node)
            shown_by.append(displayable)
            parent, parent_path, counter, tint = len(nodes) - 1, path, [0], node["tint"][3]
            cropped = cropped or "Viewport" in classes
        children = [c for c in render.children if isinstance(c[0], render_type)]
        for child in reversed(children):
            stack.append((child[0], xo + child[1], yo + child[2], parent, parent_path, counter, tint, cropped, frame))
    return {"nodes": nodes, "used": used, "problems": problems}


def _ident(node, classes, above, parent):
    """Sets `node["ident"]` and returns the frame its children inherit (see `walk`). The screen's own first node has no ident and passes
    its frame on; a node with an id of its own (a widget id or a mark `id`) is the new anchor, with its own count."""
    if parent < 0:
        node["ident"] = ""
        return above
    anchor, kept, count = above
    segment = classes[0] + "." + str(count[0])
    count[0] += 1
    own = node["marks"].get("id", "")
    if type(own) is str and own != "":  # a mark that is not a string is left to the validation (exporter.mark_invalid), never an anchor
        node["ident"] = own
        return [own, (), [0]]
    node["ident"] = "/".join(([anchor] if anchor != "" else []) + list(kept) + [segment])
    if classes[0] in STRUCTURE_SEGMENTS:
        return [anchor, kept, count]
    return [anchor, kept + (segment,), [0]]


def _node(render, xo, yo, displayable, classes, path, tint, parent, names, screen_id, declared, used):
    alpha = alpha255(getattr(render, "alpha", 1.0))
    total = (tint * alpha + 127) // 255
    node = {"path": path, "classes": classes, "parent": parent, "visible": True,
            "box": box(xo, yo, render.width, render.height),
            "clips": bool(getattr(render, "xclipping", False) or getattr(render, "yclipping", False) or "Viewport" in classes),
            "tint": [255, 255, 255, total], "marks": {}, "disabled": False, "layer": _layer(displayable, classes)}
    if "Text" in classes:
        text = _text(displayable)
        if text is not None:
            node["text"] = text
    widget = names.get(id(displayable))
    for key in ([screen_id + "/" + path] if path != "" else []) + ([screen_id + "/" + widget] if widget else []):
        if key in declared:
            node["marks"].update(declared[key])
            if key not in used:
                used.append(key)
    if widget and "id" not in node["marks"]:
        node["marks"]["id"] = widget
    return node
