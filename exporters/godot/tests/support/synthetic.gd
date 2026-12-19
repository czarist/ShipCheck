extends RefCounted
## A synthetic session for the runtime tests: the generated sessions of docs/performance-budget.md 8.2
## (`complete` and `broken`), played into a capture with a synthetic clock. Nothing here reads a clock, so the
## same call gives the same file. The scene table maps three fake scene paths to the ids of the sample.

const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")
const Vectors = preload("res://tests/support/vectors.gd")

const PATHS := ["res://scenes/menu.tscn", "res://scenes/forest.tscn", "res://scenes/boss_arena.tscn"]
const IDS := ["menu", "forest", "boss_arena"]
const FIRST := [0, 250, 2250]  # the global frame index where each scene starts
const FRAMES := 3250
const START := 1000000
const MIB := 1048576


static func table() -> Dictionary:
	return {PATHS[0]: IDS[0], PATHS[1]: IDS[1], PATHS[2]: IDS[2]}


## The config of a capture of the sample: its labels and budget are copied from the conformance model,
## which is the developer's own table here. `signature` "" so the bytes are the section 8.2 sample.
static func config(folder: String, stem: String) -> Dictionary:
	var model: Dictionary = Vectors.load_json(Vectors.ROOT.path_join("performance-budget/complete.model.json"))
	return {"requested": true, "debug_build": true, "folder": folder, "stem": stem, "signature": "",
		"metrics": ["drawCalls", "memoryBytes"], "scenes": table(), "budget": model["budget"], "name": model["capture"]["name"]}


static func scene_of(g: int) -> int:
	return 0 if g < FIRST[1] else (1 if g < FIRST[2] else 2)


## [t, ft, drawCalls, memory] of global frame `g` and the clock after a gap, as the section 8.2 generator.
static func row(g: int, t: int, broken: bool) -> Array:
	var s := scene_of(g)
	var local: int = g - FIRST[s]
	var ft := 20000
	if broken and ((s == 1 and (local == 50 or local == 1950)) or (s == 2 and local >= 400 and local <= 549)):
		ft = 150000 if s == 1 else 40000
	var dc: int = [200, 1200, 1800][s]
	if broken and s == 2 and local >= 380 and local <= 579:
		dc = 3400
	var mib: int = [300, 600, 900][s]
	if broken and s == 1:
		mib += local / 20
	return [t, ft, dc, mib * MIB]


## Plays frames `from` up to (not including) `to` of the sample into `cap`; returns the clock after them.
static func play(cap, broken: bool, from: int = 0, to: int = FRAMES, clock: int = START) -> int:
	var t := clock
	for g in range(from, to):
		var s := scene_of(g)
		if g == FIRST[s]:
			cap.scene(t, PATHS[s])
		if broken and s == 2 and g - FIRST[2] == 801:
			t += 1000000
		var r := row(g, t, broken)
		cap.frame(r[0], r[1], r[2], r[3])
		t += r[1]
	return t


static func capture(folder: String, stem: String, broken: bool, extra: Dictionary = {}) -> PerfCapture:
	var cap := PerfCapture.new()
	var settings := config(folder, stem)
	settings.merge(extra, true)
	var problems := cap.start(settings)
	assert(problems.is_empty())
	play(cap, broken)
	return cap
