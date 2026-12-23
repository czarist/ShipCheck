extends RefCounted
## Build manifest, `docs/manifest.md` section 3: validator and canonical writer. The manifest is the one
## format whose 8.2 sample is compared as parsed content, not as bytes (docs/exporters.md 4.4).
##
## Model: `build` {`name`, `version`, `platform`} (optional), `unexpected` {`report`, `ignore`} (optional),
## `files` [{`path`, `size`, `sha256`, `required`, `critical`, `group`, `references`}].

const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Check = preload("res://addons/shipcheck/core/check.gd")
const Text = preload("res://addons/shipcheck/core/text.gd")

const FORMAT := "shipcheck.manifest"
const NAME := "shipcheck.manifest.json"
const GROUP := "^[a-z][a-z0-9_]{0,39}\\z"
const PLATFORM := "^[a-z0-9][a-z0-9_.-]{0,39}\\z"
const SHA256 := "^[0-9a-f]{64}\\z"
const MAX_FILES := 100000
const MAX_REFERENCES := 1000
const MAX_ALL_REFERENCES := 500000
const MAX_GROUPS := 64
const MAX_IGNORE := 1000
const MAX_PATH := 1024
const VERSION_MAX := 64
const TOP := ["format", "formatVersion", "x-exporter", "build", "unexpected", "files"]
const FILE := ["path", "size", "sha256", "group", "critical", "required", "references"]


## `prefix` is the length, in code points, of the folders above the build root in the input that ShipCheck
## will read (docs/manifest.md 3.6: `prefix + path` is at most 1024); 0 when the manifest is at the top.
static func validate(model, prefix: int = 0) -> Array[Dictionary]:
	var report := Problems.new()
	if typeof(model) != TYPE_DICTIONARY:
		report.add("wrong_type", "")
		return report.items
	Check.header(report, model, FORMAT)
	Check.object(report, model, "", TOP, ["files"])
	if not Check.present(model, ["files"]):
		return report.items
	if model.has("build"):
		_build(report, model["build"])
	if model.has("unexpected"):
		_unexpected(report, model["unexpected"], prefix)
	var files = model.get("files")
	if not Check.array(report, files, "/files", 0, MAX_FILES):
		return report.items
	var paths := {}
	var groups := {}
	var references := 0
	for f in files.size():
		if report.full:
			break
		var at := "/files/" + str(f)
		var file = files[f]
		if not Check.object(report, file, at, FILE, ["path"]):
			continue
		if path(report, file["path"], at + "/path", prefix):
			if file["path"] == NAME:
				report.add("invalid_value", at + "/path")
			Check.unique(report, paths, file["path"], at + "/path", "duplicate_path")
		_members(report, file, at, groups)
		if file.has("references"):
			references = _references(report, file["references"], at + "/references", prefix, references)
	return report.items


static func _build(report: Problems, build) -> void:
	if not Check.object(report, build, "/build", ["name", "version", "platform"], []):
		return
	if build.has("name"):
		Check.label(report, build["name"], "/build/name", Check.LABEL_MAX)
	if build.has("version"):
		Check.label(report, build["version"], "/build/version", VERSION_MAX)
	if build.has("platform"):
		Check.token(report, build["platform"], "/build/platform", PLATFORM)


static func _unexpected(report: Problems, unexpected, prefix: int) -> void:
	if not Check.object(report, unexpected, "/unexpected", ["report", "ignore"], []):
		return
	if unexpected.has("report"):
		Check.boolean(report, unexpected["report"], "/unexpected/report")
	if unexpected.has("ignore") and Check.array(report, unexpected["ignore"], "/unexpected/ignore", 0, MAX_IGNORE):
		for i in unexpected["ignore"].size():
			path(report, unexpected["ignore"][i], "/unexpected/ignore/" + str(i), prefix)


static func _members(report: Problems, file: Dictionary, at: String, groups: Dictionary) -> void:
	if file.has("size"):
		Check.integer(report, file["size"], at + "/size", 0, Check.MAX_SAFE)
	if file.has("sha256"):
		Check.token(report, file["sha256"], at + "/sha256", SHA256)
	for key in ["required", "critical"]:
		if file.has(key):
			Check.boolean(report, file[key], at + "/" + key)
	if file.has("group") and Check.token(report, file["group"], at + "/group", GROUP):
		groups[file["group"]] = true
		if groups.size() == MAX_GROUPS + 1:
			report.add("too_many_items", at + "/group")


## One `references` list: at most 1000, at most 500000 in the manifest, no path twice. Returns the total.
static func _references(report: Problems, references, pointer: String, prefix: int, total: int) -> int:
	if not Check.array(report, references, pointer, 0, MAX_REFERENCES):
		return total
	if total + references.size() > MAX_ALL_REFERENCES:
		report.add("too_many_items", pointer)
		return total + references.size()
	var seen := {}
	for r in references.size():
		var at := pointer + "/" + str(r)
		if path(report, references[r], at, prefix):
			Check.unique(report, seen, references[r], at, "duplicate_path")
	return total + references.size()


## A normalized relative path (docs/manifest.md 3.6): `/` separators, no leading or trailing `/`, no empty,
## `.` or `..` segment, no backslash, no control character, `prefix + path` at most 1024 code points.
static func path(report: Problems, value, pointer: String, prefix: int = 0) -> bool:
	if typeof(value) != TYPE_STRING:
		report.add("wrong_type", pointer)
		return false
	if not normalized(value) or prefix + value.length() > MAX_PATH:
		report.add("invalid_path", pointer)
		return false
	return true


static func normalized(text: String) -> bool:
	if text.is_empty() or text.contains("\\") or not Check.printable(text):
		return false
	for segment in text.split("/"):
		if segment == "" or segment == "." or segment == "..":
			return false
	return true


## The canonical text of a valid model: the layout of docs/manifest.md 8.2 (two-space indent, one file
## per line).
static func write(model: Dictionary) -> PackedByteArray:
	var out := PackedStringArray(["{\n  \"format\": \"" + FORMAT + "\",\n  \"formatVersion\": 1,\n"])
	if model.has(Check.EXPORTER_MEMBER):
		out.append("  \"x-exporter\": " + Text.quote(model[Check.EXPORTER_MEMBER]) + ",\n")
	if model.has("build") and not model["build"].is_empty():
		out.append("  \"build\": " + Text.spaced(model["build"], ["name", "version", "platform"]) + ",\n")
	if model.has("unexpected") and not model["unexpected"].is_empty():
		var raw := {"ignore": Text.strings(model["unexpected"]["ignore"])} if model["unexpected"].has("ignore") else {}
		out.append("  \"unexpected\": " + Text.spaced(model["unexpected"], ["report", "ignore"], raw) + ",\n")
	var lines := PackedStringArray()
	for file in model["files"]:
		var raw := {"references": Text.strings(file["references"])} if file.has("references") else {}
		lines.append("    " + Text.spaced(file, FILE, raw))
	out.append("  \"files\": [\n" + Text.block(lines) + "  ]\n}\n")
	return Text.bytes("".join(out))
