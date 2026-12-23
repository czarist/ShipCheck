extends RefCounted
## Layout stress export, `docs/layout-stress.md` section 2: validator and canonical writer.
##
## Model: `export` {`name`, `engine`, `build`} (optional), `layouts` [{`screen`, `viewport` {`width`,
## `height`}, `safeArea` {`x`, `y`, `w`, `h`} (optional), `elements` [{`id`, `kind`, `interactive`, `x`,
## `y`, `w`, `h`, and the optional `z`, `parent`, `clip` {`x`, `y`, `w`, `h`}, `scrolls`, `textOverflow`}]}].
## An optional member that the model holds is written, `false` included (8.2 writes `"textOverflow": false`).

const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")

const FORMAT := "shipcheck.layout-stress"
const SUFFIX := ".layout-stress.json"
const ID := "^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}\\z"
const KINDS := ["button", "text", "image", "container", "decor"]
const MAX_LAYOUTS := 120
const MAX_ELEMENTS := 1000
const MAX_ELEMENTS_EXPORT := 10000
const MAX_INTERACTIVE := 256
const MAX_ANCESTORS := 16
const MAX_VIEWPORT := 32768
const MAX_EXPORTS := 4
const COORD := 1000000
const TOP := ["format", "formatVersion", "x-exporter", "export", "layouts"]
const LAYOUT := ["screen", "viewport", "safeArea", "elements"]
const ELEMENT := ["id", "kind", "interactive", "x", "y", "w", "h", "z", "parent", "clip", "scrolls", "textOverflow"]
const RECT := ["x", "y", "w", "h"]


static func validate(model) -> Array[Dictionary]:
	var report := Problems.new()
	if typeof(model) != TYPE_DICTIONARY:
		report.add("wrong_type", "")
		return report.items
	Check.header(report, model, FORMAT)
	Check.object(report, model, "", TOP, ["layouts"])
	if not Check.present(model, ["layouts"]):
		return report.items
	if model.has("export"):
		Check.labels(report, model["export"], "/export", ["name", "engine", "build"])
	var layouts = model.get("layouts")
	if not Check.array(report, layouts, "/layouts", 1, MAX_LAYOUTS):
		return report.items
	var keys := {}
	var total := 0
	for l in layouts.size():
		var at := "/layouts/" + str(l)
		var layout = layouts[l]
		if not Check.object(report, layout, at, LAYOUT, ["screen", "viewport", "elements"]):
			continue
		var size := _viewport(report, layout["viewport"], at + "/viewport")
		if Check.token(report, layout["screen"], at + "/screen", ID) and size.size() == 2:
			Check.unique(report, keys, "%s %dx%d" % [layout["screen"], size[0], size[1]], at + "/screen")
		if layout.has("safeArea") and size.size() == 2:
			_safe_area(report, layout["safeArea"], at + "/safeArea", size)
		if typeof(layout["elements"]) != TYPE_ARRAY:
			report.add("wrong_type", at + "/elements")
			continue
		total += layout["elements"].size()
		if layout["elements"].size() > MAX_ELEMENTS or total > MAX_ELEMENTS_EXPORT:
			report.add("too_many_items", at + "/elements")
			return report.items
		_elements(report, layout["elements"], at + "/elements")
	return report.items


## Returns [width, height] when both are valid, else [].
static func _viewport(report: Problems, viewport, pointer: String) -> Array:
	if not Check.object(report, viewport, pointer, ["width", "height"], ["width", "height"]):
		return []
	var w_ok := Check.integer(report, viewport["width"], pointer + "/width", 1, MAX_VIEWPORT)
	var h_ok := Check.integer(report, viewport["height"], pointer + "/height", 1, MAX_VIEWPORT)
	return [viewport["width"], viewport["height"]] if w_ok and h_ok else []


## Inside the viewport: x, y >= 0; w, h >= 1; x + w <= W; y + h <= H (the pointer names the member).
static func _safe_area(report: Problems, area, pointer: String, size: Array) -> void:
	if not Check.object(report, area, pointer, RECT, RECT):
		return
	var x_ok := Check.integer(report, area["x"], pointer + "/x", 0, Check.MAX_SAFE)
	var y_ok := Check.integer(report, area["y"], pointer + "/y", 0, Check.MAX_SAFE)
	var w_ok := Check.integer(report, area["w"], pointer + "/w", 1, Check.MAX_SAFE)
	var h_ok := Check.integer(report, area["h"], pointer + "/h", 1, Check.MAX_SAFE)
	if x_ok and w_ok and area["x"] + area["w"] > size[0]:
		report.add("invalid_value", pointer + "/w")
	if y_ok and h_ok and area["y"] + area["h"] > size[1]:
		report.add("invalid_value", pointer + "/h")


static func _elements(report: Problems, elements: Array, pointer: String) -> void:
	var ids := {}  # id -> the number of ancestors of that element
	var interactive := 0
	for e in elements.size():
		if report.full:
			return
		var at := pointer + "/" + str(e)
		var element = elements[e]
		if not Check.object(report, element, at, ELEMENT, ["id", "kind", "interactive", "x", "y", "w", "h"]):
			continue
		var kind := ""
		if Check.choice(report, element["kind"], at + "/kind", KINDS):
			kind = element["kind"]
		if Check.boolean(report, element["interactive"], at + "/interactive") and element["interactive"]:
			interactive += 1
			if kind == "decor":
				report.add("invalid_value", at + "/interactive")
			if interactive == MAX_INTERACTIVE + 1:
				report.add("too_many_items", pointer)
		_box(report, element, at)
		_flags(report, element, at, kind)
		var depth := _parent(report, element, at, ids)
		if Check.token(report, element["id"], at + "/id", ID):
			if ids.has(element["id"]):
				report.add("duplicate_name", at + "/id")
			else:
				ids[element["id"]] = depth


static func _box(report: Problems, element: Dictionary, at: String) -> void:
	Check.integer(report, element["x"], at + "/x", -COORD, COORD)
	Check.integer(report, element["y"], at + "/y", -COORD, COORD)
	Check.integer(report, element["w"], at + "/w", 1, COORD)
	Check.integer(report, element["h"], at + "/h", 1, COORD)
	if element.has("z"):
		Check.integer(report, element["z"], at + "/z", -COORD, COORD)
	if element.has("clip") and Check.object(report, element["clip"], at + "/clip", RECT, RECT):
		Check.integer(report, element["clip"]["x"], at + "/clip/x", -COORD, COORD)
		Check.integer(report, element["clip"]["y"], at + "/clip/y", -COORD, COORD)
		Check.integer(report, element["clip"]["w"], at + "/clip/w", 0, COORD)
		Check.integer(report, element["clip"]["h"], at + "/clip/h", 0, COORD)


## `scrolls` true needs a `clip`; `textOverflow` true only on a `text`.
static func _flags(report: Problems, element: Dictionary, at: String, kind: String) -> void:
	if element.has("scrolls") and Check.boolean(report, element["scrolls"], at + "/scrolls"):
		if element["scrolls"] and not element.has("clip"):
			report.add("invalid_value", at + "/scrolls")
	if element.has("textOverflow") and Check.boolean(report, element["textOverflow"], at + "/textOverflow"):
		if element["textOverflow"] and kind != "" and kind != "text":
			report.add("invalid_value", at + "/textOverflow")


## `parent`: an earlier element of the same layout, at most 16 ancestors. Returns this element's ancestors.
static func _parent(report: Problems, element: Dictionary, at: String, ids: Dictionary) -> int:
	if not element.has("parent"):
		return 0
	if typeof(element["parent"]) != TYPE_STRING:
		report.add("wrong_type", at + "/parent")
		return 0
	if not ids.has(element["parent"]):
		report.add("invalid_reference", at + "/parent")
		return 0
	var depth: int = ids[element["parent"]] + 1
	if depth > MAX_ANCESTORS:
		report.add("too_deep", at + "/parent")
	return depth


## The canonical text of a valid model: the layout of docs/layout-stress.md 8.2.
static func write(model: Dictionary) -> PackedByteArray:
	var out := PackedStringArray(["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"])
	if model.has(Check.EXPORTER_MEMBER):
		out.append("\"x-exporter\": " + Text.quote(model[Check.EXPORTER_MEMBER]) + ",\n")
	if model.has("export") and not model["export"].is_empty():
		out.append("\"export\": " + Text.compact(model["export"], ["name", "engine", "build"]) + ",\n")
	var layouts := PackedStringArray()
	for layout in model["layouts"]:
		var raw := {"viewport": Text.compact(layout["viewport"], ["width", "height"]), "elements": "["}
		if layout.has("safeArea"):
			raw["safeArea"] = Text.compact(layout["safeArea"], RECT)
		var lines := PackedStringArray()
		for element in layout["elements"]:
			var clip := {"clip": Text.compact(element["clip"], RECT)} if element.has("clip") else {}
			lines.append(Text.compact(element, ELEMENT, clip))
		var head := Text.compact(layout, LAYOUT, raw)  # ends with `"elements": [}`: the `}` is dropped
		layouts.append(head.left(head.length() - 1) + "\n" + Text.block(lines) + "]}")
	out.append("\"layouts\": [\n" + Text.block(layouts) + "]\n}\n")
	return Text.bytes("".join(out))
