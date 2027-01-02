extends Reference
## The audio cue log capture (docs/exporters.md 3.6, docs/audio-cues.md 2 and 8.2): the developer declares the
## catalogue (the cues with their `role`, alternatives and direction, and the visual ids); the game reports each
## sound as `cue(t, id, direction)` and each visual event as `visual(t, id, direction)`. Rows `[t, index, d]`
## go into one bounded spool per array (`audioEvents`, `visualEvents`) and each file is written through the
## canonical writer of E1, with the catalogue repeated in every file so that each stands alone.
##
## The exporter never classifies a cue: a cue without a `role` refuses the start (`exporter.cue_role_missing`,
## AC-2). Time is never read here: the caller passes `t` in microseconds of its session clock.
##
## Rollover is chosen, not forced (the backend judges a file alone, so a sound at the end of one file and its
## visual at the start of the next would be reported as uncovered): from about 90% of a cap the file ends at the
## first event that comes after a quiet moment, one longer than the largest window of the catalogue, with no
## sound and no visual inside it, so no sound has an open window across the cut. A file that reaches 100% of a
## cap ends at the next event whatever the gap, and says so (`exporter.rollover_forced`).

const Check = preload("res://addons/shipcheck/core/check.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Format = preload("res://addons/shipcheck/core/formats/audio_cues.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Session = preload("res://addons/shipcheck/core/capture/session.gd")
const Spool = preload("res://addons/shipcheck/core/capture/spool.gd")

const BUFFER_ROWS = 4096
const CHUNK_ROWS = 2048
const KIND_AUDIO = "audio_ev"
const KIND_VISUAL = "audio_vi"
const AUDIO = "\"audioEvents\": [\n"
const VISUAL = "],\n\"visualEvents\": [\n"
const TAIL = "]\n}\n"
## The backend's default window (`shipcheck.audio-cues.window-ms`): a cue with no `windowMs` of its own has it.
const DEFAULT_WINDOW_MS = 200

var session = Session.new()
var _out = PoolByteArray()  # the file under construction: a member, because Godot 3 passes a PoolByteArray by value
var audio_written = 0
var visual_written = 0
var _cues = []
var _visuals = []
var _labels = {}
var _cue_index = {}
var _visual_index = {}
var _directional = PoolByteArray()
var _gap = 0
var _audio = Spool.new()
var _visual = Spool.new()
var _audio_rows = 0
var _visual_rows = 0
var _last_audio = -1
var _last_visual = -1
var _bytes = 0
var _head = 0
var _max_audio = Rollover.AUDIO_EVENTS
var _max_visual = Rollover.VISUAL_EVENTS


## Starts a capture. Besides the keys of `Session.begin`: `cues` (the catalogue, each `{id, role, alternatives,
## directional?, windowMs?}`), `visuals` (the ids), `name`, `build` (labels: cleaned, left out when empty),
## `window_ms` (the backend's default window, 1 to 10000, default 200), `max_audio` and `max_visual` (the caps
## at which a file is forced to end, 1 to 100000 and 1 to 150000). Returns the problems, none when it runs.
func start(config: Dictionary) -> Array:
	var problems = session.begin(config, Rollover.SEGMENTS["audio_cues"])
	if not problems.empty():
		return problems
	problems = _declare(config)
	var head = {}
	if problems.empty():
		head = Exporter.encode("audio_cues", _header())
		problems = head["problems"]
	if not problems.empty():
		session.state = Session.IDLE
		return problems
	# E60: the game keeps its catalogue and may change it; every file repeats the capture's own copy.
	_cues = _cues.duplicate(true)
	_visuals = _visuals.duplicate(true)
	_head = head["bytes"].size()
	audio_written = 0
	visual_written = 0
	_last_audio = -1
	_last_visual = -1
	if not _begin_segment():
		session.state = Session.IDLE
		return [{"code": "exporter.spool_failed", "step": "open", "error": _open_error()}]
	return []


func _declare(config: Dictionary) -> Array:
	var cues = config.get("cues", [])
	var visuals = config.get("visuals", [])
	var window = config.get("window_ms", DEFAULT_WINDOW_MS)
	var most_audio = config.get("max_audio", Rollover.AUDIO_EVENTS)
	var most_visual = config.get("max_visual", Rollover.VISUAL_EVENTS)
	if typeof(cues) != TYPE_ARRAY or cues.empty():
		return [{"code": "exporter.config_invalid", "key": "cues"}]
	if typeof(visuals) != TYPE_ARRAY:
		return [{"code": "exporter.config_invalid", "key": "visuals"}]
	if typeof(window) != TYPE_INT or window < 1 or window > Format.MAX_WINDOW_MS:
		return [{"code": "exporter.config_invalid", "key": "window_ms"}]
	if typeof(most_audio) != TYPE_INT or most_audio < 1 or most_audio > Rollover.AUDIO_EVENTS:
		return [{"code": "exporter.config_invalid", "key": "max_audio"}]
	if typeof(most_visual) != TYPE_INT or most_visual < 1 or most_visual > Rollover.VISUAL_EVENTS:
		return [{"code": "exporter.config_invalid", "key": "max_visual"}]
	_cue_index = {}
	_directional = PoolByteArray()
	_gap = window
	for i in cues.size():
		var cue = cues[i]
		if typeof(cue) != TYPE_DICTIONARY:
			return [{"code": "exporter.config_invalid", "key": "cues"}]
		if not cue.has("role"):
			return [{"code": "exporter.cue_role_missing", "cue": str(cue.get("id", "")).left(64)}]
		if typeof(cue.get("id")) == TYPE_STRING and not _cue_index.has(cue["id"]):
			_cue_index[cue["id"]] = i
		_directional.append(1 if cue.get("directional", false) == true else 0)
		if typeof(cue.get("windowMs")) == TYPE_INT and cue["windowMs"] > _gap:
			_gap = cue["windowMs"]
	_visual_index = {}
	for i in visuals.size():
		if typeof(visuals[i]) == TYPE_STRING and not _visual_index.has(visuals[i]):
			_visual_index[visuals[i]] = i
	_gap *= 1000
	_cues = cues
	_visuals = visuals
	_max_audio = most_audio
	_max_visual = most_visual
	_labels = {}
	for key in ["name", "engine", "build"]:
		var text = Check.clean_label(str(config.get(key, "")))
		if text != "":
			_labels[key] = text
	return []


## The model of a file without its rows.
func _header() -> Dictionary:
	var model = {"cues": _cues, "visuals": _visuals, "audioEvents": [], "visualEvents": []}
	if session.signature != "":
		model[Check.EXPORTER_MEMBER] = session.signature
	if not _labels.empty():
		model["log"] = _labels
	return model


func _begin_segment() -> bool:
	_audio_rows = 0
	_visual_rows = 0
	_bytes = 0
	var opened = _audio.open(session.spool_path(KIND_AUDIO), 3, BUFFER_ROWS)
	if opened:
		opened = _visual.open(session.spool_path(KIND_VISUAL), 3, BUFFER_ROWS)
	if not opened:
		_discard_spools()
	return opened


func _discard_spools() -> void:
	_audio.discard()
	_visual.discard()


func _open_error() -> int:
	return _audio.error if _audio.failed else _visual.error


## The sound of the cue `id` started at `t` (microseconds) and came from `direction` (0 to 8). A row the format
## would refuse is dropped and counted, never edited: an id that is not declared, a time out of range or back, a
## direction out of range (`exporter.cue_event_dropped`), and a direction that disagrees with the catalogue, a
## directional cue with 0 or any other cue with a sector (`exporter.direction_mismatch`). Returns whether a row was written.
func cue(t: int, id: String, direction: int = 0) -> bool:
	return _take(false, t, id, direction)


## The visual event `id` started at `t`, conveying `direction` (0 when it says nothing about direction).
func visual(t: int, id: String, direction: int = 0) -> bool:
	return _take(true, t, id, direction)


func _take(is_visual: bool, t: int, id: String, direction: int) -> bool:
	if session.state != Session.RUNNING:
		session.ignored += 1
		return false
	var k = (_visual_index if is_visual else _cue_index).get(id, -1)
	var reason = _refused(is_visual, t, k, direction)
	if reason != "":
		session.note("exporter.cue_event_dropped", "reason", reason)
		return false
	if not is_visual and (direction > 0) != (_directional[k] == 1):
		session.note("exporter.direction_mismatch", "cue", id)
		return false
	if _audio_rows + _visual_rows > 0 and not _make_room(is_visual, t):
		session.ignored += 1
		return false
	return _put(is_visual, t, k, direction)


## The reason a row would be refused, "" when it is fine. The times of one array never go back; equal ones are legal.
func _refused(is_visual: bool, t: int, k: int, direction: int) -> String:
	if k < 0:
		return "unknown_visual" if is_visual else "unknown_cue"
	if t < 0 or t > Check.MAX_SAFE:
		return "time_range"
	if t < (_last_visual if is_visual else _last_audio):
		return "time_order"
	if direction < 0 or direction > Format.SECTORS:
		return "direction_range"
	return ""


## Ends the file and starts the next when the row at `t` must not go into this one. False when the cap of files is
## reached or a write failed (the row is then counted as ignored).
func _make_room(is_visual: bool, t: int) -> bool:
	var forced = Rollover.audio_hard(is_visual, _audio_rows, _visual_rows, _bytes, _head, _max_audio, _max_visual)
	var latest = _last_audio if _last_audio > _last_visual else _last_visual
	var quiet = t - latest > _gap
	if forced == "" and not (quiet and Rollover.audio_soft(_audio_rows, _visual_rows, _bytes, _head, _max_audio, _max_visual)):
		return true
	if not _roll():
		return false
	if forced != "" and not quiet:
		session.note("exporter.rollover_forced", "reason", forced)
	return true


## Writes one row into the spool of its array and takes it into the state; false when the spool failed.
func _put(is_visual: bool, t: int, k: int, direction: int) -> bool:
	var spool = _visual if is_visual else _audio
	if not spool.put(t, k, direction, 0):
		session.fail({"code": "exporter.spool_failed", "step": "write", "error": spool.error})
		_discard_spools()
		return false
	_bytes += Rollover.digits(t) + Rollover.digits(k) + Rollover.digits(direction) + 6
	if is_visual:
		_visual_rows += 1
		visual_written += 1
		_last_visual = t
	else:
		_audio_rows += 1
		audio_written += 1
		_last_audio = t
	return true


## Finishes the file and starts the next one. False when the cap of files is reached or a write failed.
func _roll() -> bool:
	_finish()
	if session.state != Session.RUNNING:
		return false
	if not session.may_write():
		session.exhaust()
		return false
	if not _begin_segment():
		session.fail({"code": "exporter.spool_failed", "step": "open", "error": _open_error()})
		return false
	return true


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
	if _audio_rows + _visual_rows == 0:
		_discard_spools()
		session.note("exporter.segment_empty")
		return
	var encoded = Exporter.encode("audio_cues", _header())
	var text = ""
	var at = -1
	if encoded["ok"]:
		text = encoded["bytes"].get_string_from_utf8()
		at = text.find(AUDIO)
	if not encoded["ok"] or at < 0:
		session.fail(encoded["problems"][0] if not encoded["ok"] else {"code": "exporter.spool_failed", "step": "layout", "error": 0})
		_discard_spools()
		return
	_out = (text.left(at) + AUDIO).to_utf8()
	var ok = _stream(_audio, _audio_rows)
	if ok:
		_out.append_array(VISUAL.to_utf8())
		ok = _stream(_visual, _visual_rows)
	if not ok:
		session.fail({"code": "exporter.spool_failed", "step": "read", "error": 0})
		_discard_spools()
		return
	_out.append_array(TAIL.to_utf8())
	_discard_spools()
	var result = session.write_series(Format.SUFFIX, _out)
	_out = PoolByteArray()
	if not result["ok"]:
		session.fail_all(result["problems"])
		return
	session.files.append(result["path"])


## Appends the `count` rows of one spool as `[t,i,d]` lines, each followed by ",\n" except the last, then "\n".
func _stream(spool: Spool, count: int) -> bool:
	var left = count
	if left == 0:
		return true
	if not spool.rewind():
		return false
	while left > 0:
		var rows = spool.chunk(CHUNK_ROWS if left > CHUNK_ROWS else left)
		var got = rows.size() / 3
		if got == 0:
			return false
		var lines = PoolStringArray()
		lines.resize(got)
		for i in got:
			lines[i] = "[" + str(rows[i * 3]) + "," + str(rows[i * 3 + 1]) + "," + str(rows[i * 3 + 2]) + "]"
		_out.append_array(PoolStringArray(lines).join(",\n").to_utf8())
		left -= got
		_out.append_array((",\n" if left > 0 else "\n").to_utf8())
	return true
