extends "res://tests/case.gd"
## E60: a game keeps the dictionaries and arrays it gave at start (GDScript 1 shares them by reference) and may
## change them during a capture. Each case runs twice, left alone and changed after `start`, and both must give
## the same files and notes, with no engine error.

const AudioCapture = preload("res://addons/shipcheck/core/capture/audio_capture.gd")
const InputCapture = preload("res://addons/shipcheck/core/capture/input_capture.gd")
const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const Shipcheck = preload("res://addons/shipcheck/runtime/shipcheck.gd")
const StabilityCapture = preload("res://addons/shipcheck/core/capture/stability_capture.gd")


func _config(folder: String, extra: Dictionary) -> Dictionary:
	var config = {"requested": true, "debug_build": true, "folder": folder, "stem": "s", "signature": ""}
	for key in extra:
		config[key] = extra[key]
	return config


## Every file of the folder by name with its text, then the state and the codes of the notes.
func _result(folder: String, summary: Dictionary) -> String:
	var files = names(folder)
	var out = ""
	for name in files:
		out += name + "\n" + read_text(folder.plus_file(name))
	var codes = []
	for note in summary["notes"]:
		codes.append(note["code"])
	return out + summary["state"] + " " + ",".join(PoolStringArray(codes))


# ------------------------------------------------------------------------------------------------ performance

func _perf_tables() -> Dictionary:
	return {"scenes": {"A": "menu", "B": "level_1"}, "budget": {"default": {"minFps": 30}}, "metrics": ["drawCalls", "memoryBytes"], "max_frames": 2}


func _perf(change: String = "") -> String:
	var folder = scratch("owned-perf")
	var tables = _perf_tables()
	var capture = PerfCapture.new()
	equal(capture.start(_config(folder, tables)), [], "starts")
	if change != "":
		call(change, tables)
	capture.scene(0, "A")
	capture.frame(1, 16000, 1, 2)
	capture.scene(20000, "B")
	capture.frame(20001, 16000, 3, 4)
	capture.frame(40000, 16000, 5, 6)  # a second file: the header is written again
	return _result(folder, capture.stop())


func _perf_same(change: String) -> void:
	equal(_perf(change), _perf(), "the same files")


func test_regression_a_scene_id_changed_during_a_capture_does_not_change_the_file() -> void:
	_perf_same("_change_regression_a_scene_id_changed_during_a_capture_does_not_change_the_file")


func test_regression_a_scene_value_replaced_by_a_number_during_a_capture_does_not_fail() -> void:
	_perf_same("_change_regression_a_scene_value_replaced_by_a_number_during_a_capture_does_not_fail")


func test_regression_a_scene_removed_during_a_capture_is_still_marked() -> void:
	_perf_same("_change_regression_a_scene_removed_during_a_capture_is_still_marked")


func test_regression_a_budget_edited_during_a_capture_does_not_reach_the_file() -> void:
	_perf_same("_change_regression_a_budget_edited_during_a_capture_does_not_reach_the_file")


func test_regression_a_metrics_list_cleared_during_a_capture_does_not_fail() -> void:
	_perf_same("_change_regression_a_metrics_list_cleared_during_a_capture_does_not_fail")


# ------------------------------------------------------------------------------------------------ audio

func _audio_tables() -> Dictionary:
	return {"cues": [{"id": "beep", "role": "gameplay", "alternatives": ["icon"]}, {"id": "boom", "role": "gameplay", "alternatives": ["flash"]}],
		"visuals": ["icon", "flash"], "max_audio": 1}


func _audio(change: String = "") -> String:
	var folder = scratch("owned-audio")
	var tables = _audio_tables()
	var capture = AudioCapture.new()
	equal(capture.start(_config(folder, tables)), [], "starts")
	if change != "":
		call(change, tables)
	capture.cue(1000, "boom")
	capture.visual(1001, "flash")
	capture.cue(2000000, "beep")
	return _result(folder, capture.stop())


func _audio_same(change: String) -> void:
	equal(_audio(change), _audio(), "the same files")


func test_regression_a_cue_removed_during_a_capture_does_not_shift_the_catalogue() -> void:
	_audio_same("_change_regression_a_cue_removed_during_a_capture_does_not_shift_the_catalogue")


func test_regression_the_alternatives_edited_during_a_capture_do_not_reach_the_file() -> void:
	_audio_same("_change_regression_the_alternatives_edited_during_a_capture_do_not_reach_the_file")


func test_regression_a_visual_removed_during_a_capture_does_not_shift_the_catalogue() -> void:
	_audio_same("_change_regression_a_visual_removed_during_a_capture_does_not_shift_the_catalogue")


# ------------------------------------------------------------------------------------------------ input

func _input_tables() -> Dictionary:
	return {"devices": [{"id": "pad", "kind": "gamepad", "controls": [{"name": "a", "type": "button"}, {"name": "b", "type": "button"}]}], "max_rows": 4}


func _input_run(change: String = "") -> String:
	var folder = scratch("owned-input")
	var tables = _input_tables()
	var capture = InputCapture.new()
	equal(capture.start(_config(folder, tables)), [], "starts")
	if change != "":
		call(change, tables)
	capture.begin(0)
	capture.event(10, 0, 1, 1000000)
	capture.event(20, 0, 0, 1000000)
	capture.event(30, 0, 1, 0)
	return _result(folder, capture.stop())


func _input_same(change: String) -> void:
	equal(_input_run(change), _input_run(), "the same files")


func test_regression_a_control_removed_during_a_recording_stays_in_the_header() -> void:
	_input_same("_change_regression_a_control_removed_during_a_recording_stays_in_the_header")


func test_regression_a_control_renamed_during_a_recording_keeps_its_name() -> void:
	_input_same("_change_regression_a_control_renamed_during_a_recording_keeps_its_name")


# ------------------------------------------------------------------------------------------------ stability

func _stability(change: String = "") -> String:
	var folder = scratch("owned-stability")
	var tables = {"resources": [{"id": "one", "kind": "objects", "unit": "count"}, {"id": "two", "kind": "objects", "unit": "count"}], "max_samples": 2}
	var capture = StabilityCapture.new()
	equal(capture.start(_config(folder, tables)), [], "starts")
	if change != "":
		call(change, tables)
	for t in 3:
		capture.sample(0, t * 1000, 1)
		capture.sample(1, t * 1000, 2)
		capture.sample(2, t * 1000, 3)  # not declared: dropped, also after the game adds a third
	return _result(folder, capture.stop())


func _stability_same(change: String) -> void:
	equal(_stability(change), _stability(), "the same files")


func test_regression_a_resource_added_during_a_capture_does_not_fail() -> void:
	_stability_same("_change_regression_a_resource_added_during_a_capture_does_not_fail")


func test_regression_a_resource_removed_during_a_capture_stays_in_the_file() -> void:
	_stability_same("_change_regression_a_resource_removed_during_a_capture_stays_in_the_file")


func test_regression_a_resource_renamed_during_a_capture_keeps_its_id() -> void:
	_stability_same("_change_regression_a_resource_renamed_during_a_capture_keeps_its_id")


# ------------------------------------------------------------------------------------------------ the node

func _node_run(change: String = "") -> String:
	var folder = ProjectSettings.globalize_path("user://").plus_file("e60-node")
	if dir_exists(folder):
		OS.execute("rm", ["-rf", folder])
	var options = {"folder": "e60-node", "stem": "s", "kinds": ["performance", "audio"], "metrics": [],
		"scenes": {"A": "menu", "B": "level_1"}, "budget": {"default": {"minFps": 30}}, "audio": _audio_tables()}
	options["audio"].erase("max_audio")
	var node = Shipcheck.new()
	equal(node.start_session(options), [], "started")
	if change != "":
		call(change, options)
	node.mark_scene("A", 0)
	node.sample(1000, 0.016)
	node.mark_scene("B", 20000)
	node.sample(20001, 0.016)
	node.cue("boom", 0, 1000)
	node.visual("flash", 0, 1001)
	var summary = node.stop_session()
	node.free()
	return _result(folder, summary)


func test_regression_the_node_keeps_its_tables_when_the_game_changes_them() -> void:
	equal(_node_run("_change_node"), _node_run(), "the same files")


func _change_node(o: Dictionary) -> void:
	o["scenes"]["B"] = 5
	o["budget"]["default"]["minFps"] = -1
	o["audio"]["cues"].remove(0)
	o["audio"]["visuals"].clear()


func _change_regression_a_scene_id_changed_during_a_capture_does_not_change_the_file(t: Dictionary) -> void:
	t["scenes"]["B"] = "other"


func _change_regression_a_scene_value_replaced_by_a_number_during_a_capture_does_not_fail(t: Dictionary) -> void:
	t["scenes"]["B"] = 5


func _change_regression_a_scene_removed_during_a_capture_is_still_marked(t: Dictionary) -> void:
	t["scenes"].erase("B")


func _change_regression_a_budget_edited_during_a_capture_does_not_reach_the_file(t: Dictionary) -> void:
	t["budget"]["default"]["minFps"] = -1


func _change_regression_a_metrics_list_cleared_during_a_capture_does_not_fail(t: Dictionary) -> void:
	t["metrics"].clear()


func _change_regression_a_cue_removed_during_a_capture_does_not_shift_the_catalogue(t: Dictionary) -> void:
	t["cues"].remove(0)


func _change_regression_the_alternatives_edited_during_a_capture_do_not_reach_the_file(t: Dictionary) -> void:
	t["cues"][0]["alternatives"].clear()


func _change_regression_a_visual_removed_during_a_capture_does_not_shift_the_catalogue(t: Dictionary) -> void:
	t["visuals"].remove(0)


func _change_regression_a_control_removed_during_a_recording_stays_in_the_header(t: Dictionary) -> void:
	t["devices"][0]["controls"].remove(1)


func _change_regression_a_control_renamed_during_a_recording_keeps_its_name(t: Dictionary) -> void:
	t["devices"][0]["controls"][0]["name"] = "z"


func _change_regression_a_resource_added_during_a_capture_does_not_fail(t: Dictionary) -> void:
	t["resources"].append({"id": "three", "kind": "objects", "unit": "count"})


func _change_regression_a_resource_removed_during_a_capture_stays_in_the_file(t: Dictionary) -> void:
	t["resources"].remove(1)


func _change_regression_a_resource_renamed_during_a_capture_keeps_its_id(t: Dictionary) -> void:
	t["resources"][0]["id"] = "other"
