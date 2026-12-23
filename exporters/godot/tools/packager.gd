extends RefCounted
## What goes into `shipcheck-godot-<version>.zip` (E7, docs/exporters.md 8): the folder `addons/shipcheck/` of the
## plugin, and in it the licence, the notice and the developer README. Nothing else: no tests, no fixture, no
## tools, no conformance vectors. A file that is not of a kind the plugin ships is refused, never skipped, so a
## stray file (a backup, a binary) can never ride along unnoticed. Tooling of the lane, never shipped.

const Zipper = preload("res://tools/zipper.gd")

const ROOT := "addons/shipcheck"
## The kinds of file the plugin has: scripts, the plugin descriptor, a Theme or Resource, text, the id files
## that Godot 4.4+ writes beside a script.
const KINDS := ["gd", "cfg", "tres", "md", "txt", "uid"]
const VERSION_FORMAT := "^[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+\\z"


## {"ok", "entries", "error"}: every file below `addon` as `addons/shipcheck/<path>`, plus the `extras` (a
## dictionary of name inside `addons/shipcheck` to a file on disk).
static func collect(addon: String, extras: Dictionary) -> Dictionary:
	var entries := []
	var problem := _walk(addon, "", entries)
	if problem != "":
		return _failed(problem)
	var names := {}
	for entry in entries:
		names[entry["name"]] = true
	for name in extras:
		var path: String = extras[name]
		if not FileAccess.file_exists(path):
			return _failed("missing file: " + str(name))
		var full: String = ROOT + "/" + str(name)
		if names.has(full):
			return _failed("%s is already in the plugin folder" % str(name))
		names[full] = true
		entries.append({"name": full, "bytes": FileAccess.get_file_as_bytes(path)})
	if entries.is_empty():
		return _failed("nothing to package")
	return {"ok": true, "entries": entries, "error": ""}


static func _walk(root: String, relative: String, entries: Array) -> String:
	var folder: String = root.path_join(relative) if relative != "" else root
	if not DirAccess.dir_exists_absolute(folder):
		return "not a folder: " + folder.get_file()
	var dir := DirAccess.open(folder)
	dir.include_hidden = true
	for name in dir.get_files():
		var shown: String = relative.path_join(name) if relative != "" else name
		if name.begins_with(".") or not KINDS.has(name.get_extension()):
			return "a file that is not shipped: " + shown
		entries.append({"name": ROOT + "/" + shown, "bytes": FileAccess.get_file_as_bytes(folder.path_join(name))})
	for name in dir.get_directories():
		var shown: String = relative.path_join(name) if relative != "" else name
		if name.begins_with("."):
			return "a folder that is not shipped: " + shown
		var problem := _walk(root, shown, entries)
		if problem != "":
			return problem
	return ""


## "" when `version` is MAJOR.MINOR.PATCH.BUILD and the plugin carries it in `core/version.gd` and `plugin.cfg`
## (`make -C exporters version` writes both); else the reason.
static func check_version(addon: String, version: String) -> String:
	var shape := RegEx.new()
	shape.compile(VERSION_FORMAT)
	if shape.search(version) == null:
		return "the version is not MAJOR.MINOR.PATCH.BUILD: " + version.left(40)
	var script := FileAccess.get_file_as_string(addon.path_join("core/version.gd"))
	if not script.contains("const VERSION := \"%s\"\n" % version):
		return "core/version.gd does not say %s; run make version at the repository root" % version
	var descriptor := FileAccess.get_file_as_string(addon.path_join("plugin.cfg"))
	if not ("\nversion=\"%s\"\n" % version) in descriptor:
		return "plugin.cfg does not say %s; run make version at the repository root" % version
	return ""


static func file_name(version: String) -> String:
	return "shipcheck-godot-%s.zip" % version


## The archive of the package: {"ok", "bytes", "error"}.
static func archive(addon: String, extras: Dictionary) -> Dictionary:
	var found := collect(addon, extras)
	if not found["ok"]:
		return {"ok": false, "bytes": PackedByteArray(), "error": found["error"]}
	return Zipper.build(found["entries"])


static func _failed(message: String) -> Dictionary:
	return {"ok": false, "entries": [], "error": message}
