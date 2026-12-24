extends "res://tests/case.gd"
## The build manifest exporter core (E3, docs/exporters.md 3.1): the walk, the hashes, the rules, the
## references, the limits, the labels, the refusals, and the sample of docs/manifest.md 8.2.

const Builder = preload("res://addons/shipcheck/core/build/builder.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Fixture = preload("res://tests/support/build_fixture.gd")
const Manifest = preload("res://addons/shipcheck/core/formats/manifest.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const Vectors = preload("res://tests/support/vectors.gd")


func _codes(result: Dictionary) -> Array:
	var codes := []
	for problem in result["problems"]:
		codes.append(problem["code"])
	return codes


func _names(folder: String) -> Array:
	var found := names(folder) + folders(folder)
	found.sort()
	return found


func _path_less(a: Dictionary, b: Dictionary) -> bool:
	return a["path"] < b["path"]


func _by_path(files: Array) -> Dictionary:
	var found := {}
	for file in files:
		found[file["path"]] = file
	return found


func test_the_starfall_build_gives_the_manifest_of_section_8_2() -> void:
	var root := scratch("e3-starfall")
	Fixture.starfall(root)
	var result := Builder.write(Fixture.starfall_config(root))
	equal(result["problems"], [], "no problem")
	check(result["ok"], "written")
	equal(result["path"], root.plus_file("shipcheck.manifest.json"), "the fixed name in the build folder")
	var written: Dictionary = Model.from_json(read_text(result["path"]))["value"]
	var expected: Dictionary = Vectors.load_json(Vectors.ROOT.plus_file("manifest/starfall.expected.json"))
	equal(written["x-exporter"], Exporter.signature(), "the one x-exporter label")
	written.erase("x-exporter")
	# The sample lists its files in the order of the table, the exporter in the ordinal order of the paths.
	var sample_files: Array = expected["files"]
	var written_files: Array = written["files"]
	sample_files.sort_custom(self, "_path_less")
	expected["files"] = sample_files
	equal(column(written_files, "path"), column(sample_files, "path"), "the ordinal order of the paths")
	equal(written, expected, "the parsed content of the sample")
	equal(result["summary"], {"walked": 8, "listed": 7, "ignored": 1, "unlisted": 0, "bytes": 23 + 85 + 19 + 16 + 9 + 11 + 19}, "the summary")
	equal(result["notes"], [], "nothing to say")


func test_the_written_manifest_passes_the_e1_validator_and_is_the_writers_bytes() -> void:
	var root := scratch("e3-valid")
	Fixture.starfall(root)
	var result := Builder.write(Fixture.starfall_config(root))
	var bytes := read_bytes(result["path"])
	equal(Manifest.validate(Model.from_json(bytes.get_string_from_utf8())["value"]), [], "the validator accepts it")
	equal(bytes, Exporter.encode("manifest", result["model"])["bytes"], "the canonical writer's bytes")
	check(bytes.size() > 0 and bytes[bytes.size() - 1] == 10, "LF at the end")
	check(not has(bytes.get_string_from_utf8(), "\r"), "no CR")


func test_every_hash_equals_sha256sum_and_a_file_over_the_read_chunk_is_streamed() -> void:
	var root := scratch("e3-hash")
	Fixture.put(root, "small.txt", "hello\n")
	Fixture.put(root, "empty.bin", "")
	Fixture.put(root, "Data/big.bin", Fixture.big_bytes())
	for chunk in [1048576, 1000, 7]:
		var folder := scratch("e3-hash-" + str(chunk))
		for name in ["small.txt", "empty.bin", "Data/big.bin"]:
			make_dirs(folder.plus_file(name).get_base_dir())
			copy_file(root.plus_file(name), folder.plus_file(name))
		var built := Builder.build({"root": folder, "chunk": chunk})
		equal(built["problems"], [], "built with the chunk %d" % chunk)
		equal(built["model"]["files"].size(), 3, "three files")
		for file in built["model"]["files"]:
			equal(file["sha256"], Fixture.sha256sum(folder.plus_file(file["path"])), "%s with the chunk %d" % [file["path"], chunk])
			equal(file["size"], read_bytes(folder.plus_file(file["path"])).size(), "size of " + file["path"])
	check(Fixture.big_bytes().size() > 1048576, "the big file is over the chunk")


func test_the_run_is_deterministic_sorted_and_holds_no_path_or_time() -> void:
	var names := ["alpha.txt", "Zed.txt", "é.txt", "Data/b.bin", "Data/B.bin", "Data/a/z.bin", "a-b/c", "a/b"]
	var first := scratch("e3-det-one")
	for name in names:
		Fixture.put(first, name, name + "\n")
	var second := scratch("e3-det-two")
	var reversed := names.duplicate()
	reversed.invert()
	for name in reversed:
		Fixture.put(second, name, name + "\n")
	var one := Builder.write({"root": first, "build": {"name": "Det", "version": "1"}})
	var two := Builder.write({"root": second, "build": {"name": "Det", "version": "1"}})
	equal(read_bytes(one["path"]), read_bytes(two["path"]), "the same bytes from two folders and two creation orders")
	var listed: Array = column(one["model"]["files"], "path")
	var sorted := listed.duplicate()
	sorted.sort()
	equal(listed, sorted, "ordinal order")
	equal(listed[0], "Data/B.bin", "uppercase before lowercase")
	equal(listed[listed.size() - 1], "é.txt", "a code point above ASCII sorts last")
	var text := read_text(one["path"])
	check(not has(text, first) and not has(text, "/tmp"), "no absolute path in the file")
	check(regex("20[0-9]{2}-[0-9]{2}-[0-9]{2}").search(text) == null, "no date in the file")


func test_the_walk_lists_hidden_files_skips_the_manifest_and_what_ignore_covers() -> void:
	var root := scratch("e3-walk")
	Fixture.put(root, ".hidden", "h\n")
	Fixture.put(root, ".cache/entry", "c\n")
	Fixture.put(root, "shipcheck.manifest.json", "{}\n")
	Fixture.put(root, "sub/shipcheck.manifest.json", "{}\n")
	Fixture.put(root, "Logs/a.log", "l\n")
	Fixture.put(root, "Logs/deep/b.log", "l\n")
	Fixture.put(root, "Logs.txt", "not a log folder\n")
	Fixture.put(root, "keep.bin", "k\n")
	make_dirs(root.plus_file("empty-folder"))
	var built := Builder.build({"root": root, "ignore": ["Logs"]})
	equal(built["problems"], [], "built")
	equal(column(built["model"]["files"], "path"), [".cache/entry", ".hidden", "Logs.txt", "keep.bin", "sub/shipcheck.manifest.json"], "what is listed")
	equal(built["summary"]["ignored"], 2, "two files under the ignored folder")
	equal(built["summary"]["walked"], 7, "the root manifest is not counted")
	equal(built["model"]["unexpected"], {"report": false, "ignore": ["Logs"]}, "the ignore list is carried, report stays off")


func test_unexpected_is_left_out_by_default_and_report_is_written_when_asked() -> void:
	var root := scratch("e3-unexpected")
	Fixture.put(root, "a", "a\n")
	check(not Builder.build({"root": root})["model"].has("unexpected"), "default: nothing written")
	check(not Builder.build({"root": root, "unexpected_report": false})["model"].has("unexpected"), "false and no ignore: nothing written")
	equal(Builder.build({"root": root, "unexpected_report": true})["model"]["unexpected"], {"report": true}, "report true")


func test_rules_apply_in_order_and_the_formats_defaults_are_left_out() -> void:
	var root := scratch("e3-rules")
	for name in ["Game.exe", "data/a.pck", "data/b.pck", "data/opt/c.pck", "readme.txt"]:
		Fixture.put(root, name, name)
	var built := Builder.build({"root": root, "rules": [
		{"match": "data", "group": "data"},
		{"match": "**/*.pck", "critical": true},
		{"match": "data/opt", "required": false, "critical": false},
		{"match": "Game.exe", "group": "default", "required": true},
		{"match": "nothing/*"},
	]})
	equal(built["problems"], [], "built")
	var files := _by_path(built["model"]["files"])
	equal(files["Game.exe"].keys().size(), 3, "defaults left out: path, size and hash only")
	equal(files["data/a.pck"]["group"], "data", "the first rule")
	check(files["data/a.pck"]["critical"], "the second rule")
	equal(files["data/opt/c.pck"]["required"], false, "the third rule sets required")
	check(not files["data/opt/c.pck"].has("critical"), "the last rule that matches wins: critical false is the default and left out")
	check(not files["readme.txt"].has("group"), "no group given: the format's own default")
	equal(built["notes"], [{"code": "exporter.pattern_unmatched", "count": 1, "pattern": "nothing/*"}], "a rule that matched nothing is said")


func test_a_reference_must_exist_in_the_build_folder_and_a_missing_one_refuses_everything() -> void:
	var root := scratch("e3-refs")
	Fixture.put(root, "level0", "l\n")
	Fixture.put(root, "other", "o\n")
	Fixture.put(root, "tex/hero.png", "h\n")
	var config := {"root": root, "references": [{"match": "level0", "paths": ["tex/hero.png", "tex/gone.png", "tex/Hero.png"]}, {"match": "other", "paths": ["audio/gone.ogg"]}]}
	var result := Builder.write(config)
	check(not result["ok"], "refused")
	equal(result["problems"], [{"code": "exporter.reference_missing", "file": "level0", "target": "tex/gone.png", "count": 3}], "the first missing reference and the count (a path under another case is missing too)")
	equal(_names(root), ["level0", "other", "tex"], "nothing was written, no partial file")
	equal(result["path"], "", "no path")


func test_a_reference_is_checked_against_the_folder_not_against_the_list_written() -> void:
	var root := scratch("e3-refs-folder")
	Fixture.put(root, "main.pck", "p\n")
	Fixture.put(root, "Logs/trace.log", "t\n")
	Fixture.put(root, "extra/notlisted.dat", "n\n")
	var result := Builder.build({"root": root, "ignore": ["Logs"], "list": ["main.pck"], "references": [
		{"match": "main.pck", "paths": ["Logs/trace.log", "extra/notlisted.dat", "shipcheck.manifest.json"]}]})
	equal(result["problems"], [], "an ignored file, a file outside the list and the manifest itself exist in the build")
	equal(result["model"]["files"][0]["references"], ["Logs/trace.log", "extra/notlisted.dat", "shipcheck.manifest.json"], "kept in the declared order")
	equal(result["model"]["files"].size(), 1, "only the named file is listed")
	equal(result["summary"]["unlisted"], 1, "one file outside the list")


func test_over_the_file_limit_with_nothing_named_is_refused_and_a_named_subset_is_listed() -> void:
	var root := scratch("e3-limit")
	for i in 5:
		Fixture.put(root, "data/f%d.bin" % i, str(i))
	Fixture.put(root, "Game.exe", "x")
	var refused := Builder.write({"root": root, "max_files": 4})
	equal(refused["problems"], [{"code": "exporter.limit_files", "limit": 4}], "nothing named: refused")
	equal(_names(root), ["Game.exe", "data"], "nothing written")
	var subset := Builder.write({"root": root, "max_files": 4, "list": ["Game.exe", "data/f1.bin", "data/f3.*", "no/such"]})
	equal(subset["problems"], [], "a named subset is listed")
	equal(column(subset["model"]["files"], "path"), ["Game.exe", "data/f1.bin", "data/f3.bin"], "only the named files")
	equal(subset["summary"], {"walked": 6, "listed": 3, "ignored": 0, "unlisted": 3, "bytes": 3}, "the counts")
	equal(subset["notes"], [{"code": "exporter.pattern_unmatched", "count": 1, "pattern": "no/such"}], "a name that matched nothing is said")
	equal(Builder.build({"root": root, "max_files": 4, "list": ["data"]})["problems"], [{"code": "exporter.limit_files", "limit": 4}], "a subset over the limit is refused too")
	equal(Builder.build({"root": root, "list": ["Game.exe"], "unexpected_report": true})["problems"], [{"code": "exporter.config_invalid", "key": "unexpected_report"}], "a subset and unexpected.report together: unlisted files would all be reported")
	equal(Builder.build({"root": root, "max_files": 100001})["problems"], [{"code": "exporter.config_invalid", "key": "max_files"}], "the limit cannot be raised above the format's")


func test_more_references_than_the_format_allows_stop_before_the_memory_is_spent() -> void:
	var root := scratch("e3-many-refs")
	for i in 501:
		Fixture.put(root, "f%03d" % i, "")
	var targets := []
	for i in 1000:
		targets.append("t%d" % i)
	var result := Builder.build({"root": root, "references": [{"match": "f*", "paths": targets}]})
	equal(result["problems"], [{"code": "exporter.model_invalid", "problem": "too_many_items", "pointer": "/files/500/references"}], "the 501st file passes 500000")


func test_labels_are_cleaned_and_cut_and_an_empty_or_invalid_one_is_left_out() -> void:
	var root := scratch("e3-labels")
	Fixture.put(root, "a", "a")
	var long_name := rep("N", 130)
	var built := Builder.build({"root": root, "build": {"name": "Star\tfall\n" + long_name, "version": rep("1.0", 30), "platform": "Windows x64"}})
	equal(built["problems"], [], "built")
	equal(built["model"]["build"]["name"].length(), 120, "the name is cut to 120")
	check(not has(built["model"]["build"]["name"], "\t"), "control characters removed")
	equal(built["model"]["build"]["version"].length(), 64, "the version is cut to 64")
	check(not built["model"]["build"].has("platform"), "a platform outside its grammar is left out, not cut")
	equal(built["notes"], [{"code": "exporter.platform_omitted", "count": 1, "platform": "Windows x64"}], "and said")
	var bare := Builder.build({"root": root, "build": {"name": "\t\n", "version": "", "platform": ""}})
	check(not bare["model"].has("build"), "labels that are empty are never written as empty strings")
	equal(Builder.build({"root": root, "build": {"platform": "linux-x64"}})["model"]["build"], {"platform": "linux-x64"}, "one label alone")
	check(not Builder.build({"root": root, "signature": ""})["model"].has("x-exporter"), "no signature, no member")
	equal(Builder.build({"root": root, "signature": "mine 1"})["model"]["x-exporter"], "mine 1", "a given signature")
	equal(Builder.build({"root": root})["model"]["x-exporter"], Exporter.signature(), "the default signature")


func test_a_file_that_cannot_be_read_refuses_and_says_which() -> void:
	var root := scratch("e3-unreadable")
	Fixture.put(root, "a.bin", "a")
	Fixture.put(root, "b.bin", "b")
	Fixture.put(root, "locked/c.bin", "c")
	equal(Fixture.sh("chmod", ["000", root.plus_file("b.bin")]), 0, "chmod")
	var result := Builder.write({"root": root})
	equal(result["problems"], [{"code": "exporter.file_unreadable", "path": "b.bin"}], "the file")
	equal(_names(root), ["a.bin", "b.bin", "locked"], "nothing written")
	Fixture.sh("chmod", ["644", root.plus_file("b.bin")])
	Fixture.sh("chmod", ["000", root.plus_file("locked")])
	equal(Builder.build({"root": root})["problems"], [{"code": "exporter.file_unreadable", "path": "locked"}], "a folder that cannot be listed")
	Fixture.sh("chmod", ["755", root.plus_file("locked")])


func test_a_path_that_cannot_be_listed_is_refused_never_rewritten() -> void:
	var root := scratch("e3-paths")
	Fixture.put(root, "fine.bin", "f")
	equal(Fixture.sh("touch", [root.plus_file("bad\nname")]), 0, "a name with a line feed")
	var result := Builder.build({"root": root})
	equal(result["problems"], [{"code": "exporter.path_invalid", "path": "bad\nname"}], "refused")
	equal(Builder.build({"root": root, "ignore": ["bad\nname"]})["problems"], [{"code": "exporter.config_invalid", "key": "ignore"}], "an ignore entry must itself be a valid path")
	var deep := scratch("e3-deep")
	var folder := deep
	for i in 6:
		folder = folder.plus_file(rep("d", 200))
	make_dirs(folder)
	Fixture.put(folder, "f", "f")
	equal(Builder.build({"root": deep})["problems"][0]["code"], "exporter.path_invalid", "over 1024 code points")
	var covered := Builder.build({"root": deep, "ignore": [rep("d", 200)]})
	equal(covered["problems"], [], "a folder the ignore list covers is never listed, so its paths are not checked")


func test_a_link_to_a_file_is_read_as_the_file_it_names() -> void:
	# Godot 3.6.3 resolves nothing for a file (12.3): a link to a file is listed and hashed as the file. This is the one
	# link the walk cannot contain (the README "What is not proved"); the test pins what happens so a change is seen.
	var root := scratch("e3-flink")
	Fixture.put(root, "real/file.bin", "r")
	Fixture.sh("ln", ["-s", root.plus_file("real/file.bin"), root.plus_file("link-to-file")])
	var built := Builder.build({"root": root})
	equal(built["problems"], [], "built")
	equal(column(built["model"]["files"], "path"), ["link-to-file", "real/file.bin"], "the link to a file is a file")
	equal(built["model"]["files"][0]["sha256"], built["model"]["files"][1]["sha256"], "with the hash of its target")
	equal(built["notes"], [], "and nothing is said: the engine gives no way to know")


func test_a_link_to_a_folder_outside_the_build_is_refused_with_a_note_and_nothing_of_it_is_listed() -> void:
	# The scenario of the review: `ln -s ~/.ssh out` inside the build folder must not put foreign files in the manifest.
	var base := scratch("e3-outside")
	var root := base.plus_file("build")
	Fixture.put(root, "game.exe", "g")
	Fixture.put(base, "secret/key", "do not list me")
	Fixture.put(base, "secret/deep/more", "nor me")
	Fixture.sh("ln", ["-s", base.plus_file("secret"), root.plus_file("out")])
	Fixture.sh("ln", ["-s", "../secret", root.plus_file("relative-out")])
	Fixture.sh("ln", ["-s", base, root.plus_file("parent-out")])
	var built := Builder.build({"root": root})
	equal(built["problems"], [], "the build is still written")
	equal(column(built["model"]["files"], "path"), ["game.exe"], "only the build's own file")
	equal(built["notes"], [{"code": "exporter.link_skipped", "count": 3, "path": "out"}], "three links counted, the first named")
	check(not has(JSON.print(built["model"]), "key"), "no foreign name in the model")


func test_a_link_to_a_folder_inside_the_build_is_still_followed() -> void:
	var root := scratch("e3-inside")
	Fixture.put(root, "data/a/one.bin", "1")
	Fixture.put(root, "other/two.bin", "2")
	Fixture.sh("ln", ["-s", root.plus_file("data/a"), root.plus_file("alias")])
	Fixture.sh("ln", ["-s", "../data", root.plus_file("other/up")])
	var built := Builder.build({"root": root})
	equal(built["problems"], [], "built")
	equal(column(built["model"]["files"], "path"), ["alias/one.bin", "data/a/one.bin", "other/two.bin", "other/up/a/one.bin"], "the files reached through links inside the build are listed")
	equal(built["notes"], [], "nothing refused")


func test_a_link_loop_is_refused_never_a_hang() -> void:
	# A link back to the root leaves the root's own parent chain, so it is refused as a link; a link to its own parent
	# folder stays inside the build and only the walk's bounds stop it.
	var root := scratch("e3-loop")
	Fixture.put(root, "real/file.bin", "r")
	Fixture.sh("ln", ["-s", root, root.plus_file("real/loop")])
	var started := OS.get_ticks_msec()
	var looped := Builder.build({"root": root})
	equal(looped["problems"], [], "a link back to the root is refused as a link, the build goes on")
	equal(looped["notes"], [{"code": "exporter.link_skipped", "count": 1, "path": "real/loop"}], "and said")
	var inner := scratch("e3-loop-inner")
	Fixture.put(inner, "c1/f", "f")
	Fixture.sh("ln", ["-s", inner.plus_file("c1"), inner.plus_file("c1/back")])
	var built := Builder.build({"root": inner})
	check(not built["ok"] and built["problems"].size() == 1, "a loop that stays inside the build is refused")
	equal(built["problems"][0]["code"], "exporter.file_unreadable", "by the kernel's own depth limit on symbolic links")
	check(OS.get_ticks_msec() - started < 60000, "and it ends")
	equal(Builder.build({"root": inner, "max_files": 50})["problems"].size(), 1, "also with a low file limit")


func test_a_build_folder_that_is_missing_or_a_config_that_is_wrong_is_refused() -> void:
	var root := scratch("e3-config")
	Fixture.put(root, "a", "a")
	equal(Builder.build({"root": "/tmp/shipcheck-tests/no-such-folder"})["problems"], [{"code": "exporter.build_folder_missing", "folder": "/tmp/shipcheck-tests/no-such-folder"}], "missing folder")
	var wrong := {
		"root": [{"root": 5}],
		"unknown": [{"root": root, "unknown": 1}],
		"root ": [{"root": "relative/folder"}],
		"build": [{"root": root, "build": {"name": 5}}, {"root": root, "build": {"colour": "x"}}, {"root": root, "build": "x"}],
		"rules": [{"root": root, "rules": "x"}, {"root": root, "rules": [5]}, {"root": root, "rules": [{"group": "x"}]}, {"root": root, "rules": [{"match": "../x"}]},
			{"root": root, "rules": [{"match": "a", "group": "Upper"}]}, {"root": root, "rules": [{"match": "a", "group": 5}]}, {"root": root, "rules": [{"match": "a", "critical": 1}]},
			{"root": root, "rules": [{"match": "a", "required": "no"}]}, {"root": root, "rules": [{"match": "a", "other": 1}]}, {"root": root, "rules": [{"match": "a\\b"}]}],
		"list": [{"root": root, "list": ["a", "/abs"]}, {"root": root, "list": [5]}, {"root": root, "list": ["a//b"]}],
		"ignore": [{"root": root, "ignore": ["a/"]}, {"root": root, "ignore": [""]}, {"root": root, "ignore": [3]}],
		"references": [{"root": root, "references": [{"match": "a"}]}, {"root": root, "references": [{"match": "a", "paths": []}]}, {"root": root, "references": [{"match": "a", "paths": ["../x"]}]},
			{"root": root, "references": [{"match": "a", "paths": [1]}]}, {"root": root, "references": [{"match": "a", "paths": "x"}]}, {"root": root, "references": ["a"]}],
		"unexpected_report": [{"root": root, "unexpected_report": 1}],
		"signature": [{"root": root, "signature": 3}, {"root": root, "signature": "a\nb"}],
		"max_files": [{"root": root, "max_files": 0}, {"root": root, "max_files": "5"}],
		"chunk": [{"root": root, "chunk": 0}],
	}
	var many := []
	many.resize(1001)
	many.fill("a")
	wrong["list"].append({"root": root, "list": many})
	for key in wrong:
		for config in wrong[key]:
			var problems: Array = Builder.build(config)["problems"]
			var expected_key: String = key.strip_edges()
			equal(problems, [{"code": "exporter.config_invalid", "key": expected_key}], "%s: %s" % [key, str(config).left(80)])
	equal(Builder.build({"root": root, "rules": [{"match": "a"}], "list": ["a/**"], "ignore": ["x"], "references": [{"match": "a", "paths": ["a"]}], "build": {"name": "n"}, "unexpected_report": false, "signature": "s 1", "max_files": 10, "chunk": 5})["problems"], [], "a right config with every member")


func test_the_manifest_is_never_overwritten_and_a_failed_write_leaves_nothing() -> void:
	var root := scratch("e3-write")
	Fixture.put(root, "a", "a\n")
	var first := Builder.write({"root": root})
	check(first["ok"], "the first write")
	var before := read_bytes(first["path"])
	Fixture.put(root, "b", "b\n")
	var second := Builder.write({"root": root})
	check(not second["ok"], "refused")
	equal(second["problems"], [{"code": "exporter.file_exists", "name": "shipcheck.manifest.json"}], "the name is taken")
	equal(read_bytes(first["path"]), before, "the first manifest is untouched")
	equal(_names(root), ["a", "b", "shipcheck.manifest.json"], "no partial file")
	equal(first["path"], root.plus_file("shipcheck.manifest.json"), "path")
	var listed: Array = Model.from_json(before.get_string_from_utf8())["value"]["files"]
	equal(listed.size(), 1, "the manifest of the first run does not list itself")


func test_an_empty_build_folder_is_a_valid_empty_manifest() -> void:
	var root := scratch("e3-empty")
	var result := Builder.write({"root": root, "signature": ""})
	equal(result["problems"], [], "written")
	equal(Model.from_json(read_text(result["path"]))["value"], {"format": "shipcheck.manifest", "formatVersion": 1, "files": []}, "an empty files list is allowed")


func test_hashing_a_file_far_over_the_chunk_holds_a_chunk_not_the_file() -> void:
	# In a fresh process, so the peak is the run's own: a 64 MiB file, hashed in chunks of 1 MiB.
	var root := scratch("e3-memory")
	var run := child("res://tests/support/big_file_main.gd", [root, "64"], "child-big-file")
	var found := regex("RESULT (\\{.*\\})").search(run["output"])
	check(run["code"] == 0 and found != null, "the child ran: " + tail(run["output"], 500))
	if found == null:
		return
	var result: Dictionary = Model.from_json(found.get_string(1))["value"]
	equal(result["problems"], 0, "built")
	equal(result["size"], 64 * 1048576, "the whole file was read")
	equal(result["sha256"], Fixture.sha256sum(root.plus_file("huge.bin")), "and its hash is right")
	check(int(result["growth"]) > 0, "the memory peak was measured")
	check(int(result["growth"]) < 8 * 1048576, "the process peak grew by %d bytes for a 64 MiB file" % int(result["growth"]))
	print("manifest memory: 64 MiB file, peak +%d KiB" % [int(result["growth"]) / 1024])


func test_a_large_ignored_tree_is_counted_never_kept_in_memory() -> void:
	# E31: the walk kept every name of a folder before it looked at `ignore` (and the identity of a folder held every name
	# too); 100000 ignored files are now only counted.
	var root := scratch("e31-ignored-tree")
	var run := child("res://tests/support/big_tree_main.gd", [root, "100000"], "child-big-tree", 300)
	var found := regex("RESULT (\\{.*\\})").search(run["output"])
	check(run["code"] == 0 and found != null, "the child ran: " + tail(run["output"], 500))
	if found == null:
		return
	var result: Dictionary = Model.from_json(found.get_string(1))["value"]
	equal(result["problems"], 0, "built")
	equal(result["listed"], 1, "only the file outside the ignored folder is listed")
	equal(result["ignored"], 100000, "every ignored file was counted")
	check(int(result["growth"]) < 10 * 1048576, "the process peak grew by %d bytes for 100000 ignored names" % int(result["growth"]))
	print("manifest memory: 100000 ignored names, peak +%d KiB" % [int(result["growth"]) / 1024])


func _special_run(root: String, name: String) -> Dictionary:
	# A fresh process under `timeout`: a walk that opens a FIFO to hash it blocks forever, and that must show as code 124.
	var run := child("res://tests/support/walk_special.gd", [root], name, 30)
	var found := regex("RESULT (\\{.*\\})").search(run["output"])
	check(run["code"] == 0 and found != null, "the walk ended (124 is a hang on a special file): code %s %s" % [run["code"], tail(run["output"], 300)])
	if found == null:
		return {}
	return Model.from_json(found.get_string(1))["value"]


func test_a_fifo_or_a_socket_in_the_build_is_refused_by_name_never_opened() -> void:
	var root := scratch("e25-fifo")
	Fixture.put(root, "a.bin", "a")
	Fixture.put(root, "sub/b.bin", "b")
	equal(Fixture.sh("mkfifo", [root.plus_file("sub/pipe")]), 0, "a FIFO made")
	var ended := _special_run(root, "child-e25-fifo")
	if ended.empty():
		return
	equal(ended["problems"], [{"code": "exporter.file_unreadable", "path": "sub/pipe"}], "refused by its relative path")
	var plain := scratch("e25-socket")
	Fixture.put(plain, "a.bin", "a")
	equal(Fixture.sh("perl", ["-MSocket", "-e", "socket(S, PF_UNIX, SOCK_STREAM, 0); bind(S, sockaddr_un(shift)) or die", plain.plus_file("zz.sock")]), 0, "a socket made")
	equal(Fixture.sh("test", ["-S", plain.plus_file("zz.sock")]), 0, "and it is there")
	Fixture.sh("mkfifo", [plain.plus_file("aa.fifo")])
	var sockets := _special_run(plain, "child-e25-socket")
	if sockets.empty():
		return
	equal(sockets["problems"], [{"code": "exporter.file_unreadable", "path": "aa.fifo"}], "the first by name, one problem")
	Fixture.sh("rm", [plain.plus_file("aa.fifo")])
	var alone := _special_run(plain, "child-e25-socket")
	if alone.empty():
		return
	equal(alone["problems"], [{"code": "exporter.file_unreadable", "path": "zz.sock"}], "a socket alone")
	# The same walk in this process: the line counter sees it, and the result is the one of the child.
	var here := Builder.build({"root": root})
	equal(here["problems"], [{"code": "exporter.file_unreadable", "path": "sub/pipe"}], "in process")
	check(not here["ok"] and here["model"].empty(), "no manifest comes out of a refused walk")
	# Refused before any ignore or subset is looked at, as the Unreal walk does: what the build holds that cannot be read is
	# never silently left out.
	equal(Builder.build({"root": root, "ignore": ["sub"]})["problems"], [{"code": "exporter.file_unreadable", "path": "sub/pipe"}], "also when an ignore covers it")
	equal(Builder.build({"root": root, "list": ["a.bin"]})["problems"], [{"code": "exporter.file_unreadable", "path": "sub/pipe"}], "also outside the listed subset")
