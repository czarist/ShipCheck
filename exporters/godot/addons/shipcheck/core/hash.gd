extends RefCounted
## Streaming SHA-256 of a file (docs/exporters.md 3.1, `files[].sha256`): read in chunks, never whole, so
## a large build file costs one chunk of memory. Lowercase hex, the spelling of docs/manifest.md 3.5.

const CHUNK := 1048576


## {"ok", "sha256", "size"}; `ok` is false when the file cannot be opened.
static func file_sha256(path: String, chunk: int = CHUNK) -> Dictionary:
	var file := FileAccess.open(path, FileAccess.READ)
	if file == null:
		return {"ok": false, "sha256": "", "size": -1}
	var context := HashingContext.new()
	context.start(HashingContext.HASH_SHA256)
	var size := 0
	while true:
		var part := file.get_buffer(chunk)
		if part.is_empty():
			break
		context.update(part)
		size += part.size()
	return {"ok": true, "sha256": context.finish().hex_encode(), "size": size}


static func bytes_sha256(data: PackedByteArray) -> String:
	var context := HashingContext.new()
	context.start(HashingContext.HASH_SHA256)
	if not data.is_empty():
		context.update(data)
	return context.finish().hex_encode()
