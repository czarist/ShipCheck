"""The counters of a session stability series that Ren'Py can give, and the developer's own (docs/exporters.md 14.11 item 7).
Two built-in sources exist: `memory_resident` (live resident bytes read from `/proc/self/statm`, Linux only: `resource.getrusage`
is a peak and is not used, and the exporter has no `ctypes`, so no other platform has one) and `object_count`
(`len(gc.get_objects())`, which walks every tracked object, so its cost per call is measured in E28 and the interval is
bounded). Handles and threads are not offered. A game feeds its own counters (the rollback log length, the render cache, the
image cache accounting) with `shipcheck.counter(id, value)` or declares a `callable` that returns the value. Names only: the
runtime maps each source to its reading."""

SOURCES = {
    "memory_resident": {"kind": "memory", "unit": "bytes"},
    "object_count": {"kind": "objects", "unit": "count"},
}
# Sources the platform may not have: the runtime refuses them with `exporter.source_unavailable` instead of writing zeros.
PLATFORM = ["memory_resident"]
KEYS = ["id", "source", "kind", "unit", "maxGrowthPerMinute", "callable"]
INTERVAL_MIN = 100
INTERVAL_MAX = 60000


def parse(declared):
    """One declaration list of the developer into the format's resources and their sources. A built-in source fixes kind and
    unit; a counter of the developer's own names both (and optionally a `callable` that returns the value; without one it is
    fed by `shipcheck.counter`). Returns {"ok", "problems", "resources" (id, kind, unit, maxGrowthPerMinute), "sources" ("" for
    a counter of the developer's own), "callables" (a callable or None)}. A problem names the position and the reason, never
    rewrites an id."""
    found = {"ok": False, "problems": [], "resources": [], "sources": [], "callables": []}
    if type(declared) is not list or len(declared) == 0:
        found["problems"].append(_problem(0, "", "none_declared"))
        return found
    for position in range(len(declared)):
        entry = declared[position]
        identity = str(entry.get("id", "")) if type(entry) is dict else ""
        if type(entry) is not dict:
            found["problems"].append(_problem(position, identity, "not_an_object"))
            continue
        reason = _reason(entry)
        if reason != "":
            found["problems"].append(_problem(position, identity, reason))
            continue
        resource = {"id": entry["id"]}
        source = entry.get("source", "")
        resource["kind"] = SOURCES[source]["kind"] if source != "" else entry["kind"]
        resource["unit"] = SOURCES[source]["unit"] if source != "" else entry["unit"]
        if "maxGrowthPerMinute" in entry:
            resource["maxGrowthPerMinute"] = entry["maxGrowthPerMinute"]
        found["resources"].append(resource)
        found["sources"].append(source)
        found["callables"].append(entry.get("callable"))
    found["ok"] = len(found["problems"]) == 0
    return found


def _reason(entry):
    """Why a declaration is refused, "" when it is fine. The id grammar and the kind and unit pairs are checked later by the
    format's own validator, so there is one rule for them."""
    for key in entry:
        if key not in KEYS:
            return "unknown_key"
    if type(entry.get("id")) is not str:
        return "id_missing"
    if "source" in entry:
        if type(entry["source"]) is not str or entry["source"] not in SOURCES:
            return "source_unknown"
        if "kind" in entry or "unit" in entry or "callable" in entry:
            return "source_with_kind"
        return ""
    if type(entry.get("kind")) is not str or type(entry.get("unit")) is not str:
        return "kind_missing"
    if "callable" in entry and not callable(entry["callable"]):
        return "callable_invalid"
    return ""


def _problem(position, identity, reason):
    return {"code": "exporter.counter_invalid", "position": position, "id": identity[:64], "reason": reason}


def interval_ok(value):
    """The interval of the sampler in milliseconds, an int from 100 ms to a minute."""
    return type(value) is int and value >= INTERVAL_MIN and value <= INTERVAL_MAX
