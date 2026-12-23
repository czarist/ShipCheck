extends SceneTree
## A child process of tests/unit/test_capture_limits.gd: a synthetic input recording far over every cap, in a
## fresh process so that its memory peak is its own. Arguments after `--`: the absolute output folder, the
## number of iterations (a raw row each, and an applied row every fourth). It prints one line `RESULT {json}`.

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const InputCapture = preload("res://addons/shipcheck/core/capture/input_capture.gd")


func _initialize() -> void:
	var args = Guard.user_args(OS.get_cmdline_args())
	var devices = [{"id": "pad", "kind": "gamepad", "controls": [{"name": "stick_x", "type": "axis"}, {"name": "stick_y", "type": "axis"},
		{"name": "trigger", "type": "trigger"}, {"name": "fire", "type": "button"}]}]
	var cap = InputCapture.new()
	var problems = cap.start({"requested": true, "debug_build": true, "folder": args[0], "stem": "bigi", "devices": devices, "applied": [[0, 0], [0, 3]], "name": "synthetic"})
	var count = int(args[1])
	cap.begin(0)
	var base = OS.get_static_memory_usage()
	var t = 0
	for i in count:
		t += 1000
		cap.event(t, 0, i % 2, ((i * 7919) % 2000001) - 1000000)
		if i % 4 == 0:
			cap.applied(t, 0, 3, 1000000 if (i / 4) % 2 == 0 else 0)
	var summary = cap.stop()
	var result = {"problems": problems.size(), "state": summary["state"], "files": summary["files"], "notes": summary["notes"],
		"ignored": summary["ignored"], "written": cap.rows_written, "base": base,
		"growth": OS.get_static_memory_peak_usage() - base, "buffer": cap._events.peak_cells}
	print("RESULT " + to_json(result))
	quit(0)
