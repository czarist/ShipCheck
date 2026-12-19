extends RefCounted
## The fixture of the E6 tests: a small UI scene set written as text (what a developer's .tscn holds), a theme,
## and the project settings of the UI exports; plus the plain node records that the engine-free tests feed
## to core/ui (the shape the seam produces, docs of core/ui/contrast.gd and layout.gd).

const REPO := "/repo"


## A colour as the .tscn text writes it: 8-bit channels as floats of enough digits to come back exactly.
static func rgb(hex: int, alpha: float = 1.0) -> String:
	return "Color(%.7f, %.7f, %.7f, %.7f)" % [((hex >> 16) & 255) / 255.0, ((hex >> 8) & 255) / 255.0, (hex & 255) / 255.0, alpha]


## The screen `menu`: marks by metadata, a declared id, every state the exports must tell apart.
static func menu_scene() -> String:
	var t := PackedStringArray()
	t.append("[gd_scene load_steps=2 format=3]\n")
	t.append("[ext_resource type=\"Script\" path=\"res://ui/painter.gd\" id=\"1_painter\"]\n")
	t.append("[sub_resource type=\"StyleBoxFlat\" id=\"PanelFill\"]\nbg_color = " + rgb(0x303030) + "\n")
	t.append("[sub_resource type=\"StyleBoxFlat\" id=\"ButtonFill\"]\nbg_color = " + rgb(0x404040) + "\n")
	t.append("[node name=\"Menu\" type=\"Control\"]\nlayout_mode = 3\nanchors_preset = 15\nanchor_right = 1.0\nanchor_bottom = 1.0\ngrow_horizontal = 2\ngrow_vertical = 2\n")
	t.append("[node name=\"Backdrop\" type=\"ColorRect\" parent=\".\"]\nlayout_mode = 1\nanchors_preset = 15\nanchor_right = 1.0\nanchor_bottom = 1.0\ncolor = " + rgb(0x202020) + "\nmetadata/shipcheck_decor = true\n")
	t.append(_free("Panel", "PanelContainer", ".", 10, 10, 410, 300) + "theme_override_styles/panel = SubResource(\"PanelFill\")\n")
	t.append("[node name=\"Box\" type=\"VBoxContainer\" parent=\"Panel\"]\nlayout_mode = 2\n")
	t.append("[node name=\"Title\" type=\"Label\" parent=\"Panel/Box\"]\nlayout_mode = 2\ntext = \"ShipCheck\"\ntheme_override_colors/font_color = " + rgb(0xe0e0e0) + "\ntheme_override_font_sizes/font_size = 32\n")
	t.append("[node name=\"Hint\" type=\"Label\" parent=\"Panel/Box\"]\nlayout_mode = 2\ntext = \"Press play to start\"\ntheme_override_colors/font_color = " + rgb(0x707070) + "\n")
	t.append("[node name=\"Plain\" type=\"Label\" parent=\"Panel/Box\"]\nlayout_mode = 2\ntext = \"Plain\"\n")
	t.append("[node name=\"Play\" type=\"Button\" parent=\"Panel/Box\"]\nlayout_mode = 2\ntext = \"Play\"\ntheme_override_colors/font_color = " + rgb(0xffffff) + "\ntheme_override_styles/normal = SubResource(\"ButtonFill\")\nmetadata/shipcheck_id = \"PlayButton\"\n")
	t.append("[node name=\"Locked\" type=\"Button\" parent=\"Panel/Box\"]\nlayout_mode = 2\ndisabled = true\ntext = \"Locked\"\n")
	t.append(_free("Wide", "Button", ".", 1500, 100, 1620, 140) + "text = \"Wide\"\n")
	t.append("[node name=\"RightEdge\" type=\"Button\" parent=\".\"]\nlayout_mode = 1\nanchors_preset = 1\nanchor_left = 1.0\nanchor_right = 1.0\noffset_left = -130.0\noffset_top = 200.0\noffset_right = -10.0\noffset_bottom = 240.0\ngrow_horizontal = 0\ntext = \"Edge\"\n")
	t.append(_free("Over1", "Button", ".", 500, 300, 620, 340) + "text = \"A\"\n")
	t.append(_free("Over2", "Button", ".", 540, 310, 660, 350) + "text = \"B\"\nz_index = 2\n")
	t.append(_free("Tiny", "Button", ".", 700, 40, 720, 60) + "text = \"\"\n")
	t.append(_free("Spin", "Button", ".", 900, 200, 1000, 240) + "text = \"Spin\"\nrotation = 1.5707963\n")
	t.append(_free("Clipper", "Panel", ".", 20, 400, 220, 500) + "clip_contents = true\n")
	t.append(_free("Inner", "Button", "Clipper", 150, 10, 350, 50) + "text = \"Inner\"\n")
	t.append(_free("Scroll", "ScrollContainer", ".", 20, 520, 320, 600))
	t.append("[node name=\"Rows\" type=\"VBoxContainer\" parent=\"Scroll\"]\nlayout_mode = 2\n")
	for n in 6:
		t.append("[node name=\"Line%d\" type=\"Label\" parent=\"Scroll/Rows\"]\nlayout_mode = 2\ntext = \"Line %d\"\ntheme_override_colors/font_color = %s\n" % [n, n, rgb(0xffffff)])
	t.append(_free("Long", "Label", ".", 400, 420, 520, 444) + "text = \"A very long label text that does not fit its box\"\ntext_overrun_behavior = 3\ntheme_override_colors/font_color = " + rgb(0xffffff) + "\n")
	t.append(_free("Wrap", "Label", ".", 400, 460, 500, 480) + "text = \"A very long label text that does not fit its box\"\nclip_text = true\nautowrap_mode = 3\ntheme_override_colors/font_color = " + rgb(0xffffff) + "\n")
	t.append(_free("Fits", "Label", ".", 400, 500, 520, 524) + "text = \"Fits\"\ntext_overrun_behavior = 3\ntheme_override_colors/font_color = " + rgb(0xffffff) + "\n")
	t.append(_free("Faded", "Label", ".", 600, 500, 700, 524) + "text = \"Faded\"\nmodulate = Color(1, 1, 1, 0.5)\ntheme_override_colors/font_color = " + rgb(0xffffff) + "\n")
	t.append(_free("Icon", "TextureRect", ".", 20, 620, 52, 652))
	t.append(_free("Mystery", "RichTextLabel", ".", 700, 300, 800, 340) + "text = \"Rich\"\n")
	t.append(_free("Painted", "Label", ".", 800, 340, 900, 364) + "script = ExtResource(\"1_painter\")\ntext = \"Painted\"\n")
	t.append(_free("Ghost", "Label", ".", 800, 300, 900, 324) + "visible = false\ntext = \"Ghost\"\n")
	t.append(_free("Skipped", "Control", ".", 900, 300, 1000, 340) + "metadata/shipcheck_skip = true\n")
	t.append(_free("Inside", "Label", "Skipped", 0, 0, 100, 24) + "text = \"Inside\"\n")
	return "\n".join(t)


## One Control of the scene with free offsets (a child of a plain Control or Panel, not of a container).
static func _free(node_name: String, type: String, parent: String, left: int, top: int, right: int, bottom: int) -> String:
	return "[node name=\"%s\" type=\"%s\" parent=\"%s\"]\nlayout_mode = 0\noffset_left = %d.0\noffset_top = %d.0\noffset_right = %d.0\noffset_bottom = %d.0\n" % [node_name, type, parent, left, top, right, bottom]


## A theme that turns the default Label colour dark.
static func theme_tres() -> String:
	return "[gd_resource type=\"Theme\" format=3]\n\n[resource]\nLabel/colors/font_color = " + rgb(0x101010) + "\n"


## The `[shipcheck]` section of the fixture project.
static func settings(extra: String = "") -> String:
	return """
[shipcheck]

ui/screens=[{"backdrop": "#202020", "id": "menu", "scene": "res://ui/menu.tscn"}]
ui/themes=[{"id": "dark"}, {"id": "bright", "name": "Bright", "theme": "res://ui/bright.tres"}]
ui/reference_resolution=Vector2i(1920, 1080)
ui/resolutions=[Vector2i(1280, 720), Vector2i(1920, 1080), {"height": 600, "width": 800}]
ui/safe_area={"bottom": 10, "left": 20, "right": 20, "top": 10}
ui/build="1.2.3"
""" + extra


## A project of its own with the plugin and the fixture scenes, as a developer has them: the folder.
static func project(dir: String, extra_settings: String = "", scene: String = "", whole_settings: String = "") -> String:
	OS.execute("cp", ["-R", REPO.path_join("exporters/godot/addons"), dir.path_join("addons")])
	var section := whole_settings if whole_settings != "" else settings(extra_settings)
	_put(dir, "project.godot", "config_version=5\n\n[application]\n\nconfig/name=\"Fixture Game\"\n" + section)
	_put(dir, "ui/menu.tscn", scene if scene != "" else menu_scene())
	_put(dir, "ui/bright.tres", theme_tres())
	_put(dir, "ui/painter.gd", "extends Label\n\n\nfunc _draw() -> void:\n\tpass\n")
	return dir


static func _put(dir: String, relative: String, text: String) -> void:
	DirAccess.make_dir_recursive_absolute(dir.path_join(relative).get_base_dir())
	var file := FileAccess.open(dir.path_join(relative), FileAccess.WRITE)
	file.store_string(text)
	file.close()


## A node record as the seam makes it, with the members a test does not name set to the plain values.
static func node(path: String, classes: Array, extra: Dictionary = {}) -> Dictionary:
	var record := {"path": path, "classes": classes, "parent": -1, "visible": true, "box": [0, 0, 100, 20], "clips": false,
			"z": 0, "tint": [255, 255, 255, 255], "self_tint": [255, 255, 255, 255], "marks": {}, "disabled": false,
			"layer": {"state": "none", "rgba": [0, 0, 0, 0]}}
	record.merge(extra, true)
	return record


## A Label record with its text colour, size and weight.
static func label(path: String, parent: int, colour: Array, extra: Dictionary = {}) -> Dictionary:
	var record := node(path, ["Label", "Control", "CanvasItem", "Node", "Object"], {"parent": parent, "text": {"fg": colour, "size": 16, "weight": 400}})
	record.merge(extra, true)
	return record


## A panel record with a flat fill.
static func panel(path: String, parent: int, rgba: Array, extra: Dictionary = {}) -> Dictionary:
	var record := node(path, ["Panel", "Control", "CanvasItem", "Node", "Object"], {"parent": parent, "layer": {"state": "flat", "rgba": rgba}})
	record.merge(extra, true)
	return record


## The command of the plugin run in `project` (a fresh process, as a developer's CI would): {"code", "output"}.
static func command(project: String, args: Array) -> Dictionary:
	var output := []
	var arguments := ["120", OS.get_executable_path(), "--headless", "--path", project, "--script", "res://addons/shipcheck/editor/write_ui.gd", "--"]
	arguments.append_array(args)
	var code := OS.execute("timeout", arguments, output, true)
	return {"code": code, "output": "\n".join(output)}
