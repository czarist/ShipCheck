extends SceneTree
## A child process of tests/unit/test_capture_limits.gd: a synthetic stability session far over every cap, in a
## fresh process so that its memory peak is its own. Arguments after `--`: the absolute output folder, the
## number of readings of each of the 8 resources. It prints one line `RESULT {json}`.

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const StabilityCapture = preload("res://addons/shipcheck/core/capture/stability_capture.gd")

const RESOURCES = 8


func _initialize() -> void:
	var args = Guard.user_args(OS.get_cmdline_args())
	var resources = []
	for r in RESOURCES:
		resources.append({"id": "r%d" % r, "kind": "memory", "unit": "bytes"})
	var cap = StabilityCapture.new()
	var problems = cap.start({"requested": true, "debug_build": true, "folder": args[0], "stem": "bigs", "resources": resources, "name": "synthetic"})
	var count = int(args[1])
	var base = OS.get_static_memory_usage()
	var t = 0
	var buffer = 0
	for i in count:
		t += 1000
		for r in RESOURCES:
			cap.sample(r, t, 700000000 + i * 4096 + r)
		buffer = max(buffer, cap._spools.size())
	var spools = buffer
	var summary = cap.stop()
	var result = {"problems": problems.size(), "state": summary["state"], "files": summary["files"], "notes": summary["notes"],
		"ignored": summary["ignored"], "written": cap.samples_written, "base": base,
		"growth": OS.get_static_memory_peak_usage() - base, "buffer": spools}
	print("RESULT " + to_json(result))
	quit(0)
