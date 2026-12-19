extends "res://tests/case.gd"
## E1 acceptance (AGENTS.md row E1, docs/exporters.md 4 and 11), in given/when/then form.

const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Formats = preload("res://addons/shipcheck/core/formats.gd")
const Vectors = preload("res://tests/support/vectors.gd")


func test_given_each_sample_model_when_exported_to_a_folder_then_the_file_is_the_sample_and_nothing_is_overwritten() -> void:
	# Given: the model of every byte-compared vector and an empty folder.
	var folder := scratch("e1-acceptance")
	for vector in Vectors.index()["vectors"]:
		if vector["compare"] != "bytes":
			continue
		var model = Vectors.load_json(Vectors.ROOT.path_join(vector["model"]))
		var expected := read_bytes(Vectors.ROOT.path_join(vector["expected"]))
		# When: it is exported twice with the same stem.
		var first := Exporter.write(vector["format"], model, folder, "e1")
		var second := Exporter.write(vector["format"], model, folder, "e1")
		# Then: two files of the series, both the 8.2 sample byte for byte.
		check(first["ok"] and second["ok"], vector["model"] + " written twice")
		check(first["path"] != second["path"], vector["model"] + ": the second write takes a new name")
		equal(read_bytes(first["path"]), expected, vector["model"] + " first file")
		equal(read_bytes(second["path"]), expected, vector["model"] + " second file")
	for name in DirAccess.get_files_at(folder):
		check(not name.ends_with(".partial"), "no temporary file: " + name)


func test_given_the_manifest_model_when_exported_then_it_has_the_fixed_name_and_the_document_content() -> void:
	# Given: the starfall manifest model and an empty folder.
	var folder := scratch("e1-manifest")
	var model = Vectors.load_json(Vectors.ROOT.path_join("manifest/starfall.model.json"))
	# When: it is exported.
	var result := Exporter.write("manifest", model, folder)
	# Then: shipcheck.manifest.json holds the parsed content of docs/manifest.md 8.2, and a second export is refused.
	equal(result["path"], folder.path_join(Formats.Manifest.NAME), "the fixed name")
	var written = Vectors.load_json(result["path"])
	equal(written, Vectors.load_json(Vectors.ROOT.path_join("manifest/starfall.expected.json")), "the parsed content")
	equal(Exporter.write("manifest", model, folder)["problems"][0]["code"], "exporter.file_exists", "never overwritten")


func test_given_an_invalid_model_of_each_format_when_exported_then_nothing_is_written_and_the_problem_has_a_stable_code() -> void:
	# Given: the empty object, invalid in every format (each requires a member).
	var folder := scratch("e1-invalid")
	for id in Formats.ids():
		# When: it is exported.
		var result := Exporter.write(id, {}, folder, "bad")
		# Then: refused with exporter.model_invalid problems, and the folder stays empty.
		equal(result["ok"], false, id + " refused")
		check(not result["problems"].is_empty(), id + " has problems")
		for problem in result["problems"]:
			equal(problem["code"], "exporter.model_invalid", id + " code")
	equal(DirAccess.get_files_at(folder).size(), 0, "nothing written")
