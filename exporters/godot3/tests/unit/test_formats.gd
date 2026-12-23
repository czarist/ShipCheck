extends "res://tests/case.gd"
## The limits that are too large or too exact to write as conformance vectors, and the writer rules every
## format shares: the `x-exporter` label right after `formatVersion`, the one spelling of a colour.

const Formats = preload("res://addons/shipcheck/core/formats.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Vectors = preload("res://tests/support/vectors.gd")


func _path(length: int) -> String:
	return "a/" + "b".repeat(length - 2)


func test_a_manifest_path_counts_its_prefix_up_to_1024() -> void:
	var Manifest = Formats.Manifest
	equal(pairs(Manifest.validate({"files": [{"path": _path(1024)}]})), [], "1024 code points")
	equal(pairs(Manifest.validate({"files": [{"path": _path(1025)}]})), [["invalid_path", "/files/0/path"]], "1025 code points")
	equal(pairs(Manifest.validate({"files": [{"path": _path(1014)}]}, 10)), [], "a prefix of 10 and 1014")
	equal(pairs(Manifest.validate({"files": [{"path": _path(1015)}]}, 10)), [["invalid_path", "/files/0/path"]], "a prefix of 10 and 1015")
	equal(pairs(Manifest.validate({"files": [{"path": "a", "references": [_path(1015)]}], "unexpected": {"ignore": [_path(1015)]}}, 10)),
		[["invalid_path", "/unexpected/ignore/0"], ["invalid_path", "/files/0/references/0"]], "references and ignored paths too")
	equal(pairs(Manifest.validate({"files": [{"path": "星".repeat(1024)}]})), [], "code points, not bytes")


func test_a_manifest_holds_at_most_500000_references() -> void:
	var references := []
	for r in 1000:
		references.append("r/" + str(r))
	var files := []
	for f in 500:
		files.append({"path": "f" + str(f), "references": references})
	equal(pairs(Formats.Manifest.validate({"files": files})), [], "500000 references")
	files.append({"path": "last", "references": ["one"]})
	equal(pairs(Formats.Manifest.validate({"files": files})), [["too_many_items", "/files/500/references"]], "500001 references")


func test_normalized_paths() -> void:
	for good in ["a", "a/b.c", "Game_Data/level0", "a b/c", "..a/b..", "é/星"]:
		check(Formats.Manifest.normalized(good), good)
	for bad in ["", "/a", "a/", "a//b", "./a", "a/.", "a/../b", "a\\b", "a\u0001b"]:
		check(not Formats.Manifest.normalized(bad), bad)


func test_a_layout_export_holds_at_most_10000_elements() -> void:
	var elements := []
	for e in 1000:
		elements.append({"id": "d" + str(e), "kind": "decor", "interactive": false, "x": 0, "y": 0, "w": 1, "h": 1})
	var layouts := []
	for l in 10:
		layouts.append({"screen": "s" + str(l), "viewport": {"width": 1, "height": 1}, "elements": elements})
	equal(pairs(Formats.LayoutStress.validate({"layouts": layouts})), [], "10000 elements")
	layouts.append({"screen": "last", "viewport": {"width": 1, "height": 1}, "elements": [elements[0]]})
	equal(pairs(Formats.LayoutStress.validate({"layouts": layouts})), [["too_many_items", "/layouts/10/elements"]], "10001 elements")


func test_the_exporter_label_comes_right_after_the_format_version() -> void:
	for vector in Vectors.index()["vectors"]:
		var model = Vectors.load_json(Vectors.ROOT.plus_file(vector["model"]))
		model["x-exporter"] = Exporter.signature()
		var format = Formats.script(vector["format"])
		equal(pairs(format.validate(model)), [], vector["model"] + " with the label validates")
		var text: String = format.write(model).get_string_from_utf8()
		var line := "\"formatVersion\": 1,\n" + ("  " if vector["format"] == "manifest" else "") + "\"x-exporter\": \"" + Exporter.signature() + "\",\n"
		check(text.find(line) != -1, vector["model"] + ": the label after formatVersion")
		equal(occurrences(text, "x-exporter"), 1, vector["model"] + ": one label")


func test_a_colour_is_written_in_lower_case() -> void:
	var model := {"screens": [{"id": "s", "elements": [{"id": "t", "kind": "text", "fg": "#ABCDEF", "bg": "#0A0B0CFF", "sizePx": 12}]}]}
	equal(pairs(Formats.UiContrast.validate(model)), [], "upper case is valid")
	var text: String = Formats.UiContrast.write(model).get_string_from_utf8()
	check(text.find("\"fg\": \"#abcdef\", \"bg\": \"#0a0b0cff\"") != -1, "lower case")


func test_an_empty_optional_object_is_not_written() -> void:
	var model := {"export": {}, "screens": [{"id": "s", "elements": []}]}
	equal(pairs(Formats.UiContrast.validate(model)), [], "an empty export is valid")
	check(Formats.UiContrast.write(model).get_string_from_utf8().find("\"export\"") == -1, "and not written")
	var session := {"session": {}, "resources": [{"id": "m", "kind": "memory", "unit": "bytes", "samples": []}]}
	equal(pairs(Formats.SessionStability.validate(session)), [], "an empty session is valid")
	equal(Formats.SessionStability.write(session).get_string_from_utf8(),
		"{\n\"format\": \"shipcheck.session-stability\",\n\"formatVersion\": 1,\n\"resources\": [\n{\"id\": \"m\", \"kind\": \"memory\", \"unit\": \"bytes\", \"samples\": [\n]}\n]\n}\n", "the smallest document")
