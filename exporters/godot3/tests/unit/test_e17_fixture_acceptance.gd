extends "res://tests/case.gd"
## E17 acceptance (AGENTS.md row E17, docs/exporters.md 6.1, 8, 12), in given/when/then form: the Godot 3 fixture
## game's exports (tools/fixture.sh, run in a fresh process as `make -C exporters fixture-godot3` does) and the plugin
## package (tools/package.gd). The fixture is generated twice per run of this file: once to check, once for determinism.

const Formats = preload("res://addons/shipcheck/core/formats.gd")
const Hash = preload("res://addons/shipcheck/core/hash.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Packager = preload("res://tools/packager.gd")
const Vectors = preload("res://tests/support/vectors.gd")
const Version = preload("res://addons/shipcheck/core/version.gd")
const ZipRead = preload("res://tests/support/zip_read.gd")
const Zipper = preload("res://tools/zipper.gd")

const GODOT3 = "/repo/exporters/godot3"
const REFERENCE = "/repo/exporters/godot"
const CONFORMANCE = "/repo/exporters/conformance"
const MODULES = ["build_integrity", "performance_budget", "session_stability", "input_sequence", "audio_cues", "ui_contrast", "layout_stress"]
const DOCS = {"build_integrity": "manifest.md", "performance_budget": "performance-budget.md", "session_stability": "session-stability.md",
		"input_sequence": "input-sequence.md", "audio_cues": "audio-cues.md", "ui_contrast": "ui-contrast.md", "layout_stress": "layout-stress.md"}
const KEYS = ["elementId", "viewportWidthPx", "outsideViewportPermille", "clippedPermille", "overlapPermille", "widthPx", "heightPx"]

var _first := {}


func _json(path: String):
	return Model.from_json(read_text(path))["value"]


func _generate(name: String) -> Dictionary:
	var dest := scratch(name)
	var output := []
	var code := OS.execute("sh", [GODOT3 + "/tools/fixture.sh", dest], true, output, true)
	return {"code": code, "dest": dest, "output": PoolStringArray(output).join("\n")}


func _fixture() -> Dictionary:
	if _first.empty():
		_first = _generate("e17-fixture-a")
	return _first


func _expectations() -> Dictionary:
	return _json(GODOT3 + "/fixture-project/expectations.json")


func _tree_hashes(folder: String) -> String:
	var output := []
	OS.execute("sh", ["-c", "cd '%s' && find . -type f | sort | xargs sha256sum" % folder], true, output, true)
	return PoolStringArray(output).join("\n")


func _path_less(x, y) -> bool:
	return x["path"] < y["path"]


func _merge(a: Dictionary, b: Dictionary) -> Dictionary:
	var out := a.duplicate()
	for key in b:
		out[key] = b[key]
	return out


func test_given_the_fixture_game_when_generated_then_every_module_has_valid_signed_files_and_no_path() -> void:
	var made := _fixture()
	equal(made["code"], 0, "fixture.sh exits 0: " + tail(str(made["output"]), 600))
	var expected := _expectations()
	equal(expected["modules"].keys(), MODULES, "the seven areas, in this order")
	equal(read_text(made["dest"].plus_file("expectations.json")), read_text(GODOT3 + "/fixture-project/expectations.json"), "the expectations travel with the files")
	for id in MODULES:
		var module: Dictionary = expected["modules"][id]
		var folder: String = made["dest"].plus_file(module["folder"])
		for file in module["files"]:
			var path := folder.plus_file(file)
			check(file_exists(path), "%s exists" % path.get_file())
			var text := read_text(path)
			var model = _json(path)
			var plain: Dictionary = Vectors.document_to_model(id, text)
			var script = Formats.script("manifest" if id == "build_integrity" else id)
			equal(script.validate(plain), [], file + " validates")
			equal(model["x-exporter"], "shipcheck-godot " + Version.VERSION, file + " is signed")
			for word in ["/tmp", "/repo", "/home", "/dist", "C:\\"]:
				check(not has(text, word), "%s holds no path (%s)" % [file, word])
		if id != "build_integrity":
			var found := names(folder)
			found.sort()
			equal(found, module["files"], id + " holds exactly its files")


func test_given_the_godot3_expectations_when_compared_with_the_48_ones_then_only_the_ui_basis_differs() -> void:
	# The modules the two engines write from the same conformance models must expect exactly what the 4.8 fixture does.
	var mine := _expectations()
	var reference: Dictionary = _json(REFERENCE + "/fixture-project/expectations.json")
	for id in ["build_integrity", "performance_budget", "session_stability", "input_sequence", "audio_cues"]:
		equal(mine["modules"][id], reference["modules"][id], id + " expects the same as the 4.8 fixture")
	equal(mine["modules"]["ui_contrast"]["findings"], reference["modules"]["ui_contrast"]["findings"], "the contrast findings are the same codes, severities and numbers")
	for key in ["format", "version", "fixture", "about"]:
		equal(mine[key], reference[key], key + " is the 4.8 text")


func test_given_the_runtime_files_when_compared_then_they_are_the_section_8_2_broken_samples_byte_for_byte() -> void:
	var out: String = _fixture()["dest"]
	var signature := "shipcheck-godot " + Version.VERSION
	var pairs := [["performance_budget/session-001.perf-capture.json", "performance-budget/broken.expected.json"],
			["session_stability/session-001.session-stability.json", "session-stability/broken.expected.json"],
			["input_sequence/session-a-001.input-sequence.json", "input-sequence/a.expected.json"],
			["input_sequence/session-b-001.input-sequence.json", "input-sequence/b.expected.json"],
			["audio_cues/session-001.audio-cues.json", "audio-cues/broken.expected.json"]]
	for pair in pairs:
		var written := read_text(out.plus_file(pair[0])).replace("\"x-exporter\": \"%s\",\n" % signature, "")
		equal(written, read_text(CONFORMANCE.plus_file(pair[1])), pair[0] + " is the sample but for the signature")
	var manifest: Dictionary = _json(out.plus_file("build_integrity/shipcheck.manifest.json"))
	manifest.erase("x-exporter")
	var sample_manifest: Dictionary = _json(CONFORMANCE + "/manifest/starfall.expected.json")
	for doc in [manifest, sample_manifest]:
		doc["files"].sort_custom(self, "_path_less")
	equal(manifest, sample_manifest, "the manifest is the docs/manifest.md 8.2 manifest as parsed content")


func test_given_the_contrast_export_when_read_then_it_is_the_section_8_4_sample_but_for_the_bitmap_font_sizes() -> void:
	# The default font of Godot 3 is a 14 px bitmap font, so the sizes differ from the 4.8 sample (16, 18, 24, 32): large text
	# is a node scaled by 2 (28 px). Everything else, the colours, the kinds, the weights and the ids, is the sample.
	var out: String = _fixture()["dest"]
	var contrast: Dictionary = _json(out.plus_file("ui_contrast/fixture-default-001.ui-contrast.json"))
	var sample: Dictionary = _json(CONFORMANCE + "/ui-contrast/broken.expected.json")
	var sizes := {}
	var shown: Array = contrast["screens"].slice(0, 2)
	for screen in shown:
		for element in screen["elements"]:
			if element.has("sizePx"):
				sizes[element["id"]] = element["sizePx"]
				element.erase("sizePx")
	for screen in sample["screens"]:
		for element in screen["elements"]:
			element.erase("sizePx")
	equal(shown, sample["screens"], "three screens are the docs/ui-contrast.md 8.4 export element for element, sizes apart")
	equal(sizes, {"title": 28, "error_text": 14, "danger_label": 14, "label_hint": 14, "label_ok": 14, "caption_large": 28}, "the sizes the bitmap font gives")
	equal(contrast["screens"][3], {"id": "stress", "elements": [{"id": "overflow_title", "kind": "exempt"}]}, "the fourth only adds one exempt element")
	equal(contrast["export"]["name"], sample["export"]["name"], "the export name")


func test_given_the_layout_export_when_the_rules_are_worked_then_the_expected_findings_follow() -> void:
	# The rules of docs/layout-stress.md 4.2 to 4.7 in integers, applied to the boxes of the file, against the
	# expectations written by hand: a drift of the scenes or a slip in the expectations shows here.
	var out: String = _fixture()["dest"]
	var export: Dictionary = _json(out.plus_file("layout_stress/fixture-001.layout-stress.json"))
	var layouts: Array = export["layouts"]
	var wanted_file: Dictionary = _expectations()["modules"]["layout_stress"]["file"]
	equal(layouts.size(), wanted_file["layouts"], "the layouts")
	var elements := 0
	var found := []
	for layout in layouts:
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
				var pm := int(clamp(1000 * (area - inside) / area, 1, 999))
				found.append(["element_outside_viewport", "high" if high and pm >= 500 else "medium", _merge(base, {"outsideViewportPermille": pm})])
			if clip != null:
				var in_clip := _overlap(box, clip)
				if in_clip < area:
					var pc := int(clamp(1000 * (area - in_clip) / area, 1, 1000))
					found.append(["element_clipped", "high" if high and pc >= 500 else "medium", _merge(base, {"clippedPermille": pc})])
			if e["interactive"]:
				var m := _min(e["w"], e["h"])
				if m < 24:
					found.append(["target_too_small", "high" if 2 * m < 24 else "medium", _merge(base, {"widthPx": e["w"], "heightPx": e["h"], "requiredPx": 24})])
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
				var smaller := _min(a[2] * a[3], b[2] * b[3])
				if cut > 0 and 10 * cut >= smaller:
					var base := {"screenId": layout["screen"], "viewportWidthPx": w, "viewportHeightPx": h}
					if cut == smaller and a[2] * a[3] != b[2] * b[3]:
						found.append(["interactive_covered", "high", base])
					else:
						found.append(["interactive_overlap", "medium", _merge(base, {"elementId": ids[i], "otherElementId": ids[j], "overlapPermille": 1000 * cut / smaller})])
	equal(elements, wanted_file["elements"], "the elements")
	var wanted := []
	for finding in _expectations()["modules"]["layout_stress"]["findings"]:
		wanted.append(finding["code"].trim_prefix("layout_stress.") + "|" + finding["severity"] + "|" + _key(finding["params"]))
	var got := []
	for f in found:
		got.append(f[0] + "|" + f[1] + "|" + _key(f[2]))
	wanted.sort()
	got.sort()
	equal(got, wanted, "the findings worked from the boxes are the expected ones")


func _key(params: Dictionary) -> String:
	var parts := PoolStringArray()
	for name in KEYS:
		if params.has(name):
			parts.append("%s=%s" % [name, str(params[name])])
	return parts.join(",")


func _min(a: int, b: int) -> int:
	return a if a < b else b


func _overlap(a: Array, b: Array) -> int:
	var w := _min(a[0] + a[2], b[0] + b[2]) - int(max(a[0], b[0]))
	var h := _min(a[1] + a[3], b[1] + b[3]) - int(max(a[1], b[1]))
	return w * h if w > 0 and h > 0 else 0


func _clip_box(a: Array, b: Array) -> Array:
	var x := int(max(a[0], b[0]))
	var y := int(max(a[1], b[1]))
	return [x, y, int(max(0, _min(a[0] + a[2], b[0] + b[2]) - x)), int(max(0, _min(a[1] + a[3], b[1] + b[3]) - y))]


func test_given_the_expectations_when_read_then_codes_are_the_documents_and_the_tampered_build_matches() -> void:
	var made := _fixture()
	var expected := _expectations()
	for id in MODULES:
		var module: Dictionary = expected["modules"][id]
		var doc := read_text("/repo/docs/" + DOCS[id])
		var all: Array = module["findings"] if module.has("findings") else module["tampered"]["findings"]
		check(not all.empty(), id + " has defects")
		for finding in all:
			check(finding["code"].begins_with(id + "."), "%s has the module prefix" % finding["code"])
			check(has(doc, "`" + finding["code"] + "`"), "%s is a code of %s" % [finding["code"], DOCS[id]])
			check(["low", "medium", "high", "critical"].has(finding["severity"]), "a severity")
			check(module["files"].has(finding["path"]) or id == "build_integrity", "the path is a file of the module")
	# The tampered build: apply the steps to a copy and check what the findings say.
	var copy := scratch("e17-tamper")
	OS.execute("cp", ["-R", made["dest"].plus_file("build_integrity/."), copy])
	for step in expected["modules"]["build_integrity"]["tampered"]["steps"]:
		var path: String = copy.plus_file(step["path"])
		if step["op"] == "delete":
			check(file_exists(path), "a file to delete: " + step["path"])
			remove_file(path)
		else:
			make_dirs(path.get_base_dir())
			write_text(path, step["text"])
	var manifest: Dictionary = _json(copy.plus_file("shipcheck.manifest.json"))
	var listed := {}
	for entry in manifest["files"]:
		listed[entry["path"]] = entry
	for finding in expected["modules"]["build_integrity"]["tampered"]["findings"]:
		var p: String = finding["path"]
		var params: Dictionary = finding["params"]
		match finding["code"]:
			"build_integrity.file_missing":
				check(listed.has(p) and not file_exists(copy.plus_file(p)), p + " is listed and gone")
			"build_integrity.file_size_mismatch":
				equal([listed[p]["size"], read_bytes(copy.plus_file(p)).size()], [params["expectedBytes"], params["actualBytes"]], p + " sizes")
			"build_integrity.file_hash_mismatch":
				equal([listed[p]["sha256"], Hash.bytes_sha256(read_bytes(copy.plus_file(p)))], [params["expectedSha256"], params["actualSha256"]], p + " hashes")
			"build_integrity.unexpected_file":
				check(file_exists(copy.plus_file(p)) and not listed.has(p), p + " is on disk and not listed")
			"build_integrity.file_case_mismatch":
				check(file_exists(copy.plus_file(params["foundPath"])), "the file with the other case exists")


func test_given_two_runs_when_the_fixture_is_generated_then_every_byte_is_the_same() -> void:
	var a := _fixture()
	var b := _generate("e17-fixture-b")
	equal(b["code"], 0, "second run exits 0")
	var first := _tree_hashes(a["dest"])
	check(first.length() > 500, "there are files to compare")
	equal(_tree_hashes(b["dest"]), first, "same files, same bytes")


func test_given_the_zip_writer_when_used_then_it_is_a_valid_deterministic_archive() -> void:
	equal(Zipper.crc32("123456789".to_utf8()), 0xCBF43926, "the CRC-32 check value")
	var entries := [{"name": "b/two.txt", "bytes": "two".to_utf8()}, {"name": "a.txt", "bytes": "one".to_utf8()}, {"name": "empty.txt", "bytes": PoolByteArray()}]
	var made := Zipper.build(entries)
	check(made["ok"], "built")
	equal(Zipper.build(entries.duplicate())["bytes"], made["bytes"], "the same bytes twice")
	equal(Zipper.build([entries[2], entries[1], entries[0]])["bytes"], made["bytes"], "the order of the input does not matter")
	var read := ZipRead.read(made["bytes"])
	check(read["ok"], "the independent reader opens it: " + str(read["error"]))
	equal(read["order"], ["a.txt", "b/two.txt", "empty.txt"], "sorted names")
	equal(read["files"]["b/two.txt"].get_string_from_utf8(), "two", "content")
	equal(read["files"]["empty.txt"].size(), 0, "an empty file")
	var bytes: PoolByteArray = made["bytes"]
	equal([bytes[10], bytes[11], bytes[12], bytes[13]], [0, 0, 33, 0], "the fixed DOS time and date of 1980-01-01")
	for bad in ["", "/abs", "../up", "a\\b", "dir/"]:
		check(not Zipper.build([{"name": bad, "bytes": PoolByteArray()}])["ok"], "refused: " + bad)
	check(not Zipper.build([{"name": "x", "bytes": PoolByteArray()}, {"name": "x", "bytes": PoolByteArray()}])["ok"], "a repeated name is refused")
	var damaged := PoolByteArray(bytes)
	damaged[40] = damaged[40] ^ 1
	check(not ZipRead.read(damaged)["ok"], "the reader notices a changed byte (CRC-32)")


func test_given_the_same_entries_when_zipped_by_the_two_engines_then_the_archives_are_identical() -> void:
	# The 4.8 writer is not run here (a 4.x script does not load in Godot 3); the 278 bytes of a fixed archive were produced by it
	# and are pinned: the same name, bytes, order, time, mode and header give the same SHA-256.
	var made := Zipper.build([{"name": "addons/shipcheck/a.txt", "bytes": "one\n".to_utf8()}, {"name": "addons/shipcheck/b/two.txt", "bytes": "two\n".to_utf8()}])
	equal(Hash.bytes_sha256(made["bytes"]), "94028fcfea8ad86e3be29c232c9cd32f35e42a2890cf19375d6b903a04a9ffec", "the pinned archive")


func _package(version: String, out: String, addon: String = GODOT3 + "/addons/shipcheck") -> Dictionary:
	var tool := scratch("e17-tool")
	OS.execute("cp", ["-R", GODOT3 + "/tools", tool.plus_file("tools")])
	write_text(tool.plus_file("project.godot"), "config_version=4\n")
	var output := []
	var code := OS.execute(OS.get_executable_path(), ["--path", tool, "--script", "res://tools/package.gd", "--", "--version=" + version, "--out=" + out,
			"--addon=" + addon, "--license=/repo/LICENSE", "--notice=" + GODOT3 + "/NOTICE.txt", "--readme=" + GODOT3 + "/README.md"], true, output, true)
	return {"code": code, "output": PoolStringArray(output).join("\n")}


func test_given_the_plugin_when_packaged_then_the_zip_holds_only_the_addon_and_is_deterministic() -> void:
	equal(read_text("/repo/VERSION").strip_edges(), Version.VERSION, "VERSION and core/version.gd agree (make version was run)")
	var out := scratch("e17-pack-a")
	var run := _package(Version.VERSION, out)
	equal(run["code"], 0, "package exits 0: " + tail(str(run["output"]), 400))
	var path := out.plus_file("shipcheck-godot3-%s.zip" % Version.VERSION)
	check(file_exists(path), "the zip is named after the version")
	var read := ZipRead.read(read_bytes(path))
	check(read["ok"], "the independent reader opens it: " + str(read["error"]))
	var expected := {}
	_collect(GODOT3 + "/addons/shipcheck", "addons/shipcheck", expected)
	expected["addons/shipcheck/LICENSE"] = "/repo/LICENSE"
	expected["addons/shipcheck/NOTICE.txt"] = GODOT3 + "/NOTICE.txt"
	expected["addons/shipcheck/README.md"] = GODOT3 + "/README.md"
	var listed: Array = read["order"]
	var want := expected.keys()
	want.sort()
	equal(listed, want, "exactly the plugin folder, the licence, the notice and the README")
	for name in listed:
		check(name.begins_with("addons/shipcheck/"), name + " is below addons/shipcheck")
		for stray in ["tests/", "fixture", "conformance", "tools/", ".godot", "dist/"]:
			check(not has(name, stray), "%s is not shipped" % name)
		if expected.has(name):
			equal(read["files"][name], read_bytes(expected[name]), name + " has the bytes of its source")
	check(listed.has("addons/shipcheck/plugin.cfg") and listed.has("addons/shipcheck/editor/plugin.gd"), "the plugin descriptor and its script are in it")
	var again := scratch("e17-pack-b")
	equal(_package(Version.VERSION, again)["code"], 0, "second package exits 0")
	equal(read_bytes(again.plus_file(path.get_file())), read_bytes(path), "the same bytes every time")


func _collect(folder: String, prefix: String, into: Dictionary) -> void:
	for name in names(folder):
		into[prefix + "/" + name] = folder.plus_file(name)
	for name in folders(folder):
		_collect(folder.plus_file(name), prefix + "/" + name, into)


func test_given_a_version_that_differs_from_the_plugin_when_packaged_then_it_refuses_and_writes_nothing() -> void:
	# The release asks for the tag's version: a plugin without `make version` applied must never ship.
	var out := scratch("e17-pack-mismatch")
	var run := _package("9.9.9.9", out)
	equal(run["code"], 1, "exit 1")
	check(has(str(run["output"]), "run make version"), "the reason is said: " + tail(str(run["output"]), 300))
	equal(names(out), [], "no zip is written")
	run = _package("1.2.3", out)
	equal(run["code"], 1, "a version of three parts is refused")
	# A plugin.cfg that disagrees with version.gd is refused too.
	var addon := scratch("e17-addon").plus_file("shipcheck")
	OS.execute("cp", ["-R", GODOT3 + "/addons/shipcheck", addon])
	var cfg := read_text(addon.plus_file("plugin.cfg")).replace("version=\"%s\"" % Version.VERSION, "version=\"0.0.0.1\"")
	write_text(addon.plus_file("plugin.cfg"), cfg)
	run = _package(Version.VERSION, out, addon)
	equal(run["code"], 1, "plugin.cfg out of step is refused")
	equal(names(out), [], "still no zip")
	equal(_package(Version.VERSION, out)["code"] == 0 and names(out).size() == 1, true, "the right version writes it")


func test_given_a_wrong_argument_when_packaging_then_it_exits_2() -> void:
	var tool := scratch("e17-tool-args")
	OS.execute("cp", ["-R", GODOT3 + "/tools", tool.plus_file("tools")])
	write_text(tool.plus_file("project.godot"), "config_version=4\n")
	var output := []
	var code := OS.execute(OS.get_executable_path(), ["--path", tool, "--script", "res://tools/package.gd", "--", "--nope=1"], true, output, true)
	equal(code, 2, "an unknown argument")
	code = OS.execute(OS.get_executable_path(), ["--path", tool, "--script", "res://tools/package.gd", "--", "--version=" + Version.VERSION], true, output, true)
	equal(code, 2, "a missing argument")


func test_given_a_stray_file_in_the_plugin_when_packaged_then_it_is_refused_not_skipped() -> void:
	var addon := scratch("e17-stray").plus_file("shipcheck")
	OS.execute("cp", ["-R", GODOT3 + "/addons/shipcheck", addon])
	write_text(addon.plus_file("core/backup.bin"), "x")
	var made := Packager.archive(addon, {})
	check(not made["ok"] and has(str(made["error"]), "backup.bin"), "a binary is refused: " + str(made["error"]))
	remove_file(addon.plus_file("core/backup.bin"))
	make_dirs(addon.plus_file(".godot"))
	made = Packager.archive(addon, {})
	check(not made["ok"] and has(str(made["error"]), ".godot"), "a hidden folder is refused")
	check(not Packager.archive(addon, {"X": "/nonexistent"})["ok"], "a missing extra is refused")


func test_given_a_link_to_a_folder_in_the_plugin_when_packaged_then_it_is_refused() -> void:
	# A link under addons/shipcheck would ship what it points at, maybe outside the plugin: refused, never followed.
	var base := scratch("e17-linked")
	var addon := base.plus_file("shipcheck")
	OS.execute("cp", ["-R", GODOT3 + "/addons/shipcheck", addon])
	make_dirs(base.plus_file("elsewhere"))
	write_text(base.plus_file("elsewhere/foreign.gd"), "extends Node\n")
	OS.execute("ln", ["-s", base.plus_file("elsewhere"), addon.plus_file("core/linked")])
	var made := Packager.archive(addon, {})
	check(not made["ok"] and has(str(made["error"]), "a link is not shipped: core/linked"), "a link to a folder outside is refused: " + str(made["error"]))
	OS.execute("rm", ["-f", addon.plus_file("core/linked")])
	OS.execute("ln", ["-s", addon.plus_file("core/build"), addon.plus_file("core/capture/alias")])
	made = Packager.archive(addon, {})
	check(not made["ok"] and has(str(made["error"]), "a link is not shipped: core/capture/alias"), "so is a link to another folder inside it: " + str(made["error"]))
