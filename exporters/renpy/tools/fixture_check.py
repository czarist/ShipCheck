"""The checks of the Ren'Py fixture's output (E30, docs/exporters.md 14.9), run by tools/fixture.sh on the interpreter inside the SDK
(plain asserts: the SDK's standard library has no `unittest`):

    fixture_check.py <fixture output folder> <repo exporters folder>

  - the sessions ran as scripted: both real sounds reached the engine's audio callback, nothing was dropped or counted;
  - the audio cue file and the session stability file are the section 8.2 bytes of the broken samples (the conformance
    `*.expected.json`), byte for byte, once the exporter's signature line and the engine label, which the sample does not have, are
    removed (those two strings are checked exactly: the signature is `shipcheck-renpy <VERSION>`, the engine `Ren'Py 8.6.2.<build>`);
  - the manifest is the Starfall sample as parsed content (a manifest is compared as content, not bytes);
  - the UI files are what the expectations count, and the colours and boxes behind the derived findings are read from the files;
  - the non-UI expectations are the Godot 4.8 fixture's, entry for entry (docs/exporters.md 14.9: where the scripted data are the same);
  - no file holds a path of the machine, a float, a carriage return or the wall clock's date.
Exit 0 every check passed; 1 the first failure, with its text."""

import json
import os
import re
import sys

OUT = sys.argv[1]
REPO = sys.argv[2]
failed = []


def check(condition, text):
    if not condition:
        failed.append(text)
        sys.stderr.write("fixture_check: FAILED: " + text + "\n")


def read(path):
    with open(path, encoding="utf-8", newline="") as stream:
        return stream.read()


def load(path):
    return json.loads(read(path))


def version():
    return read(REPO + "/../VERSION").strip()


def sessions_note():
    return read(os.environ.get("FIXTURE_SESSIONS_NOTE", "/tmp/fixture-work/sessions.txt"))


# --- the sessions ran as scripted ---------------------------------------------------------------------------------------------
note = sessions_note()
check(note.count("reached=True") == 2 and "reached=False" not in note, "both real sounds must reach the engine's audio callback: " + note)
check("audio start problems=[]" in note and "stability start problems=[]" in note, "a session did not start")
check("audio stop state=stopped files=1 ignored=0 notes=[] real=2" in note, "the audio session did not end clean: " + note)
check("stability stop state=stopped files=1 ignored=0 notes=[]" in note, "the stability session did not end clean: " + note)

ui_log = read(os.environ.get("FIXTURE_UI_LOG", "/tmp/fixture-work/ui.txt.log"))
check("exporter.background_unknown: 1 element(s) were left out" in ui_log, "the caption over a Frame must be counted as background_unknown")
check('exporter.element_unmarked: 1 node(s) of the class "Frame"' in ui_log, "the Frame must be counted as unmarked")

# --- the six-format samples, byte for byte -----------------------------------------------------------------------------------------
SIGNATURE = '"x-exporter": "shipcheck-renpy ' + version() + '",\n'
ENGINE = re.compile(r', "engine": "Ren\'Py 8\.6\.2\.[0-9]+"')


def as_sample(path):
    text = read(path)
    check(text.count(SIGNATURE) == 1, path + " has not exactly one signature line of this version")
    text = text.replace(SIGNATURE, "", 1)
    found = ENGINE.findall(text)
    check(len(found) == 1, path + " has not exactly one engine label of Ren'Py 8.6.2: " + repr(found))
    return ENGINE.sub("", text, count=1)


for folder, name, sample in [
    ("audio_cues", "session-001.audio-cues.json", "audio-cues/broken.expected.json"),
    ("session_stability", "session-001.session-stability.json", "session-stability/broken.expected.json"),
]:
    check(as_sample(OUT + "/" + folder + "/" + name) == read(REPO + "/conformance/" + sample), folder + " is not the bytes of " + sample)

# --- the manifest, as parsed content ------------------------------------------------------------------------------------------------
manifest = load(OUT + "/build_integrity/shipcheck.manifest.json")
check(manifest.pop("x-exporter", None) == "shipcheck-renpy " + version(), "the manifest signature")
sample = load(REPO + "/conformance/manifest/starfall.expected.json")
sample.pop("x-exporter", None)
sample["files"] = sorted(sample["files"], key=lambda entry: entry["path"])
check(manifest == sample, "the manifest is not the Starfall sample as content")

# --- the UI files ------------------------------------------------------------------------------------------------------------
expectations = load(OUT + "/expectations.json")
godot = load(REPO + "/godot/fixture-project/expectations.json")
contrast = load(OUT + "/ui_contrast/fixture-001.ui-contrast.json")
layout = load(OUT + "/layout_stress/fixture-001.layout-stress.json")
facts = expectations["modules"]["ui_contrast"]["file"]
elements = sum(len(screen["elements"]) for screen in contrast["screens"])
check(len(contrast["screens"]) == facts["screens"] and elements == facts["elements"], "the contrast file does not hold what the expectations count")
by_id = {element["id"]: element for screen in contrast["screens"] for element in screen["elements"]}
check(by_id["hint"]["fg"] == "#707070" and by_id["hint"]["bg"] == "#202020" and by_id["hint"]["sizePx"] == 20, "the hint text")
check(by_id["hp"]["fg"] == "#c0c0c0" and by_id["hp"]["bg"] == "#ffffff" and by_id["hp"]["sizePx"] == 28, "the hp text")
check("caption" not in by_id, "the caption over a Frame must be left out, not guessed")
facts = expectations["modules"]["layout_stress"]["file"]
check(len(layout["layouts"]) == facts["layouts"] and sum(len(item["elements"]) for item in layout["layouts"]) == facts["elements"], "the layout file does not hold what the expectations count")
boxes = {(item["screen"], element["id"]): element for item in layout["layouts"] for element in item["elements"]}
check(all(item["viewport"] == {"width": 1280, "height": 720} for item in layout["layouts"]), "every layout is at the virtual size")
quit_button = boxes[("menu", "quit_button")]
check((quit_button["x"], quit_button["w"], quit_button["interactive"]) == (1240, 80, True), "the quit button box")
quit_text = boxes[("menu", "quit")]
# 1240 + 47 > 1280: 40 of the text's 47 pixels are inside, which is the 148 permille of the expectations (floor(1000 * (47 - 40) / 47 in the area))
inside = (1280 - quit_text["x"]) * quit_text["h"]
area = quit_text["w"] * quit_text["h"]
check(1000 * (area - inside) // area == 148, "the quit text is not outside by 148 permille: " + repr(quit_text))
load_box = boxes[("menu", "load_button")]
options_box = boxes[("menu", "options_button")]
overlap = (min(load_box["x"] + load_box["w"], options_box["x"] + options_box["w"]) - max(load_box["x"], options_box["x"])) * (
    min(load_box["y"] + load_box["h"], options_box["y"] + options_box["h"]) - max(load_box["y"], options_box["y"]))
check(overlap == 3000 and 1000 * overlap // (load_box["w"] * load_box["h"]) == 468, "the Load and Options overlap")
mute = boxes[("menu", "mute_button")]
check((mute["w"], mute["h"]) == (16, 16), "the mute button is 16 by 16")

# --- the expectations ---------------------------------------------------------------------------------------------------------------
check(sorted(expectations["modules"]) == ["audio_cues", "build_integrity", "layout_stress", "session_stability", "ui_contrast"], "the modules the seam feeds")
check(sorted(expectations["notFed"]) == ["input_sequence", "performance_budget"], "the two formats left out are named")
for name in ["build_integrity", "session_stability", "audio_cues"]:
    check(expectations["modules"][name] == godot["modules"][name], name + " expectations are not the Godot 4.8 fixture's")
for name, entry in expectations["modules"].items():
    for member in entry["files"]:
        check(os.path.isfile(OUT + "/" + entry["folder"] + "/" + member), name + " lacks its file " + member)

# --- what no file may hold -----------------------------------------------------------------------------------------------------------
for base, folders, files in os.walk(OUT):
    for name in files:
        path = os.path.join(base, name)
        if not name.endswith(".json") or path.endswith("expectations.json") or "Starfall_Data" in path:
            continue
        text = read(path)
        check("/tmp" not in text and "/repo" not in text and "/home" not in text, path + " holds a path of the machine")
        check("\r" not in text, path + " holds a carriage return")
        check(re.search(r"[0-9]\.[0-9]+[,\]\}]", text) is None, path + " holds a float")
        check(re.search(r"20[0-9][0-9]-[0-9][0-9]-[0-9][0-9]", text) is None, path + " holds a date")

if failed:
    sys.exit(1)
print("fixture_check: ok")
