extends "res://tests/case.gd"
## The line counter of the coverage gate (tests/counting/instrumenter.gd): which lines it counts, where it
## puts the calls, and the source shapes it refuses instead of measuring them wrongly.

const Instrumenter = preload("res://tests/counting/instrumenter.gd")


func _source(lines: Array) -> String:
	return "\n".join(PackedStringArray(lines))


func test_statements_of_a_body_are_counted_by_their_line() -> void:
	var source := _source([
		"extends RefCounted",
		"## A comment.",
		"const A := [1,",
		"\t2]",
		"",
		"static func f(x: int) -> int:",
		"\t# a comment",
		"\tvar y := {\"a\": [",
		"\t\tx]}",
		"\tif x > 0:",
		"\t\treturn 1",
		"\telif x < 0:",
		"\t\treturn -1",
		"\telse:",
		"\t\tpass",
		"\treturn \"#(\" + \\",
		"\t\t\"x\"",
		"",
		"func g() -> void:",
		"\t@warning_ignore(\"unused\")",
		"\tvar z := 1",
	])
	var result := Instrumenter.instrument(source, 4)
	check(result["ok"], "instrumented: " + result["error"])
	equal(result["lines"], [8, 10, 11, 13, 15, 16, 21], "the counted lines")
	equal(result["methods"], [{"name": "f", "lines": [8, 10, 11, 13, 15, 16]}, {"name": "g", "lines": [21]}], "the methods")
	var out: PackedStringArray = result["source"].split("\n")
	equal(out[0], "extends RefCounted", "line 1 kept")
	equal(out[1], Instrumenter.COUNTER, "the counter after line 1")
	check(out.has("\t__SCC.h(4, 8)"), "a call before line 8")
	check(out.has("\t\t__SCC.h(4, 11)"), "a call at the body's indent")
	check(not result["source"].contains("__SCC.h(4, 9)"), "no call inside brackets")
	check(not result["source"].contains("__SCC.h(4, 17)"), "no call after a backslash")
	equal(out.size(), source.split("\n").size() + 1 + 7, "one line per call and the counter")


func test_the_shapes_it_refuses() -> void:
	var cases := {
		"line 1 must be `extends RefCounted`": ["extends Node", "func f():", "\tpass"],
		"line 2: indent with tabs": ["extends RefCounted", "  var x := 1"],
		"line 2: no inner class and no match in the core": ["extends RefCounted", "class A:"],
		"line 3: no inner class and no match in the core": ["extends RefCounted", "func f(x):", "\tmatch x:", "\t\t1: pass"],
		"line 2: no one-line func": ["extends RefCounted", "func f(): pass"],
		"line 2: no triple-quoted string": ["extends RefCounted", "\"\"\"doc\"\"\""],
		"line 3: a string that does not end on its line": ["extends RefCounted", "func f():", "\tvar s := \"abc"],
	}
	for expected in cases:
		var result := Instrumenter.instrument(_source(cases[expected]), 0)
		equal(result["ok"], false, expected)
		equal(result["error"], expected, "the message")
		equal(result["source"], "", "no source")


func test_a_signature_over_several_lines_is_refused() -> void:
	var result := Instrumenter.instrument(_source(["extends RefCounted", "static func f(a: int,", "\t\tb: int) -> void:", "\tpass"]), 0)
	equal(result["ok"], false, "refused")


func test_the_counter_counts_hits() -> void:
	var Counter = preload("res://tests/counting/counter.gd")
	var saved = Counter.hits.duplicate(true)
	Counter.prepare([3, 2])
	Counter.h(0, 2)
	Counter.h(0, 2)
	Counter.h(1, 1)
	equal(Counter.hits[0], [false, false, true, false], "file 0: line 2 ran")
	equal(Counter.hits[1], [false, true, false], "file 1: line 1 ran")
	Counter.hits = saved
