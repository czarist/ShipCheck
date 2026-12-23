extends Reference
## The path patterns of the manifest settings (docs/exporters.md 3.1). The format has no globs
## (docs/manifest.md 3.4), so a pattern lives only in the developer's settings and the exporter expands it
## over the real file list. A pattern is a relative path of `/` separated segments, each an exact name or a
## glob (`*` any run of characters inside one segment, `?` one character); a whole segment `**` stands for
## any number of segments. A pattern matches a path when it matches the whole path or any folder above it,
## so `Data/audio` and `Data/au*` both cover everything below that folder. A trailing `/` changes nothing.
## Case is never folded and nothing is normalised: names are compared code point by code point.

const Manifest = preload("res://addons/shipcheck/core/formats/manifest.gd")


## A pattern the settings may hold: a string that is a normalised relative path where `*` and `?` are
## allowed in a segment (docs/manifest.md 3.6: no empty, `.` or `..` segment, no backslash, no control
## character, at most 1024 code points).
static func valid(pattern) -> bool:
	if typeof(pattern) != TYPE_STRING:
		return false
	var text: String = pattern.trim_suffix("/")
	return text.length() <= Manifest.MAX_PATH and Manifest.normalized(text)


static func has_wildcard(text: String) -> bool:
	return text.find("*") != -1 or text.find("?") != -1


## An exact path of the settings (an `unexpected.ignore` entry) covers `path` when it equals it or is a
## folder above it (docs/manifest.md 3.6).
static func covers(base: String, path: String) -> bool:
	return path == base or path.begins_with(base + "/")


## `pattern` matches `path` (the whole path or a folder above it).
static func matches(pattern: String, path: String) -> bool:
	var text := pattern.trim_suffix("/")
	if not has_wildcard(text):
		return covers(text, path)
	var wanted := text.split("/")
	var parts := path.split("/")
	var reach := []
	reach.resize(parts.size() + 1)
	reach.fill(0)
	reach[0] = 1
	for segment in wanted:
		var next := []
		next.resize(parts.size() + 1)
		next.fill(0)
		for at in parts.size() + 1:
			if reach[at] == 0:
				continue
			if segment == "**":
				for to in range(at, parts.size() + 1):
					next[to] = 1
			elif at < parts.size() and glob(segment, parts[at]):
				next[at + 1] = 1
		reach = next
	for at in range(1, parts.size() + 1):
		if reach[at] == 1:
			return true
	return false


## One segment against one name: `*` any run (also empty), `?` one character.
static func glob(pattern: String, name: String) -> bool:
	var p := 0
	var n := 0
	var star := -1
	var mark := 0
	while n < name.length():
		if p < pattern.length() and pattern[p] == "*":
			star = p
			mark = n
			p += 1
		elif p < pattern.length() and (pattern[p] == "?" or pattern[p] == name[n]):
			p += 1
			n += 1
		elif star >= 0:
			p = star + 1
			mark += 1
			n = mark
		else:
			return false
	while p < pattern.length() and pattern[p] == "*":
		p += 1
	return p == pattern.length()
