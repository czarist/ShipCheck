extends RefCounted
## The base of every test file of tests/unit: assertions that record a failure instead of stopping (GDScript
## has no exceptions), read by tests/run.gd after each `test_*` method.

const REPO := "/repo"  # the read-only mounts of docker-compose.exporters.yml

var failures := PackedStringArray()
var assertions := 0


func check(condition: bool, message: String) -> void:
	assertions += 1
	if not condition:
		failures.append(message)


func equal(actual, expected, message: String = "") -> void:
	assertions += 1
	if typeof(actual) != typeof(expected) or actual != expected:
		failures.append("%s: expected %s, got %s" % [message, _shown(expected), _shown(actual)])


func _shown(value) -> String:
	var text := str(value)
	return text if text.length() <= 600 else text.left(600) + "..."


## The problems of a validator as [problem, pointer] pairs, for comparing with a vector.
static func pairs(problems: Array) -> Array:
	var out := []
	for problem in problems:
		out.append([problem.get("problem", problem.get("code")), problem.get("pointer", "")])
	return out


static func read_text(path: String) -> String:
	return FileAccess.get_file_as_string(path)


static func read_bytes(path: String) -> PackedByteArray:
	return FileAccess.get_file_as_bytes(path)


## A fresh empty folder under /tmp for one test.
static func scratch(name: String) -> String:
	var path := "/tmp/shipcheck-tests/" + name
	if DirAccess.dir_exists_absolute(path):
		OS.execute("rm", ["-rf", path])
	DirAccess.make_dir_recursive_absolute(path)
	return path


## Runs a script in a fresh Godot process on a pristine copy of the project (never the instrumented core):
## {"code", "output"}. `args` go after `--`. A `limit_seconds` above 0 runs it under `timeout`: a hang is code 124, not a stalled suite.
static func child(script: String, args: Array, name: String = "child-project", limit_seconds: int = 0) -> Dictionary:
	var project := scratch(name)
	OS.execute("cp", ["-R", REPO.path_join("exporters/godot/."), project])
	var output := []
	var arguments := ["--headless", "--path", project, "--script", script, "--"]
	arguments.append_array(args)
	var program := OS.get_executable_path()
	if limit_seconds > 0:
		arguments = [str(limit_seconds), program] + arguments
		program = "timeout"
	var code := OS.execute(program, arguments, output, true)
	return {"code": code, "output": "\n".join(output)}
