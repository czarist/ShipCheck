extends "res://tests/case.gd"
## One regression test per trap of GDScript 1 and Godot 3.6.3 that the port hit (docs/exporters.md 12.2). Each
## test states the engine fact it guards against (so a Godot update that changes it is seen here) and proves
## that the core does the right thing in spite of it. The trap of JSON.parse (floats, duplicate keys, a huge
## digit string) is in test_json_reader.gd.

const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Formats = preload("res://addons/shipcheck/core/formats.gd")
const Hash = preload("res://addons/shipcheck/core/hash.gd")
const Vectors = preload("res://tests/support/vectors.gd")
const CaseScript = preload("res://tests/case.gd")

## The built-in functions of GDScript 1 (Godot 3.6): none may be the name of a variable, a constant, a loop
## variable or a parameter in the core (`var log` is a parse error, and a probe in 3.6.3 showed the same for `sign`,
## `range`, `min`, `max`, `abs`, `floor`, `hash`, `round`, `len`, `print`, `seed`, `char`, `load`, `str` and `pow`).
const BUILT_INS = [
	"abs", "acos", "asin", "assert", "atan", "atan2", "bytes2var", "cartesian2polar", "ceil", "char", "clamp",
	"convert", "cos", "cosh", "db2linear", "decimals", "dectime", "deg2rad", "dict2inst", "ease", "exp", "floor",
	"fmod", "fposmod", "funcref", "get_stack", "hash", "inst2dict", "instance_from_id", "inverse_lerp", "is_inf",
	"is_instance_valid", "is_nan", "len", "lerp", "linear2db", "load", "log", "max", "min", "nearest_po2",
	"parse_json", "polar2cartesian", "pow", "preload", "print", "print_debug", "printerr", "printraw", "prints",
	"printt", "push_error", "push_warning", "rad2deg", "rand_range", "rand_seed", "randf", "randi", "randomize",
	"range", "range_lerp", "round", "seed", "sign", "sin", "sinh", "smoothstep", "sqrt", "step_decimals",
	"stepify", "str", "str2var", "tan", "tanh", "to_json", "type_exists", "typeof", "validate_json", "var2bytes",
	"var2str", "weakref", "wrapf", "wrapi", "yield",
	# Words of the language that cannot name a variable either (checked in 3.6.3: each is a parse error).
	"class", "match", "enum", "self", "is", "as", "breakpoint",
]


func test_a_pool_int_array_is_32_bit_and_the_core_keeps_64_bit_numbers_whole() -> void:
	# The trap: PackedInt64Array became PoolIntArray, which holds 32 bits: 5000000000 reads back 705032704.
	equal(PoolIntArray([5000000000])[0], 705032704, "the engine's PoolIntArray cuts a 64-bit number")
	var big := 5000000000
	var model := {"scenes": ["main"], "metrics": ["memoryBytes"], "frames": [[big, 16000, 1099511627775], [big + 16000, 16000, 3000000000]]}
	var encoded := Exporter.encode("performance_budget", model)
	check(encoded["ok"], "a model with 64-bit times and a 40-bit memory value is valid")
	var text: String = encoded["bytes"].get_string_from_utf8()
	check(text.find("[5000000000,16000,1099511627775]") != -1, "written whole")
	check(text.find("[5000016000,16000,3000000000]") != -1, "the second row too")
	var stability := {"resources": [{"id": "mem", "kind": "memory", "unit": "bytes", "samples": [[0, 9007199254740991], [1000, 4294967296]]}]}
	check(Exporter.encode("session_stability", stability)["bytes"].get_string_from_utf8().find("[0,9007199254740991]") != -1, "2^53 - 1 whole")
	equal(pairs(Formats.PerformanceBudget.validate(model)), [], "valid")


func test_array_slice_includes_its_end_and_the_vector_operations_do_not_use_it() -> void:
	# The trap: Array.slice(1, 2) of [1, 2, 3] is [2, 3] in Godot 3 (the end is inclusive), [2] in Godot 4.
	equal([1, 2, 3].slice(1, 2), [2, 3], "the engine's slice includes its end")
	equal(Vectors.patched({"a": [1, 2, 3]}, {"ops": [["remove", "/a/2"]]}), {"a": [1, 2]}, "remove the last item")
	equal(Vectors.patched({"a": [1, 2, 3]}, {"ops": [["remove", "/a/0"]]}), {"a": [2, 3]}, "remove the first item")
	equal(Vectors.patched({"a": 1, "b": 2}, {"ops": [["remove", "/a"]]}), {"b": 2}, "remove a member of the root")
	equal(Vectors.patched({"a": [1]}, {"ops": [["set", "/a/1", 9]]}), {"a": [1, 9]}, "an index equal to the size appends")
	equal(Vectors.patched({"a": [[1, 2], [3]]}, {"ops": [["set", "/a/0/1", 7]]}), {"a": [[1, 7], [3]]}, "a nested item")
	equal(Vectors.patched([1, 2], {"ops": [["remove", "/1"]]}), [1], "remove from a root array")
	equal(Vectors.patched({"a": 1}, {"ops": [["set", "", 5]]}), 5, "the whole value")
	var base := {"a": [1]}
	Vectors.patched(base, {"ops": [["set", "/a/0", 2]]})
	equal(base, {"a": [1]}, "the base is copied, not changed")
	equal(Vectors.patched({"a": []}, {"ops": [["fill", "/a", 3, "x", [["", "suffix"]]]]}), {"a": ["x0", "x1", "x2"]}, "fill with a suffix")
	equal(Vectors.patched({"a": []}, {"ops": [["fill", "/a", 3, {"n": 10}, [["n", 5]]]]}), {"a": [{"n": 10}, {"n": 15}, {"n": 20}]}, "fill with a step")
	equal(Vectors.patched({"a": []}, {"ops": [["fill", "/a", 3, {"id": "p"}, [["id", "previous"]]]]}), {"a": [{}, {"id": "p0"}, {"id": "p1"}]}, "fill with the previous number")


func test_dictionaries_are_compared_by_reference_and_the_test_base_compares_by_value() -> void:
	# The trap: `{"a": [1]} == {"a": [1]}` is false in Godot 3, so every `equal(dictionary, dictionary)` of the
	# 4.8 tests would fail or, worse, a `!=` would pass.
	var left := {"a": [1]}
	var right := {"a": [1]}
	check(left != right, "the engine compares two dictionaries by reference")
	check(CaseScript.same(left, right), "same() compares by value")
	check(not CaseScript.same({"a": [1]}, {"a": [2]}), "a different item")
	check(not CaseScript.same({"a": 1}, {"b": 1}), "a different key")
	check(not CaseScript.same({"a": 1}, {"a": 1, "b": 2}), "a different size")
	check(not CaseScript.same(1, 1.0), "an int is not a float")
	check(not CaseScript.same([1, 2], [1]), "a different length")
	check(CaseScript.same([{"a": [1, {"b": 2}]}], [{"a": [1, {"b": 2}]}]), "deep, through arrays and dictionaries")
	check(CaseScript.same("é".to_utf8(), PoolByteArray([0xc3, 0xa9])), "pool arrays by element")
	check(not CaseScript.same(PoolByteArray([1]), PoolByteArray([2])), "different bytes")
	check(CaseScript.same(PoolStringArray(["a"]), PoolStringArray(["a"])), "pool strings")
	check(CaseScript.same(null, null), "null")
	var probe = CaseScript.new()
	probe.equal({"a": [1]}, {"a": [1]}, "equal values")
	equal(probe.failures.size(), 0, "equal() accepts equal dictionaries")
	probe.equal({"a": [1]}, {"a": [2]}, "different values")
	equal(probe.failures.size(), 1, "and refuses different ones")
	equal(probe.assertions, 2, "counting every assertion")


func test_string_right_counts_from_the_start_in_godot_3_and_the_alpha_of_a_colour_is_read_right() -> void:
	# The trap: "abcdef".right(2) is "cdef" in Godot 3 (the rest of the string from index 2), "ef" in Godot 4.
	equal("abcdef".right(2), "cdef", "the engine's right() counts from the start")
	var model := {"screens": [{"id": "s", "elements": [
		{"id": "a", "kind": "text", "fg": "#000000", "bg": "#0a0b0cff", "sizePx": 12},
		{"id": "b", "kind": "text", "fg": "#000000", "bg": "#0A0B0CFF", "sizePx": 12},
		{"id": "c", "kind": "text", "fg": "#000000", "bg": "#0a0b0c80", "sizePx": 12},
		{"id": "d", "kind": "text", "fg": "#000000", "bg": "#0a0b0cFf", "sizePx": 12},
		{"id": "e", "kind": "text", "fg": "#00000080", "bg": "#ffffff", "sizePx": 12}]}]}
	equal(pairs(Formats.UiContrast.validate(model)), [["invalid_value", "/screens/0/elements/2/bg"]], "only a translucent bg is refused, ff in any case is opaque")


func test_a_file_is_read_by_its_bytes_and_hashed_up_to_its_length() -> void:
	# The traps: File.get_as_text re-splits lines, and a read past the end logs an engine error (the run fails on
	# every such line, so these cases passing is the proof that none was logged).
	var folder := scratch("godot3-files")
	write_text(folder.plus_file("crlf.txt"), "a\r\nb\r\n\r\n")
	equal(read_bytes(folder.plus_file("crlf.txt")), "a\r\nb\r\n\r\n".to_utf8(), "the bytes as written, CR and the last LF included")
	equal(read_text(folder.plus_file("crlf.txt")), "a\r\nb\r\n\r\n", "and as text")
	equal(read_bytes(folder.plus_file("missing")).size(), 0, "a missing file is empty")
	var seven := folder.plus_file("seven")
	write_text(seven, "1234567")
	var digest: String = Hash.bytes_sha256("1234567".to_utf8())
	for chunk in [1, 3, 7, 8, 1048576]:
		equal(Hash.file_sha256(seven, chunk), {"ok": true, "sha256": digest, "size": 7}, "chunk " + str(chunk))
	write_text(folder.plus_file("none"), "")
	equal(Hash.file_sha256(folder.plus_file("none"), 7)["size"], 0, "an empty file")


func test_no_identifier_of_the_core_is_a_godot_3_built_in_function() -> void:
	# The trap: `var sign` (text.gd of 4.8) and `var log` are parse errors in GDScript 1.
	var files := []
	_gd("res://addons/shipcheck/core", files)
	check(files.size() >= 15, "the core files are found (%d)" % files.size())
	var pattern := regex("(?:\\b(?:var|const|for)\\s+|[(,]\\s*)(" + PoolStringArray(BUILT_INS).join("|") + ")\\b\\s*(?:[:=,)]|in\\b)")
	for path in files:
		for line in read_text(path).split("\n"):
			var code: String = line.strip_edges()
			if code.begins_with("#") or code.begins_with("##"):
				continue
			var hit: RegExMatch = pattern.search(line)
			check(hit == null, "%s declares a built-in name: %s" % [path, line.strip_edges()])


func _gd(folder: String, found: Array) -> void:
	for name in names(folder):
		if name.ends_with(".gd"):
			found.append(folder.plus_file(name))
	for name in names(folder, true):
		_gd(folder.plus_file(name), found)
