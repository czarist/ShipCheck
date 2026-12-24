extends SceneTree
## A child process of tests/unit/test_manifest_build.gd (E31): builds the manifest of a folder whose `ignored` subfolder holds
## a large number of files that `ignore` covers, in a fresh process so that the memory peak is its own. Arguments after `--`:
## the absolute build folder, the number of ignored files. Prints `RESULT {json}`.

const Builder = preload("res://addons/shipcheck/core/build/builder.gd")


func _initialize() -> void:
	var args := OS.get_cmdline_user_args()
	var folder: String = args[0].path_join("ignored")
	DirAccess.make_dir_recursive_absolute(folder)
	for i in int(args[1]):
		FileAccess.open(folder.path_join("ignored-file-with-a-long-enough-name-%08d.bin" % i), FileAccess.WRITE).close()
	var keep := FileAccess.open(args[0].path_join("keep.bin"), FileAccess.WRITE)
	keep.store_string("k")
	keep.close()
	var base := OS.get_static_memory_usage()
	var built := Builder.build({"root": args[0], "ignore": ["ignored"]})
	var result := {"problems": built["problems"].size(), "listed": built["model"]["files"].size(), "ignored": built["summary"]["ignored"],
		"growth": OS.get_static_memory_peak_usage() - base}
	print("RESULT " + JSON.stringify(result))
	quit(0)
