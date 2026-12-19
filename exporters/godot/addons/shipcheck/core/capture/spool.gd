extends RefCounted
## A bounded row buffer with a spool file behind it (docs/exporters.md 4.3). Rows of up to four ints go into
## a preallocated PackedInt64Array; when it is full it is written to the spool file as 64-bit integers, so
## the memory held is the buffer, whatever the session length. `put` allocates nothing; a flush allocates
## one byte copy of the buffer. At the end `rewind` and `chunk` read the rows back in order.

const SUFFIX := ".shipcheck-spool"
const CELL := 8

var path := ""
var cols := 0
var rows := 0
var failed := false
var error := OK
var _buffer := PackedInt64Array()
var _fill := 0
var _file: FileAccess = null


## Opens (and empties) the spool file. False, with `error`, when it cannot be created.
func open(spool_path: String, columns: int, buffer_rows: int) -> bool:
	path = spool_path
	cols = columns
	rows = 0
	_fill = 0
	failed = false
	_buffer.resize(columns * buffer_rows)
	_file = FileAccess.open(spool_path, FileAccess.WRITE_READ)
	if _file == null:
		error = FileAccess.get_open_error()
		failed = true
		return false
	return true


## One row. The columns past `cols` are ignored. False once the spool has failed (the row is lost).
func put(a: int, b: int, c: int, d: int) -> bool:
	if failed:
		return false
	var at := _fill
	_buffer[at] = a
	_buffer[at + 1] = b
	if cols > 2:
		_buffer[at + 2] = c
	if cols > 3:
		_buffer[at + 3] = d
	_fill = at + cols
	rows += 1
	if _fill > _buffer.size() - cols:
		return _flush()
	return true


func _flush() -> bool:
	if _fill > 0:
		var bytes := _buffer.slice(0, _fill).to_byte_array()
		_file.store_buffer(bytes)
		error = _file.get_error()
		_fill = 0
		if error != OK:
			failed = true
			return false
	return true


## Writes what is buffered and goes back to the first row, to read them.
func rewind() -> bool:
	if failed or not _flush():
		return false
	_file.seek(0)
	return true


## The next `count` rows at most, as a flat array of `cols` ints per row; empty at the end.
func chunk(count: int) -> PackedInt64Array:
	return _file.get_buffer(count * cols * CELL).to_int64_array()


## Closes the file and deletes it.
func discard() -> void:
	if _file != null:
		_file.close()
		_file = null
		DirAccess.remove_absolute(path)
	_fill = 0
	rows = 0
