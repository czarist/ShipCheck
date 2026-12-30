extends Reference
## The file sink (docs/exporters.md 4.1, 4.3): writes the bytes of one document into a temporary file in
## the destination folder, checks its size, then renames it. A name that exists is never overwritten: a
## series gets the next free counter, the manifest's fixed name is refused. A failed write removes its
## temporary file. Results are {"ok", "path", "problems"}; a problem is {"code", ...its parameters}.
##
## Known limit: Godot's `Directory.rename` replaces an existing file (as `DirAccess.rename_absolute` does on
## 4.8), so the "never overwrite" rule is a check made just before the rename; a second writer that creates the
## same name in between would be replaced. The exporters are the only writers of their own folder.
## A stale `<name>.partial` left by a crash blocks that final name (`_taken`): a series takes the next
## counter, the manifest is refused with `exporter.file_exists`; the developer deletes the `.partial` file.

const MAX_BYTES = 8388608  # 8 MiB, the file limit of every format
const MAX_SERIAL = 999
const STEM = "^[A-Za-z0-9_-]{1,64}\\z"
const SUFFIX = "^(\\.[a-z0-9-]+)+\\.json\\z"
const PARTIAL = ".partial"


static func _result(path: String, problems: Array) -> Dictionary:
	return {"ok": problems.empty(), "path": path, "problems": problems}


static func _problem(code: String, params: Dictionary) -> Array:
	var problem := {"code": code}
	problem.merge(params)
	return [problem]


static func _matches(pattern: String, text: String) -> bool:
	var regex := RegEx.new()
	regex.compile(pattern)
	return regex.search(text) != null


## A null character, which a String read from JSON can hold: the file system stops there and would use the
## part before it. `char(0)` is an empty String in this engine, so `find` cannot look for it.
static func _has_null(path: String) -> bool:
	for i in path.length():
		if path.ord_at(i) == 0:
			return true
	return false


## The folder `relative` below `root` (an absolute folder the developer chose). Refused, never followed:
## an absolute `relative`, a drive letter, a backslash, an empty, `.` or `..` segment.
static func inside(root: String, relative: String) -> Dictionary:
	var refused := _problem("exporter.destination_refused", {"destination": relative})
	if not root.is_abs_path() or _has_null(root) or _has_null(relative):
		return _result("", refused)
	if relative == "":
		return _result(root, [])
	if relative.is_abs_path() or relative.find("\\") != -1 or relative.find(":") != -1:
		return _result("", refused)
	for segment in relative.trim_suffix("/").split("/"):
		if segment == "" or segment == "." or segment == "..":
			return _result("", refused)
	return _result(root.plus_file(relative.trim_suffix("/")), [])


## A file of a series: `<stem>-<nnn><suffix>`, the first counter from 001 whose name is free.
static func write_series(folder: String, stem: String, suffix: String, data: PoolByteArray) -> Dictionary:
	if not _matches(STEM, stem) or not _matches(SUFFIX, suffix):
		return _result("", _problem("exporter.name_invalid", {"stem": stem, "suffix": suffix}))
	var refused := _refuse(folder, data)
	if not refused.empty():
		return _result("", refused)
	for serial in range(1, MAX_SERIAL + 1):
		var name := "%s-%03d%s" % [stem, serial, suffix]
		if not _taken(folder.plus_file(name)):
			return commit(folder, name, data)
	return _result("", _problem("exporter.names_exhausted", {"first": "%s-001%s" % [stem, suffix], "last": "%s-%03d%s" % [stem, MAX_SERIAL, suffix]}))


## A file with one fixed name (the manifest): refused when the name is taken.
static func write_fixed(folder: String, name: String, data: PoolByteArray) -> Dictionary:
	var refused := _refuse(folder, data)
	if not refused.empty():
		return _result("", refused)
	if _taken(folder.plus_file(name)):
		return _result("", _problem("exporter.file_exists", {"name": name}))
	return commit(folder, name, data)


## The checks made before anything is written: the size and the folder.
static func _refuse(folder: String, data: PoolByteArray) -> Array:
	if data.size() > MAX_BYTES:
		return _problem("exporter.file_too_large", {"size": data.size(), "limit": MAX_BYTES})
	if not folder.is_abs_path() or not Directory.new().dir_exists(folder):
		return _problem("exporter.destination_missing", {"folder": folder})
	return []


## The name, or its temporary file, exists as a file or a folder.
static func _taken(path: String) -> bool:
	for candidate in [path, path + PARTIAL]:
		if File.new().file_exists(candidate) or Directory.new().dir_exists(candidate):
			return true
	return false


## Writes `<name>.partial`, checks its size, renames it to `name`; on any failure the temporary file is
## removed. The low-level step of `write_series` and `write_fixed`, which choose a free name first.
static func commit(folder: String, name: String, data: PoolByteArray) -> Dictionary:
	var final := folder.plus_file(name)
	var temp := final + PARTIAL
	var file := File.new()
	var opened := file.open(temp, File.WRITE)
	if opened != OK:
		return _result("", _problem("exporter.write_failed", {"name": name, "step": "open", "error": opened}))
	file.store_buffer(data)
	var error := file.get_error()
	file.close()
	var step := "write" if error != OK else ""
	if step == "" and _length(temp) != data.size():
		step = "size"
	if step == "" and File.new().file_exists(final):
		step = "exists"
	if step == "":
		error = Directory.new().rename(temp, final)
		step = "rename" if error != OK else ""
	if step != "":
		return _result("", _failure(name, step, error, temp))
	return _result(final, [])


## The failure of a commit: `exporter.write_failed`, then the temporary file is removed; a removal that fails is said
## as `exporter.cleanup_failed` after it, naming the file, never hidden (E31).
static func _failure(name: String, step: String, error: int, temp: String) -> Array:
	var problems := _problem("exporter.write_failed", {"name": name, "step": step, "error": error})
	var removed: int = Directory.new().remove(temp)
	if removed != OK:
		problems.append({"code": "exporter.cleanup_failed", "name": name + PARTIAL, "error": removed})
	return problems


static func _length(path: String) -> int:
	var file := File.new()
	if file.open(path, File.READ) != OK:
		return -1
	var length := file.get_len()
	file.close()
	return length
