extends SceneTree
## The UI exports command, for the developer's CI (docs/exporters.md 3.2, 3.3, 4.2):
##     godot --path <project> --script res://addons/shipcheck/editor/write_ui.gd -- [--ui-out=<folder>] [--formats=ui_contrast,layout_stress] [--strict]
## Reads the settings `shipcheck/ui/*` (editor/ui_settings.gd), lays out each screen scene as the game would
## (the scripts of the scenes run), and writes the files into `--ui-out` or the setting `output_folder`. Without
## `--formats` it exports every format the settings have what they need for. Exit code: 0 every file written,
## 1 refused (nothing of that format was written, the reason is on stderr), 2 a wrong argument.

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Run = preload("res://addons/shipcheck/editor/ui_run.gd")
const Settings = preload("res://addons/shipcheck/editor/ui_settings.gd")

const FORMATS = ["ui_contrast", "layout_stress"]

var finished := false


## The work runs on the first frame, like the test runner: an error inside `_initialize` does not end the
## process. It returns false (keep running): `_main` yields for the frames of the layout and quits when done.
func _idle(_delta) -> bool:
	if not finished:
		finished = true
		_main(Guard.user_args(Array(OS.get_cmdline_args())))
	return false


func _main(args: Array) -> void:
	var out := ""
	var chosen := []
	var strict := false
	for arg in args:
		if arg.begins_with("--ui-out="):
			out = arg.trim_prefix("--ui-out=")
		elif arg.begins_with("--formats="):
			chosen = Array(arg.trim_prefix("--formats=").split(","))
		elif arg == "--strict":
			strict = true
		else:
			printerr("shipcheck: " + Messages.text({"code": "exporter.switch_invalid", "argument": arg.left(64)}))
			quit(2)
			return
	for id in chosen:
		if not FORMATS.has(id):
			printerr("shipcheck: " + Messages.text({"code": "exporter.switch_invalid", "argument": str(id).left(64)}))
			quit(2)
			return
	var config := Settings.read()
	if strict:
		config["strict"] = true
	var folder := Settings.folder(out)
	if folder == "" or not Directory.new().dir_exists(folder):
		printerr("shipcheck: " + Messages.text({"code": "exporter.destination_missing", "folder": folder}))
		quit(1)
		return
	var code: int = yield(Run.run(self, config, chosen if not chosen.empty() else Settings.formats(config), folder), "completed")
	quit(code)
