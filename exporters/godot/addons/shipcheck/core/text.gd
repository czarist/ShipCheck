extends RefCounted
## The pieces of the canonical writers (docs/exporters.md 4.1). Every number is written from an int by
## text, never through a float or a locale; strings are written as UTF-8 with only `"` and `\` escaped
## (a validated model holds no control character). Two object styles exist because the section 8.2
## layouts use both: `compact` is `{"a": 1, "b": 2}` and `spaced` is `{ "a": 1, "b": 2 }`.


## A JSON string literal.
static func quote(text: String) -> String:
	return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""


## An integer count of millionths as the shortest decimal: 0, 1, -1, 0.005, -0.123456 (no exponent, no
## trailing zero, never -0). The input-sequence `v` (docs/input-sequence.md 3.1).
static func millionths(value: int) -> String:
	var sign := "-" if value < 0 else ""
	var magnitude: int = abs(value)
	var whole := magnitude / 1000000
	var fraction := magnitude % 1000000
	if fraction == 0:
		return sign + str(whole) if whole != 0 else "0"
	var digits := str(fraction).pad_zeros(6)
	while digits.ends_with("0"):
		digits = digits.left(digits.length() - 1)
	return sign + str(whole) + "." + digits


## A JSON boolean.
static func boolean(value: bool) -> String:
	return "true" if value else "false"


## The JSON text of a scalar of a model: String, bool or int.
static func scalar(value) -> String:
	if typeof(value) == TYPE_STRING:
		return quote(value)
	if typeof(value) == TYPE_BOOL:
		return boolean(value)
	return str(value)


## `{"a": 1, "b": 2}` from the members of `source` named in `order`, in that order, skipping absent ones.
## A member whose value is already JSON text is given in `raw` (name -> text).
static func compact(source: Dictionary, order: Array, raw: Dictionary = {}) -> String:
	return "{" + ", ".join(_members(source, order, raw)) + "}"


## `{ "a": 1, "b": 2 }`, the same members as `compact`.
static func spaced(source: Dictionary, order: Array, raw: Dictionary = {}) -> String:
	return "{ " + ", ".join(_members(source, order, raw)) + " }"


static func _members(source: Dictionary, order: Array, raw: Dictionary) -> PackedStringArray:
	var parts := PackedStringArray()
	for key in order:
		if raw.has(key):
			parts.append(quote(key) + ": " + raw[key])
		elif source.has(key):
			parts.append(quote(key) + ": " + scalar(source[key]))
	return parts


## `["a", "b"]`: a list of strings with the separator `", "` (`[]` when empty).
static func strings(values: Array) -> String:
	var parts := PackedStringArray()
	for value in values:
		parts.append(quote(value))
	return "[" + ", ".join(parts) + "]"


## `[1,2,3]`: a row of ints with no space.
static func row(values: Array) -> String:
	var parts := PackedStringArray()
	for value in values:
		parts.append(str(value))
	return "[" + ",".join(parts) + "]"


## `[[1, 2], [3, 4]]`: rows written as one line with the separator `", "` (the markers of a capture).
static func spaced_rows(rows: Array) -> String:
	var parts := PackedStringArray()
	for values in rows:
		var items := PackedStringArray()
		for value in values:
			items.append(str(value))
		parts.append("[" + ", ".join(items) + "]")
	return "[" + ", ".join(parts) + "]"


## Lines joined with `,` after every one but the last, then one LF when there is any: the block between
## an opening `[` line and its closing `]` line.
static func block(lines: PackedStringArray) -> String:
	if lines.is_empty():
		return ""
	return ",\n".join(lines) + "\n"


## The document's bytes: UTF-8 without a byte order mark.
static func bytes(document: String) -> PackedByteArray:
	return document.to_utf8_buffer()
