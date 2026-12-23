extends Reference
## Reading GDScript source as text for the parity tests (docs/exporters.md 12.4): the same message codes and
## texts, the same limits (constants) and the same public function names in the Godot 4.8 core and the Godot 3
## core. Works on source text only, so it reads the 4.8 files without running any of them. The two dialects
## spell a constant differently (`const A := 1` and `const A = 1`), so a constant is compared as its name and
## the text of its value, comments dropped and runs of white space made one space.


## Every `.gd` file below `folder`, as a path relative to it (`formats/manifest.gd`), sorted.
static func files(folder: String, below: String = "") -> Array:
	var found := []
	var dir := Directory.new()
	if dir.open(folder.plus_file(below)) != OK:
		return found
	dir.list_dir_begin(true, true)
	var name := dir.get_next()
	while name != "":
		var relative := below.plus_file(name) if below != "" else name
		if dir.current_is_dir():
			found.append_array(files(folder, relative))
		elif name.ends_with(".gd"):
			found.append(relative)
		name = dir.get_next()
	dir.list_dir_end()
	found.sort()
	return found


## `line` without its trailing `#` comment (a `#` inside a string stays).
static func code(line: String) -> String:
	var quote := ""
	var i := 0
	while i < line.length():
		var c := line[i]
		if quote != "":
			if c == "\\":
				i += 1
			elif c == quote:
				quote = ""
		elif c == "\"" or c == "'":
			quote = c
		elif c == "#":
			return line.left(i)
		i += 1
	return line


## The bracket depth change of `line` (strings skipped).
static func depth_change(line: String) -> int:
	var quote := ""
	var depth := 0
	var i := 0
	while i < line.length():
		var c := line[i]
		if quote != "":
			if c == "\\":
				i += 1
			elif c == quote:
				quote = ""
		elif c == "\"" or c == "'":
			quote = c
		elif c == "(" or c == "[" or c == "{":
			depth += 1
		elif c == ")" or c == "]" or c == "}":
			depth -= 1
		i += 1
	return depth


## {name: value text} of the top-level constants that are not private (`_`), not a `preload` and not a path:
## the limits, the grammars, the tables. A constant that spans lines is read to the bracket that closes it.
static func constants(source: String) -> Dictionary:
	var found := {}
	var header := RegEx.new()
	header.compile("^const\\s+([A-Za-z0-9_]+)\\s*(?::\\s*[A-Za-z]+)?\\s*:?=\\s*(.*)$")
	var lines := source.split("\n")
	var at := 0
	while at < lines.size():
		var matched := header.search(lines[at])
		at += 1
		if matched == null:
			continue
		var name := matched.get_string(1)
		var value := code(matched.get_string(2)).strip_edges()
		var depth := depth_change(value)
		while depth > 0 and at < lines.size():
			var more := code(lines[at]).strip_edges()
			value += " " + more
			depth += depth_change(more)
			at += 1
		if name.begins_with("_") or value.find("preload(") != -1:
			continue
		found[name] = squash(value)
	return found


## White space outside strings made one space, and nothing around brackets and commas.
static func squash(text: String) -> String:
	var out := ""
	var quote := ""
	var i := 0
	while i < text.length():
		var c := text[i]
		if quote != "":
			out += c
			if c == "\\" and i + 1 < text.length():
				i += 1
				out += text[i]
			elif c == quote:
				quote = ""
		elif c == "\"" or c == "'":
			quote = c
			out += c
		elif c == " " or c == "\t":
			if not out.ends_with(" ") and not out.ends_with(",") and out != "":
				out += " "
		else:
			out += c
		i += 1
	return out.replace("[ ", "[").replace(" ]", "]").replace("{ ", "{").replace(" }", "}").replace("( ", "(").replace(" )", ")").strip_edges()


## The names of the public functions (`func name(`, `static func name(`), in the order written.
static func functions(source: String) -> Array:
	var found := []
	var header := RegEx.new()
	header.compile("^(?:static\\s+)?func\\s+([a-z][A-Za-z0-9_]*)\\s*\\(")
	for line in source.split("\n"):
		var matched := header.search(line)
		if matched != null:
			found.append(matched.get_string(1))
	return found


## {code: text source} of the `TEXTS` table of a messages file: the raw source of each entry (the line after the
## key), so the quotes and escapes are compared as written.
static func texts(source: String) -> Dictionary:
	var found := {}
	var entry := RegEx.new()
	entry.compile("^\\t\"(exporter\\.[a-z_]+)\":\\s*(.*),$")
	for line in source.split("\n"):
		var matched := entry.search(line)
		if matched != null:
			found[matched.get_string(1)] = matched.get_string(2)
	return found
