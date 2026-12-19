extends SceneTree
## The package command (E7): writes `shipcheck-godot-<version>.zip` (docs/exporters.md 8), deterministic: the same
## repository gives the same bytes.
##     godot --headless --path <tool project> --script res://tools/package.gd -- --version=<v> --out=<folder>
##         --addon=<addons/shipcheck folder> --license=<LICENSE file> --notice=<file> --readme=<file>
## Exit code: 0 written, 1 refused (the reason is on stderr), 2 a wrong argument.

const Packager = preload("res://tools/packager.gd")

var finished := false


func _process(_delta: float) -> bool:
	if not finished:
		finished = true
		quit(_main(OS.get_cmdline_user_args()))
	return true


func _main(args: PackedStringArray) -> int:
	var given := {}
	for arg in args:
		var parts := arg.split("=", true, 1)
		if parts.size() != 2 or not ["--version", "--out", "--addon", "--license", "--notice", "--readme"].has(parts[0]):
			printerr("package: wrong argument " + arg.left(64))
			return 2
		given[parts[0].trim_prefix("--")] = parts[1]
	for key in ["version", "out", "addon", "license", "notice", "readme"]:
		if not given.has(key) or given[key] == "":
			printerr("package: --%s is required" % key)
			return 2
	var problem := Packager.check_version(given["addon"], given["version"])
	if problem != "":
		printerr("package: " + problem)
		return 1
	var made := Packager.archive(given["addon"], {"LICENSE": given["license"], "NOTICE.txt": given["notice"], "README.md": given["readme"]})
	if not made["ok"]:
		printerr("package: " + made["error"])
		return 1
	DirAccess.make_dir_recursive_absolute(given["out"])
	var path: String = given["out"].path_join(Packager.file_name(given["version"]))
	var file := FileAccess.open(path, FileAccess.WRITE)
	if file == null:
		printerr("package: cannot write %s (error %d)" % [path.get_file(), FileAccess.get_open_error()])
		return 1
	file.store_buffer(made["bytes"])
	file.close()
	print("package: %s, %d bytes" % [Packager.file_name(given["version"]), made["bytes"].size()])
	return 0
