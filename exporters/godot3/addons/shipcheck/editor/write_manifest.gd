extends SceneTree
## The manifest command, for a CI step run after the export (docs/exporters.md 3.1, 4.2):
##     godot --path <project> --script res://addons/shipcheck/editor/write_manifest.gd -- --manifest-folder=<build folder>
## Reads the settings `shipcheck/manifest/*` of the project (editor/manifest_settings.gd) and writes
## `shipcheck.manifest.json` into the build folder. Exit code: 0 written, 1 refused (nothing was written, the
## reason is on stderr), 2 a wrong argument.

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Run = preload("res://addons/shipcheck/editor/manifest_run.gd")

const FOLDER = "--manifest-folder="

var finished := false


## The work runs on the first frame, like the test runner: an error inside `_initialize` does not end the process.
func _idle(_delta) -> bool:
	if not finished:
		finished = true
		quit(_main(Guard.user_args(Array(OS.get_cmdline_args()))))
	return true


func _main(args: Array) -> int:
	var folder := ""
	for arg in args:
		if arg.begins_with(FOLDER):
			folder = arg.trim_prefix(FOLDER)
		else:
			printerr("shipcheck: " + Messages.text({"code": "exporter.switch_invalid", "argument": arg.left(64)}))
			return 2
	if folder == "":
		printerr("shipcheck: " + Messages.text({"code": "exporter.switch_invalid", "argument": FOLDER}))
		return 2
	return Run.run(folder, "")
