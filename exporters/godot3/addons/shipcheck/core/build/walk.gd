extends Reference
## The walk of an exported build folder (docs/exporters.md 3.1). It lists the files below `root` as
## normalised relative paths, in a fixed order (names sorted in each folder, depth first), and keeps only
## what the manifest will list: never the manifest itself at the root, never a file that `ignore` covers,
## and, when `list` names a subset, only the files it matches. Memory is bounded: at most `limit` + 1 paths
## are held, and a file that is only counted (ignored, outside the subset) is never kept. Reference targets
## are looked up as the walk goes (`targets`), so the check of a reference needs no list of every file.
##
## Godot 3.6.3 cannot tell a link from a file or a folder (`Directory` has no `is_link`, 12.3), but it can tell where a
## folder really is: the operating system resolves `..` physically when a path is opened, so the entries and the
## modification time of `<folder>/..` are those of the folder's real parent. A folder is walked only when that real
## parent is the folder the walk came from (a plain subfolder) or, climbing `..` from it, reaches the build root (a link
## to a folder inside the build, still followed). Any other folder, a link that leaves the build or loops back over
## the root, is refused and counted as `exporter.link_skipped`: the build's own files are listed, never a foreign one.
## A link to a **file** cannot be told in Godot 3.6.3 (nothing resolves a file), so it is read as the file it names
## (docs/exporters.md 12.3, the README "What is not proved"). The identity of a folder is its sorted entry names and
## its modification time, not an inode, which the engine does not give. What still stops a loop that stays inside the
## build is the walk's own bounds: a path past 1024 characters is `exporter.path_invalid`, more than `limit` files is
## `exporter.limit_files`, and a folder that cannot be opened is `exporter.file_unreadable`. An entry that is no folder and no
## regular file (a FIFO, a socket, a device; `File.file_exists` is false for it, and a link to one is read as what it names) is
## never opened: the walk stops with `exporter.file_unreadable` and its path.
##
## Result: {"ok", "paths", "walked", "ignored", "unlisted", "found", "hits", "problems"}.

const Manifest = preload("res://addons/shipcheck/core/formats/manifest.gd")
const Pattern = preload("res://addons/shipcheck/core/build/pattern.gd")


static func run(root: String, ignore: Array, list: Array, targets: Dictionary, limit: int, notes) -> Dictionary:
	var found := {}
	var hits := []
	hits.resize(list.size())
	hits.fill(false)
	var result := {"ok": false, "paths": [], "walked": 0, "ignored": 0, "unlisted": 0, "found": found, "hits": hits, "problems": []}
	var root_sig := _sig(root)
	var stack := [["", root_sig]]
	while not stack.empty():
		var top: Array = stack.pop_back()
		var folder: String = top[0]
		var entries := _entries(root, folder)
		if not entries["ok"] or entries["special"] != "":
			result["problems"] = [{"code": "exporter.file_unreadable", "path": entries["special"] if entries["ok"] else (folder if folder != "" else ".")}]
			return result
		for name in entries["files"]:
			var path: String = name if folder == "" else folder + "/" + name
			var problem := _file(path, ignore, list, targets, limit, result)
			if not problem.empty():
				result["problems"] = [problem]
				return result
		var kept := []
		for name in entries["folders"]:
			var child: String = name if folder == "" else folder + "/" + name
			# A folder that cannot be opened is not a link question: the walk reaches it and says it is unreadable.
			var unreadable := Directory.new().open(root.plus_file(child)) != OK
			if not unreadable and not _contained(root_sig, top[1], root.plus_file(child)):
				notes.note("exporter.link_skipped", "path", child)
				continue
			kept.append(child)
		kept.invert()
		for child in kept:
			stack.append([child, _sig(root.plus_file(child))])
	result["paths"].sort()
	result["ok"] = true
	return result


## One file: counted, looked up as a reference target, then ignored, left out of the subset, or kept.
## Returns the problem that stops the walk, none otherwise.
static func _file(path: String, ignore: Array, list: Array, targets: Dictionary, limit: int, result: Dictionary) -> Dictionary:
	if path == Manifest.NAME:
		result["found"][path] = true
		return {}
	result["walked"] += 1
	if targets.has(path):
		result["found"][path] = true
	for base in ignore:
		if Pattern.covers(base, path):
			result["ignored"] += 1
			return {}
	if not list.empty():
		var chosen := false
		for i in list.size():
			if Pattern.matches(list[i], path):
				result["hits"][i] = true
				chosen = true
		if not chosen:
			result["unlisted"] += 1
			return {}
	if not Manifest.normalized(path) or path.length() > Manifest.MAX_PATH:
		return {"code": "exporter.path_invalid", "path": path.left(200)}
	result["paths"].append(path)
	if result["paths"].size() > limit:
		return {"code": "exporter.limit_files", "limit": limit}
	return {}


## The sorted file names and folder names of one folder of the build. Hidden files are listed.
static func _entries(root: String, folder: String) -> Dictionary:
	var base := root if folder == "" else root.plus_file(folder)
	var dir := Directory.new()
	if dir.open(base) != OK:
		return {"ok": false, "files": [], "folders": [], "special": ""}
	var probe := File.new()
	var files := []
	var folders := []
	var special := []
	dir.list_dir_begin(true, false)
	var name := dir.get_next()
	while name != "":
		if dir.current_is_dir():
			folders.append(name)
		elif probe.file_exists(base.plus_file(name)):
			files.append(name)
		else:
			# Neither a folder nor a regular file (a FIFO, a socket, a device): `File.file_exists` is a stat that never opens
			# the entry, which could block forever when hashed. It is only named, never read.
			special.append(name if folder == "" else folder + "/" + name)
		name = dir.get_next()
	dir.list_dir_end()
	files.sort()
	folders.sort()
	special.sort()
	return {"ok": true, "files": files, "folders": folders, "special": special[0] if not special.empty() else ""}


## What identifies a folder: its modification time and its sorted entry names (hidden ones too); "" when it cannot be read.
static func _sig(path: String) -> String:
	var dir := Directory.new()
	if dir.open(path) != OK:
		return ""
	var names := []
	dir.list_dir_begin(true, false)
	var name := dir.get_next()
	while name != "":
		names.append(name)
		name = dir.get_next()
	dir.list_dir_end()
	names.sort()
	return str(File.new().get_modified_time(path)) + "|" + PoolStringArray(names).join("\n")


## True when the folder at `path` really lies inside the build: its real parent is the folder the walk came from
## (`parent_sig`), or climbing from that parent reaches the root (`root_sig`) before the top of the file system.
static func _contained(root_sig: String, parent_sig: String, path: String) -> bool:
	var up := path + "/.."
	var here := _sig(up)
	for _step in 64:
		if here == "":
			return false
		if here == parent_sig or here == root_sig:
			return true
		up += "/.."
		var next := _sig(up)
		if next == here:
			return false
		here = next
	return false
