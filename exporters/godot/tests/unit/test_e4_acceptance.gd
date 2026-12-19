extends "res://tests/case.gd"
## E4 acceptance (AGENTS.md row E4, docs/exporters.md 3.5, 3.7, 4.3, 9, 11), in given/when/then form. The
## details are in test_stability_capture.gd, test_input_capture.gd, test_input_mapping.gd, test_runtime_e4.gd
## and test_capture_limits.gd.

const Counters = preload("res://addons/shipcheck/core/capture/counters.gd")
const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const InputCapture = preload("res://addons/shipcheck/core/capture/input_capture.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Sessions = preload("res://tests/support/sessions.gd")
const Shipcheck = preload("res://addons/shipcheck/runtime/shipcheck.gd")
const StabilityCapture = preload("res://addons/shipcheck/core/capture/stability_capture.gd")
const Vectors = preload("res://tests/support/vectors.gd")

const CORE := "res://addons/shipcheck/core/capture"
const ENGINE := ["extends Node", "Performance.", "ProjectSettings", "DisplayServer", "Engine.", "get_tree", "Time.", "OS.", "SceneTree", "Input.", "InputEvent", "Window"]


func test_given_the_new_core_files_when_scanned_then_they_use_no_engine_state_and_no_clock() -> void:
	# Given: the capture core of E4. When: scanned. Then: no node, counter, setting, display, clock or input call.
	for name in ["counters.gd", "stability_capture.gd", "input_capture.gd", "input_mapping.gd"]:
		var text := FileAccess.get_file_as_string(CORE.path_join(name))
		check(text != "", name + " exists")
		for word in ENGINE:
			check(not text.contains(word), "%s uses %s" % [name, word])


func test_given_the_sample_sessions_when_captured_with_a_synthetic_clock_then_the_files_are_the_section_8_2_samples() -> void:
	# Given: the sessions of docs/session-stability.md 8.2 and docs/input-sequence.md 8.2, played with a synthetic clock.
	var stability := Sessions.stability(scratch("e4-sample-stab"), "e4", true).stop()
	var recording := Sessions.recording(scratch("e4-sample-input"), "e4", "b").stop()
	# Then: one file each, byte for byte the sample, nothing noted.
	equal(read_bytes(stability["files"][0]), read_bytes(Vectors.ROOT.path_join("session-stability/broken.expected.json")), "the series")
	equal(read_bytes(recording["files"][0]), read_bytes(Vectors.ROOT.path_join("input-sequence/b.expected.json")), "the recording")
	equal([stability["notes"], recording["notes"]], [[], []], "nothing to say")
	equal([Array(DirAccess.get_files_at(scratch("e4-nothing"))), stability["files"].size(), recording["files"].size()], [[], 1, 1], "one file each")


func test_given_a_release_build_when_a_capture_is_asked_for_then_neither_starts_without_the_opt_in() -> void:
	# Given: a release build and no opt-in. When: each capture is asked for. Then: refused, nothing written.
	var folder := scratch("e4-release")
	var series := StabilityCapture.new()
	var recording := InputCapture.new()
	var config := Sessions.stability_config(folder, "rel", false)
	config["debug_build"] = false
	equal(series.start(config), [{"code": "exporter.capture_release_blocked"}], "the series is refused")
	var input_config := Sessions.input_config(folder, "rel", "complete")
	input_config["debug_build"] = false
	equal(recording.start(input_config), [{"code": "exporter.capture_release_blocked"}], "the recording is refused")
	equal([series.sample(0, 1, 1), recording.event(1, 0, 0, 1)], [false, false], "no row is taken")
	equal(Array(DirAccess.get_files_at(folder)), [], "no file, no spool")
	# And: with the explicit opt-in they start.
	config["allow_release"] = true
	input_config["allow_release"] = true
	equal([series.start(config), recording.start(input_config)], [[], []], "allowed")
	series.stop()
	recording.stop()
	# And: nothing starts unasked, and the switch names the captures.
	config["requested"] = false
	equal(series.start(config), [{"code": "exporter.capture_not_requested"}], "not asked")
	equal(Guard.parse_switch(PackedStringArray(["--shipcheck-capture", "--shipcheck-kinds=stability,input"]))["kinds"], ["stability", "input"], "the switch")


func test_given_a_session_over_the_caps_when_captured_then_each_rolls_over_stops_at_the_files_the_backend_judges_and_counts() -> void:
	# Given: small limits. When: far more is played than they allow. Then: 3 files for a series, 6 for a recording.
	var series := Sessions.stability(scratch("e4-cap-stab"), "cap", false, {"max_samples": 20}).stop()
	equal(series["files"].size(), 3, "three files for a series")
	equal(series["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "3"}], "said once")
	equal(series["ignored"], 1083 - 180, "the rest is counted: 60 samples of each of three files are written")
	var recording := Sessions.recording(scratch("e4-cap-input"), "cap", "a", {"max_rows": 40}).stop()
	equal(recording["files"].size(), 6, "six files for a recording")
	equal(recording["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "6"}], "said once")
	check(recording["ignored"] > 0, "the rest is counted")


func test_given_godot_4_8_when_asked_which_counters_it_has_then_it_offers_memory_gpu_memory_and_objects_and_no_handle_or_thread_counter() -> void:
	# Given: the engine's own list of monitors (checked headless in the pinned image).
	var names := ClassDB.class_get_enum_constants("Performance", "Monitor")
	var threads := []
	for name in names:
		if name.contains("THREAD") or name.contains("HANDLE"):
			threads.append(name)
	equal(threads, [], "Godot 4.8 has no handle or thread monitor")
	# When: each built-in source is read. Then: it answers (a number of the engine; the dummy renderer says 0).
	for source in Counters.SOURCES:
		var monitor: int = Shipcheck.MONITORS[source]
		check(Performance.get_monitor(monitor) >= 0.0, source + " answers")
	equal(Shipcheck.MONITORS.keys().size(), Counters.SOURCES.size(), "the node maps every source and no other")
	for source in Shipcheck.MONITORS:
		check(Counters.SOURCES.has(source), source + " is a source of the core")
	for name in ["OBJECT_COUNT", "OBJECT_NODE_COUNT", "OBJECT_ORPHAN_NODE_COUNT", "OBJECT_RESOURCE_COUNT", "MEMORY_STATIC", "RENDER_VIDEO_MEM_USED"]:
		check(names.has(name), name + " exists in Godot 4.8")
	equal(Counters.SOURCES["video_memory"]["kind"], "gpu_memory", "video memory is the gpu memory resource")
	check(DisplayServer.get_name() == "headless" and Counters.RENDERER.has("video_memory"), "the headless renderer is a dummy, so the node refuses that source here")
