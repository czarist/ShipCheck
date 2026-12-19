extends RefCounted
## The colour behind an element (docs/ui-contrast.md 2.7, docs/exporters.md 3.2). The format needs one opaque
## colour immediately behind the element, and an engine knows it only when what lies behind is flat. The
## layers are the backgrounds of the node and of its ancestors, nearest first; each is {"state": `none`
## (draws nothing), `flat` (one colour) or `unknown` (an image, a gradient, a script that draws),
## "rgba": [r, g, b, a] with the node's tint already applied}. Translucent flat layers are flattened over the
## first opaque one (or over the declared backdrop) with the format's own compositing; a layer that is not
## flat before an opaque one is reached makes the colour unknown. Never an average, never a guess.

const Colour = preload("res://addons/shipcheck/core/ui/colour.gd")


## {"ok": true, "rgb": [r, g, b]} or {"ok": false, "reason": "unknown_layer" or "no_opaque_layer"}.
static func resolve(layers: Array, backdrop: Array) -> Dictionary:
	var pending := []
	for layer in layers:
		if layer["state"] == "none":
			continue
		if layer["state"] == "unknown":
			return {"ok": false, "reason": "unknown_layer"}
		var rgba: Array = layer["rgba"]
		if rgba[3] == 0:
			continue
		if rgba[3] == 255:
			return {"ok": true, "rgb": _flatten(pending, rgba.slice(0, 3))}
		pending.append(rgba)
	if backdrop.size() == 3:
		return {"ok": true, "rgb": _flatten(pending, backdrop)}
	return {"ok": false, "reason": "no_opaque_layer"}


## The translucent layers (nearest first) composited, farthest first, over the opaque `base`.
static func _flatten(pending: Array, base: Array) -> Array:
	var colour := base
	for i in range(pending.size() - 1, -1, -1):
		colour = Colour.over(pending[i], colour)
	return colour
