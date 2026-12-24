extends "res://tests/case.gd"
## The performance capture on the runtime core (docs/exporters.md 3.4, docs/performance-budget.md 2 and 8.2):
## the sample sessions played with a synthetic clock give the section 8.2 files byte for byte, a capture
## rolls over before the caps, stops at the segment cap, and drops and counts what the format would refuse.

const FailingWriter = preload("res://tests/support/failing_writer.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Format = preload("res://addons/shipcheck/core/formats/performance_budget.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const Spool = preload("res://addons/shipcheck/core/capture/spool.gd")
const Synthetic = preload("res://tests/support/synthetic.gd")
const Vectors = preload("res://tests/support/vectors.gd")


func _files(folder: String) -> Array:
	var names := Array(DirAccess.get_files_at(folder))
	names.sort()
	return names


## The file as a model, validated by the E1 validator: the problems of a written file.
func _problems(path: String) -> Array:
	var parsed := Model.from_json(read_text(path))
	if not parsed["ok"]:
		return [{"problem": "not json"}]
	return Format.validate(parsed["value"])


func _config(folder: String, extra: Dictionary = {}) -> Dictionary:
	var config := Synthetic.config(folder, "t")
	config.merge(extra, true)
	return config


func test_the_complete_and_broken_sessions_are_the_section_8_2_files_byte_for_byte() -> void:
	for profile in ["complete", "broken"]:
		var folder := scratch("perf-" + profile)
		var cap := Synthetic.capture(folder, "s", profile == "broken")
		var summary := cap.stop()
		equal(summary["state"], "stopped", profile + " state")
		equal(summary["notes"], [], profile + " says nothing")
		equal(summary["files"], [folder.path_join("s-001.perf-capture.json")], profile + " one file")
		equal(read_bytes(summary["files"][0]), read_bytes(Vectors.ROOT.path_join("performance-budget/%s.expected.json" % profile)), profile + " bytes")
		equal(_files(folder), ["s-001.perf-capture.json"], profile + ": no spool or temporary file is left")


func test_the_streamed_file_is_what_the_canonical_writer_gives_for_the_whole_model() -> void:
	var folder := scratch("perf-writer")
	var cap := Synthetic.capture(folder, "w", true, {"signature": Exporter.signature(), "hardware": "Steam Deck", "engine": "godot 4.8 stable"})
	var path: String = cap.stop()["files"][0]
	var model: Dictionary = Model.from_json(read_text(path))["value"]
	equal(Exporter.encode("performance_budget", model)["bytes"], read_bytes(path), "writer(parse(file)) is the file")
	equal(model["x-exporter"], Exporter.signature(), "x-exporter from the signature")
	equal(model["capture"], {"name": "Racer playtest", "engine": "godot 4.8 stable", "hardware": "Steam Deck"}, "labels")
	equal(_problems(path), [], "valid")


func test_a_continued_session_is_rolled_over_into_files_that_stand_alone() -> void:
	var folder := scratch("perf-roll")
	var cap := Synthetic.capture(folder, "r", true, {"max_frames": 1000})
	var summary := cap.stop()
	equal(summary["files"].size(), 4, "3250 frames at 1000 a file")
	equal(summary["ignored"], 0, "nothing lost")
	var first := 0
	var markers_of_first := []
	for index in summary["files"].size():
		var path: String = summary["files"][index]
		equal(path.get_file(), "r-%03d.perf-capture.json" % (index + 1), "name in session order")
		equal(_problems(path), [], path.get_file() + " is valid alone")
		var model: Dictionary = Model.from_json(read_text(path))["value"]
		var frames: Array = model["frames"]
		equal(model["budget"], Vectors.load_json(Vectors.ROOT.path_join("performance-budget/broken.model.json"))["budget"], "the budget is repeated")
		equal(frames[0][0] > 0, true, "frames")
		markers_of_first.append(model["markers"][0])
		# The first marker of every file is the scene running at its first frame, at that frame's time.
		equal(model["markers"][0], [frames[0][0], Synthetic.scene_of(first)], "file %d starts with a marker for its scene" % index)
		for f in frames.size():
			var row: Array = Synthetic.row(first + f, frames[f][0], true)
			equal(frames[f], row, "frame %d of file %d" % [f, index])
		first += frames.size()
	equal(first, 3250, "every frame is in one file")
	equal(markers_of_first[0], [1000000, 0], "the first file starts with the first scene")


func test_the_capture_stops_at_the_number_of_files_the_backend_judges() -> void:
	var folder := scratch("perf-exhaust")
	var cap := Synthetic.capture(folder, "x", false, {"max_frames": 1000, "max_segments": 2})
	var summary := cap.stop()
	equal(summary["state"], "exhausted", "stopped writing")
	equal(summary["files"].size(), 2, "two files")
	equal(cap.frames_written, 2000, "two files of rows")
	equal(summary["ignored"], 1250, "the rest is counted, not written")
	equal(summary["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "2"}], "said once")
	equal(_files(folder), ["x-001.perf-capture.json", "x-002.perf-capture.json"], "no third file, no spool")
	equal(cap.frame(99999999, 1, 0, 0), false, "later frames are ignored")


func test_the_default_number_of_files_is_six() -> void:
	var folder := scratch("perf-six")
	var cap := PerfCapture.new()
	check(cap.start(_config(folder, {"max_frames": 1, "scenes": {}, "budget": {}})).is_empty(), "started")
	equal(cap.session.max_segments, 6, "the default of the backend")
	var t := 0
	for i in 20:
		t += 10
		cap.frame(t, 5, 1, 1)
	equal(cap.stop()["files"].size(), 6, "six files")
	equal(cap.session.state, "exhausted", "then it stops")


func test_a_session_without_scenes_is_one_scene_and_no_markers() -> void:
	var folder := scratch("perf-single")
	var cap := PerfCapture.new()
	check(cap.start({"requested": true, "debug_build": true, "folder": folder, "stem": "one", "signature": "", "metrics": ["memoryBytes"]}).is_empty(), "started")
	cap.frame(10, 16667, 0, 5000)
	cap.frame(20, 16667, 0, 5001)
	var path: String = cap.stop()["files"][0]
	equal(read_text(path), "{\n\"format\": \"shipcheck.perf-capture\",\n\"formatVersion\": 1,\n\"scenes\": [\"session\"],\n\"metrics\": [\"memoryBytes\"],\n\"frames\": [\n[10,16667,5000],\n[20,16667,5001]\n]\n}\n", "the whole document")
	equal(_problems(path), [], "valid")


func test_the_metric_columns_follow_the_order_the_developer_gave() -> void:
	var folder := scratch("perf-order")
	var cap := PerfCapture.new()
	check(cap.start(_config(folder, {"metrics": ["memoryBytes", "drawCalls"], "scenes": {}, "budget": {}})).is_empty(), "started")
	cap.frame(1, 2, 300, 4000)
	var path: String = cap.stop()["files"][0]
	check(read_text(path).contains("\"metrics\": [\"memoryBytes\", \"drawCalls\"]"), "the metrics")
	check(read_text(path).contains("[1,2,4000,300]"), "memory first")
	cap = PerfCapture.new()
	check(cap.start(_config(folder, {"metrics": [], "scenes": {}, "budget": {}})).is_empty(), "started without metrics")
	cap.frame(1, 2, 300, 4000)
	check(read_text(cap.stop()["files"][0]).contains("\n[1,2]\n"), "a row of two")


func test_a_row_the_format_would_refuse_is_dropped_and_counted_never_edited() -> void:
	var folder := scratch("perf-drops")
	var cap := PerfCapture.new()
	check(cap.start(_config(folder, {"scenes": {}, "budget": {}})).is_empty(), "started")
	check(cap.frame(100, 1000, 1, 1), "a good frame")
	check(not cap.frame(100, 1000, 1, 1), "the same time")
	check(not cap.frame(50, 1000, 1, 1), "an earlier time")
	check(not cap.frame(200, 0, 1, 1), "a frame time of 0")
	check(not cap.frame(200, 60000001, 1, 1), "a frame over a minute")
	check(not cap.frame(200, 1000, -1, 1), "negative draw calls")
	check(not cap.frame(200, 1000, 100000001, 1), "too many draw calls")
	check(not cap.frame(200, 1000, 1, 1099511627776), "memory over 2^40 - 1")
	check(not cap.frame(-1, 1000, 1, 1), "a negative time")
	check(not cap.frame(9007199254740992, 1000, 1, 1), "a time over 2^53 - 1")
	check(cap.frame(200, 1000, 100000000, 1099511627775), "the largest values")
	var summary := cap.stop()
	var by_reason := {}
	for note in summary["notes"]:
		by_reason[note["reason"]] = note["count"]
	equal(by_reason, {"time_order": 2, "frame_time": 2, "metric_range": 3, "time_range": 2}, "counted by reason")
	var model: Dictionary = Model.from_json(read_text(summary["files"][0]))["value"]
	equal(model["frames"], [[100, 1000, 1, 1], [200, 1000, 100000000, 1099511627775]], "only the good rows are written")


func test_markers_follow_the_scene_table() -> void:
	var folder := scratch("perf-markers")
	var cap := PerfCapture.new()
	check(cap.start(_config(folder)).is_empty(), "started")
	check(cap.scene(10, Synthetic.PATHS[1]), "a mapped scene")
	check(not cap.scene(5, Synthetic.PATHS[0]), "a marker back in time is dropped")
	check(not cap.scene(20, "res://unknown.tscn"), "an unmapped scene is no marker")
	check(not cap.scene(21, "res://unknown.tscn"), "and is said once")
	check(cap.scene(10, Synthetic.PATHS[0]), "an equal time is allowed")
	cap.frame(10, 1000, 1, 1)
	var summary := cap.stop()
	var model: Dictionary = Model.from_json(read_text(summary["files"][0]))["value"]
	equal(model["markers"], [[10, 1], [10, 0]], "the markers")
	var codes := {}
	for note in summary["notes"]:
		codes[note["code"]] = note["count"]
	equal(codes, {"exporter.marker_dropped": 1, "exporter.scene_unmapped": 1}, "counted: the unmapped scene is said once")
	equal(summary["notes"][1]["scene"], "res://unknown.tscn", "the first unmapped scene is named")


func test_a_marker_over_the_limit_is_dropped() -> void:
	var cap := PerfCapture.new()
	check(cap.start(_config(scratch("perf-many-markers"))).is_empty(), "started")
	var taken := 0
	for i in Format.MAX_MARKERS:
		taken += 1 if cap.scene(i, Synthetic.PATHS[i % 3]) else 0
	equal(taken, Format.MAX_MARKERS, "10000 markers")
	check(not cap.scene(Format.MAX_MARKERS, Synthetic.PATHS[0]), "the 10001st marker")
	equal(cap.session.notes()[0], {"code": "exporter.marker_dropped", "count": 1, "reason": "limit"}, "counted")
	cap.frame(Format.MAX_MARKERS, 1000, 1, 1)
	equal(_problems(cap.stop()["files"][0]), [], "10000 markers are valid")


func test_a_file_is_finished_when_the_markers_reach_90_percent() -> void:
	var cap := PerfCapture.new()
	check(cap.start(_config(scratch("perf-roll-markers"))).is_empty(), "started")
	for i in 9000:
		cap.scene(i, Synthetic.PATHS[i % 3])
	cap.frame(9000, 1000, 1, 1)
	cap.frame(9001, 1000, 1, 1)
	var summary := cap.stop()
	equal(summary["files"].size(), 2, "the second frame goes into a new file")
	equal(summary["notes"], [], "nothing lost")
	var first: Dictionary = Model.from_json(read_text(summary["files"][0]))["value"]
	var second: Dictionary = Model.from_json(read_text(summary["files"][1]))["value"]
	equal(first["markers"].size(), 9000, "9000 markers in the first file")
	equal(second["markers"], [[9001, 2]], "the next file starts with the scene that was running (marker 8999: boss_arena)")
	equal([_problems(summary["files"][0]), _problems(summary["files"][1])], [[], []], "both valid")


func test_frames_before_the_first_scene_marker_are_written_unscoped() -> void:
	# docs/performance-budget.md 2.4: a frame before the first marker is legal; the backend reports it.
	var cap := PerfCapture.new()
	check(cap.start(_config(scratch("perf-unscoped"))).is_empty(), "started")
	check(cap.frame(1, 1000, 1, 1), "no scene yet: the frame is taken")
	check(not cap.scene(2, "res://unknown.tscn"), "an unmapped scene is no marker")
	check(cap.frame(3, 1000, 1, 1), "still taken")
	check(cap.scene(4, Synthetic.PATHS[2]), "the first mapped scene")
	check(cap.frame(5, 1000, 1, 1), "scoped now")
	var summary := cap.stop()
	var model: Dictionary = Model.from_json(read_text(summary["files"][0]))["value"]
	equal(model["markers"], [[4, 2]], "one marker, after two frames")
	equal(model["frames"].size(), 3, "all three frames are written")
	equal(_problems(summary["files"][0]), [], "valid")
	equal(cap.frames_written, 3, "counted")


func test_a_file_of_several_scenes_with_no_marker_cannot_be_written_and_says_so() -> void:
	# The format refuses markers missing with two or more scenes (2.4): the frames are counted, not hidden.
	var folder := scratch("perf-nomarker")
	var cap := PerfCapture.new()
	check(cap.start(_config(folder)).is_empty(), "started")
	for i in 5:
		check(cap.frame(i + 1, 1000, 1, 1), "frame %d" % i)
	var summary := cap.stop()
	equal(summary["files"], [], "no file")
	equal(summary["notes"], [{"code": "exporter.frame_dropped", "count": 5, "reason": "no_scene"}], "the five frames are counted")
	equal(cap.frames_written, 0, "none written")
	equal(Array(DirAccess.get_files_at(folder)), [], "no spool left")


func test_nothing_starts_unasked_and_a_release_build_needs_the_opt_in() -> void:
	var folder := scratch("perf-guard")
	var cap := PerfCapture.new()
	equal(cap.start(_config(folder, {"requested": false})), [{"code": "exporter.capture_not_requested"}], "not asked")
	equal(cap.start(_config(folder, {"debug_build": false})), [{"code": "exporter.capture_release_blocked"}], "release")
	equal(cap.frame(1, 1, 1, 1), false, "no frame is taken")
	equal(cap.stop()["files"], [], "no file")
	equal(_files(folder), [], "nothing on disk")
	check(cap.start(_config(folder, {"debug_build": false, "allow_release": true})).is_empty(), "release with the explicit opt-in")
	equal(cap.start(_config(folder)), [{"code": "exporter.capture_already_running"}], "a second start")
	cap.stop()


func test_a_bad_setting_refuses_the_start_and_leaves_nothing() -> void:
	var folder := scratch("perf-refused")
	var cap := PerfCapture.new()
	var budget_bad := {"default": {"minFps": 0}}
	var cases := {
		"missing folder": [{"folder": "/tmp/shipcheck-tests/none-here"}, "exporter.destination_missing"],
		"relative folder": [{"folder": "rel"}, "exporter.destination_missing"],
		"stem": [{"stem": "a/b"}, "exporter.name_invalid"],
		"segments": [{"max_segments": 0}, "exporter.config_invalid"],
		"segments high": [{"max_segments": 1000}, "exporter.config_invalid"],
		"signature": [{"signature": "a\nb"}, "exporter.config_invalid"],
		"max_frames": [{"max_frames": 0}, "exporter.config_invalid"],
		"max_frames high": [{"max_frames": 225001}, "exporter.config_invalid"],
		"max_frames type": [{"max_frames": "9"}, "exporter.config_invalid"],
		"metrics type": [{"metrics": "drawCalls"}, "exporter.config_invalid"],
		"scenes type": [{"scenes": []}, "exporter.config_invalid"],
		"budget type": [{"budget": []}, "exporter.config_invalid"],
		"scene id": [{"scenes": {"a.tscn": "Bad Id"}}, "exporter.scene_id_invalid"],
		"scene id type": [{"scenes": {"a.tscn": 5}}, "exporter.scene_id_invalid"],
		"metric name": [{"metrics": ["fps"]}, "exporter.model_invalid"],
		"budget range": [{"budget": budget_bad}, "exporter.model_invalid"],
		"budget scene": [{"budget": {"scenes": [{"id": "nowhere", "minFps": 30}]}}, "exporter.model_invalid"],
	}
	for name in cases:
		var problems := cap.start(_config(folder, cases[name][0]))
		check(not problems.is_empty() and problems[0]["code"] == cases[name][1], "%s: %s" % [name, problems])
		equal(cap.session.state, "idle", name + ": idle")
		equal(_files(folder), [], name + ": nothing written")


func test_the_labels_are_cleaned_and_an_empty_one_is_left_out() -> void:
	var folder := scratch("perf-labels")
	var cap := PerfCapture.new()
	var long_name := "n".repeat(130)
	check(cap.start(_config(folder, {"scenes": {}, "budget": {}, "name": "A\tB\u0001" + long_name, "engine": "\n\u0007", "hardware": ""})).is_empty(), "started")
	cap.frame(1, 1, 1, 1)
	var model: Dictionary = Model.from_json(read_text(cap.stop()["files"][0]))["value"]
	equal(model["capture"], {"name": ("AB" + long_name).left(120)}, "control characters removed, cut to 120, empty ones omitted")
	cap = PerfCapture.new()
	check(cap.start(_config(folder, {"scenes": {}, "budget": {}, "name": "", "engine": ""})).is_empty(), "started with no label")
	cap.frame(1, 1, 1, 1)
	check(not read_text(cap.stop()["files"][0]).contains("\"capture\""), "no capture member and never an empty string")


func test_the_same_session_gives_the_same_bytes_and_no_path_or_clock() -> void:
	var a := Synthetic.capture(scratch("perf-same-a"), "d", true, {"signature": Exporter.signature()})
	var b := Synthetic.capture(scratch("perf-same-b"), "d", true, {"signature": Exporter.signature()})
	var first := read_bytes(a.stop()["files"][0])
	equal(first, read_bytes(b.stop()["files"][0]), "reproducible")
	var text := first.get_string_from_utf8()
	check(not text.contains("res://") and not text.contains("/tmp") and not text.contains("shipcheck-tests"), "no scene path and no folder in the file")
	check(not text.contains("2026") or text.contains("shipcheck-godot"), "no date")


func test_a_spool_left_by_a_killed_run_is_deleted_at_the_next_start_and_said() -> void:
	var folder := scratch("perf-stale")
	for name in ["old-1.perf.shipcheck-spool", "keep me.perf.shipcheck-spool", "notes.txt", "keep.json"]:
		var file := FileAccess.open(folder.path_join(name), FileAccess.WRITE)
		file.store_string("x")
		file.close()
	var cap := PerfCapture.new()
	check(cap.start(_config(folder, {"scenes": {}, "budget": {}})).is_empty(), "started")
	equal(_files(folder), ["keep me.perf.shipcheck-spool", "keep.json", "notes.txt", "t.perf.shipcheck-spool"], "only a spool of ours with a valid name is deleted; this run's spool exists")
	equal(cap.session.notes(), [{"code": "exporter.spool_discarded", "count": 1, "name": "old-1.perf.shipcheck-spool"}], "said")
	equal(cap.stop()["files"], [], "no frame: no file")
	equal(_files(folder), ["keep me.perf.shipcheck-spool", "keep.json", "notes.txt"], "and no spool is left")
	equal(cap.session.notes()[1], {"code": "exporter.segment_empty", "count": 1}, "an empty capture says so")


func test_a_failed_write_stops_the_capture_and_leaves_no_partial_file() -> void:
	var folder := scratch("perf-write-fail")
	var cap := PerfCapture.new()
	check(cap.start(_config(folder, {"scenes": {}, "budget": {}})).is_empty(), "started")
	cap.frame(1, 1, 1, 1)
	for n in range(1, 1000):
		DirAccess.make_dir_absolute(folder.path_join("t-%03d.perf-capture.json" % n))
	var summary := cap.stop()
	equal(summary["state"], "failed", "failed")
	equal(summary["files"], [], "no file")
	equal(summary["notes"][0]["code"], "exporter.names_exhausted", "the sink's reason")
	check(not (Spool.SUFFIX in "".join(_files(folder))), "no spool left")


func test_a_spool_that_cannot_be_created_refuses_the_start() -> void:
	var folder := scratch("perf-spool-blocked")
	DirAccess.make_dir_absolute(folder.path_join("t.perf.shipcheck-spool"))
	var cap := PerfCapture.new()
	var problems := cap.start(_config(folder, {"scenes": {}, "budget": {}}))
	equal(problems[0]["code"], "exporter.spool_failed", "refused")
	equal(cap.session.state, "idle", "idle")
	equal(cap.scene(1, "res://a.tscn"), false, "no scene is taken when nothing runs")


func _started(name: String) -> PerfCapture:
	var cap := PerfCapture.new()
	check(cap.start(_config(scratch(name), {"scenes": {}, "budget": {}})).is_empty(), "started")
	return cap


func test_a_failing_spool_stops_the_capture_and_says_why() -> void:
	var cap := _started("perf-fail-put")
	cap._spool.failed = true
	check(not cap.frame(1, 1000, 1, 1), "the row is lost")
	equal(cap.session.state, "failed", "failed")
	equal(cap.session.notes(), [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "write"}], "said")
	equal(Array(DirAccess.get_files_at(cap.session.folder)), [], "the spool file is deleted")
	check(not cap.frame(2, 1000, 1, 1), "later frames are ignored")
	equal(cap.session.ignored, 1, "and counted")
	cap = _started("perf-fail-read")
	cap.frame(1, 1000, 1, 1)
	cap._spool.failed = true
	var summary := cap.stop()
	equal(summary["state"], "failed", "the spool cannot be read back")
	equal(summary["notes"], [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "read"}], "said")
	equal(summary["files"], [], "no file")


func test_a_header_the_writer_refuses_or_a_short_spool_writes_no_file() -> void:
	var cap := _started("perf-fail-header")
	cap.frame(1, 1000, 1, 1)
	cap._labels = {"name": ""}
	var summary := cap.stop()
	equal(summary["state"], "failed", "the writer refused the header")
	equal(summary["notes"][0]["code"], "exporter.model_invalid", "with the validator's code")
	equal(summary["files"], [], "no file")
	cap = _started("perf-fail-short")
	cap.frame(1, 1000, 1, 1)
	cap._frames = 5
	summary = cap.stop()
	equal(summary["notes"], [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "short"}], "the spool holds fewer rows than were counted")
	equal(summary["files"], [], "no file is written from a damaged spool")


func test_a_write_that_fails_at_a_rollover_stops_the_capture() -> void:
	var folder := scratch("perf-fail-roll")
	for n in range(1, 1000):
		DirAccess.make_dir_absolute(folder.path_join("t-%03d.perf-capture.json" % n))
	var cap := PerfCapture.new()
	check(cap.start(_config(folder, {"scenes": {}, "budget": {}, "max_frames": 1})).is_empty(), "started")
	check(cap.frame(1, 1000, 1, 1), "the first frame")
	check(not cap.frame(2, 1000, 1, 1), "the roll fails, the frame is lost")
	equal(cap.session.state, "failed", "failed")
	equal(cap.session.ignored, 1, "counted")
	equal(cap.session.notes()[0]["code"], "exporter.names_exhausted", "the sink's reason")
	equal(cap.stop()["files"], [], "no file")


func test_regression_a_failed_commit_keeps_both_problems_of_the_sink_with_their_parameters() -> void:
	# E31 review: the capture forwarded only the first problem of the sink and its note kept only `step`, so the
	# leftover temporary file and the removal error never reached the summary
	var cap := _started("perf-cleanup")
	cap.frame(1, 1000, 1, 1)
	cap.session.writer = FailingWriter.new()
	var summary := cap.stop()
	equal(summary["state"], "failed", "failed")
	equal(summary["files"], [], "no file")
	equal(summary["notes"], FailingWriter.NOTES, "both problems, the write failure first, with their parameters")
	for note in summary["notes"]:
		check(not Messages.text(note).contains("{"), note["code"] + " renders no placeholder")
