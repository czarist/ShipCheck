"""The colour behind an element (docs/ui-contrast.md 2.7, docs/exporters.md 3.2, 14.6). The format needs one opaque colour
immediately behind the element, and an engine knows it only when what lies behind is flat. The layers are the backgrounds of
the node and of its ancestors, nearest first; each is {"state": `none` (draws nothing), `flat` (one colour) or `unknown` (an
image, a Frame, a movie, anything that is not a flat fill), "rgba": [r, g, b, a] with the node's tint already applied}.
Translucent flat layers are flattened over the first opaque one (or over the declared backdrop) with the format's own
compositing; a layer that is not flat before an opaque one is reached makes the colour unknown. Never an average, never a
guess, and no pixel is read (EX-49). The twin of the Godot core's ui/background.gd."""

from . import colours


def resolve(layers, backdrop):
    """{"ok": True, "rgb": [r, g, b]} or {"ok": False, "reason": "unknown_layer" or "no_opaque_layer"}."""
    pending = []
    for layer in layers:
        if layer["state"] == "none":
            continue
        if layer["state"] == "unknown":
            return {"ok": False, "reason": "unknown_layer"}
        rgba = layer["rgba"]
        if rgba[3] == 0:
            continue
        if rgba[3] == 255:
            return {"ok": True, "rgb": _flatten(pending, rgba[0:3])}
        pending.append(rgba)
    if len(backdrop) == 3:
        return {"ok": True, "rgb": _flatten(pending, backdrop)}
    return {"ok": False, "reason": "no_opaque_layer"}


def _flatten(pending, base):
    """The translucent layers (nearest first) composited, farthest first, over the opaque `base`."""
    colour = base
    for i in range(len(pending) - 1, -1, -1):
        colour = colours.over(pending[i], colour)
    return colour
