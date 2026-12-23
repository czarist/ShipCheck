extends Reference
## A small, deterministic ZIP writer for the plugin package (E7, E17). Godot's own packer does not let the caller
## fix the time of an entry, so the bytes would change from run to run; this one writes every entry stored (no
## compression), with the DOS time 1980-01-01 00:00:00, the names sorted, UTF-8 names, Unix mode 0644 and no
## extra fields, so the same files always give the same archive, and the same archive as the 4.8 tool for the
## same entries. Tooling of the lane, never shipped.

const DOS_DATE = 33  # 1980-01-01: ((1980 - 1980) << 9) | (1 << 5) | 1
const MODE = 0x81A40000  # a regular file, rw-r--r--, in the high half of the external attributes
const MAX = 4294967295


static func _table() -> Array:
	var table := []
	for n in 256:
		var c: int = n
		for _k in 8:
			c = (0xEDB88320 ^ (c >> 1)) if (c & 1) == 1 else (c >> 1)
		table.append(c)
	return table


## The CRC-32 (IEEE 802.3, the one of ZIP and gzip) of `data`, with the table of `_table()`.
static func crc32(data: PoolByteArray, table: Array = []) -> int:
	if table.empty():
		table = _table()
	var crc := 0xFFFFFFFF
	for b in data:
		crc = table[(crc ^ b) & 0xFF] ^ (crc >> 8)
	return crc ^ 0xFFFFFFFF


## The archive of `entries` (Array of {"name": String, "bytes": PoolByteArray}); {"ok", "bytes", "error"}.
## A name that is empty, absolute, holds `..`, a backslash or a repeated name is refused, never rewritten.
static func build(entries: Array) -> Dictionary:
	var by_name := {}
	var names := []
	for entry in entries:
		var name: String = entry["name"]
		if name == "" or name.begins_with("/") or name.find("\\") != -1 or name.find("..") != -1 or name.ends_with("/") or by_name.has(name):
			return {"ok": false, "bytes": PoolByteArray(), "error": "name refused: " + name.left(80)}
		by_name[name] = entry["bytes"]
		names.append(name)
	names.sort()  # code point order, which is the byte order of UTF-8
	if names.size() > 65535:
		return {"ok": false, "bytes": PoolByteArray(), "error": "too many entries"}
	var table := _table()
	var out := StreamPeerBuffer.new()  # little endian; a Pool array is passed by value in Godot 3, so a writer object is used
	var directory := StreamPeerBuffer.new()
	for name in names:
		var data: PoolByteArray = by_name[name]
		var label: PoolByteArray = name.to_utf8()
		if data.size() >= MAX or out.get_size() >= MAX or label.size() > 65535:
			return {"ok": false, "bytes": PoolByteArray(), "error": "entry too large: " + name.left(80)}
		var crc := crc32(data, table)
		var offset := out.get_size()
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
		out.put_data(label)
		if data.size() > 0:
			out.put_data(data)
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
		directory.put_data(label)
	var start := out.get_size()
	out.put_data(directory.data_array)
	_u32(out, 0x06054B50)
	_u16(out, 0)
	_u16(out, 0)
	_u16(out, names.size())
	_u16(out, names.size())
	_u32(out, directory.get_size())
	_u32(out, start)
	_u16(out, 0)
	return {"ok": true, "bytes": out.data_array, "error": ""}


static func _u16(buffer: StreamPeerBuffer, value: int) -> void:
	buffer.put_u16(value & 0xFFFF)


static func _u32(buffer: StreamPeerBuffer, value: int) -> void:
	buffer.put_u32(value & 0xFFFFFFFF)
