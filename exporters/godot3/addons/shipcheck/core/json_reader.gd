extends Reference
## The exact JSON reader of the Godot 3 port (docs/exporters.md 12.2): Godot 3's `JSON.parse` returns every
## number as a float (9007199254740993 becomes 9007199254740992), accepts a duplicate key and keeps the last,
## and has no `JSON.new()`. The formats are "integers only" and the backend refuses duplicates, so the port
## reads for itself, strictly (RFC 8259):
##   - an integer literal (no `.`, no exponent) in the range of a 64-bit integer is an int, any other number
##     is a float;
##   - a duplicate key, a trailing comma, a leading zero, a control character in a string, an unknown escape,
##     text after the value, and containers nested deeper than MAX_DEPTH are errors;
##   - a `\u0000` escape is an error (a NUL cannot be held in a Godot 3 String), as is a byte order mark before the value;
##   - a lone surrogate escape is kept as that code point, so a validator can refuse the label.
## Result of `parse`: {"ok", "value", "line"}; `line` is the 1-based line of the first error, 0 when ok.

## Containers nested at most this deep (the formats need 6). Each level costs two script frames, and GDScript 1 allows
## 1024 by default (`debug/settings/gdscript/max_call_stack`), so the limit is far below the stack, not at it.
const MAX_DEPTH = 128
const ESCAPES = {"\"": 34, "\\": 92, "/": 47, "b": 8, "f": 12, "n": 10, "r": 13, "t": 9}
const HEX = "0123456789abcdef"
const MAX_INT = "9223372036854775807"
const MIN_INT = "9223372036854775808"

var _text := ""
var _at := 0
var _error_at := -1


func parse(text: String) -> Dictionary:
	_text = text
	_at = 0
	_error_at = -1
	var value = _value(0)
	_space()
	if _error_at < 0 and _at < _text.length():
		_fail()
	if _error_at >= 0:
		return {"ok": false, "value": null, "line": _text.left(_error_at).split("\n").size()}
	return {"ok": true, "value": value, "line": 0}


func _fail() -> void:
	if _error_at < 0:
		_error_at = _at


func _peek() -> String:
	return _text[_at] if _at < _text.length() else ""


func _space() -> void:
	while _at < _text.length() and " \t\n\r".find(_text[_at]) != -1:
		_at += 1


func _value(depth: int):
	_space()
	var c := _peek()
	if c == "":
		_fail()
		return null
	if c == "{":
		return _object(depth)
	if c == "[":
		return _array(depth)
	if c == "\"":
		return _string()
	if c == "t":
		return _word("true", true)
	if c == "f":
		return _word("false", false)
	if c == "n":
		return _word("null", null)
	return _number()


func _word(word: String, value):
	if _text.substr(_at, word.length()) != word:
		_fail()
		return null
	_at += word.length()
	return value


func _object(depth: int):
	if depth >= MAX_DEPTH:
		_fail()
		return null
	_at += 1
	var members := {}
	_space()
	if _peek() == "}":
		_at += 1
		return members
	while true:
		_space()
		if _peek() != "\"":
			_fail()
			return null
		var key := _string()
		if _error_at >= 0:
			return null
		if members.has(key):
			_fail()
			return null
		_space()
		if _peek() != ":":
			_fail()
			return null
		_at += 1
		var value = _value(depth + 1)
		if _error_at >= 0:
			return null
		members[key] = value
		_space()
		var c := _peek()
		if c == ",":
			_at += 1
		elif c == "}":
			_at += 1
			return members
		else:
			_fail()
			return null
	return null


func _array(depth: int):
	if depth >= MAX_DEPTH:
		_fail()
		return null
	_at += 1
	var items := []
	_space()
	if _peek() == "]":
		_at += 1
		return items
	while true:
		var value = _value(depth + 1)
		if _error_at >= 0:
			return null
		items.append(value)
		_space()
		var c := _peek()
		if c == ",":
			_at += 1
		elif c == "]":
			_at += 1
			return items
		else:
			_fail()
			return null
	return null


func _string() -> String:
	_at += 1
	var parts := PoolStringArray()
	var run := _at
	while _at < _text.length():
		var c := _text.ord_at(_at)
		if c == 34:
			parts.append(_text.substr(run, _at - run))
			_at += 1
			return parts.join("")
		if c < 32:
			_fail()
			return ""
		if c == 92:
			parts.append(_text.substr(run, _at - run))
			_at += 1
			parts.append(_escape())
			if _error_at >= 0:
				return ""
			run = _at
		else:
			_at += 1
	_fail()
	return ""


func _escape() -> String:
	var c := _peek()
	if c != "" and ESCAPES.has(c):
		_at += 1
		return char(ESCAPES[c])
	if c != "u":
		_fail()
		return ""
	_at += 1
	var code := _hex4()
	if code < 0:
		return ""
	if code == 0:
		# char(0) is the empty string in Godot 3, so a NUL would vanish and "a\u0000b" would read as "ab".
		_at -= 4
		_fail()
		return ""
	if code >= 0xd800 and code <= 0xdbff and _text.substr(_at, 2) == "\\u":
		var saved := _at
		_at += 2
		var low := _hex4()
		if low >= 0xdc00 and low <= 0xdfff:
			return char(0x10000 + ((code - 0xd800) << 10) + (low - 0xdc00))
		_error_at = -1
		_at = saved
	return char(code)


## Four hex digits at the cursor as a number, or -1 (and an error) when they are not four hex digits.
func _hex4() -> int:
	var code := 0
	for i in 4:
		var digit := HEX.find(_peek().to_lower()) if _peek() != "" else -1
		if digit < 0:
			_fail()
			return -1
		code = code * 16 + digit
		_at += 1
	return code


func _digits() -> int:
	var count := 0
	while _peek() != "" and _peek() >= "0" and _peek() <= "9":
		_at += 1
		count += 1
	return count


func _number():
	var start := _at
	var negative := _peek() == "-"
	if negative:
		_at += 1
	var integral := 0
	if _peek() == "0":
		_at += 1
		integral = 1
	else:
		integral = _digits()
	if integral == 0:
		_fail()
		return null
	var is_float := false
	if _peek() == ".":
		is_float = true
		_at += 1
		if _digits() == 0:
			_fail()
			return null
	if _peek() == "e" or _peek() == "E":
		is_float = true
		_at += 1
		if _peek() == "+" or _peek() == "-":
			_at += 1
		if _digits() == 0:
			_fail()
			return null
	var literal := _text.substr(start, _at - start)
	if is_float:
		return literal.to_float()
	var digits := literal.trim_prefix("-")
	if digits.length() < 19:
		return literal.to_int()
	var limit := MIN_INT if negative else MAX_INT
	if digits.length() > 19 or digits > limit:
		return literal.to_float()
	if negative and digits == MIN_INT:
		return -9223372036854775807 - 1
	return literal.to_int()
