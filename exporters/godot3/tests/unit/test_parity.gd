extends "res://tests/case.gd"
## Drift control between the two trees (docs/exporters.md 12.4, EX-19): the Godot 4.8 core is read as TEXT (the
## repository mounts it read-only, as the other runners do) and the Godot 3 core must say the same: the same
## `exporter.*` codes with the same English texts, the same limits (constants), the same file names and the
## same public function names. A difference is allowed only in tests/parity-allow.json, with its reason, and an
## entry there that no longer differs fails too, so the list cannot rot.

const Parity = preload("res://tests/support/parity.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")

const OLD = "/repo/exporters/godot/addons/shipcheck/core"
const NEW = "res://addons/shipcheck/core"


func _allow() -> Dictionary:
	return Model.from_json(read_text("res://tests/parity-allow.json"))["value"]


func _covered(relative: String, prefixes: Dictionary) -> bool:
	for prefix in prefixes:
		if relative.begins_with(prefix) or relative == prefix:
			return true
	return false


func test_the_core_files_are_the_same_but_for_the_allowed_ones() -> void:
	var allow := _allow()
	var old_files := Parity.files(OLD)
	var new_files := Parity.files(NEW)
	# The files this task ports exist in both trees (a missing mount would otherwise pass as "nothing to compare").
	for name in ["check.gd", "exporter.gd", "formats.gd", "hash.gd", "messages.gd", "model.gd", "problems.gd", "sink.gd", "text.gd", "version.gd", "formats/manifest.gd"]:
		check(old_files.has(name), name + " is in the 4.8 core")
		check(new_files.has(name), name + " is in the Godot 3 core")
	var old_only: Dictionary = allow["only_in_4_8"]
	var seen := {}
	for relative in old_files:
		if new_files.has(relative):
			check(not _covered(relative, old_only), relative + " exists in both, so it must leave only_in_4_8")
		else:
			check(_covered(relative, old_only), relative + " is only in the 4.8 core and is not allowed")
			for prefix in old_only:
				if relative.begins_with(prefix):
					seen[prefix] = true
	for prefix in old_only:
		if prefix.begins_with("_"):
			continue
		check(seen.has(prefix), prefix + " in only_in_4_8 matches no file any more")
	for relative in new_files:
		if not old_files.has(relative):
			check(allow["only_in_3"].has(relative), relative + " is only in the Godot 3 core and is not allowed")
	for relative in allow["only_in_3"]:
		check(new_files.has(relative) and not old_files.has(relative), relative + " in only_in_3 is not a Godot 3 only file")


func test_every_message_code_and_text_is_the_same() -> void:
	var old_texts := Parity.texts(read_text(OLD.plus_file("messages.gd")))
	var new_texts := Parity.texts(read_text(NEW.plus_file("messages.gd")))
	check(old_texts.size() >= 50, "the 4.8 table is read (%d codes)" % old_texts.size())
	equal(new_texts.keys().size(), old_texts.keys().size(), "the number of codes")
	for code in old_texts:
		check(new_texts.has(code), code + " is missing from the Godot 3 table")
		equal(new_texts.get(code), old_texts[code], code + ": the English text, as written")
	for code in new_texts:
		check(old_texts.has(code), code + " is only in the Godot 3 table")
	var old_order := old_texts.keys()
	var new_order := new_texts.keys()
	equal(new_order, old_order, "the codes in the same order")


func test_the_limits_and_grammars_are_the_same() -> void:
	var allow := _allow()
	var compared := 0
	for relative in Parity.files(NEW):
		if not Parity.files(OLD).has(relative):
			continue
		var old_constants := Parity.constants(read_text(OLD.plus_file(relative)))
		var new_constants := Parity.constants(read_text(NEW.plus_file(relative)))
		var only_old: Dictionary = allow["constants_only_in_4_8"].get(relative, {})
		var only_new: Dictionary = allow["constants_only_in_3"].get(relative, {})
		var differ: Dictionary = allow["constants_differ"].get(relative, {})
		for name in old_constants:
			if not new_constants.has(name):
				check(only_old.has(name), "%s: %s is only in the 4.8 core" % [relative, name])
			elif differ.has(name):
				check(new_constants[name] != old_constants[name], "%s: %s no longer differs, take it out of constants_differ" % [relative, name])
			else:
				equal(new_constants[name], old_constants[name], "%s: %s" % [relative, name])
				compared += 1
				check(not only_old.has(name), "%s: %s is in both, take it out of constants_only_in_4_8" % [relative, name])
		for name in new_constants:
			if not old_constants.has(name):
				check(only_new.has(name), "%s: %s is only in the Godot 3 core" % [relative, name])
		for name in only_old:
			check(old_constants.has(name) and not new_constants.has(name), "%s: %s in constants_only_in_4_8 is not 4.8 only" % [relative, name])
	check(compared >= 80, "the limits compared (%d constants)" % compared)


func test_the_public_functions_are_the_same() -> void:
	var allow := _allow()
	var compared := 0
	for relative in Parity.files(NEW):
		if not Parity.files(OLD).has(relative):
			continue
		var old_names := Parity.functions(read_text(OLD.plus_file(relative)))
		var new_names := Parity.functions(read_text(NEW.plus_file(relative)))
		var only_old: Dictionary = allow["functions_only_in_4_8"].get(relative, {})
		var only_new: Dictionary = allow["functions_only_in_3"].get(relative, {})
		for name in old_names:
			if new_names.has(name):
				compared += 1
				check(not only_old.has(name), "%s: %s() is in both, take it out of functions_only_in_4_8" % [relative, name])
			else:
				check(only_old.has(name), "%s: %s() is only in the 4.8 core" % [relative, name])
		for name in new_names:
			if not old_names.has(name):
				check(only_new.has(name), "%s: %s() is only in the Godot 3 core" % [relative, name])
		for name in only_old:
			check(old_names.has(name) and not new_names.has(name), "%s: %s() in functions_only_in_4_8 is not 4.8 only" % [relative, name])
	check(compared >= 60, "the functions compared (%d)" % compared)


## The allow-list cannot rot: every entry still describes a real, current difference, in both directions.
func test_every_allow_list_entry_still_applies() -> void:
	var allow := _allow()
	var old_files := Parity.files(OLD)
	var new_files := Parity.files(NEW)
	for kind in ["functions_only_in_4_8", "functions_only_in_3", "constants_only_in_4_8", "constants_only_in_3", "constants_differ"]:
		for relative in allow[kind]:
			if not (old_files.has(relative) and new_files.has(relative)):
				check(false, "%s: %s matches no file that is in both trees" % [kind, relative])
				continue
			var old_source := read_text(OLD.plus_file(relative))
			var new_source := read_text(NEW.plus_file(relative))
			var old_names: Array = Parity.functions(old_source) if kind.begins_with("functions") else Parity.constants(old_source).keys()
			var new_names: Array = Parity.functions(new_source) if kind.begins_with("functions") else Parity.constants(new_source).keys()
			for name in allow[kind][relative]:
				var reason: String = allow[kind][relative][name]
				check(reason.strip_edges() != "", "%s: %s %s has no reason" % [kind, relative, name])
				var in_old: bool = old_names.has(name)
				var in_new: bool = new_names.has(name)
				if kind.ends_with("only_in_4_8"):
					check(in_old and not in_new, "%s: %s %s is not 4.8 only any more" % [kind, relative, name])
				elif kind.ends_with("only_in_3"):
					check(in_new and not in_old, "%s: %s %s is not Godot 3 only any more" % [kind, relative, name])
				else:
					check(in_old and in_new, "%s: %s %s is gone from one tree" % [kind, relative, name])
					if in_old and in_new:
						check(Parity.constants(old_source)[name] != Parity.constants(new_source)[name], "%s: %s %s no longer differs" % [kind, relative, name])
	for kind in ["only_in_4_8", "only_in_3"]:
		for key in allow[kind]:
			check(str(allow[kind][key]).strip_edges() != "", "%s: %s has no reason" % [kind, key])


func test_the_version_is_the_same_in_both_trees() -> void:
	var old_version: String = Parity.constants(read_text(OLD.plus_file("version.gd")))["VERSION"]
	var new_version: String = Parity.constants(read_text(NEW.plus_file("version.gd")))["VERSION"]
	equal(new_version, old_version, "`make -C exporters version` writes both")


# The parity reader itself: a change it must see, and the spellings it must treat as equal.

func test_the_reader_finds_a_changed_constant_text_or_function() -> void:
	var a := "extends RefCounted\nconst MAX := 20\nconst LIST := [\n\t\"a\", \"b\",\n]  # why\nstatic func ok() -> bool:\n\treturn true\nfunc _hidden():\n\tpass\n"
	var b := "extends Reference\nconst MAX = 21\nconst LIST = [\"a\",\"b\",]\nstatic func ok() -> bool:\n\treturn true\nstatic func extra():\n\tpass\n"
	var ca := Parity.constants(a)
	var cb := Parity.constants(b)
	equal(ca["MAX"], "20", "a value")
	equal(cb["MAX"], "21", "the other value")
	check(ca["MAX"] != cb["MAX"], "a changed limit differs")
	equal(ca["LIST"], cb["LIST"], "the same list over several lines, with a comment, in the other spelling")
	equal(Parity.functions(a), ["ok"], "a private function is not listed")
	equal(Parity.functions(b), ["ok", "extra"], "a new public function is listed")
	var ta := Parity.texts("\t\"exporter.x\": \"One {a}.\",\n\t\"exporter.y\": \"Two.\",\n")
	var tb := Parity.texts("\t\"exporter.x\": \"One {b}.\",\n\t\"exporter.y\": \"Two.\",\n")
	check(ta["exporter.x"] != tb["exporter.x"], "a changed text differs")
	equal(ta["exporter.y"], tb["exporter.y"], "an equal text is equal")


func test_the_reader_skips_preloads_and_keeps_a_hash_inside_a_string() -> void:
	var found := Parity.constants("const A = preload(\"res://x.gd\")\nconst B := \"a # b\"  # c\nconst C: int = 3\nconst _D = 1\n")
	equal(found.keys(), ["B", "C"], "a preload and a private constant are left out")
	equal(found["B"], "\"a # b\"", "a # inside a string is not a comment")
	equal(found["C"], "3", "a typed constant")
