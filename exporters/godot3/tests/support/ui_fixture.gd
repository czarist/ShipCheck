extends Reference
## The fixture of the UI tests (E6, E17): a small UI scene set written as text (what a developer's .tscn holds in
## Godot 3, format 2), a theme, and the project settings of the UI exports; plus the plain node records that the
## engine-free tests feed to core/ui (the shape the seam produces, docs of core/ui/contrast.gd and layout.gd).

const REPO = "/repo"


## A colour as the .tscn text writes it: 8-bit channels as floats of enough digits to come back exactly.
static func rgb(hex: int, alpha: float = 1.0) -> String:
	return "Color( %.7f, %.7f, %.7f, %.7f )" % [((hex >> 16) & 255) / 255.0, ((hex >> 8) & 255) / 255.0, (hex & 255) / 255.0, alpha]


## The marks of a node as a `.tscn` writes them: the metadata `shipcheck_<name>` (`__meta__` in Godot 3).
static func marks(pairs: Dictionary) -> String:
	var parts := PoolStringArray()
	for key in pairs:
		parts.append("\"shipcheck_%s\": %s" % [key, to_json(pairs[key])])
	return "__meta__ = {\n" + parts.join(",\n") + "\n}\n"


## The screen `menu`: marks by metadata, a declared id, every state the exports must tell apart.
static func menu_scene() -> String:
	var t := PoolStringArray()
	t.append("[gd_scene load_steps=5 format=2]\n")
	t.append("[ext_resource path=\"res://ui/painter.gd\" type=\"Script\" id=1]\n")
	t.append("[sub_resource type=\"StyleBoxFlat\" id=1]\nbg_color = " + rgb(0x303030) + "\n")
	t.append("[sub_resource type=\"StyleBoxFlat\" id=2]\nbg_color = " + rgb(0x404040) + "\n")
	t.append("[sub_resource type=\"StyleBoxFlat\" id=3]\nbg_color = Color( 0.1019608, 0.1019608, 0.1019608, 0.6 )\n")
	t.append("[sub_resource type=\"StyleBoxEmpty\" id=4]\n")
	t.append("[node name=\"Menu\" type=\"Control\"]\nanchor_right = 1.0\nanchor_bottom = 1.0\n")
	t.append("[node name=\"Backdrop\" type=\"ColorRect\" parent=\".\"]\nanchor_right = 1.0\nanchor_bottom = 1.0\ncolor = " + rgb(0x202020) + "\n" + marks({"decor": true}))
	t.append(_free("Panel", "PanelContainer", ".", 10, 10, 410, 300) + "custom_styles/panel = SubResource( 1 )\n")
	t.append("[node name=\"Box\" type=\"VBoxContainer\" parent=\"Panel\"]\nmargin_left = 7.0\nmargin_top = 7.0\nmargin_right = 393.0\nmargin_bottom = 293.0\n")
	t.append("[node name=\"Title\" type=\"Label\" parent=\"Panel/Box\"]\nmargin_right = 100.0\nmargin_bottom = 14.0\ntext = \"ShipCheck\"\ncustom_colors/font_color = " + rgb(0xe0e0e0) + "\n" + marks({"weight": 700}))
	t.append("[node name=\"Hint\" type=\"Label\" parent=\"Panel/Box\"]\nmargin_right = 100.0\nmargin_bottom = 14.0\ntext = \"Press play to start\"\ncustom_colors/font_color = " + rgb(0x707070) + "\n")
	t.append("[node name=\"Plain\" type=\"Label\" parent=\"Panel/Box\"]\nmargin_right = 100.0\nmargin_bottom = 14.0\ntext = \"Plain\"\n")
	t.append("[node name=\"Play\" type=\"Button\" parent=\"Panel/Box\"]\nmargin_right = 100.0\nmargin_bottom = 20.0\ntext = \"Play\"\ncustom_colors/font_color = " + rgb(0xffffff) + "\ncustom_styles/normal = SubResource( 2 )\n" + marks({"id": "PlayButton"}))
	t.append("[node name=\"Locked\" type=\"Button\" parent=\"Panel/Box\"]\nmargin_right = 100.0\nmargin_bottom = 20.0\ndisabled = true\ntext = \"Locked\"\n")
	t.append(_free("Wide", "Button", ".", 1500, 100, 1620, 140) + "text = \"Wide\"\ncustom_styles/normal = SubResource( 3 )\n")
	t.append("[node name=\"RightEdge\" type=\"Button\" parent=\".\"]\nanchor_left = 1.0\nanchor_right = 1.0\nmargin_left = -130.0\nmargin_top = 200.0\nmargin_right = -10.0\nmargin_bottom = 240.0\ntext = \"Edge\"\n")
	t.append(_free("Over1", "Button", ".", 500, 300, 620, 340) + "text = \"A\"\n")
	t.append(_free("Over2", "Button", ".", 540, 310, 660, 350) + "text = \"B\"\n")
	t.append(_free("Tiny", "Button", ".", 700, 40, 720, 60) + "custom_styles/normal = SubResource( 4 )\ntext = \"\"\n")
	t.append(_free("Spin", "Button", ".", 900, 200, 1000, 240) + "text = \"Spin\"\nrect_rotation = 90.0\n")
	t.append(_free("Clipper", "Panel", ".", 20, 400, 220, 500) + "rect_clip_content = true\ncustom_styles/panel = SubResource( 3 )\n")
	t.append(_free("Inner", "Button", "Clipper", 150, 10, 350, 50) + "text = \"Inner\"\ncustom_styles/normal = SubResource( 3 )\n")
	t.append(_free("Scroll", "ScrollContainer", ".", 20, 520, 320, 600))
	t.append("[node name=\"Rows\" type=\"VBoxContainer\" parent=\"Scroll\"]\nmargin_right = 300.0\nmargin_bottom = 104.0\n")
	for n in 6:
		t.append("[node name=\"Line%d\" type=\"Label\" parent=\"Scroll/Rows\"]\nmargin_right = 300.0\nmargin_bottom = 14.0\ntext = \"Line %d\"\ncustom_colors/font_color = %s\n" % [n, n, rgb(0xffffff)])
	t.append(_free("Long", "Label", ".", 400, 420, 520, 444) + "text = \"A very long label text that does not fit its box\"\nclip_text = true\ncustom_colors/font_color = " + rgb(0xffffff) + "\n")
	t.append(_free("Wrap", "Label", ".", 400, 460, 500, 480) + "text = \"A very long label text that does not fit its box\"\nclip_text = true\nautowrap = true\ncustom_colors/font_color = " + rgb(0xffffff) + "\n")
	t.append(_free("Fits", "Label", ".", 400, 500, 520, 524) + "text = \"Fits\"\nclip_text = true\ncustom_colors/font_color = " + rgb(0xffffff) + "\n")
	t.append(_free("Faded", "Label", ".", 600, 500, 700, 524) + "text = \"Faded\"\nmodulate = Color( 1, 1, 1, 0.5 )\ncustom_colors/font_color = " + rgb(0xffffff) + "\n")
	t.append(_free("Big", "Label", ".", 600, 540, 700, 560) + "text = \"Big\"\nrect_scale = Vector2( 2, 2 )\ncustom_colors/font_color = " + rgb(0xffffff) + "\n")
	t.append(_free("Icon", "TextureRect", ".", 20, 620, 52, 652))
	t.append(_free("Mystery", "RichTextLabel", ".", 700, 300, 800, 340) + "text = \"Rich\"\n")
	t.append(_free("Painted", "Label", ".", 800, 340, 900, 364) + "script = ExtResource( 1 )\ntext = \"Painted\"\n")
	t.append(_free("Ghost", "Label", ".", 800, 300, 900, 324) + "visible = false\ntext = \"Ghost\"\n")
	t.append(_free("Skipped", "Control", ".", 900, 300, 1000, 340) + marks({"skip": true}))
	t.append(_free("Inside", "Label", "Skipped", 0, 0, 100, 24) + "text = \"Inside\"\n")
	return t.join("\n")


## One Control of the scene with free margins (a child of a plain Control or Panel, not of a container).
static func _free(node_name: String, type: String, parent: String, left: int, top: int, right: int, bottom: int) -> String:
	return "[node name=\"%s\" type=\"%s\" parent=\"%s\"]\nmargin_left = %d.0\nmargin_top = %d.0\nmargin_right = %d.0\nmargin_bottom = %d.0\n" % [node_name, type, parent, left, top, right, bottom]


## A theme that turns the default Label colour dark.
static func theme_tres() -> String:
	return "[gd_resource type=\"Theme\" format=2]\n\n[resource]\nLabel/colors/font_color = " + rgb(0x101010) + "\n"


## The `[shipcheck]` section of the fixture project.
static func settings(extra: String = "") -> String:
	return """
[shipcheck]

ui/screens=[ { "backdrop": "#202020", "id": "menu", "scene": "res://ui/menu.tscn" } ]
ui/themes=[ { "id": "dark" }, { "id": "bright", "name": "Bright", "theme": "res://ui/bright.tres" } ]
ui/reference_resolution=Vector2( 1920, 1080 )
ui/resolutions=[ Vector2( 1280, 720 ), Vector2( 1920, 1080 ), { "height": 600, "width": 800 } ]
ui/safe_area={ "bottom": 10, "left": 20, "right": 20, "top": 10 }
ui/build="1.2.3"
""" + extra


## A project of its own with the plugin and the fixture scenes, as a developer has them: the folder.
static func project(dir: String, extra_settings: String = "", scene: String = "", whole_settings: String = "") -> String:
	OS.execute("cp", ["-R", REPO.plus_file("exporters/godot3/addons"), dir.plus_file("addons")], true)
	var section := whole_settings if whole_settings != "" else settings(extra_settings)
	_put(dir, "project.godot", "config_version=4\n\n[application]\n\nconfig/name=\"Fixture Game\"\n" + section)
	_put(dir, "ui/menu.tscn", scene if scene != "" else menu_scene())
	_put(dir, "ui/bright.tres", theme_tres())
	_put(dir, "ui/painter.gd", "extends Label\n\n\nfunc _draw():\n\tpass\n")
	return dir


static func _put(dir: String, relative: String, text: String) -> void:
	Directory.new().make_dir_recursive(dir.plus_file(relative).get_base_dir())
	var file := File.new()
	file.open(dir.plus_file(relative), File.WRITE)
	file.store_buffer(text.to_utf8())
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
	var arguments := ["120", OS.get_executable_path(), "--path", project, "--script", "res://addons/shipcheck/editor/write_ui.gd", "--"]
	arguments.append_array(args)
	var code := OS.execute("timeout", arguments, true, output, true)
	return {"code": code, "output": PoolStringArray(output).join("\n")}
