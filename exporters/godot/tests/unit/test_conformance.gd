extends "res://tests/case.gd"
## The conformance vectors (docs/exporters.md 4.4): the expected documents are pinned to the size and
## SHA-256 printed in the format documents; each model validates and the canonical writer turns it into those
## bytes exactly (the manifest: the same parsed content as docs/manifest.md 8.2); each model still equals its
## document; the streaming SHA-256 gives the build files of docs/manifest.md 8.1.

const Vectors = preload("res://tests/support/vectors.gd")
const Formats = preload("res://addons/shipcheck/core/formats.gd")
const Hash = preload("res://addons/shipcheck/core/hash.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")

## The number of cases of the seven invalid.json files: a vector that is dropped or skipped fails here.
const EXPECTED_INVALID_CASES := 384


func test_every_format_has_a_vector() -> void:
	var seen := {}
	for vector in Vectors.index()["vectors"]:
		seen[vector["format"]] = true
	equal(seen.keys().size(), 7, "formats with a vector")
	for id in Formats.ids():
		check(seen.has(id), "a vector for " + id)


func test_expected_bytes_are_the_size_and_sha256_the_document_prints() -> void:
	var pinned := 0
	for vector in Vectors.index()["vectors"]:
		if vector["compare"] != "bytes":
			continue
		var data := read_bytes(Vectors.ROOT.path_join(vector["expected"]))
		var printed := Vectors.printed(vector["document"], vector["pin"])
		equal(printed.get("matches"), 1, vector["expected"] + ": the pin printed once in " + vector["document"])
		equal(data.size(), printed.get("size"), vector["expected"] + " size")
		equal(Hash.bytes_sha256(data), printed.get("sha256"), vector["expected"] + " SHA-256")
		pinned += 1
	equal(pinned, 13, "vectors pinned byte for byte (six module formats)")


func test_the_writer_produces_each_expected_document_byte_for_byte() -> void:
	for vector in Vectors.index()["vectors"]:
		if vector["compare"] != "bytes":
			continue
		var model = Vectors.load_json(Vectors.ROOT.path_join(vector["model"]))
		var format = Formats.script(vector["format"])
		equal(pairs(format.validate(model)), [], vector["model"] + " validates")
		var written: PackedByteArray = format.write(model)
		var expected := read_bytes(Vectors.ROOT.path_join(vector["expected"]))
		equal(written.size(), expected.size(), vector["model"] + " written size")
		equal(Hash.bytes_sha256(written), Hash.bytes_sha256(expected), vector["model"] + " written SHA-256")


func test_the_manifest_is_the_parsed_content_of_the_document() -> void:
	var vector: Dictionary = Vectors.index()["vectors"][-1]
	equal(vector["format"], "manifest", "the manifest vector")
	var block := Vectors.json_block(vector["document"], vector["block"])
	check(block.begins_with("{"), "the 8.2 block found in docs/manifest.md")
	var from_document = Model.from_json(block)["value"]
	var expected = Model.from_json(read_text(Vectors.ROOT.path_join(vector["expected"])))["value"]
	equal(expected, from_document, "the vector copy is the document's manifest")
	var model = Vectors.load_json(Vectors.ROOT.path_join(vector["model"]))
	equal(pairs(Formats.Manifest.validate(model)), [], "the manifest model validates")
	var written = Model.from_json(Formats.Manifest.write(model).get_string_from_utf8())["value"]
	equal(written, from_document, "the written manifest, parsed")


func test_each_model_still_equals_its_document() -> void:
	for vector in Vectors.index()["vectors"]:
		var text := read_text(Vectors.ROOT.path_join(vector["expected"]))
		var model = Vectors.load_json(Vectors.ROOT.path_join(vector["model"]))
		equal(model, Vectors.document_to_model(vector["format"], text), vector["model"] + " is " + vector["expected"])


## docs/manifest.md 8.1: each file is the content shown, then one LF; the streaming hash (in chunks of 7
## bytes here, so every file takes several) gives the size and SHA-256 of the table, which are also the
## `size` and `sha256` of the manifest vector.
func test_the_streaming_sha256_gives_the_build_files_of_the_document() -> void:
	var text := FileAccess.get_file_as_string(Vectors.DOCS.path_join("docs/manifest.md"))
	var section := text.substr(text.find("### 8.1 The files"), 2000)
	var rows := RegEx.create_from_string("\\| `([^`]+)` \\| `([^`]+)` \\| (\\d+) \\| `([0-9a-f]{64})` \\|").search_all(section)
	equal(rows.size(), 7, "rows of the 8.1 table")
	var model = Vectors.load_json(Vectors.ROOT.path_join("manifest/starfall.model.json"))
	var listed := {}
	for file in model["files"]:
		listed[file["path"]] = file
	var folder := scratch("build-files")
	for row in rows:
		var path := folder.path_join(row.get_string(1))
		DirAccess.make_dir_recursive_absolute(path.get_base_dir())
		var out := FileAccess.open(path, FileAccess.WRITE)
		out.store_buffer((row.get_string(2) + "\n").to_utf8_buffer())
		out.close()
		var hashed := Hash.file_sha256(path, 7)
		equal(hashed["size"], int(row.get_string(3)), row.get_string(1) + " size")
		equal(hashed["sha256"], row.get_string(4), row.get_string(1) + " SHA-256")
		equal(listed[row.get_string(1)]["sha256"], hashed["sha256"], row.get_string(1) + " in the manifest")
		equal(listed[row.get_string(1)]["size"], hashed["size"], row.get_string(1) + " size in the manifest")
	equal(Hash.file_sha256(folder.path_join("missing"))["ok"], false, "a file that cannot be opened")
	equal(Hash.bytes_sha256(PackedByteArray()), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "the empty input")


func test_every_invalid_case_is_refused_with_its_problems() -> void:
	var cases := 0
	for file in Vectors.index()["invalid"]:
		var vectors: Dictionary = Vectors.load_json(Vectors.ROOT.path_join(file))
		var format = Formats.script(vectors["format"])
		check(format != null, file + ": format " + str(vectors.get("format")))
		for case in vectors["cases"]:
			var base = case["model"] if case.has("model") else vectors["bases"][case.get("base", "base")]
			var model = Vectors.patched(base, case)
			var found := pairs(format.validate(model))
			var expect = case["expect"]
			if typeof(expect) == TYPE_DICTIONARY:
				equal(found.size(), expect["count"], file + " " + case["name"] + ": count")
				equal(found[0] if found.size() > 0 else null, expect["first"], file + " " + case["name"] + ": first")
				equal(found[-1] if found.size() > 0 else null, expect["last"], file + " " + case["name"] + ": last")
			else:
				equal(found, expect, file + " " + case["name"])
			cases += 1
	equal(cases, EXPECTED_INVALID_CASES, "the number of invalid cases run")
