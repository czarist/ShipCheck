extends SceneTree
## Writes the model of every vector of exporters/conformance/vectors.json from its expected document, into
## an output folder (the conformance folder is mounted read-only in the test container):
##     godot --headless --path <copy> --script res://tests/tools/make_models.gd -- <out>
## The models are committed; test_conformance.gd checks that each still equals its document, so this tool
## is needed again only when a format document changes a section 8.2 sample.

const Vectors = preload("res://tests/support/vectors.gd")


func _initialize() -> void:
	var out: String = OS.get_cmdline_user_args()[0]
	for vector in Vectors.index()["vectors"]:
		var text := FileAccess.get_file_as_string(Vectors.ROOT.path_join(vector["expected"]))
		var model := Vectors.document_to_model(vector["format"], text)
		var path := out.path_join(vector["model"])
		DirAccess.make_dir_recursive_absolute(path.get_base_dir())
		var file := FileAccess.open(path, FileAccess.WRITE)
		file.store_string(Vectors.pretty(model) + "\n")
		file.close()
		print("model: " + vector["model"])
	quit(0)
