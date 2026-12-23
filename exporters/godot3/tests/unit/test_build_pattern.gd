extends "res://tests/case.gd"
## The path patterns of the manifest settings and the platform mapping (E3, docs/exporters.md 3.1).

const Pattern = preload("res://addons/shipcheck/core/build/pattern.gd")
const Platform = preload("res://addons/shipcheck/core/build/platform.gd")
const Notes = preload("res://addons/shipcheck/core/build/notes.gd")


func test_a_pattern_is_a_relative_path_with_wildcards_in_its_segments() -> void:
	for good in ["a", "a/b", "a/*", "**/*.pck", "a?/b*", "Data/", "é/ü", "a b/c", "**"]:
		check(Pattern.valid(good), good + " is valid")
	for bad in ["", "/", "/a", "a//b", "./a", "a/../b", "..", "a\\b", "a\nb", rep("x", 1025), 5, null, ["a"]]:
		check(not Pattern.valid(bad), str(bad).left(20) + " is not valid")
	check(Pattern.valid(rep("x", 1024)), "1024 code points")


func test_an_exact_path_or_a_folder_covers_what_is_below_it() -> void:
	check(Pattern.covers("a", "a"), "the path itself")
	check(Pattern.covers("a", "a/b/c"), "a folder covers its files")
	check(not Pattern.covers("a", "ab"), "not a longer name")
	check(not Pattern.covers("a/b", "a"), "not the parent")
	check(not Pattern.covers("A", "a"), "case is not folded")


func test_a_pattern_without_wildcards_is_an_exact_path_or_a_folder() -> void:
	check(Pattern.matches("Data/audio", "Data/audio/theme.ogg"), "a folder")
	check(Pattern.matches("Data/audio/", "Data/audio/theme.ogg"), "a trailing slash changes nothing")
	check(Pattern.matches("Data/audio/theme.ogg", "Data/audio/theme.ogg"), "a file")
	check(not Pattern.matches("Data/audio", "Data/audios/x"), "a segment is whole")
	check(not Pattern.matches("data", "Data/x"), "no case folding")


func test_wildcards_work_inside_one_segment_and_double_star_crosses_segments() -> void:
	check(Pattern.matches("*.exe", "Game.exe"), "star at the root")
	check(not Pattern.matches("*.exe", "bin/Game.exe"), "star stays inside a segment")
	check(Pattern.matches("**/*.exe", "bin/Game.exe"), "double star then a name")
	check(Pattern.matches("**/*.exe", "Game.exe"), "double star is also zero segments")
	check(Pattern.matches("**/*.exe", "a/b/c/Game.exe"), "many segments")
	check(Pattern.matches("Data/*/theme.ogg", "Data/audio/theme.ogg"), "a middle segment")
	check(not Pattern.matches("Data/*/theme.ogg", "Data/theme.ogg"), "a middle segment is one segment")
	check(Pattern.matches("Data/**", "Data/a/b"), "the whole subtree")
	check(Pattern.matches("Data/a*", "Data/audio/theme.ogg"), "a glob folder covers what is below it")
	check(Pattern.matches("**", "x/y"), "everything")
	check(Pattern.matches("sfx_?.ogg", "sfx_1.ogg"), "question mark")
	check(not Pattern.matches("sfx_?.ogg", "sfx_10.ogg"), "question mark is one character")
	check(not Pattern.matches("a*", "b/a"), "the first segment is anchored")
	check(Pattern.matches("é*", "ép/x"), "code points")


func test_glob_of_one_segment() -> void:
	for pair in [["*", ""], ["*", "abc"], ["a*c", "abc"], ["a*c", "ac"], ["a*b*c", "aXbYbZc"], ["*.pck", "x.pck"], ["??", "ab"], ["a**", "abc"], ["*a", "bbba"]]:
		check(Pattern.glob(pair[0], pair[1]), "%s matches %s" % pair)
	for pair in [["a*c", "ab"], ["??", "a"], ["??", "abc"], ["*.pck", "x.pckx"], ["a", "A"], ["", "a"], ["*a", "ab"]]:
		check(not Pattern.glob(pair[0], pair[1]), "%s does not match %s" % pair)
	check(Pattern.glob("", ""), "empty with empty")


func test_the_work_of_a_hostile_pattern_stays_bounded() -> void:
	var started := OS.get_ticks_msec()
	var name := rep("a", 1000) + "b"
	check(not Pattern.glob("*a*a*a*a*a*a*a*a*a*a*c", name), "no match")
	check(not Pattern.matches("**/**/**/**/**/x", "a/b/c/d/e/f/g/h/i/j/k/l/m/n/o/p"), "many double stars")
	check(OS.get_ticks_msec() - started < 10000, "both finish at once")


func test_the_platform_comes_from_the_export_features() -> void:
	# The features Godot 3.6.3 gave `--export-pack` (docs/exporters.md 12.3): the system, the word size, on Linux x86_64.
	equal(Platform.from_features(PoolStringArray(["pc", "s3tc", "Windows", "s3tc", "64"])), "windows-x64", "windows")
	equal(Platform.from_features(PoolStringArray(["pc", "s3tc", "X11", "s3tc", "x86_64", "64"])), "linux-x64", "linux")
	equal(Platform.from_features(PoolStringArray(["pc", "s3tc", "Windows", "s3tc", "32", "mytag"])), "windows-x86", "windows 32 bits")
	equal(Platform.from_features(PoolStringArray(["X11", "x86"])), "linux-x86", "linux 32 bits")
	equal(Platform.from_features(PoolStringArray(["pc", "s3tc", "OSX", "s3tc", "64"])), "", "macos has no architecture feature: left out")
	equal(Platform.from_features(PoolStringArray(["HTML5"])), "", "a preset that does not map is left out")
	equal(Platform.from_features(PoolStringArray(["Windows"])), "", "no word size")
	equal(Platform.from_features(PoolStringArray()), "", "no feature")
	equal(Platform.from_features(["X11", "64"]), "linux-x64", "an Array of features too")


func test_notes_keep_the_first_value_and_count_the_rest() -> void:
	var notes := Notes.new()
	equal(notes.all(), [], "empty")
	notes.note("exporter.link_skipped", "path", "a")
	notes.note("exporter.link_skipped", "path", "b")
	notes.note("exporter.platform_omitted")
	equal(notes.all(), [{"code": "exporter.link_skipped", "count": 2, "path": "a"}, {"code": "exporter.platform_omitted", "count": 1}], "counted by code")
