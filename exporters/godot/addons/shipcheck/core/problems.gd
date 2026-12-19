extends RefCounted
## The problems a validator finds in one model (docs/exporters.md 4.1): each is the stable code
## `exporter.model_invalid` with the format's own problem name (`invalid_value`, `too_many_items`, ...)
## and an RFC 6901 pointer into the model. Bounded like the backend's reader: at most 20, then one
## `more_problems` with pointer "" and nothing more, so a model with a million bad rows costs no memory.

const CODE := "exporter.model_invalid"
const MAX := 20
const POINTER_MAX := 128

var items: Array[Dictionary] = []
var full := false


func add(problem: String, pointer: String) -> void:
	if full:
		return
	if items.size() == MAX:
		items.append({"code": CODE, "problem": "more_problems", "pointer": ""})
		full = true
		return
	items.append({"code": CODE, "problem": problem, "pointer": pointer.left(POINTER_MAX)})


func ok() -> bool:
	return items.is_empty()


## The pointer of `key` under `base`, escaped as RFC 6901 says (`~` is `~0`, `/` is `~1`).
static func at(base: String, key) -> String:
	var text := str(key)
	return base + "/" + text.replace("~", "~0").replace("/", "~1")
