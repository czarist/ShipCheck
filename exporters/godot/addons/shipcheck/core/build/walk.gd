extends RefCounted
## The walk of an exported build folder (docs/exporters.md 3.1). It lists the files below `root` as
## normalised relative paths, in a fixed order (names sorted in each folder, depth first), and keeps only
## what the manifest will list: never the manifest itself at the root, never a file that `ignore` covers,
## and, when `list` names a subset, only the files it matches. A link is not followed and not listed (it is
## counted in a note). An entry that is no link, folder or regular file (a FIFO, a socket, a device) is never opened:
## the walk stops with `exporter.file_unreadable` and its path. Memory is bounded: at most `limit` + 1 paths are held, and a file that is only
## counted (ignored, outside the subset) is never kept. Reference targets are looked up as the walk goes
## (`targets`), so the check of a reference needs no list of every file.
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
	var stack := [""]
	while not stack.is_empty():
		var folder: String = stack.pop_back()
		var entries := _entries(root, folder, notes)
		if not entries["ok"] or entries["special"] != "":
			result["problems"] = [{"code": "exporter.file_unreadable", "path": entries["special"] if entries["ok"] else (folder if folder != "" else ".")}]
			return result
		for name in entries["files"]:
			var path: String = name if folder == "" else folder + "/" + name
			var problem := _file(path, ignore, list, targets, limit, result)
			if not problem.is_empty():
				result["problems"] = [problem]
				return result
		var folders: Array = entries["folders"]
		folders.reverse()
		for name in folders:
			stack.append(name if folder == "" else folder + "/" + name)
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
	if not list.is_empty():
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


## The sorted file names and folder names of one folder of the build, links left out and noted.
static func _entries(root: String, folder: String, notes) -> Dictionary:
	var base := root if folder == "" else root.path_join(folder)
	var dir := DirAccess.open(base)
	if dir == null:
		return {"ok": false, "files": [], "folders": [], "special": ""}
	dir.include_hidden = true
	var files := []
	var folders := []
	var special := []
	dir.list_dir_begin()
	var name := dir.get_next()
	while name != "":
		if dir.is_link(name):
			notes.note("exporter.link_skipped", "path", name if folder == "" else folder + "/" + name)
		elif dir.current_is_dir():
			folders.append(name)
		elif FileAccess.file_exists(base.path_join(name)):
			files.append(name)
		else:
			# Neither a link, a folder nor a regular file (a FIFO, a socket, a device): `file_exists` is a stat that
			# never opens the entry. Opening it to hash it could block forever, so it is only named, never read.
			special.append(name if folder == "" else folder + "/" + name)
		name = dir.get_next()
	dir.list_dir_end()
	files.sort()
	folders.sort()
	special.sort()
	return {"ok": true, "files": files, "folders": folders, "special": special[0] if not special.is_empty() else ""}
