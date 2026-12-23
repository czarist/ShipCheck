extends SceneTree
## The lane's own test runner for Godot 3 (no third-party test framework; docs/exporters.md 6.2, EX-9, 12.5):
##     godot --path <project> --script res://tests/run.gd -- [--filter <text>] [--coverage <map.json>]
## Runs every `test_*` method of every tests/unit/test_*.gd, in file order. A test fails on a failed assertion
## and when it made no assertion. With --coverage it then applies the gate of DECISIONS.md #52 to the
## instrumented core. Exit code: 0 all passed (and the gate held), 1 a test failed, 3 the gate failed, 2 the
## runner itself broke.
##
## Godot 3 has no `OS.add_logger`: an error the engine logs while a test runs cannot be read here, so
## tools/run-tests.sh reads the whole output and fails on any `ERROR:` or `SCRIPT ERROR:` line, naming the
## last `[test]` line printed before it (this runner prints one before every test).

const Counter = preload("res://tests/counting/counter.gd")
const UNIT = "res://tests/unit"
const GATE = 80.0

var exit_code = 2
var finished := false


## The tests run on the first frame; an error inside the runner aborts only `_run`, never this frame, so
## the process always ends (with exit code 2 when `_run` did not finish).
func _idle(_delta) -> bool:
	if not finished:
		finished = true
		exit_code = _run(_user_args())
		# A runtime error inside `_run` makes it return null: that is a broken runner, exit code 2, never a hang.
		quit(exit_code if typeof(exit_code) == TYPE_INT else 2)
	return true


## The arguments after the first `--` (Godot 3 has no `OS.get_cmdline_user_args`).
static func _user_args() -> Array:
	var all := Array(OS.get_cmdline_args())
	var at := all.find("--")
	var found := []
	if at >= 0:
		for i in range(at + 1, all.size()):
			found.append(all[i])
	return found


func _run(args: Array) -> int:
	var filter := _option(args, "--filter")
	var map_path := _option(args, "--coverage")
	var map := {}
	if map_path != "":
		# Godot's own reader (floats, which `int()` turns back): the core is instrumented here and its hits are not ready yet.
		map = JSON.parse(_read(map_path)).result
		var sizes := []
		for file in map["files"]:
			sizes.append(int(file["size"]))
		Counter.prepare(sizes)
	var started := OS.get_ticks_msec()
	var passed := 0
	var failed := PoolStringArray()
	var files := []
	var dir := Directory.new()
	dir.open(UNIT)
	dir.list_dir_begin(true, true)
	var entry := dir.get_next()
	while entry != "":
		files.append(entry)
		entry = dir.get_next()
	files.sort()
	for name in files:
		if not (name.begins_with("test_") and name.ends_with(".gd")):
			continue
		var script = load(UNIT.plus_file(name))
		if script == null or not script.can_instance():
			failed.append(name + ": the test file does not load")
			continue
		var tests := []
		for method in script.get_script_method_list():
			var test: String = method["name"]
			if test.begins_with("test_") and (filter == "" or (name + ":" + test).find(filter) != -1):
				tests.append(test)
		tests.sort()
		for test in tests:
			print("[test] %s:%s" % [name, test])
			var problem := _one(script, test)
			if problem == "":
				passed += 1
			else:
				failed.append("%s:%s: %s" % [name, test, problem])
	for line in failed:
		print("FAIL " + line)
	print("tests: %d passed, %d failed (%d ms)" % [passed, failed.size(), OS.get_ticks_msec() - started])
	if not failed.empty() or passed == 0:
		return 1
	if map_path != "":
		return 0 if _gate(map) else 3
	return 0


func _one(script, test: String) -> String:
	var case = script.new()
	case.call(test)
	if not case.failures.empty():
		return case.failures.join(" | ")
	if case.assertions == 0:
		return "no assertion ran"
	return ""


static func _read(path: String) -> String:
	var file := File.new()
	if file.open(path, File.READ) != OK:
		return ""
	var text := file.get_buffer(file.get_len()).get_string_from_utf8()
	file.close()
	return text


static func _option(args: Array, name: String) -> String:
	var at := args.find(name)
	return args[at + 1] if at >= 0 and at + 1 < args.size() else ""


## Lines: executed over executable. Methods: methods with at least one executed line over methods. Classes
## (one per script; a script without a method, such as version.gd, has no code to count and is left out):
## at least one method executed and at least 80% of its methods fully executed (AGENTS.md coverage rule).
func _gate(map: Dictionary) -> bool:
	var totals := {"lines": [0, 0], "methods": [0, 0], "classes": [0, 0]}
	print("coverage of the engine-free core (lines, methods, classes):")
	for id in map["files"].size():
		var file: Dictionary = map["files"][id]
		var hit: Array = Counter.hits[id]
		var lines := [0, file["lines"].size()]
		for line in file["lines"]:
			lines[0] += 1 if hit[int(line)] else 0
		var methods := [0, file["methods"].size()]
		var full := 0
		for method in file["methods"]:
			var ran := 0
			for line in method["lines"]:
				ran += 1 if hit[int(line)] else 0
			methods[0] += 1 if ran > 0 else 0
			full += 1 if ran == method["lines"].size() else 0
		if methods[1] == 0:
			continue
		var covered: bool = methods[0] > 0 and full * 100 >= 80 * methods[1]
		totals["lines"][0] += lines[0]
		totals["lines"][1] += lines[1]
		totals["methods"][0] += methods[0]
		totals["methods"][1] += methods[1]
		totals["classes"][0] += 1 if covered else 0
		totals["classes"][1] += 1
		print("  %-60s %4d/%-4d %3d/%-3d %s" % [file["path"], lines[0], lines[1], methods[0], methods[1], "covered" if covered else "NOT covered (%d of %d methods fully executed)" % [full, methods[1]]])
		if not covered:
			var missed := []
			for line in file["lines"]:
				if not hit[int(line)]:
					missed.append(int(line))
			print("      lines never executed: " + str(missed))
	var held := true
	for measure in ["lines", "methods", "classes"]:
		var pair: Array = totals[measure]
		var percent: float = 100.0 * pair[0] / max(pair[1], 1)
		held = held and percent >= GATE
		print("  %-8s %6.2f%% (%d of %d) %s" % [measure, percent, pair[0], pair[1], "ok" if percent >= GATE else "BELOW 80%"])
	print("coverage gate: " + ("held" if held else "FAILED"))
	return held
