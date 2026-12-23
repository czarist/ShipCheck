extends Reference
## The seam of the UI exports (docs/exporters.md 3.2, 3.3, 4.2): reads a laid-out scene into the plain node
## records of core/ui (see core/ui/contrast.gd and layout.gd). Glue over the engine, outside the coverage gate:
## it only reads what Godot reports, and decides nothing about a format. Every colour is packed to integers
## here, every box is rounded outward here, and nothing is read from pixels.
##
## What it reads, from the nodes' own properties and theme (Godot 3.6.3, docs/exporters.md 12.3): the global
## box (`get_global_transform_with_canvas` applied to the node's rectangle, so rotation and scale are in it),
## `rect_clip_content`, the draw order (`z_index` and `z_as_relative` summed up the tree; the order of the siblings
## is the order of the records), `modulate` and `self_modulate`, `is_visible_in_tree`, the text colour and size of
## the node's current state, the flat fill of its stylebox, and for a Label the line counts and the measure of its
## own font.
##
## Where Godot 3 differs from 4.8: the default font is a `BitmapFont`, which has no size (its height in pixels is
## the size read, a `DynamicFont` gives its `size`) and no weight (400, unless the node's mark says another); the
## default theme draws a Button, a Panel and a LineEdit with `StyleBoxTexture`, which is not a flat colour, so
## their background is `unknown` unless a flat `StyleBoxFlat` is set on the node; there is no `clip_children`.

const Colour = preload("res://addons/shipcheck/core/ui/colour.gd")

const PREFIX = "shipcheck_"
const MARKS = ["contrast", "layout", "interactive", "scrolls", "fg", "bg", "weight", "id", "skip", "decor"]
const GROUPS = ["decor", "skip"]
const WHITE = [255, 255, 255, 255]
const DEFAULT_WEIGHT = 400
## A box that moved by less than this many pixels is the float noise of a transform, not a movement.
const EPSILON = 0.001
## The classes whose background is the stylebox of that name; the other classes that draw nothing of their own.
const STYLES = {"Panel": "panel", "PanelContainer": "panel", "ScrollContainer": "bg", "Label": "normal", "LineEdit": "normal"}
const NO_BACKGROUND = ["BoxContainer", "GridContainer", "MarginContainer", "CenterContainer", "AspectRatioContainer", "LinkButton"]
## The theme names of a Button in each draw state (`BaseButton.get_draw_mode`).
const BUTTON_STYLES = ["normal", "pressed", "hover", "disabled", "hover_pressed"]
const BUTTON_COLOURS = ["font_color", "font_color_pressed", "font_color_hover", "font_color_disabled", "font_color_hover_pressed"]


## The records of `root` and of every Control below it, in tree order; `root` is named by its name, a
## descendant by the path under it (`Menu/Panel/Play`).
static func take(root: Node) -> Array:
	var nodes := []
	_walk(root, root, -1, WHITE, 0, nodes)
	return nodes


static func _walk(node: Node, root: Node, parent: int, tint: Array, z: int, nodes: Array) -> void:
	var next_parent := parent
	var next_tint := tint
	var next_z := z
	if node is CanvasItem:
		next_tint = Colour.tint(tint, _pack(node.modulate))
		var own = node.get("z_index")  # only a Node2D has it in Godot 3: a Control is drawn in tree order, so its z is the parent's
		if own != null:
			next_z = z + own if node.get("z_as_relative") != false else own
	if node is Control:
		nodes.append(_record(node, root, parent, next_tint, next_z))
		next_parent = nodes.size() - 1
	for child in node.get_children():
		# The two scroll bars of a ScrollContainer are children in Godot 3 (`_h_scroll`, `_v_scroll`; Godot 4 keeps them
		# internal): the engine's own parts, not the developer's elements, so they are not exported.
		if node is ScrollContainer and child is ScrollBar and child.name.begins_with("_"):
			continue
		_walk(child, root, next_parent, next_tint, next_z, nodes)


static func _record(c: Control, root: Node, parent: int, tint: Array, z: int) -> Dictionary:
	var record := {"path": _path(c, root), "classes": _classes(c), "parent": parent, "visible": c.is_visible_in_tree(),
			"box": _box(c), "clips": c.rect_clip_content, "z": z,
			"tint": tint, "self_tint": _pack(c.self_modulate), "marks": _marks(c),
			"disabled": c is BaseButton and c.disabled, "layer": _layer(c)}
	var text := _text(c)
	if not text.empty():
		record["text"] = text
	if c is Label and c.text != "":
		record["overflow"] = _overflow(c)
	return record


static func _path(c: Node, root: Node) -> String:
	return str(root.name) if c == root else str(root.name) + "/" + str(root.get_path_to(c))


## The native class of the node, then its ancestors up to Object.
static func _classes(c: Object) -> Array:
	var classes := []
	var name := c.get_class()
	while name != "":
		classes.append(name)
		name = ClassDB.get_parent_class(name)
	return classes


static func _pack(colour: Color) -> Array:
	return Colour.pack(colour.r, colour.g, colour.b, colour.a)


## The rectangle of the node in viewport pixels: the bounding box of its four corners, rounded outward
## (the origin down, the far edge up), so a box never shrinks (docs/layout-stress.md 8.7 step 3).
static func _box(c: Control) -> Array:
	var transform: Transform2D = c.get_global_transform_with_canvas()
	var rect := Rect2(transform.xform(Vector2.ZERO), Vector2.ZERO)
	for corner in [Vector2(c.rect_size.x, 0), Vector2(0, c.rect_size.y), c.rect_size]:
		rect = rect.expand(transform.xform(corner))
	var x := int(floor(rect.position.x + EPSILON))
	var y := int(floor(rect.position.y + EPSILON))
	return [x, y, int(ceil(rect.end.x - EPSILON)) - x, int(ceil(rect.end.y - EPSILON)) - y]


## The `shipcheck_*` metadata and the groups `shipcheck_decor` and `shipcheck_skip`, as the developer set them.
static func _marks(c: Node) -> Dictionary:
	var marks := {}
	for name in MARKS:
		if c.has_meta(PREFIX + name):
			marks[name] = c.get_meta(PREFIX + name)
	for name in GROUPS:
		if not marks.has(name) and c.is_in_group(PREFIX + name):
			marks[name] = true
	return marks


## What the node draws behind its content: `flat` (the fill of the stylebox or the colour of a ColorRect),
## `none`, or `unknown` for an image, a gradient, a class this seam does not know and a script that has its
## own `_draw`.
static func _layer(c: Control) -> Dictionary:
	if _draws(c):
		return {"state": "unknown", "rgba": [0, 0, 0, 0]}
	if c is ColorRect:
		return {"state": "flat", "rgba": _pack(c.color)}
	if c is Button and c.flat and c.get_draw_mode() == BaseButton.DRAW_NORMAL:
		return {"state": "none", "rgba": [0, 0, 0, 0]}
	var style := _style_name(c)
	if style != "":
		return _fill(c.get_stylebox(style))
	for name in _classes(c):
		if NO_BACKGROUND.has(name) or (name == "Control" and c.get_class() == "Control"):
			return {"state": "none", "rgba": [0, 0, 0, 0]}
	return {"state": "unknown", "rgba": [0, 0, 0, 0]}


static func _fill(style: StyleBox) -> Dictionary:
	if style is StyleBoxEmpty:
		return {"state": "none", "rgba": [0, 0, 0, 0]}
	if style is StyleBoxFlat:
		if not style.draw_center:
			return {"state": "none", "rgba": [0, 0, 0, 0]}
		return {"state": "flat", "rgba": _pack(style.bg_color)}
	return {"state": "unknown", "rgba": [0, 0, 0, 0]}


## The stylebox the node draws behind itself now: a Button's depends on its draw state and a flat Button draws
## none in its normal state. "" for a class without a known stylebox.
static func _style_name(c: Control) -> String:
	if c is Button:
		var mode: int = c.get_draw_mode()
		if mode == BaseButton.DRAW_HOVER_PRESSED and not c.has_stylebox("hover_pressed"):
			return "pressed"
		return BUTTON_STYLES[mode]
	for name in _classes(c):
		if STYLES.has(name):
			return STYLES[name]
	return ""


## Whether a script of the node defines `_draw`: it may paint anything, so the background is not known.
static func _draws(c: Object) -> bool:
	var script: Script = c.get_script()
	while script != null:
		for method in script.get_script_method_list():
			if method["name"] == "_draw":
				return true
		script = script.get_base_script()
	return false


## The colour, pixel size and weight of the text of a Label, a Button, a LinkButton or a LineEdit in its
## current state; {} for anything else or for an empty text. The size is the font's pixel size (a DynamicFont's
## `size`, a BitmapFont's height) times the scale of the node, rounded to the nearest pixel. The weight is
## always 400: Godot 3 fonts carry none (a `shipcheck_weight` mark says another).
static func _text(c: Control) -> Dictionary:
	var colour := ""
	var content := ""
	if c is Label:
		colour = "font_color"
		content = c.text
	elif c is Button or c is LinkButton:
		var mode: int = c.get_draw_mode()
		colour = BUTTON_COLOURS[mode]
		if mode == BaseButton.DRAW_HOVER_PRESSED and not c.has_color(colour):
			colour = "font_color_pressed"
		if mode == BaseButton.DRAW_NORMAL and c.has_focus() and c.has_color("font_color_focus"):
			colour = "font_color_focus"
		content = c.text
	elif c is LineEdit:
		colour = "font_color" if c.editable else "font_color_uneditable"
		content = c.text
	if content == "":
		return {}
	var scale: float = abs(c.get_global_transform_with_canvas().get_scale().y)
	return {"fg": _pack(c.get_color(colour)), "size": int(floor(_font_size(c.get_font("font")) * scale + 0.5)), "weight": DEFAULT_WEIGHT}


## The pixel size of a font: a DynamicFont's `size`, else the height of the font (a BitmapFont has no size).
static func _font_size(font: Font) -> int:
	if font == null:
		return 0
	if font is DynamicFont:
		return font.size
	return int(font.get_height())


## What a Label reports of its own text: the lines it has and the lines it shows, whether it clips, whether it
## wraps, and its font's measure of the widest line against the box (Godot has no flag for a single line that is
## clipped, so this measure is the engine's own).
static func _overflow(c: Label) -> Dictionary:
	var shown := c.tr(c.text)
	if c.uppercase:
		shown = shown.to_upper()
	var font := c.get_font("font")
	var width := 0.0
	for line in shown.split("\n"):
		var line_width: float = font.get_string_size(line).x
		if line_width > width:
			width = line_width
	return {"lines": c.get_line_count(), "visible": c.get_visible_line_count(), "trims": c.clip_text,
			"wraps": c.autowrap, "text_w": int(ceil(width)), "box_w": int(floor(c.rect_size.x))}
