extends Reference
## Checks shared by the seven validators: types, ranges, member lists, ids, labels and rows.
## Every check reports into a `problems.gd` and returns whether the value passed, so a caller can
## skip the checks that depend on it. The model is plain data (docs/exporters.md 4.1): Dictionaries with
## the format's member names, Arrays, Strings, ints and bools; a number is always a GDScript int.

const Problems = preload("res://addons/shipcheck/core/problems.gd")

const MAX_SAFE = 9007199254740991  # 2^53 - 1, the largest integer of every format
const LABEL_MAX = 120
const EXPORTER_MEMBER = "x-exporter"

## The compiled patterns (GDScript 1 has no `static var`: a constant Array holds one Dictionary, and a constant
## Array of Godot 3 can be changed in place, which is the point here).
const _CACHE = [{}]


## A compiled regular expression, built once per pattern.
static func regex(pattern: String) -> RegEx:
	var cache: Dictionary = _CACHE[0]
	if not cache.has(pattern):
		var compiled := RegEx.new()
		compiled.compile(pattern)
		cache[pattern] = compiled
	return cache[pattern]


static func matches(pattern: String, text: String) -> bool:
	return regex(pattern).search(text) != null


## `value` is a Dictionary whose keys are all in `allowed` and include every one of `required`.
static func object(report: Problems, value, pointer: String, allowed: Array, required: Array) -> bool:
	if typeof(value) != TYPE_DICTIONARY:
		report.add("wrong_type", pointer)
		return false
	var passed := true
	for key in value.keys():
		if typeof(key) != TYPE_STRING or not allowed.has(key):
			report.add("unknown_member", Problems.at(pointer, key))
			passed = false
	for key in required:
		if not value.has(key):
			report.add("missing_member", Problems.at(pointer, key))
			passed = false
	return passed


## Every one of `keys` is a member of `value` (a missing one was already reported by `object`, so the
## checks that need it are skipped instead of reporting it twice).
static func present(value: Dictionary, keys: Array) -> bool:
	for key in keys:
		if not value.has(key):
			return false
	return true


## `value` is an Array of `low` to `high` items: an empty one under a low of 1 is `invalid_value`.
static func array(report: Problems, value, pointer: String, low: int, high: int) -> bool:
	if typeof(value) != TYPE_ARRAY:
		report.add("wrong_type", pointer)
		return false
	if value.size() < low:
		report.add("invalid_value", pointer)
		return false
	if value.size() > high:
		report.add("too_many_items", pointer)
		return false
	return true


## An int from `low` to `high`; anything that is not an int (a float, a string) is `wrong_type`.
static func integer(report: Problems, value, pointer: String, low: int, high: int) -> bool:
	if typeof(value) != TYPE_INT:
		report.add("wrong_type", pointer)
		return false
	if value < low or value > high:
		report.add("invalid_value", pointer)
		return false
	return true


static func boolean(report: Problems, value, pointer: String) -> bool:
	if typeof(value) != TYPE_BOOL:
		report.add("wrong_type", pointer)
		return false
	return true


## A string that matches `pattern` (an id grammar, a colour, a platform).
static func token(report: Problems, value, pointer: String, pattern: String) -> bool:
	if typeof(value) != TYPE_STRING:
		report.add("wrong_type", pointer)
		return false
	if not matches(pattern, value):
		report.add("invalid_value", pointer)
		return false
	return true


## One of a fixed set of strings (`kind`, `role`, `unit`).
static func choice(report: Problems, value, pointer: String, allowed: Array) -> bool:
	if typeof(value) != TYPE_STRING:
		report.add("wrong_type", pointer)
		return false
	if not allowed.has(value):
		report.add("invalid_value", pointer)
		return false
	return true


## A free-text label: 1 to `most` code points, no control character and no lone surrogate. An empty
## label is never written (docs/exporters.md 3, "An optional label that is empty is never written"), so
## the model leaves the member out instead.
static func label(report: Problems, value, pointer: String, most: int) -> bool:
	if typeof(value) != TYPE_STRING:
		report.add("wrong_type", pointer)
		return false
	if value.length() < 1 or value.length() > most or not printable(value):
		report.add("invalid_value", pointer)
		return false
	return true


## No control character (category Cc: U+0000 to U+001F, U+007F to U+009F) and no surrogate code point.
static func printable(text: String) -> bool:
	for i in text.length():
		if not printable_code(text.ord_at(i)):
			return false
	return true


static func printable_code(code: int) -> bool:
	if code < 0x20 or (code >= 0x7f and code <= 0x9f):
		return false
	return code < 0xd800 or code > 0xdfff


## The label rule a seam applies to engine text before it goes into a model (docs/exporters.md 3): the
## control characters and surrogates removed, then cut to `most` code points. A label may be altered where
## an id may not. The result may be "", which means "leave the member out".
static func clean_label(text: String, most: int = LABEL_MAX) -> String:
	var kept := PoolStringArray()
	for i in text.length():
		if printable_code(text.ord_at(i)):
			kept.append(text[i])
	return kept.join("").left(most)


## A row: an Array of exactly `count` ints. Returns false (and reports) when it is not one.
static func row(report: Problems, value, pointer: String, count: int) -> bool:
	if typeof(value) != TYPE_ARRAY:
		report.add("wrong_type", pointer)
		return false
	if value.size() != count:
		report.add("invalid_value", pointer)
		return false
	var passed := true
	for i in count:
		if typeof(value[i]) != TYPE_INT:
			report.add("wrong_type", Problems.at(pointer, i))
			passed = false
	return passed


## The members every format shares at the top level: `format` and `formatVersion` (optional in the model,
## the writer always writes them, but exact when given) and the one optional `x-exporter` label.
static func header(report: Problems, model: Dictionary, format: String) -> void:
	if model.has("format"):
		if typeof(model["format"]) != TYPE_STRING:
			report.add("wrong_type", "/format")
		elif model["format"] != format:
			report.add("invalid_value", "/format")
	if model.has("formatVersion"):
		if typeof(model["formatVersion"]) != TYPE_INT:
			report.add("wrong_type", "/formatVersion")
		elif model["formatVersion"] != 1:
			report.add("unsupported_version", "/formatVersion")
	if model.has(EXPORTER_MEMBER):
		label(report, model[EXPORTER_MEMBER], Problems.at("", EXPORTER_MEMBER), LABEL_MAX)


## The members of a labels object (`recording`, `capture`, `log`, `export`, `session`): each a label of
## at most `most` code points.
static func labels(report: Problems, value, pointer: String, names: Array, most: int = LABEL_MAX) -> void:
	if not object(report, value, pointer, names, []):
		return
	for key in names:
		if value.has(key):
			label(report, value[key], Problems.at(pointer, key), most)


## Ids of a list are unique: the second of a pair is `duplicate_name` (the caller checked the grammar).
static func unique(report: Problems, seen: Dictionary, value, pointer: String, problem: String = "duplicate_name") -> void:
	if seen.has(value):
		report.add(problem, pointer)
	else:
		seen[value] = true
