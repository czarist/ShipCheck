extends Reference
## The generated sessions of docs/session-stability.md 8.2 (`complete`, `broken`) and docs/input-sequence.md
## 8.2 (`complete`, `a`, `b`), written as integer arithmetic exactly as the documents' generators, and played
## into a capture with a synthetic clock. Nothing here reads a clock, so the same call gives the same file.

const AudioCapture = preload("res://addons/shipcheck/core/capture/audio_capture.gd")
const InputCapture = preload("res://addons/shipcheck/core/capture/input_capture.gd")
const StabilityCapture = preload("res://addons/shipcheck/core/capture/stability_capture.gd")
const Vectors = preload("res://tests/support/vectors.gd")

const MIB = 1048576
const T0 = 7200000
const SAMPLES = 361
const NAME = "Soak test, 60 minutes"

## The profiles of the input sequence table: dzx, dzy, xpos, xneg, ypos, yneg, lat, blat, unanswered, label.
const PROFILES = {
	"complete": [100, 100, 1000, 1000, 1000, 1000, 32000, 32000, [], "calibrated"],
	"a": [200, 100, 1000, 800, 700, 700, 32000, 32000, [], "aggressive dead zone"],
	"b": [0, 0, 1000, 1000, 1000, 1000, 32000, 130000, [2, 5], "zero dead zone, laggy button"],
}


## The resources of a stability profile, in the order of the document: [id, kind, unit].
static func resources(broken: bool) -> Array:
	if broken:
		return [["process_memory", "memory", "bytes"], ["gpu_memory", "gpu_memory", "bytes"], ["open_handles", "handles", "count"],
			["worker_threads", "threads", "count"], ["scene_objects", "objects", "count"]]
	return [["process_memory", "memory", "bytes"], ["open_handles", "handles", "count"], ["worker_threads", "threads", "count"]]


## The value of resource `r` at sample `i`, or -1 when the profile has no sample there.
static func value(broken: bool, r: int, i: int) -> int:
	var wobble = ((5 * i) % 7 - 3) * MIB
	if not broken:
		if r == 0:
			return (600 + 8 * int(min(i, 30))) * MIB + wobble
		if r == 1:
			return 400 + i % 3
		return 32
	if r == 0:
		return 800 * MIB + wobble + 2621440 * int(max(0, i - 60))
	if r == 1:
		return 1024 * MIB + (512 * MIB if i >= 180 else 0)
	if r == 2:
		return -1 if i >= 250 and i <= 268 else 200 + 8 * int(min(i, 220))
	if r == 3:
		return 32
	return 4000 + i if i <= 72 else -1


static func stability_config(folder: String, stem: String, broken: bool) -> Dictionary:
	var declared = []
	for entry in resources(broken):
		declared.append({"id": entry[0], "kind": entry[1], "unit": entry[2]})
	return {"requested": true, "debug_build": true, "folder": folder, "stem": stem, "signature": "", "resources": declared, "name": NAME}


## Plays samples `from` up to (not including) `to` into `cap`.
static func play_stability(cap, broken: bool, from: int = 0, to: int = SAMPLES) -> void:
	for i in range(from, to):
		for r in resources(broken).size():
			var v = value(broken, r, i)
			if v >= 0:
				cap.sample(r, T0 + 10000 * i, v)


static func stability(folder: String, stem: String, broken: bool, extra: Dictionary = {}) -> StabilityCapture:
	var cap = StabilityCapture.new()
	var config = stability_config(folder, stem, broken)
	config.merge(extra, true)
	var problems = cap.start(config)
	assert(problems.empty())
	play_stability(cap, broken)
	return cap


## The permille `p` of the game's answer after a dead zone `dz` (integer arithmetic of the document).
static func answer(p: int, dz: int) -> int:
	var magnitude: int = p if p >= 0 else -p
	if magnitude <= dz:
		return 0
	var scaled: int = (magnitude - dz) * 1000 / (1000 - dz)
	return scaled if p > 0 else -scaled


static func _put_event(events: Array, t: int, c: int, p: int) -> void:
	events.append([t, 0, c, p * 1000])


static func _put_applied(applied: Array, previous: Dictionary, t: int, c: int, p: int) -> void:
	if previous.get(c) == p:
		return
	previous[c] = p
	applied.append([t, 0, c, p * 1000])


## The rows of a profile as {"events": [[t, d, c, v millionths]], "applied": [...]}, each sorted by time.
static func input_rows(profile: String) -> Dictionary:
	var spec: Array = PROFILES[profile]
	var events = []
	var applied = []
	var previous = {}
	var levels = [5, 10, 15, 20, 25, 30, 35, 40, 45, 50]
	for p in range(75, 1001, 25):
		levels.append(p)
	var t0 = 1000000
	var hold = 300000
	for c in 4:
		_put_event(events, t0, c, 0)
		_put_applied(applied, previous, t0, c, 0)
	var t = t0 + hold
	for sweep in [[0, spec[0], spec[2], spec[3]], [1, spec[1], spec[4], spec[5]]]:
		var stages = []
		for p in levels:
			if p <= sweep[2]:
				stages.append(p)
		stages.append(0)
		for p in levels:
			if p <= sweep[3]:
				stages.append(-p)
		stages.append(0)
		for p in stages:
			_put_event(events, t, sweep[0], p)
			_put_applied(applied, previous, t + spec[6], sweep[0], answer(p, sweep[1]))
			t += hold
	t += hold
	for i in 6:
		var ti = t + 600000 * i
		_put_event(events, ti, 2, 1000)
		_put_applied(applied, previous, ti + spec[6], 2, 1000)
		_put_event(events, ti + 300000, 2, 0)
		_put_applied(applied, previous, ti + 300000 + spec[6], 2, 0)
	t = t + 600000 * 6 + hold
	for i in 8:
		var ti = t + 600000 * i
		_put_event(events, ti, 3, 1000)
		_put_event(events, ti + 200000, 3, 0)
		if not spec[8].has(i):
			_put_applied(applied, previous, ti + spec[7], 3, 1000)
			_put_applied(applied, previous, ti + 200000 + spec[7], 3, 0)
	return {"events": _sorted(events), "applied": _sorted(applied)}


## A stable sort by time (the order of emission breaks ties).
static func _sorted(rows: Array) -> Array:
	# Godot 3 cannot sort arrays of arrays (`bad comparison function`): one integer key (time, then position).
	var keys = []
	for i in rows.size():
		keys.append(rows[i][0] * 100000 + i)
	keys.sort()
	var out = []
	for key in keys:
		out.append(rows[key % 100000])
	return out


static func input_config(folder: String, stem: String, profile: String, extra: Dictionary = {}) -> Dictionary:
	var model: Dictionary = Vectors.load_json(Vectors.ROOT.plus_file("input-sequence/%s.model.json" % profile))
	var config = {"requested": true, "debug_build": true, "folder": folder, "stem": stem, "signature": "", "devices": model["devices"],
		"applied": [[0, 0], [0, 1], [0, 2], [0, 3]], "name": model["recording"]["name"], "profile": model["recording"]["profile"]}
	config.merge(extra, true)
	return config


## Plays the rows into `cap` merged by time (the raw row first on a tie).
static func play_input(cap, rows: Dictionary) -> void:
	cap.begin(1000000)
	var e = 0
	var a = 0
	while e < rows["events"].size() or a < rows["applied"].size():
		if a >= rows["applied"].size() or (e < rows["events"].size() and rows["events"][e][0] <= rows["applied"][a][0]):
			var r: Array = rows["events"][e]
			cap.event(r[0], r[1], r[2], r[3])
			e += 1
		else:
			var r: Array = rows["applied"][a]
			cap.applied(r[0], r[1], r[2], r[3])
			a += 1


static func recording(folder: String, stem: String, profile: String, extra: Dictionary = {}) -> InputCapture:
	var cap = InputCapture.new()
	var problems = cap.start(input_config(folder, stem, profile, extra))
	assert(problems.empty())
	play_input(cap, input_rows(profile))
	return cap


## The generated sessions of docs/audio-cues.md 8.2 (`complete`, `broken`), the clock at T0 + relative ms * 1000.
## Rows are [relative ms, index, direction]; the cues and visuals come from the model of the vector.
const AUDIO_T0 = 5000000
const AUDIO = {
	"complete": [[0, 4, 0], [17500, 4, 0], [32000, 4, 0], [50000, 4, 0], [10000, 0, 3], [20000, 0, 7], [30000, 0, 1], [40000, 0, 5],
		[15000, 1, 0], [45000, 1, 0], [25000, 2, 0], [35000, 2, 0], [55000, 3, 0]],
	"broken": [[0, 4, 0], [17500, 4, 0], [32000, 4, 0], [50000, 4, 0], [10000, 0, 3], [20000, 0, 7], [30000, 0, 1], [40000, 0, 5],
		[48000, 0, 6], [52000, 0, 2], [15000, 1, 0], [45000, 1, 0], [58000, 1, 0], [25000, 2, 0], [35000, 2, 0], [55000, 3, 0],
		[12000, 5, 0], [22000, 5, 0], [33000, 5, 0], [43000, 5, 0]],
}
const VISUAL = {
	"complete": [[10050, 0, 3], [12000, 0, 2], [20050, 0, 7], [30050, 0, 1], [40050, 0, 5], [15100, 1, 0], [15120, 2, 0],
		[45180, 2, 0], [24700, 3, 0], [35500, 3, 0], [55000, 4, 0]],
	"broken": [[10050, 0, 3], [12000, 0, 2], [20050, 0, 1], [30050, 0, 0], [40300, 0, 5], [48100, 0, 5], [51850, 0, 1],
		[15100, 1, 0], [45300, 2, 0], [24700, 3, 0], [35500, 3, 0]],
}


## The rows sorted by time, ties by index, then direction (the ORDER line of 8.2), as [t microseconds, index, direction].
static func audio_rows(table: Array) -> Array:
	var keys = []
	for row in table:
		keys.append(((AUDIO_T0 + row[0] * 1000) * 16 + row[1]) * 16 + row[2])  # one integer key: Godot 3 cannot sort arrays
	keys.sort()
	var rows = []
	for key in keys:
		rows.append([key / 256, (key / 16) % 16, key % 16])
	return rows


static func audio_config(folder: String, stem: String, profile: String, extra: Dictionary = {}) -> Dictionary:
	var model: Dictionary = Vectors.load_json(Vectors.ROOT.plus_file("audio-cues/%s.model.json" % profile))
	var config = {"requested": true, "debug_build": true, "folder": folder, "stem": stem, "signature": "", "cues": model["cues"],
		"visuals": model["visuals"], "name": model["log"]["name"]}
	config.merge(extra, true)
	return config


## Plays sounds and visual events into `cap` merged by time (the sound first on a tie).
static func play_audio(cap, sounds: Array, visuals: Array) -> void:
	var cues: Array = cap._cues
	var names: Array = cap._visuals
	var a = 0
	var v = 0
	while a < sounds.size() or v < visuals.size():
		if v >= visuals.size() or (a < sounds.size() and sounds[a][0] <= visuals[v][0]):
			cap.cue(sounds[a][0], cues[sounds[a][1]]["id"], sounds[a][2])
			a += 1
		else:
			cap.visual(visuals[v][0], names[visuals[v][1]], visuals[v][2])
			v += 1


static func audio(folder: String, stem: String, profile: String, extra: Dictionary = {}) -> AudioCapture:
	var cap = AudioCapture.new()
	var problems = cap.start(audio_config(folder, stem, profile, extra))
	assert(problems.empty())
	play_audio(cap, audio_rows(AUDIO[profile]), audio_rows(VISUAL[profile]))
	return cap
