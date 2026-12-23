extends SceneTree
## A child process of tests/unit/test_capture_limits.gd: a synthetic session far over every cap, in a fresh
## process so that its memory peak is its own. Arguments after `--`: the absolute output folder, the frame
## count. It prints one line `RESULT {json}`; the parent checks the numbers and the files.

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const PerfCapture = preload("res://addons/shipcheck/core/capture/perf_capture.gd")


func _initialize() -> void:
	var args = Guard.user_args(OS.get_cmdline_args())
	var cap = PerfCapture.new()
	var problems = cap.start({"requested": true, "debug_build": true, "folder": args[0], "stem": "big",
		"metrics": ["drawCalls", "memoryBytes"], "name": "synthetic"})
	var count = int(args[1])
	var base = OS.get_static_memory_usage()
	var t = 0
	for i in count:
		t += 16667
		cap.frame(t, 16667, 1500 + i % 40, 700000000 + i * 4096)
	var summary = cap.stop()
	var result = {"problems": problems.size(), "state": summary["state"], "files": summary["files"], "notes": summary["notes"],
		"ignored": summary["ignored"], "written": cap.frames_written, "base": base,
		"growth": OS.get_static_memory_peak_usage() - base, "buffer": cap._spool.peak_cells, "cols": cap._cols}
	print("RESULT " + to_json(result))
	quit(0)
