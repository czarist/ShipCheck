extends Reference
## One layout of the layout stress export (docs/exporters.md 3.3, docs/layout-stress.md 2.5, 2.6): the elements
## of a scene laid out at one resolution, from the node records in tree order (a parent always comes before
## its children, as the format needs). The boxes are the engine's, in viewport pixels, already rounded
## outward by the seam; `parent` is the nearest exported ancestor; `clip` is the node's own box when it clips
## its children; `textOverflow` is the engine's own report (see `overflows`), written true or false for a text
## the engine reported on and left out for one it did not.
##
## A record is the one of ui/contrast.gd, with `z` (the draw order the engine gives), `clips`, and for a label
## "overflow" {"lines", "visible" (lines the engine shows), "trims" (clip on), "wraps", "text_w" (the engine's
## own measure of the widest line), "box_w"}.

const Classify = preload("res://addons/shipcheck/core/ui/classify.gd")

const MARK_KEYS = ["layout", "interactive", "scrolls", "id", "skip", "decor"]
const COORD = 1000000
const MAX_PROBLEMS = 20


## {"elements", "problems", "counts", "interactive"}.
static func screen(nodes: Array, ledger) -> Dictionary:
	var found := {"elements": [], "problems": [], "interactive": 0,
			"counts": {"hidden": 0, "skipped": 0, "structure": 0, "omitted": 0, "assumed": 0}}
	var dead := []
	dead.resize(nodes.size())
	dead.fill(0)
	var exported := {}
	for i in nodes.size():
		var node: Dictionary = nodes[i]
		var bad := Classify.bad_mark(node, MARK_KEYS)
		if bad != "":
			found["problems"].append({"code": "exporter.mark_invalid", "path": node["path"], "key": bad})
			continue
		var counts: Dictionary = found["counts"]
		var parent: int = node["parent"]
		if node["marks"].get("skip", false) or (parent >= 0 and dead[parent] == 1):
			dead[i] = 1
			counts["skipped"] += 1
			continue
		if not node["visible"] or node["tint"][3] == 0 or node["self_tint"][3] == 0 or node["box"][2] < 1 or node["box"][3] < 1:
			dead[i] = 2
			counts["hidden"] += 1
			continue
		var verdict := Classify.layout(node)
		if verdict["state"] == "structure":
			counts["structure"] += 1
		elif verdict["state"] == "unmarked":
			ledger.add("exporter.element_unmarked", node["classes"][0], {"element": node["path"], "class": node["classes"][0]})
			counts["omitted"] += 1
		else:
			_export(nodes, i, verdict, exported, ledger, found)
		if found["problems"].size() >= MAX_PROBLEMS:
			break
	return found


## The engine's report that a text did not fit its box: it cut lines (Godot's `get_line_count` above
## `get_visible_line_count`), or it clips a single line that its own font measures wider than the box. Godot 3
## has no flag for the second case, so the measure is the engine's (`Font.get_string_size`), never ours.
static func overflows(overflow: Dictionary) -> bool:
	if overflow["lines"] > overflow["visible"]:
		return true
	return overflow["trims"] and not overflow["wraps"] and overflow["text_w"] > overflow["box_w"]


## The records whose box changed between two walks of the same scene, one frame apart (a layout that was not
## finished when it was read): their paths, and the paths of the nodes that exist in only one walk.
static func unstable(first: Array, second: Array) -> Array:
	var changed := []
	var count: int = first.size() if first.size() > second.size() else second.size()
	for i in count:
		if i >= first.size():
			changed.append(second[i]["path"])
		elif i >= second.size() or first[i]["path"] != second[i]["path"] or first[i]["box"] != second[i]["box"] or first[i]["z"] != second[i]["z"]:
			changed.append(first[i]["path"])
	return changed


static func _export(nodes: Array, i: int, verdict: Dictionary, exported: Dictionary, ledger, found: Dictionary) -> void:
	var node: Dictionary = nodes[i]
	var named := Classify.element_id(node)
	if named.has("problem"):
		found["problems"].append(named["problem"])
		return
	var box: Array = node["box"]
	if not _in_range(box, node["z"]):
		ledger.add("exporter.element_unresolved", "box_range", {"element": node["path"], "reason": "box_range"})
		found["counts"]["omitted"] += 1
		return
	var element := {"id": named["id"], "kind": verdict["kind"], "interactive": verdict["interactive"],
			"x": box[0], "y": box[1], "w": box[2], "h": box[3]}
	if node["z"] != 0:
		element["z"] = node["z"]
	var parent := _parent(nodes, i, exported)
	if parent != "":
		element["parent"] = parent
	if node["clips"]:
		element["clip"] = {"x": box[0], "y": box[1], "w": box[2], "h": box[3]}
	var scrolls: bool = node["classes"].has("ScrollContainer")
	if node["marks"].has("scrolls"):
		scrolls = node["marks"]["scrolls"]
	if scrolls and not node["clips"]:
		if node["marks"].has("scrolls"):
			found["problems"].append({"code": "exporter.mark_invalid", "path": node["path"], "key": "scrolls"})
			return
		scrolls = false
	if scrolls:
		element["scrolls"] = true
	if verdict["kind"] == "text" and node.has("overflow"):
		element["textOverflow"] = overflows(node["overflow"])
	if verdict["assumed"]:
		ledger.add("exporter.element_assumed", node["classes"][0] + "|" + verdict["kind"], {"class": node["classes"][0], "kind": verdict["kind"]})
		found["counts"]["assumed"] += 1
	if verdict["interactive"]:
		found["interactive"] += 1
	exported[i] = named["id"]
	found["elements"].append(element)


static func _in_range(box: Array, z: int) -> bool:
	return abs(box[0]) <= COORD and abs(box[1]) <= COORD and box[2] <= COORD and box[3] <= COORD and abs(z) <= COORD


## The id of the nearest exported ancestor, "" when there is none.
static func _parent(nodes: Array, i: int, exported: Dictionary) -> String:
	var at: int = nodes[i]["parent"]
	while at >= 0 and not exported.has(at):
		at = nodes[at]["parent"]
	return exported[at] if at >= 0 else ""
