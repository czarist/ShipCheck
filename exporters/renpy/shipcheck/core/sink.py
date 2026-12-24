"""The file sink (docs/exporters.md 4.1, 4.3): writes the bytes of one document into a temporary file in the destination folder,
checks its size, then renames it. A name that exists is never overwritten: a series gets the next free counter, the
manifest's fixed name is refused. A failed write removes its temporary file. Results are {"ok", "path", "problems"}; a
problem is {"code", ...its parameters}.

Known limit: `os.replace` replaces an existing file, so the "never overwrite" rule is a check made just before the rename;
a second writer that creates the same name in between would be replaced. The exporters are the only writers of their own
folder. A stale `<name>.partial` left by a crash blocks that final name (`_taken`): a series takes the next counter, the
manifest is refused with `exporter.file_exists`; the developer deletes the `.partial` file."""

import os

from . import check

MAX_BYTES = 8388608  # 8 MiB, the file limit of every format
MAX_SERIAL = 999
STEM = r"^[A-Za-z0-9_-]{1,64}\Z"
SUFFIX = r"^(\.[a-z0-9-]+)+\.json\Z"
PARTIAL = ".partial"


def _result(path, problems):
    return {"ok": not problems, "path": path, "problems": problems}


def _problem(code, params):
    problem = {"code": code}
    problem.update(params)
    return [problem]


def remove(path):
    """Removes a file this run wrote when a later one failed: [] or the `exporter.cleanup_failed` problem that names it (never silent)."""
    try:
        os.remove(path)
    except OSError as failure:
        return _problem("exporter.cleanup_failed", {"name": os.path.basename(path), "error": failure.errno or 0})
    return []


def is_absolute(path):
    """A POSIX root, a Windows root (`\\x`) or a drive letter (`C:/x`, `C:\\x`); decided on the text, so it means the same on
    every host."""
    if path.startswith("/") or path.startswith("\\"):
        return True
    return len(path) >= 3 and path[0].isalpha() and path[0].isascii() and path[1] == ":" and path[2] in "/\\"


def is_native_absolute(path):
    """`is_absolute` and also absolute for the host the code runs on: `C:/captures` passes the text check on Linux, where
    `os.path` would take it as a relative path under the current folder. A destination is used only when both agree."""
    return is_absolute(path) and os.path.isabs(path)


def join(base, name):
    if base.endswith("/") or base.endswith("\\"):
        return base + name
    return base + "/" + name


def inside(root, relative):
    """The folder `relative` below `root` (an absolute folder the developer chose). Refused, never followed: an absolute
    `relative`, a drive letter, a backslash, an empty, `.` or `..` segment."""
    refused = _problem("exporter.destination_refused", {"destination": relative})
    if not is_absolute(root):
        return _result("", refused)
    if relative == "":
        return _result(root, [])
    if is_absolute(relative) or "\\" in relative or ":" in relative:
        return _result("", refused)
    trimmed = relative.removesuffix("/")
    for segment in trimmed.split("/"):
        if segment == "" or segment == "." or segment == "..":
            return _result("", refused)
    return _result(join(root, trimmed), [])


def write_series(folder, stem, suffix, data):
    """A file of a series: `<stem>-<nnn><suffix>`, the first counter from 001 whose name is free."""
    if not check.matches(STEM, stem) or not check.matches(SUFFIX, suffix):
        return _result("", _problem("exporter.name_invalid", {"stem": stem, "suffix": suffix}))
    refused = _refuse(folder, data)
    if refused:
        return _result("", refused)
    for serial in range(1, MAX_SERIAL + 1):
        name = "%s-%03d%s" % (stem, serial, suffix)
        if not _taken(join(folder, name)):
            return commit(folder, name, data)
    first = "%s-001%s" % (stem, suffix)
    last = "%s-%03d%s" % (stem, MAX_SERIAL, suffix)
    return _result("", _problem("exporter.names_exhausted", {"first": first, "last": last}))


def write_fixed(folder, name, data):
    """A file with one fixed name (the manifest): refused when the name is taken."""
    refused = _refuse(folder, data)
    if refused:
        return _result("", refused)
    if _taken(join(folder, name)):
        return _result("", _problem("exporter.file_exists", {"name": name}))
    return commit(folder, name, data)


def _refuse(folder, data):
    """The checks made before anything is written: the size and the folder."""
    if len(data) > MAX_BYTES:
        return _problem("exporter.file_too_large", {"size": len(data), "limit": MAX_BYTES})
    if not is_native_absolute(folder) or not os.path.isdir(folder):
        return _problem("exporter.destination_missing", {"folder": folder})
    return []


def _taken(path):
    """The name, or its temporary file, exists as a file, a folder or a link (a dangling one included)."""
    return os.path.lexists(path) or os.path.lexists(path + PARTIAL)


def commit(folder, name, data):
    """Writes `<name>.partial`, checks its size, renames it to `name`; on a failure the temporary file is removed (when that fails too, `exporter.cleanup_failed` names it after the first problem). The
    low-level step of `write_series` and `write_fixed`, which choose a free name first."""
    final = join(folder, name)
    temp = final + PARTIAL
    step = ""
    error = 0
    try:
        descriptor = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_BINARY", 0), 0o644)
    except OSError as failure:
        return _result("", _problem("exporter.write_failed", {"name": name, "step": "open", "error": failure.errno or 0}))
    try:
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(data)
    except OSError as failure:
        step = "write"
        error = failure.errno or 0
    if step == "" and _length(temp) != len(data):
        step = "size"
    if step == "" and os.path.lexists(final):
        step = "exists"
    if step == "":
        try:
            os.replace(temp, final)
        except OSError as failure:
            step = "rename"
            error = failure.errno or 0
    if step != "":
        failed = _problem("exporter.write_failed", {"name": name, "step": step, "error": error})
        try:
            os.remove(temp)
        except OSError as failure:
            # the first failure stays the first problem; the file that could not be removed is named, never hidden
            failed = failed + _problem("exporter.cleanup_failed", {"name": name + PARTIAL, "error": failure.errno or 0})
        return _result("", failed)
    return _result(final, [])


def _length(path):
    try:
        return os.stat(path).st_size
    except OSError:
        return -1
