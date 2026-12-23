extends Reference
## One screen of the UI contrast export (docs/exporters.md 3.2, docs/ui-contrast.md 2.5 to 2.7) from the node
## records of a laid-out scene, in tree order. Nothing is guessed: a colour is the one the engine resolved (the
## theme colour of the node's state, the flat fill of the nearest backgrounds, both times the node's tint) or
## the one the developer declared on the node; what cannot be resolved is left out and counted.
##
## A record is {"path", "classes", "parent" (index of the nearest Control ancestor, -1), "visible", "box" [x, y,
## w, h], "clips", "tint" and "self_tint" [r, g, b, a] (the product of the `modulate` of the node and its
## ancestors, and the node's own `self_modulate`), "marks", "disabled", "layer" {"state", "rgba"} (what the node
## itself draws behind its content), and when it shows text "text" {"fg" [r, g, b, a] of its current state,
## "size" (pixels as the player sees them), "weight"}}.

const Background = preload("res://addons/shipcheck/core/ui/background.gd")
const Classify = preload("res://addons/shipcheck/core/ui/classify.gd")
const Colour = preload("res://addons/shipcheck/core/ui/colour.gd")

const MARK_KEYS = ["contrast", "fg", "bg", "weight", "id", "skip", "decor"]
const MAX_PROBLEMS = 20
const DEFAULT_WEIGHT = 400


## {"elements", "problems", "counts"}. `backdrop` is the declared colour behind the root ([r, g, b] or []);
## `ledger` collects what was assumed, left out or unresolved.
static func screen(nodes: Array, backdrop: Array, ledger) -> Dictionary:
	var elements := []
	var problems := []
	var counts := {"hidden": 0, "skipped": 0, "structure": 0, "omitted": 0, "assumed": 0}
	var dead := []
	dead.resize(nodes.size())
	dead.fill(0)
	for i in nodes.size():
		var node: Dictionary = nodes[i]
		var bad := Classify.bad_mark(node, MARK_KEYS)
		if bad != "":
			problems.append({"code": "exporter.mark_invalid", "path": node["path"], "key": bad})
			continue
		var parent: int = node["parent"]
		if node["marks"].get("skip", false) or (parent >= 0 and dead[parent] == 1):
			dead[i] = 1
			counts["skipped"] += 1
			continue
		if not node["visible"] or _transparent(node) or node["box"][2] < 1 or node["box"][3] < 1:
			dead[i] = 2
			counts["hidden"] += 1
			continue
		var verdict := Classify.contrast(node)
		if verdict["state"] == "structure":
			counts["structure"] += 1
		elif verdict["state"] == "unmarked":
			ledger.add("exporter.element_unmarked", node["classes"][0], {"element": node["path"], "class": node["classes"][0]})
			counts["omitted"] += 1
		else:
			_export(nodes, i, verdict, backdrop, ledger, {"elements": elements, "problems": problems, "counts": counts})
		if problems.size() >= MAX_PROBLEMS:
			break
	return {"elements": elements, "problems": problems, "counts": counts}


## Nothing of the node is seen: its tint is fully transparent.
static func _transparent(node: Dictionary) -> bool:
	return node["tint"][3] == 0 or node["self_tint"][3] == 0


static func _export(nodes: Array, i: int, verdict: Dictionary, backdrop: Array, ledger, into: Dictionary) -> void:
	var node: Dictionary = nodes[i]
	var named := Classify.element_id(node)
	if named.has("problem"):
		into["problems"].append(named["problem"])
		return
	var element := {"id": named["id"], "kind": verdict["kind"]}
	if verdict["kind"] != "exempt":
		var made := _colours(nodes, i, verdict["kind"], backdrop)
		if not made["ok"]:
			ledger.add(made["code"], made["reason"], {"element": node["path"], "reason": made["reason"]})
			into["counts"]["omitted"] += 1
			return
		element.merge(made["members"])
	if verdict["assumed"]:
		ledger.add("exporter.element_assumed", node["classes"][0] + "|" + verdict["kind"], {"class": node["classes"][0], "kind": verdict["kind"]})
		into["counts"]["assumed"] += 1
	into["elements"].append(element)


## `fg`, `bg` and, for text, `sizePx` and `weight` of a `text` or `component` element, or the code and reason
## that left it out.
static func _colours(nodes: Array, i: int, kind: String, backdrop: Array) -> Dictionary:
	var node: Dictionary = nodes[i]
	var marks: Dictionary = node["marks"]
	var fg := _foreground(node, kind)
	if fg.empty():
		return _unresolved("exporter.element_unresolved", "foreground")
	var members := {}
	if kind == "text":
		var size := 0
		if node.has("text"):
			size = node["text"]["size"]
		if size < 1 or size > 1000:
			return _unresolved("exporter.element_unresolved", "size")
		members["sizePx"] = size
		var weight := DEFAULT_WEIGHT
		if marks.has("weight"):
			weight = marks["weight"]
		elif node.has("text"):
			weight = node["text"]["weight"]
		if weight != DEFAULT_WEIGHT:
			members["weight"] = weight
	var behind := []
	if marks.has("bg"):
		behind = Colour.rgb(Colour.parse(marks["bg"]))
	else:
		var found := Background.resolve(_layers(nodes, i if kind == "text" else node["parent"]), backdrop)
		if not found["ok"]:
			return _unresolved("exporter.background_unknown", found["reason"])
		behind = found["rgb"]
	members["fg"] = Colour.hex(fg)
	members["bg"] = Colour.hex(behind + [255])
	return {"ok": true, "members": members}


static func _unresolved(code: String, reason: String) -> Dictionary:
	return {"ok": false, "code": code, "reason": reason}


## The colour the element is drawn in: the declared one, else the node's text colour in its state (a text) or
## its own flat fill (a component), times the node's tint. [] when the engine gives none; a colour that the
## player cannot see (alpha 0) is [] too.
static func _foreground(node: Dictionary, kind: String) -> Array:
	var marks: Dictionary = node["marks"]
	var colour := []
	if marks.has("fg"):
		colour = Colour.parse(marks["fg"])
	elif kind == "text" and node.has("text"):
		colour = Colour.tint(node["text"]["fg"], _own(node))
	elif kind == "component" and node["layer"]["state"] == "flat":
		colour = Colour.tint(node["layer"]["rgba"], _own(node))
	if colour.empty() or colour[3] == 0:
		return []
	return colour


static func _own(node: Dictionary) -> Array:
	return Colour.tint(node["tint"], node["self_tint"])


## The backgrounds from `start` outward through the Control ancestors, nearest first, each with its tint.
static func _layers(nodes: Array, start: int) -> Array:
	var layers := []
	var at := start
	while at >= 0:
		var layer: Dictionary = nodes[at]["layer"]
		layers.append({"state": layer["state"], "rgba": Colour.tint(layer["rgba"], _own(nodes[at]))})
		at = nodes[at]["parent"]
	return layers
