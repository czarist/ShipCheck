extends RefCounted
## The performance capture (docs/exporters.md 3.4, docs/performance-budget.md 2): rows `[t, ft, ...metrics]`
## go into a bounded spool, scene markers into two small arrays, and a file is finished before a cap of the
## format and at the end. Written through the canonical writer of E1: the header (and the empty frame list)
## is `performance_budget.gd` `write`, the rows are streamed in between, so the bytes are the writer's bytes
## and the memory held is the spool buffer plus one file of at most 6 MiB, whatever the session length.
##
## Every number is an int. The caller passes the session clock `t` in microseconds (never wall-clock time:
## the file is the same for the same input), the engine's frame time as `ft` in microseconds (`usec`
## converts seconds, one rounding) and the counters as ints.

const Check = preload("res://addons/shipcheck/core/check.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Format = preload("res://addons/shipcheck/core/formats/performance_budget.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Session = preload("res://addons/shipcheck/core/capture/session.gd")
const Spool = preload("res://addons/shipcheck/core/capture/spool.gd")

const BUFFER_ROWS := 4096
const CHUNK_ROWS := 2048
const TAIL := "]\n}\n"
const DRAW_CALLS := "drawCalls"
const MEMORY := "memoryBytes"
const SESSION_SCENE := "session"

var session := Session.new()
var frames_written := 0
var _spool := Spool.new()
var _metrics: Array = []
var _cols := 2
var _kind2 := 0  # what column 2 holds: 1 draw calls, 2 memory (0: none)
var _kind3 := 0
var _scenes: Array = []
var _table := {}
var _labels := {}
var _budget := {}
var _max_frames := Rollover.FRAMES
var _frames := 0
var _bytes := 0
var _marker_t := PackedInt64Array()
var _marker_s := PackedInt64Array()
var _last_t := -1
var _current := -1
var _need_marker := false
var _unmapped := {}


## Seconds as a float to whole microseconds, half up: `floor(seconds * 1000000 + 0.5)`. The one rounding of
## the capture; a negative or non-finite value gives 0, which the row check then drops.
static func usec(seconds: float) -> int:
	if not is_finite(seconds) or seconds < 0.0 or seconds > 9.0e9:
		return 0
	return int(floor(seconds * 1000000.0 + 0.5))


## Starts a capture. Besides the keys of `Session.begin`: `metrics` (any of "drawCalls", "memoryBytes", the
## ones the engine gives), `scenes` (scene path -> scene id; none: the whole session is the scene
## "session"), `budget` (the developer's table, copied as given), `name`, `engine`, `hardware` (labels:
## cleaned, and left out when empty) and `max_frames` (rows per file, 1 to 225000). Returns the problems.
func start(config: Dictionary) -> Array:
	var problems := session.begin(config, Rollover.SEGMENTS["performance_budget"])
	if not problems.is_empty():
		return problems
	var wanted = config.get("max_frames", Rollover.FRAMES)
	if typeof(wanted) != TYPE_INT or wanted < 1 or wanted > Rollover.FRAMES:
		return _refuse([{"code": "exporter.config_invalid", "key": "max_frames"}])
	_max_frames = wanted
	problems = _declare(config)
	if problems.is_empty():
		problems = Exporter.encode("performance_budget", _header([[0, 0]] if _scenes.size() > 1 else []))["problems"]
	if not problems.is_empty():
		return _refuse(problems)
	# E60: the game keeps its tables and may change them; from here on only the capture's own copies are read.
	_metrics = _metrics.duplicate(true)
	_table = _table.duplicate(true)
	_budget = _budget.duplicate(true)
	frames_written = 0
	_last_t = -1
	_current = -1
	_unmapped = {}
	_begin_segment(false)
	if _spool.failed:
		return _refuse([{"code": "exporter.spool_failed", "step": "open", "error": _spool.error}])
	return []


func _refuse(problems: Array) -> Array:
	session.state = Session.IDLE
	return problems


## The metrics, scenes, labels and budget of the config; returns the problems (a value of the wrong type).
func _declare(config: Dictionary) -> Array:
	var metrics = config.get("metrics", [])
	var table = config.get("scenes", {})
	var budget = config.get("budget", {})
	if typeof(metrics) != TYPE_ARRAY:
		return [{"code": "exporter.config_invalid", "key": "metrics"}]
	if typeof(table) != TYPE_DICTIONARY:
		return [{"code": "exporter.config_invalid", "key": "scenes"}]
	if typeof(budget) != TYPE_DICTIONARY:
		return [{"code": "exporter.config_invalid", "key": "budget"}]
	_metrics = metrics
	_table = table
	_budget = budget
	_cols = 2 + _metrics.size()
	_kind2 = _kind(0)
	_kind3 = _kind(1)
	_scenes = []
	for path in _table:
		var id = _table[path]
		if typeof(path) != TYPE_STRING or typeof(id) != TYPE_STRING or not Check.matches(Format.ID, id):
			return [{"code": "exporter.scene_id_invalid", "scene": str(id).left(64)}]
		if not _scenes.has(id):
			_scenes.append(id)
	if _scenes.is_empty():
		_scenes = [SESSION_SCENE]
	_labels = {}
	for key in ["name", "engine", "hardware"]:
		var text := Check.clean_label(str(config.get(key, "")))
		if text != "":
			_labels[key] = text
	return []


func _kind(index: int) -> int:
	if _metrics.size() <= index:
		return 0
	return 1 if _metrics[index] == DRAW_CALLS else 2


## The model of a file without its frames; `markers` are [t, scene index] rows.
func _header(markers: Array) -> Dictionary:
	var model := {"scenes": _scenes, "frames": []}
	if session.signature != "":
		model[Check.EXPORTER_MEMBER] = session.signature
	if not _labels.is_empty():
		model["capture"] = _labels
	if not _metrics.is_empty():
		model["metrics"] = _metrics
	if not _budget.is_empty():
		model["budget"] = _budget
	if _scenes.size() > 1:
		model["markers"] = markers
	return model


func _begin_segment(continued: bool) -> void:
	_frames = 0
	_bytes = 0
	_marker_t.clear()
	_marker_s.clear()
	_spool.open(session.spool_path("perf"), _cols, BUFFER_ROWS)
	_need_marker = continued and _current >= 0 and _scenes.size() > 1


## The scene `path` (its table entry) is running from `t`. A path that is not in the table is not a
## marker: its frames stay under the previous one, and that is said once (`exporter.scene_unmapped`).
func scene(t: int, path: String) -> bool:
	if session.state != Session.RUNNING:
		return false
	if not _table.has(path):
		if not _unmapped.has(path):
			_unmapped[path] = true
			session.note("exporter.scene_unmapped", "scene", path.left(120))
		return false
	var index := _scenes.find(_table[path])
	if _scenes.size() == 1:
		_current = index
		return true
	var count := _marker_t.size()
	if t < 0 or t > Check.MAX_SAFE or (count > 0 and t < _marker_t[count - 1]):
		session.note("exporter.marker_dropped", "reason", "time_order")
		return false
	if count >= Format.MAX_MARKERS:
		session.note("exporter.marker_dropped", "reason", "limit")
		return false
	_marker_t.append(t)
	_marker_s.append(index)
	_current = index
	_need_marker = false
	return true


## One frame: `t` its start and `ft` its duration in microseconds, `draw_calls` and `memory` the counters
## (only the ones named in `metrics` are kept). A row the format would refuse is dropped and counted
## (`exporter.frame_dropped`), never edited. Returns whether the row was taken.
func frame(t: int, ft: int, draw_calls: int, memory: int) -> bool:
	if session.state != Session.RUNNING:
		session.ignored += 1
		return false
	var v2 := draw_calls if _kind2 == 1 else memory
	var v3 := draw_calls if _kind3 == 1 else memory
	var reason := _refused(t, ft, v2, v3)
	if reason != "":
		session.note("exporter.frame_dropped", "reason", reason)
		return false
	if _frames > 0 and Rollover.perf_full(_frames, _bytes, _marker_t.size(), _max_frames):
		if not _roll():
			session.ignored += 1
			return false
	if _need_marker:
		_marker_t.append(t)
		_marker_s.append(_current)
		_need_marker = false
	if not _spool.put(t, ft, v2, v3):
		session.fail({"code": "exporter.spool_failed", "step": "write", "error": _spool.error})
		_spool.discard()
		return false
	_bytes += Rollover.digits(t) + Rollover.digits(ft) + _cols + 3
	if _cols > 2:
		_bytes += Rollover.digits(v2)
	if _cols > 3:
		_bytes += Rollover.digits(v3)
	_frames += 1
	frames_written += 1
	_last_t = t
	return true


## The reason a row would be refused, "" when it is fine.
func _refused(t: int, ft: int, v2: int, v3: int) -> String:
	if t < 0 or t > Check.MAX_SAFE:
		return "time_range"
	if t <= _last_t:
		return "time_order"
	if ft < 1 or ft > Format.MAX_FT:
		return "frame_time"
	if _kind2 != 0 and (v2 < 0 or v2 > Format.METRICS[_metrics[0]]):
		return "metric_range"
	if _kind3 != 0 and (v3 < 0 or v3 > Format.METRICS[_metrics[1]]):
		return "metric_range"
	return ""


## Finishes the file and starts the next one; false when the cap of files is reached or a write failed.
func _roll() -> bool:
	_finish()
	if session.state != Session.RUNNING:
		return false
	if not session.may_write():
		session.exhaust()
		return false
	_begin_segment(true)
	if _spool.failed:
		session.fail({"code": "exporter.spool_failed", "step": "open", "error": _spool.error})
		return false
	return true


## Ends the capture: the last file is written (a capture with no frame writes none) and the summary is
## returned. Safe to call twice and when nothing runs.
func stop() -> Dictionary:
	if session.state == Session.RUNNING:
		_finish()
		if session.state == Session.RUNNING:
			session.state = Session.STOPPED
	return session.summary()


## Writes the current segment (header from the canonical writer, rows from the spool) and deletes the spool.
func _finish() -> void:
	if _frames == 0:
		_spool.discard()
		session.note("exporter.segment_empty")
		return
	if _scenes.size() > 1 and _marker_t.is_empty():
		# The format needs a marker in a file of two or more scenes (docs/performance-budget.md 2.4): frames
		# before the first marker are written (unscoped), but a file with none cannot be. Counted, not silent.
		session.note("exporter.frame_dropped", "reason", "no_scene", _frames)
		frames_written -= _frames
		_spool.discard()
		return
	var markers := []
	for m in _marker_t.size():
		markers.append([_marker_t[m], _marker_s[m]])
	var encoded := Exporter.encode("performance_budget", _header(markers))
	if not encoded["ok"] or not _spool.rewind():
		var problem := {"code": "exporter.spool_failed", "step": "read", "error": _spool.error}
		if not encoded["ok"]:
			problem = encoded["problems"][0]
		session.fail(problem)
		_spool.discard()
		return
	var head: PackedByteArray = encoded["bytes"]
	var out := head.slice(0, head.size() - TAIL.length())
	var left := _frames
	while left > 0:
		var rows := _spool.chunk(mini(CHUNK_ROWS, left))
		var count := rows.size() / _cols
		if count == 0:
			break
		out.append_array(_text(rows, count).to_utf8_buffer())
		left -= count
		if left > 0:
			out.append_array(",\n".to_utf8_buffer())
	out.append_array(("\n" + TAIL).to_utf8_buffer())
	_spool.discard()
	if left > 0:
		session.fail({"code": "exporter.spool_failed", "step": "short", "error": 0})
		return
	var result := session.write_series(Format.SUFFIX, out)
	if not result["ok"]:
		session.fail_all(result["problems"])
		return
	session.files.append(result["path"])


## The rows of one chunk as `[t,ft,...]` lines joined with ",\n".
func _text(rows: PackedInt64Array, count: int) -> String:
	var lines := PackedStringArray()
	lines.resize(count)
	for r in count:
		var at := r * _cols
		var line := "[" + str(rows[at]) + "," + str(rows[at + 1])
		for c in range(2, _cols):
			line += "," + str(rows[at + c])
		lines[r] = line + "]"
	return ",\n".join(lines)
