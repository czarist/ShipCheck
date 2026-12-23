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

const SETTINGS = "shipcheck/capture/"
const STABILITY = "shipcheck/stability/"
const INPUT = "shipcheck/input/"
const AUDIO = "shipcheck/audio/"
## What Godot 4.8 can measure for a session stability series (checked headless: `Performance` has no handle
## and no thread counter). The source names are those of core/capture/counters.gd.
const MONITORS = {
	"memory_static": Performance.MEMORY_STATIC,
	"video_memory": Performance.RENDER_VIDEO_MEM_USED,
	"object_count": Performance.OBJECT_COUNT,
	"node_count": Performance.OBJECT_NODE_COUNT,
	"orphan_node_count": Performance.OBJECT_ORPHAN_NODE_COUNT,
	"resource_count": Performance.OBJECT_RESOURCE_COUNT,
}

var capture = PerfCapture.new()
var stability = StabilityCapture.new()
var recording = InputCapture.new()
var audio = AudioCapture.new()
var _kinds = []
var _scene_path = ""
var _stability_ids = []
var _stability_sources = []
var _stability_calls = []
var _custom = {}
var _input_sources = {}
var _input_applied = []
var _input_names = {}
var _input_poll = []


func _ready() -> void:
	set_process(not _kinds.empty())  # a session started before _ready (a script of the main loop) keeps running
	pause_mode = Node.PAUSE_MODE_PROCESS  # a paused game is still recorded
	var switch = Guard.parse_switch(Guard.user_args(OS.get_cmdline_args()))
	for problem in switch["problems"]:
		_say(problem)
	if not switch["problems"].empty():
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
	var folder = _folder(options)
	if not folder["ok"]:
		return _said(folder["problems"])
	var wanted = _wanted(options)
	if not wanted["ok"]:
		return _said(wanted["problems"])
	var flags = build_flags()
	var base = {"requested": true, "debug_build": flags["debug_build"], "allow_release": flags["allow_release"], "folder": folder["path"],
		"stem": options.get("stem", "") if options.get("stem", "") != "" else _stem()}
	var segments = int(options.get("max_segments", 0))
	if segments <= 0:
		segments = int(_setting("max_segments", 0))
	if segments > 0:
		base["max_segments"] = segments
	var started = []
	for kind in wanted["kinds"]:
		var problems = _start(kind, options, base)
		if not problems.empty():
			for earlier in started:
				_capture_of(earlier).stop()
			return _said(problems)
		started.append(kind)
		base["discard_stale"] = false  # the first capture cleared the folder; the others' spool files are live
	_kinds = started
	_scene_path = ""
	_custom = {}
	set_process(true)
	if _kinds.has("input"):
		call_deferred("_raise_for_input")  # not at once: the parent may be busy setting up its children
	print("shipcheck: capture started in %s" % folder["path"])
	return []


func _start(kind: String, options: Dictionary, base: Dictionary) -> Array:
	if kind == "stability":
		return _start_stability(options.get("stability", {}), base.duplicate())
	if kind == "audio":
		return _start_audio(options.get("audio", {}), base.duplicate())
	if kind == "input":
		return _start_input(options.get("input", {}), base.duplicate())
	var config = base.duplicate()
	config["metrics"] = options.get("metrics", _metrics())
	config["scenes"] = options.get("scenes", _setting("scenes", {}))
	config["budget"] = options.get("budget", _setting("budget", {}))
	config["name"] = options.get("name", _setting("name", ""))
	config["engine"] = _engine()
	config["hardware"] = options.get("hardware", _setting("hardware", ""))
	if options.has("max_frames"):
		config["max_frames"] = options["max_frames"]
	return capture.start(config)


func _start_stability(given: Dictionary, config: Dictionary) -> Array:
	var parsed = Counters.parse(given.get("resources", _setting_of(STABILITY, "resources", [])))
	if not parsed["ok"]:
		return parsed["problems"]
	for i in parsed["resources"].size():
		var source = parsed["sources"][i]
		if Counters.RENDERER.has(source) and _headless():
			return [{"code": "exporter.counter_unavailable", "id": parsed["resources"][i]["id"], "source": source}]
	config["resources"] = parsed["resources"]
	config["interval_ms"] = given.get("interval_ms", _setting_of(STABILITY, "interval_ms", StabilityCapture.DEFAULT_INTERVAL_MS))
	var warmup = given.get("warmup_ms", _setting_of(STABILITY, "warmup_ms", -1))
	if typeof(warmup) != TYPE_INT or warmup >= 0:
		config["warmup_ms"] = warmup
	config["name"] = given.get("name", _setting_of(STABILITY, "name", ""))
	config["build"] = given.get("build", _setting_of(STABILITY, "build", ""))
	config["engine"] = _engine()
	var problems = stability.start(config)
	if problems.empty():
		_stability_ids = []
		for resource in parsed["resources"]:
			_stability_ids.append(resource["id"])
		_stability_sources = parsed["sources"]
		_stability_calls = parsed["callables"]
	return problems


func _start_input(given: Dictionary, config: Dictionary) -> Array:
	var parsed = InputMapping.parse(given.get("devices", _setting_of(INPUT, "devices", [])))
	if not parsed["ok"]:
		return parsed["problems"]
	var pairs = []
	var specs = []
	for spec in parsed["applied"]:
		var device = parsed["devices"][spec["d"]]
		var control = device["controls"][spec["c"]]
		for action in [spec.get("action"), spec.get("negative"), spec.get("positive")]:
			if action != null and not InputMap.has_action(action):
				return [{"code": "exporter.input_action_missing", "action": action, "device": device["id"], "control": control["name"]}]
		pairs.append([spec["d"], spec["c"]])
		var item = spec.duplicate()
		item["type"] = control["type"]
		specs.append(item)
	config["devices"] = parsed["devices"]
	config["applied"] = pairs
	config["name"] = given.get("name", _setting_of(INPUT, "name", ""))
	config["profile"] = given.get("profile", _setting_of(INPUT, "profile", ""))
	var problems = recording.start(config)
	if problems.empty():
		_input_sources = parsed["sources"]
		_input_applied = specs
		_input_names = parsed["names"]
		_input_poll = _poll_list(parsed["sources"])
		recording.begin(OS.get_ticks_usec())
	return problems


func _start_audio(given: Dictionary, config: Dictionary) -> Array:
	var declared = _declared_cues(given)
	if not declared["ok"]:
		return declared["problems"]
	config["cues"] = declared["cues"]
	config["visuals"] = declared["visuals"]
	config["window_ms"] = given.get("window_ms", _setting_of(AUDIO, "window_ms", AudioCapture.DEFAULT_WINDOW_MS))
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
	var cues = given.get("cues", _setting_of(AUDIO, "cues", []))
	var visuals = given.get("visuals", _setting_of(AUDIO, "visuals", []))
	var path = String(given.get("table", _setting_of(AUDIO, "table", "")))
	if typeof(cues) == TYPE_ARRAY and cues.empty() and path != "":
		var table = load(path) if ResourceLoader.exists(path) else null
		if not (table is CueTable):
			return {"ok": false, "problems": [{"code": "exporter.config_invalid", "key": "table"}]}
		cues = table.cues
		visuals = Array(table.visuals)
	return {"ok": true, "cues": cues, "visuals": visuals}


## The captures asked for: `options.kinds`, else the setting, else the performance capture; each a known name.
func _wanted(options: Dictionary) -> Dictionary:
	var asked = options.get("kinds", [])
	if typeof(asked) == TYPE_ARRAY and asked.empty():
		asked = _setting("kinds", ["performance"])
	if typeof(asked) != TYPE_ARRAY or asked.empty():
		return {"ok": false, "problems": [{"code": "exporter.config_invalid", "key": "kinds"}]}
	for kind in asked:
		if not Guard.KIND_NAMES.has(kind):
			return {"ok": false, "problems": [{"code": "exporter.config_invalid", "key": "kinds"}]}
	var kinds = []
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
	return capture.scene(t if t >= 0 else OS.get_ticks_usec(), path)


## One frame from the engine, with the session clock `t` in microseconds and the frame time `delta` in
## seconds as the engine measured it (divided by `Engine.time_scale`, so a slowed game is measured as the
## machine ran it). `_process` calls it with the engine's own values; a harness may call it with its own.
## It also runs the timer of the session stability series and reads the actions of the input recording.
func sample(t: int, delta: float) -> void:
	if _kinds.has("performance"):
		_watch_scene(t)
		var seconds = delta / Engine.time_scale if Engine.time_scale > 0.0 else 0.0
		capture.frame(t, PerfCapture.usec(seconds), int(Performance.get_monitor(Performance.RENDER_DRAW_CALLS_IN_FRAME)), int(Performance.get_monitor(Performance.MEMORY_STATIC)))
	if _kinds.has("stability"):
		_sample_stability(t)
	if _kinds.has("input"):
		_poll_input(t)
		_sample_applied(t)
	if not _kinds.empty() and not _running():
		_end(_stop_all())


func _process(delta: float) -> void:
	if _kinds.has("input"):
		_raise_for_input()
	sample(OS.get_ticks_usec(), delta)


func _notification(what: int) -> void:
	if what == NOTIFICATION_WM_QUIT_REQUEST:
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
	return audio.cue(t if t >= 0 else OS.get_ticks_usec(), id, direction)


## The game showed the visual event `id` (an icon, a caption, a flash) now, or at `t`, conveying `direction`
## (0 when it says nothing about direction). A caption system calls this for each caption it displays.
func visual(id: String, direction: int = 0, t: int = -1) -> bool:
	if not _kinds.has("audio"):
		return false
	return audio.visual(t if t >= 0 else OS.get_ticks_usec(), id, direction)


## The sector 1 to 8 of a sound at `source` for a listener at `listener` that faces `facing` (default: up the
## screen), in a 2D game; 0 when the source is at the listener (no direction exists).
static func direction_2d(listener: Vector2, source: Vector2, facing: Vector2 = Vector2.UP) -> int:
	return Direction.from_vectors(facing.x, facing.y, source.x - listener.x, source.y - listener.y)


## The sector of `source` as seen by a listener with the transform `listener` (a `Camera3D` or `AudioListener3D`
## global transform): Godot looks along -Z with +X to the right, and only the horizontal angle counts, so a sound
## straight above or below has no direction (0).
static func direction_3d(listener: Transform, source: Vector3) -> int:
	var local = listener.xform_inv(source)
	return Direction.from_vectors(0.0, -1.0, local.x, local.z)


## The sector of the node `source` as seen from the node `listener` (both `Node2D`, or both `Spatial`, inside the
## tree): a `Camera2D` faces up the screen turned by its own rotation. 0 for any other pair.
func direction_between(listener: Node, source: Node) -> int:
	if listener is Node2D and source is Node2D:
		return direction_2d(listener.global_position, source.global_position, -listener.global_transform.y)
	if listener is Spatial and source is Spatial:
		return direction_3d(listener.global_transform, source.global_transform.origin)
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
	var at = t if t >= 0 else OS.get_ticks_usec()
	var target = _input_names.get(device + "/" + control)
	if target == null:
		recording.session.note("exporter.event_dropped", "reason", "unknown_control")
		return false
	if is_applied:
		return recording.applied(at, target[0], target[1], InputMapping.millionths(value))
	return recording.event(at, target[0], target[1], InputMapping.millionths(value))


## Godot 3 has no `window_input` signal, and `_input` goes to the nodes of the tree in reverse order (the last
## child of the root first, an autoload last), so a game node that marks an event handled would hide it from a node
## that stands first in the tree. This node therefore moves itself to the last place among the children of its parent
## (`_raise_for_input`, at the start and every frame, because a scene added later stands after it) and so receives
## every event before the game does, handled or not, from the frame after a node is added to the root (a node added
## later in the same frame stands after it until the next `_process`). The recording also polls the controls every frame
## (`_poll_input`): the first poll of a control is only its baseline and a row is written when the polled value changes
## between two polls, so a value seen by both routes is written once and a poll never contradicts an event.
func _input(event: InputEvent) -> void:
	if _kinds.has("input"):
		handle_event(event, OS.get_ticks_usec())


## The raw value of every mapped control now, read from the engine (never the game's action strengths): the
## joypad axes and buttons (a `joy_device` source reads that pad, one without reads the connected pad that
## moves most), the mouse buttons. A physical key has no poll in Godot 3 (`Input.is_key_pressed` takes a
## layout key, not a position), so it comes from `_input` only.
func _poll_input(t: int) -> void:
	for entry in _input_poll:
		var value = 0
		if entry["which"] == "mouse_button":
			value = InputMapping.button(Input.is_mouse_button_pressed(entry["code"]))
		elif entry["which"] == "joy_button":
			value = InputMapping.button(_any_pad_button(entry["code"], entry["pad"]))
		else:
			value = InputMapping.millionths(_any_pad_axis(entry["code"], entry["pad"]))
		var last = entry.get("last")  # the entries are Dictionaries, kept by reference
		entry["last"] = value
		if last != null and value != last:
			recording.event(t, entry["d"], entry["c"], value)


func _pads(pad: int) -> Array:
	return [pad] if pad >= 0 else Input.get_connected_joypads()


func _any_pad_axis(axis: int, pad: int) -> float:
	var best = 0.0
	for device in _pads(pad):
		var value = Input.get_joy_axis(device, axis)
		if abs(value) > abs(best):
			best = value
	return best


func _any_pad_button(button: int, pad: int) -> bool:
	for device in _pads(pad):
		if Input.is_joy_button_pressed(device, button):
			return true
	return false


## The sources that can be polled, from the key of `InputMapping.key_of` (`joy_axis:3@0`): [{which, code, pad, d, c}].
func _raise_for_input() -> void:
	var parent = get_parent()
	if is_inside_tree() and parent != null and parent.get_child(parent.get_child_count() - 1) != self:
		raise()


func _poll_list(sources: Dictionary) -> Array:
	var list = []
	for key in sources:
		var halves = key.split(":")
		var which = halves[0]
		if which == "physical_key":
			continue
		var rest = halves[1].split("@")
		list.append({"which": which, "code": int(rest[0]), "pad": sources[key][2], "d": sources[key][0], "c": sources[key][1]})
	return list


## One engine input event at `t` microseconds: the raw row of the control that the mapping names for it, if
## any. Raw means before the game's dead zone: the event's own value, never an action strength.
func handle_event(event: InputEvent, t: int) -> bool:
	if recording.session.state != Session.RUNNING:
		return false
	var which = ""
	var code = 0
	var pad = -1
	var value = 0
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
		code = event.physical_scancode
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
		var value = 0
		if spec.has("action") and spec["type"] == "button":
			value = InputMapping.button(Input.is_action_pressed(spec["action"]))
		elif spec.has("action"):
			value = InputMapping.millionths(Input.get_action_strength(spec["action"]))
		else:
			value = InputMapping.millionths(Input.get_action_strength(spec["positive"]) - Input.get_action_strength(spec["negative"]))
		recording.applied(t, spec["d"], spec["c"], value)


## One reading of every counter when the timer is due (`t` in microseconds, the series is in milliseconds).
func _sample_stability(t: int) -> void:
	var at = t / 1000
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
	var source = _stability_sources[i]
	if source != "":
		return int(Performance.get_monitor(MONITORS[source]))
	if _stability_calls[i] != null:
		var answer = _stability_calls[i].call_func()
		return answer if typeof(answer) == TYPE_INT else null
	return _custom.get(_stability_ids[i])


func _watch_scene(t: int) -> void:
	if not is_inside_tree():
		return
	var current = get_tree().current_scene
	if current != null and current.filename != _scene_path:
		mark_scene(current.filename, t)


func _stop_all() -> Dictionary:
	var parts = []
	for kind in _kinds:
		parts.append(_capture_of(kind).stop())
	return _combine(parts)


## What every started capture says now, as one summary: `state` (failed, else exhausted, else stopped; a
## single capture's own state), `files`, `ignored` and `notes`, in the order performance, stability, input.
func _summary() -> Dictionary:
	var parts = []
	for kind in _kinds:
		parts.append(_capture_of(kind).session.summary())
	if parts.empty():
		parts.append(capture.session.summary())
	return _combine(parts)


func _combine(parts: Array) -> Dictionary:
	var summary = {"state": parts[0]["state"], "files": [], "ignored": 0, "notes": []}
	var states = []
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
	if ProjectSettings.has_setting(prefix + name):
		return ProjectSettings.get_setting(prefix + name)
	return fallback


## The folder of the files: below the user data folder, never outside it, created when missing.
func _folder(options: Dictionary) -> Dictionary:
	var relative = String(options.get("folder", ""))
	if relative == "":
		relative = String(_setting("output_folder", "shipcheck"))
	var inside = Sink.inside(ProjectSettings.globalize_path("user://"), relative)
	if inside["ok"] and not Directory.new().dir_exists(inside["path"]):
		Directory.new().make_dir_recursive(inside["path"])
	return inside


## `<session_name>-<start date and time>`: the wall clock appears in the file name only, never in a file.
func _stem() -> String:
	var now = OS.get_datetime()
	var started = "%04d-%02d-%02dT%02d%02d%02d" % [now["year"], now["month"], now["day"], now["hour"], now["minute"], now["second"]]
	return String(_setting("session_name", "session")) + "-" + started


## The counters the engine can give: the draw-call counter is left out under the headless display server,
## whose dummy renderer counts nothing (docs/exporters.md 3.4).
func _metrics() -> Array:
	if _headless():
		return [PerfCapture.MEMORY]
	return [PerfCapture.DRAW_CALLS, PerfCapture.MEMORY]


## The dummy video driver of a headless run: its renderer counts nothing (the same fact as 4.8's headless display server).
func _headless() -> bool:
	return OS.get_video_driver_name(OS.get_current_video_driver()) == "Dummy"


func _engine() -> String:
	var info = Engine.get_version_info()
	return "godot %d.%d %s" % [info["major"], info["minor"], info["status"]]
