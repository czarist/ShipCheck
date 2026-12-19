extends "res://tests/case.gd"
## The runtime node with the audio cue log (addons/shipcheck/runtime/shipcheck.gd): the calls a game makes, the
## catalogue from the options, the settings and a `CueTable` resource, the direction helpers on real nodes
## (checked in Godot 4.8 headless), and what the engine does and does not offer for an automatic hook.

const CueTable = preload("res://addons/shipcheck/runtime/cue_table.gd")
const Format = preload("res://addons/shipcheck/core/formats/audio_cues.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Shipcheck = preload("res://addons/shipcheck/runtime/shipcheck.gd")

const CUES := [
	{"id": "step", "role": "gameplay", "alternatives": ["arrow"], "directional": true},
	{"id": "door", "role": "gameplay", "alternatives": ["door_anim"], "windowMs": 500},
	{"id": "wind", "role": "flavor", "alternatives": []},
]
const VISUALS := ["arrow", "door_anim"]


func _user(relative: String) -> String:
	return ProjectSettings.globalize_path("user://").path_join(relative)


func _clean(relative: String) -> String:
	var path := _user(relative)
	if DirAccess.dir_exists_absolute(path):
		OS.execute("rm", ["-rf", path])
	return path


func _model(path: String) -> Dictionary:
	return Model.from_json(read_text(path))["value"]


func _options(folder: String, audio: Dictionary = {}) -> Dictionary:
	var given := {"cues": CUES, "visuals": VISUALS, "name": "node run", "build": "e5"}
	given.merge(audio, true)
	return {"folder": folder, "stem": "au", "kinds": ["audio"], "audio": given}


func test_a_log_through_the_node_is_a_valid_file_and_the_calls_cost_nothing_when_no_log_runs() -> void:
	var folder := _clean("e5-node")
	var node := Shipcheck.new()
	equal([node.cue("step", 3, 10), node.visual("arrow", 3, 11)], [false, false], "no capture, no row, no error")
	equal(node.start_session(_options("e5-node")), [], "started")
	equal(node.audio.session.max_segments, 6, "six files, the backend's number for a log")
	check(node.cue("step", 3, 1000), "a sound at an explicit time")
	check(node.visual("arrow", 3, 1050), "its visual")
	check(not node.cue("step", 0, 2000), "a directional cue with no direction is refused at the call")
	check(node.cue("wind"), "a sound at the engine's clock")
	node.sample(5000, 0.016)
	var summary := node.stop_session()
	equal(summary["state"], "stopped", "stopped")
	equal(summary["files"], [folder.path_join("au-001.audio-cues.json")], "one file")
	var model := _model(summary["files"][0])
	equal(Format.validate(model), [], "valid")
	equal(model["log"], {"name": "node run", "engine": "godot 4.8 stable", "build": "e5"}, "labels and the engine")
	equal(model["audioEvents"].size(), 2, "two sounds")
	equal(model["audioEvents"][0], [1000, 0, 3], "index and sector as declared")
	equal(model["visualEvents"], [[1050, 0, 3]], "the visual")
	check(model["audioEvents"][1][0] > 0, "the engine clock is in microseconds")
	equal(summary["notes"], [{"code": "exporter.direction_mismatch", "count": 1, "cue": "step"}], "the refusal is counted")
	equal(node.cue("wind"), false, "after the stop nothing is taken")
	node.free()


func test_the_catalogue_comes_from_the_settings_when_the_call_gives_none() -> void:
	_clean("e5-settings")
	ProjectSettings.set_setting("shipcheck/audio/cues", CUES)
	ProjectSettings.set_setting("shipcheck/audio/visuals", VISUALS)
	ProjectSettings.set_setting("shipcheck/audio/window_ms", 300)
	var node := Shipcheck.new()
	var options := {"folder": "e5-settings", "stem": "st", "kinds": ["audio"]}
	equal(node.start_session(options), [], "started from the settings")
	equal(node.audio._gap, 500000, "the window setting and the cue windows give the quiet gap")
	node.cue("wind", 0, 1)
	var model := _model(node.stop_session()["files"][0])
	equal(model["cues"], CUES, "the catalogue as declared, nothing added")
	for key in ["cues", "visuals", "window_ms"]:
		ProjectSettings.set_setting("shipcheck/audio/" + key, null)
	equal(node.start_session(options)[0], {"code": "exporter.config_invalid", "key": "cues"}, "nothing declared, nothing started")
	node.free()


func test_the_catalogue_comes_from_a_cue_table_resource() -> void:
	var folder := _clean("e5-table")
	var table := CueTable.new()
	for cue in CUES:
		table.cues.append(cue)
	table.visuals = PackedStringArray(VISUALS)
	var path := "user://e5-table.tres"
	equal(ResourceSaver.save(table, path), OK, "the developer's table saved as a .tres")
	var node := Shipcheck.new()
	equal(node.start_session(_options("e5-table", {"cues": [], "visuals": [], "table": path})), [], "started from the table")
	node.cue("door", 0, 7)
	var model := _model(node.stop_session()["files"][0])
	equal(model["cues"], CUES, "the table's cues, role included")
	equal(model["visuals"], VISUALS, "and its visuals")
	equal(Array(DirAccess.get_files_at(folder)), ["au-001.audio-cues.json"], "one file")
	equal(node.start_session(_options("e5-table", {"cues": [], "visuals": [], "table": "user://missing.tres"})), [{"code": "exporter.config_invalid", "key": "table"}], "a table that is not there")
	equal(node.start_session(_options("e5-table", {"cues": [], "visuals": [], "table": "res://project.godot"})), [{"code": "exporter.config_invalid", "key": "table"}], "a resource that is not a table")
	var bare := CueTable.new()
	bare.cues.append({"id": "boom", "alternatives": []})
	ResourceSaver.save(bare, "user://e5-bare.tres")
	equal(node.start_session(_options("e5-table", {"cues": [], "visuals": [], "table": "user://e5-bare.tres"})), [{"code": "exporter.cue_role_missing", "cue": "boom"}], "a table with no role is refused, never given one")
	node.free()


func test_a_log_runs_beside_the_other_captures_and_all_start_or_none() -> void:
	var folder := _clean("e5-together")
	var node := Shipcheck.new()
	var options := _options("e5-together")
	options["kinds"] = ["performance", "audio"]
	options["metrics"] = ["memoryBytes"]
	equal(node.start_session(options), [], "started")
	node.cue("wind", 0, 100)
	node.sample(1000, 0.016)
	var summary := node.stop_session()
	equal(summary["files"].size(), 2, "one file of each")
	equal(Array(DirAccess.get_files_at(folder)).size(), 2, "and nothing else, no spool")
	var bad := _options("e5-together", {"cues": [{"id": "x", "alternatives": []}]})
	bad["kinds"] = ["performance", "audio"]
	equal(node.start_session(bad)[0]["code"], "exporter.cue_role_missing", "the log refuses")
	equal(node.capture.session.state, "stopped", "the capture that had started was stopped again")
	node.free()


func test_the_helpers_give_the_sector_of_a_source_for_2d_and_3d_listeners() -> void:
	var here := Vector2(100, 100)
	equal([Shipcheck.direction_2d(here, Vector2(100, 0)), Shipcheck.direction_2d(here, Vector2(200, 100)), Shipcheck.direction_2d(here, Vector2(100, 200)), Shipcheck.direction_2d(here, Vector2(0, 100))], [1, 3, 5, 7], "above, right, below, left on the screen")
	equal([Shipcheck.direction_2d(here, Vector2(200, 0)), Shipcheck.direction_2d(here, Vector2(0, 0)), Shipcheck.direction_2d(here, here)], [2, 8, 0], "front right, front left, and none at the listener")
	equal(Shipcheck.direction_2d(here, Vector2(200, 100), Vector2.RIGHT), 1, "facing right, the same source is ahead")
	equal(Shipcheck.direction_2d(here, Vector2(100, 200), Vector2.UP), 5, "an explicit facing up")
	var camera := Transform3D.IDENTITY
	equal([Shipcheck.direction_3d(camera, Vector3(0, 0, -5)), Shipcheck.direction_3d(camera, Vector3(5, 0, 0)), Shipcheck.direction_3d(camera, Vector3(0, 0, 5)), Shipcheck.direction_3d(camera, Vector3(-5, 0, 0))], [1, 3, 5, 7], "Godot 3D looks along -Z with +X to the right")
	equal([Shipcheck.direction_3d(camera, Vector3(0, 5, 0)), Shipcheck.direction_3d(camera, Vector3(3, 100, -3))], [0, 2], "straight above has no direction; elevation does not count otherwise")
	var turned := Transform3D(Basis(Vector3.UP, PI / 2.0), Vector3(10, 0, 0))
	equal([Shipcheck.direction_3d(turned, Vector3(5, 0, 0)), Shipcheck.direction_3d(turned, Vector3(10, 0, -5))], [1, 3], "a camera turned a quarter round to the left looks along -X; -Z is then on its right")


func test_the_helpers_read_real_nodes_in_the_tree() -> void:
	var tree: SceneTree = Engine.get_main_loop()
	var node := Shipcheck.new()
	var camera := Camera2D.new()
	var source := Node2D.new()
	tree.root.add_child(camera)
	tree.root.add_child(source)
	camera.global_position = Vector2(100, 100)
	source.global_position = Vector2(100, 0)
	equal(node.direction_between(camera, source), 1, "Camera2D and Node2D: above")
	source.global_position = Vector2(200, 100)
	equal(node.direction_between(camera, source), 3, "on the right")
	camera.rotation = PI / 2.0
	equal(node.direction_between(camera, source), 1, "a camera turned a quarter clockwise faces right")
	var camera3d := Camera3D.new()
	var emitter := Node3D.new()
	tree.root.add_child(camera3d)
	tree.root.add_child(emitter)
	emitter.global_position = Vector3(0, 0, -4)
	equal(node.direction_between(camera3d, emitter), 1, "Camera3D and Node3D: ahead")
	emitter.global_position = Vector3(4, 0, 0)
	equal(node.direction_between(camera3d, emitter), 3, "on the right")
	camera3d.rotation.y = PI
	equal(node.direction_between(camera3d, emitter), 7, "a camera turned right round has it on its left")
	equal(node.direction_between(camera, emitter), 0, "a 2D listener and a 3D source: no answer")
	equal(node.direction_between(node, source), 0, "a node that is neither")
	for item in [camera, source, camera3d, emitter]:
		tree.root.remove_child(item)
		item.free()
	node.free()


func test_godot_4_8_has_no_signal_for_the_start_of_a_sound_so_no_automatic_hook_is_offered() -> void:
	# The only signal of the three player classes is `finished`: nothing fires when a sound starts, and the
	# property `playing` can only be polled (a sound that starts and ends between two polls is never seen).
	for name in ["AudioStreamPlayer", "AudioStreamPlayer2D", "AudioStreamPlayer3D"]:
		var own := []
		for signal_info in ClassDB.class_get_signal_list(name, true):
			own.append(signal_info["name"])
		equal(own, ["finished"], name + " has only `finished`")
		check(ClassDB.class_has_method(name, "play", true), name + " has play()")
		check(ClassDB.class_has_method(name, "is_playing", true), name + " has is_playing()")
