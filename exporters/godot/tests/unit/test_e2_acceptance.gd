extends "res://tests/case.gd"
## E2 acceptance (AGENTS.md row E2, docs/exporters.md 4.3, 9, 11), in given/when/then form. The details are in
## test_capture_core.gd, test_perf_capture.gd, test_capture_limits.gd and test_runtime.gd.

const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const Synthetic = preload("res://tests/support/synthetic.gd")
const Vectors = preload("res://tests/support/vectors.gd")

const CORE := "res://addons/shipcheck/core"
## Names of the engine that the engine-free core must never use (it uses only files and folders).
const ENGINE := ["extends Node", "Performance.", "ProjectSettings", "DisplayServer", "Engine.", "get_tree", "Time.", "OS.", "SceneTree", "Input."]


func _sources(folder: String, found: Array) -> void:
	for name in DirAccess.get_files_at(folder):
		if name.ends_with(".gd"):
			found.append(folder.path_join(name))
	for name in DirAccess.get_directories_at(folder):
		_sources(folder.path_join(name), found)


func test_given_the_core_when_scanned_then_it_uses_no_engine_state_and_no_clock() -> void:
	# Given: every file of core/. When: scanned. Then: no node, counter, setting, display, clock or process.
	var files := []
	_sources(CORE, files)
	check(files.size() >= 22, "the core files are found (%d)" % files.size())
	for path in files:
		var text := FileAccess.get_file_as_string(path)
		for name in ENGINE:
			check(not text.contains(name), "%s uses %s" % [path, name])


func test_given_the_complete_session_when_captured_with_a_synthetic_clock_then_the_file_is_the_sample_and_the_stop_leaves_nothing() -> void:
	# Given: the session of docs/performance-budget.md 8.2 played with a synthetic clock, asked for explicitly.
	var folder := scratch("e2-sample")
	var cap := Synthetic.capture(folder, "e2", false)
	# When: it is stopped.
	var summary := cap.stop()
	# Then: one file, the section 8.2 bytes, no spool or temporary file, nothing noted.
	equal(read_bytes(summary["files"][0]), read_bytes(Vectors.ROOT.path_join("performance-budget/complete.expected.json")), "the sample")
	equal(Array(DirAccess.get_files_at(folder)), ["e2-001.perf-capture.json"], "only the file")
	equal(summary["notes"], [], "nothing to say")


func test_given_a_release_build_when_a_capture_is_asked_for_then_it_does_not_start_without_the_opt_in() -> void:
	# Given: a release build and no opt-in. When: a capture is asked for. Then: refused, nothing written.
	var folder := scratch("e2-release")
	var cap := PerfCapture.new()
	var config := Synthetic.config(folder, "rel")
	config["debug_build"] = false
	equal(cap.start(config), [{"code": "exporter.capture_release_blocked"}], "refused")
	equal(cap.frame(1, 1, 1, 1), false, "no frame is taken")
	equal(Array(DirAccess.get_files_at(folder)), [], "no file, no spool")
	# And: with the explicit opt-in it starts.
	config["allow_release"] = true
	equal(cap.start(config), [], "allowed")
	cap.stop()


func test_given_a_session_over_the_caps_when_captured_then_it_rolls_over_stops_at_the_segment_cap_and_counts_what_it_ignored() -> void:
	# Given: a limit of 500 frames a file and two files. When: the 3250-frame sample is played.
	var cap := Synthetic.capture(scratch("e2-cap"), "cap", false, {"max_frames": 500, "max_segments": 2})
	var summary := cap.stop()
	# Then: two files of 500 frames, the other 2250 frames counted, one note, no file past the cap.
	equal(summary["files"].size(), 2, "two files")
	equal(cap.frames_written, 1000, "1000 frames written")
	equal(summary["ignored"], 2250, "the rest is counted")
	equal(summary["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "2"}], "said once")
