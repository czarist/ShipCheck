extends "res://tests/case.gd"
## E5 acceptance (AGENTS.md row E5, docs/exporters.md 3.6, 4.3, 9, 11), in given/when/then form. The details are
## in test_audio_capture.gd, test_direction.gd, test_runtime_e5.gd and test_capture_limits.gd.

const AudioCapture = preload("res://addons/shipcheck/core/capture/audio_capture.gd")
const Direction = preload("res://addons/shipcheck/core/capture/direction.gd")
const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const Sessions = preload("res://tests/support/sessions.gd")
const Vectors = preload("res://tests/support/vectors.gd")

const CORE := "res://addons/shipcheck/core/capture"
const ENGINE := ["extends Node", "Performance.", "ProjectSettings", "DisplayServer", "Engine.", "get_tree", "Time.", "OS.", "SceneTree", "Input.", "InputEvent", "Window", "Camera", "Node2D", "Node3D", "Vector2", "Vector3", "Transform"]


func test_given_the_new_core_files_when_scanned_then_they_use_no_engine_state_and_no_clock() -> void:
	# Given: the capture core of E5. When: scanned. Then: no node, setting, display, clock, input, camera or vector type.
	for name in ["audio_capture.gd", "direction.gd"]:
		var text := FileAccess.get_file_as_string(CORE.path_join(name))
		check(text != "", name + " exists")
		for word in ENGINE:
			check(not text.contains(word), "%s uses %s" % [name, word])


func test_given_the_sample_logs_when_captured_with_a_synthetic_clock_then_the_files_are_the_section_8_2_samples() -> void:
	# Given: the sessions of docs/audio-cues.md 8.2, played with a synthetic clock through cue() and visual().
	for profile in ["complete", "broken"]:
		var summary := Sessions.audio(scratch("e5-sample-" + profile), "e5", profile).stop()
		# Then: one file, byte for byte the sample, nothing noted.
		equal(read_bytes(summary["files"][0]), read_bytes(Vectors.ROOT.path_join("audio-cues/%s.expected.json" % profile)), profile)
		equal([summary["notes"], summary["files"].size()], [[], 1], profile + ": nothing to say, one file")


func test_given_a_release_build_when_a_log_is_asked_for_then_it_does_not_start_without_the_opt_in() -> void:
	# Given: a release build and no opt-in. When: the log is asked for. Then: refused, nothing written.
	var folder := scratch("e5-release")
	var cap := AudioCapture.new()
	var config := Sessions.audio_config(folder, "rel", "complete")
	config["debug_build"] = false
	equal(cap.start(config), [{"code": "exporter.capture_release_blocked"}], "refused")
	equal([cap.cue(1, "ambient_wind"), Array(DirAccess.get_files_at(folder))], [false, []], "no row, no file, no spool")
	# And: with the explicit opt-in it starts; and the switch names the capture.
	config["allow_release"] = true
	equal(cap.start(config), [], "allowed")
	cap.stop()
	equal(Guard.parse_switch(PackedStringArray(["--shipcheck-capture", "--shipcheck-kinds=audio,input"]))["kinds"], ["audio", "input"], "the switch")


func test_given_a_cue_without_a_role_when_the_log_starts_then_the_exporter_refuses_and_never_picks_one() -> void:
	# Given: a catalogue whose cue has no role. Then: refused by name (AC-2: the developer declares, the exporter never classifies).
	var config := Sessions.audio_config(scratch("e5-role"), "role", "complete")
	config["cues"] = [{"id": "boom", "alternatives": []}]
	equal(AudioCapture.new().start(config), [{"code": "exporter.cue_role_missing", "cue": "boom"}], "refused")


func test_given_a_session_over_the_caps_when_captured_then_it_rolls_over_stops_at_six_files_and_counts() -> void:
	# Given: small caps. When: far more is played than six files hold. Then: 6 files, said once, the rest counted.
	var cap := AudioCapture.new()
	var config := Sessions.audio_config(scratch("e5-cap"), "cap", "complete", {"max_audio": 5})
	equal(cap.start(config), [], "started")
	for i in 100:
		cap.cue(1000000 + i * 2000000, "ambient_wind", 0)
	var summary := cap.stop()
	equal(summary["files"].size(), 6, "six files")
	equal(summary["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "6"}], "said once")
	equal(cap.audio_written + summary["ignored"], 100, "the rest is counted")


func test_given_a_sound_and_its_visual_when_the_cap_comes_between_them_then_both_are_in_one_file() -> void:
	# Given: bursts that reach the soft point (4 of a cap of 5) and a quiet gap after each burst's visual.
	var cap := AudioCapture.new()
	equal(cap.start(Sessions.audio_config(scratch("e5-seam"), "seam", "complete", {"max_audio": 5})), [], "started")
	for b in 12:
		var t := 1000000 + b * 3000000
		cap.cue(t, "timer_expired", 0)
		cap.visual(t + 100000, "timer_flash", 0)
	var summary := cap.stop()
	for path in summary["files"]:
		var model: Dictionary = Vectors.load_json(path)
		equal(model["audioEvents"].size(), model["visualEvents"].size(), path.get_file() + ": every sound has its visual in the same file")


func test_given_the_sector_edges_when_the_helper_runs_then_the_wrap_is_from_8_to_1() -> void:
	equal([Direction.sector(337), Direction.sector(338), Direction.sector(22), Direction.sector(23)], [8, 1, 1, 2], "edges and the wrap")
