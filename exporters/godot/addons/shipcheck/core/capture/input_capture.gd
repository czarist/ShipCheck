extends RefCounted
## The input sequence recording (docs/exporters.md 3.5, docs/input-sequence.md 3 and 8.2): rows `[t, d, c, v]`
## of the raw input go into `events` and, for the controls the developer mapped, the value the game used
## into `applied`; `t` in microseconds of the session clock, `v` an int count of millionths. Each array has a
## bounded spool; a file is finished before a cap of the format (450000 rows of 500000, or 6 MiB) and at the
## end, and each file stands alone: its header repeats the devices and controls, and it starts with one row
## per control with the value in force (and per mapped control for `applied`), so a resting stick is
## evidence of rest. Rows are written on a change only. Written through the canonical writer of E1: the
## document with empty arrays is split where `events` begins, so the bytes are the writer's bytes.
##
## Time is never read here: the caller passes `t`, so no wall-clock value can reach a file. A control holds
## the value 0 until its first row (a key held when the session starts shows as released until it changes).

const Check = preload("res://addons/shipcheck/core/check.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Format = preload("res://addons/shipcheck/core/formats/input_sequence.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Session = preload("res://addons/shipcheck/core/capture/session.gd")
const Spool = preload("res://addons/shipcheck/core/capture/spool.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")

const BUFFER_ROWS := 4096
const CHUNK_ROWS := 2048
const KIND_EVENTS := "input_ev"
const KIND_APPLIED := "input_ap"
const EVENTS := "\"events\": [\n"
const APPLIED := "],\n\"applied\": [\n"
const TAIL := "]\n}\n"

var session := Session.new()
var rows_written := 0
var unchanged := 0
var _devices: Array = []
var _device_of := PackedInt32Array()
var _control_of := PackedInt32Array()
var _first := PackedInt32Array()
var _types: Array = []
var _mapped := PackedByteArray()
var _raw := PackedInt64Array()
var _used := PackedInt64Array()
var _labels := {}
var _has_applied := false
var _events := Spool.new()
var _applied := Spool.new()
var _last_events := -1
var _last_applied := -1
var _rows := 0
var _bytes := 0
var _head := 0
var _max_rows := Rollover.INPUT_ROWS
var _begun := false


## Starts a capture. Besides the keys of `Session.begin`: `devices` (the format's devices, 1 to 8), `applied`
## (a list of `[device index, control index]` pairs that have an `applied` series; none: no `applied` member),
## `name` and `profile` (labels: cleaned, left out when empty) and `max_rows` (1 to 450000). Returns the problems.
func start(config: Dictionary) -> Array:
	var problems := session.begin(config, Rollover.SEGMENTS["input_sequence"])
	if not problems.is_empty():
		return problems
	problems = _declare(config)
	var head := {}
	if problems.is_empty():
		head = Exporter.encode("input_sequence", _header())
		problems = head["problems"]
	if not problems.is_empty():
		return _refuse(problems)
	# E60: the game keeps its devices and may change them; every file repeats the capture's own copy.
	_devices = _devices.duplicate(true)
	_head = head["bytes"].size()
	rows_written = 0
	unchanged = 0
	_last_events = -1
	_last_applied = -1
	_begun = false
	if not _begin_segment():
		return _refuse([{"code": "exporter.spool_failed", "step": "open", "error": _open_error()}])
	return []


func _refuse(problems: Array) -> Array:
	session.state = Session.IDLE
	return problems


func _declare(config: Dictionary) -> Array:
	var devices = config.get("devices", [])
	var pairs = config.get("applied", [])
	var wanted = config.get("max_rows", Rollover.INPUT_ROWS)
	if typeof(devices) != TYPE_ARRAY:
		return [{"code": "exporter.config_invalid", "key": "devices"}]
	if typeof(pairs) != TYPE_ARRAY:
		return [{"code": "exporter.config_invalid", "key": "applied"}]
	if typeof(wanted) != TYPE_INT or wanted < 1 or wanted > Rollover.INPUT_ROWS:
		return [{"code": "exporter.config_invalid", "key": "max_rows"}]
	_max_rows = wanted
	_devices = devices
	_device_of = PackedInt32Array()
	_control_of = PackedInt32Array()
	_first = PackedInt32Array()
	_types = []
	for d in devices.size():
		var device = devices[d]
		if typeof(device) != TYPE_DICTIONARY or typeof(device.get("controls")) != TYPE_ARRAY:
			return [{"code": "exporter.config_invalid", "key": "devices"}]
		_first.append(_device_of.size())
		for c in device["controls"].size():
			var control = device["controls"][c]
			if typeof(control) != TYPE_DICTIONARY or typeof(control.get("type")) != TYPE_STRING:
				return [{"code": "exporter.config_invalid", "key": "devices"}]
			_device_of.append(d)
			_control_of.append(c)
			_types.append(control["type"])
	var total := _device_of.size()
	_raw = PackedInt64Array()
	_raw.resize(total)
	_used = PackedInt64Array()
	_used.resize(total)
	_mapped = PackedByteArray()
	_mapped.resize(total)
	for pair in pairs:
		var k := _index(pair[0], pair[1]) if typeof(pair) == TYPE_ARRAY and pair.size() == 2 and typeof(pair[0]) == TYPE_INT and typeof(pair[1]) == TYPE_INT else -1
		if k < 0:
			return [{"code": "exporter.config_invalid", "key": "applied"}]
		_mapped[k] = 1
	_has_applied = not pairs.is_empty()
	_labels = {}
	for key in ["name", "profile"]:
		var text := Check.clean_label(str(config.get(key, "")))
		if text != "":
			_labels[key] = text
	return []


## The model of a file without its rows.
func _header() -> Dictionary:
	var model := {"devices": _devices, "events": []}
	if _has_applied:
		model["applied"] = []
	if session.signature != "":
		model[Check.EXPORTER_MEMBER] = session.signature
	if not _labels.is_empty():
		model["recording"] = _labels
	return model


## The position of a control in the flat arrays, -1 when the device or the control does not exist.
func _index(d: int, c: int) -> int:
	if d < 0 or d >= _first.size() or c < 0:
		return -1
	var k := _first[d] + c
	if k >= _device_of.size() or _device_of[k] != d:
		return -1
	return k


func _begin_segment() -> bool:
	_rows = 0
	_bytes = 0
	var opened := _events.open(session.spool_path(KIND_EVENTS), 4, BUFFER_ROWS)
	if opened and _has_applied:
		opened = _applied.open(session.spool_path(KIND_APPLIED), 4, BUFFER_ROWS)
	if not opened:
		_discard_spools()
	return opened


func _discard_spools() -> void:
	_events.discard()
	_applied.discard()


func _open_error() -> int:
	return _events.error if _events.failed else _applied.error


## Starts the recording at `t`: one row per control with its value, which is 0 (and for each mapped control
## one `applied` row). Called by the first row when the caller has not; the node calls it at the start.
func begin(t: int) -> bool:
	if session.state != Session.RUNNING or _begun:
		return false
	if t < 0 or t > Check.MAX_SAFE:
		session.note("exporter.event_dropped", "reason", "time_range")
		return false
	_begun = true
	_seed(t)
	return true


## One row per control with the value in force, at `t` or at the last time of its array if that is later.
func _seed(t: int) -> void:
	for k in _device_of.size():
		if not _put(false, maxi(t, _last_events), k, _raw[k]):
			return
		if _mapped[k] == 1 and not _put(true, maxi(t, _last_applied), k, _used[k]):
			return


## One raw row: control `c` of device `d` is at `v` (millionths) from `t`. A row the format would refuse is
## dropped and counted (`exporter.event_dropped`), never edited; a value equal to the one in force is not a
## change and is not written (counted in `unchanged`). Returns whether a row was written.
func event(t: int, d: int, c: int, v: int) -> bool:
	return _take(false, t, d, c, v)


## One row of what the game used, for a control that has an `applied` series.
func applied(t: int, d: int, c: int, v: int) -> bool:
	return _take(true, t, d, c, v)


func _take(is_applied: bool, t: int, d: int, c: int, v: int) -> bool:
	if session.state != Session.RUNNING:
		session.ignored += 1
		return false
	var k := _index(d, c)
	var reason := _refused(is_applied, t, k, v)
	if reason != "":
		session.note("exporter.event_dropped", "reason", reason)
		return false
	if not _begun:
		_begun = true
		_seed(t)
		if session.state != Session.RUNNING:
			return false
	if v == (_used[k] if is_applied else _raw[k]):
		unchanged += 1
		return false
	if Rollover.input_full(_rows, _bytes, _head, _max_rows):
		if not _roll(t):
			session.ignored += 1
			return false
	return _put(is_applied, t, k, v)


## The reason a row would be refused, "" when it is fine. Times of one array never go back; equal ones are legal.
func _refused(is_applied: bool, t: int, k: int, v: int) -> String:
	if k < 0:
		return "unknown_control"
	if is_applied and _mapped[k] == 0:
		return "not_mapped"
	if t < 0 or t > Check.MAX_SAFE:
		return "time_range"
	if t < (_last_applied if is_applied else _last_events):
		return "time_order"
	var type: String = _types[k]
	var low := -Format.ONE if type == "axis" else 0
	if v < low or v > Format.ONE or (type == "button" and v != 0 and v != Format.ONE):
		return "value_range"
	return ""


## Writes one row into the spool of its array and takes it into the state; false when the spool failed.
func _put(is_applied: bool, t: int, k: int, v: int) -> bool:
	var spool: Spool = _applied if is_applied else _events
	if not spool.put(t, _device_of[k], _control_of[k], v):
		session.fail({"code": "exporter.spool_failed", "step": "write", "error": spool.error})
		_discard_spools()
		return false
	_bytes += Rollover.digits(t) + Rollover.digits(_device_of[k]) + Rollover.digits(_control_of[k]) + Rollover.decimal_length(v) + 7
	_rows += 1
	rows_written += 1
	if is_applied:
		_used[k] = v
		_last_applied = t
	else:
		_raw[k] = v
		_last_events = t
	return true


## Finishes the file and starts the next one at time `t`, which opens with the values in force. False when
## the cap of files is reached or a write failed.
func _roll(t: int) -> bool:
	_finish()
	if session.state != Session.RUNNING:
		return false
	if not session.may_write():
		session.exhaust()
		return false
	if not _begin_segment():
		session.fail({"code": "exporter.spool_failed", "step": "open", "error": _open_error()})
		return false
	_seed(t)
	return session.state == Session.RUNNING


## Ends the capture: the last file is written (a capture with no row writes none) and the summary is
## returned. Safe to call twice and when nothing runs.
func stop() -> Dictionary:
	if session.state == Session.RUNNING:
		_finish()
		if session.state == Session.RUNNING:
			session.state = Session.STOPPED
	return session.summary()


## Writes the current file: the header from the canonical writer, the rows from the spools.
func _finish() -> void:
	if _rows == 0:
		_discard_spools()
		session.note("exporter.segment_empty")
		return
	var encoded := Exporter.encode("input_sequence", _header())
	var text := ""
	var at := -1
	if encoded["ok"]:
		text = encoded["bytes"].get_string_from_utf8()
		at = text.find(EVENTS)
	if not encoded["ok"] or at < 0:
		session.fail(encoded["problems"][0] if not encoded["ok"] else {"code": "exporter.spool_failed", "step": "layout", "error": 0})
		_discard_spools()
		return
	var out := (text.left(at) + EVENTS).to_utf8_buffer()
	var ok := _stream(out, _events)
	if ok and _has_applied:
		out.append_array(APPLIED.to_utf8_buffer())
		ok = _stream(out, _applied)
	if not ok:
		session.fail({"code": "exporter.spool_failed", "step": "read", "error": 0})
		_discard_spools()
		return
	out.append_array(TAIL.to_utf8_buffer())
	_discard_spools()
	var result := session.write_series(Format.SUFFIX, out)
	if not result["ok"]:
		session.fail_all(result["problems"])
		return
	session.files.append(result["path"])


## Appends the rows of one spool as `[t,d,c,v]` lines, each followed by ",\n" except the last, then "\n".
func _stream(out: PackedByteArray, spool: Spool) -> bool:
	var left := spool.rows
	if left == 0:
		return true
	if not spool.rewind():
		return false
	while left > 0:
		var rows: PackedInt64Array = spool.chunk(mini(CHUNK_ROWS, left))
		var count := rows.size() / 4
		if count == 0:
			return false
		var lines := PackedStringArray()
		lines.resize(count)
		for i in count:
			var at := i * 4
			lines[i] = "[" + str(rows[at]) + "," + str(rows[at + 1]) + "," + str(rows[at + 2]) + "," + Text.millionths(rows[at + 3]) + "]"
		out.append_array(",\n".join(lines).to_utf8_buffer())
		left -= count
		out.append_array((",\n" if left > 0 else "\n").to_utf8_buffer())
	return true
