"""A bounded row buffer with a spool file behind it (docs/exporters.md 14.5, 4.3). Rows of up to four ints go into a
preallocated `array.array("q")` (a 64-bit integer array of the standard library); when it is full it is written to the spool
file as 64-bit integers, so the memory held is the buffer, whatever the session length. A Python `int` is unbounded, so every
value is range-checked before it goes in: `put` refuses what the array cannot hold or what a format could never write. At the
end `rewind` and `chunk` read the rows back in order."""

import array
import os

SUFFIX = ".shipcheck-spool"
CELL = 8
MAX_VALUE = 9007199254740991  # 2^53 - 1, the largest integer of every format; a spool value is 0 to this


class Spool:
    def __init__(self):
        self.path = ""
        self.cols = 0
        self.rows = 0
        self.failed = False
        self.error = 0
        self._buffer = None
        self._fill = 0
        self._file = None

    def open(self, spool_path, columns, buffer_rows):
        """Opens (and empties) the spool file. False, with `error`, when it cannot be created."""
        self.path = spool_path
        self.cols = columns
        self.rows = 0
        self._fill = 0
        self.failed = False
        self.error = 0
        self._buffer = array.array("q", [0]) * (columns * buffer_rows)
        try:
            self._file = open(spool_path, "w+b")
        except OSError as failure:
            self.error = failure.errno or -1
            self.failed = True
            self._buffer = None
            return False
        return True

    def put(self, a, b, c=0, d=0):
        """One row. The columns past `cols` are ignored. False when a value is not an int in 0 to 2^53 - 1 (the row is not
        taken and the spool is unharmed), or once the spool has failed (the row is lost)."""
        if self.failed or self._buffer is None:
            return False
        at = self._fill
        cols = self.cols
        if not _fits(a) or not _fits(b) or (cols > 2 and not _fits(c)) or (cols > 3 and not _fits(d)):
            return False
        self._buffer[at] = a
        self._buffer[at + 1] = b
        if cols > 2:
            self._buffer[at + 2] = c
        if cols > 3:
            self._buffer[at + 3] = d
        self._fill = at + cols
        self.rows += 1
        if self._fill > len(self._buffer) - cols:
            return self._flush()
        return True

    def _flush(self):
        if self._fill > 0:
            try:
                self._file.write(self._buffer[:self._fill].tobytes())
                self._file.flush()
            except (OSError, ValueError) as failure:  # a ValueError is a file closed under us
                self.error = getattr(failure, "errno", None) or -1
                self.failed = True
                return False
            self._fill = 0
        return True

    def rewind(self):
        """Writes what is buffered and goes back to the first row, to read them."""
        if self.failed or not self._flush():
            return False
        try:
            self._file.flush()
            self._file.seek(0)
        except (OSError, ValueError) as failure:
            self.error = getattr(failure, "errno", None) or -1
            self.failed = True
            return False
        return True

    def chunk(self, count):
        """The next `count` rows at most, as a flat array of `cols` ints per row; empty at the end."""
        try:
            data = self._file.read(count * self.cols * CELL)
        except (OSError, ValueError) as failure:  # a read that fails ends the rows: the caller sees an empty answer
            self.error = getattr(failure, "errno", None) or -1
            self.failed = True
            return array.array("q")
        whole = len(data) // (self.cols * CELL) * (self.cols * CELL)
        rows = array.array("q")
        rows.frombytes(data[:whole])
        return rows

    def discard(self):
        """Closes the file and deletes it."""
        if self._file is not None:
            try:
                self._file.close()  # closing a file whose last write failed flushes again and can raise: never into the game
            except (OSError, ValueError):
                pass
            self._file = None
            try:
                os.remove(self.path)
            except OSError:
                pass
        self._buffer = None
        self._fill = 0
        self.rows = 0


def _fits(value):
    return type(value) is int and 0 <= value <= MAX_VALUE
