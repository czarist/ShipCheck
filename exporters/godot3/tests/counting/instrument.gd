extends SceneTree
## Instruments the engine-free core in place, in the test copy of the project (tools/run-tests.sh copies the
## read-only mount into /tmp first), and writes the map the gate reads:
##     godot --path <copy> --script res://tests/counting/instrument.gd -- <map.json>

const Instrumenter = preload("res://tests/counting/instrumenter.gd")
const CORE = "res://addons/shipcheck/core"


func _initialize() -> void:
	var all := Array(OS.get_cmdline_args())
	var at := all.find("--")
	quit(_run(all[at + 1] if at >= 0 and at + 1 < all.size() else ""))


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
		var source := _read(path)
		var result := Instrumenter.instrument(source, id)
		if not result["ok"]:
			printerr("instrument: %s: %s" % [path, result["error"]])
			return 2
		_write(path, result["source"])
		map.append({"path": path, "size": source.split("\n").size(), "lines": result["lines"], "methods": result["methods"]})
	_write(map_path, JSON.print({"files": map}))
	print("instrument: %d files of %s" % [files.size(), CORE])
	return 0


static func _read(path: String) -> String:
	var file := File.new()
	file.open(path, File.READ)
	var text := file.get_buffer(file.get_len()).get_string_from_utf8()
	file.close()
	return text


static func _write(path: String, text: String) -> void:
	var file := File.new()
	file.open(path, File.WRITE)
	file.store_buffer(text.to_utf8())
	file.close()


func _collect(folder: String, files: Array) -> void:
	var dir := Directory.new()
	dir.open(folder)
	dir.list_dir_begin(true, true)
	var name := dir.get_next()
	while name != "":
		if dir.current_is_dir():
			_collect(folder.plus_file(name), files)
		elif name.ends_with(".gd"):
			files.append(folder.plus_file(name))
		name = dir.get_next()
	dir.list_dir_end()
