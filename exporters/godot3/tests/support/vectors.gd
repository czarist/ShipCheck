extends Reference
## Reading the conformance vectors of exporters/conformance (docs/exporters.md 4.4, 12.4), engine-free JSON that
## a second engine reads the same way: the index, the pins printed in the format documents, the document ->
## model conversion, and the patch operations of the invalid cases. The same operations as the Godot 4.8 tree's
## `tests/support/vectors.gd`, written for GDScript 1 (an inclusive `slice`, no negative index, no `rpad`).

const Model = preload("res://addons/shipcheck/core/model.gd")

const ROOT = "/repo/exporters/conformance"
const DOCS = "/repo"


static func read_text(path: String) -> String:
	var file := File.new()
	if file.open(path, File.READ) != OK:
		return ""
	var text := file.get_buffer(file.get_len()).get_string_from_utf8()
	file.close()
	return text


static func index() -> Dictionary:
	return load_json(ROOT.plus_file("vectors.json"))


static func load_json(path: String):
	var parsed := Model.from_json(read_text(path))
	return parsed["value"]


## The size and SHA-256 that the format document prints for a vector: {"size", "sha256"} or {"matches": n}
## when it is not printed exactly once. `pin` is {"table": "<file name>"} (a row `| `<file>` ... | size | `sha` |`,
## docs/input-sequence.md 8.2) or {"profile": "<name>"} (the sentence "`<name>` **<size> bytes**, `<sha>`").
static func printed(document: String, pin: Dictionary) -> Dictionary:
	var text := read_text(DOCS.plus_file(document))
	var pattern := ""
	if pin.has("table"):
		pattern = "\\| `" + _escape(pin["table"]) + "`[^|]*\\| (\\d+) \\| `([0-9a-f]{64})` \\|"
	else:
		pattern = "`" + _escape(pin["profile"]) + "` \\*\\*(\\d+) bytes\\*\\*, `([0-9a-f]{64})`"
	var regex := RegEx.new()
	regex.compile(pattern)
	var found := regex.search_all(text)
	if found.size() != 1:
		return {"matches": found.size()}
	return {"size": int(found[0].get_string(1)), "sha256": found[0].get_string(2), "matches": 1}


static func _escape(text: String) -> String:
	var out := ""
	for i in text.length():
		var c := text[i]
		out += ("\\" + c) if ".-*+?()[]{}|^$\\".find(c) != -1 else c
	return out


## The JSON block that follows `heading` in a document (the manifest of docs/manifest.md 8.2).
static func json_block(document: String, heading: String) -> String:
	var text := read_text(DOCS.plus_file(document))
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
		text = millionths_text(text)
	var model: Dictionary = Model.from_json(text)["value"]
	model.erase("format")
	model.erase("formatVersion")
	return model


## `text` padded on the right with `fill` to `width` characters.
static func rpad(text: String, width: int, fill: String) -> String:
	while text.length() < width:
		text += fill
	return text


## Rewrites each row `[t,d,c,v]` of a recording so that `v` is an integer count of millionths.
static func millionths_text(text: String) -> String:
	var rows := RegEx.new()
	rows.compile("\\[(\\d+),(\\d+),(\\d+),(-?)(\\d+)(?:\\.(\\d+))?\\]")
	var out := PoolStringArray()
	var at := 0
	for found in rows.search_all(text):
		out.append(text.substr(at, found.get_start() - at))
		var micro := int(found.get_string(5)) * 1000000 + int(rpad(found.get_string(6), 6, "0"))
		var minus := "-" if found.get_string(4) == "-" and micro != 0 else ""
		out.append("[%s,%s,%s,%s%d]" % [found.get_string(1), found.get_string(2), found.get_string(3), minus, micro])
		at = found.get_end()
	out.append(text.substr(at))
	return out.join("")


## Everything of `tokens` but the last (GDScript 1's `slice` includes its end, so a copy loop says it plainly).
static func _head(tokens: Array) -> Array:
	var head := []
	for i in range(tokens.size() - 1):
		head.append(tokens[i])
	return head


## Applies the operations of an invalid case, in order, to a deep copy of `base`. `ops` is a list of:
##   ["set", pointer, value]                 sets a member or an item (an index equal to the size appends)
##   ["remove", pointer]                     removes a member or an item
##   ["fill", pointer, count, item, vary]    the array at pointer becomes `count` copies of `item`; `vary` is
##                                           an optional list of [key, step]: an int step adds `step * i` to
##                                           item[key]; "suffix" appends the copy's number i; "previous"
##                                           appends i - 1 and removes the key from copy 0. The key "" is
##                                           the item itself (an array of strings).
static func patched(base, case: Dictionary):
	var model = base.duplicate(true) if typeof(base) == TYPE_ARRAY or typeof(base) == TYPE_DICTIONARY else base
	for op in case.get("ops", []):
		if op[0] == "set":
			model = _set_at(model, _tokens(op[1]), op[2])
		elif op[0] == "remove":
			var tokens := _tokens(op[1])
			var parent = _node_at(model, _head(tokens))
			var last = tokens[tokens.size() - 1]
			if typeof(parent) == TYPE_DICTIONARY:
				parent.erase(last)
			else:
				parent.remove(int(last))
		else:
			model = _set_at(model, _tokens(op[1]), _copies(op[2], op[3], op[4] if op.size() > 4 else []))
	return model


static func _copies(count: int, template, vary: Array) -> Array:
	var items := []
	items.resize(count)
	for i in count:
		var item = template.duplicate(true) if typeof(template) == TYPE_ARRAY or typeof(template) == TYPE_DICTIONARY else template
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
	if tokens.empty() or (tokens.size() == 1 and tokens[0] == ""):
		return value
	var parent = _node_at(model, _head(tokens))
	var last = tokens[tokens.size() - 1]
	if typeof(parent) == TYPE_DICTIONARY:
		parent[last] = value
	elif int(last) == parent.size():
		parent.append(value)
	else:
		parent[int(last)] = value
	return model
