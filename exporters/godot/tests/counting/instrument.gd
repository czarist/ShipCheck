extends SceneTree
## Instruments the engine-free core in place, in the test copy of the project (tools/run-tests.sh copies the
## read-only mount into /tmp first), and writes the map the gate reads:
##     godot --headless --path <copy> --script res://tests/counting/instrument.gd -- <map.json>

const Instrumenter = preload("res://tests/counting/instrumenter.gd")
const CORE := "res://addons/shipcheck/core"


func _initialize() -> void:
	var args := OS.get_cmdline_user_args()
	var code := _run(args[0] if args.size() > 0 else "")
	quit(code)


func _run(map_path: String) -> int:
	if map_path == "":
		printerr("instrument: give the map path")
		return 2
	var files := []
	_collect(CORE, files)
	files.sort()
	var map := []
	for id in files.size():
		var path: String = files[id]
		var source := FileAccess.get_file_as_string(path)
		var result := Instrumenter.instrument(source, id)
		if not result["ok"]:
			printerr("instrument: %s: %s" % [path, result["error"]])
			return 2
		var file := FileAccess.open(path, FileAccess.WRITE)
		file.store_string(result["source"])
		file.close()
		map.append({"path": path, "size": source.split("\n").size(), "lines": result["lines"], "methods": result["methods"]})
	var out := FileAccess.open(map_path, FileAccess.WRITE)
	out.store_string(JSON.stringify({"files": map}))
	out.close()
	print("instrument: %d files of %s" % [files.size(), CORE])
	return 0


func _collect(folder: String, files: Array) -> void:
	for name in DirAccess.get_files_at(folder):
		if name.ends_with(".gd"):
			files.append(folder.path_join(name))
	for name in DirAccess.get_directories_at(folder):
		_collect(folder.path_join(name), files)
