extends "res://tests/case.gd"
## E7 acceptance (AGENTS.md row E7, docs/exporters.md 6.1, 8, 11), in given/when/then form: the fixture game's
## exports (tools/fixture.sh, run in a fresh process as `make -C exporters fixture` does) and the plugin package
## (tools/package.gd). The fixture is generated twice per run of this file: once to check, once for determinism.

const Formats = preload("res://addons/shipcheck/core/formats.gd")
const Hash = preload("res://addons/shipcheck/core/hash.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Packager = preload("res://tools/packager.gd")
const Vectors = preload("res://tests/support/vectors.gd")
const Version = preload("res://addons/shipcheck/core/version.gd")
const Zipper = preload("res://tools/zipper.gd")

const GODOT := "/repo/exporters/godot"
const CONFORMANCE := "/repo/exporters/conformance"
const MODULES := ["build_integrity", "performance_budget", "session_stability", "input_sequence", "audio_cues", "ui_contrast", "layout_stress"]
const DOCS := {"build_integrity": "manifest.md", "performance_budget": "performance-budget.md", "session_stability": "session-stability.md",
		"input_sequence": "input-sequence.md", "audio_cues": "audio-cues.md", "ui_contrast": "ui-contrast.md", "layout_stress": "layout-stress.md"}

var _first := {}


func _json(path: String):
	return Model.from_json(read_text(path))["value"]


func _generate(name: String) -> Dictionary:
	var dest := scratch(name)
	var output := []
	var code := OS.execute("sh", [GODOT + "/tools/fixture.sh", dest], output, true)
	return {"code": code, "dest": dest, "output": "\n".join(output)}


func _fixture() -> Dictionary:
	if _first.is_empty():
		_first = _generate("e7-fixture-a")
	return _first


func _expectations() -> Dictionary:
	return _json(GODOT + "/fixture-project/expectations.json")


func _signed(text: String) -> String:
	return text.replace("\"x-exporter\": \"shipcheck-godot %s\",\n" % Version.VERSION, "")


func _tree_hashes(folder: String) -> String:
	var output := []
	OS.execute("sh", ["-c", "cd '%s' && find . -type f | sort | xargs sha256sum" % folder], output, true)
	return "\n".join(output)


func test_given_the_fixture_game_when_generated_then_every_module_has_valid_signed_files_and_no_path() -> void:
	var made := _fixture()
	equal(made["code"], 0, "fixture.sh exits 0: " + str(made["output"]).right(600))
	var expected := _expectations()
	equal(expected["modules"].keys(), MODULES, "the seven areas, in this order")
	equal(read_text(made["dest"].path_join("expectations.json")), read_text(GODOT + "/fixture-project/expectations.json"), "the expectations travel with the files")
	for id in MODULES:
		var module: Dictionary = expected["modules"][id]
		var folder: String = made["dest"].path_join(module["folder"])
		for file in module["files"]:
			var path := folder.path_join(file)
			check(FileAccess.file_exists(path), "%s exists" % path.get_file())
			var text := read_text(path)
			var model = _json(path)
			var plain: Dictionary = Vectors.document_to_model("input_sequence" if id == "input_sequence" else id, text)
			var script = Formats.script("manifest" if id == "build_integrity" else id)
			equal(script.validate(plain), [], file + " validates")
			equal(model["x-exporter"], "shipcheck-godot " + Version.VERSION, file + " is signed")
			for word in ["/tmp", "/repo", "/home", "/dist", "C:\\"]:
				check(not text.contains(word), "%s holds no path (%s)" % [file, word])
		if id != "build_integrity":
			var names := Array(DirAccess.get_files_at(folder))
			names.sort()
			equal(names, module["files"], id + " holds exactly its files")


func test_given_the_runtime_files_when_compared_then_they_are_the_section_8_2_broken_samples_byte_for_byte() -> void:
	var out: String = _fixture()["dest"]
	var pairs := [["performance_budget/session-001.perf-capture.json", "performance-budget/broken.expected.json"],
			["session_stability/session-001.session-stability.json", "session-stability/broken.expected.json"],
			["input_sequence/session-a-001.input-sequence.json", "input-sequence/a.expected.json"],
			["input_sequence/session-b-001.input-sequence.json", "input-sequence/b.expected.json"],
			["audio_cues/session-001.audio-cues.json", "audio-cues/broken.expected.json"]]
	for pair in pairs:
		equal(_signed(read_text(out.path_join(pair[0]))), read_text(CONFORMANCE.path_join(pair[1])), pair[0] + " is the sample but for the signature")
	var manifest: Dictionary = _json(out.path_join("build_integrity/shipcheck.manifest.json"))
	manifest.erase("x-exporter")
	var sample_manifest: Dictionary = _json(CONFORMANCE + "/manifest/starfall.expected.json")
	for doc in [manifest, sample_manifest]:
		doc["files"].sort_custom(func(x, y): return x["path"] < y["path"])
	equal(manifest, sample_manifest, "the manifest is the docs/manifest.md 8.2 manifest as parsed content")
	var contrast: Dictionary = _json(out.path_join("ui_contrast/fixture-default-001.ui-contrast.json"))
	var sample: Dictionary = _json(CONFORMANCE + "/ui-contrast/broken.expected.json")
	equal(contrast["screens"].slice(0, 3), sample["screens"], "three screens are the docs/ui-contrast.md 8.4 export element for element")
	equal(contrast["screens"][3], {"id": "stress", "elements": [{"id": "overflow_title", "kind": "exempt"}]}, "the fourth only adds one exempt element")


func test_given_the_layout_export_when_the_rules_are_worked_then_the_expected_findings_follow() -> void:
	# The rules of docs/layout-stress.md 4.2 to 4.7 in integers, applied to the boxes of the file, against the
	# expectations written by hand: a drift of the scenes or a slip in the expectations shows here.
	var out: String = _fixture()["dest"]
	var export: Dictionary = _json(out.path_join("layout_stress/fixture-001.layout-stress.json"))
	equal(export["layouts"].size(), 8, "eight layouts")
	var elements := 0
	var found := []
	for layout in export["layouts"]:
		var w: int = layout["viewport"]["width"]
		var h: int = layout["viewport"]["height"]
		elements += layout["elements"].size()
		var items: Array = layout["elements"]
		var visible := {}
		for e in items:
			if e["kind"] == "decor" or (e["kind"] == "container" and not e["interactive"]):
				continue
			var box := [e["x"], e["y"], e["w"], e["h"]]
			var area: int = e["w"] * e["h"]
			var inside := _overlap(box, [0, 0, w, h])
			var high: bool = e["interactive"]
			var base := {"screenId": layout["screen"], "elementId": e["id"], "viewportWidthPx": w, "viewportHeightPx": h}
			var clip = null
			if e.has("parent"):
				for p in items:
					if p["id"] == e["parent"] and p.has("clip"):
						clip = [p["clip"]["x"], p["clip"]["y"], p["clip"]["w"], p["clip"]["h"]]
			if inside == 0:
				found.append(["element_offscreen", "high" if high else "medium", base])
			elif inside < area:
				var pm := clampi(1000 * (area - inside) / area, 1, 999)
				found.append(["element_outside_viewport", "high" if high and pm >= 500 else "medium", base.merged({"outsideViewportPermille": pm})])
			if clip != null:
				var in_clip := _overlap(box, clip)
				if in_clip < area:
					var pc := clampi(1000 * (area - in_clip) / area, 1, 1000)
					found.append(["element_clipped", "high" if high and pc >= 500 else "medium", base.merged({"clippedPermille": pc})])
			if e["interactive"]:
				var m := mini(e["w"], e["h"])
				if m < 24:
					found.append(["target_too_small", "high" if 2 * m < 24 else "medium", base.merged({"widthPx": e["w"], "heightPx": e["h"], "requiredPx": 24})])
				if inside > 0 and (clip == null or _overlap(box, clip) > 0):
					visible[e["id"]] = _clip_box(_clip_box(box, [0, 0, w, h]), clip if clip != null else [-100000, -100000, 300000, 300000])
			if e.get("textOverflow", false):
				found.append(["text_overflow", "high" if high else "medium", base])
		var ids: Array = visible.keys()
		for i in ids.size():
			for j in range(i + 1, ids.size()):
				var a: Array = visible[ids[i]]
				var b: Array = visible[ids[j]]
				var cut := _overlap(a, b)
				var smaller := mini(a[2] * a[3], b[2] * b[3])
				if cut > 0 and 10 * cut >= smaller:
					var base := {"screenId": layout["screen"], "viewportWidthPx": w, "viewportHeightPx": h}
					if cut == smaller and a[2] * a[3] != b[2] * b[3]:
						found.append(["interactive_covered", "high", base])
					else:
						found.append(["interactive_overlap", "medium", base.merged({"elementId": ids[i], "otherElementId": ids[j], "overlapPermille": 1000 * cut / smaller})])
	equal(elements, 30, "thirty elements")
	var wanted := []
	for finding in _expectations()["modules"]["layout_stress"]["findings"]:
		wanted.append(finding["code"].trim_prefix("layout_stress.") + "|" + finding["severity"] + "|" + _key(finding["params"], ["elementId", "viewportWidthPx", "outsideViewportPermille", "clippedPermille", "overlapPermille", "widthPx", "heightPx"]))
	var got := []
	for f in found:
		got.append(f[0] + "|" + f[1] + "|" + _key(f[2], ["elementId", "viewportWidthPx", "outsideViewportPermille", "clippedPermille", "overlapPermille", "widthPx", "heightPx"]))
	wanted.sort()
	got.sort()
	equal(got, wanted, "the findings worked from the boxes are the expected ones")


func _key(params: Dictionary, names: Array) -> String:
	var parts := PackedStringArray()
	for name in names:
		if params.has(name):
			parts.append("%s=%s" % [name, str(params[name])])
	return ",".join(parts)


func _overlap(a: Array, b: Array) -> int:
	var w := mini(a[0] + a[2], b[0] + b[2]) - maxi(a[0], b[0])
	var h := mini(a[1] + a[3], b[1] + b[3]) - maxi(a[1], b[1])
	return w * h if w > 0 and h > 0 else 0


func _clip_box(a: Array, b: Array) -> Array:
	var x := maxi(a[0], b[0])
	var y := maxi(a[1], b[1])
	return [x, y, maxi(0, mini(a[0] + a[2], b[0] + b[2]) - x), maxi(0, mini(a[1] + a[3], b[1] + b[3]) - y)]


func test_given_the_expectations_when_read_then_codes_are_the_documents_and_the_tampered_build_matches() -> void:
	var made := _fixture()
	var expected := _expectations()
	for id in MODULES:
		var module: Dictionary = expected["modules"][id]
		var doc := read_text("/repo/docs/" + DOCS[id])
		var all: Array = module["findings"] if module.has("findings") else module["tampered"]["findings"]
		check(not all.is_empty(), id + " has defects")
		for finding in all:
			check(finding["code"].begins_with(id + "."), "%s has the module prefix" % finding["code"])
			check(doc.contains("`" + finding["code"] + "`"), "%s is a code of %s" % [finding["code"], DOCS[id]])
			check(["low", "medium", "high", "critical"].has(finding["severity"]), "a severity")
			check(module["files"].has(finding["path"]) or id == "build_integrity", "the path is a file of the module")
	# The tampered build: apply the steps to a copy and check what the findings say.
	var copy := scratch("e7-tamper")
	OS.execute("cp", ["-R", made["dest"].path_join("build_integrity/."), copy])
	for step in expected["modules"]["build_integrity"]["tampered"]["steps"]:
		var path: String = copy.path_join(step["path"])
		if step["op"] == "delete":
			check(FileAccess.file_exists(path), "a file to delete: " + step["path"])
			DirAccess.remove_absolute(path)
		else:
			DirAccess.make_dir_recursive_absolute(path.get_base_dir())
			var file := FileAccess.open(path, FileAccess.WRITE)
			file.store_string(step["text"])
			file.close()
	var manifest: Dictionary = _json(copy.path_join("shipcheck.manifest.json"))
	var listed := {}
	for entry in manifest["files"]:
		listed[entry["path"]] = entry
	for finding in expected["modules"]["build_integrity"]["tampered"]["findings"]:
		var p: String = finding["path"]
		var params: Dictionary = finding["params"]
		match finding["code"]:
			"build_integrity.file_missing":
				check(listed.has(p) and not FileAccess.file_exists(copy.path_join(p)), p + " is listed and gone")
			"build_integrity.file_size_mismatch":
				equal([listed[p]["size"], FileAccess.get_file_as_bytes(copy.path_join(p)).size()], [params["expectedBytes"], params["actualBytes"]], p + " sizes")
			"build_integrity.file_hash_mismatch":
				equal([listed[p]["sha256"], Hash.bytes_sha256(FileAccess.get_file_as_bytes(copy.path_join(p)))], [params["expectedSha256"], params["actualSha256"]], p + " hashes")
			"build_integrity.unexpected_file":
				check(FileAccess.file_exists(copy.path_join(p)) and not listed.has(p), p + " is on disk and not listed")
			"build_integrity.file_case_mismatch":
				check(FileAccess.file_exists(copy.path_join(params["foundPath"])), "the file with the other case exists")


func test_given_two_runs_when_the_fixture_is_generated_then_every_byte_is_the_same() -> void:
	var a := _fixture()
	var b := _generate("e7-fixture-b")
	equal(b["code"], 0, "second run exits 0")
	var first := _tree_hashes(a["dest"])
	check(first.length() > 500, "there are files to compare")
	equal(_tree_hashes(b["dest"]), first, "same files, same bytes")


func test_given_the_zip_writer_when_used_then_it_is_a_valid_deterministic_archive() -> void:
	equal(Zipper.crc32("123456789".to_utf8_buffer()), 0xCBF43926, "the CRC-32 check value")
	var entries := [{"name": "b/two.txt", "bytes": "two".to_utf8_buffer()}, {"name": "a.txt", "bytes": "one".to_utf8_buffer()}]
	var made := Zipper.build(entries)
	check(made["ok"], "built")
	equal(Zipper.build(entries.duplicate())["bytes"], made["bytes"], "the same bytes twice")
	equal(Zipper.build([entries[1], entries[0]])["bytes"], made["bytes"], "the order of the input does not matter")
	var path := scratch("e7-zip").path_join("t.zip")
	var file := FileAccess.open(path, FileAccess.WRITE)
	file.store_buffer(made["bytes"])
	file.close()
	var reader := ZIPReader.new()
	equal(reader.open(path), OK, "Godot's own reader opens it")
	equal(Array(reader.get_files()), ["a.txt", "b/two.txt"], "sorted names")
	equal(reader.read_file("b/two.txt").get_string_from_utf8(), "two", "content")
	reader.close()
	var bytes: PackedByteArray = made["bytes"]
	equal([bytes[10], bytes[11], bytes[12], bytes[13]], [0, 0, 33, 0], "the fixed DOS time and date of 1980-01-01")
	for bad in ["", "/abs", "../up", "a\\b", "dir/"]:
		check(not Zipper.build([{"name": bad, "bytes": PackedByteArray()}])["ok"], "refused: " + bad)
	check(not Zipper.build([{"name": "x", "bytes": PackedByteArray()}, {"name": "x", "bytes": PackedByteArray()}])["ok"], "a repeated name is refused")


func _package(version: String, out: String, addon: String = GODOT + "/addons/shipcheck") -> Dictionary:
	var tool := scratch("e7-tool")
	OS.execute("cp", ["-R", GODOT + "/tools", tool.path_join("tools")])
	var f := FileAccess.open(tool.path_join("project.godot"), FileAccess.WRITE)
	f.store_string("config_version=5\n")
	f.close()
	var output := []
	var code := OS.execute(OS.get_executable_path(), ["--headless", "--path", tool, "--script", "res://tools/package.gd", "--", "--version=" + version, "--out=" + out,
			"--addon=" + addon, "--license=/repo/LICENSE", "--notice=" + GODOT + "/NOTICE.txt", "--readme=" + GODOT + "/README.md"], output, true)
	return {"code": code, "output": "\n".join(output)}


func test_given_the_plugin_when_packaged_then_the_zip_holds_only_the_addon_and_is_deterministic() -> void:
	equal(read_text("/repo/VERSION").strip_edges(), Version.VERSION, "VERSION and core/version.gd agree (make version was run)")
	var out := scratch("e7-pack-a")
	var run := _package(Version.VERSION, out)
	equal(run["code"], 0, "package exits 0: " + str(run["output"]).right(400))
	var path := out.path_join("shipcheck-godot-%s.zip" % Version.VERSION)
	check(FileAccess.file_exists(path), "the zip is named after the version")
	var reader := ZIPReader.new()
	equal(reader.open(path), OK, "opens")
	var expected := {}
	_collect(GODOT + "/addons/shipcheck", "addons/shipcheck", expected)
	expected["addons/shipcheck/LICENSE"] = "/repo/LICENSE"
	expected["addons/shipcheck/NOTICE.txt"] = GODOT + "/NOTICE.txt"
	expected["addons/shipcheck/README.md"] = GODOT + "/README.md"
	var names := Array(reader.get_files())
	var want := expected.keys()
	want.sort()
	equal(names, want, "exactly the plugin folder, the licence, the notice and the README")
	for name in names:
		check(name.begins_with("addons/shipcheck/"), name + " is below addons/shipcheck")
		for stray in ["tests/", "fixture", "conformance", "tools/", ".godot", "dist/"]:
			check(not name.contains(stray), "%s is not shipped" % name)
		if expected.has(name):
			equal(reader.read_file(name), FileAccess.get_file_as_bytes(expected[name]), name + " has the bytes of its source")
	reader.close()
	var again := scratch("e7-pack-b")
	equal(_package(Version.VERSION, again)["code"], 0, "second package exits 0")
	equal(FileAccess.get_file_as_bytes(again.path_join(path.get_file())), FileAccess.get_file_as_bytes(path), "the same bytes every time")


func _collect(folder: String, prefix: String, into: Dictionary) -> void:
	for name in DirAccess.get_files_at(folder):
		into[prefix + "/" + name] = folder.path_join(name)
	for name in DirAccess.get_directories_at(folder):
		_collect(folder.path_join(name), prefix + "/" + name, into)


func test_given_a_version_that_differs_from_the_plugin_when_packaged_then_it_refuses_and_writes_nothing() -> void:
	# The release asks for the tag's version: a plugin without `make version` applied must never ship.
	var out := scratch("e7-pack-mismatch")
	var run := _package("9.9.9.9", out)
	equal(run["code"], 1, "exit 1")
	check(str(run["output"]).contains("run make version"), "the reason is said: " + str(run["output"]).right(300))
	equal(Array(DirAccess.get_files_at(out)), [], "no zip is written")
	run = _package("1.2.3", out)
	equal(run["code"], 1, "a version of three parts is refused")
	# A plugin.cfg that disagrees with version.gd is refused too.
	var addon := scratch("e7-addon").path_join("shipcheck")
	OS.execute("cp", ["-R", GODOT + "/addons/shipcheck", addon])
	var cfg := read_text(addon.path_join("plugin.cfg")).replace("version=\"%s\"" % Version.VERSION, "version=\"0.0.0.1\"")
	var f := FileAccess.open(addon.path_join("plugin.cfg"), FileAccess.WRITE)
	f.store_string(cfg)
	f.close()
	run = _package(Version.VERSION, out, addon)
	equal(run["code"], 1, "plugin.cfg out of step is refused")
	equal(Array(DirAccess.get_files_at(out)), [], "still no zip")


func test_given_a_stray_file_in_the_plugin_when_packaged_then_it_is_refused_not_skipped() -> void:
	var addon := scratch("e7-stray").path_join("shipcheck")
	OS.execute("cp", ["-R", GODOT + "/addons/shipcheck", addon])
	var f := FileAccess.open(addon.path_join("core/backup.bin"), FileAccess.WRITE)
	f.store_string("x")
	f.close()
	var made := Packager.archive(addon, {})
	check(not made["ok"] and str(made["error"]).contains("backup.bin"), "a binary is refused: " + str(made["error"]))
	DirAccess.remove_absolute(addon.path_join("core/backup.bin"))
	DirAccess.make_dir_recursive_absolute(addon.path_join(".godot"))
	made = Packager.archive(addon, {})
	check(not made["ok"] and str(made["error"]).contains(".godot"), "a hidden folder is refused")
	check(not Packager.archive(addon, {"X": "/nonexistent"})["ok"], "a missing extra is refused")
