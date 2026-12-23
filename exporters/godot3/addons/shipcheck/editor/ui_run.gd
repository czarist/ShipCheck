extends Reference
## One run of the UI exports for the editor action and the headless command (docs/exporters.md 3.2, 3.3, 4.2):
## loads each chosen scene, lays it out in a Viewport of the chosen size (the contrast export at the reference
## resolution, the layout stress export once per entry of the matrix), waits the configured frames for the layout
## to settle, reads the node records with ui_snapshot.gd and hands them to the engine-free builder of
## core/ui/export.gd. Godot 3 has no SubViewport: the node is a `Viewport` child of the root (12.3).
##
## Coroutines: the frames are awaited on the SceneTree (`yield(tree, "idle_frame")`). Every function here yields
## before it does anything else, so a caller always gets a function state back and awaits it with
## `yield(Run.run(...), "completed")`. Glue, outside the coverage gate.

const Export = preload("res://addons/shipcheck/core/ui/export.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Settings = preload("res://addons/shipcheck/editor/ui_settings.gd")
const Snapshot = preload("res://addons/shipcheck/editor/ui_snapshot.gd")

const DEFAULT_FRAMES = 2


## Exports every format of `formats` into `folder` (absolute, existing), prints what it did and what it left
## out. Returns 0 when every file was written and 1 when something was refused (the format that was refused
## wrote nothing).
static func run(tree: SceneTree, config: Dictionary, formats: Array, folder: String) -> int:
	yield(tree, "idle_frame")
	var code := 0
	if formats.empty():
		printerr("shipcheck: " + Messages.text({"code": "exporter.config_invalid", "key": "screens"}))
		return 1
	for id in formats:
		var result: Dictionary = yield(_one(tree, config, id, folder), "completed")
		for note in result["notes"]:
			print("shipcheck: " + Messages.text(note))
		for problem in result["problems"]:
			printerr("shipcheck: " + Messages.text(problem))
		if not result["ok"]:
			code = 1
			continue
		var summary: Dictionary = result["summary"]
		for path in result["paths"]:
			print("shipcheck: %s written to %s" % [id, path])
		print("shipcheck: %s: %d file(s), %d screen(s) or layout(s), %d element(s)" % [id, summary["files"], summary["screens"], summary["elements"]])
	return code


static func _one(tree: SceneTree, config: Dictionary, id: String, folder: String) -> Dictionary:
	yield(tree, "idle_frame")
	var bad := Export.check(config, id)
	if bad == "":
		for screen in config["screens"]:
			if not screen.has("scene"):
				bad = "screens"
	if bad != "":
		return {"ok": false, "paths": [], "problems": [{"code": "exporter.config_invalid", "key": bad}], "notes": [], "summary": {}}
	var frames: int = config.get("frames", DEFAULT_FRAMES)
	var shots := []
	if id == Export.CONTRAST:
		var reference := Settings.reference_size(config)
		for theme in config.get("themes", [{"id": "default"}]):
			for screen in config["screens"]:
				var shot: Dictionary = yield(_shoot(tree, screen["scene"], theme.get("theme", ""), reference, frames, false), "completed")
				if shot.has("problem"):
					return {"ok": false, "paths": [], "problems": [shot["problem"]], "notes": [], "summary": {}}
				shots.append({"theme": theme["id"], "screen": screen["id"], "nodes": shot["nodes"]})
		return Export.write(Export.contrast(config, shots), folder)
	for screen in config["screens"]:
		for size in config["resolutions"]:
			var shot: Dictionary = yield(_shoot(tree, screen["scene"], "", Vector2(size["width"], size["height"]), frames, true), "completed")
			if shot.has("problem"):
				return {"ok": false, "paths": [], "problems": [shot["problem"]], "notes": [], "summary": {}}
			shots.append({"screen": screen["id"], "width": size["width"], "height": size["height"], "nodes": shot["nodes"], "next": shot["next"]})
	return Export.write(Export.layout(config, shots), folder)


## The node records of a scene laid out at `size`: after `frames` frames, and (to see whether the layout was
## still moving) once more one frame later. {"nodes", "next"} or {"problem"}.
static func _shoot(tree: SceneTree, scene: String, theme: String, size: Vector2, frames: int, again: bool) -> Dictionary:
	yield(tree, "idle_frame")
	var packed = load(scene)
	if not packed is PackedScene:
		return {"problem": {"code": "exporter.resource_unreadable", "path": scene}}
	var skin = null
	if theme != "":
		skin = load(theme)
		if not skin is Theme:
			return {"problem": {"code": "exporter.resource_unreadable", "path": theme}}
	var viewport := Viewport.new()
	viewport.size = size
	viewport.render_target_update_mode = Viewport.UPDATE_DISABLED
	viewport.gui_disable_input = true
	tree.root.add_child(viewport)
	var found: Dictionary = yield(_lay_out(tree, viewport, packed, skin, frames, again), "completed")
	tree.root.remove_child(viewport)
	viewport.queue_free()
	return found


## The part between the add and the removal of the viewport: every path returns to `_shoot`, which removes
## and frees the viewport at its one cleanup point.
static func _lay_out(tree: SceneTree, viewport: Viewport, packed: PackedScene, skin, frames: int, again: bool) -> Dictionary:
	var instance: Node = packed.instance()
	if skin != null and instance is Control:
		instance.theme = skin
	viewport.add_child(instance)
	for i in frames:
		yield(tree, "idle_frame")
	var found := {"nodes": Snapshot.take(instance), "next": []}
	if again:
		yield(tree, "idle_frame")
		found["next"] = Snapshot.take(instance)
	return found
