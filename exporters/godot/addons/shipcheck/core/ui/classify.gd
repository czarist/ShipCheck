extends RefCounted
## Marks and the class table of the UI exports (docs/exporters.md 3.2, 3.3, EX-7). `kind` and `interactive`
## are the developer's to state (the formats have no default): a mark on the node wins, else a documented table
## from the engine class gives a value that the run says it assumed (`exporter.element_assumed`), and a node
## that neither covers is left out and counted (`exporter.element_unmarked`), never written as `exempt`.
##
## A node record (the plain data the seam takes from a node) holds `path`, `classes` (the native class, then
## its ancestors), `marks` (the raw values of the node's `shipcheck_*` metadata and groups), `disabled`,
## `clips` and, when it shows text of a kind the seam can read, `text`.

const Check = preload("res://addons/shipcheck/core/check.gd")
const Colour = preload("res://addons/shipcheck/core/ui/colour.gd")

const ID := "^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}\\z"
const ID_MAX := 64
## The marks, with the type of the value each takes (metadata `shipcheck_<name>`; `decor` and `skip` may
## also be a group of that name).
const MARKS := {
	"contrast": TYPE_STRING, "layout": TYPE_STRING, "interactive": TYPE_BOOL, "scrolls": TYPE_BOOL,
	"fg": TYPE_STRING, "bg": TYPE_STRING, "weight": TYPE_INT, "id": TYPE_STRING, "skip": TYPE_BOOL, "decor": TYPE_BOOL,
}
const CONTRAST_KINDS := ["text", "component", "exempt"]
const LAYOUT_KINDS := ["button", "text", "image", "container", "decor"]
## The class tables. The first class of a node's chain (the most specific) that is listed decides: `structure`
## is a node with nothing to judge (a layout container, a plain Control, a Panel, which still serves as a
## background layer), `unmarked` a class the table will not decide. A class that is not listed and has no
## listed parent is `unmarked`; a plain `Control` is `structure`.
const CONTRAST_CLASSES := {
	"Label": "text", "Button": "text", "LinkButton": "text", "LineEdit": "text", "TextureButton": "unmarked",
	"Container": "structure", "Panel": "structure", "ColorRect": "structure",
}
const LAYOUT_CLASSES := {
	"Label": "text", "RichTextLabel": "text", "Button": "button", "LinkButton": "button", "TextureButton": "button",
	"TextureRect": "image", "NinePatchRect": "image", "ScrollContainer": "container",
	"Container": "structure", "Panel": "structure",
}


## What the table says of a class chain: a kind, `structure` or `unmarked`.
static func lookup(table: Dictionary, classes: Array) -> String:
	if classes.size() > 0 and classes[0] == "Control":
		return "structure"
	for name in classes:
		if table.has(name):
			return table[name]
	return "unmarked"


## The first of `keys` whose mark is wrong (a wrong type, a kind of the other list, a colour that is not
## one, a `bg` with alpha, a weight outside 1 to 1000, `interactive` true on a decor), "" when all are right.
static func bad_mark(record: Dictionary, keys: Array) -> String:
	var marks: Dictionary = record["marks"]
	for key in keys:
		if marks.has(key) and not _mark_ok(key, marks[key], marks):
			return key
	return ""


static func _mark_ok(key: String, value, marks: Dictionary) -> bool:
	if typeof(value) != MARKS[key]:
		return false
	if key == "contrast":
		return CONTRAST_KINDS.has(value)
	if key == "layout":
		return LAYOUT_KINDS.has(value)
	if key == "fg":
		return not Colour.parse(value).is_empty()
	if key == "bg":
		var colour := Colour.parse(value)
		return not colour.is_empty() and colour[3] == 255
	if key == "weight":
		return value >= 1 and value <= 1000
	if key == "interactive" and value:
		return marks.get("layout", "") != "decor" and marks.get("decor", false) != true
	return true


## The id of an exported element: the mark `id`, else the node path. {"id"} or {"problem"}; an id that does
## not fit the grammar of the formats is refused, never shortened or rewritten.
static func element_id(record: Dictionary) -> Dictionary:
	var id: String = record["marks"].get("id", record["path"])
	if id.length() > ID_MAX:
		return {"problem": {"code": "exporter.id_too_long", "path": record["path"], "length": id.length(), "limit": ID_MAX}}
	if not Check.matches(ID, id):
		return {"problem": {"code": "exporter.id_invalid", "path": record["path"]}}
	return {"id": id}


## UI contrast: {"state": "export", "kind", "assumed"} or {"state": "structure"} or {"state": "unmarked"}.
static func contrast(record: Dictionary) -> Dictionary:
	var marks: Dictionary = record["marks"]
	if marks.has("contrast"):
		return {"state": "export", "kind": marks["contrast"], "assumed": false}
	if marks.get("decor", false):
		return {"state": "export", "kind": "exempt", "assumed": false}
	var found := lookup(CONTRAST_CLASSES, record["classes"])
	if found == "structure":
		return {"state": "structure"}
	if found != "text" or not record.has("text"):
		return {"state": "unmarked"}
	# A disabled control is `exempt` (docs/ui-contrast.md 8.7 step 1): not judged, and said as assumed.
	return {"state": "export", "kind": "exempt" if record["disabled"] else "text", "assumed": true}


## Layout stress: {"state": "export", "kind", "interactive", "assumed"}, `structure` or `unmarked`. A container
## that clips is exported even when the table calls it structure, so a clip is never lost.
static func layout(record: Dictionary) -> Dictionary:
	var marks: Dictionary = record["marks"]
	var found := lookup(LAYOUT_CLASSES, record["classes"])
	var kind := ""
	var assumed := false
	if marks.get("decor", false):
		kind = "decor"
	elif marks.has("layout"):
		kind = marks["layout"]
	elif found != "structure" and found != "unmarked":
		kind = found
		assumed = true
	elif found == "structure" and record["clips"]:
		kind = "container"
		assumed = true
	elif found == "structure":
		return {"state": "structure"}
	else:
		return {"state": "unmarked"}
	var interactive := false
	if marks.has("interactive"):
		interactive = marks["interactive"]
	elif kind != "decor":
		if found != kind and not (found == "structure" and kind == "container"):
			return {"state": "unmarked"}
		interactive = kind == "button" and not record["disabled"]
		assumed = true
	return {"state": "export", "kind": kind, "interactive": interactive, "assumed": assumed}
