extends Reference
## What goes into `shipcheck-godot3-<version>.zip` (E17, docs/exporters.md 8, 12): the folder `addons/shipcheck/` of
## the plugin, and in it the licence, the notice and the developer README. Nothing else: no tests, no fixture, no
## tools, no conformance vectors. A file that is not of a kind the plugin ships is refused, never skipped, so a
## stray file (a backup, a binary) can never ride along unnoticed. Tooling of the lane, never shipped.

const Zipper = preload("res://tools/zipper.gd")

const ROOT = "addons/shipcheck"
## The kinds of file the plugin has: scripts, the plugin descriptor, a Theme or Resource, text.
const KINDS = ["gd", "cfg", "tres", "md", "txt"]
const VERSION_FORMAT = "^[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+\\z"


static func _bytes(path: String) -> PoolByteArray:
	var file := File.new()
	if file.open(path, File.READ) != OK:
		return PoolByteArray()
	var data := file.get_buffer(file.get_len())
	file.close()
	return data


static func _text(path: String) -> String:
	var file := File.new()
	if file.open(path, File.READ) != OK:
		return ""
	var text := file.get_as_text()
	file.close()
	return text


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
		if not File.new().file_exists(path):
			return _failed("missing file: " + str(name))
		var full: String = ROOT + "/" + str(name)
		if names.has(full):
			return _failed("%s is already in the plugin folder" % str(name))
		names[full] = true
		entries.append({"name": full, "bytes": _bytes(path)})
	if entries.empty():
		return _failed("nothing to package")
	return {"ok": true, "entries": entries, "error": ""}


static func _walk(root: String, relative: String, entries: Array) -> String:
	var folder: String = root.plus_file(relative) if relative != "" else root
	var dir := Directory.new()
	if dir.open(folder) != OK:
		return "not a folder: " + folder.get_file()
	var files := []
	var folders := []
	dir.list_dir_begin(true, false)
	var found := dir.get_next()
	while found != "":
		if dir.current_is_dir():
			folders.append(found)
		else:
			files.append(found)
		found = dir.get_next()
	dir.list_dir_end()
	files.sort()
	folders.sort()
	for name in files:
		var shown: String = relative.plus_file(name) if relative != "" else name
		if name.begins_with(".") or not KINDS.has(name.get_extension()):
			return "a file that is not shipped: " + shown
		entries.append({"name": ROOT + "/" + shown, "bytes": _bytes(folder.plus_file(name))})
	for name in folders:
		var shown: String = relative.plus_file(name) if relative != "" else name
		if name.begins_with("."):
			return "a folder that is not shipped: " + shown
		if _sig(folder.plus_file(name) + "/..") != _sig(folder):
			return "a link is not shipped: " + shown  # its real parent is not the folder it was found in
		var problem := _walk(root, shown, entries)
		if problem != "":
			return problem
	return ""


## What identifies a folder: its modification time and its sorted entry names; "" when it cannot be read. The operating
## system resolves `..` physically, so `<folder>/..` of a link to a folder is the real parent of its target (Godot 3.6.3
## has no `is_link`). A link to a file cannot be told and is shipped as the file it names.
static func _sig(path: String) -> String:
	var dir := Directory.new()
	if dir.open(path) != OK:
		return ""
	var names := []
	dir.list_dir_begin(true, false)
	var found := dir.get_next()
	while found != "":
		names.append(found)
		found = dir.get_next()
	dir.list_dir_end()
	names.sort()
	return str(File.new().get_modified_time(path)) + "|" + PoolStringArray(names).join("\n")


## "" when `version` is MAJOR.MINOR.PATCH.BUILD and the plugin carries it in `core/version.gd` and `plugin.cfg`
## (`make -C exporters version` writes both); else the reason.
static func check_version(addon: String, version: String) -> String:
	var shape := RegEx.new()
	shape.compile(VERSION_FORMAT)
	if shape.search(version) == null:
		return "the version is not MAJOR.MINOR.PATCH.BUILD: " + version.left(40)
	var script := _text(addon.plus_file("core/version.gd"))
	if script.find("const VERSION = \"%s\"\n" % version) == -1:
		return "core/version.gd does not say %s; run make version at the repository root" % version
	var descriptor := _text(addon.plus_file("plugin.cfg"))
	if descriptor.find("\nversion=\"%s\"\n" % version) == -1:
		return "plugin.cfg does not say %s; run make version at the repository root" % version
	return ""


static func file_name(version: String) -> String:
	return "shipcheck-godot3-%s.zip" % version


## The archive of the package: {"ok", "bytes", "error"}.
static func archive(addon: String, extras: Dictionary) -> Dictionary:
	var found := collect(addon, extras)
	if not found["ok"]:
		return {"ok": false, "bytes": PoolByteArray(), "error": found["error"]}
	return Zipper.build(found["entries"])


static func _failed(message: String) -> Dictionary:
	return {"ok": false, "entries": [], "error": message}
