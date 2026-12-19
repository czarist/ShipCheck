extends Node
## The runtime capture of the ShipCheck exporter (docs/exporters.md 4.2 and 4.3): an autoload named
## `ShipCheck` that reads the engine (the frame time, `Performance`, the current scene) and hands integers to
## the engine-free core in core/capture. It is glue: no format rule lives here. Nothing starts on its own:
## a call (`start_session`), the command-line switch `--shipcheck-capture` or the setting
## `shipcheck/capture/autostart` asks for a capture, and a release build also needs the setting
## `shipcheck/capture/allow_in_release` (EX-13, `core/capture/guard.gd`).
##
## Settings (ProjectSettings, engine-native, not a ShipCheck format), all optional:
##   shipcheck/capture/autostart (bool, false)       start when the game starts (the play button of the editor)
##   shipcheck/capture/allow_in_release (bool, false) allow a capture in a release build
##   shipcheck/capture/output_folder (String, "shipcheck")  below user://; `..` and absolute paths are refused
##   shipcheck/capture/session_name (String, "session")     file name stem; the start date and time follow it
##   shipcheck/capture/max_segments (int, 6)         files per session before the capture stops (EX-14)
##   shipcheck/capture/scenes (Dictionary)           scene path -> scene id, the table of the markers
##   shipcheck/capture/budget (Dictionary)           the budget members of docs/performance-budget.md 3.2
##   shipcheck/capture/name, hardware (String)       labels; `hardware` is never filled by the exporter

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const Session = preload("res://addons/shipcheck/core/capture/session.gd")
const Sink = preload("res://addons/shipcheck/core/sink.gd")

const SETTINGS := "shipcheck/capture/"

var capture := PerfCapture.new()
var _scene_path := ""


func _ready() -> void:
	set_process(false)
	var switch := Guard.parse_switch(OS.get_cmdline_user_args())
	for problem in switch["problems"]:
		_say(problem)
	if not switch["problems"].is_empty():
		return  # a typo never starts a capture with other options than the developer typed
	if switch["requested"] or bool(_setting("autostart", false)):
		start_session({"folder": switch["folder"], "stem": switch["stem"], "max_segments": switch["max_segments"]})


## Starts a capture. Options (all optional): `folder` (below user://), `stem`, `max_segments`, `metrics`,
## `scenes`, `budget`, `name`, `hardware`; what is not given comes from the settings. Returns the problems:
## empty when the capture runs, and each one is also printed.
func start_session(options: Dictionary = {}) -> Array:
	var folder := _folder(options)
	if not folder["ok"]:
		return _said(folder["problems"])
	var flags := build_flags()
	var config := {
		"requested": true,
		"debug_build": flags["debug_build"],
		"allow_release": flags["allow_release"],
		"folder": folder["path"],
		"stem": options.get("stem", "") if options.get("stem", "") != "" else _stem(),
		"metrics": options.get("metrics", _metrics()),
		"scenes": options.get("scenes", Model.integers(_setting("scenes", {}))),
		"budget": options.get("budget", Model.integers(_setting("budget", {}))),
		"name": options.get("name", _setting("name", "")),
		"engine": _engine(),
		"hardware": options.get("hardware", _setting("hardware", "")),
	}
	var segments := int(options.get("max_segments", 0))
	config["max_segments"] = segments if segments > 0 else int(_setting("max_segments", 6))
	if options.has("max_frames"):
		config["max_frames"] = options["max_frames"]
	var problems := capture.start(config)
	if not problems.is_empty():
		return _said(problems)
	_scene_path = ""
	set_process(true)
	print("shipcheck: capture started in %s" % folder["path"])
	return []


## The two facts the release guard decides on, read from the engine: whether this is a debug build and the
## setting `allow_in_release`. The one place that reads them; `start_session` hands them on unchanged.
func build_flags() -> Dictionary:
	return {"debug_build": OS.is_debug_build(), "allow_release": bool(_setting("allow_in_release", false))}


## The guard's answer for given flags (`core/capture/guard.gd`): empty when a capture may start.
func start_decision(debug_build: bool, allow_release: bool) -> Array:
	return Guard.decide(true, debug_build, allow_release)


## Ends the capture, writes the last file and prints what was written and what was left out. Safe to call
## twice; also called when the game closes or the node leaves the tree, so a normal quit finishes the files.
func stop_session() -> Dictionary:
	if capture.session.state != Session.RUNNING:
		return capture.session.summary()
	return _end(capture.stop())


## A scene started: `path` is looked up in the scene table. `t` defaults to the engine's clock.
func mark_scene(path: String, t: int = -1) -> bool:
	_scene_path = path
	return capture.scene(t if t >= 0 else Time.get_ticks_usec(), path)


## One frame from the engine, with the session clock `t` in microseconds and the frame time `delta` in
## seconds as the engine measured it (divided by `Engine.time_scale`, so a slowed game is measured as the
## machine ran it). `_process` calls it with the engine's own values; a harness may call it with its own.
func sample(t: int, delta: float) -> void:
	_watch_scene(t)
	var seconds := delta / Engine.time_scale if Engine.time_scale > 0.0 else 0.0
	capture.frame(t, PerfCapture.usec(seconds), int(Performance.get_monitor(Performance.RENDER_TOTAL_DRAW_CALLS_IN_FRAME)), int(Performance.get_monitor(Performance.MEMORY_STATIC)))
	if capture.session.state != Session.RUNNING:
		_end(capture.stop())


func _process(delta: float) -> void:
	sample(Time.get_ticks_usec(), delta)


func _notification(what: int) -> void:
	if what == NOTIFICATION_WM_CLOSE_REQUEST:
		stop_session()


func _exit_tree() -> void:
	stop_session()


func _watch_scene(t: int) -> void:
	if not is_inside_tree():
		return
	var current := get_tree().current_scene
	if current != null and current.scene_file_path != _scene_path:
		mark_scene(current.scene_file_path, t)


func _end(summary: Dictionary) -> Dictionary:
	set_process(false)
	for path in summary["files"]:
		print("shipcheck: wrote %s" % path)
	print("shipcheck: %d frame(s) written, %d ignored" % [capture.frames_written, summary["ignored"]])
	for note in summary["notes"]:
		_say(note)
	return summary


func _said(problems: Array) -> Array:
	for problem in problems:
		_say(problem)
	return problems


func _say(problem: Dictionary) -> void:
	print("shipcheck: " + Messages.text(problem))


func _setting(name: String, fallback):
	return ProjectSettings.get_setting(SETTINGS + name, fallback)


## The folder of the files: below the user data folder, never outside it, created when missing.
func _folder(options: Dictionary) -> Dictionary:
	var relative := String(options.get("folder", ""))
	if relative == "":
		relative = String(_setting("output_folder", "shipcheck"))
	var inside := Sink.inside(ProjectSettings.globalize_path("user://"), relative)
	if inside["ok"] and not DirAccess.dir_exists_absolute(inside["path"]):
		DirAccess.make_dir_recursive_absolute(inside["path"])
	return inside


## `<session_name>-<start date and time>`: the wall clock appears in the file name only, never in a file.
func _stem() -> String:
	var started := Time.get_datetime_string_from_system(false, false).replace(":", "")
	return String(_setting("session_name", "session")) + "-" + started


## The counters the engine can give: the draw-call counter is left out under the headless display server,
## whose dummy renderer counts nothing (docs/exporters.md 3.4).
func _metrics() -> Array:
	if DisplayServer.get_name() == "headless":
		return [PerfCapture.MEMORY]
	return [PerfCapture.DRAW_CALLS, PerfCapture.MEMORY]


func _engine() -> String:
	var info := Engine.get_version_info()
	return "godot %d.%d %s" % [info["major"], info["minor"], info["status"]]
