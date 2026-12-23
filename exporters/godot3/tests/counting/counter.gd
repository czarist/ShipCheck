extends Reference
## The hits of the instrumented core (tests/counting/instrumenter.gd): one Array of flags per file,
## sized by tests/run.gd from the map before any test runs. GDScript 1 has no `static var`; a constant Array
## of Godot 3 can be changed in place and the script is loaded once, so the instrumented core and the runner
## share this one.

const hits = []


static func prepare(sizes: Array) -> void:
	hits.clear()
	for size in sizes:
		var flags := []
		flags.resize(size + 1)
		flags.fill(false)
		hits.append(flags)


static func h(file: int, line: int) -> void:
	hits[file][line] = true


## A copy of the hits, for a test that needs the counter for itself and must leave the run's hits as they were.
static func snapshot() -> Array:
	return hits.duplicate(true)


static func restore(saved: Array) -> void:
	hits.clear()
	for flags in saved:
		hits.append(flags)
