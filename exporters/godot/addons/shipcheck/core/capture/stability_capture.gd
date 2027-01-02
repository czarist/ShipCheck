extends RefCounted
## The session stability capture (docs/exporters.md 3.7, docs/session-stability.md 2 and 8.2): a timer reads
## the counters the developer declared and each reading is one sample `[t, v]` of a resource, `t` in
## milliseconds of the session clock and `v` an int in the declared unit. Samples go into one bounded spool
## per resource; a file is finished before a cap of the format and at the end. The header and the layout come
## from the canonical writer of E1 (the document with empty sample lists, split where each list sits), the
## rows are streamed in between, so the bytes are the writer's bytes and the memory held is the buffers plus
## one file of at most 6 MiB, whatever the session length.
##
## Time is never read here: the caller passes `t` (a test, a synthetic clock; the node, the engine's clock),
## so no wall-clock value can reach a file.

const Check = preload("res://addons/shipcheck/core/check.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Format = preload("res://addons/shipcheck/core/formats/session_stability.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Session = preload("res://addons/shipcheck/core/capture/session.gd")
const Spool = preload("res://addons/shipcheck/core/capture/spool.gd")

const BUFFER_ROWS := 1024
const CHUNK_ROWS := 2048
const KIND_PREFIX := "stab_"
const LIST := "\"samples\": [\n"
const EMPTY_LIST := "\"samples\": [\n]}"
const DEFAULT_INTERVAL_MS := 1000

var session := Session.new()
var samples_written := 0
var _resources: Array = []
var _spools: Array = []
var _open_error := FAILED  # the error of the spool that could not be opened, kept past the discard
var _counts := PackedInt64Array()
var _last := PackedInt64Array()
var _labels := {}
var _warmup = null
var _continued := false
var _head := 0
var _bytes := 0
var _file_samples := 0
var _max_own := Rollover.RESOURCE_SAMPLES
var _max_file := Rollover.FILE_SAMPLES
var _interval := DEFAULT_INTERVAL_MS
var _next_due := 0


## Starts a capture. Besides the keys of `Session.begin`: `resources` (the format's `id`, `kind`, `unit` and
## optional `maxGrowthPerMinute`, 1 to 16), `warmup_ms` (the game's own warm-up, left out when not given; a
## continuation file always declares 0), `name`, `engine`, `build` (labels: cleaned, left out when empty),
## `interval_ms` (the timer, 100 to 60000, default 1000), `max_samples` (per resource, 1 to 45000) and
## `max_file_samples` (1 to 180000). Returns the problems.
func start(config: Dictionary) -> Array:
	var problems := session.begin(config, Rollover.SEGMENTS["session_stability"])
	if not problems.is_empty():
		return problems
	problems = _declare(config)
	var head := {}
	if problems.is_empty():
		head = Exporter.encode("session_stability", _header(false))
		problems = head["problems"]
	if not problems.is_empty():
		return _refuse(problems)
	# E60: the game keeps its resources and may change them; the arrays below and every file follow the copy.
	_resources = _resources.duplicate(true)
	_head = head["bytes"].size()
	samples_written = 0
	_next_due = 0
	_last = PackedInt64Array()
	_last.resize(_resources.size())
	_last.fill(-1)
	if not _begin_segment(false):
		return _refuse([{"code": "exporter.spool_failed", "step": "open", "error": _spool_error()}])
	return []


func _refuse(problems: Array) -> Array:
	session.state = Session.IDLE
	return problems


func _declare(config: Dictionary) -> Array:
	var resources = config.get("resources", [])
	if typeof(resources) != TYPE_ARRAY:
		return [{"code": "exporter.config_invalid", "key": "resources"}]
	for key in [["interval_ms", DEFAULT_INTERVAL_MS, 100, 60000], ["max_samples", Rollover.RESOURCE_SAMPLES, 1, Rollover.RESOURCE_SAMPLES], ["max_file_samples", Rollover.FILE_SAMPLES, 1, Rollover.FILE_SAMPLES]]:
		var value = config.get(key[0], key[1])
		if typeof(value) != TYPE_INT or value < key[2] or value > key[3]:
			return [{"code": "exporter.config_invalid", "key": key[0]}]
	_interval = config.get("interval_ms", DEFAULT_INTERVAL_MS)
	_max_own = config.get("max_samples", Rollover.RESOURCE_SAMPLES)
	_max_file = config.get("max_file_samples", Rollover.FILE_SAMPLES)
	_warmup = config.get("warmup_ms")
	_resources = resources
	_labels = {}
	for key in ["name", "engine", "build"]:
		var text := Check.clean_label(str(config.get(key, "")))
		if text != "":
			_labels[key] = text
	return []


## The model of a file without its samples; a continuation declares a warm-up of 0.
func _header(continued: bool) -> Dictionary:
	var resources := []
	for resource in _resources:
		var item: Dictionary = resource.duplicate()
		item["samples"] = []
		resources.append(item)
	var model := {"resources": resources}
	if session.signature != "":
		model[Check.EXPORTER_MEMBER] = session.signature
	var labels := _labels.duplicate()
	if continued:
		labels["warmupMs"] = 0
	elif _warmup != null:
		labels["warmupMs"] = _warmup
	if not labels.is_empty():
		model["session"] = labels
	return model


## Opens the spools of a file; false (with every spool of it deleted) when one cannot be created.
func _begin_segment(continued: bool) -> bool:
	_continued = continued
	_bytes = 0
	_file_samples = 0
	_counts = PackedInt64Array()
	_counts.resize(_resources.size())
	_spools = []
	for resource in _resources:
		var spool := Spool.new()
		_spools.append(spool)
		if not spool.open(session.spool_path(KIND_PREFIX + resource["id"]), 2, BUFFER_ROWS):
			_open_error = spool.error  # kept: the discard below empties the list that `_spool_error` would read
			_discard_spools()
			return false
	return true


func _discard_spools() -> void:
	for spool in _spools:
		spool.discard()
	_spools = []


func _spool_error() -> int:
	for spool in _spools:
		if spool.failed:
			return spool.error
	return _open_error


## True once per interval (the first call always): the caller reads the counters and calls `sample` for each.
## The timer never catches up: a stall of the game gives one sample, not a burst.
func tick_due(t: int) -> bool:
	if session.state != Session.RUNNING or t < _next_due:
		return false
	_next_due = t + _interval
	return true


## One reading of resource `index` (its position in `resources`): `t` in milliseconds, `v` in the declared
## unit. A row the format would refuse is dropped and counted (`exporter.sample_dropped`), never edited.
## Returns whether the row was taken.
func sample(index: int, t: int, v: int) -> bool:
	if session.state != Session.RUNNING:
		session.ignored += 1
		return false
	var reason := _refused(index, t, v)
	if reason != "":
		session.note("exporter.sample_dropped", "reason", reason)
		return false
	if Rollover.stability_full(_counts[index], _file_samples, _bytes, _head, _max_own, _max_file):
		if not _roll():
			session.ignored += 1
			return false
	if not _spools[index].put(t, v, 0, 0):
		session.fail({"code": "exporter.spool_failed", "step": "write", "error": _spools[index].error})
		_discard_spools()
		return false
	_bytes += Rollover.digits(t) + Rollover.digits(v) + 5
	_counts[index] += 1
	_file_samples += 1
	samples_written += 1
	_last[index] = t
	return true


## The reason a sample would be refused, "" when it is fine. Times of one resource strictly increase.
func _refused(index: int, t: int, v: int) -> String:
	if index < 0 or index >= _resources.size():
		return "unknown_resource"
	if t < 0 or t > Format.MAX_T:
		return "time_range"
	if t <= _last[index]:
		return "time_order"
	if v < 0 or v > Check.MAX_SAFE:
		return "value_range"
	return ""


## Finishes the file and starts the next one; false when the cap of files is reached or a write failed.
func _roll() -> bool:
	_finish()
	if session.state != Session.RUNNING:
		return false
	if not session.may_write():
		session.exhaust()
		return false
	if not _begin_segment(true):
		session.fail({"code": "exporter.spool_failed", "step": "open", "error": _spool_error()})
		return false
	return true


## Ends the capture: the last file is written (a capture with no sample writes none) and the summary is
## returned. Safe to call twice and when nothing runs.
func stop() -> Dictionary:
	if session.state == Session.RUNNING:
		_finish()
		if session.state == Session.RUNNING:
			session.state = Session.STOPPED
	return session.summary()


## Writes the current file (header and layout from the canonical writer, samples from the spools).
func _finish() -> void:
	if _file_samples == 0:
		_discard_spools()
		session.note("exporter.segment_empty")
		return
	var encoded := Exporter.encode("session_stability", _header(_continued))
	var pieces := PackedStringArray()
	if encoded["ok"]:
		pieces = encoded["bytes"].get_string_from_utf8().split(EMPTY_LIST)
	if not encoded["ok"] or pieces.size() != _resources.size() + 1:
		session.fail(encoded["problems"][0] if not encoded["ok"] else {"code": "exporter.spool_failed", "step": "layout", "error": 0})
		_discard_spools()
		return
	var out := PackedByteArray()
	for r in _resources.size():
		out.append_array((pieces[r] + LIST).to_utf8_buffer())
		if not _stream(out, r):
			session.fail({"code": "exporter.spool_failed", "step": "read", "error": _spools[r].error})
			_discard_spools()
			return
		out.append_array(("\n]}" if _counts[r] > 0 else "]}").to_utf8_buffer())
	out.append_array(pieces[_resources.size()].to_utf8_buffer())
	_discard_spools()
	var result := session.write_series(Format.SUFFIX, out)
	if not result["ok"]:
		session.fail_all(result["problems"])
		return
	session.files.append(result["path"])


## Appends the rows of resource `r` as `[t,v]` lines joined with ",\n"; false when the spool cannot be read.
func _stream(out: PackedByteArray, r: int) -> bool:
	var left: int = _counts[r]
	if left == 0:
		return true
	if not _spools[r].rewind():
		return false
	while left > 0:
		var rows: PackedInt64Array = _spools[r].chunk(mini(CHUNK_ROWS, left))
		var count := rows.size() / 2
		if count == 0:
			return false
		var lines := PackedStringArray()
		lines.resize(count)
		for i in count:
			lines[i] = "[" + str(rows[i * 2]) + "," + str(rows[i * 2 + 1]) + "]"
		out.append_array(",\n".join(lines).to_utf8_buffer())
		left -= count
		if left > 0:
			out.append_array(",\n".to_utf8_buffer())
	return true
