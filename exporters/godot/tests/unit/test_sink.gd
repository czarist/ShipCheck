extends "res://tests/case.gd"
## The file sink (docs/exporters.md 4.1, 4.3): temporary file and rename, series names, never overwrite,
## the size limit, the folder checks, and no temporary file left after a failure.

const Sink = preload("res://addons/shipcheck/core/sink.gd")

const SUFFIX := ".input-sequence.json"


func _data(text: String = "{}\n") -> PackedByteArray:
	return text.to_utf8_buffer()


func _names(folder: String) -> Array:
	var names := Array(DirAccess.get_files_at(folder)) + Array(DirAccess.get_directories_at(folder))
	names.sort()
	return names


func test_a_series_takes_001_then_the_next_free_counter() -> void:
	var folder := scratch("sink-series")
	var first := Sink.write_series(folder, "run", SUFFIX, _data("a"))
	equal(first, {"ok": true, "path": folder.path_join("run-001" + SUFFIX), "problems": []}, "the first file")
	var second := Sink.write_series(folder, "run", SUFFIX, _data("b"))
	equal(second["path"], folder.path_join("run-002" + SUFFIX), "the second file")
	equal(read_text(first["path"]), "a", "the first file is kept")
	equal(read_text(second["path"]), "b", "the second file")
	DirAccess.remove_absolute(first["path"])
	var third := Sink.write_series(folder, "run", SUFFIX, _data("c"))
	equal(third["path"], folder.path_join("run-001" + SUFFIX), "a freed counter is used again")
	equal(_names(folder), ["run-001" + SUFFIX, "run-002" + SUFFIX], "no temporary file left")


func test_a_folder_or_a_temporary_file_takes_a_name() -> void:
	var folder := scratch("sink-taken")
	DirAccess.make_dir_absolute(folder.path_join("run-001" + SUFFIX))
	FileAccess.open(folder.path_join("run-002" + SUFFIX + ".partial"), FileAccess.WRITE).close()
	equal(Sink.write_series(folder, "run", SUFFIX, _data())["path"], folder.path_join("run-003" + SUFFIX), "the next free name")


func test_every_name_taken_is_names_exhausted() -> void:
	var folder := scratch("sink-exhausted")
	for serial in range(1, Sink.MAX_SERIAL + 1):
		FileAccess.open(folder.path_join("s-%03d%s" % [serial, SUFFIX]), FileAccess.WRITE).close()
	var result := Sink.write_series(folder, "s", SUFFIX, _data())
	equal(result, {"ok": false, "path": "", "problems": [{"code": "exporter.names_exhausted", "first": "s-001" + SUFFIX, "last": "s-999" + SUFFIX}]}, "refused")
	equal(_names(folder).size(), Sink.MAX_SERIAL, "nothing written")


func test_a_name_outside_the_grammar_is_refused() -> void:
	var folder := scratch("sink-names")
	for stem in ["", "a b", "../a", "a/b", "é", "x".repeat(65)]:
		var result := Sink.write_series(folder, stem, SUFFIX, _data())
		equal(result["problems"], [{"code": "exporter.name_invalid", "stem": stem, "suffix": SUFFIX}], "stem " + stem)
	for suffix in ["", ".json", "input-sequence.json", ".Input.json", "./x.json"]:
		equal(Sink.write_series(folder, "a", suffix, _data())["problems"][0]["code"], "exporter.name_invalid", "suffix " + suffix)
	check(Sink.write_series(folder, "x".repeat(64), SUFFIX, _data())["ok"], "a stem of 64")
	check(Sink.write_series(folder, "A-b_9", ".perf-capture.json", _data())["ok"], "letters, digits, - and _")


func test_the_fixed_name_is_never_overwritten() -> void:
	var folder := scratch("sink-fixed")
	var name := "shipcheck.manifest.json"
	equal(Sink.write_fixed(folder, name, _data("one")), {"ok": true, "path": folder.path_join(name), "problems": []}, "written")
	equal(Sink.write_fixed(folder, name, _data("two")), {"ok": false, "path": "", "problems": [{"code": "exporter.file_exists", "name": name}]}, "refused")
	equal(read_text(folder.path_join(name)), "one", "the file is unchanged")
	equal(_names(folder), [name], "no temporary file left")


func test_a_file_over_8_mib_is_refused_before_writing() -> void:
	var folder := scratch("sink-large")
	var data := PackedByteArray()
	data.resize(Sink.MAX_BYTES + 1)
	var problem := {"code": "exporter.file_too_large", "size": Sink.MAX_BYTES + 1, "limit": Sink.MAX_BYTES}
	equal(Sink.write_series(folder, "big", SUFFIX, data)["problems"], [problem], "series")
	equal(Sink.write_fixed(folder, "shipcheck.manifest.json", data)["problems"], [problem], "fixed")
	equal(_names(folder), [], "nothing written")
	data.resize(Sink.MAX_BYTES)
	var exact := Sink.write_series(folder, "big", SUFFIX, data)
	check(exact["ok"], "exactly 8 MiB is written")
	equal(FileAccess.get_file_as_bytes(exact["path"]).size(), Sink.MAX_BYTES, "its size")


func test_a_missing_or_relative_folder_is_refused() -> void:
	var folder := scratch("sink-missing").path_join("none")
	equal(Sink.write_series(folder, "a", SUFFIX, _data())["problems"], [{"code": "exporter.destination_missing", "folder": folder}], "missing")
	equal(Sink.write_fixed("relative/dir", "m.json", _data())["problems"], [{"code": "exporter.destination_missing", "folder": "relative/dir"}], "relative")


func test_the_destination_stays_inside_the_root() -> void:
	equal(Sink.inside("/data/out", ""), {"ok": true, "path": "/data/out", "problems": []}, "the root itself")
	equal(Sink.inside("/data/out", "a/b/")["path"], "/data/out/a/b", "a subfolder")
	for relative in ["/etc", "../x", "a/../../x", "a//b", "./a", "a\\b", "C:/x", "c:x"]:
		equal(Sink.inside("/data/out", relative), {"ok": false, "path": "", "problems": [{"code": "exporter.destination_refused", "destination": relative}]}, relative)
	equal(Sink.inside("relative", "a")["ok"], false, "a relative root")


func test_a_failed_rename_leaves_no_temporary_file() -> void:
	var folder := scratch("sink-rename")
	var name := "x" + SUFFIX
	DirAccess.make_dir_absolute(folder.path_join(name))
	FileAccess.open(folder.path_join(name).path_join("inside"), FileAccess.WRITE).close()
	var result := Sink.commit(folder, name, _data())
	equal(result["ok"], false, "refused")
	equal(result["problems"][0]["code"], "exporter.write_failed", "the code")
	equal(result["problems"][0]["step"], "rename", "the step")
	equal(_names(folder), [name], "the temporary file is removed")


func test_a_file_that_appears_before_the_rename_is_kept() -> void:
	var folder := scratch("sink-exists")
	var name := "y" + SUFFIX
	var file := FileAccess.open(folder.path_join(name), FileAccess.WRITE)
	file.store_string("first")
	file.close()
	var result := Sink.commit(folder, name, _data())
	equal(result["problems"], [{"code": "exporter.write_failed", "name": name, "step": "exists", "error": OK}], "refused")
	equal(read_text(folder.path_join(name)), "first", "the file is unchanged")
	equal(_names(folder), [name], "the temporary file is removed")


func test_a_folder_that_cannot_be_written_fails_at_open() -> void:
	var folder := scratch("sink-open")
	var locked := folder.path_join("locked")
	DirAccess.make_dir_absolute(locked)
	OS.execute("chmod", ["555", locked])
	var result := Sink.write_series(locked, "a", SUFFIX, _data())
	OS.execute("chmod", ["755", locked])
	equal(result["ok"], false, "refused")
	equal(result["problems"][0]["code"], "exporter.write_failed", "the code")
	equal(result["problems"][0]["step"], "open", "the step")
	check(result["problems"][0]["error"] != OK, "an error code")
	equal(_names(locked), [], "nothing written")


func test_a_temporary_file_that_cannot_be_removed_is_said_as_cleanup_failed() -> void:
	# E31: a failed cleanup was silent in this tree; the removal of a file that is not there fails the same way
	var folder := scratch("sink-cleanup")
	var problems: Array = Sink._failure("x" + SUFFIX, "rename", 5, folder.path_join("gone.partial"))
	equal(problems.size(), 2, "the failure, then the file that could not be removed")
	equal(problems[0], {"code": "exporter.write_failed", "name": "x" + SUFFIX, "step": "rename", "error": 5}, "the write failure first")
	equal(problems[1]["code"], "exporter.cleanup_failed", "the cleanup failure")
	equal(problems[1]["name"], "x" + SUFFIX + ".partial", "it names the temporary file")
	check(problems[1]["error"] != OK, "an error code")
