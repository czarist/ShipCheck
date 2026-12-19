extends RefCounted
## Reading the conformance vectors of exporters/conformance (docs/exporters.md 4.4), engine-free JSON that a
## second engine reads the same way: the index, the pins printed in the format documents, the document ->
## model conversion, and the patch operations of the invalid cases.

const Model = preload("res://addons/shipcheck/core/model.gd")

const ROOT := "/repo/exporters/conformance"
const DOCS := "/repo"


static func index() -> Dictionary:
	return load_json(ROOT.path_join("vectors.json"))


static func load_json(path: String):
	var parsed := Model.from_json(FileAccess.get_file_as_string(path))
	return parsed["value"]


## The size and SHA-256 that the format document prints for a vector: {"size", "sha256"} or {} when absent.
## `pin` is {"table": "<file name>"} (a row `| `<file>` ... | size | `sha` |`, docs/input-sequence.md 8.2)
## or {"profile": "<name>"} (the sentence "`<name>` **<size> bytes**, `<sha>`" of the other four).
static func printed(document: String, pin: Dictionary) -> Dictionary:
	var text := FileAccess.get_file_as_string(DOCS.path_join(document))
	var pattern := ""
	if pin.has("table"):
		pattern = "\\| `" + _escape(pin["table"]) + "`[^|]*\\| (\\d+) \\| `([0-9a-f]{64})` \\|"
	else:
		pattern = "`" + _escape(pin["profile"]) + "` \\*\\*(\\d+) bytes\\*\\*, `([0-9a-f]{64})`"
	var found := RegEx.create_from_string(pattern).search_all(text)
	if found.size() != 1:
		return {"matches": found.size()}
	return {"size": int(found[0].get_string(1)), "sha256": found[0].get_string(2), "matches": 1}


static func _escape(text: String) -> String:
	var out := ""
	for c in text:
		out += ("\\" + c) if ".-*+?()[]{}|^$\\".contains(c) else c
	return out


## The JSON block that follows `heading` in a document (the manifest of docs/manifest.md 8.2).
static func json_block(document: String, heading: String) -> String:
	var text := FileAccess.get_file_as_string(DOCS.path_join(document))
	var start := text.find(heading)
	var open := text.find("```json\n", start)
	var close := text.find("\n```", open + 8)
	if start < 0 or open < 0 or close < 0:
		return ""
	return text.substr(open + 8, close - open - 8)


## A parsed document as a model: `format` and `formatVersion` dropped (the writer adds them), and for the
## input sequence each decimal `v` turned into its count of millionths, by text (docs/input-sequence.md 3.1).
static func document_to_model(format: String, text: String) -> Dictionary:
	if format == "input_sequence":
		text = _millionths_text(text)
	var model: Dictionary = Model.from_json(text)["value"]
	model.erase("format")
	model.erase("formatVersion")
	return model


## Rewrites each row `[t,d,c,v]` of a recording so that `v` is an integer count of millionths.
static func _millionths_text(text: String) -> String:
	var rows := RegEx.create_from_string("\\[(\\d+),(\\d+),(\\d+),(-?)(\\d+)(?:\\.(\\d+))?\\]")
	var out := PackedStringArray()
	var at := 0
	for found in rows.search_all(text):
		out.append(text.substr(at, found.get_start() - at))
		var micro := int(found.get_string(5)) * 1000000 + int(found.get_string(6).rpad(6, "0"))
		var sign := "-" if found.get_string(4) == "-" and micro != 0 else ""
		out.append("[%s,%s,%s,%s%d]" % [found.get_string(1), found.get_string(2), found.get_string(3), sign, micro])
		at = found.get_end()
	out.append(text.substr(at))
	return "".join(out)


## A model as JSON for exporters/conformance: objects one member per line, an array of scalars on one line,
## any other array one item per line (so a row is one line). Members keep their order.
static func pretty(value, indent: String = "") -> String:
	var inner := indent + "  "
	if typeof(value) == TYPE_DICTIONARY:
		if value.is_empty():
			return "{}"
		var members := PackedStringArray()
		for key in value:
			members.append(inner + JSON.stringify(key) + ": " + pretty(value[key], inner))
		return "{\n" + ",\n".join(members) + "\n" + indent + "}"
	if typeof(value) == TYPE_ARRAY:
		var flat := true
		for item in value:
			flat = flat and typeof(item) != TYPE_ARRAY and typeof(item) != TYPE_DICTIONARY
		if flat:
			return JSON.stringify(value).replace(",", ", ") if not _has_string(value) else _strings(value)
		var items := PackedStringArray()
		for item in value:
			items.append(inner + (_row(item) if _is_row(item) else pretty(item, inner)))
		return "[\n" + ",\n".join(items) + "\n" + indent + "]"
	return JSON.stringify(value)


static func _has_string(values: Array) -> bool:
	for value in values:
		if typeof(value) == TYPE_STRING:
			return true
	return false


static func _strings(values: Array) -> String:
	var parts := PackedStringArray()
	for value in values:
		parts.append(JSON.stringify(value))
	return "[" + ", ".join(parts) + "]"


static func _is_row(value) -> bool:
	if typeof(value) != TYPE_ARRAY:
		return false
	for item in value:
		if typeof(item) != TYPE_INT:
			return false
	return true


static func _row(values: Array) -> String:
	var parts := PackedStringArray()
	for value in values:
		parts.append(str(value))
	return "[" + ",".join(parts) + "]"


## Applies the operations of an invalid case, in order, to a deep copy of `base`. `ops` is a list of:
##   ["set", pointer, value]                 sets a member or an item (an index equal to the size appends)
##   ["remove", pointer]                     removes a member or an item
##   ["fill", pointer, count, item, vary]    the array at pointer becomes `count` copies of `item`; `vary` is
##                                           an optional list of [key, step]: an int step adds `step * i` to
##                                           item[key]; "suffix" appends the copy's number i; "previous"
##                                           appends i - 1 and removes the key from copy 0. The key "" is
##                                           the item itself (an array of strings).
static func patched(base, case: Dictionary):
	var model = base.duplicate(true) if typeof(base) in [TYPE_ARRAY, TYPE_DICTIONARY] else base
	for op in case.get("ops", []):
		if op[0] == "set":
			model = _set_at(model, _tokens(op[1]), op[2])
		elif op[0] == "remove":
			var tokens := _tokens(op[1])
			var parent = _node_at(model, tokens.slice(0, tokens.size() - 1))
			if typeof(parent) == TYPE_DICTIONARY:
				parent.erase(tokens[-1])
			else:
				parent.remove_at(int(tokens[-1]))
		else:
			model = _set_at(model, _tokens(op[1]), _copies(op[2], op[3], op[4] if op.size() > 4 else []))
	return model


static func _copies(count: int, template, vary: Array) -> Array:
	var items := []
	items.resize(count)
	for i in count:
		var item = template.duplicate(true) if typeof(template) in [TYPE_ARRAY, TYPE_DICTIONARY] else template
		for rule in vary:
			item = _varied(item, rule[0], rule[1], i)
		items[i] = item
	return items


static func _varied(item, key, step, i: int):
	var value = item if typeof(key) == TYPE_STRING and key == "" else item[key]
	if typeof(step) == TYPE_STRING and step == "previous" and i == 0:
		item.erase(key)
		return item
	if typeof(step) == TYPE_STRING:
		value = value + str(i if step == "suffix" else i - 1)
	else:
		value = value + i * step
	if typeof(key) == TYPE_STRING and key == "":
		return value
	item[key] = value
	return item


static func _tokens(pointer: String) -> Array:
	var tokens := []
	for token in pointer.substr(1).split("/"):
		tokens.append(token.replace("~1", "/").replace("~0", "~"))
	return tokens


static func _node_at(model, tokens: Array):
	var node = model
	for token in tokens:
		node = node[token] if typeof(node) == TYPE_DICTIONARY else node[int(token)]
	return node


static func _set_at(model, tokens: Array, value):
	if tokens.is_empty() or (tokens.size() == 1 and tokens[0] == ""):
		return value
	var parent = _node_at(model, tokens.slice(0, tokens.size() - 1))
	var last = tokens[-1]
	if typeof(parent) == TYPE_DICTIONARY:
		parent[last] = value
	elif int(last) == parent.size():
		parent.append(value)
	else:
		parent[int(last)] = value
	return model
