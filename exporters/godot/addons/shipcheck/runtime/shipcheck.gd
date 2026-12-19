extends Node
## The runtime capture of the ShipCheck exporter (docs/exporters.md 4.2 and 4.3): an autoload named
## `ShipCheck` that reads the engine (the frame time, `Performance`, the current scene, the input events and
## actions) and hands integers to the engine-free core in core/capture. It is glue: no format rule lives
## here. Nothing starts on its own: a call (`start_session`), the command-line switch `--shipcheck-capture`
## or the setting `shipcheck/capture/autostart` asks for a capture, and a release build also needs the
## setting `shipcheck/capture/allow_in_release` (EX-13, `core/capture/guard.gd`).
##
## Four captures may run in one session, each writing its own files with the same stem: `performance`
## (docs/performance-budget.md), `stability` (docs/session-stability.md), `input` (docs/input-sequence.md) and `audio`
## (docs/audio-cues.md).
## Which ones: the option `kinds`, the switch `--shipcheck-kinds=performance,stability,input`, or the setting
## `shipcheck/capture/kinds` (default: performance only).
##
## Settings (ProjectSettings, engine-native, not a ShipCheck format), all optional:
##   shipcheck/capture/autostart (bool, false)       start when the game starts (the play button of the editor)
##   shipcheck/capture/allow_in_release (bool, false) allow a capture in a release build
##   shipcheck/capture/kinds (Array, ["performance"]) the captures to run
##   shipcheck/capture/output_folder (String, "shipcheck")  below user://; `..` and absolute paths are refused
##   shipcheck/capture/session_name (String, "session")     file name stem; the start date and time follow it
##   shipcheck/capture/max_segments (int, 0)         files per capture before it stops (EX-14); 0: the number
##                                                   the backend judges (6, and 3 for a session stability series)
##   shipcheck/capture/scenes (Dictionary)           scene path -> scene id, the table of the markers
##   shipcheck/capture/budget (Dictionary)           the budget members of docs/performance-budget.md 3.2
##   shipcheck/capture/name, hardware (String)       labels; `hardware` is never filled by the exporter
##   shipcheck/stability/resources (Array)           the counters: {id, source} or {id, kind, unit}, see core/capture/counters.gd
##   shipcheck/stability/interval_ms (int, 1000)     the timer, 100 to 60000
##   shipcheck/stability/warmup_ms (int, -1)         the game's warm-up; -1 leaves it out (the format's default applies)
##   shipcheck/stability/name, build (String)        labels
##   shipcheck/input/devices (Array)                 the mapping of devices and controls, see core/capture/input_mapping.gd
##   shipcheck/input/name, profile (String)          labels
##   shipcheck/audio/cues (Array), visuals (Array)   the catalogue: {id, role, alternatives, directional?, windowMs?} and visual ids
##   shipcheck/audio/table (String)                  or the path of a CueTable resource (runtime/cue_table.gd) that holds them
##   shipcheck/audio/window_ms (int, 200)            the backend's default window, which decides what a quiet moment is
##   shipcheck/audio/name, build (String)            labels

const AudioCapture = preload("res://addons/shipcheck/core/capture/audio_capture.gd")
const Counters = preload("res://addons/shipcheck/core/capture/counters.gd")
const CueTable = preload("res://addons/shipcheck/runtime/cue_table.gd")
const Direction = preload("res://addons/shipcheck/core/capture/direction.gd")
const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const InputCapture = preload("res://addons/shipcheck/core/capture/input_capture.gd")
const InputMapping = preload("res://addons/shipcheck/core/capture/input_mapping.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const Session = preload("res://addons/shipcheck/core/capture/session.gd")
const Sink = preload("res://addons/shipcheck/core/sink.gd")
const StabilityCapture = preload("res://addons/shipcheck/core/capture/stability_capture.gd")

const SETTINGS := "shipcheck/capture/"
const STABILITY := "shipcheck/stability/"
const INPUT := "shipcheck/input/"
const AUDIO := "shipcheck/audio/"
## What Godot 4.8 can measure for a session stability series (checked headless: `Performance` has no handle
## and no thread counter). The source names are those of core/capture/counters.gd.
const MONITORS := {
	"memory_static": Performance.MEMORY_STATIC,
	"video_memory": Performance.RENDER_VIDEO_MEM_USED,
	"object_count": Performance.OBJECT_COUNT,
	"node_count": Performance.OBJECT_NODE_COUNT,
	"orphan_node_count": Performance.OBJECT_ORPHAN_NODE_COUNT,
	"resource_count": Performance.OBJECT_RESOURCE_COUNT,
}

var capture := PerfCapture.new()
var stability := StabilityCapture.new()
var recording := InputCapture.new()
var audio := AudioCapture.new()
var _kinds: Array = []
var _scene_path := ""
var _stability_ids: Array = []
var _stability_sources: Array = []
var _stability_calls: Array = []
var _custom := {}
var _input_sources := {}
var _input_applied: Array = []
var _input_names := {}


func _ready() -> void:
	set_process(not _kinds.is_empty())  # a session started before _ready (a script of the main loop) keeps running
	process_mode = Node.PROCESS_MODE_ALWAYS  # a paused game is still recorded
	var switch := Guard.parse_switch(OS.get_cmdline_user_args())
	for problem in switch["problems"]:
		_say(problem)
	if not switch["problems"].is_empty():
		return  # a typo never starts a capture with other options than the developer typed
	if switch["requested"] or bool(_setting("autostart", false)):
		start_session({"folder": switch["folder"], "stem": switch["stem"], "max_segments": switch["max_segments"], "kinds": switch["kinds"]})


## Starts the captures. Options (all optional): `kinds`, `folder` (below user://), `stem`, `max_segments`,
## `metrics`, `scenes`, `budget`, `name`, `hardware` (performance), `stability` and `input` (Dictionaries
## with the keys of their settings, without the prefix); what is not given comes from the settings. All or
## nothing: when one capture cannot start, none does. Returns the problems: empty when the captures run, and
## each one is also printed.
func start_session(options: Dictionary = {}) -> Array:
	if _running():
		return _said([{"code": "exporter.capture_already_running"}])
	var folder := _folder(options)
	if not folder["ok"]:
		return _said(folder["problems"])
	var wanted := _wanted(options)
	if not wanted["ok"]:
		return _said(wanted["problems"])
	var flags := build_flags()
	var base := {"requested": true, "debug_build": flags["debug_build"], "allow_release": flags["allow_release"], "folder": folder["path"],
		"stem": options.get("stem", "") if options.get("stem", "") != "" else _stem()}
	var segments := int(options.get("max_segments", 0))
	if segments <= 0:
		segments = int(_setting("max_segments", 0))
	if segments > 0:
		base["max_segments"] = segments
	var started := []
	for kind in wanted["kinds"]:
		var problems := _start(kind, options, base)
		if not problems.is_empty():
			for earlier in started:
				_capture_of(earlier).stop()
			return _said(problems)
		started.append(kind)
		base["discard_stale"] = false  # the first capture cleared the folder; the others' spool files are live
	_kinds = started
	_scene_path = ""
	_custom = {}
	_connect_input()
	set_process(true)
	print("shipcheck: capture started in %s" % folder["path"])
	return []


func _start(kind: String, options: Dictionary, base: Dictionary) -> Array:
	if kind == "stability":
		return _start_stability(options.get("stability", {}), base.duplicate())
	if kind == "audio":
		return _start_audio(options.get("audio", {}), base.duplicate())
	if kind == "input":
		return _start_input(options.get("input", {}), base.duplicate())
	var config := base.duplicate()
	config["metrics"] = options.get("metrics", _metrics())
	config["scenes"] = options.get("scenes", Model.integers(_setting("scenes", {})))
	config["budget"] = options.get("budget", Model.integers(_setting("budget", {})))
	config["name"] = options.get("name", _setting("name", ""))
	config["engine"] = _engine()
	config["hardware"] = options.get("hardware", _setting("hardware", ""))
	if options.has("max_frames"):
		config["max_frames"] = options["max_frames"]
	return capture.start(config)


func _start_stability(given: Dictionary, config: Dictionary) -> Array:
	var parsed := Counters.parse(given.get("resources", Model.integers(_setting_of(STABILITY, "resources", []))))
	if not parsed["ok"]:
		return parsed["problems"]
	for i in parsed["resources"].size():
		var source: String = parsed["sources"][i]
		if Counters.RENDERER.has(source) and DisplayServer.get_name() == "headless":
			return [{"code": "exporter.counter_unavailable", "id": parsed["resources"][i]["id"], "source": source}]
	config["resources"] = parsed["resources"]
	config["interval_ms"] = given.get("interval_ms", _setting_of(STABILITY, "interval_ms", StabilityCapture.DEFAULT_INTERVAL_MS))
	var warmup = given.get("warmup_ms", _setting_of(STABILITY, "warmup_ms", -1))
	if typeof(warmup) != TYPE_INT or warmup >= 0:
		config["warmup_ms"] = warmup
	config["name"] = given.get("name", _setting_of(STABILITY, "name", ""))
	config["build"] = given.get("build", _setting_of(STABILITY, "build", ""))
	config["engine"] = _engine()
	var problems := stability.start(config)
	if problems.is_empty():
		_stability_ids = []
		for resource in parsed["resources"]:
			_stability_ids.append(resource["id"])
		_stability_sources = parsed["sources"]
		_stability_calls = parsed["callables"]
	return problems


func _start_input(given: Dictionary, config: Dictionary) -> Array:
	var parsed := InputMapping.parse(given.get("devices", Model.integers(_setting_of(INPUT, "devices", []))))
	if not parsed["ok"]:
		return parsed["problems"]
	var pairs := []
	var specs := []
	for spec in parsed["applied"]:
		var device: Dictionary = parsed["devices"][spec["d"]]
		var control: Dictionary = device["controls"][spec["c"]]
		for action in [spec.get("action"), spec.get("negative"), spec.get("positive")]:
			if action != null and not InputMap.has_action(action):
				return [{"code": "exporter.input_action_missing", "action": action, "device": device["id"], "control": control["name"]}]
		pairs.append([spec["d"], spec["c"]])
		var item: Dictionary = spec.duplicate()
		item["type"] = control["type"]
		specs.append(item)
	config["devices"] = parsed["devices"]
	config["applied"] = pairs
	config["name"] = given.get("name", _setting_of(INPUT, "name", ""))
	config["profile"] = given.get("profile", _setting_of(INPUT, "profile", ""))
	var problems := recording.start(config)
	if problems.is_empty():
		_input_sources = parsed["sources"]
		_input_applied = specs
		_input_names = parsed["names"]
		recording.begin(Time.get_ticks_usec())
	return problems


func _start_audio(given: Dictionary, config: Dictionary) -> Array:
	var declared := _declared_cues(given)
	if not declared["ok"]:
		return declared["problems"]
	config["cues"] = declared["cues"]
	config["visuals"] = declared["visuals"]
	config["window_ms"] = Model.integers(given.get("window_ms", _setting_of(AUDIO, "window_ms", AudioCapture.DEFAULT_WINDOW_MS)))
	config["name"] = given.get("name", _setting_of(AUDIO, "name", ""))
	config["build"] = given.get("build", _setting_of(AUDIO, "build", ""))
	config["engine"] = _engine()
	for key in ["max_audio", "max_visual"]:
		if given.has(key):
			config[key] = given[key]
	return audio.start(config)


## The catalogue the developer declared: the option `cues` and `visuals`, else the settings, else the `CueTable`
## resource named by the option or setting `table`. Nothing is added or classified here.
func _declared_cues(given: Dictionary) -> Dictionary:
	var cues = given.get("cues", Model.integers(_setting_of(AUDIO, "cues", [])))
	var visuals = given.get("visuals", Model.integers(_setting_of(AUDIO, "visuals", [])))
	var path := String(given.get("table", _setting_of(AUDIO, "table", "")))
	if typeof(cues) == TYPE_ARRAY and cues.is_empty() and path != "":
		var table = load(path) if ResourceLoader.exists(path) else null
		if not (table is CueTable):
			return {"ok": false, "problems": [{"code": "exporter.config_invalid", "key": "table"}]}
		cues = Model.integers(table.cues)
		visuals = Array(table.visuals)
	return {"ok": true, "cues": cues, "visuals": visuals}


## The captures asked for: `options.kinds`, else the setting, else the performance capture; each a known name.
func _wanted(options: Dictionary) -> Dictionary:
	var asked = options.get("kinds", [])
	if typeof(asked) == TYPE_ARRAY and asked.is_empty():
		asked = _setting("kinds", ["performance"])
	if typeof(asked) != TYPE_ARRAY or asked.is_empty():
		return {"ok": false, "problems": [{"code": "exporter.config_invalid", "key": "kinds"}]}
	for kind in asked:
		if not Guard.KIND_NAMES.has(kind):
			return {"ok": false, "problems": [{"code": "exporter.config_invalid", "key": "kinds"}]}
	var kinds := []
	for kind in Guard.KIND_NAMES:
		if asked.has(kind):
			kinds.append(kind)
	return {"ok": true, "kinds": kinds}


func _capture_of(kind: String):
	if kind == "stability":
		return stability
	if kind == "audio":
		return audio
	if kind == "input":
		return recording
	return capture


func _running() -> bool:
	for kind in _kinds:
		if _capture_of(kind).session.state == Session.RUNNING:
			return true
	return false


## The two facts the release guard decides on, read from the engine: whether this is a debug build and the
## setting `allow_in_release`. The one place that reads them; `start_session` hands them on unchanged.
func build_flags() -> Dictionary:
	return {"debug_build": OS.is_debug_build(), "allow_release": bool(_setting("allow_in_release", false))}


## The guard's answer for given flags (`core/capture/guard.gd`): empty when a capture may start.
func start_decision(debug_build: bool, allow_release: bool) -> Array:
	return Guard.decide(true, debug_build, allow_release)


## Ends the captures, writes the last files and prints what was written and what was left out. Safe to call
## twice; also called when the game closes or the node leaves the tree, so a normal quit finishes the files.
func stop_session() -> Dictionary:
	if not _running():
		return _summary()
	return _end(_stop_all())


## A scene started: `path` is looked up in the scene table. `t` defaults to the engine's clock.
func mark_scene(path: String, t: int = -1) -> bool:
	_scene_path = path
	return capture.scene(t if t >= 0 else Time.get_ticks_usec(), path)


## One frame from the engine, with the session clock `t` in microseconds and the frame time `delta` in
## seconds as the engine measured it (divided by `Engine.time_scale`, so a slowed game is measured as the
## machine ran it). `_process` calls it with the engine's own values; a harness may call it with its own.
## It also runs the timer of the session stability series and reads the actions of the input recording.
func sample(t: int, delta: float) -> void:
	if _kinds.has("performance"):
		_watch_scene(t)
		var seconds := delta / Engine.time_scale if Engine.time_scale > 0.0 else 0.0
		capture.frame(t, PerfCapture.usec(seconds), int(Performance.get_monitor(Performance.RENDER_TOTAL_DRAW_CALLS_IN_FRAME)), int(Performance.get_monitor(Performance.MEMORY_STATIC)))
	if _kinds.has("stability"):
		_sample_stability(t)
	if _kinds.has("input"):
		_sample_applied(t)
	if not _kinds.is_empty() and not _running():
		_end(_stop_all())


func _process(delta: float) -> void:
	_connect_input()  # a node added before the tree was running (a script of the main loop) is inside it only now
	sample(Time.get_ticks_usec(), delta)


func _notification(what: int) -> void:
	if what == NOTIFICATION_WM_CLOSE_REQUEST:
		stop_session()


func _exit_tree() -> void:
	stop_session()


## The game played the sound `id` (a cue of the catalogue) now, or at `t` microseconds of the session clock, and it
## came from `direction` (0 to 8, see `direction_2d`, `direction_3d` and `direction_between`). A directional cue
## needs a direction from 1 to 8 and any other cue 0; a row the format would refuse is dropped and counted, never
## edited. Does nothing (false) when no audio capture runs, so a call may stay in the game. There is no engine-wide
## hook that sees every sound (checked in Godot 4.8: `AudioStreamPlayer` has no signal for a play), so the game
## calls this where it plays a sound.
func cue(id: String, direction: int = 0, t: int = -1) -> bool:
	if not _kinds.has("audio"):
		return false
	return audio.cue(t if t >= 0 else Time.get_ticks_usec(), id, direction)


## The game showed the visual event `id` (an icon, a caption, a flash) now, or at `t`, conveying `direction`
## (0 when it says nothing about direction). A caption system calls this for each caption it displays.
func visual(id: String, direction: int = 0, t: int = -1) -> bool:
	if not _kinds.has("audio"):
		return false
	return audio.visual(t if t >= 0 else Time.get_ticks_usec(), id, direction)


## The sector 1 to 8 of a sound at `source` for a listener at `listener` that faces `facing` (default: up the
## screen), in a 2D game; 0 when the source is at the listener (no direction exists).
static func direction_2d(listener: Vector2, source: Vector2, facing: Vector2 = Vector2.UP) -> int:
	return Direction.from_vectors(facing.x, facing.y, source.x - listener.x, source.y - listener.y)


## The sector of `source` as seen by a listener with the transform `listener` (a `Camera3D` or `AudioListener3D`
## global transform): Godot looks along -Z with +X to the right, and only the horizontal angle counts, so a sound
## straight above or below has no direction (0).
static func direction_3d(listener: Transform3D, source: Vector3) -> int:
	var local := listener.affine_inverse() * source
	return Direction.from_vectors(0.0, -1.0, local.x, local.z)


## The sector of the node `source` as seen from the node `listener` (both `Node2D`, or both `Node3D`, inside the
## tree): a `Camera2D` faces up the screen turned by its own rotation. 0 for any other pair.
func direction_between(listener: Node, source: Node) -> int:
	if listener is Node2D and source is Node2D:
		return direction_2d(listener.global_position, source.global_position, -listener.global_transform.y)
	if listener is Node3D and source is Node3D:
		return direction_3d(listener.global_transform, source.global_position)
	return 0


## A counter of the developer's own (a stability resource declared with `kind` and `unit` and no `source`):
## the latest value, read at each tick. A counter never set has no sample, and says so.
func counter(id: String, value: int) -> void:
	_custom[id] = value


## A raw value the engine does not report as an event (a normalised mouse axis, a custom device): the control
## `control` of the device `device` (their ids in the mapping) is at `value`. Returns whether a row was written.
func input_value(device: String, control: String, value: float, t: int = -1) -> bool:
	return _row(false, device, control, value, t)


## What the game used for a control whose mapping says `{"applied": {"call": true}}`.
func record_applied(device: String, control: String, value: float, t: int = -1) -> bool:
	return _row(true, device, control, value, t)


func _row(is_applied: bool, device: String, control: String, value: float, t: int) -> bool:
	var at: int = t if t >= 0 else Time.get_ticks_usec()
	var target = _input_names.get(device + "/" + control)
	if target == null:
		recording.session.note("exporter.event_dropped", "reason", "unknown_control")
		return false
	if is_applied:
		return recording.applied(at, target[0], target[1], InputMapping.millionths(value))
	return recording.event(at, target[0], target[1], InputMapping.millionths(value))


## The window gets every input event before any node and whether or not a node marks it handled (checked in
## Godot 4.8: `Window.window_input` fires first; an autoload's own `_input` would miss a handled event).
func _connect_input() -> void:
	if not _kinds.has("input") or not is_inside_tree():
		return
	var root := get_tree().root
	if not root.window_input.is_connected(_on_window_input):
		root.window_input.connect(_on_window_input)


func _on_window_input(event: InputEvent) -> void:
	handle_event(event, Time.get_ticks_usec())


## One engine input event at `t` microseconds: the raw row of the control that the mapping names for it, if
## any. Raw means before the game's dead zone: the event's own value, never an action strength.
func handle_event(event: InputEvent, t: int) -> bool:
	if recording.session.state != Session.RUNNING:
		return false
	var which := ""
	var code := 0
	var pad := -1
	var value := 0
	if event is InputEventJoypadMotion:
		which = "joy_axis"
		code = event.axis
		pad = event.device
		value = InputMapping.millionths(event.axis_value)
	elif event is InputEventJoypadButton:
		which = "joy_button"
		code = event.button_index
		pad = event.device
		value = InputMapping.button(event.pressed)
	elif event is InputEventKey and not event.echo:
		which = "physical_key"
		code = event.physical_keycode
		value = InputMapping.button(event.pressed)
	elif event is InputEventMouseButton:
		which = "mouse_button"
		code = event.button_index
		value = InputMapping.button(event.pressed)
	else:
		return false
	var target = _input_sources.get(InputMapping.key_of(which, code, pad)) if pad >= 0 else null
	if target == null:
		target = _input_sources.get(InputMapping.key_of(which, code, -1))
	if target == null:
		return false  # an event of nothing the developer mapped
	return recording.event(t, target[0], target[1], value)


## The value the game used, read from its input actions each frame. An action strength is after the action's
## own dead zone (checked in Godot 4.8); a game with its own curve after that calls `record_applied`.
func _sample_applied(t: int) -> void:
	for spec in _input_applied:
		if spec.has("call"):
			continue
		var value := 0
		if spec.has("action") and spec["type"] == "button":
			value = InputMapping.button(Input.is_action_pressed(spec["action"]))
		elif spec.has("action"):
			value = InputMapping.millionths(Input.get_action_strength(spec["action"]))
		else:
			value = InputMapping.millionths(Input.get_axis(spec["negative"], spec["positive"]))
		recording.applied(t, spec["d"], spec["c"], value)


## One reading of every counter when the timer is due (`t` in microseconds, the series is in milliseconds).
func _sample_stability(t: int) -> void:
	var at := t / 1000
	if not stability.tick_due(at):
		return
	for i in _stability_ids.size():
		var value = _read(i)
		if value == null:
			stability.session.note("exporter.sample_dropped", "reason", "no_value")
			continue
		stability.sample(i, at, value)


## The value of counter `i`: a Godot monitor, the developer's callable, or the latest `counter` call; null
## when there is none (never faked).
func _read(i: int):
	var source: String = _stability_sources[i]
	if source != "":
		return int(Performance.get_monitor(MONITORS[source]))
	if _stability_calls[i] != null:
		var answer = _stability_calls[i].call()
		return answer if typeof(answer) == TYPE_INT else null
	return _custom.get(_stability_ids[i])


func _watch_scene(t: int) -> void:
	if not is_inside_tree():
		return
	var current := get_tree().current_scene
	if current != null and current.scene_file_path != _scene_path:
		mark_scene(current.scene_file_path, t)


func _stop_all() -> Dictionary:
	var parts := []
	for kind in _kinds:
		parts.append(_capture_of(kind).stop())
	if is_inside_tree() and get_tree().root.window_input.is_connected(_on_window_input):
		get_tree().root.window_input.disconnect(_on_window_input)
	return _combine(parts)


## What every started capture says now, as one summary: `state` (failed, else exhausted, else stopped; a
## single capture's own state), `files`, `ignored` and `notes`, in the order performance, stability, input.
func _summary() -> Dictionary:
	var parts := []
	for kind in _kinds:
		parts.append(_capture_of(kind).session.summary())
	if parts.is_empty():
		parts.append(capture.session.summary())
	return _combine(parts)


func _combine(parts: Array) -> Dictionary:
	var summary := {"state": parts[0]["state"], "files": [], "ignored": 0, "notes": []}
	var states := []
	for part in parts:
		states.append(part["state"])
		summary["files"].append_array(part["files"])
		summary["ignored"] += part["ignored"]
		summary["notes"].append_array(part["notes"])
	if states.has("failed"):
		summary["state"] = "failed"
	elif states.has("exhausted"):
		summary["state"] = "exhausted"
	elif parts.size() > 1:
		summary["state"] = "stopped"
	return summary


func _end(summary: Dictionary) -> Dictionary:
	set_process(false)
	for path in summary["files"]:
		print("shipcheck: wrote %s" % path)
	print("shipcheck: %d frame(s), %d sample(s), %d input row(s), %d sound(s) and %d visual event(s) written, %d ignored" % [capture.frames_written, stability.samples_written, recording.rows_written, audio.audio_written, audio.visual_written, summary["ignored"]])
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
	return _setting_of(SETTINGS, name, fallback)


func _setting_of(prefix: String, name: String, fallback):
	return ProjectSettings.get_setting(prefix + name, fallback)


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
