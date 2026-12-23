extends Reference
## The counters of a session stability series that Godot can measure, and the developer's own (docs/exporters.md
## 3.7). Godot has no handle counter and no thread counter in its API (checked in 4.8: `Performance` has
## monitors for static memory, objects, nodes, resources and video memory only), so kinds `handles` and
## `threads` are never offered as a built-in source, and nothing is faked: a game that can count them itself
## declares a counter of its own and feeds it. Names only: the node maps each source to its engine call.


## The built-in sources: the id the developer names, with the kind and unit that the counter is.
const SOURCES = {
	"memory_static": {"kind": "memory", "unit": "bytes"},
	"video_memory": {"kind": "gpu_memory", "unit": "bytes"},
	"object_count": {"kind": "objects", "unit": "count"},
	"node_count": {"kind": "objects", "unit": "count"},
	"orphan_node_count": {"kind": "objects", "unit": "count"},
	"resource_count": {"kind": "objects", "unit": "count"},
}
## Sources that read the renderer: the headless display server has a dummy one that counts nothing, so a
## series of zeros from it would be taken for a measurement. They are refused there (never a fake value).
const RENDERER = ["video_memory"]
const KEYS = ["id", "source", "kind", "unit", "maxGrowthPerMinute", "callable"]


## One declaration (a Dictionary of the developer) into the format's resource and its source. A built-in
## source fixes kind and unit; a counter of the developer's own names both (and optionally a `callable`
## that returns the value; without one it is fed by `ShipCheck.counter`). Returns {"ok", "problems",
## "resources" (id, kind, unit, maxGrowthPerMinute), "sources" ("" for a counter of the developer's own),
## "callables" (FuncRef or null)}. A problem names the position and the reason, never rewrites an id.
static func parse(declared) -> Dictionary:
	var found = {"ok": false, "problems": [], "resources": [], "sources": [], "callables": []}
	if typeof(declared) != TYPE_ARRAY or declared.empty():
		found["problems"].append(_problem(0, "", "none_declared"))
		return found
	for position in declared.size():
		var entry = declared[position]
		var id = str(entry.get("id", "")) if typeof(entry) == TYPE_DICTIONARY else ""
		if typeof(entry) != TYPE_DICTIONARY:
			found["problems"].append(_problem(position, id, "not_an_object"))
			continue
		var reason = _reason(entry)
		if reason != "":
			found["problems"].append(_problem(position, id, reason))
			continue
		var resource = {"id": entry["id"]}
		var source = entry.get("source", "")
		resource["kind"] = SOURCES[source]["kind"] if source != "" else entry["kind"]
		resource["unit"] = SOURCES[source]["unit"] if source != "" else entry["unit"]
		if entry.has("maxGrowthPerMinute"):
			resource["maxGrowthPerMinute"] = entry["maxGrowthPerMinute"]
		found["resources"].append(resource)
		found["sources"].append(source)
		found["callables"].append(entry.get("callable"))
	found["ok"] = found["problems"].empty()
	return found


## Why a declaration is refused, "" when it is fine. The id grammar and the kind and unit pairs are checked
## later by the format's own validator, so there is one rule for them.
static func _reason(entry: Dictionary) -> String:
	for key in entry:
		if not KEYS.has(key):
			return "unknown_key"
	if typeof(entry.get("id")) != TYPE_STRING:
		return "id_missing"
	if entry.has("source"):
		if typeof(entry["source"]) != TYPE_STRING or not SOURCES.has(entry["source"]):
			return "source_unknown"
		if entry.has("kind") or entry.has("unit") or entry.has("callable"):
			return "source_with_kind"
		return ""
	if typeof(entry.get("kind")) != TYPE_STRING or typeof(entry.get("unit")) != TYPE_STRING:
		return "kind_missing"
	if entry.has("callable") and not _is_func(entry["callable"]):
		return "callable_invalid"
	return ""


static func _problem(position: int, id: String, reason: String) -> Dictionary:
	return {"code": "exporter.counter_invalid", "position": position, "id": id.left(64), "reason": reason}


## The interval of the timer in milliseconds, an int from 100 ms to a minute.
static func interval_ok(value) -> bool:
	return typeof(value) == TYPE_INT and value >= 100 and value <= 60000


## A developer's counter function: Godot 3 has no Callable, so it is a FuncRef (`funcref(object, "method")`),
## called with `call_func()`.
static func _is_func(value) -> bool:
	return typeof(value) == TYPE_OBJECT and value is FuncRef
