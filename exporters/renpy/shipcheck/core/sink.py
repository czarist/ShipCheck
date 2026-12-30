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
    if not is_absolute(root) or "\0" in root or "\0" in relative:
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
    return _published(stage_series(folder, stem, suffix, data))


def write_fixed(folder, name, data):
    """A file with one fixed name (the manifest): refused when the name is taken."""
    return _published(stage_fixed(folder, name, data))


def stage_series(folder, stem, suffix, data):
    """The first half of `write_series`: the temporary file of the next free name of the series is written and its size
    checked, nothing is published. {"ok", "problems", "name", "temp", "final"}; `publish` or `discard` finishes it."""
    if not check.matches(STEM, stem) or not check.matches(SUFFIX, suffix):
        return _staged_failed(_problem("exporter.name_invalid", {"stem": stem, "suffix": suffix}))
    refused = _refuse(folder, data)
    if refused:
        return _staged_failed(refused)
    for serial in range(1, MAX_SERIAL + 1):
        name = "%s-%03d%s" % (stem, serial, suffix)
        if not _taken(join(folder, name)):
            return stage(folder, name, data)
    first = "%s-001%s" % (stem, suffix)
    last = "%s-%03d%s" % (stem, MAX_SERIAL, suffix)
    return _staged_failed(_problem("exporter.names_exhausted", {"first": first, "last": last}))


def stage_fixed(folder, name, data):
    """The first half of `write_fixed`."""
    refused = _refuse(folder, data)
    if refused:
        return _staged_failed(refused)
    if _taken(join(folder, name)):
        return _staged_failed(_problem("exporter.file_exists", {"name": name}))
    return stage(folder, name, data)


def _staged_failed(problems):
    return {"ok": False, "problems": problems, "name": "", "temp": "", "final": ""}


def _published(staged):
    if not staged["ok"]:
        return _result("", staged["problems"])
    return publish(staged)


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
    staged = stage(folder, name, data)
    if not staged["ok"]:
        return _result("", staged["problems"])
    return publish(staged)


def stage(folder, name, data):
    """Writes `<name>.partial` and checks its size; the file is not published. On a failure the temporary file is removed."""
    final = join(folder, name)
    temp = final + PARTIAL
    step = ""
    error = 0
    try:
        descriptor = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_BINARY", 0), 0o644)
    except OSError as failure:
        return _staged_failed(_problem("exporter.write_failed", {"name": name, "step": "open", "error": failure.errno or 0}))
    try:
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(data)
    except OSError as failure:
        step = "write"
        error = failure.errno or 0
    if step == "" and _length(temp) != len(data):
        step = "size"
    if step != "":
        return _staged_failed(_failed_step(name, step, error, temp))
    return {"ok": True, "problems": [], "name": name, "temp": temp, "final": final}


def publish(staged):
    """Renames a staged file to its name (refused when the name has been taken since); on a failure the temporary file is removed."""
    step = ""
    error = 0
    if os.path.lexists(staged["final"]):
        step = "exists"
    else:
        try:
            os.replace(staged["temp"], staged["final"])
        except OSError as failure:
            step = "rename"
            error = failure.errno or 0
    if step != "":
        return _result("", _failed_step(staged["name"], step, error, staged["temp"]))
    return _result(staged["final"], [])


def discard(staged):
    """Removes a staged file that will not be published: [] or the `exporter.cleanup_failed` problem that names it."""
    if not staged["ok"]:
        return []
    return remove(staged["temp"])


def _failed_step(name, step, error, temp):
    failed = _problem("exporter.write_failed", {"name": name, "step": step, "error": error})
    try:
        os.remove(temp)
    except OSError as failure:
        # the first failure stays the first problem; the file that could not be removed is named, never hidden
        failed = failed + _problem("exporter.cleanup_failed", {"name": name + PARTIAL, "error": failure.errno or 0})
    return failed


def _length(path):
    try:
        return os.stat(path).st_size
    except OSError:
        return -1
