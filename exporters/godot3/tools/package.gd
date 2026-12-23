extends SceneTree
## The package command (E17): writes `shipcheck-godot3-<version>.zip` (docs/exporters.md 8, 12), deterministic: the
## same repository gives the same bytes.
##     godot --path <tool project> --script res://tools/package.gd -- --version=<v> --out=<folder>
##         --addon=<addons/shipcheck folder> --license=<LICENSE file> --notice=<file> --readme=<file>
## Exit code: 0 written, 1 refused (the reason is on stderr), 2 a wrong argument.

const Packager = preload("res://tools/packager.gd")

var finished := false


func _idle(_delta) -> bool:
	if not finished:
		finished = true
		var args := Array(OS.get_cmdline_args())
		var at := args.find("--")
		var given := []
		if at != -1 and at < args.size() - 1:
			given = args.slice(at + 1, args.size() - 1)
		quit(_main(given))
	return true


func _main(args: Array) -> int:
	var given := {}
	for arg in args:
		var parts: PoolStringArray = arg.split("=", true, 1)
		if parts.size() != 2 or not ["--version", "--out", "--addon", "--license", "--notice", "--readme"].has(parts[0]):
			printerr("package: wrong argument " + arg.left(64))
			return 2
		given[parts[0].trim_prefix("--")] = parts[1]
	for key in ["version", "out", "addon", "license", "notice", "readme"]:
		if not given.has(key) or given[key] == "":
			printerr("package: --%s is required" % key)
			return 2
	var problem: String = Packager.check_version(given["addon"], given["version"])
	if problem != "":
		printerr("package: " + problem)
		return 1
	var made: Dictionary = Packager.archive(given["addon"], {"LICENSE": given["license"], "NOTICE.txt": given["notice"], "README.md": given["readme"]})
	if not made["ok"]:
		printerr("package: " + made["error"])
		return 1
	Directory.new().make_dir_recursive(given["out"])
	var path: String = given["out"].plus_file(Packager.file_name(given["version"]))
	var file := File.new()
	var opened := file.open(path, File.WRITE)
	if opened != OK:
		printerr("package: cannot write %s (error %d)" % [path.get_file(), opened])
		return 1
	file.store_buffer(made["bytes"])
	file.close()
	print("package: %s, %d bytes" % [Packager.file_name(given["version"]), made["bytes"].size()])
	return 0
