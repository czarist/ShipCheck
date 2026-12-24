"""The checks of level 5 for the Ren'Py fixture (E30), on the interpreter of the SDK (plain asserts):

    level5_check.py package <built folder>
    level5_check.py guard <built folder with the plugin> <blocked log> <blocked out> <open log> <open out>

`package`: the built package of the default distribution holds no file of the plugin, says the engine version in
`game/script_version.txt`, and the manifest written into it lists every other file once, in order, with the size and the SHA-256
that this script computes by its own walk (it shares no code with the plugin), and no path of the machine.
`guard`: from the package that holds the plugin (so `config.developer` is false there), a capture with no opt-in said
`exporter.release_blocked` and left the folder empty, and the same capture with `release_capture` set wrote an audio cue file in
which the real sound reached the engine's callback (`door_open`)."""

import hashlib
import json
import os
import sys

failed = []


def check(condition, text):
    if not condition:
        failed.append(text)
        sys.stderr.write("level5_check: FAILED: " + text + "\n")


def read(path):
    with open(path, encoding="utf-8", errors="replace", newline="") as stream:
        return stream.read()


def walk(root):
    found = {}
    for base, folders, files in os.walk(root, followlinks=False):
        for name in files:
            path = os.path.join(base, name)
            relative = os.path.relpath(path, root).replace(os.sep, "/")
            found[relative] = path
    return found


def package(built):
    files = walk(built)
    check(not [name for name in files if name.startswith("game/shipcheck/")], "the default distribution holds a file of the plugin")
    check(not os.path.exists(built + "/game/shipcheck"), "the default distribution holds the plugin's folder")
    check(read(built + "/game/script_version.txt").strip() == "(8, 6, 2)", "game/script_version.txt does not say the engine version")
    check("game/audio/door.wav" in files and "game/script.rpyc" in files and "game/shipcheck_fixture.rpyc" in files, "the game's own files are in the package")
    manifest = json.loads(read(built + "/shipcheck.manifest.json"))
    check(manifest["build"] == {"name": "StarfallFixture", "version": "0.3.1", "platform": "linux-x64"}, "the build labels")
    listed = [entry["path"] for entry in manifest["files"]]
    expected = sorted(name for name in files if name != "shipcheck.manifest.json")
    check(listed == expected, "the manifest does not list every file once, in order (%d listed, %d in the package)" % (len(listed), len(expected)))
    wrong = 0
    for entry in manifest["files"]:
        path = files.get(entry["path"])
        if path is None:
            wrong += 1
            continue
        with open(path, "rb") as stream:
            data = stream.read()
        if entry["size"] != len(data) or entry["sha256"] != hashlib.sha256(data).hexdigest():
            wrong += 1
    check(wrong == 0, "%d manifest entries differ from an independent size and SHA-256" % wrong)
    groups = {entry["path"]: entry.get("group") for entry in manifest["files"]}
    check(groups.get("game/audio/door.wav") == "audio", "the rule for game/audio")
    text = json.dumps(manifest)
    check("/tmp" not in text and "/repo" not in text, "the manifest holds a path of the machine")
    print("level5_check: package ok (%d files listed)" % len(listed))


def guard(built, blocked_log, blocked_out, open_log, open_out):
    check(os.path.isdir(built + "/game/shipcheck"), "the package for the guard test holds the plugin")
    check("exporter.release_blocked" in read(blocked_log), "a capture with no opt-in is not refused with exporter.release_blocked")
    check(os.listdir(blocked_out) == [], "a refused capture left files: " + repr(os.listdir(blocked_out)))
    check("exporter.release_blocked" not in read(open_log), "the opted-in capture was refused")
    names = sorted(os.listdir(open_out))
    check(names == ["session-001.audio-cues.json"], "the opted-in capture wrote " + repr(names))
    if names:
        text = read(open_out + "/" + names[0])
        check(json.loads(text).get("format") == "shipcheck.audio-cues", "the opted-in file is not an audio cue file")
        check("door_open" in text, "the real sound did not reach the engine's callback in the built package")
    print("level5_check: guard ok")


if sys.argv[1] == "package":
    package(sys.argv[2])
elif sys.argv[1] == "guard":
    guard(*sys.argv[2:7])
else:
    failed.append("unknown mode")
sys.exit(1 if failed else 0)
