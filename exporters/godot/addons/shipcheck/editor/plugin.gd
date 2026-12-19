@tool
extends EditorPlugin
## The editor plugin of the ShipCheck exporters (docs/exporters.md 4.2): registers the export hook of the
## build manifest. Glue over the engine-free core: no format rule lives here.

const Hook = preload("res://addons/shipcheck/editor/manifest_hook.gd")

var _hook = null


func _enter_tree() -> void:
	_hook = Hook.new()
	add_export_plugin(_hook)


func _exit_tree() -> void:
	remove_export_plugin(_hook)
	_hook = null
