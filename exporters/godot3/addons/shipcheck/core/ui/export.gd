extends Reference
## The UI exporters over the node records (docs/exporters.md 3.2, 3.3): the config check, the build of the
## models of the UI contrast and layout stress exports (one file per theme, up to four files, split by the
## format's caps), the `--strict` rule, and the write through the E1 validator, writer and sink. Plain data in,
## plain data out: no engine state, so the editor action, the headless command and the tests all call it.
##
## Config (every member optional unless said):
##   screens      [{id, scene, backdrop}]  the screen states to export (required): `id` in the format's id grammar,
##                `scene` a res:// scene (the seam loads it), `backdrop` the declared opaque colour behind its root
##   themes       [{id, name, theme}]      contrast only: one file per theme (default one, `default`); `theme` a res:// Theme
##   reference    [width, height]          contrast only: the resolution the scene is laid out at (seam; default 1920 x 1080)
##   resolutions  [{width, height, safe_area}]  layout only (required): the matrix, one layout per screen and entry
##   safe_area    {left, top, right, bottom}    layout only: insets in pixels for every entry that has none of its own
##   frames       1 to 60: the frames the seam waits for the layout to settle (default 2)
##   backdrop     "#rrggbb": the colour behind every screen that declares none
##   strict       bool: any omission or unstable layout refuses the whole export
##   stem         file name stem (default `ui`); name, engine, build: labels; signature: the `x-exporter` label
##
## Shots (what the seam read): contrast {theme, screen, nodes}; layout {screen, width, height, nodes, next} where
## `next` is the same scene one frame later (or []). A node is the record of ui/contrast.gd and ui/layout.gd.
##
## Result: {"ok", "files" [{id, stem, model}], "problems", "notes", "summary"}; `write` adds "paths".

const Check = preload("res://addons/shipcheck/core/check.gd")
const Colour = preload("res://addons/shipcheck/core/ui/colour.gd")
const Contrast = preload("res://addons/shipcheck/core/ui/contrast.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Layout = preload("res://addons/shipcheck/core/ui/layout.gd")
const Ledger = preload("res://addons/shipcheck/core/ui/ledger.gd")
const LayoutStress = preload("res://addons/shipcheck/core/formats/layout_stress.gd")
const UiContrast = preload("res://addons/shipcheck/core/formats/ui_contrast.gd")

const CONTRAST = "ui_contrast"
const LAYOUT = "layout_stress"
const KEYS = ["screens", "themes", "reference", "resolutions", "safe_area", "frames", "backdrop", "strict", "stem", "name", "engine", "build", "signature"]
const NAME = "^[A-Za-z0-9_-]{1,24}\\z"
const SCENE = "^res://[^\\\\:]{1,240}\\.(tscn|scn)\\z"
const THEME = "^res://[^\\\\:]{1,240}\\.(tres|res)\\z"
const MAX_VIEWPORT = 32768
const INSETS = ["left", "top", "right", "bottom"]
## What `strict` refuses: the codes that name an omission or a half-finished layout.
const STRICT = ["exporter.element_unmarked", "exporter.background_unknown", "exporter.element_unresolved", "exporter.layout_unstable"]


## The first key of the config that is wrong for the export `kind` (`ui_contrast` or `layout_stress`), "" when right.
static func check(config: Dictionary, kind: String) -> String:
	for key in config.keys():
		if not KEYS.has(key):
			return str(key)
	if not _screens(config.get("screens"), LayoutStress.MAX_LAYOUTS if kind == LAYOUT else UiContrast.MAX_SCREENS):
		return "screens"
	if kind == CONTRAST and config.has("themes") and not _themes(config["themes"]):
		return "themes"
	if kind == CONTRAST and config.has("reference") and not _size(config["reference"]):
		return "reference"
	if kind == LAYOUT and not _resolutions(config.get("resolutions")):
		return "resolutions"
	if kind == LAYOUT and config.has("safe_area") and not _all_fit(config["safe_area"], config["resolutions"]):
		return "safe_area"
	if config.has("frames") and (typeof(config["frames"]) != TYPE_INT or config["frames"] < 1 or config["frames"] > 60):
		return "frames"
	if config.has("backdrop") and not _opaque(config["backdrop"]):
		return "backdrop"
	if config.has("strict") and typeof(config["strict"]) != TYPE_BOOL:
		return "strict"
	if config.has("stem") and (typeof(config["stem"]) != TYPE_STRING or not Check.matches(NAME, config["stem"])):
		return "stem"
	for key in ["name", "engine", "build"]:
		if config.has(key) and typeof(config[key]) != TYPE_STRING:
			return key
	if config.has("signature") and (typeof(config["signature"]) != TYPE_STRING or not Check.printable(config["signature"])):
		return "signature"
	return ""


## The models of the UI contrast export, one file per theme (more when a theme passes a cap of the format).
static func contrast(config: Dictionary, shots: Array) -> Dictionary:
	var bad := check(config, CONTRAST)
	if bad != "":
		return _failed([{"code": "exporter.config_invalid", "key": bad}], Ledger.new())
	var ledger := Ledger.new()
	var found := {"files": [], "problems": [], "counts": _zero(), "screens": 0, "elements": 0}
	var index := {}
	for shot in shots:
		index[shot["theme"] + "|" + shot["screen"]] = shot["nodes"]
	for theme in config.get("themes", [{"id": "default", "name": ""}]):
		var screens := []
		for screen in config["screens"]:
			var nodes: Array = index.get(theme["id"] + "|" + screen["id"], [])
			var backdrop := Colour.rgb(Colour.parse(screen.get("backdrop", config.get("backdrop", ""))))
			var built := Contrast.screen(nodes, backdrop, ledger)
			found["problems"].append_array(built["problems"])
			_add(found["counts"], built["counts"])
			if built["elements"].size() > UiContrast.MAX_ELEMENTS:
				found["problems"].append({"code": "exporter.limit_elements", "screen": screen["id"], "count": built["elements"].size(), "limit": UiContrast.MAX_ELEMENTS})
			screens.append({"id": screen["id"], "elements": built["elements"]})
		_files(found, config, CONTRAST, config.get("stem", "ui") + "-" + theme["id"], _labels(config, theme.get("name", theme["id"])), screens)
	return _finish(found, ledger, config, UiContrast)


## The models of the layout stress export: one layout per screen and resolution, in files of at most 120
## layouts and 10000 elements.
static func layout(config: Dictionary, shots: Array) -> Dictionary:
	var bad := check(config, LAYOUT)
	if bad != "":
		return _failed([{"code": "exporter.config_invalid", "key": bad}], Ledger.new())
	var ledger := Ledger.new()
	var found := {"files": [], "problems": [], "counts": _zero(), "screens": 0, "elements": 0}
	var index := {}
	for shot in shots:
		index["%s|%dx%d" % [shot["screen"], shot["width"], shot["height"]]] = shot
	var layouts := []
	for screen in config["screens"]:
		for size in config["resolutions"]:
			var shot: Dictionary = index.get("%s|%dx%d" % [screen["id"], size["width"], size["height"]], {"nodes": [], "next": []})
			var made := _layout(screen["id"], size, config, shot, ledger, found)
			if not made.empty():
				layouts.append(made)
	_files(found, config, LAYOUT, config.get("stem", "ui"), _labels(config, config.get("name", "")), layouts)
	return _finish(found, ledger, config, LayoutStress)


## Writes every file of a built result into `folder` (absolute, existing). All are validated and encoded first,
## so a model that fails writes nothing; a file that exists is never overwritten (the next counter is taken).
static func write(built: Dictionary, folder: String) -> Dictionary:
	var result := {"ok": false, "paths": [], "problems": [], "notes": built["notes"], "summary": built["summary"]}
	if not built["ok"]:
		result["problems"] = built["problems"]
		return result
	for file in built["files"]:
		var encoded := Exporter.encode(file["id"], file["model"])
		if not encoded["ok"]:
			result["problems"] = encoded["problems"]
			return result
	for file in built["files"]:
		var written := Exporter.write(file["id"], file["model"], folder, file["stem"])
		if not written["ok"]:
			result["problems"] = written["problems"]
			return result
		result["paths"].append(written["path"])
	result["ok"] = true
	return result


static func _failed(problems: Array, ledger) -> Dictionary:
	return {"ok": false, "files": [], "problems": problems, "notes": ledger.all(), "summary": {}}


static func _zero() -> Dictionary:
	return {"hidden": 0, "skipped": 0, "structure": 0, "omitted": 0, "assumed": 0}


static func _add(total: Dictionary, part: Dictionary) -> void:
	for key in total.keys():
		total[key] += part[key]


## The `export` labels of a file: cleaned, and left out when empty (never an empty string).
static func _labels(config: Dictionary, name: String) -> Dictionary:
	var labels := {}
	var given := {"name": name, "engine": config.get("engine", ""), "build": config.get("build", "")}
	for key in given.keys():
		var text := Check.clean_label(given[key])
		if text != "":
			labels[key] = text
	return labels


## Splits `units` (screens or layouts, in order) into files by the caps of the format and appends them.
static func _files(found: Dictionary, config: Dictionary, id: String, stem: String, labels: Dictionary, units: Array) -> void:
	var contrast_kind := id == CONTRAST
	var max_units: int = UiContrast.MAX_SCREENS if contrast_kind else LayoutStress.MAX_LAYOUTS
	var max_items: int = UiContrast.MAX_ELEMENTS if contrast_kind else LayoutStress.MAX_ELEMENTS_EXPORT
	var groups := []
	var current := []
	var items := 0
	for unit in units:
		var size: int = unit["elements"].size()
		if not current.empty() and (current.size() + 1 > max_units or items + size > max_items):
			groups.append(current)
			current = []
			items = 0
		current.append(unit)
		items += size
	if not current.empty():
		groups.append(current)
	for group in groups:
		var model := {}
		if config.get("signature", Exporter.signature()) != "":
			model[Check.EXPORTER_MEMBER] = config.get("signature", Exporter.signature())
		if not labels.empty():
			model["export"] = labels
		model["screens" if contrast_kind else "layouts"] = group
		found["files"].append({"id": id, "stem": stem, "model": model})
		for unit in group:
			found["elements"] += unit["elements"].size()
		found["screens"] += group.size()


## One layout of a screen at a size, or {} when it could not be built (the problem is in `found`).
static func _layout(screen: String, size: Dictionary, config: Dictionary, shot: Dictionary, ledger, found: Dictionary) -> Dictionary:
	var where := "%s %dx%d" % [screen, size["width"], size["height"]]
	var built := Layout.screen(shot["nodes"], ledger)
	found["problems"].append_array(built["problems"])
	_add(found["counts"], built["counts"])
	if built["elements"].size() > LayoutStress.MAX_ELEMENTS:
		found["problems"].append({"code": "exporter.limit_elements", "screen": where, "count": built["elements"].size(), "limit": LayoutStress.MAX_ELEMENTS})
	if built["interactive"] > LayoutStress.MAX_INTERACTIVE:
		found["problems"].append({"code": "exporter.limit_interactive", "screen": where, "count": built["interactive"], "limit": LayoutStress.MAX_INTERACTIVE})
	var next: Array = shot.get("next", [])
	if not next.empty():
		for path in Layout.unstable(shot["nodes"], next):
			ledger.add("exporter.layout_unstable", where, {"screen": where, "element": path})
	var made := {"screen": screen, "viewport": {"width": size["width"], "height": size["height"]}, "elements": built["elements"]}
	var area := _safe_area(size, config)
	if not area.empty():
		made["safeArea"] = area
	return made


## The safe area of an entry from its insets (its own, else the global ones); {} when every inset is 0.
static func _safe_area(size: Dictionary, config: Dictionary) -> Dictionary:
	var insets: Dictionary = size.get("safe_area", config.get("safe_area", {}))
	var sum := 0
	for key in INSETS:
		sum += insets.get(key, 0)
	if sum == 0:
		return {}
	var left: int = insets.get("left", 0)
	var top: int = insets.get("top", 0)
	return {"x": left, "y": top, "w": size["width"] - left - insets.get("right", 0), "h": size["height"] - top - insets.get("bottom", 0)}


## The caps on the number of files, the validator, `strict`, and the result.
static func _finish(found: Dictionary, ledger, config: Dictionary, format) -> Dictionary:
	var problems := []
	for i in found["problems"].size():
		if i < 20:
			problems.append(found["problems"][i])
	if found["files"].size() > format.MAX_EXPORTS:
		problems.append({"code": "exporter.limit_exports", "count": found["files"].size(), "limit": format.MAX_EXPORTS})
	if problems.empty():
		for file in found["files"]:
			problems.append_array(format.validate(file["model"]))
	var summary := {"files": found["files"].size(), "screens": found["screens"], "elements": found["elements"], "counts": found["counts"]}
	if problems.empty() and config.get("strict", false):
		var refused := 0
		for note in ledger.all():
			if STRICT.has(note["code"]):
				refused += note["count"]
		if refused > 0:
			problems.append({"code": "exporter.strict_failed", "count": refused})
	if not problems.empty():
		return {"ok": false, "files": [], "problems": problems, "notes": ledger.all(), "summary": summary}
	return {"ok": true, "files": found["files"], "problems": [], "notes": ledger.all(), "summary": summary}


static func _screens(value, most: int) -> bool:
	if typeof(value) != TYPE_ARRAY or value.empty() or value.size() > most:
		return false
	var seen := {}
	for screen in value:
		if typeof(screen) != TYPE_DICTIONARY:
			return false
		for key in screen.keys():
			if not ["id", "scene", "backdrop"].has(key):
				return false
		if typeof(screen.get("id")) != TYPE_STRING or not Check.matches(UiContrast.ID, screen["id"]) or seen.has(screen["id"]):
			return false
		seen[screen["id"]] = true
		if screen.has("scene") and (typeof(screen["scene"]) != TYPE_STRING or not Check.matches(SCENE, screen["scene"]) or screen["scene"].find("..") != -1):
			return false
		if screen.has("backdrop") and not _opaque(screen["backdrop"]):
			return false
	return true


static func _themes(value) -> bool:
	if typeof(value) != TYPE_ARRAY or value.empty() or value.size() > UiContrast.MAX_EXPORTS:
		return false
	var seen := {}
	for theme in value:
		if typeof(theme) != TYPE_DICTIONARY:
			return false
		for key in theme.keys():
			if not ["id", "name", "theme"].has(key):
				return false
		if typeof(theme.get("id")) != TYPE_STRING or not Check.matches(NAME, theme["id"]) or seen.has(theme["id"]):
			return false
		seen[theme["id"]] = true
		if theme.has("name") and typeof(theme["name"]) != TYPE_STRING:
			return false
		if theme.has("theme") and (typeof(theme["theme"]) != TYPE_STRING or not Check.matches(THEME, theme["theme"]) or theme["theme"].find("..") != -1):
			return false
	return true


static func _size(value) -> bool:
	return typeof(value) == TYPE_ARRAY and value.size() == 2 and _dimension(value[0]) and _dimension(value[1])


static func _dimension(value) -> bool:
	return typeof(value) == TYPE_INT and value >= 1 and value <= MAX_VIEWPORT


static func _resolutions(value) -> bool:
	if typeof(value) != TYPE_ARRAY or value.empty() or value.size() > LayoutStress.MAX_LAYOUTS:
		return false
	var seen := {}
	for entry in value:
		if typeof(entry) != TYPE_DICTIONARY:
			return false
		for key in entry.keys():
			if not ["width", "height", "safe_area"].has(key):
				return false
		if not _dimension(entry.get("width")) or not _dimension(entry.get("height")):
			return false
		var at := "%dx%d" % [entry["width"], entry["height"]]
		if seen.has(at) or (entry.has("safe_area") and not _fits(entry["safe_area"], entry)):
			return false
		seen[at] = true
	return true


## Insets with room left: no inset is negative and a pixel remains in each direction.
static func _insets(value) -> bool:
	if typeof(value) != TYPE_DICTIONARY:
		return false
	for key in value.keys():
		if not INSETS.has(key) or typeof(value[key]) != TYPE_INT or value[key] < 0:
			return false
	return true


## The global insets leave room in every entry that has no insets of its own.
static func _all_fit(insets, sizes: Array) -> bool:
	for size in sizes:
		if not size.has("safe_area") and not _fits(insets, size):
			return false
	return _insets(insets)


static func _fits(insets, size: Dictionary) -> bool:
	return _insets(insets) and size["width"] - insets.get("left", 0) - insets.get("right", 0) >= 1 and size["height"] - insets.get("top", 0) - insets.get("bottom", 0) >= 1


static func _opaque(value) -> bool:
	var colour := Colour.parse(value)
	return not colour.empty() and colour[3] == 255
