extends "res://tests/case.gd"
## The shared pieces of the core: the problem list, the checks, the text of the writers, the JSON model
## reader, the hashes, the format table and the English messages.

const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Hash = preload("res://addons/shipcheck/core/hash.gd")
const Formats = preload("res://addons/shipcheck/core/formats.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")


func test_problems_stop_at_20_then_one_more_problems() -> void:
	var report := Problems.new()
	check(report.ok(), "a new list is empty")
	for i in 30:
		report.add("invalid_value", "/a/" + str(i))
	equal(report.items.size(), 21, "20 problems and the marker")
	equal(report.items[19]["pointer"], "/a/19", "the 20th problem")
	equal(report.items[20], {"code": Problems.CODE, "problem": "more_problems", "pointer": ""}, "the marker")
	check(report.full, "the list is full")
	check(not report.ok(), "a list with problems is not ok")


func test_a_pointer_is_cut_to_128_and_escaped() -> void:
	var report := Problems.new()
	report.add("invalid_value", "/" + "x".repeat(200))
	equal(report.items[0]["pointer"].length(), 128, "the pointer length")
	equal(Problems.at("/a", "b/c~d"), "/a/b~1c~0d", "RFC 6901 escaping")
	equal(Problems.at("", 3), "/3", "an index")


func test_object_reports_unknown_and_missing_members() -> void:
	var report := Problems.new()
	check(not Check.object(report, {"a": 1, "z": 2, 5: 3}, "/o", ["a", "b"], ["a", "b"]), "refused")
	equal(pairs(report.items), [["unknown_member", "/o/z"], ["unknown_member", "/o/5"], ["missing_member", "/o/b"]], "the problems")
	report = Problems.new()
	check(not Check.object(report, [], "/o", [], []), "an array is not an object")
	equal(pairs(report.items), [["wrong_type", "/o"]], "wrong type")
	check(Check.object(Problems.new(), {"a": 1}, "", ["a"], ["a"]), "a good object")
	check(Check.present({"a": 1}, ["a"]), "present")
	check(not Check.present({"a": 1}, ["a", "b"]), "absent")


func test_array_integer_boolean_token_choice() -> void:
	var report := Problems.new()
	check(not Check.array(report, "x", "/a", 0, 1), "a string is not an array")
	check(not Check.array(report, [], "/b", 1, 2), "too few")
	check(not Check.array(report, [1, 2, 3], "/c", 0, 2), "too many")
	check(Check.array(report, [1], "/d", 1, 1), "exact")
	check(not Check.integer(report, 1.0, "/e", 0, 9), "a float is not an int")
	check(not Check.integer(report, "1", "/f", 0, 9), "a string is not an int")
	check(not Check.integer(report, 10, "/g", 0, 9), "over the range")
	check(not Check.integer(report, -1, "/h", 0, 9), "under the range")
	check(Check.integer(report, Check.MAX_SAFE, "/i", 0, Check.MAX_SAFE), "2^53 - 1")
	check(not Check.boolean(report, 0, "/j"), "0 is not a boolean")
	check(Check.boolean(report, false, "/k"), "false is a boolean")
	check(not Check.token(report, 1, "/l", "^a$"), "a token is a string")
	check(not Check.token(report, "b", "/m", "^a$"), "a token matches")
	check(not Check.choice(report, 1, "/n", ["a"]), "a choice is a string")
	check(not Check.choice(report, "b", "/o", ["a"]), "a choice is listed")
	check(Check.choice(report, "a", "/p", ["a"]), "listed")
	equal(pairs(report.items), [
		["wrong_type", "/a"], ["invalid_value", "/b"], ["too_many_items", "/c"], ["wrong_type", "/e"],
		["wrong_type", "/f"], ["invalid_value", "/g"], ["invalid_value", "/h"], ["wrong_type", "/j"],
		["wrong_type", "/l"], ["invalid_value", "/m"], ["wrong_type", "/n"], ["invalid_value", "/o"]], "the problems")
	check(Check.regex("^a$") == Check.regex("^a$"), "a pattern is compiled once")


func test_labels_and_their_cleaning() -> void:
	var report := Problems.new()
	check(Check.label(report, "Starfall é 星", "/a", 120), "a label with any printable text")
	check(not Check.label(report, 1, "/b", 120), "a label is a string")
	check(not Check.label(report, "", "/c", 120), "an empty label")
	check(not Check.label(report, "abc", "/d", 2), "too long")
	check(not Check.label(report, "a\tb", "/e", 120), "a tab")
	check(not Check.label(report, "a" + char(0x85) + "b", "/f", 120), "a C1 control")
	check(not Check.label(report, "a" + char(0x7f), "/g", 120), "DEL")
	equal(pairs(report.items), [["wrong_type", "/b"], ["invalid_value", "/c"], ["invalid_value", "/d"], ["invalid_value", "/e"], ["invalid_value", "/f"], ["invalid_value", "/g"]], "the problems")
	check(not Check.printable_code(0xd800), "a high surrogate")
	check(not Check.printable_code(0xdfff), "a low surrogate")
	check(Check.printable_code(0xe000), "after the surrogates")
	check(Check.printable_code(0xa0), "after C1")
	check(Check.printable_code(0x1f600), "an emoji")
	equal(Check.clean_label("a\tb\nc" + char(0x9f) + "d"), "abcd", "controls removed")
	equal(Check.clean_label("x".repeat(130)).length(), 120, "cut to 120")
	equal(Check.clean_label("abcdef", 3), "abc", "cut to most")
	equal(Check.clean_label("\n\t"), "", "nothing left")


func test_rows_headers_lists_and_uniques() -> void:
	var report := Problems.new()
	check(not Check.row(report, {}, "/r", 2), "a row is an array")
	check(not Check.row(report, [1], "/s", 2), "a row has its count")
	check(not Check.row(report, [1, 1.5], "/t", 2), "a row of ints")
	check(Check.row(report, [1, 2], "/u", 2), "a good row")
	Check.header(report, {"format": 1, "formatVersion": 1.0, "x-exporter": ""}, "f")
	Check.labels(report, "x", "/l", ["name"])
	Check.labels(report, {"name": ""}, "/m", ["name"])
	var seen := {}
	Check.unique(report, seen, "a", "/v/0")
	Check.unique(report, seen, "a", "/v/1")
	Check.unique(report, seen, "a", "/v/2", "duplicate_path")
	equal(pairs(report.items), [
		["wrong_type", "/r"], ["invalid_value", "/s"], ["wrong_type", "/t/1"], ["wrong_type", "/format"],
		["wrong_type", "/formatVersion"], ["invalid_value", "/x-exporter"], ["wrong_type", "/l"],
		["invalid_value", "/m/name"], ["duplicate_name", "/v/1"], ["duplicate_path", "/v/2"]], "the problems")
	report = Problems.new()
	Check.header(report, {"format": "f", "formatVersion": 1, "x-exporter": "shipcheck-godot 1.0.0.0"}, "f")
	check(report.ok(), "a good header")


func test_millionths_are_the_shortest_decimal() -> void:
	var cases := [[0, "0"], [1000000, "1"], [-1000000, "-1"], [5000, "0.005"], [-123456, "-0.123456"],
		[1, "0.000001"], [-1, "-0.000001"], [2500000, "2.5"], [-1100000, "-1.1"], [999999, "0.999999"]]
	for c in cases:
		equal(Text.millionths(c[0]), c[1], str(c[0]))


func test_the_text_pieces() -> void:
	equal(Text.quote("a\"b\\c"), "\"a\\\"b\\\\c\"", "quote escapes \" and \\")
	equal(Text.quote("é星"), "\"é星\"", "quote keeps UTF-8")
	equal(Text.scalar("s"), "\"s\"", "a string")
	equal(Text.scalar(true), "true", "true")
	equal(Text.scalar(false), "false", "false")
	equal(Text.scalar(-9007199254740991), "-9007199254740991", "an int")
	equal(Text.boolean(false), "false", "boolean")
	equal(Text.compact({"b": 2, "a": 1, "c": 3}, ["a", "b", "x"]), "{\"a\": 1, \"b\": 2}", "compact in order")
	equal(Text.spaced({"a": 1, "l": []}, ["a", "l"], {"l": "[]"}), "{ \"a\": 1, \"l\": [] }", "spaced with raw")
	equal(Text.compact({}, ["a"]), "{}", "empty compact")
	equal(Text.strings([]), "[]", "no string")
	equal(Text.strings(["a", "b"]), "[\"a\", \"b\"]", "strings")
	equal(Text.row([1, -2, 3]), "[1,-2,3]", "row")
	equal(Text.spaced_rows([[0, 1], [2, 3]]), "[[0, 1], [2, 3]]", "spaced rows")
	equal(Text.spaced_rows([]), "[]", "no rows")
	equal(Text.block(PoolStringArray()), "", "empty block")
	equal(Text.block(PoolStringArray(["a", "b"])), "a,\nb\n", "block")
	var data := Text.bytes("é")
	equal(data.size(), 2, "UTF-8, no byte order mark")
	equal(data[0], 0xc3, "first byte")


func test_the_json_model_reader() -> void:
	var read := Model.from_json("{\"a\": [1, 2.5, -3, 9007199254740991, 9007199254740993, 1e300, 1.0], \"b\": {\"c\": true, \"d\": null, \"e\": \"x\"}}")
	check(read["ok"], "parsed")
	var value: Dictionary = read["value"]
	equal(typeof(value["a"][0]), TYPE_INT, "1 is an int")
	equal(typeof(value["a"][1]), TYPE_REAL, "2.5 stays a float")
	equal(value["a"][2], -3, "-3")
	equal(value["a"][3], 9007199254740991, "2^53 - 1 is an int")
	equal(value["a"][4], 9007199254740993, "2^53 + 1 is an int, not rounded to 2^53 (Godot 3's JSON.parse rounds it)")
	equal(typeof(value["a"][5]), TYPE_REAL, "1e300 stays a float")
	equal(typeof(value["a"][6]), TYPE_REAL, "1.0 stays a float: a number with a fraction is never an int")
	equal(value["b"], {"c": true, "d": null, "e": "x"}, "the other types")
	var bad := Model.from_json("{\n\"a\": }")
	check(not bad["ok"], "not JSON")
	equal(bad["value"], null, "no value")
	equal(bad["line"], 2, "the 1-based line of the first error")


func test_the_hashes() -> void:
	equal(Hash.bytes_sha256(PoolByteArray()), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "empty")
	equal(Hash.bytes_sha256("abc".to_utf8()), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "abc")
	var folder := scratch("hash")
	var path := folder.plus_file("f.bin")
	write_text(path, "abc")
	equal(Hash.file_sha256(path, 1), {"ok": true, "sha256": "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "size": 3}, "a file by one byte")
	equal(Hash.file_sha256(path), Hash.file_sha256(path, 2), "chunk sizes agree")
	write_text(folder.plus_file("empty"), "")
	equal(Hash.file_sha256(folder.plus_file("empty"))["sha256"], "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "an empty file")
	equal(Hash.file_sha256(folder.plus_file("none")), {"ok": false, "sha256": "", "size": -1}, "a missing file")


func test_the_format_table() -> void:
	equal(Formats.ids().size(), 7, "seven formats")
	for id in Formats.ids():
		check(Formats.script(id) != null, id + " has a script")
	equal(Formats.script("pdf"), null, "an unknown id")
	equal(Formats.suffix("input_sequence"), ".input-sequence.json", "a suffix")
	equal(Formats.suffix("performance_budget"), ".perf-capture.json", "the capture suffix")
	equal(Formats.suffix("manifest"), "", "the manifest has a fixed name")
	equal(Formats.suffix("pdf"), "", "an unknown id")


## The codes whose text is defined (the 4.8 file, byte for byte, for parity) but whose code is not in the Godot 3
## tree yet: the captures (E16), the build walk and the UI part (E17). A code that starts to be used must leave
## this list, so the list shrinks to nothing when the port is complete.
const PENDING = [
	"exporter.capture_not_requested", "exporter.capture_release_blocked", "exporter.capture_already_running",
	"exporter.config_invalid", "exporter.switch_invalid", "exporter.scene_id_invalid", "exporter.scene_unmapped",
	"exporter.frame_dropped", "exporter.marker_dropped", "exporter.segment_empty", "exporter.segments_exhausted",
	"exporter.spool_failed", "exporter.spool_discarded", "exporter.build_folder_missing", "exporter.path_invalid",
	"exporter.limit_files", "exporter.file_unreadable", "exporter.reference_missing", "exporter.pattern_unmatched",
	"exporter.link_skipped", "exporter.platform_omitted", "exporter.sample_dropped", "exporter.event_dropped",
	"exporter.counter_invalid", "exporter.counter_unavailable", "exporter.input_mapping_invalid",
	"exporter.input_action_missing", "exporter.hook_output_unsupported", "exporter.cue_role_missing",
	"exporter.cue_event_dropped", "exporter.direction_mismatch", "exporter.mark_invalid", "exporter.id_too_long",
	"exporter.id_invalid", "exporter.element_unmarked", "exporter.element_assumed", "exporter.background_unknown",
	"exporter.element_unresolved", "exporter.layout_unstable", "exporter.limit_elements", "exporter.limit_interactive",
	"exporter.limit_exports", "exporter.strict_failed", "exporter.resource_unreadable", "exporter.rollover_forced",
]

## The parameters each code is given (a problem Dictionary or a counted note), the contract of its text.
const PARAMS = {
	"exporter.model_invalid": ["problem", "pointer"], "exporter.format_unknown": ["format"],
	"exporter.file_too_large": ["size", "limit"], "exporter.name_invalid": ["stem", "suffix"],
	"exporter.destination_refused": ["destination"], "exporter.destination_missing": ["folder"],
	"exporter.names_exhausted": ["first", "last"], "exporter.file_exists": ["name"],
	"exporter.write_failed": ["name", "step", "error"], "exporter.capture_not_requested": [],
	"exporter.capture_release_blocked": [], "exporter.capture_already_running": [],
	"exporter.config_invalid": ["key"], "exporter.switch_invalid": ["argument"],
	"exporter.scene_id_invalid": ["scene"], "exporter.scene_unmapped": ["scene", "count"],
	"exporter.frame_dropped": ["reason", "count"], "exporter.marker_dropped": ["reason", "count"],
	"exporter.segment_empty": ["count"], "exporter.segments_exhausted": ["max", "count"],
	"exporter.spool_failed": ["step", "error", "count"], "exporter.spool_discarded": ["name", "count"],
	"exporter.build_folder_missing": ["folder"], "exporter.path_invalid": ["path"], "exporter.limit_files": ["limit"],
	"exporter.file_unreadable": ["path"], "exporter.reference_missing": ["file", "target", "count"],
	"exporter.pattern_unmatched": ["pattern", "count"], "exporter.link_skipped": ["path", "count"],
	"exporter.platform_omitted": ["platform", "count"], "exporter.hook_output_unsupported": ["path"],
	"exporter.sample_dropped": ["reason", "count"], "exporter.event_dropped": ["reason", "count"], "exporter.counter_invalid": ["position", "id", "reason"],
	"exporter.counter_unavailable": ["id", "source"], "exporter.input_mapping_invalid": ["device", "control", "reason"],
	"exporter.input_action_missing": ["action", "device", "control"],
	"exporter.cue_role_missing": ["cue"], "exporter.cue_event_dropped": ["reason", "count"],
	"exporter.direction_mismatch": ["cue", "count"], "exporter.rollover_forced": ["reason", "count"],
	"exporter.mark_invalid": ["path", "key"], "exporter.id_too_long": ["path", "length", "limit"], "exporter.id_invalid": ["path"],
	"exporter.element_unmarked": ["element", "class", "count"], "exporter.element_assumed": ["class", "kind", "count"],
	"exporter.background_unknown": ["element", "reason", "count"], "exporter.element_unresolved": ["element", "reason", "count"],
	"exporter.layout_unstable": ["screen", "element", "count"], "exporter.limit_elements": ["screen", "count", "limit"],
	"exporter.limit_interactive": ["screen", "count", "limit"], "exporter.limit_exports": ["count", "limit"],
	"exporter.strict_failed": ["count"], "exporter.resource_unreadable": ["path"],
}


func _gd_files(folder: String, found: Array) -> void:
	for name in names(folder):
		if name.ends_with(".gd"):
			found.append(folder.plus_file(name))
	for name in names(folder, true):
		_gd_files(folder.plus_file(name), found)


func test_every_code_has_an_english_text() -> void:
	var files := []
	_gd_files("res://addons/shipcheck", files)
	var used := {}
	var literal := regex("\"(exporter\\.[a-z_]+)\"")
	var inline := regex("\\{\"code\": \"(exporter\\.[a-z_]+)\"([^}]*)\\}")
	var inline_keys := regex(", \"([a-z_]+)\":")
	var note_name := regex("note\\(\"exporter\\.[a-z_]+\", \"([a-z_]+)\"")
	for path in files:
		if path.ends_with("/messages.gd"):
			continue
		for line in read_text(path).split("\n"):
			for block in inline.search_all(line):
				for key in inline_keys.search_all(block.get_string(2)):
					check(PARAMS.get(block.get_string(1), []).has(key.get_string(1)), "%s: %s is given %s, which its text does not know" % [path, block.get_string(1), key.get_string(1)])
			for found in literal.search_all(line):
				var code: String = found.get_string(1)
				used[code] = true
				check(Messages.codes().has(code), "%s uses %s, which has no text" % [path, code])
				var allowed: Array = PARAMS.get(code, [])
				for key in note_name.search_all(line):
					check(allowed.has(key.get_string(1)), "%s: the note %s names %s" % [path, code, key.get_string(1)])
	for code in Messages.codes():
		check(code.begins_with("exporter."), code + " is an exporter code")
		if PENDING.has(code):
			check(not used.has(code), code + " is used now: take it out of PENDING")
		else:
			check(used.has(code), code + " is defined and never used in the source")
		check(PARAMS.has(code), code + " has no parameter list in this test")
		var text: String = Messages.TEXTS[code]
		check(text.strip_edges() != "", code + " has an empty text")
		for holder in regex("\\{([a-z_]+)\\}").search_all(text):
			check(PARAMS.get(code, []).has(holder.get_string(1)), "%s: {%s} is not a parameter" % [code, holder.get_string(1)])
	equal(Messages.codes().size(), PARAMS.size(), "the parameter list covers every code and no other")
	equal(Messages.text({"code": "exporter.file_exists", "name": "a.json"}), "exporter.file_exists: \"a.json\" already exists; it is never overwritten.", "a text")
	equal(Messages.text({"code": "exporter.model_invalid", "problem": "invalid_value", "pointer": "/a"}), "exporter.model_invalid: The data is not valid: invalid_value at \"/a\".", "a model problem")
	equal(Messages.text({}), ": Unknown problem.", "no code")
