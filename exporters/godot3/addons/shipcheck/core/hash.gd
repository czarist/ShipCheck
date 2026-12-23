extends Reference
## Streaming SHA-256 of a file (docs/exporters.md 3.1, `files[].sha256`): read in chunks, never whole, so
## a large build file costs one chunk of memory. Lowercase hex, the spelling of docs/manifest.md 3.5.

const CHUNK = 1048576


## {"ok", "sha256", "size"}; `ok` is false when the file cannot be opened. The file is read up to its
## length, never past it (Godot 3 logs an error for a read past the end).
static func file_sha256(path: String, chunk: int = CHUNK) -> Dictionary:
	var file := File.new()
	if file.open(path, File.READ) != OK:
		return {"ok": false, "sha256": "", "size": -1}
	var context := HashingContext.new()
	context.start(HashingContext.HASH_SHA256)
	var size := 0
	var length := file.get_len()
	while size < length:
		var part := file.get_buffer(int(min(chunk, length - size)))
		if part.empty():
			break
		context.update(part)
		size += part.size()
	file.close()
	return {"ok": true, "sha256": context.finish().hex_encode(), "size": size}


static func bytes_sha256(data: PoolByteArray) -> String:
	var context := HashingContext.new()
	context.start(HashingContext.HASH_SHA256)
	if not data.empty():
		context.update(data)
	return context.finish().hex_encode()
