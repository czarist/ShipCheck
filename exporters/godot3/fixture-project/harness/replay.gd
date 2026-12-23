extends SceneTree
## The scripted play sessions of the Godot 3 fixture game (E17), written through the plugin's real capture core
## with a synthetic clock, so the bytes never depend on a machine, a frame rate or the wall clock:
##     godot --path <project> --script res://harness/replay.gd -- --out=<folder> --conformance=<folder>
## The sessions are the broken samples of the section 8.2 documents (the rows come from the conformance models,
## `exporters/conformance/<format>/*.model.json`), fed one row at a time to PerfCapture, StabilityCapture,
## InputCapture and AudioCapture exactly as the `ShipCheck` autoload feeds them from a running game. What this
## proves is the capture core and the writers; the autoload node itself is proved by the E16 tests.
## Files go to <out>/performance_budget, session_stability, input_sequence and audio_cues. Exit code: 0 every
## file written, 1 a capture refused or a file missing, 2 a wrong argument.

const AudioCapture = preload("res://addons/shipcheck/core/capture/audio_capture.gd")
const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const InputCapture = preload("res://addons/shipcheck/core/capture/input_capture.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const StabilityCapture = preload("res://addons/shipcheck/core/capture/stability_capture.gd")

var finished := false


func _idle(_delta) -> bool:
	if not finished:
		finished = true
		quit(_main(Guard.user_args(Array(OS.get_cmdline_args()))))
	return true


func _main(args: Array) -> int:
	var out := ""
	var vectors := ""
	for arg in args:
		if arg.begins_with("--out="):
			out = arg.trim_prefix("--out=")
		elif arg.begins_with("--conformance="):
			vectors = arg.trim_prefix("--conformance=")
		else:
			printerr("replay: wrong argument " + arg.left(64))
			return 2
	if out == "" or vectors == "":
		printerr("replay: --out=<folder> and --conformance=<folder> are required")
		return 2
	var failures := []
	failures.append_array(_performance(vectors, _folder(out, "performance_budget")))
	failures.append_array(_stability(vectors, _folder(out, "session_stability")))
	for profile in ["a", "b"]:
		failures.append_array(_input(vectors, _folder(out, "input_sequence"), profile))
	failures.append_array(_audio(vectors, _folder(out, "audio_cues")))
	for failure in failures:
		printerr("replay: " + str(failure))
	return 1 if not failures.empty() else 0


func _folder(out: String, name: String) -> String:
	var path := out.plus_file(name)
	Directory.new().make_dir_recursive(path)
	return path


func _model(vectors: String, relative: String) -> Dictionary:
	var file := File.new()
	if file.open(vectors.plus_file(relative), File.READ) != OK:
		return {}
	var text := file.get_as_text()
	file.close()
	var read := Model.from_json(text)
	return read["value"] if read["ok"] else {}


func _base(folder: String, stem: String) -> Dictionary:
	# `signature` is left out on purpose: the capture then signs the files with the exporter's own signature.
	return {"requested": true, "debug_build": true, "folder": folder, "stem": stem}


## Performance capture: the frames and scene markers of the broken session (a freeze in the forest, a slow
## boss arena, a gap in the clock, a leak), the scene table from the game's own scene paths.
func _performance(vectors: String, folder: String) -> Array:
	var model := _model(vectors, "performance-budget/broken.model.json")
	if model.empty():
		return ["performance model not readable"]
	var table := {}
	for id in model["scenes"]:
		table["res://scenes/%s.tscn" % id] = id
	var config := _base(folder, "session")
	config["metrics"] = model["metrics"]
	config["scenes"] = table
	config["budget"] = model["budget"]
	config["name"] = model["capture"]["name"]
	var cap := PerfCapture.new()
	var problems := cap.start(config)
	if not problems.empty():
		return ["performance capture refused: " + str(problems)]
	var markers: Array = model["markers"]
	var next := 0
	for row in model["frames"]:
		while next < markers.size() and markers[next][0] <= row[0]:
			cap.scene(markers[next][0], "res://scenes/%s.tscn" % model["scenes"][markers[next][1]])
			next += 1
		cap.frame(row[0], row[1], row[2], row[3])
	return _done("performance", cap.stop())


## Session stability: five resources sampled every ten seconds for an hour (a leak, a step, handles that grow
## and stop, a series too short to judge).
func _stability(vectors: String, folder: String) -> Array:
	var model := _model(vectors, "session-stability/broken.model.json")
	if model.empty():
		return ["stability model not readable"]
	var declared := []
	for resource in model["resources"]:
		declared.append({"id": resource["id"], "kind": resource["kind"], "unit": resource["unit"]})
	var config := _base(folder, "session")
	config["resources"] = declared
	config["name"] = model["session"]["name"]
	var cap := StabilityCapture.new()
	var problems := cap.start(config)
	if not problems.empty():
		return ["stability capture refused: " + str(problems)]
	for r in model["resources"].size():
		for sample in model["resources"][r]["samples"]:
			cap.sample(r, sample[0], sample[1])
	return _done("stability", cap.stop())


## Input sequence: one recording per calibration profile (`a`: an aggressive dead zone, `b`: no dead zone and
## a laggy button), raw rows and the value the game applied, merged by time.
func _input(vectors: String, folder: String, profile: String) -> Array:
	var model := _model(vectors, "input-sequence/%s.model.json" % profile)
	if model.empty():
		return ["input model %s not readable" % profile]
	var config := _base(folder, "session-" + profile)
	config["devices"] = model["devices"]
	config["applied"] = [[0, 0], [0, 1], [0, 2], [0, 3]]
	config["name"] = model["recording"]["name"]
	config["profile"] = model["recording"]["profile"]
	var cap := InputCapture.new()
	var problems := cap.start(config)
	if not problems.empty():
		return ["input capture %s refused: %s" % [profile, str(problems)]]
	cap.begin(1000000)
	var events: Array = model["events"]
	var applied: Array = model["applied"]
	var e := 0
	var a := 0
	while e < events.size() or a < applied.size():
		if a >= applied.size() or (e < events.size() and events[e][0] <= applied[a][0]):
			cap.event(events[e][0], events[e][1], events[e][2], events[e][3])
			e += 1
		else:
			cap.applied(applied[a][0], applied[a][1], applied[a][2], applied[a][3])
			a += 1
	return _done("input " + profile, cap.stop())


## Audio cues: the dungeon run with a lost direction, a missed alternative, a timer with no visual, a cue with
## no alternative and a boss that never roars. Sounds and visual events are merged by time, the sound first.
func _audio(vectors: String, folder: String) -> Array:
	var model := _model(vectors, "audio-cues/broken.model.json")
	if model.empty():
		return ["audio model not readable"]
	var config := _base(folder, "session")
	config["cues"] = model["cues"]
	config["visuals"] = model["visuals"]
	config["name"] = model["log"]["name"]
	var cap := AudioCapture.new()
	var problems := cap.start(config)
	if not problems.empty():
		return ["audio capture refused: " + str(problems)]
	var sounds: Array = model["audioEvents"]
	var shown: Array = model["visualEvents"]
	var s := 0
	var v := 0
	while s < sounds.size() or v < shown.size():
		if v >= shown.size() or (s < sounds.size() and sounds[s][0] <= shown[v][0]):
			cap.cue(sounds[s][0], model["cues"][sounds[s][1]]["id"], sounds[s][2])
			s += 1
		else:
			cap.visual(shown[v][0], model["visuals"][shown[v][1]], shown[v][2])
			v += 1
	return _done("audio", cap.stop())


## What a capture reports at its end: no file or a counted note is a failure of the fixture.
func _done(label: String, summary: Dictionary) -> Array:
	var failures := []
	if summary["state"] == "failed" or summary["files"].empty():
		failures.append("%s capture wrote no file: %s" % [label, str(summary)])
	if not summary["notes"].empty():
		failures.append("%s capture counted notes (a row was dropped): %s" % [label, str(summary)])
	return failures
