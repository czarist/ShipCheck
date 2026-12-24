extends "res://tests/case.gd"
## The session stability capture on the runtime core (docs/exporters.md 3.7, docs/session-stability.md 2 and
## 8.2): the sample sessions played with a synthetic clock give the section 8.2 files byte for byte, a capture
## rolls over before the caps, stops at the segment cap, and drops and counts what the format would refuse.

const FailingWriter = preload("res://tests/support/failing_writer.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Counters = preload("res://addons/shipcheck/core/capture/counters.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Format = preload("res://addons/shipcheck/core/formats/session_stability.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Sessions = preload("res://tests/support/sessions.gd")
const Stability = preload("res://addons/shipcheck/core/capture/stability_capture.gd")
const Vectors = preload("res://tests/support/vectors.gd")


func _files(folder: String) -> Array:
	var names = Array(names(folder))
	names.sort()
	return names


func _model(path: String) -> Dictionary:
	return Model.from_json(read_text(path))["value"]


func _problems(path: String) -> Array:
	var parsed = Model.from_json(read_text(path))
	if not parsed["ok"]:
		return [{"problem": "not json"}]
	return Format.validate(parsed["value"])


func _config(folder: String, extra: Dictionary = {}) -> Dictionary:
	var config = {"requested": true, "debug_build": true, "folder": folder, "stem": "s", "signature": "",
		"resources": [{"id": "mem", "kind": "memory", "unit": "bytes"}, {"id": "nodes", "kind": "objects", "unit": "count", "maxGrowthPerMinute": 7}]}
	config.merge(extra, true)
	return config


func _started(name: String, extra: Dictionary = {}) -> Stability:
	var cap = Stability.new()
	check(cap.start(_config(scratch(name), extra)).empty(), "started")
	return cap


func test_the_complete_and_broken_sessions_are_the_section_8_2_files_byte_for_byte() -> void:
	for profile in ["complete", "broken"]:
		var folder = scratch("stab-" + profile)
		var cap = Sessions.stability(folder, "s", profile == "broken")
		var summary = cap.stop()
		equal(summary["state"], "stopped", profile + " state")
		equal(summary["notes"], [], profile + " says nothing")
		equal(summary["files"], [folder.plus_file("s-001.session-stability.json")], profile + " one file")
		equal(read_bytes(summary["files"][0]), read_bytes(Vectors.ROOT.plus_file("session-stability/%s.expected.json" % profile)), profile + " bytes")
		equal(_files(folder), ["s-001.session-stability.json"], profile + ": no spool or temporary file is left")
		equal(cap.samples_written, 1083 if profile == "complete" else 1498, profile + " samples")


func test_the_streamed_file_is_what_the_canonical_writer_gives_for_the_whole_model() -> void:
	var folder = scratch("stab-writer")
	var cap = Sessions.stability(folder, "w", true, {"signature": Exporter.signature(), "engine": "godot 4.8 stable", "build": "abc123", "warmup_ms": 600000})
	var path: String = cap.stop()["files"][0]
	var model = _model(path)
	equal(Exporter.encode("session_stability", model)["bytes"], read_bytes(path), "writer(parse(file)) is the file")
	equal(model["x-exporter"], Exporter.signature(), "x-exporter from the signature")
	equal(model["session"], {"name": Sessions.NAME, "engine": "godot 4.8 stable", "build": "abc123", "warmupMs": 600000}, "labels and the declared warm-up")
	equal(_problems(path), [], "valid")


func test_the_resources_are_the_developers_declaration_with_the_limit_only_when_set() -> void:
	var cap = _started("stab-limit")
	cap.sample(0, 1000, 5)
	cap.sample(1, 1000, 6)
	var model = _model(cap.stop()["files"][0])
	equal(model["resources"][0], {"id": "mem", "kind": "memory", "unit": "bytes", "samples": [[1000, 5]]}, "no limit written when none is set")
	equal(model["resources"][1], {"id": "nodes", "kind": "objects", "unit": "count", "maxGrowthPerMinute": 7, "samples": [[1000, 6]]}, "the developer's limit")
	check(not model.has("session"), "no session member when there is nothing to say: the warm-up is left to the format's default")


func test_a_sample_the_format_would_refuse_is_dropped_and_counted_never_edited() -> void:
	var cap = _started("stab-drops")
	check(cap.sample(0, 100, 10), "a good sample")
	check(not cap.sample(0, 100, 11), "the same time")
	check(not cap.sample(0, 50, 11), "an earlier time")
	check(cap.sample(1, 50, 3), "another resource has its own clock")
	check(not cap.sample(0, -1, 1), "a negative time")
	check(not cap.sample(0, Format.MAX_T + 1, 1), "a time over 2^40 - 1")
	check(not cap.sample(0, 200, -1), "a negative value")
	check(not cap.sample(0, 200, 9007199254740992), "a value over 2^53 - 1")
	check(not cap.sample(2, 200, 1), "a resource that was not declared")
	check(not cap.sample(-1, 200, 1), "a negative resource")
	check(cap.sample(0, Format.MAX_T, 9007199254740991), "the largest time and value")
	var summary = cap.stop()
	var by_reason = {}
	for note in summary["notes"]:
		by_reason[note["reason"]] = note["count"]
	equal(by_reason, {"time_order": 2, "time_range": 2, "value_range": 2, "unknown_resource": 2}, "counted by reason")
	var model = _model(summary["files"][0])
	equal(model["resources"][0]["samples"], [[100, 10], [Format.MAX_T, 9007199254740991]], "only the good rows are written")
	equal(_problems(summary["files"][0]), [], "valid")


func test_the_timer_is_due_once_per_interval_and_never_catches_up() -> void:
	var cap = _started("stab-timer", {"interval_ms": 500})
	check(cap.tick_due(10), "the first call is due")
	check(not cap.tick_due(10), "not twice at once")
	check(not cap.tick_due(509), "not before the interval")
	check(cap.tick_due(510), "due at the interval")
	check(cap.tick_due(5000), "a stall of the game gives one tick")
	check(not cap.tick_due(5001), "and no burst after it")
	cap.stop()
	check(not cap.tick_due(999999), "a stopped capture is never due")
	equal(Stability.DEFAULT_INTERVAL_MS, 1000, "one sample a second by default")


func test_a_file_is_finished_when_a_resource_reaches_90_percent_of_its_cap_and_the_next_stands_alone() -> void:
	var folder = scratch("stab-roll-own")
	var cap = Stability.new()
	check(cap.start(_config(folder, {"max_samples": 100, "warmup_ms": 300000, "name": "soak"})).empty(), "started")
	for i in 250:
		cap.sample(0, 1000 + i * 10, 500 + i)
		if i % 2 == 0:
			cap.sample(1, 1000 + i * 10, i)
	var summary = cap.stop()
	equal(summary["files"].size(), 3, "250 samples at 100 a file")
	equal(summary["notes"], [], "nothing lost")
	var firsts = []
	var total = 0
	for index in summary["files"].size():
		var path: String = summary["files"][index]
		equal(path.get_file(), "s-%03d.session-stability.json" % (index + 1), "name in session order")
		equal(_problems(path), [], path.get_file() + " is valid alone")
		var model = _model(path)
		equal(model["session"]["warmupMs"], 300000 if index == 0 else 0, "the warm-up is the game's in the first file and 0 in a continuation")
		equal(model["session"]["name"], "soak", "the label is repeated")
		equal(model["resources"][1]["maxGrowthPerMinute"], 7, "the declaration is repeated")
		firsts.append(model["resources"][0]["samples"][0])
		total += model["resources"][0]["samples"].size()
	equal(firsts, [[1000, 500], [2000, 600], [3000, 700]], "each file continues where the last stopped")
	equal(total, 250, "every sample is in one file")


func test_a_file_is_finished_at_90_percent_of_the_samples_of_the_file() -> void:
	var cap = _started("stab-roll-file", {"max_file_samples": 10})
	for i in 25:
		cap.sample(i % 2, 1000 + i, i)
	var summary = cap.stop()
	equal(summary["files"].size(), 3, "25 samples at 10 a file")
	var counts = []
	for path in summary["files"]:
		counts.append(_model(path)["resources"][0]["samples"].size() + _model(path)["resources"][1]["samples"].size())
		equal(_problems(path), [], path.get_file() + " is valid")
	equal(counts, [10, 10, 5], "the samples of every file")


func test_the_capture_stops_at_the_three_files_the_backend_judges() -> void:
	var folder = scratch("stab-exhaust")
	var cap = Stability.new()
	check(cap.start(_config(folder, {"max_samples": 10})).empty(), "started")
	equal(cap.session.max_segments, 3, "the default is the backend's number for a series")
	for i in 100:
		cap.sample(0, i + 1, i)
	var summary = cap.stop()
	equal(summary["state"], "exhausted", "stopped writing")
	equal(summary["files"].size(), 3, "three files")
	equal(cap.samples_written, 30, "three files of samples")
	equal(summary["ignored"], 70, "the rest is counted, not written")
	equal(summary["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "3"}], "said once")
	equal(_files(folder), ["s-001.session-stability.json", "s-002.session-stability.json", "s-003.session-stability.json"], "no fourth file, no spool")
	equal(cap.sample(0, 5000, 1), false, "later samples are ignored")
	cap = Stability.new()
	check(cap.start(_config(folder, {"max_samples": 10, "max_segments": 5, "stem": "more"})).empty(), "a developer's limit raises it")
	equal(cap.session.max_segments, 5, "five")
	cap.stop()


func test_the_row_estimate_never_falls_short_of_the_file_and_the_bytes_cap_finishes_a_file() -> void:
	var cap = _started("stab-bytes")
	var t = 1000000000000
	for i in 3000:
		cap.sample(0, t + i, 9007199254730000 + i)
		cap.sample(1, t + i, i)
	var head: int = cap._head
	var estimate: int = head + cap._bytes
	var size = read_bytes(cap.stop()["files"][0]).size()
	check(size <= estimate and size >= estimate - 2, "the file is %d bytes, the estimate %d" % [size, estimate])
	equal(Rollover.stability_full(0, 0, Rollover.BYTES - Rollover.ROW_RESERVE - head - 1, head, 45000, 180000), false, "under 6 MiB")
	equal(Rollover.stability_full(0, 0, Rollover.BYTES - Rollover.ROW_RESERVE - head, head, 45000, 180000), true, "6 MiB with the header")
	equal(Rollover.stability_full(45000, 0, 0, head, 45000, 180000), true, "90% of 50000 samples of a resource")
	equal(Rollover.stability_full(0, 180000, 0, head, 45000, 180000), true, "90% of 200000 samples of a file")
	equal(Rollover.stability_full(44999, 179999, 0, head, 45000, 180000), false, "one short of both")


func test_the_unset_session_is_not_a_file_and_leaves_nothing() -> void:
	var folder = scratch("stab-empty")
	var cap = Stability.new()
	check(cap.start(_config(folder)).empty(), "started")
	equal(_files(folder), ["s.stab_mem.shipcheck-spool", "s.stab_nodes.shipcheck-spool"], "one spool for each resource while it runs")
	var summary = cap.stop()
	equal(summary["files"], [], "no sample: no file")
	equal(summary["notes"], [{"code": "exporter.segment_empty", "count": 1}], "said")
	equal(_files(folder), [], "no spool is left")
	equal(cap.stop()["state"], "stopped", "stopping twice changes nothing")


func test_nothing_starts_unasked_and_a_release_build_needs_the_opt_in() -> void:
	var folder = scratch("stab-guard")
	var cap = Stability.new()
	equal(cap.start(_config(folder, {"requested": false})), [{"code": "exporter.capture_not_requested"}], "not asked")
	equal(cap.start(_config(folder, {"debug_build": false})), [{"code": "exporter.capture_release_blocked"}], "release")
	equal(cap.sample(0, 1, 1), false, "no sample is taken")
	equal(cap.tick_due(1), false, "no timer")
	equal(_files(folder), [], "nothing on disk")
	check(cap.start(_config(folder, {"debug_build": false, "allow_release": true})).empty(), "release with the explicit opt-in")
	equal(cap.start(_config(folder)), [{"code": "exporter.capture_already_running"}], "a second start")
	cap.stop()


func test_a_bad_setting_refuses_the_start_and_leaves_nothing() -> void:
	var folder = scratch("stab-refused")
	var cap = Stability.new()
	var ok = {"id": "a", "kind": "memory", "unit": "bytes"}
	var cases = {
		"missing folder": [{"folder": "/tmp/shipcheck-tests/none-here"}, "exporter.destination_missing"],
		"stem": [{"stem": "a/b"}, "exporter.name_invalid"],
		"segments": [{"max_segments": 0}, "exporter.config_invalid"],
		"resources type": [{"resources": "mem"}, "exporter.config_invalid"],
		"interval low": [{"interval_ms": 99}, "exporter.config_invalid"],
		"interval high": [{"interval_ms": 60001}, "exporter.config_invalid"],
		"interval type": [{"interval_ms": "1000"}, "exporter.config_invalid"],
		"max samples": [{"max_samples": 45001}, "exporter.config_invalid"],
		"max file samples": [{"max_file_samples": 0}, "exporter.config_invalid"],
		"no resource": [{"resources": []}, "exporter.model_invalid"],
		"17 resources": [{"resources": _many(17)}, "exporter.model_invalid"],
		"id": [{"resources": [{"id": "Mem", "kind": "memory", "unit": "bytes"}]}, "exporter.model_invalid"],
		"duplicate id": [{"resources": [ok, ok]}, "exporter.model_invalid"],
		"kind": [{"resources": [{"id": "a", "kind": "cpu", "unit": "bytes"}]}, "exporter.model_invalid"],
		"kind and unit": [{"resources": [{"id": "a", "kind": "memory", "unit": "count"}]}, "exporter.model_invalid"],
		"limit": [{"resources": [{"id": "a", "kind": "memory", "unit": "bytes", "maxGrowthPerMinute": 0}]}, "exporter.model_invalid"],
		"warm-up": [{"warmup_ms": 3600001}, "exporter.model_invalid"],
		"warm-up type": [{"warmup_ms": "5"}, "exporter.model_invalid"],
	}
	for name in cases:
		var problems = cap.start(_config(folder, cases[name][0]))
		check(not problems.empty() and problems[0]["code"] == cases[name][1], "%s: %s" % [name, problems])
		equal(cap.session.state, "idle", name + ": idle")
		equal(_files(folder), [], name + ": nothing written")


func _many(count: int) -> Array:
	var list = []
	for i in count:
		list.append({"id": "r%d" % i, "kind": "memory", "unit": "bytes"})
	return list


func test_sixteen_resources_are_one_spool_each_and_a_label_is_cleaned_or_left_out() -> void:
	var folder = scratch("stab-sixteen")
	var cap = Stability.new()
	check(cap.start(_config(folder, {"resources": _many(16), "name": "A\tB\u0001" + "n".repeat(130), "engine": "\n", "build": ""})).empty(), "started")
	equal(_files(folder).size(), 16, "16 spools")
	for r in 16:
		cap.sample(r, 10, r)
	var path: String = cap.stop()["files"][0]
	var model = _model(path)
	equal(model["session"], {"name": ("AB" + "n".repeat(130)).left(120)}, "control characters removed, cut to 120, empty labels omitted, never an empty string")
	equal(model["resources"].size(), 16, "16 resources")
	equal(_problems(path), [], "valid")


func test_the_same_session_gives_the_same_bytes_and_no_path_or_clock() -> void:
	var a = Sessions.stability(scratch("stab-same-a"), "d", true, {"signature": Exporter.signature()})
	var b = Sessions.stability(scratch("stab-same-b"), "d", true, {"signature": Exporter.signature()})
	var first = read_bytes(a.stop()["files"][0])
	equal(first, read_bytes(b.stop()["files"][0]), "reproducible")
	var text = first.get_string_from_utf8()
	check(not has(text, "/tmp") and not has(text, "shipcheck-tests") and not has(text, "res://"), "no folder in the file")
	check(not has(text, "2026") and not has(text, "T0"), "no date")


func test_a_failed_write_stops_the_capture_and_leaves_no_partial_file() -> void:
	var cap = _started("stab-write-fail")
	cap.sample(0, 1, 1)
	for n in range(1, 1000):
		Directory.new().make_dir(cap.session.folder.plus_file("s-%03d.session-stability.json" % n))
	var summary = cap.stop()
	equal(summary["state"], "failed", "failed")
	equal(summary["files"], [], "no file")
	equal(summary["notes"][0]["code"], "exporter.names_exhausted", "the sink's reason")
	check(not ("shipcheck-spool" in PoolStringArray(_files(cap.session.folder)).join("")), "no spool left")


func test_a_spool_that_cannot_be_created_refuses_the_start() -> void:
	var folder = scratch("stab-spool-blocked")
	Directory.new().make_dir(folder.plus_file("s.stab_nodes.shipcheck-spool"))
	var cap = Stability.new()
	var problems = cap.start(_config(folder))
	equal(problems[0]["code"], "exporter.spool_failed", "refused")
	equal(cap.session.state, "idle", "idle")
	equal(Array(names(folder)), [], "the spool of the first resource is deleted again")
	equal(problems[0]["error"], ERR_FILE_CANT_OPEN, "with the engine's own error, not a placeholder")


func test_regression_a_failed_spool_open_keeps_the_real_error_not_failed() -> void:
	# The spools of the file were discarded before `_spool_error` looked for the one that failed, so the start was
	# refused with the generic FAILED (1) instead of the error of the open.
	var folder = scratch("stab-spool-error")
	Directory.new().make_dir(folder.plus_file("s.stab_nodes.shipcheck-spool"))
	var cap = Stability.new()
	var problems = cap.start(_config(folder))
	equal(problems[0]["code"], "exporter.spool_failed", "refused")
	equal(problems[0]["step"], "open", "at the open")
	check(problems[0]["error"] != FAILED and problems[0]["error"] != OK, "with the engine's own error, not FAILED: " + str(problems[0]["error"]))
	equal(problems[0]["error"], ERR_FILE_CANT_OPEN, "can't open the file")


func test_a_failing_spool_stops_the_capture_and_says_why() -> void:
	var cap = _started("stab-fail-put")
	cap._spools[0].failed = true
	check(not cap.sample(0, 1, 1), "the row is lost")
	equal(cap.session.state, "failed", "failed")
	equal(cap.session.notes(), [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "write"}], "said")
	equal(Array(names(cap.session.folder)), [], "the spool files are deleted")
	check(not cap.sample(0, 2, 1), "later samples are ignored")
	equal(cap.session.ignored, 1, "and counted")
	cap = _started("stab-fail-read")
	cap.sample(0, 1, 1)
	cap._spools[0].failed = true
	var summary = cap.stop()
	equal(summary["state"], "failed", "the spool cannot be read back")
	equal(summary["notes"], [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "read"}], "said")
	equal(summary["files"], [], "no file")


func test_a_header_the_writer_refuses_writes_no_file() -> void:
	var cap = _started("stab-fail-header")
	cap.sample(0, 1, 1)
	cap._labels = {"name": ""}
	var summary = cap.stop()
	equal(summary["state"], "failed", "the writer refused the header")
	equal(summary["notes"][0]["code"], "exporter.model_invalid", "with the validator's code")
	equal(summary["files"], [], "no file")


func test_a_write_that_fails_at_a_rollover_stops_the_capture() -> void:
	var cap = _started("stab-fail-roll", {"max_samples": 1})
	for n in range(1, 1000):
		Directory.new().make_dir(cap.session.folder.plus_file("s-%03d.session-stability.json" % n))
	check(cap.sample(0, 1, 1), "the first sample")
	check(not cap.sample(0, 2, 1), "the roll fails, the sample is lost")
	equal(cap.session.state, "failed", "failed")
	equal(cap.session.ignored, 1, "counted")
	equal(cap.stop()["files"], [], "no file")


func test_the_counters_godot_can_measure_are_named_and_handles_and_threads_are_not_offered() -> void:
	var kinds = {}
	for name in Counters.SOURCES:
		kinds[Counters.SOURCES[name]["kind"]] = true
	equal(kinds.keys(), ["memory", "gpu_memory", "objects"], "only memory, gpu memory and objects")
	var counter = funcref(self, "check")
	var parsed = Counters.parse([{"id": "ram", "source": "memory_static"}, {"id": "orphans", "source": "orphan_node_count", "maxGrowthPerMinute": 3},
		{"id": "pool", "kind": "other", "unit": "count"}, {"id": "files", "kind": "handles", "unit": "count", "callable": counter}])
	equal(parsed["ok"], true, "a declaration is read: %s" % [parsed["problems"]])
	equal(parsed["resources"], [{"id": "ram", "kind": "memory", "unit": "bytes"}, {"id": "orphans", "kind": "objects", "unit": "count", "maxGrowthPerMinute": 3},
		{"id": "pool", "kind": "other", "unit": "count"}, {"id": "files", "kind": "handles", "unit": "count"}], "kind and unit come from the source, or from the developer")
	equal(parsed["sources"], ["memory_static", "orphan_node_count", "", ""], "the sources")
	equal(parsed["callables"][3], counter, "a callable of the developer is kept")
	var bad = {
		"none": [], "not a list": "x", "not an object": [5], "unknown key": [{"id": "a", "source": "memory_static", "color": 1}],
		"no id": [{"source": "memory_static"}], "unknown source": [{"id": "a", "source": "thread_count"}],
		"source and kind": [{"id": "a", "source": "memory_static", "kind": "memory"}], "source and unit": [{"id": "a", "source": "memory_static", "unit": "bytes"}],
		"no kind": [{"id": "a", "unit": "bytes"}], "no unit": [{"id": "a", "kind": "memory"}], "callable type": [{"id": "a", "kind": "other", "unit": "count", "callable": "f"}],
	}
	for name in bad:
		var found = Counters.parse(bad[name])
		equal(found["ok"], false, name + " is refused")
		equal(found["problems"][0]["code"], "exporter.counter_invalid", name + ": the code")
	equal(Counters.parse([{"id": "a", "source": "thread_count"}])["problems"][0]["reason"], "source_unknown", "a thread counter is not a source")
	check(Counters.interval_ok(100) and Counters.interval_ok(60000) and not Counters.interval_ok(99) and not Counters.interval_ok(60001) and not Counters.interval_ok("5"), "the interval range")
	check(Counters.RENDERER.has("video_memory") and not Counters.RENDERER.has("memory_static"), "only the renderer's counter needs a renderer")


func test_the_error_of_a_failed_spool_is_the_one_reported() -> void:
	var cap = _started("stab-error-code")
	cap._spools[1].failed = true
	cap._spools[1].error = ERR_FILE_NO_PERMISSION
	equal(cap._spool_error(), ERR_FILE_NO_PERMISSION, "the spool that failed names its error")
	cap.stop()


func test_a_spool_that_cannot_be_opened_at_a_rollover_stops_the_capture() -> void:
	var cap = _started("stab-roll-open", {"max_samples": 1})
	check(cap.sample(0, 1, 1), "the first sample")
	cap.session.stem = "next"  # the file of the first segment is written under this name, and so is the next spool
	Directory.new().make_dir(cap.session.spool_path("stab_mem"))
	check(not cap.sample(0, 2, 1), "the roll cannot open the next spool, the sample is lost")
	equal(cap.session.state, "failed", "failed")
	equal(cap.session.notes()[0], {"code": "exporter.spool_failed", "count": 1, "error": ERR_FILE_CANT_OPEN, "step": "open"}, "said with the step")
	equal(cap.session.files.size(), 1, "the finished file is kept")


func test_a_spool_that_gives_back_fewer_rows_than_were_counted_fails_the_read() -> void:
	var cap = _started("stab-short")
	cap.sample(0, 1, 1)
	cap._counts[0] += 5  # five rows more than the spool holds
	var summary = cap.stop()
	equal(summary["state"], "failed", "failed")
	equal(summary["notes"], [{"code": "exporter.spool_failed", "count": 1, "error": 0, "step": "read"}], "the short read is said")
	equal(summary["files"], [], "no file")


func test_regression_a_failed_commit_keeps_both_problems_of_the_sink_with_their_parameters() -> void:
	# E31 review: the capture forwarded only the first problem of the sink and its note kept only `step`, so the
	# leftover temporary file and the removal error never reached the summary
	var cap = _started("stab-cleanup")
	cap.sample(0, 1, 1)
	cap.session.writer = FailingWriter.new()
	var summary = cap.stop()
	equal(summary["state"], "failed", "failed")
	equal(summary["files"], [], "no file")
	equal(summary["notes"], FailingWriter.NOTES, "both problems, the write failure first, with their parameters")
	for note in summary["notes"]:
		check(Messages.text(note).find("{") == -1, note["code"] + " renders no placeholder")
