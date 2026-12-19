extends SceneTree
## A child process of tests/unit/test_manifest_build.gd: builds the manifest of a folder with one file far
## larger than the read chunk, in a fresh process so that the memory peak is its own. Arguments after `--`:
## the absolute build folder, the size in MiB. The file is written 1 MiB at a time. Prints `RESULT {json}`.

const Builder = preload("res://addons/shipcheck/core/build/builder.gd")


func _initialize() -> void:
	var args := OS.get_cmdline_user_args()
	var block := PackedByteArray()
	block.resize(1048576)
	for i in block.size():
		block[i] = (i * 7 + i / 13) % 256
	var file := FileAccess.open(args[0].path_join("huge.bin"), FileAccess.WRITE)
	for i in int(args[1]):
		block[0] = i
		file.store_buffer(block)
	file.close()
	block = PackedByteArray()
	var base := OS.get_static_memory_usage()
	var built := Builder.build({"root": args[0]})
	var entry: Dictionary = built["model"]["files"][0]
	var result := {"problems": built["problems"].size(), "size": entry["size"], "sha256": entry["sha256"],
		"growth": OS.get_static_memory_peak_usage() - base}
	print("RESULT " + JSON.stringify(result))
	quit(0)
