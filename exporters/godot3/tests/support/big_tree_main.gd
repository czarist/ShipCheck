extends SceneTree
## A child process of tests/unit/test_manifest_build.gd (E31): builds the manifest of a folder whose `ignored` subfolder holds
## a large number of files that `ignore` covers, in a fresh process so that the memory peak is its own. Arguments after `--`:
## the absolute build folder, the number of ignored files. Prints `RESULT {json}`.

const Builder = preload("res://addons/shipcheck/core/build/builder.gd")
const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")


func _initialize() -> void:
	var args := Guard.user_args(Array(OS.get_cmdline_args()))
	var folder: String = args[0].plus_file("ignored")
	Directory.new().make_dir_recursive(folder)
	var file := File.new()
	for i in int(args[1]):
		file.open(folder.plus_file("ignored-file-with-a-long-enough-name-%08d.bin" % i), File.WRITE)
		file.close()
	file.open(args[0].plus_file("keep.bin"), File.WRITE)
	file.store_string("k")
	file.close()
	var base := OS.get_static_memory_usage()
	var built := Builder.build({"root": args[0], "ignore": ["ignored"]})
	var result := {"problems": built["problems"].size(), "listed": built["model"]["files"].size(), "ignored": built["summary"]["ignored"],
		"growth": OS.get_static_memory_peak_usage() - base}
	print("RESULT " + to_json(result))
	quit(0)
