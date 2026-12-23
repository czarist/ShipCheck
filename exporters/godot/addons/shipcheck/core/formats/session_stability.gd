extends RefCounted
## Session stability series, `docs/session-stability.md` section 2: validator and canonical writer.
##
## Model: `session` {`name`, `engine`, `build`, `warmupMs`} (optional), `resources` [{`id`, `kind`,
## `unit`, `maxGrowthPerMinute` (optional), `samples` [[t, v]]}], `t` in milliseconds.

const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")

const FORMAT := "shipcheck.session-stability"
const SUFFIX := ".session-stability.json"
const ID := "^[a-z][a-z0-9_]{0,39}\\z"
## Each kind and the units it may have (2.5: `other` is either).
const UNITS_OF := {
	"memory": ["bytes"], "gpu_memory": ["bytes"], "handles": ["count"], "threads": ["count"],
	"objects": ["count"], "other": ["bytes", "count"],
}
const UNITS := ["bytes", "count"]
const MAX_RESOURCES := 16
const MAX_SAMPLES := 50000
const MAX_FILE_SAMPLES := 200000
const MAX_FILES := 3
const MAX_T := 1099511627775  # 2^40 - 1
const MAX_GROWTH := 1099511627776  # 2^40
const MAX_WARMUP := 3600000
const TOP := ["format", "formatVersion", "x-exporter", "session", "resources"]
const SESSION := ["name", "engine", "build", "warmupMs"]
const RESOURCE := ["id", "kind", "unit", "maxGrowthPerMinute", "samples"]


static func validate(model) -> Array[Dictionary]:
	var report := Problems.new()
	if typeof(model) != TYPE_DICTIONARY:
		report.add("wrong_type", "")
		return report.items
	Check.header(report, model, FORMAT)
	Check.object(report, model, "", TOP, ["resources"])
	if not Check.present(model, ["resources"]):
		return report.items
	if model.has("session"):
		_session(report, model["session"])
	var resources = model.get("resources")
	if not Check.array(report, resources, "/resources", 1, MAX_RESOURCES):
		return report.items
	var ids := {}
	var total := 0
	for r in resources.size():
		var at := "/resources/" + str(r)
		var resource = resources[r]
		if not Check.object(report, resource, at, RESOURCE, ["id", "kind", "unit", "samples"]):
			continue
		if Check.token(report, resource["id"], at + "/id", ID):
			Check.unique(report, ids, resource["id"], at + "/id")
		var kind_ok := Check.choice(report, resource["kind"], at + "/kind", UNITS_OF.keys())
		if Check.choice(report, resource["unit"], at + "/unit", UNITS) and kind_ok:
			if not UNITS_OF[resource["kind"]].has(resource["unit"]):
				report.add("invalid_value", at + "/unit")
		if resource.has("maxGrowthPerMinute"):
			Check.integer(report, resource["maxGrowthPerMinute"], at + "/maxGrowthPerMinute", 1, MAX_GROWTH)
		if typeof(resource["samples"]) != TYPE_ARRAY:
			report.add("wrong_type", at + "/samples")
			continue
		total += resource["samples"].size()
		if total > MAX_FILE_SAMPLES:
			report.add("too_many_items", "/resources")
			return report.items
	if report.ok():
		for r in resources.size():
			_samples(report, resources[r]["samples"], "/resources/" + str(r) + "/samples")
	return report.items


static func _session(report: Problems, session) -> void:
	if not Check.object(report, session, "/session", SESSION, []):
		return
	for key in ["name", "engine", "build"]:
		if session.has(key):
			Check.label(report, session[key], "/session/" + key, Check.LABEL_MAX)
	if session.has("warmupMs"):
		Check.integer(report, session["warmupMs"], "/session/warmupMs", 0, MAX_WARMUP)


## The samples of one resource: at most 50000, `[t, v]`, `t` strictly increasing.
static func _samples(report: Problems, rows: Array, pointer: String) -> void:
	if rows.size() > MAX_SAMPLES:
		report.add("too_many_items", pointer)
		return
	var last := -1
	for s in rows.size():
		if report.full:
			return
		var at := pointer + "/" + str(s)
		if not Check.row(report, rows[s], at, 2):
			continue
		if Check.integer(report, rows[s][0], at + "/0", 0, MAX_T):
			if rows[s][0] <= last:
				report.add("time_order", at + "/0")
			last = rows[s][0]
		Check.integer(report, rows[s][1], at + "/1", 0, Check.MAX_SAFE)


## The canonical text of a valid model: the layout of docs/session-stability.md 8.2.
static func write(model: Dictionary) -> PackedByteArray:
	var out := PackedStringArray(["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"])
	if model.has(Check.EXPORTER_MEMBER):
		out.append("\"x-exporter\": " + Text.quote(model[Check.EXPORTER_MEMBER]) + ",\n")
	if model.has("session") and not model["session"].is_empty():
		out.append("\"session\": " + Text.compact(model["session"], SESSION) + ",\n")
	var resources := PackedStringArray()
	for resource in model["resources"]:
		var lines := PackedStringArray()
		lines.resize(resource["samples"].size())
		for s in resource["samples"].size():
			lines[s] = Text.row(resource["samples"][s])
		var head := Text.compact(resource, RESOURCE, {"samples": "["})  # ends with `"samples": [}`: the `}` is dropped
		resources.append(head.left(head.length() - 1) + "\n" + Text.block(lines) + "]}")
	out.append("\"resources\": [\n" + Text.block(resources) + "]\n}\n")
	return Text.bytes("".join(out))
