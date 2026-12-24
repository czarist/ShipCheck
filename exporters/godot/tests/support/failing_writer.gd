extends RefCounted
## A sink that fails the way a file system cannot be made to fail in a test (E31 review): the commit failed at the rename
## and the temporary file could not be removed either, so the sink returns `exporter.write_failed` then
## `exporter.cleanup_failed`. A capture's session takes it as `session.writer`.

const NAME = "x-001.json"

const NOTES = [
	{"code": "exporter.write_failed", "count": 1, "name": NAME, "step": "rename", "error": 18},
	{"code": "exporter.cleanup_failed", "count": 1, "name": NAME + ".partial", "error": 13},
]


func write_series(_folder: String, _stem: String, _suffix: String, _data: PackedByteArray) -> Dictionary:
	return {"ok": false, "path": "", "problems": [
		{"code": "exporter.write_failed", "name": NAME, "step": "rename", "error": 18},
		{"code": "exporter.cleanup_failed", "name": NAME + ".partial", "error": 13}]}
