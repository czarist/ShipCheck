extends RefCounted
## The line counter of the coverage gate (DECISIONS.md #52, docs/exporters.md EX-6 (b)): no licence-clean
## GDScript coverage tool is used, so the test runner counts by itself. Each script of the engine-free core
## is copied into the test project with one counter call inserted before every statement of a function body:
##
##     <indent>__SCC.h(<file>, <line>)      before the statement on line <line> of the original source
##
## A statement is a line inside a `func` body that starts at bracket depth 0 and is not a comment, a blank
## line, an annotation, `elif ...:` or `else:` (a call cannot stand before those; their bodies are counted).
## Lines are counted by their number in the original file. The rules the core follows so this stays exact
## are refused loudly here instead of being measured wrongly: tab indentation, `extends RefCounted` on line
## 1, no one-line `func`, no signature over several lines, no inner `class`, no `match`, no `"""` string.

const COUNTER := "const __SCC = preload(\"res://tests/counting/counter.gd\")"


## {"ok", "error", "source" (the instrumented text), "lines" [numbers], "methods" [{"name", "lines"}]}.
static func instrument(text: String, file_id: int) -> Dictionary:
	var lines := text.split("\n")
	if lines.is_empty() or lines[0].strip_edges() != "extends RefCounted":
		return _error("line 1 must be `extends RefCounted`")
	var out := PackedStringArray([lines[0], COUNTER])
	var executable := []
	var methods := []
	var method = null
	var depth := 0
	var continued := false
	for i in range(1, lines.size()):
		var line: String = lines[i]
		var number := i + 1
		var starts := depth == 0 and not continued
		var scan := _scan(line, depth)
		if scan.has("error"):
			return _error("line %d: %s" % [number, scan["error"]])
		depth = scan["depth"]
		continued = scan["continued"]
		var stripped := line.strip_edges()
		if not starts or stripped == "" or stripped.begins_with("#"):
			out.append(line)
			continue
		var indent := _indent(line)
		if indent < 0:
			return _error("line %d: indent with tabs" % number)
		if method != null and indent <= method["indent"]:
			method = null
		var refused := _refused(stripped, scan)
		if refused != "":
			return _error("line %d: %s" % [number, refused])
		if stripped.begins_with("func ") or stripped.begins_with("static func "):
			method = {"name": _name(stripped), "indent": indent, "lines": []}
			methods.append(method)
		elif method != null and indent > method["indent"] and _statement(stripped):
			method["lines"].append(number)
			executable.append(number)
			out.append("\t".repeat(indent) + "__SCC.h(%d, %d)" % [file_id, number])
		out.append(line)
	var listed := []
	for m in methods:
		listed.append({"name": m["name"], "lines": m["lines"]})
	return {"ok": true, "error": "", "source": "\n".join(out), "lines": executable, "methods": listed}


static func _error(message: String) -> Dictionary:
	return {"ok": false, "error": message, "source": "", "lines": [], "methods": []}


static func _statement(stripped: String) -> bool:
	if stripped.begins_with("@") or stripped.begins_with("elif ") or stripped.begins_with("elif("):
		return false
	return not (stripped == "else:" or stripped.begins_with("else:") or stripped.begins_with("else "))


static func _refused(stripped: String, scan: Dictionary) -> String:
	if stripped.begins_with("class ") or stripped.begins_with("match "):
		return "no inner class and no match in the core"
	if stripped.begins_with("func ") or stripped.begins_with("static func "):
		if scan["depth"] != 0 or scan["continued"]:
			return "a func signature on one line"
		if not scan["code"].strip_edges().ends_with(":"):
			return "no one-line func"
	return ""


static func _name(stripped: String) -> String:
	var after := stripped.substr(stripped.find("func ") + 5)
	return after.substr(0, after.find("(")).strip_edges()


## The number of leading tabs; -1 when the indentation has a space.
static func _indent(line: String) -> int:
	var count := 0
	while count < line.length() and line[count] == "\t":
		count += 1
	if count < line.length() and line[count] == " ":
		return -1
	return count


## The bracket depth after `line`, whether it ends with `\`, and its code without the comment.
static func _scan(line: String, depth: int) -> Dictionary:
	if line.contains("\"\"\"") or line.contains("'''"):
		return {"error": "no triple-quoted string"}
	var quote := ""
	var code := ""
	var i := 0
	while i < line.length():
		var c := line[i]
		if quote != "":
			if c == "\\":
				code += line.substr(i, 2)
				i += 2
				continue
			if c == quote:
				quote = ""
		elif c == "\"" or c == "'":
			quote = c
		elif c == "#":
			break
		elif c == "(" or c == "[" or c == "{":
			depth += 1
		elif c == ")" or c == "]" or c == "}":
			depth -= 1
		code += c
		i += 1
	if quote != "":
		return {"error": "a string that does not end on its line"}
	return {"depth": depth, "continued": code.strip_edges(false, true).ends_with("\\"), "code": code}
