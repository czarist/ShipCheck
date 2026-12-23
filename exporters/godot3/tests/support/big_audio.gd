extends SceneTree
## A child process of tests/unit/test_capture_limits.gd: a synthetic audio cue log far over every cap, in a fresh
## process so that its memory peak is its own. Arguments after `--`: the absolute output folder, the number of
## bursts (a sound and its visual 50 ms later), the gap between bursts in milliseconds (2000: a quiet moment
## between bursts, so files end there; 100: never quiet, so files are forced at the cap). It prints `RESULT {json}`.

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const AudioCapture = preload("res://addons/shipcheck/core/capture/audio_capture.gd")


func _initialize() -> void:
	var args = Guard.user_args(OS.get_cmdline_args())
	var cues = [{"id": "alarm", "role": "gameplay", "alternatives": ["flash"], "windowMs": 500},
		{"id": "step", "role": "gameplay", "alternatives": ["flash"], "directional": true}]
	var cap = AudioCapture.new()
	var problems = cap.start({"requested": true, "debug_build": true, "folder": args[0], "stem": "biga", "cues": cues, "visuals": ["flash"], "name": "synthetic"})
	var count = int(args[1])
	var gap = int(args[2]) * 1000
	var base = OS.get_static_memory_usage()
	var t = 0
	for i in count:
		t += gap
		if i % 2 == 0:
			cap.cue(t, "alarm", 0)
		else:
			cap.cue(t, "step", 1 + i % 8)
		cap.visual(t + 50000, "flash", i % 9)
	var summary = cap.stop()
	var result = {"problems": problems.size(), "state": summary["state"], "files": summary["files"], "notes": summary["notes"],
		"ignored": summary["ignored"], "audio": cap.audio_written, "visual": cap.visual_written, "base": base,
		"growth": OS.get_static_memory_peak_usage() - base, "buffer": cap._audio.peak_cells + cap._visual.peak_cells}
	print("RESULT " + to_json(result))
	quit(0)
