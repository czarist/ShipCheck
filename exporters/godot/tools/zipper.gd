extends RefCounted
## A small, deterministic ZIP writer for the plugin package (E7). Godot's own ZIPPacker does not let the caller
## fix the time of an entry, so the bytes would change from run to run; this one writes every entry stored (no
## compression), with the DOS time 1980-01-01 00:00:00, the names sorted, UTF-8 names, Unix mode 0644 and no
## extra fields, so the same files always give the same archive. Tooling of the lane, never shipped.

const DOS_DATE := 33  # 1980-01-01: ((1980 - 1980) << 9) | (1 << 5) | 1
const MODE := 0x81A40000  # a regular file, rw-r--r--, in the high half of the external attributes
const MAX := 4294967295

static var _table := PackedInt64Array()


## The CRC-32 (IEEE 802.3, the one of ZIP and gzip) of `data`.
static func crc32(data: PackedByteArray) -> int:
	if _table.is_empty():
		_table.resize(256)
		for n in 256:
			var c := n
			for _k in 8:
				c = (0xEDB88320 ^ (c >> 1)) if (c & 1) == 1 else (c >> 1)
			_table[n] = c
	var crc := 0xFFFFFFFF
	for b in data:
		crc = _table[(crc ^ b) & 0xFF] ^ (crc >> 8)
	return crc ^ 0xFFFFFFFF


## The archive of `entries` (Array of {"name": String, "bytes": PackedByteArray}); {"ok", "bytes", "error"}.
## A name that is empty, absolute, holds `..`, a backslash or a repeated name is refused, never rewritten.
static func build(entries: Array) -> Dictionary:
	var sorted := entries.duplicate()
	sorted.sort_custom(func(x, y): return x["name"] < y["name"])  # code point order, which is the byte order of UTF-8
	var seen := {}
	var out := PackedByteArray()
	var directory := PackedByteArray()
	for entry in sorted:
		var name: String = entry["name"]
		if name == "" or name.begins_with("/") or name.contains("\\") or name.contains("..") or name.ends_with("/") or seen.has(name):
			return {"ok": false, "bytes": PackedByteArray(), "error": "name refused: " + name.left(80)}
		seen[name] = true
		var data: PackedByteArray = entry["bytes"]
		var label := name.to_utf8_buffer()
		if data.size() >= MAX or out.size() >= MAX or label.size() > 65535:
			return {"ok": false, "bytes": PackedByteArray(), "error": "entry too large: " + name.left(80)}
		var crc := crc32(data)
		var offset := out.size()
		_u32(out, 0x04034B50)
		_u16(out, 20)
		_u16(out, 0x0800)  # bit 11: the names are UTF-8
		_u16(out, 0)  # stored
		_u16(out, 0)
		_u16(out, DOS_DATE)
		_u32(out, crc)
		_u32(out, data.size())
		_u32(out, data.size())
		_u16(out, label.size())
		_u16(out, 0)
		out.append_array(label)
		out.append_array(data)
		_u32(directory, 0x02014B50)
		_u16(directory, 0x0314)  # made by Unix, version 2.0
		_u16(directory, 20)
		_u16(directory, 0x0800)
		_u16(directory, 0)
		_u16(directory, 0)
		_u16(directory, DOS_DATE)
		_u32(directory, crc)
		_u32(directory, data.size())
		_u32(directory, data.size())
		_u16(directory, label.size())
		_u16(directory, 0)
		_u16(directory, 0)
		_u16(directory, 0)
		_u16(directory, 0)
		_u32(directory, MODE)
		_u32(directory, offset)
		directory.append_array(label)
	if sorted.size() > 65535:
		return {"ok": false, "bytes": PackedByteArray(), "error": "too many entries"}
	var start := out.size()
	out.append_array(directory)
	_u32(out, 0x06054B50)
	_u16(out, 0)
	_u16(out, 0)
	_u16(out, sorted.size())
	_u16(out, sorted.size())
	_u32(out, directory.size())
	_u32(out, start)
	_u16(out, 0)
	return {"ok": true, "bytes": out, "error": ""}


static func _u16(buffer: PackedByteArray, value: int) -> void:
	buffer.append(value & 0xFF)
	buffer.append((value >> 8) & 0xFF)


static func _u32(buffer: PackedByteArray, value: int) -> void:
	_u16(buffer, value & 0xFFFF)
	_u16(buffer, (value >> 16) & 0xFFFF)
