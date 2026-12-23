extends "res://tests/case.gd"
## The runtime node (addons/shipcheck/runtime/shipcheck.gd) with the session stability series and the input
## recording, driven headless: a synthetic session through `sample`, real engine events through
## `handle_event` and the window signal, the actions read each frame, and a child process that receives
## real `parse_input_event` input while a game node marks every event handled.

const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const InputFormat = preload("res://addons/shipcheck/core/formats/input_sequence.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const PerfFormat = preload("res://addons/shipcheck/core/formats/performance_budget.gd")
const Shipcheck = preload("res://addons/shipcheck/runtime/shipcheck.gd")
const StabilityFormat = preload("res://addons/shipcheck/core/formats/session_stability.gd")
const Vectors = preload("res://tests/support/vectors.gd")

const DEVICES = [{"id": "pad", "kind": "gamepad", "controls": [
	{"name": "left_x", "type": "axis", "stick": "left", "source": {"joy_axis": 0}, "applied": {"negative": "e4_left", "positive": "e4_right"}},
	{"name": "left_y", "type": "axis", "stick": "left", "source": {"joy_axis": 1, "joy_device": 1}},
	{"name": "trigger_r", "type": "trigger", "source": {"joy_axis": 5}, "applied": {"action": "e4_gas"}},
	{"name": "button_a", "type": "button", "source": {"joy_button": 0}, "applied": {"action": "e4_fire"}}]},
	{"id": "kb", "kind": "keyboard", "controls": [{"name": "space", "type": "button", "source": {"physical_key": 32}}]},
	{"id": "mouse", "kind": "mouse", "controls": [{"name": "left", "type": "button", "source": {"mouse_button": 1}}, {"name": "wheel", "type": "axis", "applied": {"call": true}}]}]


func _user(relative: String) -> String:
	return ProjectSettings.globalize_path("user://").plus_file(relative)


func _clean(relative: String) -> String:
	var path = _user(relative)
	if Directory.new().dir_exists(path):
		OS.execute("rm", ["-rf", path])
	return path


func _model(path: String) -> Dictionary:
	return Model.from_json(Vectors.millionths_text(read_text(path)))["value"]


func _files(folder: String) -> Array:
	var found = names(folder)
	found.sort()
	return found


## Column `index` of every row.
func _col(rows: Array, index: int) -> Array:
	var found = []
	for row in rows:
		found.append(row[index])
	return found


## The rows whose column `index` is `value`.
func _where(rows: Array, index: int, value) -> Array:
	var found = []
	for row in rows:
		if row[index] == value:
			found.append(row)
	return found


## The rows at or after the time `from`.
func _since(rows: Array, from: int) -> Array:
	var found = []
	for row in rows:
		if row[0] >= from:
			found.append(row)
	return found


func _file_names(paths: Array) -> Array:
	var found = []
	for path in paths:
		found.append(path.get_file())
	return found


func _notes_of(notes: Array, code: String) -> Array:
	var found = []
	for note in notes:
		if note["code"] == code:
			found.append(note)
	return found


func _spools(folder: String) -> Array:
	var found = []
	for name in names(folder):
		if name.ends_with(".shipcheck-spool"):
			found.append(name)
	return found


func _actions(on: bool) -> void:
	for name in ["e4_left", "e4_right", "e4_gas", "e4_fire"]:
		if InputMap.has_action(name):
			InputMap.erase_action(name)
		if on:
			InputMap.add_action(name, 0.5)


func _five() -> int:
	return 5


func _text() -> String:
	return "five"


func _stability_options(extra: Dictionary = {}) -> Dictionary:
	var given = {"resources": [{"id": "ram", "source": "memory_static"}, {"id": "orphans", "source": "orphan_node_count", "maxGrowthPerMinute": 3},
		{"id": "pool", "kind": "other", "unit": "count"}, {"id": "made", "kind": "objects", "unit": "count", "callable": funcref(self, "_five")},
		{"id": "wrong", "kind": "other", "unit": "count", "callable": funcref(self, "_text")}, {"id": "unset", "kind": "other", "unit": "count"}],
		"warmup_ms": 0, "name": "node run", "build": "e4"}
	given.merge(extra, true)
	return {"folder": "e4-stab", "stem": "st", "kinds": ["stability"], "stability": given}


func test_a_stability_series_through_the_node_reads_the_engine_the_callable_and_the_counter_calls() -> void:
	var folder = _clean("e4-stab")
	var node = Shipcheck.new()
	equal(node.start_session(_stability_options()), [], "started")
	equal(node.stability.session.max_segments, 3, "three files, the backend's number for a series")
	node.counter("pool", 40)
	node.sample(1000000, 0.016)
	node.sample(1500000, 0.016)
	node.counter("pool", 41)
	node.sample(2000000, 0.016)
	node.sample(3100000, 0.016)
	var summary = node.stop_session()
	equal(summary["state"], "stopped", "stopped")
	equal(summary["files"], [folder.plus_file("st-001.session-stability.json")], "one file")
	var model = _model(summary["files"][0])
	equal(StabilityFormat.validate(model), [], "valid")
	equal(model["x-exporter"], Exporter.signature(), "the signature")
	equal(model["session"], {"name": "node run", "engine": "godot 3.6 stable", "build": "e4", "warmupMs": 0}, "labels and the declared warm-up")
	var by_id = {}
	for resource in model["resources"]:
		by_id[resource["id"]] = resource
	equal(by_id["ram"]["kind"], "memory", "static memory is a memory resource in bytes")
	equal(by_id["ram"]["unit"], "bytes", "bytes")
	equal(_col(by_id["ram"]["samples"], 0), [1000, 2000, 3100], "the timer: one sample a second, in milliseconds, the engine clock divided by 1000")
	check(by_id["ram"]["samples"][0][1] > 1000000, "the engine's static memory: %s" % [by_id["ram"]["samples"][0]])
	equal(by_id["orphans"]["maxGrowthPerMinute"], 3, "the developer's limit")
	equal(by_id["pool"]["samples"], [[1000, 40], [2000, 41], [3100, 41]], "the latest value the game set")
	equal(by_id["made"]["samples"], [[1000, 5], [2000, 5], [3100, 5]], "the callable")
	equal(by_id["wrong"]["samples"], [], "a callable that does not return an int gives no sample")
	equal(by_id["unset"]["samples"], [], "a counter never set gives no sample")
	var dropped = {}
	for note in summary["notes"]:
		dropped[note["code"]] = note["count"]
	equal(dropped, {"exporter.sample_dropped": 6}, "and says so: two counters with no value over three ticks")
	node.free()


func test_the_video_memory_counter_is_refused_where_the_renderer_is_a_dummy_and_nothing_starts() -> void:
	var folder = _clean("e4-video")
	var node = Shipcheck.new()
	var options = _stability_options({"resources": [{"id": "ram", "source": "memory_static"}, {"id": "vram", "source": "video_memory"}]})
	options["folder"] = "e4-video"
	var problems = node.start_session(options)
	equal(problems, [{"code": "exporter.counter_unavailable", "id": "vram", "source": "video_memory"}], "refused, never a series of zeros")
	equal(_files(folder), [], "nothing started, nothing written")
	equal(node.stability.session.state, "idle", "idle")
	node.free()


func test_a_wrong_counter_or_kind_starts_nothing_and_the_start_is_all_or_nothing() -> void:
	var folder = _clean("e4-all-or-nothing")
	var node = Shipcheck.new()
	var bad = {"folder": "e4-all-or-nothing", "stem": "an", "kinds": ["performance", "stability"], "stability": {"resources": [{"id": "x", "source": "thread_count"}]}}
	equal(node.start_session(bad)[0]["reason"], "source_unknown", "a thread counter is not a source")
	equal(node.capture.session.state, "stopped", "the performance capture that had started was stopped again")
	equal(_files(folder), [], "and left no file and no spool")
	equal(node.start_session({"kinds": ["video"]})[0], {"code": "exporter.config_invalid", "key": "kinds"}, "an unknown kind")
	equal(node.start_session({"kinds": "input"})[0], {"code": "exporter.config_invalid", "key": "kinds"}, "kinds is a list")
	equal(node.start_session({"folder": "e4-all-or-nothing", "kinds": ["stability"]})[0]["reason"], "none_declared", "no counter declared")
	equal(node.start_session({"folder": "e4-all-or-nothing", "kinds": ["input"]})[0]["reason"], "none_declared", "no device declared")
	var good = {"folder": "e4-all-or-nothing", "stem": "an", "kinds": ["performance"]}
	equal(node.start_session(good), [], "a later start works")
	node.stop_session()
	node.free()


func test_the_kinds_come_from_the_setting_when_the_call_names_none() -> void:
	_clean("e4-kinds")
	var key = "shipcheck/capture/kinds"
	ProjectSettings.set_setting(key, ["stability"])
	var node = Shipcheck.new()
	var options = _stability_options()
	options.erase("kinds")
	options["folder"] = "e4-kinds"
	equal(node.start_session(options), [], "started from the setting")
	equal(node.capture.session.state, "idle", "the performance capture did not start")
	equal(node.stability.session.state, "running", "the series did")
	node.stop_session()
	ProjectSettings.set_setting(key, null)
	node.free()


func test_the_input_events_of_the_engine_become_the_raw_rows_of_the_mapped_controls() -> void:
	var folder = _clean("e4-input")
	var base = OS.get_ticks_usec() + 1000000  # the recording begins at the engine clock: the synthetic times come after it
	_actions(true)
	var node = Shipcheck.new()
	var options = {"folder": "e4-input", "stem": "in", "kinds": ["input"], "input": {"devices": DEVICES, "name": "node", "profile": "headless"}}
	equal(node.start_session(options), [], "started")
	var motion = InputEventJoypadMotion.new()
	motion.axis = 0
	motion.axis_value = 0.3
	check(node.handle_event(motion, base + 0), "a stick on any pad")
	motion = InputEventJoypadMotion.new()
	motion.axis = 1
	motion.axis_value = -0.5
	motion.device = 0
	check(not node.handle_event(motion, base + 100), "the second axis is for pad 1 only")
	motion.device = 1
	check(node.handle_event(motion, base + 200), "and pad 1 gives it")
	motion = InputEventJoypadMotion.new()
	motion.axis = 5
	motion.axis_value = 1.0
	check(node.handle_event(motion, base + 300), "a trigger")
	motion = InputEventJoypadMotion.new()
	motion.axis = 2
	motion.axis_value = 1.0
	check(not node.handle_event(motion, base + 400), "an axis nobody mapped")
	var button = InputEventJoypadButton.new()
	button.button_index = 0
	button.pressed = true
	check(node.handle_event(button, base + 500), "a pad button")
	var key = InputEventKey.new()
	key.physical_scancode = KEY_SPACE
	key.pressed = true
	check(node.handle_event(key, base + 600), "a key by its position")
	key = InputEventKey.new()
	key.physical_scancode = KEY_SPACE
	key.pressed = true
	key.echo = true
	check(not node.handle_event(key, base + 700), "a key repeat is not a change")
	key = InputEventKey.new()
	key.scancode = KEY_SPACE
	key.pressed = true
	check(not node.handle_event(key, base + 750), "only the physical key is read")
	var click = InputEventMouseButton.new()
	click.button_index = BUTTON_LEFT
	click.pressed = true
	check(node.handle_event(click, base + 800), "a mouse button")
	check(not node.handle_event(InputEventMouseMotion.new(), base + 900), "mouse motion is not read")
	check(node.input_value("mouse", "wheel", 0.5, base + 1000), "a value the engine reports in no event")
	check(not node.input_value("mouse", "nothing", 0.5, base + 1100), "an unknown control")
	check(not node.input_value("nobody", "wheel", 0.5, base + 1200), "an unknown device")
	check(node.record_applied("mouse", "wheel", 0.25, base + 1300), "an applied value reported by the game")
	check(not node.record_applied("kb", "space", 1.0, base + 1400), "a control with no applied mapping")
	Input.action_press("e4_right", 0.75)
	Input.action_press("e4_fire")
	node.sample(base + 2000, 0.016)
	Input.action_release("e4_right")
	Input.action_release("e4_fire")
	node.sample(base + 3000, 0.016)
	var summary = node.stop_session()
	var path: String = summary["files"][0]
	var model = _model(path)
	equal(InputFormat.validate(model), [], "valid")
	equal(model["x-exporter"], Exporter.signature(), "the signature")
	equal(model["recording"], {"name": "node", "profile": "headless"}, "labels")
	equal(model["devices"][0]["controls"][1], {"name": "left_y", "type": "axis", "stick": "left"}, "the engine members are not in the file")
	var raw: Array = _since(model["events"], base)
	equal(raw, [[base + 0, 0, 0, 300000], [base + 200, 0, 1, -500000], [base + 300, 0, 2, 1000000], [base + 500, 0, 3, 1000000],
		[base + 600, 1, 0, 1000000], [base + 800, 2, 0, 1000000], [base + 1000, 2, 1, 500000]], "the raw rows, before any dead zone")
	var used: Array = _since(model["applied"], base)
	equal(used, [[base + 1300, 2, 1, 250000], [base + 2000, 0, 0, 750000], [base + 2000, 0, 3, 1000000], [base + 3000, 0, 0, 0], [base + 3000, 0, 3, 0]], "the applied rows: the actions as the game read them")
	equal(summary["notes"], [{"code": "exporter.event_dropped", "count": 2, "reason": "unknown_control"}, {"code": "exporter.event_dropped", "count": 1, "reason": "not_mapped"}], "what was refused is counted")
	_actions(false)
	node.free()
	check(folder != "", "folder")


func test_the_input_of_the_node_gives_it_the_events_and_a_poll_never_contradicts_one() -> void:
	var folder = _clean("e4-signal")
	_actions(true)
	var tree: SceneTree = Engine.get_main_loop()
	var node = Shipcheck.new()
	tree.root.add_child(node)
	equal(node.pause_mode, Node.PAUSE_MODE_PROCESS, "a paused game is still recorded")
	equal(node.start_session({"folder": "e4-signal", "stem": "sg", "kinds": ["input"], "input": {"devices": DEVICES}}), [], "started")
	var key = InputEventKey.new()
	key.physical_scancode = KEY_SPACE
	key.pressed = true
	node._input(key)
	var base = OS.get_ticks_usec() + 1000000
	node.sample(base, 0.016)  # the first poll is a baseline: nothing is written
	node.sample(base + 1000, 0.016)  # the pads and the mouse button are at rest: no change, no row
	var summary = node.stop_session()
	var model = _model(summary["files"][0])
	var rows: Array = _where(_where(model["events"], 1, 1), 3, 1000000)
	equal(rows.size(), 1, "the key arrived through _input")
	equal(_since(model["events"], base).size(), 0, "a poll of controls at rest writes no row")
	equal(node._input_poll.size(), 5, "the three pad axes, the pad button and the mouse button are polled; the physical key is not")
	tree.root.remove_child(node)
	node.free()
	_actions(false)
	check(folder != "", "folder")


func test_a_mapping_that_is_wrong_or_names_a_missing_action_starts_nothing() -> void:
	_clean("e4-map")
	_actions(false)
	var node = Shipcheck.new()
	equal(node.start_session({"folder": "e4-map", "kinds": ["input"], "input": {"devices": DEVICES}})[0], {"code": "exporter.input_action_missing", "action": "e4_left", "device": "pad", "control": "left_x"}, "an action that is not in the InputMap")
	equal(node.recording.session.state, "idle", "nothing started")
	var odd = [{"id": "pad", "kind": "gamepad", "controls": [{"name": "a", "type": "button", "source": {"joy_axis": 0}}]}]
	equal(node.start_session({"folder": "e4-map", "kinds": ["input"], "input": {"devices": odd}})[0]["reason"], "source_type", "a mapping the engine cannot read")
	equal(names(_user("e4-map")), [], "no file, no spool")
	node.free()


func test_all_three_captures_run_together_and_the_second_does_not_delete_the_first_ones_spool() -> void:
	var folder = _clean("e4-three")
	Directory.new().make_dir_recursive(folder)
	_actions(true)
	for name in ["old.perf.shipcheck-spool", "old.stab_ram.shipcheck-spool", "old.input_ev.shipcheck-spool", "keep.input_ap.json"]:
		write_text(folder.plus_file(name), "x")
	var node = Shipcheck.new()
	var options = _stability_options({"resources": [{"id": "ram", "source": "memory_static"}]})
	options["folder"] = "e4-three"
	options["stem"] = "all"
	options["kinds"] = ["performance", "stability", "input"]
	options["input"] = {"devices": DEVICES}
	equal(node.start_session(options), [], "started")
	equal(_files(folder), ["all.input_ap.shipcheck-spool", "all.input_ev.shipcheck-spool", "all.perf.shipcheck-spool", "all.stab_ram.shipcheck-spool", "keep.input_ap.json"],
		"the old spool files of the three kinds are gone, the live ones of all three are there")
	var base = OS.get_ticks_usec() + 1000000
	for i in 5:
		node.sample(base + i * 1000000, 0.016)
	var summary = node.stop_session()
	equal(summary["state"], "stopped", "stopped")
	equal(_file_names(summary["files"]), ["all-001.perf-capture.json", "all-001.session-stability.json", "all-001.input-sequence.json"], "one file of each, the same stem")
	var discarded: Array = _notes_of(summary["notes"], "exporter.spool_discarded")
	equal(discarded.size(), 3, "the three leftovers were said, once each")
	equal(PerfFormat.validate(_model(summary["files"][0])), [], "the performance capture is valid")
	equal(StabilityFormat.validate(_model(summary["files"][1])), [], "the series is valid")
	equal(InputFormat.validate(_model(summary["files"][2])), [], "the recording is valid")
	equal(_spools(folder), [], "no spool is left")
	_actions(false)
	node.free()


func test_the_capture_of_the_first_kind_that_ends_does_not_end_the_others() -> void:
	_clean("e4-exhaust")
	var node = Shipcheck.new()
	var options = _stability_options({"resources": [{"id": "pool", "kind": "other", "unit": "count"}], "interval_ms": 100})
	options["folder"] = "e4-exhaust"
	options["kinds"] = ["performance", "stability"]
	options["max_segments"] = 1
	options["max_frames"] = 2
	equal(node.start_session(options), [], "started")
	node.counter("pool", 1)
	for i in 5:
		node.sample(1000000 + i * 1000000, 0.016)
	equal(node.capture.session.state, "exhausted", "the performance capture reached its file")
	equal(node.stability.session.state, "running", "the series goes on")
	node.counter("pool", 2)
	node.sample(10000000, 0.016)
	var summary = node.stop_session()
	equal(summary["state"], "exhausted", "the summary says the worst state")
	equal(summary["files"].size(), 2, "one file of each")
	equal(_model(summary["files"][1])["resources"][0]["samples"].size(), 6, "the series kept every sample")
	node.free()


func _child(folder: String) -> Dictionary:
	return child("res://tests/support/input_main.gd", [folder], "child-e4")


func test_real_input_events_reach_the_recording_even_when_a_game_node_marks_them_handled() -> void:
	var folder = _clean("child-e4-input")
	var run = _child("child-e4-input")
	equal(run["code"], 0, "the game exits normally: " + run["output"].left(400))
	check(not has(run["output"], "PROBLEMS"), "started: " + run["output"].left(300))
	equal(_files(folder), ["inp-001.input-sequence.json", "inp-001.session-stability.json"], "one file of each, no spool: " + tail(run["output"], 600))
	var model = _model(folder.plus_file("inp-001.input-sequence.json"))
	equal(InputFormat.validate(model), [], "the recording is valid")
	var x: Array = _col(_where(model["events"], 2, 0), 3)
	equal(x, [0, 300000, 750000, 0], "the raw stick, before the action's dead zone of 0.5, from real events")
	var a: Array = _col(_where(model["events"], 2, 1), 3)
	equal(a, [0, 1000000, 0], "the button")
	var used: Array = _col(_where(model["applied"], 2, 0), 3)
	equal(used, [0, 500000, 0], "the value the game used: 0.3 is inside the dead zone and 0.75 is rescaled to 0.5")
	var fired: Array = _col(_where(model["applied"], 2, 1), 3)
	equal(fired, [0, 1000000, 0], "the action was pressed")
	var series = _model(folder.plus_file("inp-001.session-stability.json"))
	equal(StabilityFormat.validate(series), [], "the series is valid")
	check(series["resources"][0]["samples"].size() >= 1, "at least one sample of the engine's own clock")
	check(has(run["output"], "shipcheck: wrote"), "the summary is in the log")


## Pad 1's second axis at `axis` and the left mouse button, as engine events (a pad that is not connected has no state to poll,
## so the source of the test names pad 1).
func _inject(axis: float, pressed: bool) -> void:
	var motion = InputEventJoypadMotion.new()
	motion.device = 1
	motion.axis = 1
	motion.axis_value = axis
	Input.parse_input_event(motion)
	var click = InputEventMouseButton.new()
	click.button_index = BUTTON_LEFT
	click.pressed = pressed
	Input.parse_input_event(click)
	Input.flush_buffered_events()


func test_the_poll_sees_a_change_of_the_pad_that_no_event_reached_the_node() -> void:
	_clean("e4-poll")
	_actions(true)
	var node = Shipcheck.new()  # not in the tree: _input is never called, only the poll can see the pad
	equal(node.start_session({"folder": "e4-poll", "stem": "pl", "kinds": ["input"], "input": {"devices": DEVICES}}), [], "started")
	var base = OS.get_ticks_usec() + 1000000
	node.sample(base, 0.016)  # the baseline of every polled control
	_inject(0.6, true)
	node.sample(base + 1000, 0.016)
	_inject(0.0, false)
	node.sample(base + 2000, 0.016)
	var model = _model(node.stop_session()["files"][0])
	equal(_since(model["events"], base), [[base + 1000, 0, 1, 600000], [base + 1000, 2, 0, 1000000], [base + 2000, 0, 1, 0], [base + 2000, 2, 0, 0]], "the polled changes, one row each, at the frame's time")
	_actions(false)
	node.free()


func test_a_source_without_a_pad_polls_the_connected_pads_and_one_with_a_pad_polls_that_pad() -> void:
	# The documented limit: with two pads and no `joy_device` the poll reads the pad that moves most while `_input` reports
	# the event's own pad, so a second row with the other pad's value is possible. Pinned here: which pads are polled.
	var node = Shipcheck.new()
	equal(node._pads(-1), Input.get_connected_joypads(), "no joy_device: every connected pad")
	equal(node._pads(2), [2], "a joy_device: that pad, connected or not")
	equal(node._any_pad_axis(0, -1), 0.0, "no pad connected here: nothing to read")
	node.free()
