extends Reference
## A strict reader for the archives of tools/zipper.gd (E17), written independently of the writer so that the test
## proves the layout of the file and not only the writer's agreement with itself: Godot 3 has no ZIPReader. It
## follows the ZIP application note: the end-of-central-directory record at the very end (no comment), the
## central directory it points to, and for each entry the local header at the recorded offset. It checks the
## signatures, that both headers agree, the stored method, the sizes and the CRC-32 (computed here, bit by bit).

## {"ok", "error", "files": {name: PoolByteArray}, "order": [names in directory order]}
static func read(bytes: PoolByteArray) -> Dictionary:
	var fail := {"ok": false, "error": "", "files": {}, "order": []}
	if bytes.size() < 22:
		fail["error"] = "too short"
		return fail
	var end := bytes.size() - 22
	if _u32(bytes, end) != 0x06054B50:
		fail["error"] = "no end of central directory at the end"
		return fail
	var count := _u16(bytes, end + 10)
	var size := _u32(bytes, end + 12)
	var start := _u32(bytes, end + 16)
	if _u16(bytes, end + 8) != count or _u16(bytes, end + 4) != 0 or _u16(bytes, end + 20) != 0 or start + size != end:
		fail["error"] = "the end record disagrees with itself"
		return fail
	var files := {}
	var order := []
	var at := start
	for i in count:
		if _u32(bytes, at) != 0x02014B50:
			fail["error"] = "entry %d: no central header" % i
			return fail
		var method := _u16(bytes, at + 10)
		var crc := _u32(bytes, at + 16)
		var packed := _u32(bytes, at + 20)
		var plain := _u32(bytes, at + 24)
		var name_length := _u16(bytes, at + 28)
		var extra_length := _u16(bytes, at + 30)
		var comment_length := _u16(bytes, at + 32)
		var local := _u32(bytes, at + 42)
		var name := bytes.subarray(at + 46, at + 46 + name_length - 1).get_string_from_utf8()
		if method != 0 or packed != plain or extra_length != 0 or comment_length != 0:
			fail["error"] = "%s: not a stored entry without extra fields" % name
			return fail
		if _u32(bytes, local) != 0x04034B50 or _u16(bytes, local + 8) != 0 or _u32(bytes, local + 14) != crc or _u32(bytes, local + 18) != plain or _u32(bytes, local + 22) != plain or _u16(bytes, local + 26) != name_length or _u16(bytes, local + 28) != 0:
			fail["error"] = "%s: the local header disagrees with the central one" % name
			return fail
		var data_at := local + 30 + name_length
		var data := PoolByteArray()
		if plain > 0:
			data = bytes.subarray(data_at, data_at + plain - 1)
		if data.size() != plain or _crc32(data) != crc:
			fail["error"] = "%s: the data does not match its size or CRC-32" % name
			return fail
		if files.has(name):
			fail["error"] = "%s: twice" % name
			return fail
		files[name] = data
		order.append(name)
		at += 46 + name_length
	if at != end:
		fail["error"] = "bytes between the directory and its end record"
		return fail
	return {"ok": true, "error": "", "files": files, "order": order}


static func _u16(bytes: PoolByteArray, at: int) -> int:
	return bytes[at] | (bytes[at + 1] << 8)


static func _u32(bytes: PoolByteArray, at: int) -> int:
	return _u16(bytes, at) | (_u16(bytes, at + 2) << 16)


## The CRC-32 bit by bit, with no table, so it shares nothing with the writer's.
static func _crc32(data: PoolByteArray) -> int:
	var crc := 0xFFFFFFFF
	for b in data:
		crc = crc ^ b
		for _k in 8:
			crc = (0xEDB88320 ^ (crc >> 1)) if (crc & 1) == 1 else (crc >> 1)
	return crc ^ 0xFFFFFFFF
