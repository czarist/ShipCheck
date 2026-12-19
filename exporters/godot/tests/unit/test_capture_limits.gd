extends "res://tests/case.gd"
## The limit and memory tests of the runtime capture (docs/exporters.md 6.1, "Property and limit"): a
## synthetic session of far more rows than every cap, a synthetic clock, no wall-clock value in any file.

const AudioCapture = preload("res://addons/shipcheck/core/capture/audio_capture.gd")
const AudioFormat = preload("res://addons/shipcheck/core/formats/audio_cues.gd")
const Format = preload("res://addons/shipcheck/core/formats/performance_budget.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Vectors = preload("res://tests/support/vectors.gd")
const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const Rollover = preload("res://addons/shipcheck/core/capture/rollover.gd")

const FRAMES := 1200000
const MIB := 1048576


func _config(folder: String) -> Dictionary:
	return {"requested": true, "debug_build": true, "folder": folder, "stem": "big", "metrics": ["drawCalls", "memoryBytes"], "name": "synthetic"}


func test_a_session_far_over_every_cap_stays_bounded_and_inside_the_limits() -> void:
	# In a fresh process, so the peak is the session's own and the check never depends on earlier tests.
	var folder := scratch("limits-big")
	var run := child("res://tests/support/big_session.gd", [folder, str(FRAMES)], "child-big")
	var found := RegEx.create_from_string("RESULT (\\{.*\\})").search(run["output"])
	check(run["code"] == 0 and found != null, "the child ran: " + run["output"].right(500))
	if found == null:
		return
	var result: Dictionary = Model.integers(JSON.parse_string(found.get_string(1)))
	var files: Array = result["files"]
	# Six files are judged by the backend: the capture stops there and says so, nothing else is lost.
	equal(result["problems"], 0, "started")
	equal(result["state"], "exhausted", "the capture stopped at its last file")
	equal(files.size(), 6, "six files")
	equal(result["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "6"}], "said once, nothing dropped silently")
	equal(int(result["written"]) + int(result["ignored"]), FRAMES, "every frame is written or counted")
	var lines := 0
	for path in files:
		var size := FileAccess.get_file_as_bytes(path).size()
		check(size <= Rollover.BYTES, "%s is %d bytes, over 6 MiB" % [path.get_file(), size])
		check(size > 5 * MIB, "%s is %d bytes, finished too early" % [path.get_file(), size])
		var rows := read_text(path).count("\n") - 10  # the lines of the header and the closing, not frame rows
		check(rows > 0 and rows <= Format.MAX_FRAMES, "%s has %d frames" % [path.get_file(), rows])
		lines += rows
	equal(lines, int(result["written"]), "the rows of the files add up to the frames written")
	for path in [files[0], files[5]]:
		equal(Format.validate(Model.from_json(read_text(path))["value"]), [], path.get_file() + " is valid")
	# Memory: the buffer plus one file under construction (at most 6 MiB of bytes and a chunk of text), not the
	# session: 1.2 million rows held would be about 38 MB of cells alone. The bound is that, with margin.
	check(int(result["growth"]) < 16 * MIB, "the process peak grew by %d bytes" % int(result["growth"]))
	equal(int(result["buffer"]), PerfCapture.BUFFER_ROWS * int(result["cols"]), "the spool buffer never grew past its rows")
	print("limits: %d frames in 6 files, peak +%d KiB" % [result["written"], int(result["growth"]) / 1024])


func test_the_spool_buffer_is_fixed_whatever_the_number_of_rows() -> void:
	var cap := PerfCapture.new()
	check(cap.start(_config(scratch("limits-buffer"))).is_empty(), "started")
	var size: int = cap._spool._buffer.size()
	equal(size, PerfCapture.BUFFER_ROWS * 4, "rows times columns")
	for i in 20000:
		cap.frame(i + 1, 1000, 1, 1)
	equal(cap._spool._buffer.size(), size, "the same after 20000 rows")
	cap.stop()


func test_the_cost_of_one_frame_is_measured_and_bounded() -> void:
	var cap := PerfCapture.new()
	check(cap.start(_config(scratch("limits-cost"))).is_empty(), "started")
	var count := 200000
	var t := 0
	var started := Time.get_ticks_usec()
	for i in count:
		t += 16667
		cap.frame(t, 16667, 1500, 700000000 + i)
	var elapsed := Time.get_ticks_usec() - started
	var per_frame := float(elapsed) / count
	cap.stop()
	print("cost: %.2f microseconds a frame over %d frames (includes the spool writes and one rollover when it occurs)" % [per_frame, count])
	check(per_frame < 100.0, "a frame costs %.2f microseconds" % per_frame)


const StabilityFormat = preload("res://addons/shipcheck/core/formats/session_stability.gd")
const InputFormat = preload("res://addons/shipcheck/core/formats/input_sequence.gd")
const StabilityCapture = preload("res://addons/shipcheck/core/capture/stability_capture.gd")
const InputCapture = preload("res://addons/shipcheck/core/capture/input_capture.gd")


func _result(run: Dictionary) -> Dictionary:
	var found := RegEx.create_from_string("RESULT (\\{.*\\})").search(run["output"])
	check(run["code"] == 0 and found != null, "the child ran: " + run["output"].right(500))
	if found == null:
		return {}
	return Model.integers(JSON.parse_string(found.get_string(1)))


func test_a_stability_session_far_over_every_cap_stays_bounded_and_inside_the_limits() -> void:
	# 8 resources of 100000 readings: 800000 samples against three files of 180000.
	var folder := scratch("limits-stab")
	var result := _result(child("res://tests/support/big_stability.gd", [folder, "100000"], "child-big-stab"))
	if result.is_empty():
		return
	var files: Array = result["files"]
	equal(result["problems"], 0, "started")
	equal(result["state"], "exhausted", "the capture stopped at its last file")
	equal(files.size(), 3, "three files: the backend judges three per run")
	equal(result["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "3"}], "said once, nothing dropped silently")
	equal(int(result["written"]), 3 * Rollover.FILE_SAMPLES, "three files of 90% of 200000 samples")
	equal(int(result["written"]) + int(result["ignored"]), 800000, "every sample is written or counted")
	var samples := 0
	for path in files:
		var size := FileAccess.get_file_as_bytes(path).size()
		check(size <= Rollover.BYTES, "%s is %d bytes, over 6 MiB" % [path.get_file(), size])
		var model: Dictionary = Model.from_json(read_text(path))["value"]
		equal(StabilityFormat.validate(model), [], path.get_file() + " is valid")
		var count := 0
		for resource in model["resources"]:
			check(resource["samples"].size() <= StabilityFormat.MAX_SAMPLES, "one resource is under 50000 samples")
			count += resource["samples"].size()
		equal(count, Rollover.FILE_SAMPLES, path.get_file() + " has the samples of its cap")
		samples += count
	equal(samples, int(result["written"]), "the samples of the files add up")
	check(int(result["growth"]) < 16 * MIB, "the process peak grew by %d bytes" % int(result["growth"]))
	equal(int(result["buffer"]), 8, "one spool for each of the 8 resources, never more")
	print("limits: %d samples in 3 files, peak +%d KiB" % [result["written"], int(result["growth"]) / 1024])


func test_an_input_recording_far_over_every_cap_stays_bounded_and_inside_the_limits() -> void:
	var folder := scratch("limits-input")
	var result := _result(child("res://tests/support/big_input.gd", [folder, "1800000"], "child-big-input"))
	if result.is_empty():
		return
	var files: Array = result["files"]
	equal(result["problems"], 0, "started")
	equal(result["state"], "exhausted", "the capture stopped at its last file")
	equal(files.size(), 6, "six files: the backend judges six per run")
	equal(result["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "6"}], "said once, nothing dropped silently")
	equal(int(result["written"]) + int(result["ignored"]) > 2000000, true, "the session had far more rows than six files hold: %d + %d" % [result["written"], result["ignored"]])
	var rows := 0
	for path in files:
		var size := FileAccess.get_file_as_bytes(path).size()
		check(size <= Rollover.BYTES, "%s is %d bytes, over 6 MiB" % [path.get_file(), size])
		check(size > 5 * MIB, "%s is %d bytes, finished too early" % [path.get_file(), size])
	for path in [files[0], files[5]]:
		var model: Dictionary = Model.from_json(Vectors.millionths_text(read_text(path)))["value"]
		equal(InputFormat.validate(model), [], path.get_file() + " is valid")
		check(model["events"].size() + model["applied"].size() <= Rollover.INPUT_ROWS, "under 450000 rows")
		rows += model["events"].size() + model["applied"].size()
	check(rows > 0, "rows")
	check(int(result["growth"]) < 16 * MIB, "the process peak grew by %d bytes" % int(result["growth"]))
	equal(int(result["buffer"]), InputCapture.BUFFER_ROWS * 4, "the spool buffer never grew past its rows")
	print("limits: %d input rows in 6 files, peak +%d KiB" % [result["written"], int(result["growth"]) / 1024])


func test_the_cost_of_one_sample_and_one_row_is_measured_and_bounded() -> void:
	var cap := StabilityCapture.new()
	check(cap.start({"requested": true, "debug_build": true, "folder": scratch("limits-cost-stab"), "stem": "c", "resources": [{"id": "ram", "kind": "memory", "unit": "bytes"}]}).is_empty(), "started")
	var count := 100000
	var started := Time.get_ticks_usec()
	for i in count:
		cap.sample(0, i + 1, 700000000 + i)
	var per_sample := float(Time.get_ticks_usec() - started) / count
	cap.stop()
	var recording := InputCapture.new()
	var devices := [{"id": "pad", "kind": "gamepad", "controls": [{"name": "stick_x", "type": "axis"}]}]
	check(recording.start({"requested": true, "debug_build": true, "folder": scratch("limits-cost-input"), "stem": "c", "devices": devices}).is_empty(), "started")
	recording.begin(0)
	started = Time.get_ticks_usec()
	for i in count:
		recording.event(i + 1, 0, 0, (i * 7919) % 2000001 - 1000000)
	var per_row := float(Time.get_ticks_usec() - started) / count
	recording.stop()
	print("cost: %.2f microseconds a sample, %.2f a raw row (with the spool writes)" % [per_sample, per_row])
	check(per_sample < 100.0, "a sample costs %.2f microseconds" % per_sample)
	check(per_row < 100.0, "a row costs %.2f microseconds" % per_row)


func _audio_files(result: Dictionary) -> int:
	var files: Array = result["files"]
	var rows := 0
	for path in files:
		var size := FileAccess.get_file_as_bytes(path).size()
		check(size <= Rollover.BYTES, "%s is %d bytes, over 6 MiB" % [path.get_file(), size])
		var model: Dictionary = Model.from_json(read_text(path))["value"]
		var sounds: int = model["audioEvents"].size()
		var visuals: int = model["visualEvents"].size()
		check(sounds <= Rollover.AUDIO_EVENTS and visuals <= Rollover.VISUAL_EVENTS, "%s holds %d and %d events, over a cap" % [path.get_file(), sounds, visuals])
		check(sounds > 80000, "%s holds %d sounds, finished too early" % [path.get_file(), sounds])
		rows += sounds + visuals
	for path in [files[0], files[5]]:
		equal(AudioFormat.validate(Model.from_json(read_text(path))["value"]), [], path.get_file() + " is valid alone")
	return rows


func test_an_audio_log_far_over_every_cap_ends_its_files_at_quiet_moments_and_stays_bounded() -> void:
	# 650000 bursts, one every 2 s: 1.3 million calls against six files of about 90000 sounds.
	var result := _result(child("res://tests/support/big_audio.gd", [scratch("limits-audio"), "650000", "2000"], "child-big-audio"))
	if result.is_empty():
		return
	equal(result["problems"], 0, "started")
	equal(result["state"], "exhausted", "the capture stopped at its last file")
	equal(result["files"].size(), 6, "six files: the backend judges six per run")
	equal(result["notes"], [{"code": "exporter.segments_exhausted", "count": 1, "max": "6"}], "said once, nothing forced: every cut was at a quiet moment")
	equal(int(result["audio"]) + int(result["visual"]) + int(result["ignored"]), 1300000, "every call is written or counted")
	var rows := _audio_files(result)
	equal(rows, int(result["audio"]) + int(result["visual"]), "the rows of the files add up to the events written")
	check(int(result["growth"]) < 16 * MIB, "the process peak grew by %d bytes" % int(result["growth"]))
	equal(int(result["buffer"]), 2 * AudioCapture.BUFFER_ROWS * 3, "the two spool buffers never grew past their rows")
	print("limits: %d audio rows in 6 files cut at quiet moments, peak +%d KiB" % [rows, int(result["growth"]) / 1024])


func test_an_audio_log_with_no_quiet_moment_is_forced_at_the_cap_and_says_so() -> void:
	var result := _result(child("res://tests/support/big_audio.gd", [scratch("limits-audio-forced"), "700000", "100"], "child-big-audio-forced"))
	if result.is_empty():
		return
	equal(result["state"], "exhausted", "the capture stopped at its last file")
	equal(result["files"].size(), 6, "six files")
	var codes := {}
	for note in result["notes"]:
		codes[note["code"]] = note
	equal(codes["exporter.rollover_forced"], {"code": "exporter.rollover_forced", "count": 5, "reason": "audio_events"}, "five forced cuts, said with their count and reason")
	equal(codes.size(), 2, "and the end of the files")
	for path in result["files"]:
		var model: Dictionary = Model.from_json(read_text(path))["value"]
		equal(model["audioEvents"].size(), Rollover.AUDIO_EVENTS, path.get_file() + " ends at exactly the cap of sounds")
	check(int(result["growth"]) < 16 * MIB, "the process peak grew by %d bytes" % int(result["growth"]))


func test_the_cost_of_one_sound_and_one_visual_event_is_measured_and_bounded() -> void:
	var cap := AudioCapture.new()
	check(cap.start({"requested": true, "debug_build": true, "folder": scratch("limits-cost-audio"), "stem": "c", "cues": [{"id": "alarm", "role": "gameplay", "alternatives": ["flash"]}], "visuals": ["flash"]}).is_empty(), "started")
	var count := 100000
	var started := Time.get_ticks_usec()
	for i in count:
		cap.cue(i * 10 + 1, "alarm", 0)
		cap.visual(i * 10 + 2, "flash", 0)
	var per_call := float(Time.get_ticks_usec() - started) / (2 * count)
	cap.stop()
	print("cost: %.2f microseconds a sound or visual event (with the spool writes)" % per_call)
	check(per_call < 100.0, "a call costs %.2f microseconds" % per_call)
