extends RefCounted
## What a build run says besides its refusals (docs/exporters.md 3, "What the exporter says it did"): one
## counted note per code, with the first value of its parameter. A stream of equal notes (a million links)
## costs one entry. Each is {"code", "count", ...its parameter}.

var _entries := {}


func note(code: String, name: String = "", value: String = "") -> void:
	if _entries.has(code):
		_entries[code]["count"] += 1
		return
	var entry := {"code": code, "count": 1}
	if name != "":
		entry[name] = value
	_entries[code] = entry


## Every note, in the order each code was first seen.
func all() -> Array:
	return _entries.values()
