extends Reference
## A bounded row buffer with a spool file behind it (docs/exporters.md 4.3, 12). Rows of up to four ints are
## held as 64-bit integers in a StreamPeerBuffer (Godot 3's PoolIntArray is 32 bits wide and would wrap a
## microsecond clock after 35 minutes); when `buffer_rows` rows are held they are written to the spool file,
## so the memory held is the buffer, whatever the session length. At the end `rewind` and `chunk` read the
## rows back in order.

const SUFFIX = ".shipcheck-spool"
const CELL = 8

var path = ""
var cols = 0
var rows = 0
var failed = false
var peak_cells = 0  # the most cells the buffer held before a write (the memory bound: at most `buffer_rows` rows)
var error = OK
var _buffer = StreamPeerBuffer.new()
var _capacity = 0
var _fill = 0
var _file = null


## Opens (and empties) the spool file. False, with `error`, when it cannot be created.
func open(spool_path: String, columns: int, buffer_rows: int) -> bool:
	path = spool_path
	cols = columns
	rows = 0
	_fill = 0
	peak_cells = 0
	failed = false
	_capacity = columns * buffer_rows
	_buffer.clear()
	_file = File.new()
	error = _file.open(spool_path, File.WRITE_READ)
	if error != OK:
		_file = null
		failed = true
		return false
	return true


## One row. The columns past `cols` are ignored. False once the spool has failed (the row is lost).
func put(a: int, b: int, c: int, d: int) -> bool:
	if failed:
		return false
	_buffer.put_64(a)
	_buffer.put_64(b)
	if cols > 2:
		_buffer.put_64(c)
	if cols > 3:
		_buffer.put_64(d)
	_fill += cols
	rows += 1
	if _fill > _capacity - cols:
		return _flush()
	return true


func _flush() -> bool:
	if _fill > 0:
		if _fill > peak_cells:
			peak_cells = _fill
		_file.store_buffer(_buffer.data_array)
		error = _file.get_error()
		_buffer.clear()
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


## The next `count` rows at most, as a flat Array of `cols` ints per row; empty at the end.
func chunk(count: int) -> Array:
	var reader := StreamPeerBuffer.new()
	reader.data_array = _file.get_buffer(count * cols * CELL)
	var cells := []
	while reader.get_available_bytes() >= CELL:
		cells.append(reader.get_64())
	return cells


## Closes the file and deletes it.
func discard() -> void:
	if _file != null:
		_file.close()
		_file = null
		Directory.new().remove(path)
	_buffer.clear()
	_fill = 0
	rows = 0
