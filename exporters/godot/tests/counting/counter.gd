extends RefCounted
## The hits of the instrumented core (tests/counting/instrumenter.gd): one Array of flags per file,
## sized by tests/run.gd from the map before any test runs.

static var hits: Array = []


static func prepare(sizes: Array) -> void:
	hits = []
	for size in sizes:
		var flags := []
		flags.resize(size + 1)
		flags.fill(false)
		hits.append(flags)


static func h(file: int, line: int) -> void:
	hits[file][line] = true
