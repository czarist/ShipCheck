extends "res://tests/case.gd"
## The runtime node (addons/shipcheck/runtime/shipcheck.gd), the engine glue over the capture core, driven
## headless: a synthetic session through `sample`, a scene change seen through `SceneTree.current_scene`,
## the finish when the node leaves the tree, and the command-line switch in a child Godot process.

const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Format = preload("res://addons/shipcheck/core/formats/performance_budget.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Shipcheck = preload("res://addons/shipcheck/runtime/shipcheck.gd")

const SCENES = {"res://a.tscn": "alpha", "res://b.tscn": "beta"}


func _user(relative: String) -> String:
	return ProjectSettings.globalize_path("user://").plus_file(relative)


func _clean(relative: String) -> String:
	var path = _user(relative)
	if Directory.new().dir_exists(path):
		OS.execute("rm", ["-rf", path])
	return path


func _model(path: String) -> Dictionary:
	return Model.from_json(read_text(path))["value"]


func test_a_session_through_the_node_is_a_valid_file_with_the_engine_values() -> void:
	var folder = _clean("rt-direct")
	var node = Shipcheck.new()
	var options = {"folder": "rt-direct", "stem": "rt", "metrics": ["drawCalls", "memoryBytes"], "scenes": SCENES,
		"budget": {"default": {"minFps": 30, "sustainMs": 1000}}, "max_segments": 2, "hardware": "test rig", "name": "headless run"}
	equal(node.start_session(options), [], "started")
	equal(node.start_session(options), [{"code": "exporter.capture_already_running"}], "a second start")
	check(node.mark_scene("res://a.tscn", 1000), "scene a")
	for i in 20:
		node.sample(2000 + i * 16667, 0.016667)
	check(not node.mark_scene("res://c.tscn", 400000), "a scene not in the table")
	check(node.mark_scene("res://b.tscn", 400001), "scene b")
	for i in 20:
		node.sample(500000 + i * 16667, 0.016667)
	var summary = node.stop_session()
	equal(summary["state"], "stopped", "stopped")
	equal(summary["files"], [folder.plus_file("rt-001.perf-capture.json")], "one file")
	var model = _model(summary["files"][0])
	equal(Format.validate(model), [], "valid")
	equal(model["x-exporter"], Exporter.signature(), "the signature")
	equal(model["capture"], {"name": "headless run", "engine": "godot 3.6 stable", "hardware": "test rig"}, "labels, hardware only because the developer set it")
	equal(model["scenes"], ["alpha", "beta"], "scenes")
	equal(model["markers"], [[1000, 0], [400001, 1]], "markers")
	equal(model["metrics"], ["drawCalls", "memoryBytes"], "metrics")
	equal(model["frames"].size(), 40, "frames")
	for row in model["frames"]:
		equal(row[1], 16667, "the frame time of the engine, in microseconds")
		equal(row[2], 0, "the dummy renderer counts no draw calls")
		check(row[3] > 1000000, "the engine's static memory: %d" % row[3])
	equal(node.stop_session()["files"].size(), 1, "stopping twice changes nothing")
	node.free()


func test_the_frame_time_is_divided_by_the_time_scale() -> void:
	_clean("rt-scale")
	var node = Shipcheck.new()
	equal(node.start_session({"folder": "rt-scale", "stem": "sc", "metrics": ["memoryBytes"]}), [], "started")
	Engine.time_scale = 0.5
	node.sample(100, 0.008)
	Engine.time_scale = 0.0
	node.sample(200, 0.008)
	Engine.time_scale = 1.0
	var model = _model(node.stop_session()["files"][0])
	equal(model["frames"].size(), 1, "a frame with no time scale is dropped, not invented")
	equal(model["frames"][0][1], 16000, "0.008 s at half speed is 16 ms of the machine")
	node.free()


func test_the_current_scene_gives_the_markers_and_leaving_the_tree_finishes_the_files() -> void:
	var folder = _clean("rt-tree")
	var tree: SceneTree = Engine.get_main_loop()
	var node = Shipcheck.new()
	tree.root.add_child(node)
	equal(node.capture.session.state, "idle", "added to the tree: nothing starts by itself")
	equal(node.start_session({"folder": "rt-tree", "stem": "tr", "scenes": SCENES, "metrics": ["memoryBytes"]}), [], "started")
	var first = Node.new()
	first.filename = "res://a.tscn"
	var second = Node.new()
	second.filename = "res://b.tscn"
	tree.root.add_child(first)
	tree.root.add_child(second)
	tree.current_scene = first
	node.sample(1000, 0.016)
	node.sample(2000, 0.016)
	tree.current_scene = second
	node.sample(3000, 0.016)
	tree.current_scene = null
	first.free()
	second.free()
	tree.root.remove_child(node)
	node.free()
	var files = names(folder)
	equal(Array(files), ["tr-001.perf-capture.json"], "the file was written when the node left the tree")
	var model = _model(folder.plus_file(files[0]))
	equal(model["markers"], [[1000, 0], [3000, 1]], "a marker for each scene, at the frame's time")
	equal(Format.validate(model), [], "valid")


func test_a_start_outside_the_user_folder_is_refused() -> void:
	var node = Shipcheck.new()
	for folder in ["../escape", "/tmp/abs", "a/../../b", "c:/x"]:
		var problems = node.start_session({"folder": folder, "stem": "no"})
		equal(problems.size(), 1, folder)
		equal(problems[0]["code"], "exporter.destination_refused", folder + " is refused")
	equal(node.capture.session.state, "idle", "idle")
	equal(node.stop_session()["files"], [], "nothing to stop")
	node.free()


func test_a_start_without_a_valid_stem_or_with_a_bad_table_is_refused() -> void:
	var node = Shipcheck.new()
	equal(node.start_session({"folder": "rt-bad", "stem": "a b"})[0]["code"], "exporter.name_invalid", "a stem")
	equal(node.start_session({"folder": "rt-bad", "stem": "ok", "scenes": {"a.tscn": "Bad"}})[0]["code"], "exporter.scene_id_invalid", "a scene id")
	node.free()


func _child(args: Array) -> Dictionary:
	return child("res://tests/support/session_main.gd", args)


func test_the_switch_starts_a_capture_in_a_game_process_and_a_normal_quit_finishes_it() -> void:
	var folder = _clean("child-on")
	var run = _child(["--shipcheck-capture", "--shipcheck-out=child-on", "--shipcheck-session=cli", "--shipcheck-max-segments=2"])
	equal(run["code"], 0, "the game exits normally: " + run["output"].left(400))
	var files = Array(names(folder))
	equal(files, ["cli-001.perf-capture.json"], "one file, no spool: " + tail(run["output"], 600))
	var model = _model(folder.plus_file(files[0]))
	equal(Format.validate(model), [], "valid")
	equal(model["scenes"], ["session"], "no scene table: the whole session")
	check(model["frames"].size() >= 20, "frames of the engine's own loop: %d" % model["frames"].size())
	check(has(run["output"], "shipcheck: wrote"), "the summary is in the log")


func test_without_the_switch_nothing_is_captured_and_a_typo_starts_nothing() -> void:
	var folder = _clean("child-off")
	var run = _child(["--shipcheck-out=child-off", "--shipcheck-session=cli"])
	equal(run["code"], 0, "exits normally")
	check(not Directory.new().dir_exists(folder), "no folder was created")
	check(not has(run["output"], "shipcheck:"), "and the log is silent")
	run = _child(["--shipcheck-capture", "--shipcheck-out=child-off", "--shipcheck-captur"])
	equal(run["code"], 0, "exits normally with a typo")
	check(not Directory.new().dir_exists(folder), "a typo starts nothing")
	check(has(run["output"], "exporter.switch_invalid"), "and says why: " + run["output"].left(300))


func test_the_node_decides_on_the_build_and_the_setting_it_is_given_and_reads_both_from_the_engine() -> void:
	var node = Shipcheck.new()
	equal(node.start_decision(false, false), [{"code": "exporter.capture_release_blocked"}], "a release build with the setting unset")
	equal(node.start_decision(false, true), [], "a release build with the explicit opt-in")
	equal(node.start_decision(true, false), [], "a debug build")
	var key = "shipcheck/capture/allow_in_release"
	ProjectSettings.set_setting(key, null)
	equal(node.build_flags(), {"debug_build": OS.is_debug_build(), "allow_release": false}, "the setting unset")
	ProjectSettings.set_setting(key, true)
	equal(node.build_flags(), {"debug_build": OS.is_debug_build(), "allow_release": true}, "the setting on")
	ProjectSettings.set_setting(key, null)
	node.free()


func test_e55_a_folder_with_a_null_character_is_refused_and_no_other_folder_is_made() -> void:
	# Godot 3 keeps a null character in a String read from JSON, and the file system stops there: "sub" would be used.
	var folder = _clean("rt-nul")
	var node = Shipcheck.new()
	var relative = JSON.parse('"rt-nul\\u0000x"').result
	equal(node.start_session({"folder": relative, "stem": "nul"}), [{"code": "exporter.destination_refused", "destination": relative}], "refused")
	check(not Directory.new().dir_exists(folder), "no folder of the part before the null character")
	node.free()
