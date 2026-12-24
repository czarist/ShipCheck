extends "res://tests/case.gd"
## The audio cue log capture on the runtime core (docs/exporters.md 3.6, docs/audio-cues.md 2 and 8.2): the
## sample sessions played with a synthetic clock give the section 8.2 files byte for byte, a log rolls over at
## quiet moments before its caps into files that stand alone, is forced at a cap and says so, stops at the
## segment cap, refuses what the format would refuse and never classifies a cue.

const FailingWriter = preload("res://tests/support/failing_writer.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")
const AudioCapture = preload("res://addons/shipcheck/core/capture/audio_capture.gd")
const Format = preload("res://addons/shipcheck/core/formats/audio_cues.gd")
const Hash = preload("res://addons/shipcheck/core/hash.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Sessions = preload("res://tests/support/sessions.gd")
const Vectors = preload("res://tests/support/vectors.gd")

## A small catalogue: `alarm` has a window of 500 ms, so a quiet moment is one longer than 500 ms (the default is 200).
const CUES := [
	{"id": "alarm", "role": "gameplay", "alternatives": ["flash"], "windowMs": 500},
	{"id": "step", "role": "gameplay", "alternatives": ["arrow"], "directional": true},
	{"id": "wind", "role": "flavor", "alternatives": []},
]
const VISUALS := ["flash", "arrow"]
const GAP := 500000


func _files(folder: String) -> Array:
	var names := Array(DirAccess.get_files_at(folder))
	names.sort()
	return names


func _model(path: String) -> Dictionary:
	return Model.from_json(read_text(path))["value"]


func _started(name: String, extra: Dictionary = {}) -> AudioCapture:
	var cap := AudioCapture.new()
	var config := {"requested": true, "debug_build": true, "folder": scratch(name), "stem": "a", "signature": "", "cues": CUES, "visuals": VISUALS}
	config.merge(extra, true)
	equal(cap.start(config), [], "started")
	return cap


func _bursts(cap: AudioCapture, from: int, to: int, gap_ms: int) -> void:
	for b in range(from, to):
		var t := 1000000 + b * gap_ms * 1000
		cap.cue(t, "alarm", 0)
		cap.visual(t + 100000, "flash", 0)


func test_the_two_sample_sessions_are_the_section_8_2_files_byte_for_byte() -> void:
	for profile in ["complete", "broken"]:
		var folder := scratch("audio-" + profile)
		var cap := Sessions.audio(folder, "s", profile)
		var summary := cap.stop()
		equal(summary["state"], "stopped", profile + " state")
		equal(summary["notes"], [], profile + " says nothing")
		equal(summary["files"], [folder.path_join("s-001.audio-cues.json")], profile + " one file")
		var bytes := read_bytes(summary["files"][0])
		equal(bytes, read_bytes(Vectors.ROOT.path_join("audio-cues/%s.expected.json" % profile)), profile + " bytes")
		var printed := Vectors.printed("docs/audio-cues.md", {"profile": profile})
		equal([bytes.size(), Hash.bytes_sha256(bytes)], [printed["size"], printed["sha256"]], profile + " the size and SHA-256 the document prints")
		equal(_files(folder), ["s-001.audio-cues.json"], profile + ": no spool or temporary file is left")
		equal([cap.audio_written, cap.visual_written], [13, 11] if profile == "complete" else [20, 11], profile + " rows")


func test_a_log_rolls_over_at_a_quiet_moment_from_90_percent_of_a_cap_and_every_file_stands_alone() -> void:
	# Given: caps of 20 sounds (a quiet moment is looked for from 18) and a burst every 2 s: a sound and its visual 100 ms later.
	var folder := scratch("audio-quiet")
	var cap := _started("audio-quiet", {"max_audio": 20, "name": "quiet"})
	_bursts(cap, 0, 100, 2000)
	var summary := cap.stop()
	# Then: each file ends where the gap is, 18 bursts a file, the last one the rest; nothing is forced.
	equal(summary["notes"], [], "no forced cut")
	equal(summary["state"], "stopped", "six files are within the cap")
	var counts := []
	for path in summary["files"]:
		var model := _model(path)
		equal(Format.validate(model), [], path.get_file() + " is valid alone")
		counts.append([model["audioEvents"].size(), model["visualEvents"].size()])
		equal(model["cues"], CUES, "the catalogue is in every file")
		equal(model["log"].has("name"), true, "and its labels")
		for i in model["audioEvents"].size():
			equal(model["visualEvents"][i][0] - model["audioEvents"][i][0], 100000, "a sound and its visual are in one file")
	equal(counts, [[18, 18], [18, 18], [18, 18], [18, 18], [18, 18], [10, 10]], "18 bursts a file")
	equal(_files(folder).size(), 6, "six files, no spool left")


func test_a_cut_needs_a_gap_longer_than_the_largest_window_not_equal_to_it() -> void:
	# Given: a cap of 2 (a quiet moment from 1). When: the next sound is exactly one gap later. Then: same file.
	var cap := _started("audio-edge-equal", {"max_audio": 2})
	cap.cue(1000000, "alarm")
	cap.cue(1000000 + GAP, "alarm")
	var summary := cap.stop()
	equal(summary["files"].size(), 1, "a visual at the edge of the window is still in time, so no cut")
	equal(_model(summary["files"][0])["audioEvents"].size(), 2, "both sounds")
	# When: one microsecond more. Then: a cut, and nothing forced.
	var longer := _started("audio-edge-longer", {"max_audio": 2})
	longer.cue(1000000, "alarm")
	longer.cue(1000001 + GAP, "alarm")
	var split := longer.stop()
	equal(split["files"].size(), 2, "cut")
	equal(split["notes"], [], "at a quiet moment")


func test_the_gap_counts_from_the_latest_event_of_either_array() -> void:
	# Given: a cap of 2. A visual comes 400 ms after the sound and the next sound 400 ms after that visual.
	var cap := _started("audio-either", {"max_audio": 2})
	cap.cue(1000000, "alarm")
	cap.visual(1400000, "flash")
	cap.cue(1800000, "alarm")
	equal(cap.stop()["files"].size(), 1, "no gap longer than 500 ms between events: no cut (the sound alone was 800 ms before)")


func test_a_file_that_reaches_a_cap_with_no_quiet_moment_is_forced_and_says_so() -> void:
	# Given: caps of 20 sounds and a burst every 300 ms: never a gap over 500 ms.
	var cap := _started("audio-forced", {"max_audio": 20})
	_bursts(cap, 0, 30, 300)
	var summary := cap.stop()
	equal(summary["files"].size(), 2, "cut at the cap")
	equal(summary["notes"], [{"code": "exporter.rollover_forced", "count": 1, "reason": "audio_events"}], "said once, with the reason")
	equal(_model(summary["files"][0])["audioEvents"].size(), 20, "the first file holds the cap")
	equal(_model(summary["files"][1])["audioEvents"].size(), 10, "the rest")
	for path in summary["files"]:
		equal(Format.validate(_model(path)), [], path.get_file() + " is valid alone")


func test_the_visual_cap_forces_a_cut_the_same_way() -> void:
	var cap := _started("audio-visual-cap", {"max_visual": 5})
	for i in 12:
		cap.visual(1000000 + i * 100000, "flash", 0)
	var summary := cap.stop()
	equal(summary["files"].map(func(path): return _model(path)["visualEvents"].size()), [5, 5, 2], "5 a file")
	equal(summary["notes"], [{"code": "exporter.rollover_forced", "count": 2, "reason": "visual_events"}], "forced twice")


func test_a_cap_reached_at_a_quiet_moment_is_a_clean_cut() -> void:
	# The cap is reached and the gap is long: one cut, not forced.
	var cap := _started("audio-full-quiet", {"max_audio": 2})
	cap.cue(1000000, "alarm")
	cap.cue(1100000, "alarm")
	cap.cue(9000000, "alarm")
	var summary := cap.stop()
	equal(summary["files"].size(), 2, "two files")
	equal(summary["notes"], [], "not forced: the gap was long")


func test_the_log_stops_at_the_files_the_backend_judges_and_counts_the_rest() -> void:
	var cap := _started("audio-segments", {"max_audio": 2})
	_bursts(cap, 0, 40, 2000)
	var summary := cap.stop()
	equal(summary["state"], "exhausted", "the capture stopped writing")
	equal(summary["files"].size(), 6, "six files")
	equal(summary["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "6"}], "said once")
	check(summary["ignored"] > 0, "the rest is counted")
	equal(cap.audio_written + cap.visual_written + summary["ignored"], 80, "every call is written or counted")
	var two := _started("audio-two", {"max_audio": 2, "max_segments": 2})
	_bursts(two, 0, 10, 2000)
	equal(two.stop()["files"].size(), 2, "the setting lowers the number of files")


func test_a_log_of_one_array_is_valid_and_an_empty_log_writes_no_file() -> void:
	var cap := _started("audio-only-visuals")
	cap.visual(5, "arrow", 3)
	var model := _model(cap.stop()["files"][0])
	equal([model["audioEvents"], model["visualEvents"]], [[], [[5, 1, 3]]], "visual events alone")
	equal(Format.validate(model), [], "valid")
	var empty := _started("audio-empty")
	var summary := empty.stop()
	equal(summary["files"], [], "no file")
	equal(summary["notes"], [{"code": "exporter.segment_empty", "count": 1}], "said")
	equal(_files(empty.session.folder), [], "no spool")
	equal(empty.stop()["state"], "stopped", "stopping twice changes nothing")
	var sounds := _started("audio-only-sounds")
	sounds.cue(7, "step", 8)
	equal(_model(sounds.stop()["files"][0])["audioEvents"], [[7, 1, 8]], "sounds alone")


func test_a_row_the_format_would_refuse_is_dropped_and_counted_never_edited() -> void:
	var cap := _started("audio-refused")
	check(cap.cue(1000, "step", 3), "a directional cue with a sector")
	check(not cap.cue(2000, "step", 0), "a directional cue with no direction")
	check(not cap.cue(3000, "alarm", 4), "a cue that is not directional with a sector")
	check(not cap.cue(3000, "alarm", 4), "again")
	check(not cap.cue(4000, "nope", 0), "an id that is not declared")
	check(not cap.visual(4000, "nope", 0), "a visual that is not declared")
	check(not cap.cue(500, "alarm", 0), "a time that goes back in its array")
	check(not cap.cue(-1, "alarm", 0), "a negative time")
	check(not cap.cue(Check.MAX_SAFE + 1, "alarm", 0), "a time over 2^53 - 1")
	check(not cap.visual(4000, "flash", 9), "a direction over 8")
	check(not cap.visual(4000, "flash", -1), "a negative direction")
	check(cap.visual(900, "flash", 0), "the times of the two arrays are independent: the visual may be before the sound")
	check(cap.visual(900, "arrow", 8), "an equal time is legal")
	check(cap.cue(1000, "wind", 0), "an equal time is legal for a sound too")
	var summary := cap.stop()
	var by_code := {}
	for note in summary["notes"]:
		by_code[note["code"] + ":" + str(note.get("reason", note.get("cue", "")))] = note["count"]
	equal(by_code, {
		"exporter.direction_mismatch:step": 1, "exporter.direction_mismatch:alarm": 2,
		"exporter.cue_event_dropped:unknown_cue": 1, "exporter.cue_event_dropped:unknown_visual": 1,
		"exporter.cue_event_dropped:time_order": 1, "exporter.cue_event_dropped:time_range": 2,
		"exporter.cue_event_dropped:direction_range": 2}, "each refusal counted with its reason")
	var model := _model(summary["files"][0])
	equal(model["audioEvents"], [[1000, 1, 3], [1000, 2, 0]], "only the good sounds are in the file")
	equal(model["visualEvents"], [[900, 0, 0], [900, 1, 8]], "only the good visuals")
	equal(Format.validate(model), [], "valid")
	equal([cap.cue(9, "wind"), cap.visual(9, "flash")], [false, false], "after the stop nothing is taken")
	equal(cap.session.ignored, 2, "and it is counted")


func test_a_cue_without_a_role_refuses_the_start_and_the_exporter_never_decides_it() -> void:
	var cap := AudioCapture.new()
	var folder := scratch("audio-role")
	var config := {"requested": true, "debug_build": true, "folder": folder, "stem": "r", "cues": [{"id": "boom", "alternatives": []}], "visuals": []}
	equal(cap.start(config), [{"code": "exporter.cue_role_missing", "cue": "boom"}], "refused with the cue named")
	equal(cap.session.state, "idle", "idle")
	equal([cap.cue(1, "boom"), _files(folder)], [false, []], "nothing taken, nothing written")
	config["cues"] = [{"alternatives": []}]
	equal(cap.start(config), [{"code": "exporter.cue_role_missing", "cue": ""}], "a cue with no id either")
	config["cues"] = [{"id": "boom", "role": "loud", "alternatives": []}]
	equal(Format.validate({"cues": config["cues"], "visuals": [], "audioEvents": [], "visualEvents": []})[0]["problem"], "invalid_value", "an unknown role is the format's own refusal")
	equal(cap.start(config)[0], {"code": "exporter.model_invalid", "problem": "invalid_value", "pointer": "/cues/0/role"}, "refused by the validator")


func test_a_wrong_catalogue_or_setting_starts_nothing() -> void:
	var good := {"requested": true, "debug_build": true, "folder": scratch("audio-bad"), "stem": "b", "cues": CUES, "visuals": VISUALS}
	var cases := [["cues", [], "cues"], ["cues", "x", "cues"], ["cues", [5], "cues"], ["visuals", "x", "visuals"], ["window_ms", 0, "window_ms"],
		["window_ms", 10001, "window_ms"], ["window_ms", "200", "window_ms"], ["max_audio", 0, "max_audio"], ["max_audio", 100001, "max_audio"],
		["max_visual", 150001, "max_visual"], ["max_visual", 1.5, "max_visual"]]
	for item in cases:
		var config := good.duplicate()
		config[item[0]] = item[1]
		var cap := AudioCapture.new()
		equal(cap.start(config), [{"code": "exporter.config_invalid", "key": item[2]}], "%s = %s" % [item[0], item[1]])
		equal(cap.session.state, "idle", "idle")
	var config := good.duplicate()
	config["visuals"] = []
	equal(AudioCapture.new().start(config)[0], {"code": "exporter.model_invalid", "problem": "invalid_reference", "pointer": "/cues/0/alternatives/0"}, "an alternative that is not declared")
	config = good.duplicate()
	config["cues"] = [{"id": "Bad Id", "role": "gameplay", "alternatives": []}]
	equal(AudioCapture.new().start(config)[0]["problem"], "invalid_value", "an id the format would refuse")
	equal(_files(good["folder"]), [], "nothing written")


func test_the_release_guard_and_the_second_start_apply_like_the_other_captures() -> void:
	var folder := scratch("audio-guard")
	var config := {"requested": true, "debug_build": false, "folder": folder, "stem": "g", "cues": CUES, "visuals": VISUALS}
	var cap := AudioCapture.new()
	equal(cap.start(config), [{"code": "exporter.capture_release_blocked"}], "a release build is refused")
	equal([cap.cue(1, "wind"), _files(folder)], [false, []], "nothing is taken, no spool")
	config["allow_release"] = true
	equal(cap.start(config), [], "with the opt-in it starts")
	equal(cap.start(config), [{"code": "exporter.capture_already_running"}], "a second start")
	cap.stop()
	config["requested"] = false
	equal(AudioCapture.new().start(config), [{"code": "exporter.capture_not_requested"}], "never unasked")


func test_the_log_carries_the_signature_and_its_labels_only_when_set() -> void:
	var cap := AudioCapture.new()
	var config := {"requested": true, "debug_build": true, "folder": scratch("audio-labels"), "stem": "l", "cues": CUES, "visuals": VISUALS,
		"name": "Tutorial\u0007 run", "engine": "godot 4.8", "build": ""}
	equal(cap.start(config), [], "started")
	cap.cue(1, "wind")
	var model := _model(cap.stop()["files"][0])
	check(model["x-exporter"].begins_with("shipcheck-godot "), "the default signature is written")
	equal(model["log"], {"name": "Tutorial run", "engine": "godot 4.8"}, "control characters removed, an empty label left out")
	var plain := _started("audio-nolabels")
	plain.cue(1, "wind")
	check(not _model(plain.stop()["files"][0]).has("log"), "no label, no log object")


func test_the_byte_rule_counts_the_exact_row_text() -> void:
	# [t,c,d] is the digits of the three numbers, two commas, two brackets and ",\n".
	var cap := _started("audio-bytes")
	cap.cue(1234567, "step", 5)
	cap.visual(7, "arrow", 0)
	equal(cap._bytes, (7 + 1 + 1 + 6) + (1 + 1 + 1 + 6), "the bytes of two rows")
	var text := "[1234567,1,5],\n[7,1,0],\n"
	equal(text.length(), cap._bytes, "as written")
	cap.stop()


func test_the_thresholds_of_the_rollover() -> void:
	equal([Rollover.soft(100000), Rollover.soft(150000), Rollover.soft(20), Rollover.soft(1)], [90000, 135000, 18, 1], "90% of a cap, at least 1")
	equal(Rollover.audio_hard(false, 100000, 0, 0, 100, 100000, 150000), "audio_events", "sounds at the cap")
	equal(Rollover.audio_hard(false, 99999, 150000, 0, 100, 100000, 150000), "", "the visuals at the cap do not stop a sound")
	equal(Rollover.audio_hard(true, 0, 150000, 0, 100, 100000, 150000), "visual_events", "visuals at the cap")
	equal(Rollover.audio_hard(true, 0, 0, Rollover.BYTES - Rollover.ROW_RESERVE - 100, 100, 100000, 150000), "bytes", "6 MiB reached by the next row")
	equal(Rollover.audio_hard(true, 0, 0, Rollover.BYTES - Rollover.ROW_RESERVE - 101, 100, 100000, 150000), "", "one byte less")
	equal(Rollover.audio_soft(89999, 134999, 0, 0, 100000, 150000), false, "below 90%")
	equal([Rollover.audio_soft(90000, 0, 0, 0, 100000, 150000), Rollover.audio_soft(0, 135000, 0, 0, 100000, 150000), Rollover.audio_soft(0, 0, Rollover.SOFT_BYTES, 0, 100000, 150000)], [true, true, true], "either array or the bytes")
	check(Rollover.SOFT_BYTES < Rollover.BYTES and Rollover.BYTES + 2 * 1048576 == 8388608, "the bytes keep their margin to 8 MiB")
	equal(Rollover.AUDIO_EVENTS + Rollover.VISUAL_EVENTS, 250000, "the caps of docs/audio-cues.md 2.8")




func test_a_failed_write_stops_the_log_and_leaves_no_partial_file() -> void:
	var cap := _started("audio-write-fail")
	cap.cue(1, "wind")
	for n in range(1, 1000):
		DirAccess.make_dir_absolute(cap.session.folder.path_join("a-%03d.audio-cues.json" % n))
	var summary := cap.stop()
	equal(summary["state"], "failed", "failed")
	equal(summary["files"], [], "no file")
	equal(summary["notes"][0]["code"], "exporter.names_exhausted", "the sink's reason")
	check(not ("shipcheck-spool" in "".join(_files(cap.session.folder))), "no spool left")


func test_a_spool_that_cannot_be_created_refuses_the_start() -> void:
	for blocked in ["a.audio_ev.shipcheck-spool", "a.audio_vi.shipcheck-spool"]:
		var folder := scratch("audio-spool-blocked")
		DirAccess.make_dir_absolute(folder.path_join(blocked))
		var cap := AudioCapture.new()
		var problems := cap.start({"requested": true, "debug_build": true, "folder": folder, "stem": "a", "cues": CUES, "visuals": VISUALS})
		equal(problems[0]["code"], "exporter.spool_failed", blocked + ": refused")
		equal(cap.session.state, "idle", "idle")
		equal(Array(DirAccess.get_files_at(folder)), [], "the other spool is deleted again")


func test_a_failing_spool_stops_the_log_and_says_why() -> void:
	var cap := _started("audio-fail-put")
	cap._audio.failed = true
	check(not cap.cue(1, "wind"), "the row is lost")
	equal(cap.session.state, "failed", "failed")
	equal(cap.session.notes(), [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "write"}], "said")
	equal(Array(DirAccess.get_files_at(cap.session.folder)), [], "the spool files are deleted")
	check(not cap.cue(2, "wind"), "later rows are ignored")
	equal(cap.session.ignored, 1, "and counted")
	cap = _started("audio-fail-read")
	cap.cue(1, "wind")
	cap._audio.failed = true
	var summary := cap.stop()
	equal(summary["state"], "failed", "the spool cannot be read back")
	equal(summary["notes"], [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "read"}], "said")
	equal(summary["files"], [], "no file")


func test_a_header_the_writer_refuses_writes_no_file() -> void:
	var cap := _started("audio-fail-header")
	cap.cue(1, "wind")
	cap._labels = {"name": ""}
	var summary := cap.stop()
	equal(summary["state"], "failed", "the writer refused the header")
	equal(summary["notes"][0]["code"], "exporter.model_invalid", "with the validator's code")
	equal(summary["files"], [], "no file")


func test_a_write_that_fails_at_a_rollover_stops_the_log() -> void:
	var cap := _started("audio-fail-roll", {"max_audio": 1})
	for n in range(1, 1000):
		DirAccess.make_dir_absolute(cap.session.folder.path_join("a-%03d.audio-cues.json" % n))
	cap.cue(1, "wind")
	check(not cap.cue(9000000, "wind"), "the roll fails, the row is lost")
	equal(cap.session.state, "failed", "failed")
	equal(cap.session.ignored, 1, "counted")
	equal(cap.stop()["files"], [], "no file")


func test_regression_a_failed_commit_keeps_both_problems_of_the_sink_with_their_parameters() -> void:
	# E31 review: the capture forwarded only the first problem of the sink and its note kept only `step`, so the
	# leftover temporary file and the removal error never reached the summary
	var cap := _started("audio-cleanup")
	cap.cue(1000000, "alarm", 0)
	cap.session.writer = FailingWriter.new()
	var summary := cap.stop()
	equal(summary["state"], "failed", "failed")
	equal(summary["files"], [], "no file")
	equal(summary["notes"], FailingWriter.NOTES, "both problems, the write failure first, with their parameters")
	for note in summary["notes"]:
		check(not Messages.text(note).contains("{"), note["code"] + " renders no placeholder")
