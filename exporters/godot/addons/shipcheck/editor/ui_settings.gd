extends RefCounted
## The settings of the UI exports, read from the project settings into the plain config of core/ui/export.gd.
## Engine-native configuration, not a ShipCheck format (docs/exporters.md 4.2). All optional but the two
## lists that say what to export:
##   shipcheck/ui/screens             Array of {id, scene, backdrop?}: the screen states (a res:// scene each)
##   shipcheck/ui/themes              Array of {id, name?, theme?}: UI contrast, one file per theme (default: one, the project's)
##   shipcheck/ui/reference_resolution  Vector2i or [w, h]: UI contrast, where the scene is laid out (default 1920 x 1080)
##   shipcheck/ui/resolutions         Array of Vector2i, [w, h] or {width, height, safe_area?}: the layout stress matrix
##   shipcheck/ui/safe_area           {left, top, right, bottom} in pixels: the promised safe area of every entry without its own
##   shipcheck/ui/frames              int, 2: the frames to wait for the layout to settle
##   shipcheck/ui/backdrop            "#rrggbb": the colour behind a screen's root, when the game does not paint one
##   shipcheck/ui/strict              bool, false: any omission refuses the whole export
##   shipcheck/ui/stem, name, build   file name stem (ui), and the labels of the export
##   shipcheck/ui/output_folder       a folder below the project, default "shipcheck-out"

const Model = preload("res://addons/shipcheck/core/model.gd")
const Sink = preload("res://addons/shipcheck/core/sink.gd")

const SETTINGS := "shipcheck/ui/"
const FOLDER := "shipcheck-out"
const DEFAULT_REFERENCE := [1920, 1080]


static func read() -> Dictionary:
	var config := {}
	for key in ["screens", "themes", "safe_area"]:
		if ProjectSettings.has_setting(SETTINGS + key):
			config[key] = Model.integers(ProjectSettings.get_setting(SETTINGS + key))
	for key in ["frames", "backdrop", "strict", "stem", "name", "build"]:
		if ProjectSettings.has_setting(SETTINGS + key):
			config[key] = ProjectSettings.get_setting(SETTINGS + key)
	if ProjectSettings.has_setting(SETTINGS + "resolutions"):
		config["resolutions"] = _list(ProjectSettings.get_setting(SETTINGS + "resolutions"))
	if ProjectSettings.has_setting(SETTINGS + "reference_resolution"):
		config["reference"] = _pair(ProjectSettings.get_setting(SETTINGS + "reference_resolution"))
	var info := Engine.get_version_info()
	config["engine"] = "godot %d.%d %s" % [info["major"], info["minor"], info["status"]]
	return config


## What the project lists to export: the ids of the formats that have what they need (screens, and for the
## layout stress also a resolution matrix).
static func formats(config: Dictionary) -> Array:
	var found := []
	if config.has("screens"):
		found.append("ui_contrast")
		if config.has("resolutions"):
			found.append("layout_stress")
	return found


## The folder the files go to: `override` (an absolute folder, from the command) or the folder below the
## project that the setting names; created when it is missing. "" when the setting escapes the project.
static func folder(override: String) -> String:
	var path := override
	if path == "":
		var chosen := Sink.inside(ProjectSettings.globalize_path("res://"), str(ProjectSettings.get_setting(SETTINGS + "output_folder", FOLDER)))
		if not chosen["ok"]:
			return ""
		path = chosen["path"]
	if not DirAccess.dir_exists_absolute(path):
		DirAccess.make_dir_recursive_absolute(path)
	return path


## Where the scene is laid out for the UI contrast export.
static func reference_size(config: Dictionary) -> Vector2i:
	var size: Array = config.get("reference", DEFAULT_REFERENCE)
	return Vector2i(size[0], size[1])


static func _list(value) -> Array:
	var items := []
	if typeof(value) != TYPE_ARRAY and typeof(value) != TYPE_PACKED_VECTOR2_ARRAY:
		return [value]
	for entry in value:
		if typeof(entry) == TYPE_VECTOR2I or typeof(entry) == TYPE_VECTOR2:
			items.append({"width": int(entry.x), "height": int(entry.y)})
		elif typeof(entry) == TYPE_ARRAY and entry.size() == 2:
			items.append({"width": Model.integers(entry[0]), "height": Model.integers(entry[1])})
		else:
			items.append(Model.integers(entry))
	return items


static func _pair(value) -> Array:
	if typeof(value) == TYPE_VECTOR2I or typeof(value) == TYPE_VECTOR2:
		return [int(value.x), int(value.y)]
	return Model.integers(value) if typeof(value) == TYPE_ARRAY else [0, 0]
