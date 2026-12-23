extends RefCounted
## Audio cue log, `docs/audio-cues.md` sections 2 and 3: validator and canonical writer.
##
## Model: `log` {`name`, `engine`, `build`} (optional), `cues` [{`id`, `role`, `alternatives`,
## `directional`, `windowMs`}], `visuals` [ids], `audioEvents` [[t, c, d]], `visualEvents` [[t, v, d]].

const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")

const FORMAT := "shipcheck.audio-cues"
const SUFFIX := ".audio-cues.json"
const ID := "^[a-z][a-z0-9_]{0,39}\\z"
const ROLES := ["gameplay", "flavor"]
const MAX_CUES := 64
const MAX_VISUALS := 64
const MAX_ALTERNATIVES := 16
const MAX_AUDIO := 100000
const MAX_VISUAL := 150000
const MAX_WINDOW_MS := 10000
const SECTORS := 8
const TOP := ["format", "formatVersion", "x-exporter", "log", "cues", "visuals", "audioEvents", "visualEvents"]
const CUE := ["id", "role", "alternatives", "directional", "windowMs"]


static func validate(model) -> Array[Dictionary]:
	var report := Problems.new()
	if typeof(model) != TYPE_DICTIONARY:
		report.add("wrong_type", "")
		return report.items
	Check.header(report, model, FORMAT)
	Check.object(report, model, "", TOP, ["cues", "visuals", "audioEvents", "visualEvents"])
	if not Check.present(model, ["cues", "visuals", "audioEvents", "visualEvents"]):
		return report.items
	if model.has("log"):
		Check.labels(report, model["log"], "/log", ["name", "engine", "build"])
	var visuals := _visuals(report, model.get("visuals"))
	var directional := _cues(report, model.get("cues"), visuals)
	if not report.ok():
		return report.items
	_events(report, model["audioEvents"], "/audioEvents", MAX_AUDIO, directional.size(), directional)
	_events(report, model["visualEvents"], "/visualEvents", MAX_VISUAL, visuals.size(), [])
	return report.items


static func _visuals(report: Problems, visuals) -> Dictionary:
	var ids := {}
	if not Check.array(report, visuals, "/visuals", 0, MAX_VISUALS):
		return ids
	for v in visuals.size():
		var at := "/visuals/" + str(v)
		if Check.token(report, visuals[v], at, ID):
			Check.unique(report, ids, visuals[v], at)
	return ids


## The catalogue; returns, per cue, whether it is directional.
static func _cues(report: Problems, cues, visuals: Dictionary) -> Array:
	var directional := []
	if not Check.array(report, cues, "/cues", 1, MAX_CUES):
		return directional
	var ids := {}
	for c in cues.size():
		var at := "/cues/" + str(c)
		var cue = cues[c]
		directional.append(false)
		if not Check.object(report, cue, at, CUE, ["id", "role", "alternatives"]):
			continue
		if Check.token(report, cue["id"], at + "/id", ID):
			Check.unique(report, ids, cue["id"], at + "/id")
		Check.choice(report, cue["role"], at + "/role", ROLES)
		_alternatives(report, cue["alternatives"], at + "/alternatives", visuals)
		if cue.has("directional") and Check.boolean(report, cue["directional"], at + "/directional"):
			directional[c] = cue["directional"]
		if cue.has("windowMs"):
			Check.integer(report, cue["windowMs"], at + "/windowMs", 1, MAX_WINDOW_MS)
	return directional


static func _alternatives(report: Problems, alternatives, pointer: String, visuals: Dictionary) -> void:
	if not Check.array(report, alternatives, pointer, 0, MAX_ALTERNATIVES):
		return
	var seen := {}
	for a in alternatives.size():
		var at := pointer + "/" + str(a)
		if not Check.token(report, alternatives[a], at, ID):
			continue
		if not visuals.has(alternatives[a]):
			report.add("invalid_reference", at)
		Check.unique(report, seen, alternatives[a], at)


## Event rows `[t, i, d]`: `t` never goes backwards, `i` an index below `references` (the cues or the
## visuals), `d` 0 to 8. For audio events (`directional` has one entry per cue) a directional cue has `d`
## 1 to 8 and any other cue 0; a visual event (`directional` empty) may convey any direction.
static func _events(report: Problems, rows, pointer: String, cap: int, references: int, directional: Array) -> void:
	if not Check.array(report, rows, pointer, 0, cap):
		return
	var last := -1
	for r in rows.size():
		if report.full:
			return
		var at := pointer + "/" + str(r)
		var row = rows[r]
		if not Check.row(report, row, at, 3):
			continue
		if Check.integer(report, row[0], at + "/0", 0, Check.MAX_SAFE):
			if row[0] < last:
				report.add("time_order", at + "/0")
			last = row[0]
		if row[1] < 0 or row[1] >= references:
			report.add("invalid_reference", at + "/1")
			continue
		if not Check.integer(report, row[2], at + "/2", 0, SECTORS):
			continue
		if not directional.is_empty() and (row[2] > 0) != directional[row[1]]:
			report.add("invalid_value", at + "/2")


## The canonical text of a valid model: the layout of docs/audio-cues.md 8.2.
static func write(model: Dictionary) -> PackedByteArray:
	var out := PackedStringArray(["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"])
	if model.has(Check.EXPORTER_MEMBER):
		out.append("\"x-exporter\": " + Text.quote(model[Check.EXPORTER_MEMBER]) + ",\n")
	if model.has("log") and not model["log"].is_empty():
		out.append("\"log\": " + Text.compact(model["log"], ["name", "engine", "build"]) + ",\n")
	var cues := PackedStringArray()
	for cue in model["cues"]:
		cues.append(Text.compact(cue, CUE, {"alternatives": Text.strings(cue["alternatives"])}))
	out.append("\"cues\": [\n" + Text.block(cues) + "],\n")
	out.append("\"visuals\": " + Text.strings(model["visuals"]) + ",\n")
	out.append("\"audioEvents\": [\n" + _rows_text(model["audioEvents"]) + "],\n")
	out.append("\"visualEvents\": [\n" + _rows_text(model["visualEvents"]) + "]\n}\n")
	return Text.bytes("".join(out))


static func _rows_text(rows: Array) -> String:
	var lines := PackedStringArray()
	lines.resize(rows.size())
	for r in rows.size():
		lines[r] = Text.row(rows[r])
	return Text.block(lines)
