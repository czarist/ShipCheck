tool
extends EditorPlugin
## The editor plugin of the ShipCheck exporters (docs/exporters.md 4.2): registers the export hook of the
## build manifest and the tool menu entry of the UI exports. Glue over the engine-free core: no format rule
## lives here.

const Hook = preload("res://addons/shipcheck/editor/manifest_hook.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Run = preload("res://addons/shipcheck/editor/ui_run.gd")
const Settings = preload("res://addons/shipcheck/editor/ui_settings.gd")

const MENU = "ShipCheck: export UI contrast and layout stress"

var _hook = null
var _running := false


func _enter_tree() -> void:
	_hook = Hook.new()
	add_export_plugin(_hook)
	add_tool_menu_item(MENU, self, "_export_ui")


func _exit_tree() -> void:
	remove_tool_menu_item(MENU)
	remove_export_plugin(_hook)
	_hook = null


## The tool menu action: the same run as the command, on the settings of the project. In the editor the
## scripts of the scenes that are not `tool` do not run, so a text a script sets is not in the export: use the
## command (it runs the scenes as the game does) for a game that fills its UI from scripts.
func _export_ui(_data = null) -> void:
	if _running:
		return
	_running = true
	var config := Settings.read()
	var folder := Settings.folder("")
	if folder == "":
		var setting := ""
		if ProjectSettings.has_setting("shipcheck/ui/output_folder"):
			setting = str(ProjectSettings.get_setting("shipcheck/ui/output_folder"))
		push_error("shipcheck: " + Messages.text({"code": "exporter.destination_missing", "folder": setting}))
	else:
		yield(Run.run(get_tree(), config, Settings.formats(config), folder), "completed")
	_running = false
