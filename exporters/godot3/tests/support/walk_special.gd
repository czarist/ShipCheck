extends SceneTree
## A child process of tests/unit/test_manifest_build.gd (E25): builds the manifest of a folder that holds a FIFO or a
## socket, in a fresh process so that a walk which opens the entry blocks only this process (the test runs it under
## `timeout`). Arguments after `--`: the absolute build folder. Prints `RESULT {json}` with the problems and the notes.

const Builder = preload("res://addons/shipcheck/core/build/builder.gd")
const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")


func _initialize() -> void:
	var built := Builder.build({"root": Guard.user_args(Array(OS.get_cmdline_args()))[0]})
	print("RESULT " + to_json({"problems": built["problems"], "notes": built["notes"]}))
	quit(0)
