extends "res://tests/case.gd"
## The small parts of the runtime capture core (docs/exporters.md 4.3): the release-build guard, the
## command-line switch, the rollover arithmetic, the spool and the notes of a session.

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")
const Session = preload("res://addons/shipcheck/core/capture/session.gd")
const Spool = preload("res://addons/shipcheck/core/capture/spool.gd")

const MAX_SAFE = 9007199254740991


func test_the_guard_needs_a_request_and_a_release_build_needs_the_opt_in() -> void:
	equal(Guard.decide(false, true, true), [{"code": "exporter.capture_not_requested"}], "never asked for")
	equal(Guard.decide(false, false, false), [{"code": "exporter.capture_not_requested"}], "never asked for, release")
	equal(Guard.decide(true, true, false), [], "a debug build, asked")
	equal(Guard.decide(true, false, false), [{"code": "exporter.capture_release_blocked"}], "a release build without the opt-in")
	equal(Guard.decide(true, false, true), [], "a release build with the explicit opt-in")


func test_the_switch_is_parsed_and_a_wrong_argument_is_a_problem() -> void:
	equal(Guard.parse_switch(PoolStringArray()), {"requested": false, "folder": "", "stem": "", "max_segments": 0, "kinds": [], "problems": []}, "no argument")
	var found = Guard.parse_switch(PoolStringArray(["--other", "--shipcheck-capture", "--shipcheck-out=runs/a", "--shipcheck-session=ci-1", "--shipcheck-max-segments=3", "--shipcheck-kinds=input,performance"]))
	equal(found, {"requested": true, "folder": "runs/a", "stem": "ci-1", "max_segments": 3, "kinds": ["input", "performance"], "problems": []}, "all five")
	equal(Guard.parse_switch(PoolStringArray(["--shipcheck-out=a"]))["requested"], false, "the options alone do not start a capture")
	var bad = Guard.parse_switch(PoolStringArray(["--shipcheck-capture", "--shipcheck-out=../x", "--shipcheck-out=", "--shipcheck-out=/abs", "--shipcheck-session=a b", "--shipcheck-max-segments=0", "--shipcheck-max-segments=1000", "--shipcheck-captur"]))
	equal(bad["problems"].size(), 7, "seven refused")
	for problem in bad["problems"]:
		equal(problem["code"], "exporter.switch_invalid", "the code")
	equal(bad["max_segments"], 0, "a bad count is not kept")


func test_the_digits_of_every_length() -> void:
	var power = 1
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
	var folder = scratch("spool")
	var spool = Spool.new()
	check(spool.open(folder.plus_file("a.perf.shipcheck-spool"), 4, 8), "opened")
	for i in 100:
		check(spool.put(i, i * 2, i * 3, i * 4), "row %d" % i)
	equal(spool.rows, 100, "the rows")
	check(spool.rewind(), "rewound")
	var back = []
	while true:
		var part = spool.chunk(7)
		if part.empty():
			break
		back.append_array(part)
	equal(back.size(), 400, "all the cells")
	equal(back.slice(396, 399), [99, 198, 297, 396], "the last row")
	equal(back.slice(0, 3), [0, 0, 0, 0], "the first row")
	spool.discard()
	spool.discard()
	check(not file_exists(folder.plus_file("a.perf.shipcheck-spool")), "the file is deleted")


func test_a_spool_of_two_columns_ignores_the_others() -> void:
	var spool = Spool.new()
	check(spool.open(scratch("spool2").plus_file("b.perf.shipcheck-spool"), 2, 4), "opened")
	for i in 5:
		spool.put(i, i + 100, 7, 8)
	check(spool.rewind(), "rewound")
	equal(spool.chunk(10), [0, 100, 1, 101, 2, 102, 3, 103, 4, 104], "two cells a row")
	spool.discard()


func test_a_spool_that_cannot_be_opened_or_written_fails_and_keeps_nothing() -> void:
	var spool = Spool.new()
	check(not spool.open("/tmp/shipcheck-tests/none/missing/a.shipcheck-spool", 2, 4), "no such folder")
	check(spool.failed, "failed")
	check(spool.error != OK, "with an error code")
	check(not spool.put(1, 2, 3, 4), "a row is lost")
	check(not spool.rewind(), "nothing to read")
	spool.discard()


func test_the_notes_count_by_code_and_value_and_the_first_parameter_stays() -> void:
	var session = Session.new()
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
	equal(Guard.parse_switch(PoolStringArray(["--shipcheck-kinds=stability"]))["kinds"], ["stability"], "one")
	equal(Guard.parse_switch(PoolStringArray(["--shipcheck-kinds=performance,stability,input"]))["kinds"], ["performance", "stability", "input"], "all three")
	for wrong in ["--shipcheck-kinds=", "--shipcheck-kinds=video", "--shipcheck-kinds=input,input", "--shipcheck-kinds=input,", "--shipcheck-kinds=Input"]:
		var found = Guard.parse_switch(PoolStringArray([wrong]))
		equal(found["problems"].size(), 1, wrong + " is refused")
		equal(found["kinds"], [], wrong + ": no kind is kept")


## E16 (docs/exporters.md 12.5): the 64-bit spool costs 8 bytes a cell while a row is buffered and nothing once it is
## written, whatever the number of rows. Godot 3's PoolIntArray is 32 bits wide, so the cells are a StreamPeerBuffer.
func test_the_spool_holds_eight_bytes_a_cell_in_its_buffer_and_nothing_for_the_rows_written() -> void:
	var spool = Spool.new()
	var rows_in_buffer = 1024
	check(spool.open(scratch("spool-memory").plus_file("m.perf.shipcheck-spool"), 4, rows_in_buffer), "opened")
	var base = OS.get_static_memory_usage()
	for i in 400000:
		spool.put(1000000000000 + i, i, i, i)
	var grown = OS.get_static_memory_usage() - base
	var buffer_bytes = rows_in_buffer * 4 * Spool.CELL
	equal(spool.peak_cells, rows_in_buffer * 4, "the buffer held its rows and never more")
	check(grown > 0, "the memory growth was measured (the buffer filled, so it cannot be 0)")
	check(grown < 4 * buffer_bytes, "400000 rows (12.8 MB of cells) grew the memory by %d bytes, the buffer is %d" % [grown, buffer_bytes])
	print("spool: %d bytes of buffer for %d rows of 4 cells (%d a cell), memory grew by %d bytes after 400000 rows" % [buffer_bytes, rows_in_buffer, Spool.CELL, grown])
	check(spool.rewind(), "rewound")
	var cells = spool.chunk(3)
	equal(cells, [1000000000000, 0, 0, 0, 1000000000001, 1, 1, 1, 1000000000002, 2, 2, 2], "a value of 10^12 (past 32 bits) reads back whole")
	spool.discard()


func test_the_user_arguments_are_those_after_the_first_double_dash() -> void:
	equal(Guard.user_args(["godot", "--path", "p", "--", "--shipcheck-capture", "x"]), ["--shipcheck-capture", "x"], "after the first --")
	equal(Guard.user_args(["godot", "--", "a", "--", "b"]), ["a", "--", "b"], "a second -- belongs to the user")
	equal(Guard.user_args(["godot", "--path", "p"]), [], "no --")
	equal(Guard.user_args(["godot", "--"]), [], "nothing after --")
	equal(Guard.user_args([]), [], "no arguments")
