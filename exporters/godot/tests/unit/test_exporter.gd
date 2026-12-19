extends "res://tests/case.gd"
## The engine-free entry (docs/exporters.md 4.1): model -> validator -> canonical writer -> file sink.

const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Version = preload("res://addons/shipcheck/core/version.gd")
const Vectors = preload("res://tests/support/vectors.gd")

const SESSION := {"resources": [{"id": "mem", "kind": "memory", "unit": "bytes", "samples": [[0, 1], [1000, 2]]}]}


func test_the_signature_names_the_version() -> void:
	equal(Exporter.signature(), "shipcheck-godot " + Version.VERSION, "the signature")
	var version := RegEx.create_from_string("^[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+$")
	check(version.search(Version.VERSION) != null, "MAJOR.MINOR.PATCH.BUILD")
	var file := read_text(REPO.path_join("VERSION")) if FileAccess.file_exists(REPO.path_join("VERSION")) else ""
	if file != "":
		equal(Version.VERSION, file.strip_edges(), "the VERSION file")


func test_an_unknown_format_is_refused() -> void:
	equal(Exporter.encode("pdf", {}), {"ok": false, "bytes": PackedByteArray(), "problems": [{"code": "exporter.format_unknown", "format": "pdf"}]}, "refused")


func test_an_invalid_model_is_never_written() -> void:
	var folder := scratch("exporter-invalid")
	var result := Exporter.write("session_stability", {"resources": []}, folder, "s")
	equal(result["ok"], false, "refused")
	equal(pairs(result["problems"]), [["invalid_value", "/resources"]], "the problem")
	equal(DirAccess.get_files_at(folder).size(), 0, "nothing written")


func test_a_document_over_8_mib_is_too_large() -> void:
	# 250000 frames of about 53 bytes: every row valid, the whole over the 8 MiB of every format.
	var frames := []
	frames.resize(250000)
	for i in frames.size():
		frames[i] = [1000000000000000 + i, 60000000, 100000000, 1099511627775]
	var model := {"scenes": ["main"], "metrics": ["drawCalls", "memoryBytes"], "frames": frames}
	var result := Exporter.encode("performance_budget", model)
	equal(result["ok"], false, "refused")
	equal(pairs(result["problems"]), [["too_large", ""]], "the problem")
	equal(result["bytes"].size(), 0, "no bytes")


func test_a_series_is_written_with_the_next_counter() -> void:
	var folder := scratch("exporter-series")
	var model := SESSION.duplicate(true)
	model["x-exporter"] = Exporter.signature()
	var first := Exporter.write("session_stability", model, folder, "soak")
	equal(first["path"], folder.path_join("soak-001.session-stability.json"), "the first name")
	var second := Exporter.write("session_stability", model, folder, "soak")
	equal(second["path"], folder.path_join("soak-002.session-stability.json"), "the next name")
	var text := read_text(first["path"])
	check(text.begins_with("{\n\"format\": \"shipcheck.session-stability\",\n\"formatVersion\": 1,\n\"x-exporter\": \"shipcheck-godot "), "the header")
	equal(read_bytes(first["path"]), Exporter.encode("session_stability", model)["bytes"], "the encoded bytes")


func test_the_manifest_gets_its_fixed_name_once() -> void:
	var folder := scratch("exporter-manifest")
	var model = Vectors.load_json(Vectors.ROOT.path_join("manifest/starfall.model.json"))
	var first := Exporter.write("manifest", model, folder)
	equal(first, {"ok": true, "path": folder.path_join("shipcheck.manifest.json"), "problems": []}, "written")
	var second := Exporter.write("manifest", model, folder)
	equal(second["problems"], [{"code": "exporter.file_exists", "name": "shipcheck.manifest.json"}], "never overwritten")


func test_every_vector_model_encodes_to_its_expected_file() -> void:
	for vector in Vectors.index()["vectors"]:
		if vector["compare"] != "bytes":
			continue
		var model = Vectors.load_json(Vectors.ROOT.path_join(vector["model"]))
		var result := Exporter.encode(vector["format"], model)
		check(result["ok"], vector["model"] + " encodes")
		equal(result["bytes"], read_bytes(Vectors.ROOT.path_join(vector["expected"])), vector["model"] + " bytes")
