@tool
extends EditorExportPlugin
## The export hook of the build manifest (docs/exporters.md 3.1). Off unless the setting
## `shipcheck/manifest/write_on_export` is true. After an export of a PACK (`.pck` or `.zip`, for example
## `godot --headless --export-pack`) it hashes the folder the pack was written to and writes the manifest
## there: checked headless on Godot 4.8, the pack is final when `_export_end` runs and `_export_begin`
## gives its path. A platform export (an executable) is NOT supported by the hook: it was not checked
## (it needs export templates) and the platform may change the executable after this call. Use the command
## `editor/write_manifest.gd` after such an export.

const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Platform = preload("res://addons/shipcheck/core/build/platform.gd")
const Run = preload("res://addons/shipcheck/editor/manifest_run.gd")

var _path := ""
var _features := PackedStringArray()


func _get_name() -> String:
	return "ShipCheckManifest"


func _export_begin(features: PackedStringArray, _is_debug: bool, path: String, _flags: int) -> void:
	_path = path
	_features = features


func _export_end() -> void:
	if not bool(ProjectSettings.get_setting("shipcheck/manifest/write_on_export", false)):
		return
	if not (_path.ends_with(".pck") or _path.ends_with(".zip")):
		print("shipcheck: " + Messages.text({"code": "exporter.hook_output_unsupported", "path": _path.get_file()}))
		return
	var folder := _path.get_base_dir()
	if not folder.is_absolute_path():
		folder = ProjectSettings.globalize_path("res://").path_join(folder).simplify_path()
	Run.run(folder, Platform.from_features(_features))
