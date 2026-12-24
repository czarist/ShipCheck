"""Streaming SHA-256 of a file (docs/exporters.md 3.1, `files[].sha256`): read in chunks, never whole, so a large build file
costs one chunk of memory. Lowercase hex, the spelling of docs/manifest.md 3.5. A file is opened without blocking and
without following a link, and read only when it is a regular file (E25): a FIFO swapped in after the walk is refused, never
waited for."""

import hashlib
import os
import stat

CHUNK = 1048576

_FLAGS = os.O_RDONLY | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_BINARY", 0)


def file_sha256(path, chunk=CHUNK):
    """{"ok", "sha256", "size"}; `ok` is False when the file cannot be opened or is not a regular file."""
    failed = {"ok": False, "sha256": "", "size": -1}
    try:
        descriptor = os.open(path, _FLAGS)
    except OSError:
        return failed
    try:
        if not stat.S_ISREG(os.fstat(descriptor).st_mode):
            return failed
        context = hashlib.sha256()
        size = 0
        while True:
            part = os.read(descriptor, chunk)
            if not part:
                break
            context.update(part)
            size += len(part)
        return {"ok": True, "sha256": context.hexdigest(), "size": size}
    except OSError:
        return failed
    finally:
        os.close(descriptor)


def bytes_sha256(data):
    return hashlib.sha256(data).hexdigest()
