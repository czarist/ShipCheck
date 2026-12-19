extends RefCounted
## The model is plain data with the format's member names (docs/exporters.md 4.1): Dictionaries,
## Arrays, Strings, bools and ints. This turns JSON text (a conformance vector, a developer's table) into
## that data. Godot's JSON parser returns every number as a float; a float that holds an integer of at most
## 2^53 - 1 becomes an int, any other float stays a float, which a validator refuses as `wrong_type`.

const MAX_SAFE := 9007199254740991


## {"ok", "value"}; `ok` is false when the text is not JSON.
static func from_json(text: String) -> Dictionary:
	var parser := JSON.new()
	if parser.parse(text) != OK:
		return {"ok": false, "value": null, "line": parser.get_error_line()}
	return {"ok": true, "value": integers(parser.data), "line": 0}


static func integers(value):
	if typeof(value) == TYPE_FLOAT:
		if value == floorf(value) and absf(value) <= MAX_SAFE:
			return int(value)
		return value
	if typeof(value) == TYPE_ARRAY:
		var items := []
		items.resize(value.size())
		for i in value.size():
			items[i] = integers(value[i])
		return items
	if typeof(value) == TYPE_DICTIONARY:
		var members := {}
		for key in value:
			members[key] = integers(value[key])
		return members
	return value
