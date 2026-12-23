extends RefCounted
## Performance capture, `docs/performance-budget.md` sections 2 and 3: validator and canonical writer.
##
## Model: `capture` {`name`, `engine`, `hardware`} (optional), `scenes` [ids], `metrics` (optional,
## `drawCalls` and `memoryBytes`), `budget` {`default`, `scenes` [entry with `id`]} (optional), `markers`
## [[t, s]] (optional with one scene), `frames` [[t, ft, ...metrics]].

const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")

const FORMAT := "shipcheck.perf-capture"
const SUFFIX := ".perf-capture.json"
const ID := "^[a-z][a-z0-9_]{0,31}\\z"
const METRICS := {"drawCalls": 100000000, "memoryBytes": 1099511627775}
const MAX_SCENES := 32
const MAX_MARKERS := 10000
const MAX_FRAMES := 250000
const MAX_FT := 60000000
const TOP := ["format", "formatVersion", "x-exporter", "capture", "scenes", "metrics", "budget", "markers", "frames"]
## The members of a budget entry and their ranges, in the order the writer uses (section 3.2).
const ENTRY := ["minFps", "sustainMs", "spikeMs", "maxSpikes", "maxDrawCalls", "maxMemoryMiB", "maxMemoryGrowthMiBPerMin"]
const RANGES := {
	"minFps": [1, 1000], "sustainMs": [0, 600000], "spikeMs": [1, 60000], "maxSpikes": [0, 1000000],
	"maxDrawCalls": [1, 100000000], "maxMemoryMiB": [1, 1048576], "maxMemoryGrowthMiBPerMin": [1, 1048576],
}


static func validate(model) -> Array[Dictionary]:
	var report := Problems.new()
	if typeof(model) != TYPE_DICTIONARY:
		report.add("wrong_type", "")
		return report.items
	Check.header(report, model, FORMAT)
	Check.object(report, model, "", TOP, ["scenes", "frames"])
	if not Check.present(model, ["scenes", "frames"]):
		return report.items
	if model.has("capture"):
		Check.labels(report, model["capture"], "/capture", ["name", "engine", "hardware"])
	var scenes := _scenes(report, model.get("scenes"))
	var metrics := _metrics(report, model.get("metrics", []))
	if model.has("budget"):
		_budget(report, model["budget"], scenes)
	if not scenes.is_empty():
		_markers(report, model, model["scenes"].size())
	if report.ok():
		_frames(report, model["frames"], metrics)
	return report.items


## The scene ids; returns them (empty when the list is not valid).
static func _scenes(report: Problems, scenes) -> Dictionary:
	var ids := {}
	if not Check.array(report, scenes, "/scenes", 1, MAX_SCENES):
		return ids
	var seen := {}
	for s in scenes.size():
		if Check.token(report, scenes[s], "/scenes/" + str(s), ID):
			Check.unique(report, seen, scenes[s], "/scenes/" + str(s))
			ids[scenes[s]] = s
	return ids


## The metric columns; returns the upper bound of each column, in order.
static func _metrics(report: Problems, metrics) -> Array:
	var highs := []
	if not Check.array(report, metrics, "/metrics", 0, 16):
		return highs
	var seen := {}
	for m in metrics.size():
		var at := "/metrics/" + str(m)
		if Check.choice(report, metrics[m], at, METRICS.keys()):
			Check.unique(report, seen, metrics[m], at)
			highs.append(METRICS[metrics[m]])
	return highs


static func _budget(report: Problems, budget, scenes: Dictionary) -> void:
	if not Check.object(report, budget, "/budget", ["default", "scenes"], []):
		return
	if budget.has("default"):
		_entry(report, budget["default"], "/budget/default", false)
	if not budget.has("scenes") or not Check.array(report, budget["scenes"], "/budget/scenes", 0, MAX_SCENES):
		return
	var seen := {}
	for e in budget["scenes"].size():
		var at := "/budget/scenes/" + str(e)
		var entry = budget["scenes"][e]
		if not _entry(report, entry, at, true):
			continue
		if not Check.token(report, entry["id"], at + "/id", ID):
			continue
		if not scenes.has(entry["id"]):
			report.add("invalid_reference", at + "/id")
		Check.unique(report, seen, entry["id"], at + "/id")


## One budget entry; `scene` entries need an `id`. Returns whether the object shape passed.
static func _entry(report: Problems, entry, at: String, scene: bool) -> bool:
	var allowed := ENTRY + (["id"] if scene else [])
	if not Check.object(report, entry, at, allowed, ["id"] if scene else []):
		return false
	for key in ENTRY:
		if entry.has(key):
			Check.integer(report, entry[key], at + "/" + key, RANGES[key][0], RANGES[key][1])
	return true


## `markers`: required and not empty with two or more scenes, `[t, s]` rows in time order.
static func _markers(report: Problems, model: Dictionary, scenes: int) -> void:
	var several := scenes > 1
	if not model.has("markers"):
		if several:
			report.add("missing_member", "/markers")
		return
	var markers = model["markers"]
	if not Check.array(report, markers, "/markers", 1 if several else 0, MAX_MARKERS):
		return
	var last := -1
	for m in markers.size():
		var at := "/markers/" + str(m)
		if not Check.row(report, markers[m], at, 2):
			continue
		if Check.integer(report, markers[m][0], at + "/0", 0, Check.MAX_SAFE):
			if markers[m][0] < last:
				report.add("time_order", at + "/0")
			last = markers[m][0]
		if markers[m][1] < 0 or markers[m][1] >= scenes:
			report.add("invalid_reference", at + "/1")


## The frame rows: `[t, ft, ...metrics]`, `t` strictly increasing, `ft` 1 to 60000000.
static func _frames(report: Problems, frames, highs: Array) -> void:
	if not Check.array(report, frames, "/frames", 0, MAX_FRAMES):
		return
	var last := -1
	for f in frames.size():
		if report.full:
			return
		var at := "/frames/" + str(f)
		var row = frames[f]
		if not Check.row(report, row, at, 2 + highs.size()):
			continue
		if Check.integer(report, row[0], at + "/0", 0, Check.MAX_SAFE):
			if row[0] <= last:
				report.add("time_order", at + "/0")
			last = row[0]
		Check.integer(report, row[1], at + "/1", 1, MAX_FT)
		for m in highs.size():
			Check.integer(report, row[2 + m], at + "/" + str(2 + m), 0, highs[m])


## The canonical text of a valid model: the layout of docs/performance-budget.md 8.2.
static func write(model: Dictionary) -> PackedByteArray:
	var out := PackedStringArray(["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"])
	if model.has(Check.EXPORTER_MEMBER):
		out.append("\"x-exporter\": " + Text.quote(model[Check.EXPORTER_MEMBER]) + ",\n")
	if model.has("capture") and not model["capture"].is_empty():
		out.append("\"capture\": " + Text.compact(model["capture"], ["name", "engine", "hardware"]) + ",\n")
	out.append("\"scenes\": " + Text.strings(model["scenes"]) + ",\n")
	if model.has("metrics"):
		out.append("\"metrics\": " + Text.strings(model["metrics"]) + ",\n")
	if model.has("budget"):
		out.append("\"budget\": " + _budget_text(model["budget"]) + ",\n")
	if model.has("markers"):
		out.append("\"markers\": " + Text.spaced_rows(model["markers"]) + ",\n")
	var lines := PackedStringArray()
	lines.resize(model["frames"].size())
	for f in model["frames"].size():
		lines[f] = Text.row(model["frames"][f])
	out.append("\"frames\": [\n" + Text.block(lines) + "]\n}\n")
	return Text.bytes("".join(out))


static func _budget_text(budget: Dictionary) -> String:
	var raw := {}
	if budget.has("default"):
		raw["default"] = Text.compact(budget["default"], ENTRY)
	if budget.has("scenes"):
		var entries := PackedStringArray()
		for entry in budget["scenes"]:
			entries.append(Text.compact(entry, ["id"] + ENTRY))
		raw["scenes"] = "[" + ", ".join(entries) + "]"
	return Text.compact(budget, ["default", "scenes"], raw)
