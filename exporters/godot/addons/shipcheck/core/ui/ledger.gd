extends RefCounted
## What a UI run says besides its refusals (docs/exporters.md 3, "What the exporter says it did"): one counted
## entry per code and key, with the parameters of the first occurrence. A scene of ten thousand unmarked nodes
## costs one entry per class. Each entry is {"code", "count", ...the parameters of its first occurrence}.

var _entries := {}


func add(code: String, key: String, params: Dictionary) -> void:
	var at := code + "|" + key
	if _entries.has(at):
		_entries[at]["count"] += 1
		return
	var entry := {"code": code, "count": 1}
	entry.merge(params)
	_entries[at] = entry


## Every entry, in the order each was first seen.
func all() -> Array:
	return _entries.values()
