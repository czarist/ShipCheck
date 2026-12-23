extends Reference
## The model is plain data with the format's member names (docs/exporters.md 4.1): Dictionaries, Arrays,
## Strings, bools and ints. This turns JSON text (a conformance vector, a developer's table) into that data
## with the lane's own exact reader (`json_reader.gd`): Godot 3's `JSON.parse` makes every number a float,
## loses the low bits of an integer over 2^53 and accepts a duplicate key, none of which a format allows.
## An integer literal is an int, a number with a fraction or an exponent is a float, which a validator
## refuses as `wrong_type`.

const JsonReader = preload("res://addons/shipcheck/core/json_reader.gd")


## {"ok", "value", "line"}; `ok` is false when the text is not exactly one JSON value.
static func from_json(text: String) -> Dictionary:
	return JsonReader.new().parse(text)
