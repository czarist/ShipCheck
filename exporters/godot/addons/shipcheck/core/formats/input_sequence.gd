extends RefCounted
## Input sequence recording, `docs/input-sequence.md` section 3: validator and canonical writer.
##
## Model (plain data, the format's members): `recording` {`name`, `profile`} (optional), `devices`
## [{`id`, `kind`, `controls` [{`name`, `type`, `stick`}]}], `events` and the optional `applied`: rows
## [t, d, c, v] where `v` is an int count of millionths (the writer turns it into the decimal of 3.1).

const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")

const FORMAT := "shipcheck.input-sequence"
const SUFFIX := ".input-sequence.json"
const ID := "^[a-z][a-z0-9_]{0,31}\\z"
const KINDS := ["gamepad", "keyboard", "mouse"]
const TYPES := ["axis", "trigger", "button"]
const TYPES_OF := {"gamepad": ["axis", "trigger", "button"], "keyboard": ["button"], "mouse": ["axis", "button"]}
const MAX_DEVICES := 8
const MAX_CONTROLS := 64
const MAX_ROWS := 500000
const ONE := 1000000
const TOP := ["format", "formatVersion", "x-exporter", "recording", "devices", "events", "applied"]


static func validate(model) -> Array[Dictionary]:
	var report := Problems.new()
	if typeof(model) != TYPE_DICTIONARY:
		report.add("wrong_type", "")
		return report.items
	Check.header(report, model, FORMAT)
	Check.object(report, model, "", TOP, ["devices", "events"])
	if not Check.present(model, ["devices", "events"]):
		return report.items
	if model.has("recording"):
		Check.labels(report, model["recording"], "/recording", ["name", "profile"])
	var types := _devices(report, model.get("devices"))
	if not report.ok():
		return report.items
	var total := 0
	for name in ["events", "applied"]:
		if model.has(name):
			total = _rows(report, model[name], "/" + name, types, total)
	return report.items


## The devices; returns, per device, the type of each control (empty when a device is not valid).
static func _devices(report: Problems, devices) -> Array:
	var types := []
	if not Check.array(report, devices, "/devices", 1, MAX_DEVICES):
		return types
	var ids := {}
	for d in devices.size():
		var pointer := "/devices/" + str(d)
		var device = devices[d]
		types.append([])
		if not Check.object(report, device, pointer, ["id", "kind", "controls"], ["id", "kind", "controls"]):
			continue
		if Check.token(report, device["id"], pointer + "/id", ID):
			Check.unique(report, ids, device["id"], pointer + "/id")
		var kind_ok := Check.choice(report, device["kind"], pointer + "/kind", KINDS)
		types[d] = _controls(report, device["controls"], pointer + "/controls", device["kind"] if kind_ok else "")
	return types


static func _controls(report: Problems, controls, pointer: String, kind: String) -> Array:
	var types := []
	if not Check.array(report, controls, pointer, 1, MAX_CONTROLS):
		return types
	var names := {}
	var sticks := {}
	for c in controls.size():
		var at := pointer + "/" + str(c)
		var control = controls[c]
		types.append("")
		if not Check.object(report, control, at, ["name", "type", "stick"], ["name", "type"]):
			continue
		if Check.token(report, control["name"], at + "/name", ID):
			Check.unique(report, names, control["name"], at + "/name")
		if Check.choice(report, control["type"], at + "/type", TYPES):
			if kind != "" and not TYPES_OF[kind].has(control["type"]):
				report.add("invalid_value", at + "/type")
			types[c] = control["type"]
		if control.has("stick"):
			_stick(report, control, at, sticks)
	for stick in sticks:
		if sticks[stick].size() == 1:
			report.add("invalid_value", sticks[stick][0])
	return types


## A `stick` label, only on an axis; a label shared by exactly two controls (a third is refused at the third).
static func _stick(report: Problems, control: Dictionary, at: String, sticks: Dictionary) -> void:
	if not Check.token(report, control["stick"], at + "/stick", ID):
		return
	if control["type"] != "axis":
		report.add("invalid_value", at + "/stick")
		return
	var users: Array = sticks.get(control["stick"], [])
	users.append(at + "/stick")
	sticks[control["stick"]] = users
	if users.size() == 3:
		report.add("invalid_value", at + "/stick")


## The rows of one array, checked against the devices; returns the row total so far.
static func _rows(report: Problems, rows, pointer: String, types: Array, total: int) -> int:
	if typeof(rows) != TYPE_ARRAY:
		report.add("wrong_type", pointer)
		return total
	if total + rows.size() > MAX_ROWS:
		report.add("too_many_items", pointer)
		return total + rows.size()
	var last := -1
	for r in rows.size():
		if report.full:
			break
		var at := pointer + "/" + str(r)
		var row = rows[r]
		if not Check.row(report, row, at, 4):
			continue
		if Check.integer(report, row[0], at + "/0", 0, Check.MAX_SAFE):
			if row[0] < last:
				report.add("time_order", at + "/0")
			last = row[0]
		if row[1] < 0 or row[1] >= types.size():
			report.add("invalid_reference", at + "/1")
			continue
		var controls: Array = types[row[1]]
		if row[2] < 0 or row[2] >= controls.size():
			report.add("invalid_reference", at + "/2")
			continue
		_value(report, row[3], at + "/3", controls[row[2]])
	return total + rows.size()


## `v` in millionths: an axis -1 to 1, a trigger 0 to 1, a button exactly 0 or 1.
static func _value(report: Problems, value: int, pointer: String, type: String) -> void:
	var low := -ONE if type == "axis" else 0
	if value < low or value > ONE:
		report.add("invalid_value", pointer)
	elif type == "button" and value != 0 and value != ONE:
		report.add("invalid_value", pointer)


## The canonical text of a valid model: the layout of docs/input-sequence.md 8.2.
static func write(model: Dictionary) -> PackedByteArray:
	var out := PackedStringArray(["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"])
	if model.has(Check.EXPORTER_MEMBER):
		out.append("\"x-exporter\": " + Text.quote(model[Check.EXPORTER_MEMBER]) + ",\n")
	if model.has("recording") and not model["recording"].is_empty():
		out.append("\"recording\": " + Text.spaced(model["recording"], ["name", "profile"]) + ",\n")
	var devices := PackedStringArray()
	for device in model["devices"]:
		var controls := PackedStringArray()
		for control in device["controls"]:
			controls.append(Text.spaced(control, ["name", "type", "stick"]))
		devices.append("{ \"id\": " + Text.quote(device["id"]) + ", \"kind\": " + Text.quote(device["kind"])
			+ ", \"controls\": [\n" + ",\n".join(controls) + " ] }")
	out.append("\"devices\": [ " + ",\n".join(devices) + " ],\n")
	out.append("\"events\": [\n" + _rows_text(model["events"]))
	if model.has("applied"):
		out.append("],\n\"applied\": [\n" + _rows_text(model["applied"]))
	out.append("]\n}\n")
	return Text.bytes("".join(out))


static func _rows_text(rows: Array) -> String:
	var lines := PackedStringArray()
	lines.resize(rows.size())
	for r in rows.size():
		var row: Array = rows[r]
		lines[r] = "[" + str(row[0]) + "," + str(row[1]) + "," + str(row[2]) + "," + Text.millionths(row[3]) + "]"
	return Text.block(lines)
