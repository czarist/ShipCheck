extends "res://tests/case.gd"
## The exact JSON reader of the port (core/json_reader.gd, docs/exporters.md 12.2). Godot 3's own `JSON.parse`
## makes every number a float, rounds an integer over 2^53, accepts a duplicate key and has no `JSON.new()`;
## the first three tests are the regression tests named after those three traps.

const Model = preload("res://addons/shipcheck/core/model.gd")
const JsonReader = preload("res://addons/shipcheck/core/json_reader.gd")


func _read(text: String) -> Dictionary:
	return Model.from_json(text)


func test_godot3_json_parse_rounds_an_integer_over_2_pow_53_and_the_reader_does_not() -> void:
	var engine = JSON.parse("9007199254740993").result
	equal(typeof(engine), TYPE_REAL, "the engine's reader returns a float even for an integer literal")
	check(int(engine) != 9007199254740993, "and the float is not the number written")
	var read := _read("9007199254740993")
	equal(read["value"], 9007199254740993, "the exact reader keeps every bit")
	equal(typeof(read["value"]), TYPE_INT, "as an int")
	equal(_read("[1, 2]")["value"], [1, 2], "1 and 2 are ints, not 1.0 and 2.0")
	equal(typeof(_read("1")["value"]), TYPE_INT, "the type of 1")


func test_godot3_json_parse_accepts_a_duplicate_key_and_the_reader_refuses_it() -> void:
	var engine = JSON.parse("{\"a\": 1, \"a\": 2}")
	equal(engine.error, OK, "the engine's reader accepts it (the last wins)")
	for text in ["{\"a\": 1, \"a\": 2}", "{\"x\": {\"a\": 1, \"b\": 2, \"a\": 3}}", "[{\"k\": 1, \"k\": 1}]"]:
		var read := _read(text)
		equal(read["ok"], false, "refused: " + text)
		equal(read["value"], null, "no value")
	check(_read("{\"a\": 1, \"b\": {\"a\": 2}}")["ok"], "the same key at two depths is fine")


func test_a_huge_digit_string_is_a_float_and_never_reaches_to_int() -> void:
	# String.to_int() of 99999999999999999999 logs an engine error in Godot 3 (the run fails on any such line).
	var read := _read("[99999999999999999999, -99999999999999999999, 9223372036854775808, 12345678901234567890123]")
	check(read["ok"], "parsed")
	for item in read["value"]:
		equal(typeof(item), TYPE_REAL, "over 64 bits is a float: " + str(item))


func test_the_64_bit_limits() -> void:
	equal(_read("9223372036854775807")["value"], 9223372036854775807, "the largest int")
	equal(_read("-9223372036854775807")["value"], -9223372036854775807, "the negative of it")
	equal(_read("-9223372036854775808")["value"], -9223372036854775807 - 1, "the smallest int")
	equal(typeof(_read("-9223372036854775809")["value"]), TYPE_REAL, "one below it is a float")
	equal(_read("5000000000")["value"], 5000000000, "a value over 32 bits")
	equal(_read("-0")["value"], 0, "negative zero is the int 0")
	equal(typeof(_read("0")["value"]), TYPE_INT, "zero")


func test_numbers_with_a_fraction_or_an_exponent_are_floats() -> void:
	for text in ["1.5", "-0.25", "1e2", "1E2", "1e+2", "1e-2", "0.0", "1.0", "-1.5e3"]:
		var read := _read(text)
		check(read["ok"], text + " parses")
		equal(typeof(read["value"]), TYPE_REAL, text + " is a float")
	equal(_read("1.5")["value"], 1.5, "the value")
	equal(_read("1e2")["value"], 100.0, "the exponent")


func test_the_scalars_and_the_containers() -> void:
	equal(_read("true")["value"], true, "true")
	equal(_read("false")["value"], false, "false")
	equal(_read("null")["ok"], true, "null parses")
	equal(_read("null")["value"], null, "to null")
	equal(_read("{}")["value"], {}, "an empty object")
	equal(_read("[]")["value"], [], "an empty array")
	equal(_read(" \t\r\n{ \"a\" : [ 1 , { \"b\" : [ ] } ] , \"c\" : \"d\" }\n ")["value"], {"a": [1, {"b": []}], "c": "d"}, "whitespace between tokens")
	equal(_read("[[[]],[{}]]")["value"], [[[]], [{}]], "nesting")


func test_strings_and_escapes() -> void:
	equal(_read("\"\"")["value"], "", "an empty string")
	equal(_read("\"a\\\"b\\\\c\\/d\"")["value"], "a\"b\\c/d", "quote, backslash, slash")
	equal(_read("\"\\b\\f\\n\\r\\t\"")["value"], char(8) + char(12) + "\n" + char(13) + "\t", "control escapes")
	equal(_read("\"\\u00e9\\u0041\\u00E9\"")["value"], "éAé", "\\u escapes, any case")
	equal(_read("\"é星\"")["value"], "é星", "UTF-8 as is")
	var pair: String = _read("\"\\ud83d\\ude00\"")["value"]
	equal(pair.length(), 1, "a surrogate pair is one code point")
	equal(pair.ord_at(0), 0x1f600, "U+1F600")
	var lone: String = _read("\"\\ud800x\"")["value"]
	equal(lone.length(), 2, "a lone high surrogate stays, for the validator to refuse")
	equal(lone.ord_at(0), 0xd800, "as that code point")
	var low: String = _read("\"\\udc00\"")["value"]
	equal(low.ord_at(0), 0xdc00, "a lone low surrogate")
	var broken: String = _read("\"\\ud800\\u0041\"")["value"]
	equal(broken.length(), 2, "a high surrogate followed by a plain escape is two code points")
	equal(broken.ord_at(1), 0x41, "the second is A")
	equal(_read("{\"é\": 1}")["value"], {"é": 1}, "a key with a non-ASCII letter")


func test_every_malformed_text_is_refused() -> void:
	var texts := ["", "   ", "{", "[", "{\"a\"", "{\"a\":", "{\"a\": 1", "{\"a\": 1,", "{\"a\": 1,}", "[1,]", "[,1]", "[1 2]",
		"{\"a\" 1}", "{1: 2}", "{'a': 1}", "'a'", "\"abc", "\"a\nb\"", "\"a\tb\"", "\"\\x\"", "\"\\u12\"", "\"\\u12G4\"", "\"\\",
		"01", "-01", "1.", ".5", "-", "+1", "1e", "1e+", "0x10", "NaN", "Infinity", "-Infinity", "tru", "nul", "falsy", "True",
		"1 2", "{} {}", "[] x", "// c\n1", "/* c */ 1", "[1]]", "{\"a\": 1}}"]
	for text in texts:
		var read := _read(text)
		equal(read["ok"], false, "refused: " + text.c_escape())
		equal(read["value"], null, "no value for " + text.c_escape())
		check(read["line"] >= 1, "a line for " + text.c_escape())


func test_the_error_line_is_one_based() -> void:
	equal(_read("{\n\"a\": 1,\n\"b\": ]\n}")["line"], 3, "the third line")
	equal(_read("]")["line"], 1, "the first line")
	equal(_read("[1]\n\n x")["line"], 3, "text after the value")
	equal(_read("[1]")["line"], 0, "no error, no line")


func test_nesting_is_bounded_exactly_at_max_depth_with_no_stack_overflow() -> void:
	# The run fails on any `ERROR:` line, a stack overflow included, so passing here is also "no overflow".
	var limit: int = JsonReader.MAX_DEPTH
	check(_read("[".repeat(limit) + "]".repeat(limit))["ok"], "MAX_DEPTH nested arrays are read")
	var over := _read("[".repeat(limit + 1) + "]".repeat(limit + 1))
	equal(over["ok"], false, "MAX_DEPTH + 1 nested arrays are refused")
	equal(over["line"], 1, "with a line")
	var objects := "{\"a\":".repeat(limit) + "1" + "}".repeat(limit)
	check(_read(objects)["ok"], "MAX_DEPTH nested objects are read")
	equal(_read("{\"a\":".repeat(limit + 1) + "1" + "}".repeat(limit + 1))["ok"], false, "MAX_DEPTH + 1 nested objects are refused")
	check(_read("[".repeat(limit - 2) + "{\"a\": []}" + "]".repeat(limit - 2))["ok"], "mixed arrays, an object and an array: exactly MAX_DEPTH levels")
	equal(_read("[".repeat(100000))["ok"], false, "an unclosed 100000-deep text is refused, not crashed")


func test_a_nul_escape_is_refused_because_char_0_is_empty_in_godot_3() -> void:
	equal(char(0).length(), 0, "the engine fact: char(0) is the empty string, so a NUL would silently vanish")
	for text in ["\"a\\u0000b\"", "\"\\u0000\"", "{\"a\\u0000\": 1}", "[\"\\u0000\"]"]:
		var read := _read(text)
		equal(read["ok"], false, "refused: " + text)
	equal(_read("\"a\\u0001b\"")["value"].length(), 3, "another control character is kept for the validator to refuse")
	equal(_read("\"a\\u0000b\"")["line"], 1, "with a line")


func test_a_byte_order_mark_is_refused() -> void:
	var bom := char(0xfeff)
	equal(bom.length(), 1, "one code point")
	equal(_read(bom + "[1]")["ok"], false, "a BOM before the value is not JSON")
	equal(_read("[1]" + bom)["ok"], false, "nor after it")
	equal(_read("[\"" + bom + "\"]")["value"][0].length(), 1, "inside a string it is an ordinary character")


func test_a_reader_is_reusable() -> void:
	var reader = preload("res://addons/shipcheck/core/json_reader.gd").new()
	equal(reader.parse("[1]")["value"], [1], "the first text")
	equal(reader.parse("]")["ok"], false, "a refused text")
	equal(reader.parse("{\"a\": 2}")["value"], {"a": 2}, "the next text after a refusal")
