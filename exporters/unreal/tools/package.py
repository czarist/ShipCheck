"""The Unreal plugin package (E24): `make -C exporters package-unreal`, run in the pinned Unreal image (the Python of the
base image, run with -I so nothing of the current folder is imported).

    package.py [version]

Writes /dist/shipcheck-unreal-<version>.zip from /repo/exporters/unreal/ShipCheck only: the plugin source (the descriptor, the
three modules, the licence files and the README), with the top folder `ShipCheck/` to unzip into a project's `Plugins/`.
No binaries, stubs, tests or tools. The version is the argument or, without one, /repo/VERSION; the plugin must already carry
it (`make version` writes Core/Version.h and the descriptor), else the script refuses and writes nothing.

Deterministic: entries sorted by name, one fixed time, fixed permissions, no extra fields, the same compression level; the
same tree gives the same bytes. The packager refuses a link, a hidden file, a file kind or place the package does not hold
(never skips it), and a file that is not UTF-8 text.
"""

import json
import os
import re
import stat
import sys
import zipfile

SOURCE = os.environ.get("SHIPCHECK_UNREAL_SOURCE", "/repo/exporters/unreal/ShipCheck")
ROOT_LICENSE = "/repo/LICENSE"
VERSION_FILE = "/repo/VERSION"
OUT = os.environ.get("SHIPCHECK_UNREAL_OUT", "/dist")
LABEL = "Unreal Engine 5.9 target; core tested in CI; not verified in Unreal"
BANNED = ("stubs", "tests", "tools", "Intermediate", "Binaries", "Saved", "fixture")
MODULES = ("ShipCheckCore", "ShipCheckRuntime", "ShipCheckEditor")
TOP_FILES = ("ShipCheck.uplugin", "LICENSE", "NOTICE", "README.md")
IDENTITY = {}
FIXED_TIME = (1980, 1, 1, 0, 0, 0)
VERSION_RE = re.compile(r"^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")


def refuse(text):
    sys.stderr.write("package-unreal: " + text + "\n")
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
    if any(part.lower() in [banned.lower() for banned in BANNED] for part in parts):
        return False
    if len(parts) == 1:
        return parts[0] in TOP_FILES
    if parts[0] != "Source" or len(parts) < 3 or parts[1] not in MODULES:
        return False
    if len(parts) == 3:
        return parts[2] == parts[1] + ".Build.cs"
    return parts[2] in ("Public", "Private") and (parts[-1].endswith(".h") or parts[-1].endswith(".cpp"))


def collect():
    found = []
    IDENTITY.clear()
    for folder, names, files in os.walk(SOURCE, followlinks=False):
        for name in list(names) + list(files):
            path = os.path.join(folder, name)
            relative = os.path.relpath(path, SOURCE).replace(os.sep, "/")
            if name.startswith("."):
                refuse("a hidden file is not shipped: " + relative)
            mode = os.lstat(path).st_mode
            if stat.S_ISLNK(mode):
                refuse("a link is not shipped: " + relative)
            if stat.S_ISDIR(mode):
                continue
            if not stat.S_ISREG(mode):
                refuse("not a regular file: " + relative)
            if not allowed(relative):
                refuse("a file that is not shipped: " + relative)
            IDENTITY[relative] = (os.lstat(path).st_ino, os.lstat(path).st_size)
            found.append(relative)
    found.sort()
    for needed in TOP_FILES:
        if needed not in found:
            refuse("the plugin folder has no " + needed)
    return found


def check_version(version, files):
    match = VERSION_RE.match(version)
    if not match:
        refuse("'" + version + "' is not MAJOR.MINOR.PATCH.BUILD")
    major, minor, patch, build = (int(part) for part in match.groups())
    if max(minor, patch, build) > 99:
        refuse("'" + version + "': a part above 99 does not fit the descriptor's integer version")
    header = read_text(SOURCE + "/Source/ShipCheckCore/Public/Core/Version.h")
    if 'Value = "' + version + '";' not in header:
        refuse("Core/Version.h does not say " + version + "; run make version at the repository root")
    descriptor = json.loads(read_text(SOURCE + "/ShipCheck.uplugin"))
    if descriptor.get("VersionName") != "%d.%d.%d" % (major, minor, patch):
        refuse("ShipCheck.uplugin VersionName is not %d.%d.%d; run make version" % (major, minor, patch))
    if descriptor.get("Version") != major * 1000000 + minor * 10000 + patch * 100 + build:
        refuse("ShipCheck.uplugin Version is not the integer of " + version + "; run make version")
    if LABEL not in descriptor.get("Description", ""):
        refuse("the descriptor does not carry the label: " + LABEL)
    if LABEL not in read_text(SOURCE + "/README.md").replace("\n", " ")[:600]:
        refuse("the README does not carry the label in its first lines: " + LABEL)
    if read_text(SOURCE + "/LICENSE") != read_text(ROOT_LICENSE):
        refuse("LICENSE differs from the root LICENSE")


def read_file(relative):
    """The bytes of a collected file, opened without following a link and checked again: a regular file with the inode and
    size that the first look saw (a file swapped for a link or changed in between is refused)."""
    path = os.path.join(SOURCE, relative)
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
        return data
    finally:
        os.close(descriptor)


def main():
    version = sys.argv[1] if len(sys.argv) > 1 else ""
    if not version:
        version = read_text(VERSION_FILE).strip()
    files = collect()
    check_version(version, files)
    target = os.path.join(OUT, "shipcheck-unreal-" + version + ".zip")
    partial = target + ".partial"
    try:
        with zipfile.ZipFile(partial, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
            for relative in files:
                data = read_file(relative)
                entry = zipfile.ZipInfo("ShipCheck/" + relative, FIXED_TIME)
                entry.compress_type = zipfile.ZIP_DEFLATED
                entry.create_system = 3
                entry.external_attr = 0o100644 << 16
                archive.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
        os.replace(partial, target)
    except BaseException:
        # A refusal (SystemExit) or a failed write: no half-written package is left behind.
        if os.path.lexists(partial):
            os.remove(partial)
        raise
    print("package-unreal: wrote %s (%d bytes, %d files)" % (target, os.path.getsize(target), len(files)))


main()
