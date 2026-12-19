extends RefCounted
## The build manifest exporter (docs/exporters.md 3.1, docs/manifest.md): walks an exported build folder,
## hashes every file it lists, checks the references the developer declared against that folder, and
## writes `shipcheck.manifest.json` into it through the E1 validator, writer and sink. Plain data in, plain
## data out: no engine state, so the editor hook, the headless command and the tests all call it.
##
## Config (every member optional but `root`):
##   root               the absolute build folder (the manifest is written there)
##   build              {name, version, platform}: labels, cleaned and cut; a `platform` outside its grammar is left out
##   rules              [{match, group, critical, required}]: path patterns (core/build/pattern.gd), in order;
##                      the last rule that matches a file sets each of its members; the defaults are the format's
##   list               [pattern]: list only the files these match (a subset is a valid manifest, and the only
##                      way to list a build of more than 100000 files); `unexpected_report` must stay off then
##   ignore             [path]: files and folders that are not listed and that `unexpected.report` never reports
##   unexpected_report  bool, default false (docs/manifest.md 3.4)
##   references         [{match, paths}]: the files each match refers to; every path must exist in the build
##   signature          the `x-exporter` label ("" for none; default `shipcheck-godot <VERSION>`)
##   max_files, chunk   test hooks: a lower file limit, a smaller read chunk for the SHA-256
##
## Result: {"ok", "model", "problems", "notes", "summary"}; `write` adds "path". A problem is {"code", ...}.

const Check = preload("res://addons/shipcheck/core/check.gd")
const Exporter = preload("res://addons/shipcheck/core/exporter.gd")
const Hash = preload("res://addons/shipcheck/core/hash.gd")
const Manifest = preload("res://addons/shipcheck/core/formats/manifest.gd")
const Notes = preload("res://addons/shipcheck/core/build/notes.gd")
const Pattern = preload("res://addons/shipcheck/core/build/pattern.gd")
const Problems = preload("res://addons/shipcheck/core/problems.gd")
const Walk = preload("res://addons/shipcheck/core/build/walk.gd")

const KEYS := ["root", "build", "rules", "list", "ignore", "unexpected_report", "references", "signature", "max_files", "chunk"]
const RULE := ["match", "group", "critical", "required"]
const REFERENCE := ["match", "paths"]
const LABELS := ["name", "version", "platform"]
const MAX_ENTRIES := 1000
const DEFAULT_GROUP := "default"


## Builds the model of the manifest of the folder `config["root"]`, or says why not. Nothing is written.
static func build(config: Dictionary) -> Dictionary:
	var notes := Notes.new()
	var bad := _check(config)
	if bad != "":
		return _failed([{"code": "exporter.config_invalid", "key": bad}], notes)
	var root: String = config["root"]
	if not DirAccess.dir_exists_absolute(root):
		return _failed([{"code": "exporter.build_folder_missing", "folder": root}], notes)
	var rules: Array = config.get("rules", [])
	var references: Array = config.get("references", [])
	var targets := {}
	for rule in references:
		for target in rule["paths"]:
			targets[target] = false
	var list: Array = config.get("list", [])
	var walk := Walk.run(root, config.get("ignore", []), list, targets, config.get("max_files", Manifest.MAX_FILES), notes)
	if not walk["ok"]:
		return _failed(walk["problems"], notes)
	for i in list.size():
		if not walk["hits"][i]:
			notes.note("exporter.pattern_unmatched", "pattern", list[i])
	var paths: Array = walk["paths"]
	var files := _entries(paths, rules, notes)
	var linked := _references(paths, files, references, notes)
	if not linked.is_empty():
		return _failed([linked], notes)
	var missing := _missing(paths, files, walk["found"])
	if not missing.is_empty():
		return _failed([missing], notes)
	var unreadable := _hash(root, paths, files, config.get("chunk", Hash.CHUNK))
	if not unreadable.is_empty():
		return _failed([unreadable], notes)
	var model := _model(config, files, notes)
	var problems := Manifest.validate(model)
	if not problems.is_empty():
		return _failed(problems, notes)
	var bytes := 0
	for file in files:
		bytes += file["size"]
	var summary := {"walked": walk["walked"], "listed": files.size(), "ignored": walk["ignored"], "unlisted": walk["unlisted"], "bytes": bytes}
	return {"ok": true, "model": model, "problems": [], "notes": notes.all(), "summary": summary}


## `build`, then the E1 writer and sink: `shipcheck.manifest.json` in the build folder, never overwritten.
static func write(config: Dictionary) -> Dictionary:
	var built := build(config)
	if not built["ok"]:
		built["path"] = ""
		return built
	var written := Exporter.write("manifest", built["model"], config["root"])
	built["ok"] = written["ok"]
	built["path"] = written["path"]
	built["problems"] = written["problems"]
	return built


static func _failed(problems: Array, notes) -> Dictionary:
	return {"ok": false, "model": {}, "problems": problems, "notes": notes.all(), "summary": {}}


## The first member of the config that is wrong, "" when it is right.
static func _check(config: Dictionary) -> String:
	for key in config.keys():
		if not KEYS.has(key):
			return str(key)
	if typeof(config.get("root")) != TYPE_STRING or not config["root"].is_absolute_path():
		return "root"
	for key in ["build", "signature", "max_files", "chunk", "unexpected_report"]:
		if config.has(key) and not _typed(key, config[key]):
			return key
	for key in ["rules", "list", "ignore", "references"]:
		if config.has(key) and (typeof(config[key]) != TYPE_ARRAY or config[key].size() > MAX_ENTRIES):
			return key
	for rule in config.get("rules", []):
		if not _rule(rule):
			return "rules"
	for pattern in config.get("list", []):
		if not Pattern.valid(pattern):
			return "list"
	for base in config.get("ignore", []):
		if not _path(base):
			return "ignore"
	if config.get("unexpected_report", false) and not config.get("list", []).is_empty():
		return "unexpected_report"
	for rule in config.get("references", []):
		if not _reference(rule):
			return "references"
	return ""


static func _typed(key: String, value) -> bool:
	if key == "build":
		return typeof(value) == TYPE_DICTIONARY and _labels(value)
	if key == "signature":
		return typeof(value) == TYPE_STRING and Check.printable(value)
	if key == "unexpected_report":
		return typeof(value) == TYPE_BOOL
	return typeof(value) == TYPE_INT and value >= 1 and (key != "max_files" or value <= Manifest.MAX_FILES)


static func _labels(labels: Dictionary) -> bool:
	for key in labels.keys():
		if not LABELS.has(key) or typeof(labels[key]) != TYPE_STRING:
			return false
	return true


## A normalised relative path of the settings (docs/manifest.md 3.6).
static func _path(value) -> bool:
	return typeof(value) == TYPE_STRING and Manifest.normalized(value) and value.length() <= Manifest.MAX_PATH


## A rule: a Dictionary of the allowed members, a valid `match` pattern, a group in its grammar, booleans.
static func _rule(rule) -> bool:
	if not _members(rule, RULE):
		return false
	if rule.has("group") and (typeof(rule["group"]) != TYPE_STRING or not Check.matches(Manifest.GROUP, rule["group"])):
		return false
	for flag in ["critical", "required"]:
		if rule.has(flag) and typeof(rule[flag]) != TYPE_BOOL:
			return false
	return true


static func _reference(rule) -> bool:
	if not _members(rule, REFERENCE):
		return false
	if typeof(rule.get("paths")) != TYPE_ARRAY or rule["paths"].is_empty() or rule["paths"].size() > MAX_ENTRIES:
		return false
	for target in rule["paths"]:
		if not _path(target):
			return false
	return true


## A Dictionary of the allowed members only, with a valid `match` pattern.
static func _members(rule, allowed: Array) -> bool:
	if typeof(rule) != TYPE_DICTIONARY:
		return false
	for key in rule.keys():
		if not allowed.has(key):
			return false
	return Pattern.valid(rule.get("match"))


## One entry per listed path, with the members the rules gave it (the last matching rule wins each).
static func _entries(paths: Array, rules: Array, notes) -> Array:
	var used := []
	used.resize(rules.size())
	used.fill(false)
	var files := []
	for path in paths:
		var file := {"path": path}
		for i in rules.size():
			if not Pattern.matches(rules[i]["match"], path):
				continue
			used[i] = true
			for key in ["group", "critical", "required"]:
				if rules[i].has(key):
					file[key] = rules[i][key]
		files.append(file)
	for i in rules.size():
		if not used[i]:
			notes.note("exporter.pattern_unmatched", "pattern", rules[i]["match"])
	return files


## Adds the declared references to the files they match. Returns {} or the problem of a manifest that would
## hold more references than the format allows (stopped before the memory is spent, not after).
static func _references(paths: Array, files: Array, references: Array, notes) -> Dictionary:
	var total := 0
	var used := []
	used.resize(references.size())
	used.fill(false)
	for at in files.size():
		for i in references.size():
			if not Pattern.matches(references[i]["match"], paths[at]):
				continue
			used[i] = true
			total += references[i]["paths"].size()
			if total > Manifest.MAX_ALL_REFERENCES:
				return {"code": Problems.CODE, "problem": "too_many_items", "pointer": "/files/" + str(at) + "/references"}
			if not files[at].has("references"):
				files[at]["references"] = []
			files[at]["references"].append_array(references[i]["paths"])
	for i in references.size():
		if not used[i]:
			notes.note("exporter.pattern_unmatched", "pattern", references[i]["match"])
	return {}


## The first reference whose target is in neither the walked build folder nor the manifest's own path, with
## the number of such references; {} when every one exists. The check is against the folder, never against
## the list of listed files (docs/manifest.md 3.5).
static func _missing(paths: Array, files: Array, found: Dictionary) -> Dictionary:
	var first := {}
	var count := 0
	for at in files.size():
		for target in files[at].get("references", []):
			if target == Manifest.NAME or found.has(target):
				continue
			count += 1
			if first.is_empty():
				first = {"code": "exporter.reference_missing", "file": paths[at], "target": target, "count": 0}
	if not first.is_empty():
		first["count"] = count
	return first


## Size and SHA-256 of every listed file, streamed. Returns {} or the problem of the first unreadable one.
static func _hash(root: String, paths: Array, files: Array, chunk: int) -> Dictionary:
	for at in files.size():
		var digest := Hash.file_sha256(root.path_join(paths[at]), chunk)
		if not digest["ok"]:
			return {"code": "exporter.file_unreadable", "path": paths[at]}
		files[at]["size"] = digest["size"]
		files[at]["sha256"] = digest["sha256"]
		_defaults(files[at])
	return {}


## The members the format has a default for are left out when they equal it.
static func _defaults(file: Dictionary) -> void:
	if file.get("group", DEFAULT_GROUP) == DEFAULT_GROUP:
		file.erase("group")
	if file.get("critical", false) == false:
		file.erase("critical")
	if file.get("required", true) == true:
		file.erase("required")


static func _model(config: Dictionary, files: Array, notes) -> Dictionary:
	var model := {"files": files}
	var signature: String = config.get("signature", Exporter.signature())
	if signature != "":
		model[Check.EXPORTER_MEMBER] = signature
	var build := _build(config.get("build", {}), notes)
	if not build.is_empty():
		model["build"] = build
	var ignore: Array = config.get("ignore", [])
	if config.get("unexpected_report", false) or not ignore.is_empty():
		model["unexpected"] = {"report": config.get("unexpected_report", false)}
		if not ignore.is_empty():
			model["unexpected"]["ignore"] = ignore
	return model


## The labels of `build`: control characters removed and cut to the member's own length (a label may be
## altered where an id may not), an empty one left out; a platform outside its grammar left out, and said.
static func _build(labels: Dictionary, notes) -> Dictionary:
	var build := {}
	var name := Check.clean_label(labels.get("name", ""), Check.LABEL_MAX)
	if name != "":
		build["name"] = name
	var version := Check.clean_label(labels.get("version", ""), Manifest.VERSION_MAX)
	if version != "":
		build["version"] = version
	var platform: String = labels.get("platform", "")
	if platform != "":
		if Check.matches(Manifest.PLATFORM, platform):
			build["platform"] = platform
		else:
			notes.note("exporter.platform_omitted", "platform", platform.left(64))
	return build
