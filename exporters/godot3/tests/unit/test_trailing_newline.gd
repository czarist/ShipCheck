extends "res://tests/case.gd"
## Regression test for the trailing line feed (E18): a grammar anchored with `$` accepted `"#aabbcc\n"`, because `$` also
## matches before a final line feed. Every grammar of the core is anchored with `\z` (the very end of the text) now: its
## sample is accepted, the same sample with `\n` or `\r\n` after it is not.

const Colour = preload("res://addons/shipcheck/core/ui/colour.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")

const GRAMMARS = [
	["res://addons/shipcheck/core/capture/guard.gd", "COUNT", "5"],
	["res://addons/shipcheck/core/capture/session.gd", "STALE", "ab.cd.shipcheck-spool"],
	["res://addons/shipcheck/core/formats/audio_cues.gd", "ID", "cue_a"],
	["res://addons/shipcheck/core/formats/input_sequence.gd", "ID", "dev_a"],
	["res://addons/shipcheck/core/formats/layout_stress.gd", "ID", "a/b"],
	["res://addons/shipcheck/core/formats/manifest.gd", "GROUP", "data"],
	["res://addons/shipcheck/core/formats/manifest.gd", "PLATFORM", "windows-x64"],
	["res://addons/shipcheck/core/formats/manifest.gd", "SHA256", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"],
	["res://addons/shipcheck/core/formats/performance_budget.gd", "ID", "scene_a"],
	["res://addons/shipcheck/core/formats/session_stability.gd", "ID", "mem"],
	["res://addons/shipcheck/core/formats/ui_contrast.gd", "ID", "title"],
	["res://addons/shipcheck/core/formats/ui_contrast.gd", "COLOUR", "#aabbcc"],
	["res://addons/shipcheck/core/sink.gd", "STEM", "session"],
	["res://addons/shipcheck/core/sink.gd", "SUFFIX", ".perf-capture.json"],
	["res://addons/shipcheck/core/ui/classify.gd", "ID", "x"],
	["res://addons/shipcheck/core/ui/colour.gd", "HEX", "#aabbcc"],
	["res://addons/shipcheck/core/ui/export.gd", "NAME", "ui"],
	["res://addons/shipcheck/core/ui/export.gd", "SCENE", "res://a.tscn"],
	["res://addons/shipcheck/core/ui/export.gd", "THEME", "res://a.tres"],
]


func _accepts(script_path: String, name: String, text: String) -> bool:
	var pattern: String = load(script_path).get_script_constant_map()[name]
	var compiled := RegEx.new()
	compiled.compile(pattern)
	return compiled.search(text) != null


func test_a_trailing_line_feed_is_not_part_of_any_grammar() -> void:
	for row in GRAMMARS:
		var label: String = "%s.%s" % [row[0].get_file(), row[1]]
		check(_accepts(row[0], row[1], row[2]), label + " accepts its sample")
		check(not _accepts(row[0], row[1], row[2] + "\n"), label + " refuses a trailing line feed")
		check(not _accepts(row[0], row[1], row[2] + "\r\n"), label + " refuses a trailing CR LF")
		check(not _accepts(row[0], row[1], row[2] + "\r"), label + " refuses a trailing CR")


func test_the_colour_with_a_trailing_line_feed_is_not_a_colour() -> void:
	equal(Colour.parse("#aabbcc"), [170, 187, 204, 255], "the plain colour parses")
	equal(Colour.parse("#aabbcc\n"), [], "a trailing line feed is refused")
	equal(Colour.parse("#aabbcc\r\n"), [], "a trailing CR LF is refused")
	equal(Colour.parse("#aabbcc80\n"), [], "with an alpha too")
	check(not Check.matches(Colour.HEX, "#aabbcc\n"), "Check.matches agrees")
