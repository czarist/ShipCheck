extends Reference
## The state every runtime capture shares (docs/exporters.md 4.3): the start rules, the destination, the
## files written so far, the segment cap (EX-14) and the counted notes. A capture holds one. Time is never
## read here: every call that has a time takes it from the caller, so a test drives a synthetic clock and
## no wall-clock value can reach a file.

const Check = preload("res://addons/shipcheck/core/check.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const Sink = preload("res://addons/shipcheck/core/sink.gd")
const Spool = preload("res://addons/shipcheck/core/capture/spool.gd")

const IDLE = "idle"
const RUNNING = "running"
const STOPPED = "stopped"
const EXHAUSTED = "exhausted"
const FAILED = "failed"
const STALE = "^[A-Za-z0-9_-]{1,64}\\.[a-z0-9_]{1,48}\\.shipcheck-spool\\z"

var state = IDLE
var folder = ""
var stem = ""
var signature = ""
var max_segments = 0
var files = []
var ignored = 0
var _notes = {}


## Checks the request and the destination. Config keys: `requested`, `debug_build`, `allow_release`,
## `folder` (an absolute, existing folder), `stem`, `max_segments` (optional), `signature` (optional:
## the `x-exporter` label, "" for none) and `discard_stale` (optional, default true; false for the second
## and later capture of one start in a folder, whose first capture has live spool files there). Returns the
## problems, none when the session may run.
func begin(config: Dictionary, default_segments: int) -> Array:
	if state == RUNNING:
		return [{"code": "exporter.capture_already_running"}]
	var problems = Guard.decide(config.get("requested", false), config.get("debug_build", false), config.get("allow_release", false))
	if not problems.empty():
		return problems
	folder = config.get("folder", "")
	stem = config.get("stem", "")
	if not folder.is_abs_path() or not Directory.new().dir_exists(folder):
		return [{"code": "exporter.destination_missing", "folder": folder}]
	if not Check.matches(Sink.STEM, stem):
		return [{"code": "exporter.name_invalid", "stem": stem, "suffix": ""}]
	max_segments = config.get("max_segments", default_segments)
	if max_segments < 1 or max_segments > Sink.MAX_SERIAL:
		return [{"code": "exporter.config_invalid", "key": "max_segments"}]
	signature = config.get("signature", Exporter.signature())
	if signature != "" and not Check.printable(signature):
		return [{"code": "exporter.config_invalid", "key": "signature"}]
	files = []
	ignored = 0
	_notes = {}
	if config.get("discard_stale", true):
		_discard_stale()
	state = RUNNING
	return []


## The documented rule for what a killed process leaves: every spool file of ours in the capture folder is
## deleted at the next start, and said (`exporter.spool_discarded`). One capture runs per folder at a time.
func _discard_stale() -> void:
	var dir = Directory.new()
	if dir.open(folder) != OK:
		return
	var stale = []
	dir.list_dir_begin(true, true)
	var name = dir.get_next()
	while name != "":
		if not dir.current_is_dir() and name.ends_with(Spool.SUFFIX) and Check.matches(STALE, name):
			stale.append(name)
		name = dir.get_next()
	dir.list_dir_end()
	stale.sort()
	for found in stale:
		dir.remove(folder.plus_file(found))
		note("exporter.spool_discarded", "name", found)


func spool_path(kind: String) -> String:
	return folder.plus_file(stem + "." + kind + Spool.SUFFIX)


## The file of a series, written through the sink. A test sets `writer` (an object with `write_series(folder, stem,
## suffix, data)`) to make the sink fail in ways a file system cannot, such as a removal that fails after a write (E31).
var writer = null


func write_series(suffix, data):
	if writer != null:
		return writer.write_series(folder, stem, suffix, data)
	return Sink.write_series(folder, stem, suffix, data)

## Counts one occurrence of `code`; the first of each (code, value) keeps its parameter. Allocates only
## the first time, so a stream of dropped rows costs no memory.
func note(code: String, name: String = "", value: String = "", times: int = 1) -> void:
	if not _notes.has(code):
		_notes[code] = {}
	var group = _notes[code]
	if group.has(value):
		group[value]["count"] += times
		return
	var entry = {"code": code, "count": times}
	if name != "":
		entry[name] = value
	group[value] = entry


## Every noted problem as {"code", "count", ...its parameter}, in the order first seen.
func notes() -> Array:
	var all = []
	for code in _notes:
		for value in _notes[code]:
			all.append(_notes[code][value])
	return all


## One more file may be written (the number of files is below the cap).
func may_write() -> bool:
	return files.size() < max_segments


## The cap is reached: the capture stops writing and says so once (EX-14).
func exhaust() -> void:
	state = EXHAUSTED
	note("exporter.segments_exhausted", "max", str(max_segments))


## The capture cannot go on: a failed write or spool.
func fail(problem: Dictionary) -> void:
	fail_all([problem])


## The same with every problem of one failure, in order and with all their parameters: a commit that failed and whose
## temporary file then could not be removed is `exporter.write_failed` then `exporter.cleanup_failed` (E31); the summary
## keeps both, so the file left behind is named.
func fail_all(problems: Array) -> void:
	state = FAILED
	for problem in problems:
		_record(problem)


func _record(problem: Dictionary) -> void:
	var code: String = problem["code"]
	if not _notes.has(code):
		_notes[code] = {}
	var group: Dictionary = _notes[code]
	var names: Array = problem.keys()
	names.sort()
	var key := ""
	for name in names:
		if name != "code":
			key += str(name) + "=" + str(problem[name]) + ";"
	if group.has(key):
		group[key]["count"] += 1
		return
	var entry := {"code": code, "count": 1}
	for name in names:
		if name != "code":
			entry[name] = problem[name]
	group[key] = entry


func summary() -> Dictionary:
	return {"state": state, "files": files.duplicate(), "ignored": ignored, "notes": notes()}
