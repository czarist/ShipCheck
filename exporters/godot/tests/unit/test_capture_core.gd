extends "res://tests/case.gd"
## The small parts of the runtime capture core (docs/exporters.md 4.3): the release-build guard, the
## command-line switch, the rollover arithmetic, the spool and the notes of a session.

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Session = preload("res://addons/shipcheck/core/capture/session.gd")
const Spool = preload("res://addons/shipcheck/core/capture/spool.gd")

const MAX_SAFE := 9007199254740991


func test_the_guard_needs_a_request_and_a_release_build_needs_the_opt_in() -> void:
	equal(Guard.decide(false, true, true), [{"code": "exporter.capture_not_requested"}], "never asked for")
	equal(Guard.decide(false, false, false), [{"code": "exporter.capture_not_requested"}], "never asked for, release")
	equal(Guard.decide(true, true, false), [], "a debug build, asked")
	equal(Guard.decide(true, false, false), [{"code": "exporter.capture_release_blocked"}], "a release build without the opt-in")
	equal(Guard.decide(true, false, true), [], "a release build with the explicit opt-in")


func test_the_switch_is_parsed_and_a_wrong_argument_is_a_problem() -> void:
	equal(Guard.parse_switch(PackedStringArray()), {"requested": false, "folder": "", "stem": "", "max_segments": 0, "kinds": [], "problems": []}, "no argument")
	var found := Guard.parse_switch(PackedStringArray(["--other", "--shipcheck-capture", "--shipcheck-out=runs/a", "--shipcheck-session=ci-1", "--shipcheck-max-segments=3", "--shipcheck-kinds=input,performance"]))
	equal(found, {"requested": true, "folder": "runs/a", "stem": "ci-1", "max_segments": 3, "kinds": ["input", "performance"], "problems": []}, "all five")
	equal(Guard.parse_switch(PackedStringArray(["--shipcheck-out=a"]))["requested"], false, "the options alone do not start a capture")
	var bad := Guard.parse_switch(PackedStringArray(["--shipcheck-capture", "--shipcheck-out=../x", "--shipcheck-out=", "--shipcheck-out=/abs", "--shipcheck-session=a b", "--shipcheck-max-segments=0", "--shipcheck-max-segments=1000", "--shipcheck-captur"]))
	equal(bad["problems"].size(), 7, "seven refused")
	for problem in bad["problems"]:
		equal(problem["code"], "exporter.switch_invalid", "the code")
	equal(bad["max_segments"], 0, "a bad count is not kept")


func test_the_digits_of_every_length() -> void:
	var power := 1
	for count in range(1, 17):
		equal(Rollover.digits(power), count, "10^%d" % (count - 1))
		equal(Rollover.digits(power * 10 - 1), count, "9...9 of %d" % count)
		power *= 10
	equal(Rollover.digits(0), 1, "zero")
	equal(Rollover.digits(MAX_SAFE), 16, "2^53 - 1")


func test_a_file_is_full_at_90_percent_of_a_cap() -> void:
	equal(Rollover.perf_full(0, 0, 0, Rollover.FRAMES), false, "empty")
	equal(Rollover.perf_full(Rollover.FRAMES - 1, 0, 0, Rollover.FRAMES), false, "one frame short")
	equal(Rollover.perf_full(Rollover.FRAMES, 0, 0, Rollover.FRAMES), true, "90% of 250000 frames")
	equal(Rollover.perf_full(10, 0, 0, 10), true, "a lower limit of the developer")
	equal(Rollover.perf_full(1, 0, Rollover.MARKERS, Rollover.FRAMES), true, "90% of 10000 markers")
	equal(Rollover.perf_full(1, Rollover.BYTES - Rollover.HEADER_RESERVE - 1, 0, Rollover.FRAMES), false, "under 6 MiB")
	equal(Rollover.perf_full(1, Rollover.BYTES - Rollover.HEADER_RESERVE, 0, Rollover.FRAMES), true, "6 MiB with the header")
	check(Rollover.BYTES + 2097152 == 8388608, "2 MiB of margin to the 8 MiB limit")
	equal(Rollover.SEGMENTS["performance_budget"], 6, "six captures are judged")
	equal(Rollover.SEGMENTS["session_stability"], 3, "three session series are judged")


func test_seconds_become_whole_microseconds_half_up() -> void:
	equal(PerfCapture.usec(0.016667), 16667, "a frame")
	equal(PerfCapture.usec(0.0000005), 1, "half rounds up")
	equal(PerfCapture.usec(0.0000004), 0, "below half")
	equal(PerfCapture.usec(-1.0), 0, "negative")
	equal(PerfCapture.usec(INF), 0, "infinity")
	equal(PerfCapture.usec(NAN), 0, "not a number")
	equal(PerfCapture.usec(1.0e10), 0, "far too long")
	equal(PerfCapture.usec(60.0), 60000000, "the longest frame")


func test_the_spool_holds_a_buffer_and_gives_the_rows_back() -> void:
	var folder := scratch("spool")
	var spool := Spool.new()
	check(spool.open(folder.path_join("a.perf.shipcheck-spool"), 4, 8), "opened")
	for i in 100:
		check(spool.put(i, i * 2, i * 3, i * 4), "row %d" % i)
	equal(spool.rows, 100, "the rows")
	check(spool.rewind(), "rewound")
	var back := PackedInt64Array()
	while true:
		var part := spool.chunk(7)
		if part.is_empty():
			break
		back.append_array(part)
	equal(back.size(), 400, "all the cells")
	equal(back.slice(396, 400), PackedInt64Array([99, 198, 297, 396]), "the last row")
	equal(back.slice(0, 4), PackedInt64Array([0, 0, 0, 0]), "the first row")
	spool.discard()
	spool.discard()
	check(not FileAccess.file_exists(folder.path_join("a.perf.shipcheck-spool")), "the file is deleted")


func test_a_spool_of_two_columns_ignores_the_others() -> void:
	var spool := Spool.new()
	check(spool.open(scratch("spool2").path_join("b.perf.shipcheck-spool"), 2, 4), "opened")
	for i in 5:
		spool.put(i, i + 100, 7, 8)
	check(spool.rewind(), "rewound")
	equal(spool.chunk(10), PackedInt64Array([0, 100, 1, 101, 2, 102, 3, 103, 4, 104]), "two cells a row")
	spool.discard()


func test_a_spool_that_cannot_be_opened_or_written_fails_and_keeps_nothing() -> void:
	var spool := Spool.new()
	check(not spool.open("/tmp/shipcheck-tests/none/missing/a.shipcheck-spool", 2, 4), "no such folder")
	check(spool.failed, "failed")
	check(spool.error != OK, "with an error code")
	check(not spool.put(1, 2, 3, 4), "a row is lost")
	check(not spool.rewind(), "nothing to read")
	spool.discard()


func test_the_notes_count_by_code_and_value_and_the_first_parameter_stays() -> void:
	var session := Session.new()
	session.note("exporter.frame_dropped", "reason", "time_order")
	session.note("exporter.frame_dropped", "reason", "time_order")
	session.note("exporter.frame_dropped", "reason", "frame_time")
	session.note("exporter.segment_empty")
	equal(session.notes(), [
		{"code": "exporter.frame_dropped", "count": 2, "reason": "time_order"},
		{"code": "exporter.frame_dropped", "count": 1, "reason": "frame_time"},
		{"code": "exporter.segment_empty", "count": 1},
	], "counted")
	equal(session.summary()["state"], "idle", "not started")


func test_the_kinds_switch_names_known_captures_once_each() -> void:
	equal(Guard.parse_switch(PackedStringArray(["--shipcheck-kinds=stability"]))["kinds"], ["stability"], "one")
	equal(Guard.parse_switch(PackedStringArray(["--shipcheck-kinds=performance,stability,input"]))["kinds"], ["performance", "stability", "input"], "all three")
	for wrong in ["--shipcheck-kinds=", "--shipcheck-kinds=video", "--shipcheck-kinds=input,input", "--shipcheck-kinds=input,", "--shipcheck-kinds=Input"]:
		var found := Guard.parse_switch(PackedStringArray([wrong]))
		equal(found["problems"].size(), 1, wrong + " is refused")
		equal(found["kinds"], [], wrong + ": no kind is kept")
