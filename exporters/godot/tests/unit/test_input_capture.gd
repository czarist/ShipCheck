extends "res://tests/case.gd"
## The input sequence recording on the runtime core (docs/exporters.md 3.5, docs/input-sequence.md 3 and 8.2):
## the sample sessions played with a synthetic clock give the section 8.2 files byte for byte, a recording
## rolls over before the caps into files that stand alone, stops at the segment cap, and drops and counts
## what the format would refuse.

const FailingWriter = preload("res://tests/support/failing_writer.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Format = preload("res://addons/shipcheck/core/formats/input_sequence.gd")
const InputCapture = preload("res://addons/shipcheck/core/capture/input_capture.gd")
const Mapping = preload("res://addons/shipcheck/core/capture/input_mapping.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Sessions = preload("res://tests/support/sessions.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")
const Vectors = preload("res://tests/support/vectors.gd")

const PAD := [{"id": "pad", "kind": "gamepad", "controls": [{"name": "stick_x", "type": "axis", "stick": "stick"}, {"name": "stick_y", "type": "axis", "stick": "stick"},
	{"name": "trigger", "type": "trigger"}, {"name": "fire", "type": "button"}]}]


func _files(folder: String) -> Array:
	var names := Array(DirAccess.get_files_at(folder))
	names.sort()
	return names


func _model(path: String) -> Dictionary:
	return Model.from_json(Vectors.millionths_text(read_text(path)))["value"]


func _problems(path: String) -> Array:
	var parsed := Model.from_json(Vectors.millionths_text(read_text(path)))
	if not parsed["ok"]:
		return [{"problem": "not json"}]
	return Format.validate(parsed["value"])


func _config(folder: String, extra: Dictionary = {}) -> Dictionary:
	var config := {"requested": true, "debug_build": true, "folder": folder, "stem": "i", "signature": "", "devices": PAD, "applied": [[0, 0], [0, 3]]}
	config.merge(extra, true)
	return config


func _started(name: String, extra: Dictionary = {}) -> InputCapture:
	var cap := InputCapture.new()
	check(cap.start(_config(scratch(name), extra)).is_empty(), "started")
	return cap


func test_the_three_sample_sessions_are_the_section_8_2_files_byte_for_byte() -> void:
	for profile in ["complete", "a", "b"]:
		var folder := scratch("input-" + profile)
		var cap := Sessions.recording(folder, "r", profile)
		var summary := cap.stop()
		equal(summary["state"], "stopped", profile + " state")
		equal(summary["notes"], [], profile + " says nothing")
		equal(summary["files"], [folder.path_join("r-001.input-sequence.json")], profile + " one file")
		equal(read_bytes(summary["files"][0]), read_bytes(Vectors.ROOT.path_join("input-sequence/%s.expected.json" % profile)), profile + " bytes")
		equal(_files(folder), ["r-001.input-sequence.json"], profile + ": no spool or temporary file is left")
		equal(cap.rows_written, {"complete": 408, "a": 336, "b": 452}[profile], profile + " rows (events + applied)")


func test_the_streamed_file_is_what_the_canonical_writer_gives_for_the_whole_model() -> void:
	var folder := scratch("input-writer")
	var cap := Sessions.recording(folder, "w", "b", {"signature": Exporter.signature()})
	var path: String = cap.stop()["files"][0]
	var model := _model(path)
	equal(Exporter.encode("input_sequence", model)["bytes"], read_bytes(path), "writer(parse(file)) is the file")
	equal(model["x-exporter"], Exporter.signature(), "x-exporter from the signature")
	equal(_problems(path), [], "valid")


func test_a_recording_without_applied_has_no_applied_member() -> void:
	var cap := _started("input-raw", {"applied": [], "name": "raw only"})
	cap.begin(100)
	cap.event(200, 0, 0, 500000)
	cap.event(300, 0, 3, 1000000)
	var path: String = cap.stop()["files"][0]
	var text := read_text(path)
	check(not text.contains("applied"), "no applied member, so the backend skips the dead zone and response rules")
	equal(_model(path)["events"], [[100, 0, 0, 0], [100, 0, 1, 0], [100, 0, 2, 0], [100, 0, 3, 0], [200, 0, 0, 500000], [300, 0, 3, 1000000]], "one row per control at the start, then the changes")
	check(text.contains("\"recording\": { \"name\": \"raw only\" }"), "the label")
	equal(_problems(path), [], "valid")


func test_the_first_row_begins_the_recording_and_a_value_that_did_not_change_is_not_a_row() -> void:
	var cap := _started("input-auto")
	check(not cap.event(50, 0, 0, 0), "a first row equal to the value at rest is no change")
	check(cap.event(60, 0, 0, 250000), "a change")
	check(not cap.event(70, 0, 0, 250000), "the same value again")
	check(not cap.begin(80), "the recording has begun")
	check(cap.applied(70, 0, 0, 100000), "the applied value of a mapped control")
	check(not cap.applied(75, 0, 0, 100000), "unchanged")
	equal(cap.unchanged, 3, "counted, not written")
	var model := _model(cap.stop()["files"][0])
	equal(model["events"].slice(0, 5), [[50, 0, 0, 0], [50, 0, 1, 0], [50, 0, 2, 0], [50, 0, 3, 0], [60, 0, 0, 250000]], "the seed is at the first row's time")
	equal(model["applied"], [[50, 0, 0, 0], [50, 0, 3, 0], [70, 0, 0, 100000]], "the applied seed has the mapped controls only")


func test_a_row_the_format_would_refuse_is_dropped_and_counted_never_edited() -> void:
	var cap := _started("input-drops")
	cap.begin(1000)
	check(cap.event(1000, 0, 0, 100000), "a good row, at the time of the seed")
	check(cap.event(1000, 0, 1, 100000), "equal times are legal")
	check(not cap.event(999, 0, 2, 100000), "an earlier time")
	check(not cap.event(-1, 0, 2, 100000), "a negative time")
	check(not cap.event(9007199254740992, 0, 2, 100000), "a time over 2^53 - 1")
	check(not cap.event(1100, 0, 0, 1000001), "an axis over 1")
	check(not cap.event(1100, 0, 0, -1000001), "an axis under -1")
	check(not cap.event(1100, 0, 2, -1), "a trigger under 0")
	check(not cap.event(1100, 0, 2, 1000001), "a trigger over 1")
	check(not cap.event(1100, 0, 3, 500000), "a button between 0 and 1")
	check(not cap.event(1100, 0, 0, Mapping.UNREPRESENTABLE), "a value that is not a number")
	check(not cap.event(1100, 0, 9, 1), "a control that does not exist")
	check(not cap.event(1100, 1, 0, 1), "a device that does not exist")
	check(not cap.event(1100, -1, 0, 1), "a negative device")
	check(not cap.event(1100, 0, -1, 1), "a negative control")
	check(not cap.applied(1100, 0, 1, 100000), "applied for a control with no applied mapping")
	check(cap.event(1100, 0, 0, -1000000), "the lowest axis value")
	check(cap.event(1200, 0, 3, 1000000), "a pressed button")
	check(cap.event(1200, 0, 2, 1000000), "a full trigger")
	var summary := cap.stop()
	var by_reason := {}
	for note in summary["notes"]:
		by_reason[note["reason"]] = note["count"]
	equal(by_reason, {"time_order": 1, "time_range": 2, "value_range": 6, "unknown_control": 4, "not_mapped": 1}, "counted by reason")
	var model := _model(summary["files"][0])
	equal(model["events"].slice(4), [[1000, 0, 0, 100000], [1000, 0, 1, 100000], [1100, 0, 0, -1000000], [1200, 0, 3, 1000000], [1200, 0, 2, 1000000]], "only the good rows are written")
	equal(_problems(summary["files"][0]), [], "valid")


func test_a_file_is_finished_at_the_row_cap_and_the_next_opens_with_the_values_in_force() -> void:
	var folder := scratch("input-roll")
	var cap := InputCapture.new()
	check(cap.start(_config(folder, {"max_rows": 20, "name": "soak", "profile": "p"})).is_empty(), "started")
	cap.begin(1000)
	for i in 30:
		cap.event(2000 + i * 10, 0, 0, (i + 1) * 10000)
		if i % 3 == 0:
			cap.applied(2005 + i * 10, 0, 3, 1000000 if i % 2 == 0 else 0)
	var summary := cap.stop()
	equal(summary["notes"], [], "nothing lost")
	check(summary["files"].size() >= 2, "several files: %d" % summary["files"].size())
	var raw_x := 0
	var rows_x := 0
	for index in summary["files"].size():
		var path: String = summary["files"][index]
		equal(path.get_file(), "i-%03d.input-sequence.json" % (index + 1), "name in session order")
		equal(_problems(path), [], path.get_file() + " is valid alone")
		var model := _model(path)
		equal(model["recording"], {"name": "soak", "profile": "p"}, "labels repeated")
		equal(model["devices"], PAD, "the header is repeated")
		var events: Array = model["events"]
		if index > 0:
			# The continuation opens with one row per control, the value in force, at the time of the row that
			# did not fit; the raw stick was at `raw_x` when the last file ended.
			equal(events.slice(0, 4).map(func(row): return row[2]), [0, 1, 2, 3], "one row per control")
			equal(events[0][3], raw_x, "the first control has the value in force")
			equal(model["applied"].slice(0, 2).map(func(row): return row[2]), [0, 3], "one applied row per mapped control")
		for row in events:
			if row[2] == 0:
				rows_x += 1
				raw_x = row[3]
	check(rows_x >= 30, "every change of the stick is in a file: %d rows" % rows_x)
	equal(raw_x, 300000, "the last file ends at the last value")


func test_the_continuation_rows_never_go_back_in_time_when_the_other_array_is_ahead() -> void:
	var cap := _started("input-seed-time", {"max_rows": 10})
	cap.begin(100)
	cap.applied(900, 0, 0, 500000)
	for i in 8:
		cap.event(300 + i, 0, 0, (i + 1) * 1000)
	var summary := cap.stop()
	check(summary["files"].size() >= 2, "rolled")
	for path in summary["files"]:
		equal(_problems(path), [], path.get_file() + " is valid alone: the seed of `applied` is at its last time")
	equal(_model(summary["files"][1])["applied"][0], [900, 0, 0, 500000], "the applied seed is at the last applied time, with its value")


func test_the_recording_stops_at_the_six_files_the_backend_judges() -> void:
	var folder := scratch("input-exhaust")
	var cap := InputCapture.new()
	check(cap.start(_config(folder, {"max_rows": 10})).is_empty(), "started")
	equal(cap.session.max_segments, 6, "the default is the backend's number")
	for i in 400:
		cap.event(i + 1, 0, 0, 1000 * (i % 900 + 1) * (1 if i % 2 == 0 else -1))
	var summary := cap.stop()
	equal(summary["state"], "exhausted", "stopped writing")
	equal(summary["files"].size(), 6, "six files")
	equal(summary["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "6"}], "said once")
	check(summary["ignored"] > 300, "the rest is counted, not written: %d" % summary["ignored"])
	equal(_files(folder).size(), 6, "no seventh file, no spool")
	equal(cap.event(5000, 0, 0, 1), false, "later rows are ignored")


func test_the_decimal_length_matches_the_writer_for_every_shape() -> void:
	for value in [0, 1, -1, 5, -5, 50, 500, 999999, 1000000, -1000000, 1000001, -123456, 123456, 100000, 10, 120000, 5000, 999000, -999999, 500000, 0]:
		equal(Rollover.decimal_length(value), Text.millionths(value).length(), "the length of %s" % Text.millionths(value))


func test_the_row_estimate_never_falls_short_of_the_file_and_the_bytes_cap_finishes_a_file() -> void:
	var cap := _started("input-bytes")
	for i in 3000:
		cap.event(1000000000000 + i, 0, 0, ((i * 7919) % 2000001) - 1000000)
		cap.applied(1000000000000 + i, 0, 3, 1000000 if i % 2 == 0 else 0)
	var estimate: int = cap._head + cap._bytes
	var size := read_bytes(cap.stop()["files"][0]).size()
	check(size <= estimate and size >= estimate - 2, "the file is %d bytes, the estimate %d" % [size, estimate])
	equal(Rollover.input_full(0, Rollover.BYTES - Rollover.ROW_RESERVE - 500, 500, 450000), true, "6 MiB with the header")
	equal(Rollover.input_full(0, Rollover.BYTES - Rollover.ROW_RESERVE - 501, 500, 450000), false, "one short")
	equal(Rollover.input_full(450000, 0, 500, 450000), true, "90% of 500000 rows")
	equal(Rollover.input_full(449999, 0, 500, 450000), false, "one short")


func test_nothing_starts_unasked_and_a_release_build_needs_the_opt_in() -> void:
	var folder := scratch("input-guard")
	var cap := InputCapture.new()
	equal(cap.start(_config(folder, {"requested": false})), [{"code": "exporter.capture_not_requested"}], "not asked")
	equal(cap.start(_config(folder, {"debug_build": false})), [{"code": "exporter.capture_release_blocked"}], "release")
	equal(cap.event(1, 0, 0, 1), false, "no row is taken")
	equal(cap.begin(1), false, "no start")
	equal(_files(folder), [], "nothing on disk")
	check(cap.start(_config(folder, {"debug_build": false, "allow_release": true})).is_empty(), "release with the explicit opt-in")
	equal(cap.start(_config(folder)), [{"code": "exporter.capture_already_running"}], "a second start")
	cap.stop()


func test_a_bad_setting_refuses_the_start_and_leaves_nothing() -> void:
	var folder := scratch("input-refused")
	var cap := InputCapture.new()
	var no_controls := [{"id": "pad", "kind": "gamepad", "controls": []}]
	var cases := {
		"missing folder": [{"folder": "/tmp/shipcheck-tests/none-here"}, "exporter.destination_missing"],
		"stem": [{"stem": "a/b"}, "exporter.name_invalid"],
		"devices type": [{"devices": "pad"}, "exporter.config_invalid"],
		"device type": [{"devices": [5]}, "exporter.config_invalid"],
		"control type": [{"devices": [{"id": "pad", "kind": "gamepad", "controls": [5]}]}, "exporter.config_invalid"],
		"applied type": [{"applied": 5}, "exporter.config_invalid"],
		"applied pair": [{"applied": [[0]]}, "exporter.config_invalid"],
		"applied device": [{"applied": [[1, 0]]}, "exporter.config_invalid"],
		"applied control": [{"applied": [[0, 4]]}, "exporter.config_invalid"],
		"applied negative": [{"applied": [[0, -1]]}, "exporter.config_invalid"],
		"applied type of item": [{"applied": [["a", 0]]}, "exporter.config_invalid"],
		"max rows": [{"max_rows": 0}, "exporter.config_invalid"],
		"max rows high": [{"max_rows": 450001}, "exporter.config_invalid"],
		"max rows type": [{"max_rows": "9"}, "exporter.config_invalid"],
		"no devices": [{"devices": [], "applied": []}, "exporter.model_invalid"],
		"no controls": [{"devices": no_controls, "applied": []}, "exporter.model_invalid"],
		"id": [{"devices": [{"id": "Pad", "kind": "gamepad", "controls": PAD[0]["controls"]}]}, "exporter.model_invalid"],
		"kind": [{"devices": [{"id": "pad", "kind": "touch", "controls": PAD[0]["controls"]}]}, "exporter.model_invalid"],
		"keyboard axis": [{"devices": [{"id": "kb", "kind": "keyboard", "controls": [{"name": "a", "type": "axis"}]}], "applied": []}, "exporter.model_invalid"],
		"lone stick": [{"devices": [{"id": "pad", "kind": "gamepad", "controls": [{"name": "a", "type": "axis", "stick": "s"}]}], "applied": []}, "exporter.model_invalid"],
	}
	for name in cases:
		var problems := cap.start(_config(folder, cases[name][0]))
		check(not problems.is_empty() and problems[0]["code"] == cases[name][1], "%s: %s" % [name, problems])
		equal(cap.session.state, "idle", name + ": idle")
		equal(_files(folder), [], name + ": nothing written")


func test_a_session_that_began_and_saw_nothing_still_says_the_controls_were_at_rest() -> void:
	var cap := _started("input-rest")
	cap.begin(500)
	var summary := cap.stop()
	equal(summary["files"].size(), 1, "a resting session is evidence of rest")
	equal(_model(summary["files"][0])["events"], [[500, 0, 0, 0], [500, 0, 1, 0], [500, 0, 2, 0], [500, 0, 3, 0]], "one row per control")
	cap = _started("input-never")
	var never := cap.stop()
	equal(never["files"], [], "never began: no file")
	equal(never["notes"], [{"code": "exporter.segment_empty", "count": 1}], "said")
	equal(Array(DirAccess.get_files_at(cap.session.folder)), [], "no spool left")
	check(not cap.begin(5), "a stopped recording cannot begin")
	cap = _started("input-bad-begin")
	check(not cap.begin(-1), "a start before time 0")
	equal(cap.session.notes(), [{"code": "exporter.event_dropped", "count": 1, "reason": "time_range"}], "counted")
	cap.stop()


func test_the_same_session_gives_the_same_bytes_and_no_path_or_clock() -> void:
	var a := Sessions.recording(scratch("input-same-a"), "d", "a", {"signature": Exporter.signature()})
	var b := Sessions.recording(scratch("input-same-b"), "d", "a", {"signature": Exporter.signature()})
	var first := read_bytes(a.stop()["files"][0])
	equal(first, read_bytes(b.stop()["files"][0]), "reproducible")
	var text := first.get_string_from_utf8()
	check(not text.contains("/tmp") and not text.contains("shipcheck-tests") and not text.contains("res://"), "no folder in the file")


func test_a_failed_write_stops_the_recording_and_leaves_no_partial_file() -> void:
	var cap := _started("input-write-fail")
	cap.begin(1)
	for n in range(1, 1000):
		DirAccess.make_dir_absolute(cap.session.folder.path_join("i-%03d.input-sequence.json" % n))
	var summary := cap.stop()
	equal(summary["state"], "failed", "failed")
	equal(summary["files"], [], "no file")
	equal(summary["notes"][0]["code"], "exporter.names_exhausted", "the sink's reason")
	check(not ("shipcheck-spool" in "".join(_files(cap.session.folder))), "no spool left")


func test_a_spool_that_cannot_be_created_refuses_the_start() -> void:
	for blocked in ["i.input_ev.shipcheck-spool", "i.input_ap.shipcheck-spool"]:
		var folder := scratch("input-spool-blocked")
		DirAccess.make_dir_absolute(folder.path_join(blocked))
		var cap := InputCapture.new()
		var problems := cap.start(_config(folder))
		equal(problems[0]["code"], "exporter.spool_failed", blocked + ": refused")
		equal(cap.session.state, "idle", "idle")
		equal(Array(DirAccess.get_files_at(folder)), [], "the other spool is deleted again")


func test_a_failing_spool_stops_the_recording_and_says_why() -> void:
	var cap := _started("input-fail-put")
	cap._events.failed = true
	cap.begin(1)
	equal(cap.session.state, "failed", "failed")
	equal(cap.session.notes(), [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "write"}], "said")
	equal(Array(DirAccess.get_files_at(cap.session.folder)), [], "the spool files are deleted")
	check(not cap.event(2, 0, 0, 1000), "later rows are ignored")
	equal(cap.session.ignored, 1, "and counted")
	cap = _started("input-fail-first-row")
	cap._events.failed = true
	check(not cap.event(2, 0, 0, 1000), "the first row starts the recording and fails")
	equal(cap.session.state, "failed", "failed")
	cap = _started("input-fail-read")
	cap.begin(1)
	cap._events.failed = true
	var summary := cap.stop()
	equal(summary["state"], "failed", "the spool cannot be read back")
	equal(summary["notes"], [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "read"}], "said")
	equal(summary["files"], [], "no file")


func test_a_header_the_writer_refuses_writes_no_file() -> void:
	var cap := _started("input-fail-header")
	cap.begin(1)
	cap._labels = {"name": ""}
	var summary := cap.stop()
	equal(summary["state"], "failed", "the writer refused the header")
	equal(summary["notes"][0]["code"], "exporter.model_invalid", "with the validator's code")
	equal(summary["files"], [], "no file")


func test_a_write_that_fails_at_a_rollover_stops_the_recording() -> void:
	var cap := _started("input-fail-roll", {"max_rows": 5})
	for n in range(1, 1000):
		DirAccess.make_dir_absolute(cap.session.folder.path_join("i-%03d.input-sequence.json" % n))
	cap.begin(1)
	check(not cap.event(2, 0, 0, 1000), "the roll fails, the row is lost")
	equal(cap.session.state, "failed", "failed")
	equal(cap.session.ignored, 1, "counted")
	equal(cap.stop()["files"], [], "no file")


func test_regression_a_failed_commit_keeps_both_problems_of_the_sink_with_their_parameters() -> void:
	# E31 review: the capture forwarded only the first problem of the sink and its note kept only `step`, so the
	# leftover temporary file and the removal error never reached the summary
	var cap := _started("input-cleanup")
	cap.begin(100)
	cap.event(200, 0, 0, 500000)
	cap.session.writer = FailingWriter.new()
	var summary := cap.stop()
	equal(summary["state"], "failed", "failed")
	equal(summary["files"], [], "no file")
	equal(summary["notes"], FailingWriter.NOTES, "both problems, the write failure first, with their parameters")
	for note in summary["notes"]:
		check(not Messages.text(note).contains("{"), note["code"] + " renders no placeholder")
