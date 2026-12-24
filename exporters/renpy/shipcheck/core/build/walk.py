"""The walk of an exported build folder (docs/exporters.md 3.1). It lists the files below `root` as normalised relative paths,
in a fixed order (names sorted in each folder by code point, depth first), and keeps only what the manifest will list: never
the manifest itself at the root, never a file that `ignore` covers, and, when `list` names a subset, only the files it
matches. A link is not followed and not listed (it is counted in a note). An entry that is no link, folder or regular file (a
FIFO, a socket, a device) is never opened: the walk stops with `exporter.file_unreadable` and its path (E25). Memory is
bounded: at most `limit` + 1 paths are held, a file that is only counted (ignored, outside the subset) is counted as it is met
and its name is never kept, and the names of one folder that the manifest will list are cut to `limit` + 1 as they come.
Reference targets are looked up as the walk goes (`targets`), so the check of a reference needs no list of every file.

Result: {"ok", "paths", "walked", "ignored", "unlisted", "found", "hits", "problems"}."""

import os

from ..formats import manifest
from . import pattern


def run(root, ignore, list, targets, limit, notes):
    found = {}
    hits = [False] * len(list)
    result = {"ok": False, "paths": [], "walked": 0, "ignored": 0, "unlisted": 0, "found": found, "hits": hits, "problems": []}
    stack = [""]
    while stack:
        folder = stack.pop()
        entries = _entries(root, folder, notes, ignore, list, targets, limit, result)
        if not entries["ok"] or entries["special"] != "":
            where = entries["special"] if entries["ok"] else (folder if folder != "" else ".")
            result["problems"] = [{"code": "exporter.file_unreadable", "path": where[:200]}]
            return result
        for name in entries["files"]:
            path = name if folder == "" else folder + "/" + name
            problem = _admit(path, limit, result)
            if problem:
                result["problems"] = [problem]
                return result
        folders = entries["folders"]
        folders.reverse()
        for name in folders:
            stack.append(name if folder == "" else folder + "/" + name)
    result["paths"].sort()
    result["ok"] = True
    return result


def _count(path, ignore, list, targets, result):
    """One file: counted, looked up as a reference target, then ignored, left out of the subset, or kept. Returns whether the
    manifest will list it (the walk then keeps its name; any other file is only counted)."""
    if path == manifest.NAME:
        result["found"][path] = True
        return False
    result["walked"] += 1
    if path in targets:
        result["found"][path] = True
    for base in ignore:
        if pattern.covers(base, path):
            result["ignored"] += 1
            return False
    if list:
        chosen = False
        for i in range(len(list)):
            if pattern.matches(list[i], path):
                result["hits"][i] = True
                chosen = True
        if not chosen:
            result["unlisted"] += 1
            return False
    return True


def _admit(path, limit, result):
    """A file the manifest will list: its path must be listable and the limit not passed. Returns the problem that stops the
    walk, none otherwise."""
    if not manifest.normalized(path) or len(path) > manifest.MAX_PATH:
        return {"code": "exporter.path_invalid", "path": path[:200]}
    result["paths"].append(path)
    if len(result["paths"]) > limit:
        return {"code": "exporter.limit_files", "limit": limit}
    return {}


def _entries(root, folder, notes, ignore, list, targets, limit, result):
    """The sorted names of the files of one folder that the manifest will list (at most `limit` + 1, the smallest by code point:
    the walk cannot go past the limit, so no more are needed), the sorted folder names, and the smallest special entry. Every
    other file is counted as it is met and its name is not kept, so a folder of a million ignored files holds none. Links are
    left out and noted."""
    base = root if folder == "" else root + "/" + folder
    room = limit + 1
    files = []
    folders = []
    special = ""
    try:
        with os.scandir(base) as scanner:
            for entry in scanner:
                name = entry.name
                relative = name if folder == "" else folder + "/" + name
                if entry.is_symlink() or entry.is_junction():
                    notes.note("exporter.link_skipped", "path", relative)
                elif entry.is_dir(follow_symlinks=False):
                    folders.append(name)
                elif entry.is_file(follow_symlinks=False):
                    if _count(relative, ignore, list, targets, result):
                        files.append(name)
                        if len(files) >= 2 * room:
                            files.sort()
                            del files[room:]
                else:
                    # Neither a link, a folder nor a regular file (a FIFO, a socket, a device): the type comes from the
                    # directory entry or a `stat`, never from opening it. Opening it to hash it could block forever, so it
                    # is only named, never read.
                    if special == "" or relative < special:
                        special = relative
    except OSError:
        return {"ok": False, "files": [], "folders": [], "special": ""}
    files.sort()
    del files[room:]
    folders.sort()
    return {"ok": True, "files": files, "folders": folders, "special": special}
