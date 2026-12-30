"""The Ren'Py plugin package (E30, docs/exporters.md 14.10): `make -C exporters package-renpy`, run in the pinned Python image of the
lane (CPython 3.12.8, run with -I so nothing of the current folder is imported).

    package.py [version]

Writes /dist/shipcheck-renpy-<version>.zip from /repo/exporters/renpy/shipcheck only: the plugin source (`__init__.py`, `core/`, the
seam files `engine.py host.py manifest_command.py runtime.py settings.py ui.py uiwalk.py watchdog.py wire.py` and `seam.rpy` and `ui.rpy`),
with the top folder `shipcheck/` to unzip into a project's `game/`, and beside the source the repository LICENSE and the plugin
README, both as `shipcheck/LICENSE` and `shipcheck/README.md`. No tests, tools, fixture, stub, compiled file or Ren'Py file (the
engine is never copied into a package: docs/exporters.md 14.8). The version is the argument or, without one, /repo/VERSION; the
plugin must already carry it (`make version` writes core/version.py), else the script refuses and writes nothing.

Deterministic: entries sorted by name, one fixed time, fixed permissions, no extra fields, the same compression level; the same tree
gives the same bytes. The packager refuses a link, a hidden file, a file kind or place the package does not hold (never skips it),
and a file that is not UTF-8 text. A refusal leaves no partial file behind, and a run removes only the staging file it made.
"""

import os
import re
import stat
import sys
import tempfile
import zipfile

SOURCE = os.environ.get("SHIPCHECK_RENPY_SOURCE", "/repo/exporters/renpy")
ROOT_LICENSE = os.environ.get("SHIPCHECK_RENPY_LICENSE", "/repo/LICENSE")
VERSION_FILE = os.environ.get("SHIPCHECK_RENPY_VERSION_FILE", "/repo/VERSION")
OUT = os.environ.get("SHIPCHECK_RENPY_OUT", "/dist")
LABEL = "Ren'Py 8.6.2 tested in CI on Linux x86_64 (headless); Windows, macOS, a real GPU or audio device and other versions not tested"
PLUGIN = "shipcheck"
# The files of the plugin folder that are not under core/: the seam. Nothing else may sit there.
SEAM = ("__init__.py", "engine.py", "host.py", "manifest_command.py", "runtime.py", "seam.rpy", "settings.py", "ui.py", "ui.rpy", "uiwalk.py", "watchdog.py", "wire.py")
BANNED = ("tests", "tools", "fixture-project", "fixture", "stubs", "__pycache__", "renpy", "cache", "saves")
IDENTITY = {}
FIXED_TIME = (1980, 1, 1, 0, 0, 0)
VERSION_RE = re.compile(r"^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")


def refuse(text):
    sys.stderr.write("package-renpy: " + text + "\n")
    sys.exit(1)


def read_text(path):
    try:
        with open(path, "rb") as handle:
            return handle.read().decode("utf-8")
    except (OSError, UnicodeDecodeError):
        refuse(path + " is missing or is not UTF-8 text")


def allowed(relative):
    """True when `relative` (a path below the plugin folder, with /) is a place and kind of file the package holds."""
    parts = relative.split("/")
    if any(part.lower() in BANNED for part in parts[:-1]):
        return False
    if len(parts) == 1:
        return parts[0] in SEAM
    return parts[0] == "core" and parts[-1].endswith(".py")


def collect():
    """The files of the plugin folder as paths below it, sorted; refuses what must not ship."""
    found = []
    IDENTITY.clear()
    folder = SOURCE + "/" + PLUGIN
    if not os.path.isdir(folder) or os.path.islink(folder):
        refuse("the plugin folder " + folder + " is missing or is a link")
    for base, names, files in os.walk(folder, followlinks=False):
        for name in list(names) + list(files):
            path = os.path.join(base, name)
            relative = os.path.relpath(path, folder).replace(os.sep, "/")
            if name.startswith("."):
                refuse("a hidden file is not shipped: " + relative)
            mode = os.lstat(path).st_mode
            if stat.S_ISLNK(mode):
                refuse("a link is not shipped: " + relative)
            if stat.S_ISDIR(mode):
                if name.lower() in BANNED:
                    refuse("a folder that is not shipped: " + relative)
                continue
            if not stat.S_ISREG(mode):
                refuse("not a regular file: " + relative)
            if not allowed(relative):
                refuse("a file that is not shipped: " + relative)
            info = os.lstat(path)
            IDENTITY[relative] = (info.st_ino, info.st_size)
            found.append(relative)
    found.sort()
    for needed in SEAM:
        if needed not in found:
            refuse("the plugin folder has no " + needed)
    if not [name for name in found if name.startswith("core/")]:
        refuse("the plugin folder has no core/")
    return found


def check_version(version):
    if not VERSION_RE.match(version):
        refuse("'" + version + "' is not MAJOR.MINOR.PATCH.BUILD")
    module = read_text(SOURCE + "/" + PLUGIN + "/core/version.py")
    if 'VERSION = "' + version + '"' not in module:
        refuse("core/version.py does not say " + version + "; run make version at the repository root")
    readme = read_text(SOURCE + "/README.md")
    if LABEL not in readme.replace("\n", " ")[:1200]:
        refuse("the README does not carry the label in its first lines: " + LABEL)
    if read_text(ROOT_LICENSE) == "":
        refuse("the root LICENSE is empty")


def read_file(relative):
    """The bytes of a collected file, opened without following a link and checked again: a regular file with the inode and
    size that the first look saw (a file swapped for a link or changed in between is refused)."""
    path = os.path.join(SOURCE, PLUGIN, relative)
    try:
        descriptor = os.open(path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))
    except OSError:
        refuse("cannot open without following a link: " + relative)
    try:
        info = os.fstat(descriptor)
        if not stat.S_ISREG(info.st_mode) or (info.st_ino, info.st_size) != IDENTITY.get(relative):
            refuse("the file changed while it was read: " + relative)
        with os.fdopen(descriptor, "rb", closefd=False) as handle:
            data = handle.read()
        if len(data) != info.st_size:
            refuse("the file changed while it was read: " + relative)
        try:
            data.decode("utf-8")
        except UnicodeDecodeError:
            refuse("not UTF-8 text: " + relative)
        return data
    finally:
        os.close(descriptor)


def entries(files):
    """(name in the zip, bytes) in the order of the names: the plugin's files, the LICENSE and the README beside them."""
    found = [(PLUGIN + "/" + relative, read_file(relative)) for relative in files]
    found.append((PLUGIN + "/LICENSE", read_text(ROOT_LICENSE).encode("utf-8")))
    found.append((PLUGIN + "/README.md", read_text(SOURCE + "/README.md").encode("utf-8")))
    found.sort(key=lambda item: item[0])
    return found


def main():
    version = sys.argv[1] if len(sys.argv) > 1 else ""
    if not version:
        version = read_text(VERSION_FILE).strip()
    files = collect()
    check_version(version)
    target = os.path.join(OUT, "shipcheck-renpy-" + version + ".zip")
    # Every run stages into a file of its own (unique name, same folder so the rename is atomic): two runs building the same version
    # into the same folder never publish or remove each other's half-written file.
    handle, partial = tempfile.mkstemp(prefix="shipcheck-renpy-", suffix=".partial", dir=OUT)
    os.close(handle)
    try:
        found = entries(files)
        with zipfile.ZipFile(partial, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
            for name, data in found:
                entry = zipfile.ZipInfo(name, FIXED_TIME)
                entry.compress_type = zipfile.ZIP_DEFLATED
                entry.create_system = 3
                entry.external_attr = 0o100644 << 16
                archive.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
        os.chmod(partial, 0o644)
        os.replace(partial, target)
    except BaseException:
        # A refusal (SystemExit) or a failed write: no half-written package is left behind.
        if os.path.lexists(partial):
            os.remove(partial)
        raise
    print("package-renpy: wrote %s (%d bytes, %d files)" % (target, os.path.getsize(target), len(found)))


main()
