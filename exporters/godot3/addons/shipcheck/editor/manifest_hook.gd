tool
extends EditorExportPlugin
## The export hook of the build manifest (docs/exporters.md 3.1). Off unless the setting
## `shipcheck/manifest/write_on_export` is true. After an export of a PACK (`.pck` or `.zip`, for example
## `godot --export-pack`) it hashes the folder the pack was written to and writes the manifest there: checked
## headless on Godot 3.6.3, `_export_begin` gives the path of the pack and the pack is final when `_export_end`
## runs. A platform export (an executable) is NOT supported by the hook: it was not checked (it needs export
## templates) and the platform may change the executable after this call. Use the command
## `editor/write_manifest.gd` after such an export.

const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Platform = preload("res://addons/shipcheck/core/build/platform.gd")
const Run = preload("res://addons/shipcheck/editor/manifest_run.gd")

var _path := ""
var _features := PoolStringArray()


func _export_begin(features, _is_debug, path, _flags) -> void:
	_path = path
	_features = features


func _export_end() -> void:
	var enabled = false
	if ProjectSettings.has_setting("shipcheck/manifest/write_on_export"):
		enabled = bool(ProjectSettings.get_setting("shipcheck/manifest/write_on_export"))
	if not enabled:
		return
	if not (_path.ends_with(".pck") or _path.ends_with(".zip")):
		print("shipcheck: " + Messages.text({"code": "exporter.hook_output_unsupported", "path": _path.get_file()}))
		return
	var folder := _path.get_base_dir()
	if not folder.is_abs_path():
		folder = ProjectSettings.globalize_path("res://").plus_file(folder).simplify_path()
	Run.run(folder, Platform.from_features(_features))
