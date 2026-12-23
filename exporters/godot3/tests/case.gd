extends Reference
## The base of every test file of tests/unit: assertions that record a failure instead of stopping (GDScript
## has no exceptions), read by tests/run.gd after each `test_*` method.
##
## Godot 3 compares a Dictionary by reference (`{"a": [1]} == {"a": [1]}` is false), so `equal` compares by
## value with `same`, and a Pool array element by element.

const REPO = "/repo"  # the read-only mounts of docker-compose.exporters.yml

var failures := PoolStringArray()
var assertions := 0


func check(condition: bool, message: String) -> void:
	assertions += 1
	if not condition:
		failures.append(message)


func equal(actual, expected, message: String = "") -> void:
	assertions += 1
	if not same(actual, expected):
		failures.append("%s: expected %s, got %s" % [message, _shown(expected), _shown(actual)])


func _shown(value) -> String:
	var text := str(value)
	return text if text.length() <= 600 else text.left(600) + "..."


## Equal by value and by type (1 is not 1.0), arrays and dictionaries deep.
static func same(a, b) -> bool:
	if typeof(a) != typeof(b):
		return false
	if typeof(a) == TYPE_DICTIONARY:
		if a.size() != b.size():
			return false
		for key in a:
			if not b.has(key) or not same(a[key], b[key]):
				return false
		return true
	if typeof(a) == TYPE_ARRAY or typeof(a) == TYPE_RAW_ARRAY or typeof(a) == TYPE_STRING_ARRAY or typeof(a) == TYPE_INT_ARRAY:
		if a.size() != b.size():
			return false
		for i in a.size():
			if not same(a[i], b[i]):
				return false
		return true
	return a == b


## The problems of a validator as [problem, pointer] pairs, for comparing with a vector.
static func pairs(problems: Array) -> Array:
	var out := []
	for problem in problems:
		out.append([problem.get("problem", problem.get("code")), problem.get("pointer", "")])
	return out


static func read_bytes(path: String) -> PoolByteArray:
	var file := File.new()
	if file.open(path, File.READ) != OK:
		return PoolByteArray()
	var data := file.get_buffer(file.get_len())
	file.close()
	return data


## The whole file as text, by its bytes (File.get_as_text re-splits lines).
static func read_text(path: String) -> String:
	return read_bytes(path).get_string_from_utf8()


static func write_bytes(path: String, data: PoolByteArray) -> void:
	var file := File.new()
	file.open(path, File.WRITE)
	file.store_buffer(data)
	file.close()


static func write_text(path: String, text: String) -> void:
	write_bytes(path, text.to_utf8())


static func file_exists(path: String) -> bool:
	return File.new().file_exists(path)


## The sorted names of the files (or, with `folders`, of the sub-folders) of a folder.
static func names(folder: String, folders: bool = false) -> Array:
	var found := []
	var dir := Directory.new()
	if dir.open(folder) != OK:
		return found
	dir.list_dir_begin(true, true)
	var name := dir.get_next()
	while name != "":
		if dir.current_is_dir() == folders:
			found.append(name)
		name = dir.get_next()
	dir.list_dir_end()
	found.sort()
	return found


## The sorted names of the sub-folders of a folder.
static func folders(folder: String) -> Array:
	return names(folder, true)


static func make_dirs(path: String) -> void:
	Directory.new().make_dir_recursive(path)


static func dir_exists(path: String) -> bool:
	return Directory.new().dir_exists(path)


static func remove_file(path: String) -> void:
	Directory.new().remove(path)


static func rename_file(from: String, to: String) -> void:
	Directory.new().rename(from, to)


static func copy_file(from: String, to: String) -> void:
	Directory.new().copy(from, to)


## `part` repeated `count` times (Godot 3's String has no `repeat`).
static func rep(part: String, count: int) -> String:
	var text := ""
	for i in count:
		text += part
	return text


## The value of `key` of every dictionary of `items`.
static func column(items: Array, key: String) -> Array:
	var found := []
	for item in items:
		found.append(item[key])
	return found


## A fresh empty folder under /tmp for one test.
static func scratch(name: String) -> String:
	var path := "/tmp/shipcheck-tests/" + name
	if Directory.new().dir_exists(path):
		OS.execute("rm", ["-rf", path], true)
	Directory.new().make_dir_recursive(path)
	return path


static func regex(pattern: String) -> RegEx:
	var compiled := RegEx.new()
	compiled.compile(pattern)
	return compiled


## Whether `text` holds `part` (Godot 3 has no `String.contains`).
static func has(text: String, part: String) -> bool:
	return text.find(part) != -1


## Runs a script in a fresh Godot process on a pristine copy of the project (never the instrumented core):
## {"code", "output"}. `args` go after `--`. A `limit_seconds` above 0 runs it under `timeout`: a hang is code 124, not a stalled suite.
static func child(script: String, args: Array, name: String = "child-project", limit_seconds: int = 0) -> Dictionary:
	var project := scratch(name)
	OS.execute("cp", ["-R", REPO.plus_file("exporters/godot3/."), project], true)
	var output := []
	var arguments := ["--path", project, "--script", script, "--"]
	arguments.append_array(args)
	var program := OS.get_executable_path()
	if limit_seconds > 0:
		arguments = [str(limit_seconds), program] + arguments
		program = "timeout"
	var code := OS.execute(program, arguments, true, output, true)
	return {"code": code, "output": PoolStringArray(output).join("\n")}


## How many times `part` occurs in `text`. Godot 3's `String.count` is quadratic (a 400 KB text takes 0.6 s, a 6 MB one
## minutes), so a count of a large text is a split, which is linear.
static func occurrences(text: String, part: String) -> int:
	return text.split(part, true).size() - 1


## The last `count` characters of `text` (Godot 3's `String.right` counts from the start).
static func tail(text: String, count: int) -> String:
	return text.substr(max(0, text.length() - count), count)
