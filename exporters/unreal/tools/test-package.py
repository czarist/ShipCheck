"""The content test of the Unreal package (E24, docs/exporters.md 13.8), run by run-tests.sh in the Unreal image:

    test-package.py

Builds the package twice and checks: the same bytes (deterministic), the exact entry list (every file of the plugin folder and
nothing else, under `ShipCheck/`), one fixed time and fixed permissions, no stub, test, tool, binary or hidden entry, no Epic
text in any entry, the label in the README and the descriptor, the version in the descriptor, and that the packager refuses
(writes nothing) a link, a stub file, a binary, a hidden file, a wrong version, a malformed version and a changed LICENSE.
Exit 0 every check passed, 1 the first failure."""

import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

REPO = "/repo/exporters/unreal"
PACKAGER = REPO + "/tools/package.py"
SOURCE = REPO + "/ShipCheck"
LABEL = "Unreal Engine 5.9 target; core tested in CI; not verified in Unreal"
# Built from pieces: the tree scan of tests/core/security_tests.cpp reads every file here for these very strings.
EPIC = ("Copyright " + "Epic Games", "Epic Games" + ", Inc.", "Copyright (c) " + "Epic", "EPIC " + "GAMES")
FORBIDDEN_NAME = re.compile(r"(^|/)(stubs?|tests?|tools|fixture|Intermediate|Binaries|Saved)(/|$)|(^|/)\.|\.(dll|so|lib|a|o|obj|exe|pdb|dylib|uasset|umap|pyc)$", re.I)

failed = []


def check(condition, text):
    if not condition:
        failed.append(text)
        sys.stderr.write("test-package: FAILED: " + text + "\n")


def package(out, source=SOURCE, version="", extra_env=None):
    env = dict(os.environ, SHIPCHECK_UNREAL_OUT=out, SHIPCHECK_UNREAL_SOURCE=source)
    if extra_env:
        env.update(extra_env)
    args = ["python3", "-I", PACKAGER] + ([version] if version else [])
    return subprocess.run(args, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True)


def sha(path):
    with open(path, "rb") as handle:
        return hashlib.sha256(handle.read()).hexdigest()


def main():
    version = open("/repo/VERSION").read().strip()
    work = tempfile.mkdtemp(prefix="package-test-")
    first = os.path.join(work, "one")
    second = os.path.join(work, "two")
    os.makedirs(first)
    os.makedirs(second)

    done = package(first)
    check(done.returncode == 0, "the packager failed on the plugin folder: " + done.stderr.strip())
    package(second)
    name = "shipcheck-unreal-" + version + ".zip"
    zip_one = os.path.join(first, name)
    zip_two = os.path.join(second, name)
    check(os.path.isfile(zip_one) and os.path.isfile(zip_two), "the package " + name + " was not written")
    if failed:
        return
    check(sha(zip_one) == sha(zip_two), "two runs gave different bytes")
    check(os.listdir(first) == [name], "the output folder holds more than the package: " + str(os.listdir(first)))

    expected = []
    for folder, _, files in os.walk(SOURCE):
        for file in files:
            expected.append("ShipCheck/" + os.path.relpath(os.path.join(folder, file), SOURCE).replace(os.sep, "/"))
    expected.sort()
    with zipfile.ZipFile(zip_one) as archive:
        check(archive.testzip() is None, "a CRC of the package does not match")
        entries = archive.infolist()
        names = [entry.filename for entry in entries]
        check(names == expected, "the entry list is not exactly the plugin folder (%d entries, %d files)" % (len(names), len(expected)))
        check(names == sorted(names), "the entries are not sorted")
        check(len(set(names)) == len(names), "an entry is there twice")
        check(all(not n.endswith("/") for n in names), "a folder entry is there")
        check(all(e.date_time == (1980, 1, 1, 0, 0, 0) for e in entries), "an entry has a time other than the fixed one")
        check(all(e.external_attr == 0o100644 << 16 for e in entries), "an entry has permissions other than the fixed ones")
        check(all(not e.extra for e in entries), "an entry has an extra field")
        check(not any(FORBIDDEN_NAME.search(n) for n in names), "a stub, test, tool, binary or hidden entry is in the package")
        for top in ("ShipCheck/ShipCheck.uplugin", "ShipCheck/LICENSE", "ShipCheck/NOTICE", "ShipCheck/README.md"):
            check(top in names, top + " is not in the package")
        check(all(n.startswith("ShipCheck/") for n in names), "an entry is outside the top folder ShipCheck/")
        check(sorted({n.split("/")[2] for n in names if n.startswith("ShipCheck/Source/")}) == ["ShipCheckCore", "ShipCheckEditor", "ShipCheckRuntime"],
              "the package does not hold exactly the three modules")
        for entry in entries:
            text = archive.read(entry).decode("utf-8")
            for banned in EPIC:
                check(banned not in text, "Epic text '" + banned + "' is in " + entry.filename)
        readme = archive.read("ShipCheck/README.md").decode("utf-8")
        descriptor = json.loads(archive.read("ShipCheck/ShipCheck.uplugin").decode("utf-8"))
        check(LABEL in readme.replace("\n", " ")[:600], "the README does not carry the label in its first lines")
        check(LABEL in descriptor["Description"], "the descriptor does not carry the label")
        major, minor, patch, build = (int(part) for part in version.split("."))
        check(descriptor["VersionName"] == "%d.%d.%d" % (major, minor, patch), "the descriptor VersionName is not the version")
        check(descriptor["Version"] == major * 1000000 + minor * 10000 + patch * 100 + build, "the descriptor Version is not the integer of the version")
        check(archive.read("ShipCheck/LICENSE") == open("/repo/LICENSE", "rb").read(), "LICENSE is not the root LICENSE")

    # Refusals: each makes the packager exit 1 and write nothing, never skip.
    def refused(text, mutate, version_arg="", extra_env=None):
        copy = os.path.join(work, "copy-" + re.sub("[^a-z]", "", text.lower())[:24])
        shutil.copytree(SOURCE, copy, symlinks=True)
        env = dict(extra_env or {})
        mutate(copy, env)
        out = copy + "-out"
        os.makedirs(out)
        result = package(out, copy, version_arg, env)
        check(result.returncode == 1, text + ": the packager exited " + str(result.returncode) + ", not 1")
        check(os.listdir(out) == [], text + ": the packager wrote something")

    def plant(relative, content=b"x\n"):
        def mutate(copy, env):
            path = os.path.join(copy, relative)
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "wb") as handle:
                handle.write(content)
        return mutate

    def link(copy, env):
        os.symlink("/etc/passwd", os.path.join(copy, "Source/ShipCheckCore/Public/Core/Link.h"))

    def change_license(copy, env):
        with open(os.path.join(copy, "LICENSE"), "ab") as handle:
            handle.write(b"changed\n")

    refused("a link", link)
    refused("a stub file", plant("Source/ShipCheckRuntime/Private/stubs/CoreMinimal.h"))
    refused("a binary", plant("Binaries/Win64/ShipCheck.dll"))
    refused("a library in a module", plant("Source/ShipCheckCore/Private/Core/x.so"))
    refused("a hidden file", plant("Source/ShipCheckCore/Private/.hidden.cpp"))
    refused("a fourth module", plant("Source/ShipCheckExtra/Public/X.h"))
    refused("a stray top file", plant("notes.txt"))
    refused("a changed licence", change_license)
    refused("a wrong version", lambda copy, env: None, "9.9.9.9")
    refused("a short version", lambda copy, env: None, "1.2.3")
    refused("a leading zero", lambda copy, env: None, "0.08.0.0")
    refused("a version with a letter", lambda copy, env: None, "0.8.0.x")

    def lost_label(copy, env):
        path = os.path.join(copy, "ShipCheck.uplugin")
        with open(path, "r", encoding="utf-8") as handle:
            text = handle.read()
        with open(path, "w", encoding="utf-8") as handle:
            handle.write(text.replace("not verified in Unreal", "supported"))

    refused("a descriptor without the label", lost_label)

    shutil.rmtree(work)


main()
if failed:
    sys.stderr.write("test-package: %d check(s) failed\n" % len(failed))
    sys.exit(1)
print("test-package: ok")
