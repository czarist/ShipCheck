extends "res://tests/case.gd"
## E6 acceptance (AGENTS.md row E6, docs/exporters.md 3.2, 3.3, 4.2, 11), in given/when/then form. The rules of
## the core are in test_ui_core.gd. Here: the real engine lays out a small scene set headless at three
## resolutions through the command of the plugin (a fresh process, as a developer's CI would run it), the
## files are read back and checked with the E1 validators, and the section 8.2 samples of both formats are
## rebuilt from node records through the exporters and compared byte for byte.

const Colour = preload("res://addons/shipcheck/core/ui/colour.gd")
const Export = preload("res://addons/shipcheck/core/ui/export.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Fixture = preload("res://tests/support/ui_fixture.gd")
const LayoutStress = preload("res://addons/shipcheck/core/formats/layout_stress.gd")
const Model = preload("res://addons/shipcheck/core/model.gd")
const UiContrast = preload("res://addons/shipcheck/core/formats/ui_contrast.gd")
const Version = preload("res://addons/shipcheck/core/version.gd")

const PLAIN := ["Control", "CanvasItem", "Node", "Object"]


func _json(path: String) -> Dictionary:
	return Model.from_json(read_text(path))["value"]


func _by_id(elements: Array) -> Dictionary:
	var found := {}
	for element in elements:
		found[element["id"]] = element
	return found


func _files(folder: String) -> Array:
	var names := Array(DirAccess.get_files_at(folder))
	names.sort()
	return names


## One run of the command on the fixture project, into a fresh folder: {"run", "out"}.
func _run(name: String, args: Array = [], extra: String = "", scene: String = "", whole: String = "") -> Dictionary:
	var project := Fixture.project(scratch(name + "-project"), extra, scene, whole)
	var out := scratch(name + "-out")
	var run := Fixture.command(project, ["--ui-out=" + out] + args)
	return {"run": run, "out": out, "project": project}


func test_given_the_fixture_scenes_when_the_command_runs_then_the_files_validate_and_hold_the_engines_values() -> void:
	# Given: three screens' worth of states in one scene, two themes, three resolutions. When: the command runs.
	var made := _run("e6-main")
	var run: Dictionary = made["run"]
	var out: String = made["out"]
	equal(run["code"], 0, "exit 0: " + run["output"].right(900))
	equal(_files(out), ["ui-001.layout-stress.json", "ui-bright-001.ui-contrast.json", "ui-dark-001.ui-contrast.json"], "one contrast file per theme, one layout file")
	# Then: every file is valid for the E1 validators.
	var dark := _json(out.path_join("ui-dark-001.ui-contrast.json"))
	var bright := _json(out.path_join("ui-bright-001.ui-contrast.json"))
	var layout := _json(out.path_join("ui-001.layout-stress.json"))
	equal(UiContrast.validate(dark), [], "dark validates")
	equal(UiContrast.validate(bright), [], "bright validates")
	equal(LayoutStress.validate(layout), [], "layout validates")
	for model in [dark, bright, layout]:
		equal(model["x-exporter"], "shipcheck-godot " + Version.VERSION, "signed")
		equal(model["export"]["engine"], "godot 4.8 stable", "the engine label")
		equal(model["export"]["build"], "1.2.3", "the build label from the settings")
	equal([dark["export"]["name"], bright["export"]["name"]], ["dark", "Bright"], "the theme names")
	# And: the contrast file holds the colours Godot resolved, nothing guessed.
	var d := _by_id(dark["screens"][0]["elements"])
	equal(d["Menu/Panel/Box/Title"], {"id": "Menu/Panel/Box/Title", "kind": "text", "fg": "#e0e0e0", "bg": "#303030", "sizePx": 32, "weight": 600}, "an override colour and size on a panel's flat fill; the font's weight is the engine's")
	equal(d["PlayButton"], {"id": "PlayButton", "kind": "text", "fg": "#ffffff", "bg": "#404040", "sizePx": 16, "weight": 600}, "a button on its own stylebox, with the id the mark gave")
	equal(d["Menu/Panel/Box/Plain"]["fg"], "#ffffff", "the default theme colour")
	equal(_by_id(bright["screens"][0]["elements"])["Menu/Panel/Box/Plain"]["fg"], "#101010", "the theme of the second file")
	equal(d["Menu/Wide"]["bg"], "#1c1c1c", "a translucent default button flattened over the declared backdrop")
	equal(d["Menu/Clipper/Inner"]["bg"], "#1b1b1b", "two translucent layers flattened, farthest first")
	equal(d["Menu/Faded"]["fg"], "#ffffff80", "the modulate alpha is in the colour")
	equal(d["Menu/Panel/Box/Locked"], {"id": "Menu/Panel/Box/Locked", "kind": "exempt"}, "a disabled button is exempt")
	equal(d["Menu/Backdrop"], {"id": "Menu/Backdrop", "kind": "exempt"}, "decor is exempt")
	for left_out in ["Menu/Tiny", "Menu/Icon", "Menu/Mystery", "Menu/Ghost", "Menu/Skipped/Inside", "Menu/Painted"]:
		check(not d.has(left_out), left_out + " is not exported")
	# And: the omissions are said, with their codes.
	check(run["output"].contains("exporter.element_unmarked"), "unmarked nodes are said")
	check(run["output"].contains("exporter.background_unknown"), "the label over a script that draws has no known background")
	check(run["output"].contains("exporter.element_assumed"), "what the class table assumed is said")
	# And: the layout has one entry per resolution, boxes as the engine laid them out.
	var layouts: Array = layout["layouts"]
	equal(layouts.size(), 3, "three resolutions")
	equal([layouts[0]["viewport"], layouts[1]["viewport"], layouts[2]["viewport"]], [{"width": 1280, "height": 720}, {"width": 1920, "height": 1080}, {"width": 800, "height": 600}], "in the order of the setting")
	equal(layouts[0]["safeArea"], {"x": 20, "y": 10, "w": 1240, "h": 700}, "the declared insets")
	equal(layouts[2]["safeArea"], {"x": 20, "y": 10, "w": 760, "h": 580}, "at every resolution")
	var widths := [1280, 1920, 800]
	for i in 3:
		var e := _by_id(layouts[i]["elements"])
		equal(e["Menu/Backdrop"], {"id": "Menu/Backdrop", "kind": "decor", "interactive": false, "x": 0, "y": 0, "w": widths[i], "h": layouts[i]["viewport"]["height"]}, "the backdrop follows the viewport")
		equal(e["Menu/RightEdge"]["x"], widths[i] - 130, "an anchor to the right edge")
		equal([e["Menu/Wide"]["x"], e["Menu/Wide"]["w"]], [1500, 120], "a box past the right edge is exported as it is")
		equal(e["Menu/Over1"], {"id": "Menu/Over1", "kind": "button", "interactive": true, "x": 500, "y": 300, "w": 120, "h": 40}, "overlapping buttons")
		equal(e["Menu/Over2"], {"id": "Menu/Over2", "kind": "button", "interactive": true, "x": 540, "y": 310, "w": 120, "h": 40, "z": 2}, "with the draw order")
		equal([e["Menu/Tiny"]["w"], e["Menu/Tiny"]["h"]], [20, 20], "a target of 20 pixels")
		equal([e["Menu/Spin"]["x"], e["Menu/Spin"]["y"], e["Menu/Spin"]["w"], e["Menu/Spin"]["h"]], [860, 200, 40, 100], "a rotated button: the box of its four corners")
		equal(e["Menu/Clipper"]["clip"], {"x": 20, "y": 400, "w": 200, "h": 100}, "a clipped panel")
		equal([e["Menu/Clipper/Inner"]["parent"], e["Menu/Clipper/Inner"]["x"], e["Menu/Clipper/Inner"]["w"]], ["Menu/Clipper", 170, 200], "its child reaches past the clip")
		equal([e["Menu/Scroll"]["scrolls"], e["Menu/Scroll"]["clip"]], [true, {"x": 20, "y": 520, "w": 300, "h": 80}], "a scroll container")
		equal([e["Menu/Scroll/Rows/Line0"]["parent"], e["Menu/Scroll/Rows/Line0"]["x"], e["Menu/Scroll/Rows/Line0"]["y"]], ["Menu/Scroll", 20, 520], "its rows hang from it, the unexported column is skipped")
		check(e["Menu/Scroll/Rows/Line5"]["y"] + e["Menu/Scroll/Rows/Line5"]["h"] > 600, "the rows run past the visible part")
		check(e["Menu/Long"].get("textOverflow", false), "an ellipsized label that its font measures wider than the box")
		check(e["Menu/Wrap"].get("textOverflow", false), "a wrapped label whose lines the engine cut")
		equal(e["Menu/Fits"]["textOverflow"], false, "a label that fits: the engine's report is false, written")
		check(not e["Menu/Mystery"].has("textOverflow"), "a text the seam has no report for has no member")
		equal([e["Menu/Icon"]["kind"], e["Menu/Icon"]["interactive"]], ["image", false], "an image")
		equal([e["PlayButton"]["interactive"], e["Menu/Panel/Box/Locked"]["interactive"]], [true, false], "a disabled button is not interactive")
		check(not e["Menu/Panel/Box/Title"].has("parent"), "an element with no exported ancestor has no parent")
		check(not e.has("Menu/Ghost") and not e.has("Menu/Skipped/Inside"), "hidden and skipped nodes are not exported")
	# And: nothing in the files carries a path of the machine, a time or a user name.
	for path in _files(out):
		var text := read_text(out.path_join(path))
		check(not text.contains("/tmp/") and not text.contains("res://") and not text.contains("godot/"), path + " has no path")
		check(not text.contains("e6-main"), path + " has no folder name")


func test_given_the_same_project_when_the_command_runs_twice_then_the_bytes_are_identical() -> void:
	var first := _run("e6-det-a")
	var second := _run("e6-det-b")
	equal(first["run"]["code"], 0, "first run")
	equal(second["run"]["code"], 0, "second run")
	equal(_files(first["out"]), _files(second["out"]), "the same names")
	for name in _files(first["out"]):
		equal(read_bytes(first["out"].path_join(name)), read_bytes(second["out"].path_join(name)), name + " is the same bytes")


func test_given_strict_when_the_scene_has_unmarked_nodes_then_the_contrast_export_is_refused_and_nothing_of_it_is_written() -> void:
	var made := _run("e6-strict", ["--strict"])
	equal(made["run"]["code"], 1, "exit 1")
	check(made["run"]["output"].contains("exporter.strict_failed"), "the code: " + made["run"]["output"].right(400))
	equal(_files(made["out"]), ["ui-001.layout-stress.json"], "the layout export had no omission and is written, the contrast one is not")


func test_given_a_wrong_mark_or_id_when_the_command_runs_then_nothing_is_written_and_the_code_says_which() -> void:
	var scene := Fixture.menu_scene()
	var mark := _run("e6-mark", [], "", scene.replace("metadata/shipcheck_id = \"PlayButton\"", "metadata/shipcheck_id = 5"))
	equal(mark["run"]["code"], 1, "a wrong type")
	check(mark["run"]["output"].contains("exporter.mark_invalid") and mark["run"]["output"].contains("Menu/Panel/Box/Play"), "names the node: " + mark["run"]["output"].right(400))
	equal(_files(mark["out"]), [], "nothing written")
	var long_id := _run("e6-long", [], "", scene.replace("metadata/shipcheck_id = \"PlayButton\"", "metadata/shipcheck_id = \"" + "p".repeat(65) + "\""))
	equal(long_id["run"]["code"], 1, "an id of 65 characters")
	check(long_id["run"]["output"].contains("exporter.id_too_long"), "never shortened")
	equal(_files(long_id["out"]), [], "nothing written")
	var spaced := _run("e6-space", [], "", scene.replace("[node name=\"Hint\"", "[node name=\"Hint line\"").replace("Panel/Box/Hint", "Panel/Box/Hint line"))
	check(spaced["run"]["output"].contains("exporter.id_invalid"), "a name with a space is refused, not rewritten: " + spaced["run"]["output"].right(400))
	equal(spaced["run"]["code"], 1, "exit 1")


func test_given_a_wrong_argument_or_setting_when_the_command_runs_then_the_exit_code_and_code_say_why() -> void:
	var bad := _run("e6-arg", ["--bogus"])
	equal(bad["run"]["code"], 2, "an unknown argument is exit 2")
	check(bad["run"]["output"].contains("exporter.switch_invalid"), "its code")
	equal(_files(bad["out"]), [], "nothing")
	equal(_run("e6-fmt", ["--formats=pdf"])["run"]["code"], 2, "an unknown format is exit 2")
	var only := _run("e6-only", ["--formats=layout_stress"])
	equal(only["run"]["code"], 0, "one format")
	equal(_files(only["out"]), ["ui-001.layout-stress.json"], "only that one")
	var no_matrix := _run("e6-nomatrix", ["--formats=layout_stress"], "", "", "[shipcheck]\n\nui/screens=[{\"id\": \"menu\", \"scene\": \"res://ui/menu.tscn\"}]\n")
	equal(no_matrix["run"]["code"], 1, "the layout export has no default matrix")
	check(no_matrix["run"]["output"].contains("exporter.config_invalid") and no_matrix["run"]["output"].contains("resolutions"), "the key: " + no_matrix["run"]["output"].right(300))
	var nothing := _run("e6-nothing", [], "", "", "[shipcheck]\n\nui/build=\"x\"\n")
	equal(nothing["run"]["code"], 1, "no screens, nothing to export")
	var missing := _run("e6-missing", [], "", "", "[shipcheck]\n\nui/screens=[{\"id\": \"menu\", \"scene\": \"res://ui/none.tscn\"}]\n")
	equal(missing["run"]["code"], 1, "a scene that does not load")
	check(missing["run"]["output"].contains("exporter.resource_unreadable"), "its code")
	var unmapped := _run("e6-theme", [], "", "", "[shipcheck]\n\nui/screens=[{\"id\": \"menu\", \"scene\": \"res://ui/menu.tscn\"}]\nui/themes=[{\"id\": \"x\", \"theme\": \"res://ui/none.tres\"}]\n")
	equal(unmapped["run"]["code"], 1, "a theme that does not load")
	check(unmapped["run"]["output"].contains("exporter.resource_unreadable"), "its code")


func test_given_no_output_argument_when_the_command_runs_then_the_files_go_below_the_project_and_never_outside() -> void:
	var project := Fixture.project(scratch("e6-default-project"))
	var run := Fixture.command(project, [])
	equal(run["code"], 0, "exit 0: " + run["output"].right(400))
	equal(_files(project.path_join("shipcheck-out")).size(), 3, "the default folder below the project")
	var outside := Fixture.project(scratch("e6-escape-project"), "ui/output_folder=\"../escape\"\n")
	var refused := Fixture.command(outside, [])
	equal(refused["code"], 1, "a folder that escapes the project is refused")
	check(refused["output"].contains("exporter.destination_missing"), "its code")
	check(not DirAccess.dir_exists_absolute(outside.get_base_dir().path_join("escape")), "and not created")


func test_given_the_plugin_enabled_when_the_editor_starts_headless_then_it_loads_without_a_script_error() -> void:
	var project := Fixture.project(scratch("e6-editor-project"))
	var file := FileAccess.open(project.path_join("project.godot"), FileAccess.READ)
	var text := file.get_as_text()
	file.close()
	var write := FileAccess.open(project.path_join("project.godot"), FileAccess.WRITE)
	write.store_string(text.replace("[shipcheck]", "[editor_plugins]\n\nenabled=PackedStringArray(\"res://addons/shipcheck/plugin.cfg\")\n\n[shipcheck]"))
	write.close()
	var output := []
	var code := OS.execute("timeout", ["120", OS.get_executable_path(), "--headless", "--editor", "--quit", "--path", project], output, true)
	var shown := "\n".join(output)
	equal(code, 0, "the editor starts and quits: " + shown.right(600))
	check(not shown.contains("SCRIPT ERROR") and not shown.contains("Parse Error"), "no script error: " + shown.right(600))


# --- the section 8.2 samples, rebuilt through the exporters -----------------------------------------------------

## The node records that would give `screen` of a sample contrast export: a flat panel of the element's `bg`
## behind a text or a component (the fill of the component is its `fg`), a plain node for an exempt one.
func _contrast_records(screen: Dictionary) -> Array:
	var nodes := []
	for element in screen["elements"]:
		var marks := {"contrast": element["kind"]}
		if element["kind"] == "exempt":
			nodes.append(Fixture.node(element["id"], PLAIN, {"marks": marks}))
			continue
		nodes.append(Fixture.panel(element["id"] + "/behind", -1, Colour.parse(element["bg"])))
		var parent := nodes.size() - 1
		if element["kind"] == "text":
			nodes.append(Fixture.node(element["id"], ["Label", "Control"], {"parent": parent, "marks": marks, "text": {"fg": Colour.parse(element["fg"]), "size": element["sizePx"], "weight": element.get("weight", 400)}}))
		else:
			nodes.append(Fixture.panel(element["id"], parent, Colour.parse(element["fg"]), {"marks": marks}))
	return nodes


func test_given_the_section_8_2_contrast_samples_when_rebuilt_from_records_then_the_bytes_equal_the_vectors() -> void:
	for profile in ["complete", "broken"]:
		var expected := _json(REPO.path_join("exporters/conformance/ui-contrast/%s.expected.json" % profile))
		var screens := []
		var shots := []
		for screen in expected["screens"]:
			screens.append({"id": screen["id"]})
			shots.append({"theme": "sample", "screen": screen["id"], "nodes": _contrast_records(screen)})
		var built := Export.contrast({"screens": screens, "themes": [{"id": "sample", "name": expected["export"]["name"]}], "signature": ""}, shots)
		equal(built["ok"], true, profile + " builds: " + str(built["problems"]))
		equal(built["files"].size(), 1, profile + " is one file")
		equal(Exporter.encode("ui_contrast", built["files"][0]["model"])["bytes"], read_bytes(REPO.path_join("exporters/conformance/ui-contrast/%s.expected.json" % profile)), profile + " is the section 8.2 sample, byte for byte")


## The node records of one layout of a sample: marks give the kind and the flag, the box is the sample's.
func _layout_records(layout: Dictionary) -> Array:
	var nodes := []
	var index := {}
	for element in layout["elements"]:
		var marks := {"layout": element["kind"], "interactive": element["interactive"]}
		if element.get("scrolls", false):
			marks["scrolls"] = true
		var box := [element["x"], element["y"], element["w"], element["h"]]
		if element.has("clip"):
			equal([element["clip"]["x"], element["clip"]["y"], element["clip"]["w"], element["clip"]["h"]], box, "the sample's clip is the element's own box")
		var extra := {"parent": index.get(element.get("parent", ""), -1), "box": box, "z": element.get("z", 0), "marks": marks, "clips": element.has("clip")}
		if element.has("textOverflow"):
			var lines := 2 if element["textOverflow"] else 1
			extra["overflow"] = {"lines": lines, "visible": 1, "trims": false, "wraps": true, "text_w": 10, "box_w": 20}
		nodes.append(Fixture.node(element["id"], PLAIN, extra))
		index[element["id"]] = nodes.size() - 1
	return nodes


func test_given_the_section_8_2_layout_samples_when_rebuilt_from_records_then_the_bytes_equal_the_vectors() -> void:
	for profile in ["complete", "broken"]:
		var expected := _json(REPO.path_join("exporters/conformance/layout-stress/%s.expected.json" % profile))
		var layouts := []
		for layout in expected["layouts"]:
			var size := {"width": layout["viewport"]["width"], "height": layout["viewport"]["height"]}
			if layout.has("safeArea"):
				var area: Dictionary = layout["safeArea"]
				size["safe_area"] = {"left": area["x"], "top": area["y"], "right": size["width"] - area["x"] - area["w"], "bottom": size["height"] - area["y"] - area["h"]}
			var built := Export.layout({"screens": [{"id": layout["screen"]}], "resolutions": [size], "name": expected["export"]["name"], "signature": ""},
					[{"screen": layout["screen"], "width": size["width"], "height": size["height"], "nodes": _layout_records(layout), "next": []}])
			equal(built["ok"], true, profile + " builds: " + str(built["problems"]))
			layouts.append(built["files"][0]["model"]["layouts"][0])
		var model := {"export": {"name": expected["export"]["name"]}, "layouts": layouts}
		equal(Exporter.encode("layout_stress", model)["bytes"], read_bytes(REPO.path_join("exporters/conformance/layout-stress/%s.expected.json" % profile)), profile + " is the section 8.2 sample, byte for byte")
