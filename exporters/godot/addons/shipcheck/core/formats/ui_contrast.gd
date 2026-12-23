extends RefCounted
## UI contrast export, `docs/ui-contrast.md` section 2: validator and canonical writer.
##
## Model: `export` {`name`, `engine`, `build`} (optional), `screens` [{`id`, `elements` [{`id`, `kind`,
## `fg`, `bg`, `sizePx`, `weight`}]}]. Colours are `#rrggbb` or `#rrggbbaa`; the writer writes them in
## lower case (one spelling; the format reads both cases as the same colour, 2.7).

const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")

const FORMAT := "shipcheck.ui-contrast"
const SUFFIX := ".ui-contrast.json"
const ID := "^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}\\z"
const COLOUR := "^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?\\z"
const KINDS := ["text", "component", "exempt"]
const MAX_SCREENS := 100
const MAX_ELEMENTS := 5000
const MAX_EXPORTS := 4
const TOP := ["format", "formatVersion", "x-exporter", "export", "screens"]
const ELEMENT := ["id", "kind", "fg", "bg", "sizePx", "weight"]


static func validate(model) -> Array[Dictionary]:
	var report := Problems.new()
	if typeof(model) != TYPE_DICTIONARY:
		report.add("wrong_type", "")
		return report.items
	Check.header(report, model, FORMAT)
	Check.object(report, model, "", TOP, ["screens"])
	if not Check.present(model, ["screens"]):
		return report.items
	if model.has("export"):
		Check.labels(report, model["export"], "/export", ["name", "engine", "build"])
	var screens = model.get("screens")
	if not Check.array(report, screens, "/screens", 1, MAX_SCREENS):
		return report.items
	var ids := {}
	var total := 0
	for s in screens.size():
		var at := "/screens/" + str(s)
		var screen = screens[s]
		if not Check.object(report, screen, at, ["id", "elements"], ["id", "elements"]):
			continue
		if Check.token(report, screen["id"], at + "/id", ID):
			Check.unique(report, ids, screen["id"], at + "/id")
		if typeof(screen["elements"]) != TYPE_ARRAY:
			report.add("wrong_type", at + "/elements")
			continue
		total += screen["elements"].size()
		if total > MAX_ELEMENTS:
			report.add("too_many_items", at + "/elements")
			return report.items
		_elements(report, screen["elements"], at + "/elements")
	return report.items


static func _elements(report: Problems, elements: Array, pointer: String) -> void:
	var ids := {}
	for e in elements.size():
		if report.full:
			return
		var at := pointer + "/" + str(e)
		var element = elements[e]
		if not Check.object(report, element, at, ELEMENT, ["id", "kind"]):
			continue
		if Check.token(report, element["id"], at + "/id", ID):
			Check.unique(report, ids, element["id"], at + "/id")
		var kind := ""
		if Check.choice(report, element["kind"], at + "/kind", KINDS):
			kind = element["kind"]
		_colours(report, element, at, kind)
		_size(report, element, at, kind)


## `fg` and `bg`: required unless the element is `exempt`; `bg` opaque (no alpha, or `ff`).
static func _colours(report: Problems, element: Dictionary, at: String, kind: String) -> void:
	for key in ["fg", "bg"]:
		if not element.has(key):
			if kind == "text" or kind == "component":
				report.add("missing_member", at + "/" + key)
			continue
		if not Check.token(report, element[key], at + "/" + key, COLOUR):
			continue
		if key == "bg" and element[key].length() == 9 and element[key].right(2).to_lower() != "ff":
			report.add("invalid_value", at + "/bg")


## `sizePx` required for `text`, `sizePx` and `weight` refused on a `component`; both 1 to 1000.
static func _size(report: Problems, element: Dictionary, at: String, kind: String) -> void:
	if kind == "text" and not element.has("sizePx"):
		report.add("missing_member", at + "/sizePx")
	for key in ["sizePx", "weight"]:
		if not element.has(key):
			continue
		if kind == "component":
			report.add("invalid_value", at + "/" + key)
		else:
			Check.integer(report, element[key], at + "/" + key, 1, 1000)


## The canonical text of a valid model: the layout of docs/ui-contrast.md 8.2.
static func write(model: Dictionary) -> PackedByteArray:
	var out := PackedStringArray(["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"])
	if model.has(Check.EXPORTER_MEMBER):
		out.append("\"x-exporter\": " + Text.quote(model[Check.EXPORTER_MEMBER]) + ",\n")
	if model.has("export") and not model["export"].is_empty():
		out.append("\"export\": " + Text.compact(model["export"], ["name", "engine", "build"]) + ",\n")
	var screens := PackedStringArray()
	for screen in model["screens"]:
		var lines := PackedStringArray()
		for element in screen["elements"]:
			var raw := {}
			for key in ["fg", "bg"]:
				if element.has(key):
					raw[key] = Text.quote(element[key].to_lower())
			lines.append(Text.compact(element, ELEMENT, raw))
		screens.append("{\"id\": " + Text.quote(screen["id"]) + ", \"elements\": [\n" + Text.block(lines) + "]}")
	out.append("\"screens\": [\n" + Text.block(screens) + "]\n}\n")
	return Text.bytes("".join(out))
