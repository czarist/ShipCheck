"""Sample builds (task X3, stage 1): `make samples`.

Generates, byte for byte, the sample builds of docs/manifest.md section 8 (and the hostile manifests of section 7
that are practical to ship) as folders and as zips, into a directory: the volume `samples` of the `infra-samples`
service. Nothing is committed as a binary; the bytes come from this script, so the line-ending normalisation of
DECISIONS.md #20 can never change a size or a hash.

    samples.py generate DIR    write DIR/folders/<name>/..., DIR/zips/<name>.zip and DIR/samples.json, then verify them
    samples.py verify DIR      read DIR back and compare it, byte for byte, with what generate writes
    samples.py list            the names, one per line

The sizes and hashes of section 8.1 are written down here once (DOC_FILES) and checked at every run against the bytes
this script builds; infra/tests/test_samples.py checks the same table, the manifest of 8.2 and the other documents
of section 8 against docs/manifest.md itself, so the document stays the source of truth.

Deterministic: zip entries are sorted, carry the fixed time 1980-01-01 00:00:00, the Unix system code, mode 0644
(0777 symbolic link) and no extra field; only the one big manifest is compressed (level 9), so the other zips do not
depend on the zlib in use. Folders get mode 0755/0644 and the fixed modification time 1980-01-01. A symbolic link
is created only for the fixture that is one; it is never followed here, and never by the ingestion.
Standard library only, Python 3.15.
"""
import hashlib
import json
import os
import shutil
import sys
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

MANIFEST_NAME = "shipcheck.manifest.json"
EPOCH = 315532800  # 1980-01-01 00:00:00 UTC, the earliest time a zip can carry
ZIP_TIME = (1980, 1, 1, 0, 0, 0)
NAME_MAX = 255  # bytes in one segment of a path on the file systems this runs on
OWN = ("folders", "zips", "samples.json")  # what `generate` replaces in DIR, and nothing else
PREFIX = "build_integrity."

# docs/manifest.md 8.1: path, the text (one LF follows it), size, SHA-256. Checked against the bytes at every run.
DOC_FILES = (
    ("Starfall.exe", "MZ-starfall-executable", 23, "2469bb32f0449b38429805909e7273b2399e07f27c398118b0f48098b3fae55a"),
    ("Starfall_Data/level0", "level0 needs textures/hero.png audio/theme.ogg audio/sfx_jump.ogg shaders/lit.shader", 85,
     "fa53bfe3646e3e5331ed560de957462bbcec421d1d8e517cea605927923f2a92"),
    ("Starfall_Data/textures/hero.png", "PNG-hero-sprite-v1", 19, "996ffda7de17b52c9f705d97ab4e004da05eadb93ccba3aee0dad88b73a674aa"),
    ("Starfall_Data/audio/theme.ogg", "OGG-theme-music", 16, "c187df78f9803ba5d7cd8133fc350d314be83310023cf8399bc68501ffffa489"),
    ("Starfall_Data/audio/sfx_jump.ogg", "OGG-jump", 9, "779b0dd460595497265355fcdce3019c8e53f2ca2a263e5253361c652eff39a8"),
    ("Starfall_Data/shaders/lit.shader", "shader-lit", 11, "67d572fff8688ccf444dcbd8fc94a657265cbcab7b2c35bf892a424783013822"),
    ("Starfall_Data/credits.txt", "Thanks for playing", 19, "f8eb9e1523c17fef0ed3aabeb7e65932a4dad64996bbcce1becc9f4966f2a604"),
)
# docs/manifest.md 8.4: the changed files of the broken build, and the hash its manifest check reports for lit.shader.
BROKEN_LIT_SIZE = 11
BROKEN_LIT_SHA256 = "2459ed657d35665a521b7ef924704a3fa03c46fb6b960f33a804a382f511ac09"
BROKEN_HERO_SIZE = 9

# docs/manifest.md 8.2, exactly (one LF follows it in the file).
MANIFEST_8_2 = """{
  "format": "shipcheck.manifest",
  "formatVersion": 1,
  "build": { "name": "Starfall", "version": "0.3.1", "platform": "windows-x64" },
  "unexpected": { "report": true, "ignore": ["Starfall_Data/Logs"] },
  "files": [
    { "path": "Starfall.exe", "size": 23, "sha256": "2469bb32f0449b38429805909e7273b2399e07f27c398118b0f48098b3fae55a", "group": "executable", "critical": true },
    { "path": "Starfall_Data/level0", "size": 85, "sha256": "fa53bfe3646e3e5331ed560de957462bbcec421d1d8e517cea605927923f2a92", "group": "data",
      "references": ["Starfall_Data/textures/hero.png", "Starfall_Data/audio/theme.ogg", "Starfall_Data/audio/sfx_jump.ogg", "Starfall_Data/shaders/lit.shader"] },
    { "path": "Starfall_Data/textures/hero.png", "size": 19, "sha256": "996ffda7de17b52c9f705d97ab4e004da05eadb93ccba3aee0dad88b73a674aa", "group": "graphics" },
    { "path": "Starfall_Data/audio/theme.ogg", "size": 16, "sha256": "c187df78f9803ba5d7cd8133fc350d314be83310023cf8399bc68501ffffa489", "group": "audio" },
    { "path": "Starfall_Data/audio/sfx_jump.ogg", "size": 9, "sha256": "779b0dd460595497265355fcdce3019c8e53f2ca2a263e5253361c652eff39a8", "group": "audio" },
    { "path": "Starfall_Data/shaders/lit.shader", "size": 11, "sha256": "67d572fff8688ccf444dcbd8fc94a657265cbcab7b2c35bf892a424783013822", "group": "shaders" },
    { "path": "Starfall_Data/credits.txt", "size": 19, "sha256": "f8eb9e1523c17fef0ed3aabeb7e65932a4dad64996bbcce1becc9f4966f2a604", "group": "data", "required": false }
  ]
}"""

# docs/manifest.md 8.6: the manifest that is not valid (three findings), the cut-off one and the unsupported version.
MANIFEST_INVALID = """{ "format": "shipcheck.manifest", "formatVersion": 1,
  "files": [ { "path": "Starfall.exe", "size": "23" }, { "path": "../etc/passwd" }, { "path": "a.txt", "sise": 1 } ] }"""
MANIFEST_SYNTAX = '{ "format": '
MANIFEST_VERSION_2 = '{ "format": "shipcheck.manifest", "formatVersion": 2, "files": [ { "path": 1 } ] }'
# Not spelled out in the document ("the same text with CRLF line ends, the error on the third line"): this script's text.
MANIFEST_SYNTAX_CRLF = '{\r\n  "format": "shipcheck.manifest",\r\n  "formatVersion": ,\r\n  "files": []\r\n}'
MINIMAL = '{ "format": "shipcheck.manifest", "formatVersion": 1, "files": [] }'


@dataclass(frozen=True)
class Link:
    """A symbolic link to `target` (an entry of a tree that is one, never followed)."""
    target: str


@dataclass
class Sample:
    name: str
    section: str
    description: str
    tree: dict
    folder: bool = True
    zip: bool = True
    deflate: bool = False
    hostile: bool = False
    expected: dict = field(default_factory=dict)
    module: str = "build_integrity"  # the module the sample is for; the Build Integrity smoke runs only its own


def lf(text):
    return text.encode("utf-8") + b"\n"


# --- docs/input-sequence.md section 8: the recordings of the Input Sequence module (task X8) ----------------------------
IS_SUFFIX = ".input-sequence.json"
IS_PREFIX = "input_sequence."
# 8.2, the table of the three generated sessions: profile -> (label, dzx, dzy, xpos, xneg, ypos, yneg, lat, blat, unanswered).
IS_PROFILES = {
    "complete": ("calibrated", 100, 100, 1000, 1000, 1000, 1000, 32000, 32000, ()),
    "a": ("aggressive dead zone", 200, 100, 1000, 800, 700, 700, 32000, 32000, ()),
    "b": ("zero dead zone, laggy button", 0, 0, 1000, 1000, 1000, 1000, 32000, 130000, (2, 5)),
}
# 8.2, the size, SHA-256 and rows (events, applied) of each file, and 8.3/8.4 the span in milliseconds: checked at every run.
IS_DOC_FILES = {
    "complete": (9050, "983e22d3f60c4d927a051187e50fc361ce53b33efcd1fb4d55a186edc6683592", 228, 180, 67732),
    "a": (7480, "4aa208395bc8d93696f55552ddfc7c600599c82383b48a7d2791086f26c7c786", 196, 140, 58132),
    "b": (9952, "285894eb7b12b61654212bf0540c8ef42a69a0c60e76597f6c6579d8aa96350c", 228, 224, 67830),
}
IS_HEADER = ('{\n"format": "shipcheck.input-sequence",\n"formatVersion": 1,\n'
             '"recording": { "name": "Racer calibration", "profile": "%s" },\n'
             '"devices": [ { "id": "pad", "kind": "gamepad", "controls": [\n'
             '{ "name": "left_x", "type": "axis", "stick": "left" },\n'
             '{ "name": "left_y", "type": "axis", "stick": "left" },\n'
             '{ "name": "trigger_r", "type": "trigger" },\n'
             '{ "name": "button_a", "type": "button" } ] } ],\n"events": [\n')
# 8.1: the smallest useful recording (a keyboard key answered 32 ms later), the file ends with one LF.
IS_SMALLEST = ('{ "format": "shipcheck.input-sequence", "formatVersion": 1,\n'
               '  "devices": [ { "id": "kb", "kind": "keyboard", "controls": [ { "name": "space", "type": "button" } ] } ],\n'
               '  "events":  [ [1000000,0,0,0], [1500000,0,0,1], [1700000,0,0,0] ],\n'
               '  "applied": [ [1000000,0,0,0], [1532000,0,0,1], [1732000,0,0,0] ] }')
# 8.6: H and D, and the documents built from them.
IS_H = '"format":"shipcheck.input-sequence","formatVersion":1'
IS_D = '"devices":[{"id":"pad","kind":"gamepad","controls":[{"name":"left_x","type":"axis"},{"name":"a","type":"button"}]}]'
IS_EMPTY = "{" + IS_H + "," + IS_D + ',"events":[]}'
IS_CUT = '{ "format": '


def is_fmt(permille):
    """8.2 fmt(p): the permille as a decimal with up to three digits and no trailing zero."""
    sign = "-" if permille < 0 else ""
    whole, fraction = divmod(abs(permille), 1000)
    return f"{sign}{whole}" + (("." + f"{fraction:03d}".rstrip("0")) if fraction else "")


def is_session(profile):
    """The text of one generated session of 8.2 and its facts (events, applied, span in ms); the pseudo code of the document, line by line."""
    label, dzx, dzy, xpos, xneg, ypos, yneg, lat, blat, unanswered = IS_PROFILES[profile]
    levels = [5, 10, 15, 20, 25, 30, 35, 40, 45, 50] + list(range(75, 1001, 25))
    events, applied, last = [], [], {}

    def answer(p, dz):
        return 0 if abs(p) <= dz else (1 if p > 0 else -1) * ((abs(p) - dz) * 1000 // (1000 - dz))

    def emit(stream, t, c, p):
        if stream is applied:
            if last.get(c) == p:
                return
            last[c] = p
        stream.append((t, c, p))

    t0, hold = 1000000, 300000
    for c in range(4):
        emit(events, t0, c, 0)
        emit(applied, t0, c, 0)
    t = t0 + hold
    for c, dz, pos, neg in ((0, dzx, xpos, xneg), (1, dzy, ypos, yneg)):
        stages = [v for v in levels if v <= pos] + [0] + [-v for v in levels if v <= neg] + [0]
        for p in stages:
            emit(events, t, c, p)
            emit(applied, t + lat, c, answer(p, dz))
            t += hold
    t += hold
    for i in range(6):
        ti = t + 600000 * i
        emit(events, ti, 2, 1000)
        emit(applied, ti + lat, 2, 1000)
        emit(events, ti + 300000, 2, 0)
        emit(applied, ti + 300000 + lat, 2, 0)
    t = t + 600000 * 6 + hold
    for i in range(8):
        ti = t + 600000 * i
        emit(events, ti, 3, 1000)
        emit(events, ti + 200000, 3, 0)
        if i not in unanswered:
            emit(applied, ti + blat, 3, 1000)
            emit(applied, ti + 200000 + blat, 3, 0)
    events.sort(key=lambda row: row[0])  # stable
    applied.sort(key=lambda row: row[0])

    def rows(stream):
        return ",\n".join(f"[{row[0]},0,{row[1]},{is_fmt(row[2])}]" for row in stream)

    text = IS_HEADER % label + rows(events) + "\n],\n\"applied\": [\n" + rows(applied) + "\n]\n}\n"
    span = max(events[-1][0], applied[-1][0]) - t0
    return text.encode("utf-8"), len(events), len(applied), (span + 500) // 1000


def is_recordings():
    """Name -> bytes of the three sessions, after checking size, hash, rows and span against section 8.2 and 8.3 of the document."""
    files = {}
    for profile, (size, digest, n_events, n_applied, span_ms) in IS_DOC_FILES.items():
        data, events, applied, span = is_session(profile)
        if (len(data), sha256(data), events, applied, span) != (size, digest, n_events, n_applied, span_ms):
            raise AssertionError(f"input sequence session {profile}: {len(data)} bytes, {sha256(data)}, {events}/{applied} rows, {span} ms; "
                                 f"docs/input-sequence.md 8.2 says {size}, {digest}, {n_events}/{n_applied}, {span_ms}")
        files[profile] = data
    return files


# --- docs/performance-budget.md section 8: the captures of the Performance Budget module (task X14) -------------------------
PB_SUFFIX = ".perf-capture.json"
PB_PREFIX = "performance_budget."
PB_FILE = "playtest" + PB_SUFFIX
PB_WRAPPER = "Racer-0.2"
# 8.2: the scenes (id, frames) in order; every number of the generator is an integer.
PB_SCENES = (("menu", 250), ("forest", 2000), ("boss_arena", 1000))
PB_BUDGET = {"default": {"minFps": 30, "sustainMs": 1000, "spikeMs": 100, "maxSpikes": 0, "maxDrawCalls": 2500, "maxMemoryMiB": 2048},
             "scenes": [{"id": "boss_arena", "minFps": 45, "sustainMs": 2000, "maxDrawCalls": 3000},
                        {"id": "forest", "maxMemoryGrowthMiBPerMin": 60}]}
# The size, SHA-256, frames and duration in ms of each generated file: the sizes and hashes are those of docs/performance-budget.md 8.2
# (a test compares them with the document), the frames (3250) and the durations (65000, 69260) are the document's own (8.3, 8.4);
# checked at every run.
PB_DOC_FILES = {
    "complete": (107076, "1b8f084b8c8cab935d16e6f166c546c8d889764240f043017f8e60c2b93bbaf3", 3250, 65000),
    "broken": (107084, "99bec3026052ad8b48d56cf478c6789d0d0a6bd82f0c69276a64364d929d7703", 3250, 69260),
}
# 8.1: the smallest useful capture (the block of the document, with its closing LF).
PB_SMALLEST = ('{ "format": "shipcheck.perf-capture", "formatVersion": 1,\n'
               '  "capture": { "name": "Boss fight, first try", "engine": "godot 4.4", "hardware": "Steam Deck" },\n'
               '  "scenes": ["forest", "boss_arena"],\n'
               '  "metrics": ["drawCalls"],\n'
               '  "budget": { "default": { "minFps": 30 },\n'
               '              "scenes": [ { "id": "boss_arena", "minFps": 45, "sustainMs": 2000, "maxDrawCalls": 3000 } ] },\n'
               '  "markers": [ [0, 0], [40000, 1] ],\n'
               '  "frames": [ [0, 20000, 900], [20000, 20000, 900], [40000, 20000, 1800], [60000, 20000, 1850] ] }')
# 8.6: H and S, and the documents built from them (one line and one LF each).
PB_H = '"format":"shipcheck.perf-capture","formatVersion":1'
PB_S = '"scenes":["a"]'
PB_CUT = '{ "format": '
PB_WRONG_TYPE = "[]"
PB_VERSION_2 = '{"format":"shipcheck.perf-capture","formatVersion":2,"frames":[[true]]}'
PB_EMPTY = "{" + PB_H + "," + PB_S + ',"frames":[]}'
PB_MAX_BYTES = 8 * 1024 * 1024  # 2.8: the file size limit
PB_MAX_FRAMES = 250000  # 2.8: the frame limit


def pb_session(profile):
    """The bytes of one generated session of 8.2 and its facts (frames, markers, duration in ms); the pseudo code of the document, line by line."""
    broken = profile == "broken"
    scene_of = [name for name, n in PB_SCENES for _ in range(n)]
    firsts = {}
    for g, name in enumerate(scene_of):
        firsts.setdefault(name, g)
    rows, t, clock = [], 1000000, {}
    for g, name in enumerate(scene_of):
        f = g - firsts[name]  # the frame index inside its scene
        ft = 20000
        if broken and ((name == "forest" and f in (50, 1950)) or (name == "boss_arena" and 400 <= f <= 549)):
            ft = 150000 if name == "forest" else 40000
        dc = {"menu": 200, "forest": 1200, "boss_arena": 1800}[name]
        if broken and name == "boss_arena" and 380 <= f <= 579:
            dc = 3400
        mib = {"menu": 300, "forest": 600 + (f // 20 if broken else 0), "boss_arena": 900}[name]
        if broken and name == "boss_arena" and f == 801:
            t += 1000000  # GAP: added to the clock between boss_arena frames 800 and 801
        clock[g] = t
        rows.append((t, ft, dc, mib * 1048576))
        t += ft
    markers = [[1000000, 0], [clock[250], 1], [clock[2250], 2]]
    head = ['{', '"format": "shipcheck.perf-capture",', '"formatVersion": 1,', '"capture": {"name": "Racer playtest"},',
            '"scenes": ["menu", "forest", "boss_arena"],', '"metrics": ["drawCalls", "memoryBytes"],',
            '"budget": ' + json.dumps(PB_BUDGET) + ',', '"markers": ' + json.dumps(markers) + ',', '"frames": [']
    body = ",\n".join(f"[{r[0]},{r[1]},{r[2]},{r[3]}]" for r in rows)
    text = "\n".join(head) + "\n" + body + "\n]\n}\n"
    span = sum(r[1] for r in rows) + (1000000 if broken else 0)  # the frame times and the gap, in microseconds
    return text.encode("utf-8"), len(rows), len(markers), (span + 500) // 1000


def pb_captures():
    """Profile -> bytes of the two sessions, after checking size, hash, frames and duration against the table above and section 8.3/8.4."""
    files = {}
    for profile, (size, digest, n_frames, duration) in PB_DOC_FILES.items():
        data, frames, markers, span = pb_session(profile)
        if (len(data), sha256(data), frames, markers, span) != (size, digest, n_frames, 3, duration):
            raise AssertionError(f"performance budget session {profile}: {len(data)} bytes, {sha256(data)}, {frames} frames, {markers} markers, {span} ms; "
                                 f"X14 pins {size}, {digest}, {n_frames}, 3, {duration} (docs/performance-budget.md 8.2 to 8.4)")
        files[profile] = data
    return files


def pb_hostile_too_large():
    """8 MiB + 1 bytes of one valid-looking prefix and white space (2.8: too_large, checked from the size before anything is read)."""
    prefix = b"{" + PB_H.encode() + b"," + PB_S.encode() + b',"frames":[]}'
    return prefix + b" " * (PB_MAX_BYTES + 1 - len(prefix) - 1) + b"\n"


def pb_hostile_too_many_frames():
    """250001 frames `[n,1]` (about 2.5 MB): too_many_items on /frames."""
    rows = ",".join(f"[{n},1]" for n in range(PB_MAX_FRAMES + 1))
    return lf("{" + PB_H + "," + PB_S + ',"frames":[' + rows + "]}")


# --- docs/audio-cues.md section 8: the logs of the Audio Cues module (task X15) ------------------------------------------------
AC_SUFFIX = ".audio-cues.json"
AC_PREFIX = "audio_cues."
AC_FILE = "session" + AC_SUFFIX
AC_WRAPPER = "Dungeon-0.3"
AC_T0 = 5000000  # 8.2: an event at "relative X ms" has t = AC_T0 + X * 1000
# 8.2 CUES: id, role, alternatives, directional, windowMs (the last two cues and the last visual are in the broken profile only).
AC_CUES = (
    ("enemy_footstep_near", "gameplay", ("radar_ping",), True, None),
    ("objective_complete", "gameplay", ("objective_banner", "caption_objective"), False, None),
    ("door_open", "gameplay", ("door_anim",), False, 500),
    ("timer_expired", "gameplay", ("timer_flash",), False, None),
    ("ambient_wind", "flavor", (), False, None),
    ("low_health_beep", "gameplay", (), False, None),
    ("boss_roar", "gameplay", ("boss_banner",), False, None),
)
AC_VISUALS = ("radar_ping", "objective_banner", "caption_objective", "door_anim", "timer_flash", "boss_banner")
AC_COUNTS = {"complete": (5, 5), "broken": (7, 6)}  # cues, visuals
# 8.2 AUDIO EVENTS and VISUAL EVENTS: (relative ms, index, direction), as the document lists them (sorted below).
AC_AUDIO = {
    "complete": [(0, 4, 0), (17500, 4, 0), (32000, 4, 0), (50000, 4, 0), (10000, 0, 3), (20000, 0, 7), (30000, 0, 1), (40000, 0, 5),
                 (15000, 1, 0), (45000, 1, 0), (25000, 2, 0), (35000, 2, 0), (55000, 3, 0)],
    "broken": [(0, 4, 0), (17500, 4, 0), (32000, 4, 0), (50000, 4, 0), (10000, 0, 3), (20000, 0, 7), (30000, 0, 1), (40000, 0, 5),
               (48000, 0, 6), (52000, 0, 2), (15000, 1, 0), (45000, 1, 0), (58000, 1, 0), (25000, 2, 0), (35000, 2, 0), (55000, 3, 0),
               (12000, 5, 0), (22000, 5, 0), (33000, 5, 0), (43000, 5, 0)],
}
AC_VISUAL = {
    "complete": [(10050, 0, 3), (12000, 0, 2), (20050, 0, 7), (30050, 0, 1), (40050, 0, 5), (15100, 1, 0), (15120, 2, 0), (45180, 2, 0),
                 (24700, 3, 0), (35500, 3, 0), (55000, 4, 0)],
    "broken": [(10050, 0, 3), (12000, 0, 2), (20050, 0, 1), (30050, 0, 0), (40300, 0, 5), (48100, 0, 5), (51850, 0, 1), (15100, 1, 0),
               (45300, 2, 0), (24700, 3, 0), (35500, 3, 0)],
}
# The size, SHA-256, audio events, visual events and duration in ms of each generated file: the sizes and hashes are those of
# docs/audio-cues.md 8.2 (a test compares them with the document), the counts and durations are the document's own (8.3, 8.4); checked at every run.
AC_DOC_FILES = {
    "complete": (1061, "574fdcbfd5a174714d4aa51cfd593458f451393bf13da8fcd09ff0d8f557d7b7", 13, 11, 55000),
    "broken": (1329, "9e7859076e01bb629fc49cb972e981f4dfa956c35b984b28b910ebb95026c01a", 20, 11, 58000),
}
# 8.1: the smallest useful log (the block of the document, with its closing LF).
AC_SMALLEST = ('{ "format": "shipcheck.audio-cues", "formatVersion": 1,\n'
               '  "log": { "name": "Tutorial, first try", "engine": "godot 4.4", "build": "0.2.1" },\n'
               '  "cues": [ { "id": "enemy_footstep_near", "role": "gameplay", "alternatives": ["radar_ping"], "directional": true },\n'
               '            { "id": "ambient_wind", "role": "flavor", "alternatives": [] } ],\n'
               '  "visuals": ["radar_ping"],\n'
               '  "audioEvents": [ [1000000, 0, 3], [1500000, 1, 0], [3000000, 0, 7] ],\n'
               '  "visualEvents": [ [1050000, 0, 3] ] }')
# 8.6: H, C, V and E, and the documents built from them (one line and one LF each).
AC_H = '"format":"shipcheck.audio-cues","formatVersion":1'
AC_C = '"cues":[{"id":"a","role":"gameplay","alternatives":["v"]}]'
AC_V = '"visuals":["v"]'
AC_E = '"audioEvents":[],"visualEvents":[]'
AC_CUT = '{ "format": '
AC_WRONG_TYPE = "[]"
AC_VERSION_2 = '{"format":"shipcheck.audio-cues","formatVersion":2,"audioEvents":[[true]]}'
AC_EMPTY = "{" + AC_H + "," + AC_C + "," + AC_V + "," + AC_E + "}"
AC_MAX_BYTES = 8 * 1024 * 1024  # 2.8: the file size limit
AC_MAX_AUDIO = 100000  # 2.8: the audio event limit
AC_MAX_VISUAL = 150000  # 2.8: the visual event limit


def ac_session(profile):
    """The bytes of one generated session of 8.2 and its facts (audio events, visual events, duration in ms); the layout paragraph, line by line."""
    cues, visuals = AC_COUNTS[profile]

    def rows(events):
        return sorted((AC_T0 + ms * 1000, index, direction) for ms, index, direction in events)

    def cue(entry):
        name, role, alternatives, directional, window = entry
        text = f'{{"id": "{name}", "role": "{role}", "alternatives": {json.dumps(list(alternatives))}'
        return text + (', "directional": true' if directional else "") + (f', "windowMs": {window}' if window is not None else "") + "}"

    audio, visual = rows(AC_AUDIO[profile]), rows(AC_VISUAL[profile])
    lines = ["{", '"format": "shipcheck.audio-cues",', '"formatVersion": 1,', '"log": {"name": "Dungeon run"},', '"cues": [']
    lines += [cue(entry) + ("," if n < cues - 1 else "") for n, entry in enumerate(AC_CUES[:cues])]
    lines += ["],", '"visuals": ' + json.dumps(list(AC_VISUALS[:visuals])) + ",", '"audioEvents": [']
    lines += [f"[{t},{i},{d}]" + ("," if n < len(audio) - 1 else "") for n, (t, i, d) in enumerate(audio)]
    lines += ["],", '"visualEvents": [']
    lines += [f"[{t},{i},{d}]" + ("," if n < len(visual) - 1 else "") for n, (t, i, d) in enumerate(visual)]
    lines += ["]", "}"]
    times = [row[0] for row in audio + visual]
    return ("\n".join(lines) + "\n").encode("utf-8"), len(audio), len(visual), (max(times) - AC_T0) // 1000


def ac_logs():
    """Profile -> bytes of the two sessions, after checking size, hash, event counts and duration against the table above and section 8.3/8.4."""
    files = {}
    for profile, (size, digest, n_audio, n_visual, duration) in AC_DOC_FILES.items():
        data, audio, visual, span = ac_session(profile)
        if (len(data), sha256(data), audio, visual, span) != (size, digest, n_audio, n_visual, duration):
            raise AssertionError(f"audio cues session {profile}: {len(data)} bytes, {sha256(data)}, {audio}/{visual} events, {span} ms; "
                                 f"X15 pins {size}, {digest}, {n_audio}/{n_visual}, {duration} (docs/audio-cues.md 8.2 to 8.4)")
        files[profile] = data
    return files


def ac_hostile_too_large():
    """8 MiB + 1 bytes of one valid document and white space (2.8: too_large, checked from the size before anything is read)."""
    prefix = ("{" + AC_H + "," + AC_C + "," + AC_V + "," + AC_E + "}").encode()
    return prefix + b" " * (AC_MAX_BYTES + 1 - len(prefix) - 1) + b"\n"


def ac_hostile_too_many(audio, visual):
    """`audio` audio events and `visual` visual events `[n,0,0]` of the one cue and visual of 8.6 (too_many_items on /audioEvents or /visualEvents)."""
    rows = lambda count: ",".join(f"[{n},0,0]" for n in range(count))  # noqa: E731
    return lf("{" + AC_H + "," + AC_C + "," + AC_V + ',"audioEvents":[' + rows(audio) + '],"visualEvents":[' + rows(visual) + "]}")


def ac_25_problems():
    """The 21 findings of the 25-row log as (logProblem, logPointer), in the order the core stores them: findings that tie on path, line and code
    are sorted by their params as canonical JSON (RunFindingSink.CANONICAL_ORDER: names sorted, no white space, code point order), so `""` comes
    first and `/audioEvents/10/0` before `/audioEvents/2/0`."""
    found = [("wrong_type", f"/audioEvents/{n}/0") for n in range(20)] + [("more_problems", "")]
    return sorted(found, key=lambda f: json.dumps({"logProblem": f[0], "logPointer": f[1]}, sort_keys=True, separators=(",", ":")))


# --- docs/ui-contrast.md section 8: the exports of the UI Contrast module (task X16) -----------------------------------------
UC_SUFFIX = ".ui-contrast.json"
UC_PREFIX = "ui_contrast."
UC_FILE = "screens" + UC_SUFFIX
UC_WRAPPER = "Menu-0.4"
# 8.2, element by element: (id, kind, fg, bg, sizePx, weight); a member that is None is not written.
UC_SCREENS = {
    "complete": ("Menu and HUD", (
        ("main_menu", (("title", "text", "#ffffff", "#202020", 32, 700), ("subtitle", "text", "#e0e0e0", "#202020", 18, None),
                       ("play_label", "text", "#202020", "#e0e0e0", 18, 700), ("play_border", "component", "#e0e0e0", "#202020", None, None),
                       ("version_label", "exempt", None, None, None, None))),
        ("hud", (("health_text", "text", "#00ff00", "#000000", 20, None), ("ammo_text", "text", "#ffffffcc", "#202020", 16, None),
                 ("score_text", "text", "#949494", "#ffffff", 24, None), ("health_icon", "component", "#ff0000", "#000000", None, None))))),
    "broken": ("Menu, HUD and settings", (
        ("main_menu", (("title", "text", "#ffffff", "#202020", 32, 700), ("error_text", "text", "#ff0000", "#202020", 16, None),
                       ("play_border", "component", "#e0e0e0", "#202020", None, None), ("divider", "component", "#404040", "#202020", None, None))),
        ("hud", (("danger_label", "text", "#ff0000", "#000000", 18, None), ("health_icon", "component", "#ff0000", "#004000", None, None))),
        ("settings", (("label_hint", "text", "#777777", "#ffffff", 16, None), ("label_ok", "text", "#767676", "#ffffff", 16, None),
                      ("caption_large", "text", "#959595", "#ffffff", 24, None), ("old_logo", "exempt", None, None, None, None))))),
}
# The size, SHA-256, screens and elements of each generated file: the sizes and hashes are those of docs/ui-contrast.md 8.2 (a test compares
# them with the document), the counts are 8.3 and 8.4 (screens; text + component + exempt elements); checked at every run.
UC_DOC_FILES = {
    "complete": (917, "8d262a2648c1984dae76686b9dfb72245d7b4d2bbedc3f8bbd0673a5797aedd8", 2, 9),
    "broken": (1020, "4882fd62f155ab0a90afa2a0355b6b76989b8d18c6ba410f45d15c7f182a7363", 3, 10),
}
# 8.1: the smallest useful export (the block of the document, with its closing LF).
UC_SMALLEST = ('{ "format": "shipcheck.ui-contrast", "formatVersion": 1,\n'
               '  "export": { "name": "Dark theme", "engine": "godot 4.4", "build": "0.2.1" },\n'
               '  "screens": [ { "id": "main_menu", "elements": [\n'
               '    { "id": "title", "kind": "text", "fg": "#ffffff", "bg": "#000000", "sizePx": 16 },\n'
               '    { "id": "warning", "kind": "text", "fg": "#ff0000", "bg": "#ffffff", "sizePx": 16 } ] } ] }')
# The five valid exports of `ui-many` have one passing element (the `title` of 8.1), so no finding but the one of the fifth export.
UC_PASSING = ('{"format":"shipcheck.ui-contrast","formatVersion":1,"screens":[{"id":"main_menu","elements":['
              '{"id":"title","kind":"text","fg":"#ffffff","bg":"#000000","sizePx":16}]}]}')
# 8.6: H, T and S, and the documents built from them (one line and one LF each).
UC_H = '"format":"shipcheck.ui-contrast","formatVersion":1'
UC_T = '{"id":"t","kind":"text","fg":"#000000","bg":"#ffffff","sizePx":16}'
UC_S = '"screens":[{"id":"a","elements":[' + UC_T + "]}]"
UC_CUT = '{ "format": '
UC_WRONG_TYPE = "[]"
UC_VERSION_2 = '{"format":"shipcheck.ui-contrast","formatVersion":2,"screens":[[true]]}'
UC_EMPTY = "{" + UC_H + ',"screens":[{"id":"a","elements":[]}]}'
UC_MAX_BYTES = 8 * 1024 * 1024  # 2.8: the file size limit
UC_MAX_SCREENS = 100  # 2.8: the screen limit
UC_MAX_ELEMENTS = 5000  # 2.8: the element limit (the whole export)
UC_MAX_EXPORTS = 4  # 1.1: the exports judged in one run


def uc_export(profile):
    """The bytes of one generated export of 8.2 and its facts (screens, elements); the layout paragraph, line by line."""
    name, screens = UC_SCREENS[profile]

    def element(entry):
        ident, kind, fg, bg, size, weight = entry
        parts = [f'"id": "{ident}"', f'"kind": "{kind}"']
        parts += [f'"fg": "{fg}"'] if fg else []
        parts += [f'"bg": "{bg}"'] if bg else []
        parts += [f'"sizePx": {size}'] if size is not None else []
        parts += [f'"weight": {weight}'] if weight is not None else []
        return "{" + ", ".join(parts) + "}"

    lines = ["{", '"format": "shipcheck.ui-contrast",', '"formatVersion": 1,', '"export": {"name": "' + name + '"},', '"screens": [']
    for number, (screen, elements) in enumerate(screens):
        lines.append('{"id": "' + screen + '", "elements": [')
        lines += [element(e) + ("," if n < len(elements) - 1 else "") for n, e in enumerate(elements)]
        lines.append("]}" + ("," if number < len(screens) - 1 else ""))
    lines += ["]", "}"]
    return ("\n".join(lines) + "\n").encode("utf-8"), len(screens), sum(len(elements) for _, elements in screens)


def uc_exports():
    """Profile -> bytes of the two exports, after checking size, hash and counts against the table above and section 8.3/8.4."""
    files = {}
    for profile, (size, digest, n_screens, n_elements) in UC_DOC_FILES.items():
        data, screens, elements = uc_export(profile)
        if (len(data), sha256(data), screens, elements) != (size, digest, n_screens, n_elements):
            raise AssertionError(f"ui contrast export {profile}: {len(data)} bytes, {sha256(data)}, {screens} screens/{elements} elements; "
                                 f"X16 pins {size}, {digest}, {n_screens}/{n_elements} (docs/ui-contrast.md 8.2 to 8.4)")
        files[profile] = data
    return files


def uc_hostile_too_large():
    """8 MiB + 1 bytes of one valid document and white space (2.8: too_large, checked from the size before anything is read)."""
    prefix = ("{" + UC_H + "," + UC_S + "}").encode()
    return prefix + b" " * (UC_MAX_BYTES + 1 - len(prefix) - 1) + b"\n"


def uc_hostile_too_many_screens():
    """101 screens, each with no element (about 3 KB): too_many_items on /screens."""
    screens = ",".join('{"id":"s%d","elements":[]}' % n for n in range(UC_MAX_SCREENS + 1))
    return lf("{" + UC_H + ',"screens":[' + screens + "]}")


def uc_hostile_too_many_elements():
    """5001 elements in one screen (about 0.35 MB): too_many_items on /screens/0/elements."""
    elements = ",".join('{"id":"e%d","kind":"text","fg":"#000000","bg":"#ffffff","sizePx":16}' % n for n in range(UC_MAX_ELEMENTS + 1))
    return lf("{" + UC_H + ',"screens":[{"id":"a","elements":[' + elements + "]}]}")


def uc_25_problems_document():
    """25 elements of `"kind":"label"` (each otherwise valid): 20 x invalid_value on the kind, then more_problems."""
    elements = ",".join('{"id":"e%d","kind":"label","fg":"#000000","bg":"#ffffff","sizePx":16}' % n for n in range(25))
    return lf("{" + UC_H + ',"screens":[{"id":"a","elements":[' + elements + "]}]}")


def uc_25_problems():
    """The 21 findings of the 25-element export as (exportProblem, exportPointer), in the order the core stores them: findings that tie on path,
    line and code are sorted by their params as canonical JSON (RunFindingSink.CANONICAL_ORDER: names sorted, no white space, code point order),
    so `""` comes first and `.../elements/10/kind` before `.../elements/2/kind`."""
    found = [("invalid_value", f"/screens/0/elements/{n}/kind") for n in range(20)] + [("more_problems", "")]
    return sorted(found, key=lambda f: json.dumps({"exportProblem": f[0], "exportPointer": f[1]}, sort_keys=True, separators=(",", ":")))


# --- docs/layout-stress.md section 8: the exports of the Layout Stress module (task X17) -------------------------------------
LS_SUFFIX = ".layout-stress.json"
LS_PREFIX = "layout_stress."
LS_FILE = "layouts" + LS_SUFFIX
LS_WRAPPER = "Menu-0.4"
# The members of an element, in the order of 8.2: the first seven always, the others only when set.
LS_ORDER = ("id", "kind", "interactive", "x", "y", "w", "h", "z", "parent", "clip", "scrolls", "textOverflow")


def ls_el(ident, kind, interactive, x, y, w, h, **extra):
    """One element of 8.2 as a dict whose keys are already in the order of the document."""
    element = {"id": ident, "kind": kind, "interactive": interactive, "x": x, "y": y, "w": w, "h": h, **extra}
    return {key: element[key] for key in LS_ORDER if key in element}


def ls_rect(x, y, w, h):
    return {"x": x, "y": y, "w": w, "h": h}


def ls_inventory(width, height, safe, px, py, *, overflow=None, icon_x=None, use_x=None):
    """The inventory panel of 8.2 (1200 by 800, centred by the caller, a clipping container over a decor backdrop that bleeds 40 px) at one
    resolution; the three arguments after `py` are the faults of `broken` (the title that overflows, the icon 20 px off the left edge, the
    "Use" button anchored to a 16:9 offset)."""
    title = {"parent": "panel"} | ({} if overflow is None else {"textOverflow": overflow})
    icon = {"parent": "panel"} if icon_x is None else {}
    elements = [ls_el("backdrop", "decor", False, -40, -40, width + 80, height + 80),
                ls_el("panel", "container", False, px, py, 1200, 800, clip=ls_rect(px, py, 1200, 800)),
                ls_el("title", "text", False, px + 20, py + 10, 400, 48, **title),
                ls_el("item_icon", "image", False, px + 40 if icon_x is None else icon_x, py + 80, 96, 96, **icon),
                ls_el("close_button", "button", True, px + 1140, py + 10, 48, 48, z=1, parent="panel"),
                ls_el("use_button", "button", True, px + 1000 if use_x is None else use_x, py + 720, 180, 56, z=1, parent="panel")]
    return ("inventory", width, height, safe, elements)


LS_HUD_SAFE = ls_rect(64, 36, 1152, 648)
LS_INVENTORY_WIDE_SAFE = ls_rect(120, 0, 3200, 1440)
LS_PROFILES = {
    "complete": ("Inventory and HUD", [
        ls_inventory(1920, 1080, None, 360, 140),
        ls_inventory(3440, 1440, LS_INVENTORY_WIDE_SAFE, 1120, 320),
        ("hud", 1280, 720, LS_HUD_SAFE, [
            ls_el("health_text", "text", False, 64, 36, 200, 32, textOverflow=False),
            ls_el("minimap", "image", False, 1000, 36, 216, 216),
            ls_el("pause_button", "button", True, 1128, 600, 80, 48, z=1),
            ls_el("quest_list", "container", False, 64, 120, 320, 240, clip=ls_rect(64, 120, 320, 240), scrolls=True),
            ls_el("quest_1", "text", False, 64, 120, 320, 32, parent="quest_list"),
            ls_el("quest_2", "text", False, 64, 160, 320, 32, parent="quest_list"),
            ls_el("quest_9", "text", False, 64, 400, 320, 32, parent="quest_list")])]),
    "broken": ("Inventory and HUD, stressed", [
        ls_inventory(1920, 1080, None, 360, 140),
        ls_inventory(3440, 1440, LS_INVENTORY_WIDE_SAFE, 1120, 320, overflow=True, icon_x=-20, use_x=3400),
        ("hud", 1280, 720, LS_HUD_SAFE, [
            ls_el("health_text", "text", False, 40, 36, 200, 32),
            ls_el("heal_button", "button", True, 500, 600, 100, 48, z=1),
            ls_el("buff_button", "button", True, 560, 600, 100, 48, z=1),
            ls_el("shop_button", "button", True, 700, 500, 40, 40, z=1),
            ls_el("shop_popup_button", "button", True, 690, 490, 100, 100, z=2),
            ls_el("menu_button", "button", True, 900, 600, 80, 20, z=1),
            ls_el("mute_button", "button", True, 1000, 600, 10, 10, z=1)]),
        ("inventory", 1280, 720, None, [
            ls_el("panel", "container", False, 40, 60, 1200, 600),
            ls_el("use_button", "button", True, 1300, 600, 120, 56, z=1)])]),
}
# The size, SHA-256, layouts and elements of each generated file: the sizes and hashes are those of docs/layout-stress.md 8.2 (a test
# compares them with the document), the counts are 8.3 and 8.4 (layouts; elements of every kind); checked at every run.
LS_DOC_FILES = {
    "complete": (2815, "2ef36a783c6d1428229aab7fca80394304cb19a591e4901b365a2ff61bfc0d04", 3, 19),
    "broken": (3021, "de80183e8422ef53941f675f35f157b5f7159b0a0921ccab05dd3f5b12ef9198", 4, 21),
}
# 8.1: the smallest useful export (the block of the document, with its closing LF); `quit` is half outside the viewport.
LS_SMALLEST = ('{ "format": "shipcheck.layout-stress", "formatVersion": 1,\n'
               '  "export": { "name": "Menu", "engine": "godot 4.4", "build": "0.2.1" },\n'
               '  "layouts": [ { "screen": "menu", "viewport": { "width": 1280, "height": 720 }, "elements": [\n'
               '    { "id": "play", "kind": "button", "interactive": true, "x": 560, "y": 300, "w": 160, "h": 48 },\n'
               '    { "id": "quit", "kind": "button", "interactive": true, "x": 1200, "y": 300, "w": 160, "h": 48 } ] } ] }')
# The five valid exports of `layout-many` have one passing element (the `play` of 8.1), so no finding but the one of the fifth export.
LS_PASSING = ('{"format":"shipcheck.layout-stress","formatVersion":1,"layouts":[{"screen":"menu","viewport":{"width":1280,"height":720},"elements":['
              '{"id":"play","kind":"button","interactive":true,"x":560,"y":300,"w":160,"h":48}]}]}')
# 8.6: H, V, B and S, and the documents built from them (one line and one LF each).
LS_H = '"format":"shipcheck.layout-stress","formatVersion":1'
LS_V = '"viewport":{"width":1280,"height":720}'
LS_B = '{"id":"a","kind":"button","interactive":true,"x":0,"y":0,"w":100,"h":50}'
LS_S = '"layouts":[{"screen":"s",' + LS_V + ',"elements":[' + LS_B + "]}]"
LS_CUT = '{ "format": '
LS_WRONG_TYPE = "[]"
LS_VERSION_2 = '{"format":"shipcheck.layout-stress","formatVersion":2,"layouts":[[true]]}'
LS_EMPTY = "{" + LS_H + ',"layouts":[{"screen":"s",' + LS_V + ',"elements":[]}]}'
LS_MAX_BYTES = 8 * 1024 * 1024  # 2.7: the file size limit
LS_MAX_LAYOUTS = 120  # 2.7: the layout limit
LS_MAX_ELEMENTS = 1000  # 2.7: the element limit (one layout)
LS_MAX_EXPORTS = 4  # 1.1: the exports judged in one run


def ls_export(profile):
    """The bytes of one generated export of 8.2 and its facts (layouts, elements); the layout paragraph, line by line."""
    name, layouts = LS_PROFILES[profile]
    lines = ["{", '"format": "shipcheck.layout-stress",', '"formatVersion": 1,', '"export": {"name": "' + name + '"},', '"layouts": [']
    for number, (screen, width, height, safe, elements) in enumerate(layouts):
        head = f'{{"screen": "{screen}", "viewport": {{"width": {width}, "height": {height}}}'
        head += "" if safe is None else ", " + '"safeArea": ' + json.dumps(safe)
        lines.append(head + ', "elements": [')
        lines += [json.dumps(e) + ("," if n < len(elements) - 1 else "") for n, e in enumerate(elements)]
        lines.append("]}" + ("," if number < len(layouts) - 1 else ""))
    lines += ["]", "}"]
    return ("\n".join(lines) + "\n").encode("utf-8"), len(layouts), sum(len(elements) for *_, elements in layouts)


def ls_exports():
    """Profile -> bytes of the two exports, after checking size, hash and counts against the table above and section 8.3/8.4."""
    files = {}
    for profile, (size, digest, n_layouts, n_elements) in LS_DOC_FILES.items():
        data, layouts, elements = ls_export(profile)
        if (len(data), sha256(data), layouts, elements) != (size, digest, n_layouts, n_elements):
            raise AssertionError(f"layout stress export {profile}: {len(data)} bytes, {sha256(data)}, {layouts} layouts/{elements} elements; "
                                 f"X17 pins {size}, {digest}, {n_layouts}/{n_elements} (docs/layout-stress.md 8.2 to 8.4)")
        files[profile] = data
    return files


def ls_hostile_too_large():
    """8 MiB + 1 bytes of one valid document and white space (2.7: too_large, checked from the size before anything is read)."""
    prefix = ("{" + LS_H + "," + LS_S + "}").encode()
    return prefix + b" " * (LS_MAX_BYTES + 1 - len(prefix) - 1) + b"\n"


def ls_hostile_too_many_layouts():
    """121 layouts of one screen each at its own name, with no element (about 6 KB): too_many_items on /layouts."""
    layouts = ",".join('{"screen":"s%d",' % n + LS_V + ',"elements":[]}' for n in range(LS_MAX_LAYOUTS + 1))
    return lf("{" + LS_H + ',"layouts":[' + layouts + "]}")


def ls_hostile_too_many_elements():
    """1001 non-interactive text elements in one layout (about 0.1 MB; 256 interactive is a limit of its own): too_many_items on
    /layouts/0/elements."""
    elements = ",".join('{"id":"e%d","kind":"text","interactive":false,"x":0,"y":0,"w":10,"h":10}' % n for n in range(LS_MAX_ELEMENTS + 1))
    return lf("{" + LS_H + ',"layouts":[{"screen":"s",' + LS_V + ',"elements":[' + elements + "]}]}")


def ls_25_problems_document():
    """25 elements of `"kind":"label"` (each otherwise valid): 20 x invalid_value on the kind, then more_problems."""
    elements = ",".join('{"id":"e%d","kind":"label","interactive":true,"x":0,"y":0,"w":100,"h":50}' % n for n in range(25))
    return lf("{" + LS_H + ',"layouts":[{"screen":"s",' + LS_V + ',"elements":[' + elements + "]}]}")


def ls_25_problems():
    """The 21 findings of the 25-element export as (layoutProblem, layoutPointer), in the order the core stores them: findings that tie on path,
    line and code are sorted by their params as canonical JSON (RunFindingSink.CANONICAL_ORDER: names sorted, no white space, code point order),
    so `""` comes first and `.../elements/10/kind` before `.../elements/2/kind`."""
    found = [("invalid_value", f"/layouts/0/elements/{n}/kind") for n in range(20)] + [("more_problems", "")]
    return sorted(found, key=lambda f: json.dumps({"layoutProblem": f[0], "layoutPointer": f[1]}, sort_keys=True, separators=(",", ":")))


# --- docs/session-stability.md section 8: the series files of the Session Stability module (task X18) ------------------------
SS_SUFFIX = ".session-stability.json"
SS_PREFIX = "session_stability."
SS_FILE = "soak" + SS_SUFFIX
SS_WRAPPER = "Soak-0.3"
SS_T0 = 7200000  # 8.2: the clock of the producer starts here, so the origin of the file is not 0
SS_MIB = 1048576
SS_SAMPLES = 361  # 8.2: i = 0 ... 360, one sample every 10 seconds, a 60-minute session


def ss_wobble(i):
    """8.2: w(i) = ((5 * i) mod 7 - 3) * MiB, the swing of a garbage collector."""
    return ((5 * i) % 7 - 3) * SS_MIB


# 8.2, per profile: the resources as (id, kind, unit, the indexes i that have a sample, the value of sample i).
SS_PROFILES = {
    "complete": [
        ("process_memory", "memory", "bytes", range(SS_SAMPLES), lambda i: (600 + 8 * min(i, 30)) * SS_MIB + ss_wobble(i)),
        ("open_handles", "handles", "count", range(SS_SAMPLES), lambda i: 400 + (i % 3)),
        ("worker_threads", "threads", "count", range(SS_SAMPLES), lambda i: 32)],
    "broken": [
        ("process_memory", "memory", "bytes", range(SS_SAMPLES), lambda i: 800 * SS_MIB + ss_wobble(i) + 2621440 * max(0, i - 60)),
        ("gpu_memory", "gpu_memory", "bytes", range(SS_SAMPLES), lambda i: 1024 * SS_MIB + (512 * SS_MIB if i >= 180 else 0)),
        ("open_handles", "handles", "count", [i for i in range(SS_SAMPLES) if not 250 <= i <= 268], lambda i: 200 + 8 * min(i, 220)),
        ("worker_threads", "threads", "count", range(SS_SAMPLES), lambda i: 32),
        ("scene_objects", "objects", "count", range(73), lambda i: 4000 + i)],
}
# The size, SHA-256, resources and samples of each generated file: the sizes and hashes are those of docs/session-stability.md 8.2 (a test
# compares them with the document), the counts are 8.3 and 8.4 (declared resources, samples in all); checked at every run.
SS_DOC_FILES = {
    "complete": (18648, "d920dec1636bb3f2e8f5248aaaa2b0a8d70a04840acf2d097ef63aee375b8793", 3, 1083),
    "broken": (28186, "3288225c98971225d35d2ea3246b232bb576ac7e65100d9df82e67a87b07b5f6", 5, 1498),
}
# 8.1: the smallest useful file (the block of the document, with its closing LF); one resource of 3 samples, `resource_not_judged` (too_short).
SS_SMALLEST = ('{ "format": "shipcheck.session-stability", "formatVersion": 1,\n'
               '  "session": { "name": "Soak test", "engine": "godot 4.4", "warmupMs": 0 },\n'
               '  "resources": [ { "id": "process_memory", "kind": "memory", "unit": "bytes",\n'
               '                   "samples": [ [0, 838860800], [10000, 841482240], [20000, 844103680] ] } ] }')
# 8.6: H and R, and the documents built from them (one line and one LF each).
SS_H = '"format":"shipcheck.session-stability","formatVersion":1'
SS_R = '"resources":[{"id":"mem","kind":"memory","unit":"bytes","samples":[[0,1],[1000,2]]}]'
SS_CUT = '{ "format": '
SS_WRONG_TYPE = "[]"
SS_VERSION_2 = '{"format":"shipcheck.session-stability","formatVersion":2,"resources":[[true]]}'
SS_EMPTY = "{" + SS_H + ',"resources":[{"id":"mem","kind":"memory","unit":"bytes","samples":[]}]}'
SS_MAX_BYTES = 8 * 1024 * 1024  # 2.8: the file size limit
SS_MAX_RESOURCE_SAMPLES = 50000  # 2.8: the samples of one resource
SS_MAX_FILE_SAMPLES = 200000  # 2.8: the samples of the file
SS_MAX_LOGS = 3  # 1.1: the files judged in one run


def ss_passing():
    """A valid file with no finding (the four copies of `session-many`): warm-up 0, one flat resource sampled every 12 s for exactly 15
    minutes (76 samples, all 32 bins filled, window 900000 ms, no gap, rate 0), so the evidence of 4.4 holds at its edge."""
    rows = ",".join(f"[{12000 * n},1048576]" for n in range(76))
    return lf("{" + SS_H + ',"session":{"warmupMs":0},"resources":[{"id":"mem","kind":"memory","unit":"bytes","samples":[' + rows + "]}]}")


SS_MANY_FILE = "many-resources" + SS_SUFFIX
SS_MANY_RESOURCES = 16  # 2.8: the declared resources of a file, at most
SS_DESCRIBED = 12  # 5.2: the resources of a file that the result describes, at most
SS_SLOTS = 32  # 4.2, 5.2: the slots of `series`


def ss_many_resources_document():
    """A valid file of 16 resources (the most 2.8 allows): `r00` to `r14` are flat counts sampled every 12 s for exactly 15 minutes (76 samples,
    judged, no finding) and the last one, `r15`, has two samples, 1 s apart, so it is not judged (`resource_not_judged`, too_short): the result
    describes 12 of the 16, the one with the finding first (5.2), and counts 4 as omitted."""
    rows = ",".join(f"[{12000 * n},100]" for n in range(76))
    flat = [f'{{"id":"r{n:02d}","kind":"handles","unit":"count","samples":[{rows}]}}' for n in range(SS_MANY_RESOURCES - 1)]
    short = '{"id":"r15","kind":"handles","unit":"count","samples":[[0,100],[1000,100]]}'
    return lf("{" + SS_H + ',"session":{"warmupMs":0},"resources":[' + ",".join(flat + [short]) + "]}")



def ss_session(profile):
    """The bytes of one generated session of 8.2 and its facts (declared resources, samples in all); the layout paragraph, line by line."""
    resources = SS_PROFILES[profile]
    lines = ["{", '"format": "shipcheck.session-stability",', '"formatVersion": 1,', '"session": {"name": "Soak test, 60 minutes"},', '"resources": [']
    total = 0
    for number, (ident, kind, unit, indexes, value) in enumerate(resources):
        lines.append(f'{{"id": "{ident}", "kind": "{kind}", "unit": "{unit}", "samples": [')
        rows = [f"[{SS_T0 + 10000 * i},{value(i)}]" for i in indexes]
        lines += [row + ("," if n < len(rows) - 1 else "") for n, row in enumerate(rows)]
        lines.append("]}" + ("," if number < len(resources) - 1 else ""))
        total += len(rows)
    lines += ["]", "}"]
    return ("\n".join(lines) + "\n").encode("utf-8"), len(resources), total


def ss_sessions():
    """Profile -> bytes of the two files, after checking size, hash and counts against the table above and section 8.3/8.4."""
    files = {}
    for profile, (size, digest, n_resources, n_samples) in SS_DOC_FILES.items():
        data, resources, samples = ss_session(profile)
        if (len(data), sha256(data), resources, samples) != (size, digest, n_resources, n_samples):
            raise AssertionError(f"session stability file {profile}: {len(data)} bytes, {sha256(data)}, {resources} resources/{samples} samples; "
                                 f"X18 pins {size}, {digest}, {n_resources}/{n_samples} (docs/session-stability.md 8.2 to 8.4)")
        files[profile] = data
    return files


def ss_hostile_too_large():
    """8 MiB + 1 bytes of one valid document and white space (2.8: too_large, checked from the size before anything is read)."""
    prefix = ("{" + SS_H + "," + SS_R + "}").encode()
    return prefix + b" " * (SS_MAX_BYTES + 1 - len(prefix) - 1) + b"\n"


def ss_hostile_too_many_samples():
    """50001 samples in one resource (about 0.4 MB): too_many_items on /resources/0/samples."""
    rows = ",".join(f"[{n},0]" for n in range(SS_MAX_RESOURCE_SAMPLES + 1))
    return lf("{" + SS_H + ',"resources":[{"id":"mem","kind":"memory","unit":"bytes","samples":[' + rows + "]}]}")


def ss_hostile_too_many_file_samples():
    """Four resources of 50000 samples and a fifth of 1, 200001 in all (about 2 MB): too_many_items on /resources, each under its own cap."""
    def resource(ident, count):
        return '{"id":"' + ident + '","kind":"handles","unit":"count","samples":[' + ",".join(f"[{n},0]" for n in range(count)) + "]}"
    resources = [resource(f"r{n}", SS_MAX_RESOURCE_SAMPLES) for n in range(4)] + [resource("r4", 1)]
    return lf("{" + SS_H + ',"resources":[' + ",".join(resources) + "]}")


def ss_25_problems_document():
    """25 rows `["a",0]` in one resource: 20 x wrong_type on the time, then more_problems."""
    rows = ",".join('["a",0]' for _ in range(25))
    return lf("{" + SS_H + ',"resources":[{"id":"mem","kind":"memory","unit":"bytes","samples":[' + rows + "]}]}")


def ss_25_problems():
    """The 21 findings of the 25-row file as (sessionProblem, sessionPointer), in the order the core stores them: findings that tie on path,
    line and code are sorted by their params as canonical JSON (RunFindingSink.CANONICAL_ORDER: names sorted, no white space, code point order),
    so `""` comes first, then `.../samples/0/0`, `.../samples/1/0`, `.../samples/10/0` and so on (`/` sorts before `0`)."""
    found = [("wrong_type", f"/resources/0/samples/{n}/0") for n in range(20)] + [("more_problems", "")]
    return sorted(found, key=lambda f: json.dumps({"sessionProblem": f[0], "sessionPointer": f[1]}, sort_keys=True, separators=(",", ":")))


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def doc_contents():
    """Path -> bytes of 8.1, after checking them against the sizes and hashes written down above."""
    files = {}
    for path, text, size, digest in DOC_FILES:
        data = lf(text)
        if len(data) != size or sha256(data) != digest:
            raise AssertionError(f"{path}: the bytes built here are {len(data)} bytes, {sha256(data)}; docs/manifest.md 8.1 says {size}, {digest}")
        files[path] = data
    return files


def complete_tree():
    return {MANIFEST_NAME: lf(MANIFEST_8_2), **doc_contents()}


def broken_files():
    """8.4: the files of the broken build without its manifest."""
    files = doc_contents()
    del files["Starfall_Data/audio/theme.ogg"], files["Starfall_Data/credits.txt"], files["Starfall_Data/audio/sfx_jump.ogg"]
    files["Starfall_Data/textures/hero.png"] = lf("PNG-hero")
    files["Starfall_Data/audio/Sfx_Jump.ogg"] = lf("OGG-jump")
    files["Starfall_Data/shaders/lit.shader"] = lf("shader-LIT")
    files["Starfall_Data/Logs/player.log"] = lf("started")
    files["Thumbs.db"] = lf("junk")
    if len(files["Starfall_Data/textures/hero.png"]) != BROKEN_HERO_SIZE:
        raise AssertionError("hero.png of the broken build must be 9 bytes")
    lit = files["Starfall_Data/shaders/lit.shader"]
    if len(lit) != BROKEN_LIT_SIZE or sha256(lit) != BROKEN_LIT_SHA256:
        raise AssertionError("lit.shader of the broken build must be 11 bytes with the hash of docs/manifest.md 8.4")
    return files


def broken_tree(manifest=None):
    tree = broken_files()
    tree[MANIFEST_NAME] = lf(MANIFEST_8_2) if manifest is None else manifest
    return tree


def only_manifest(text, raw=None):
    return {MANIFEST_NAME: raw if raw is not None else lf(text)}


def wrapped(tree, folder):
    return {f"{folder}/{path}": value for path, value in tree.items()}


def codes(*names):
    return [PREFIX + name for name in names]


def core_finding(code, severity, path, **params):
    """What the core must say about a sample (docs/api.md catalogue of core): read by the smoke of X3 stage 2."""
    return {"code": code, "severity": severity, "path": path, "params": params}


def build_samples():
    broken_codes = codes("file_case_mismatch", "file_missing", "broken_reference", "broken_reference", "file_hash_mismatch",
                         "file_size_mismatch", "unexpected_file")
    invalid = codes("manifest_invalid")
    deep = "[" * 100000 + "]" * 100000
    segments = "/".join(["a"] * 5000)
    wrong_sizes = ", ".join(f'{{ "path": "f{n}", "size": "x" }}' for n in range(25))
    samples = [
        Sample("starfall-complete", "8.3", "The complete build: every file as the manifest says. No finding of build_integrity.", complete_tree(),
               expected={"codes": [], "manifestState": "ok"}),
        Sample("starfall-broken", "8.4", "The broken build: a file of the wrong size, a missing one, one in another letter case, a changed one, "
               "an unexpected one and an ignored log. Findings after B8 (the 4 of B7 alone: case, missing, size, unexpected).", broken_tree(),
               expected={"codes": broken_codes, "manifestState": "ok"}),
        Sample("starfall-wrapped", "8.5", "The broken build packed from the folder Starfall-0.3.1/ with a __MACOSX entry beside it: "
               "the findings of 8.4 with the prefix on every path.",
               {**wrapped(broken_tree(), "Starfall-0.3.1"), "__MACOSX/._Starfall.exe": lf("AppleDouble-resource-fork")},
               expected={"codes": broken_codes, "manifestState": "ok", "prefix": "Starfall-0.3.1/"}),
        Sample("starfall-no-manifest", "8.6", "The broken build without shipcheck.manifest.json: manifest_missing.", broken_files(),
               expected={"codes": codes("manifest_missing"), "manifestState": "missing"}),
        Sample("starfall-invalid-manifest", "8.6", "The broken build with a manifest of three content errors.", broken_tree(lf(MANIFEST_INVALID)),
               expected={"codes": invalid * 3, "manifestState": "invalid", "problems": ["wrong_type", "invalid_path", "unknown_member"],
                         "pointers": ["/files/0/size", "/files/1/path", "/files/2/sise"]}),
        Sample("starfall-syntax-error", "8.6", "The broken build with a manifest that is cut off in line 1.", broken_tree(lf(MANIFEST_SYNTAX)),
               expected={"codes": invalid, "manifestState": "invalid", "problems": ["syntax"], "pointers": [""], "line": 1}),
        Sample("starfall-syntax-error-crlf", "8.6", "A manifest with CRLF line ends and the error on the third line.",
               broken_tree(lf(MANIFEST_SYNTAX_CRLF)),
               expected={"codes": invalid, "manifestState": "invalid", "problems": ["syntax"], "pointers": [""], "line": 3}),
        Sample("starfall-version-2", "8.6", "A manifest of an unsupported format version: the only finding, the rest is not judged.",
               broken_tree(lf(MANIFEST_VERSION_2)),
               expected={"codes": invalid, "manifestState": "invalid", "problems": ["unsupported_version"], "pointers": ["/formatVersion"]}),
        # Hostile manifests (section 7): each ends in findings, in bounded time and memory, never a crash.
        Sample("hostile-manifest-too-large", "7", "A manifest of 9 MiB (the limit is 8 MiB).",
               only_manifest("", raw=b" " * (9 * 1024 * 1024 - 1) + b"\n"), deflate=True, hostile=True,
               expected={"codes": invalid, "problems": ["too_large"]}),
        Sample("hostile-manifest-deep", "7", "A manifest nested 100000 levels deep (the limit is 6).", only_manifest(deep), hostile=True,
               expected={"codes": invalid, "problems": ["too_deep"]}),
        Sample("hostile-manifest-duplicate-name", "7", "A manifest in which a member name occurs twice.",
               only_manifest('{ "format": "shipcheck.manifest", "formatVersion": 1, "build": { "name": "x" }, "build": {}, "files": [] }'),
               hostile=True, expected={"codes": invalid, "problems": ["duplicate_key"]}),
        Sample("hostile-manifest-lone-surrogate", "7", "A manifest with a lone surrogate escape in a string.",
               only_manifest('{ "format": "shipcheck.manifest", "formatVersion": 1, "build": { "name": "\\ud800" }, "files": [] }'),
               hostile=True, expected={"codes": invalid}),
        Sample("hostile-manifest-utf16", "7", "A manifest encoded as UTF-16 (with a byte order mark).",
               only_manifest("", raw=MINIMAL.encode("utf-16")), hostile=True, expected={"codes": invalid}),
        Sample("hostile-manifest-long-path", "7", "A manifest with a path of 5000 segments (9999 characters: a string over 1024 is too_long, docs/manifest.md 3.7).",
               only_manifest(f'{{ "format": "shipcheck.manifest", "formatVersion": 1, "files": [ {{ "path": "{segments}" }} ] }}'),
               hostile=True, expected={"codes": invalid, "problems": ["too_long"]}),
        Sample("hostile-manifest-path-outside", "7", "A manifest that names /etc/passwd and ../etc/passwd (never followed).",
               only_manifest('{ "format": "shipcheck.manifest", "formatVersion": 1, '
                             '"files": [ { "path": "/etc/passwd" }, { "path": "../etc/passwd" } ] }'),
               hostile=True, expected={"codes": invalid * 2, "problems": ["invalid_path", "invalid_path"]}),
        Sample("hostile-manifest-big-number", "7", "A manifest with a number of 5000 digits.",
               only_manifest('{ "format": "shipcheck.manifest", "formatVersion": 1, "files": [ { "path": "a", "size": ' + "9" * 5000 + " } ] }"),
               hostile=True, expected={"codes": invalid}),
        Sample("hostile-manifest-25-problems", "7", "A manifest with 25 problems: 20 are reported, then more_problems.",
               only_manifest(f'{{ "format": "shipcheck.manifest", "formatVersion": 1, "files": [ {wrong_sizes} ] }}'), hostile=True,
               expected={"codes": invalid * 21, "problems": ["wrong_type"] * 20 + ["more_problems"]}),
        Sample("hostile-manifest-symlink", "7", "shipcheck.manifest.json is a symbolic link to /etc/passwd (skipped by the core as a symlink).",
               {MANIFEST_NAME: Link("/etc/passwd"), "Starfall.exe": lf("MZ-starfall-executable")}, hostile=True,
               expected={"codes": invalid, "problems": ["unreadable"],
                         "core": [core_finding("core.entry_skipped", "low", MANIFEST_NAME, skipReason="symlink")]}),
        Sample("hostile-manifest-200-candidates", "7", "200 wrapper folders that each have a manifest: manifest_ambiguous with candidatesTotal 200.",
               {f"wrapper-{n:03d}/{MANIFEST_NAME}": lf(MINIMAL) for n in range(200)}, hostile=True,
               expected={"codes": codes("manifest_ambiguous"), "candidatesTotal": 200}),
        Sample("hostile-manifest-long-wrapper", "7", "A wrapper folder of 1000 characters with a path of 100 characters in the manifest "
               "(a zip only: no file system takes a 1000 character folder name, so the backend cannot extract it either: the core skips the entry as "
               "unreadable, docs/api.md rule 13, the input is empty and the module is skipped).",
               {f"{'w' * 1000}/{MANIFEST_NAME}": lf('{ "format": "shipcheck.manifest", "formatVersion": 1, "files": [ { "path": "' + "p" * 100 + '" } ] }')},
               folder=False, hostile=True,
               expected={"codes": [], "moduleStatus": "skipped",
                         "core": [core_finding("core.entry_skipped", "medium", f"{'w' * 1000}/{MANIFEST_NAME}", skipReason="unreadable"),
                                  core_finding("core.input_empty", "medium", None)]}),
    ]
    sessions = is_recordings()
    broken_sessions = {"session-a" + IS_SUFFIX: sessions["a"], "session-b" + IS_SUFFIX: sessions["b"]}
    is_codes = lambda *names: [IS_PREFIX + name for name in names]  # noqa: E731
    samples += [
        Sample("racer-complete", "IS 8.3", "The complete recording: one calibrated gamepad session. No finding of input_sequence.",
               {"session1" + IS_SUFFIX: sessions["complete"]}, module="input_sequence", expected={"codes": []}),
        Sample("racer-broken", "IS 8.4", "Two sessions with every rule of the module: a large dead zone, unequal axes, an asymmetric stick, "
               "leaked resting noise, a slow button and ignored presses (the 8 findings of the document).", broken_sessions, module="input_sequence",
               expected={"codes": is_codes("axes_dead_zone_mismatch", "axes_range_mismatch", "axis_asymmetric", "dead_zone_large", "dead_zone_small",
                                           "dead_zone_small", "input_ignored", "response_slow")}),
        Sample("racer-wrapped", "IS 8.5", "The broken recordings packed from the folder Racer-0.2/ with a __MACOSX entry beside it: "
               "the findings of 8.4 with the prefix on every path (a zip only).",
               {**wrapped(broken_sessions, "Racer-0.2"), "__MACOSX/._session-a" + IS_SUFFIX: lf("AppleDouble-resource-fork")},
               folder=False, module="input_sequence", expected={"codes": is_codes(
                   "axes_dead_zone_mismatch", "axes_range_mismatch", "axis_asymmetric", "dead_zone_large", "dead_zone_small", "dead_zone_small",
                   "input_ignored", "response_slow"), "prefix": "Racer-0.2/"}),
        Sample("racer-structure", "IS 8.6", "A recording that is cut off (sequence_invalid, syntax, line 1) and one that is valid and has no row "
               "(sequence_empty).", {"cut" + IS_SUFFIX: lf(IS_CUT), "empty" + IS_SUFFIX: lf(IS_EMPTY)}, module="input_sequence",
               expected={"codes": is_codes("sequence_invalid", "sequence_empty")}),
        Sample("racer-many", "IS 8.6", "Seven valid recordings of 8.1: the first six are judged, one finding says the seventh was not "
               "(sequences_not_analyzed).", {f"session-{n}{IS_SUFFIX}": lf(IS_SMALLEST) for n in range(1, 8)}, module="input_sequence",
               expected={"codes": is_codes("sequences_not_analyzed")}),
    ]
    captures = pb_captures()
    pb_codes = lambda *names: [PB_PREFIX + name for name in names]  # noqa: E731
    pb_broken_codes = pb_codes("capture_gap", "draw_calls_over", "frame_spikes", "low_fps_sustained", "memory_growth")
    pb_broken_tree = {PB_FILE: captures["broken"]}
    pb_names = {"cut": "cut" + PB_SUFFIX, "empty": "empty" + PB_SUFFIX, "version2": "version2" + PB_SUFFIX, "wrongtype": "wrongtype" + PB_SUFFIX}
    samples += [
        Sample("perf-complete", "PB 8.3", "The complete session: 3250 frames at 50 FPS in three scenes. No finding of performance_budget.",
               {PB_FILE: captures["complete"]}, module="performance_budget", expected={"codes": []}),
        Sample("perf-broken", "PB 8.4", "The same session with five faults: two freezes in the forest, 25 FPS for 150 frames and 3400 draw calls in the boss "
               "arena, a clock gap and a memory leak in the forest (the 5 findings of the document).", pb_broken_tree, module="performance_budget",
               expected={"codes": pb_broken_codes}),
        Sample("perf-wrapped", "PB 8.5", "The broken capture packed from the folder Racer-0.2/ with a __MACOSX entry beside it: the findings of 8.4 "
               "with the prefix on the path (a zip only).",
               {**wrapped(pb_broken_tree, PB_WRAPPER), "__MACOSX/._" + PB_FILE: lf("AppleDouble-resource-fork")},
               folder=False, module="performance_budget", expected={"codes": pb_broken_codes, "prefix": PB_WRAPPER + "/"}),
        Sample("perf-structure", "PB 8.6", "Four captures that are not what they should be: cut off (capture_invalid, syntax, line 1), a top-level array "
               "(wrong_type), a format version 2 (unsupported_version) and a valid one without a frame (capture_empty).",
               {pb_names["cut"]: lf(PB_CUT), pb_names["empty"]: lf(PB_EMPTY), pb_names["version2"]: lf(PB_VERSION_2), pb_names["wrongtype"]: lf(PB_WRONG_TYPE)},
               module="performance_budget", expected={"codes": pb_codes("capture_invalid", "capture_empty", "capture_invalid", "capture_invalid"),
                                                      "problems": ["syntax", None, "unsupported_version", "wrong_type"], "pointers": ["", None, "/formatVersion", ""],
                                                      "lines": [1, None, None, None]}),
        Sample("perf-many", "PB 8.6", "Seven valid captures of 8.1: the first six are judged, one finding says the seventh was not (captures_not_analyzed).",
               {f"capture-{n}{PB_SUFFIX}": lf(PB_SMALLEST) for n in range(1, 8)}, module="performance_budget",
               expected={"codes": pb_codes("captures_not_analyzed")}),
        Sample("perf-not-candidates", "PB 8.6", "Valid captures under names that are not candidates (letter case, no stem, another suffix, a manifest, "
               "__MACOSX, an AppleDouble file): the module is skipped.",
               {name: lf(PB_SMALLEST) for name in ("Playtest.Perf-Capture.JSON", PB_SUFFIX, "a" + PB_SUFFIX + ".txt", "__MACOSX/a" + PB_SUFFIX, "Saved/._a" + PB_SUFFIX)}
               | {MANIFEST_NAME: lf(MINIMAL)}, module="performance_budget", expected={"codes": [], "moduleStatus": "skipped"}),
        # Deflated on purpose: about 1000:1, the highly compressed path that B17 fixed (it used to read as unreadable).
        Sample("hostile-perf-too-large", "PB 8.6", "A capture of 8 MiB + 1 bytes (the limit is 8 MiB): too_large.",
               {"big" + PB_SUFFIX: pb_hostile_too_large()}, folder=False, deflate=True, hostile=True, module="performance_budget",
               expected={"codes": pb_codes("capture_invalid"), "problems": ["too_large"], "pointers": [""]}),
        Sample("hostile-perf-too-many-frames", "PB 8.6", "A capture of 250001 frames (the limit is 250000): too_many_items.",
               {"many-frames" + PB_SUFFIX: pb_hostile_too_many_frames()}, folder=False, deflate=True, hostile=True, module="performance_budget",
               expected={"codes": pb_codes("capture_invalid"), "problems": ["too_many_items"], "pointers": ["/frames"]}),
    ]
    logs = ac_logs()
    ac_codes = lambda *names: [AC_PREFIX + name for name in names]  # noqa: E731
    ac_broken_codes = [f["code"] for f in ac_broken_findings()]
    ac_broken_tree = {AC_FILE: logs["broken"]}
    ac_names = {"cut": "cut" + AC_SUFFIX, "empty": "empty" + AC_SUFFIX, "version2": "version2" + AC_SUFFIX, "wrongtype": "wrongtype" + AC_SUFFIX}
    samples += [
        Sample("audio-complete", "AC 8.3", "The complete session: every essential cue has its alternative, on time and on the right side. No finding of "
               "audio_cues.", {AC_FILE: logs["complete"]}, module="audio_cues", expected={"codes": []}),
        Sample("audio-broken", "AC 8.4", "The same dungeon with the faults: a footstep whose direction is lost twice and once missed, an objective sound "
               "missed twice of three, a timer that is never covered, a cue with no alternative and a boss that never roars (the 6 findings of the document).",
               ac_broken_tree, module="audio_cues", expected={"codes": ac_broken_codes}),
        Sample("audio-wrapped", "AC 8.5", "The broken log packed from the folder Dungeon-0.3/ with a __MACOSX entry beside it: the findings of 8.4 "
               "with the prefix on the path (a zip only).",
               {**wrapped(ac_broken_tree, AC_WRAPPER), "__MACOSX/._" + AC_FILE: lf("AppleDouble-resource-fork")},
               folder=False, module="audio_cues", expected={"codes": ac_broken_codes, "prefix": AC_WRAPPER + "/"}),
        Sample("audio-structure", "AC 8.6", "Four logs that are not what they should be: cut off (log_invalid, syntax, line 1), a top-level array "
               "(wrong_type), a format version 2 (unsupported_version) and a valid one without an audio event (log_empty).",
               {ac_names["cut"]: lf(AC_CUT), ac_names["empty"]: lf(AC_EMPTY), ac_names["version2"]: lf(AC_VERSION_2), ac_names["wrongtype"]: lf(AC_WRONG_TYPE)},
               module="audio_cues", expected={"codes": ac_codes("log_invalid", "log_empty", "log_invalid", "log_invalid"),
                                              "problems": ["syntax", None, "unsupported_version", "wrong_type"], "pointers": ["", None, "/formatVersion", ""],
                                              "lines": [1, None, None, None]}),
        Sample("audio-many", "AC 8.6", "Seven valid logs of 8.1: the first six are judged, one finding says the seventh was not (logs_not_analyzed).",
               {f"log-{n}{AC_SUFFIX}": lf(AC_SMALLEST) for n in range(1, 8)}, module="audio_cues",
               expected={"codes": ac_codes("logs_not_analyzed")}),
        Sample("audio-not-candidates", "AC 8.6", "Valid logs under names that are not candidates (letter case, no stem, another suffix, a manifest, "
               "__MACOSX, an AppleDouble file): the module is skipped.",
               {name: lf(AC_SMALLEST) for name in ("Session.Audio-Cues.JSON", AC_SUFFIX, "a" + AC_SUFFIX + ".txt", "__MACOSX/a" + AC_SUFFIX, "Saved/._a" + AC_SUFFIX)}
               | {MANIFEST_NAME: lf(MINIMAL)}, module="audio_cues", expected={"codes": [], "moduleStatus": "skipped"}),
        # Deflated on purpose: over a size limit inside a zip is the highly compressed path that B17 fixed.
        Sample("hostile-audio-too-large", "AC 8.6", "A log of 8 MiB + 1 bytes (the limit is 8 MiB): too_large.",
               {"big" + AC_SUFFIX: ac_hostile_too_large()}, folder=False, deflate=True, hostile=True, module="audio_cues",
               expected={"codes": ac_codes("log_invalid"), "problems": ["too_large"], "pointers": [""]}),
        Sample("hostile-audio-too-many-audio-events", "AC 8.6", "A log of 100001 audio events (the limit is 100000): too_many_items.",
               {"many-audio" + AC_SUFFIX: ac_hostile_too_many(AC_MAX_AUDIO + 1, 0)}, folder=False, deflate=True, hostile=True, module="audio_cues",
               expected={"codes": ac_codes("log_invalid"), "problems": ["too_many_items"], "pointers": ["/audioEvents"]}),
        Sample("hostile-audio-too-many-visual-events", "AC 8.6", "A log of 150001 visual events (the limit is 150000): too_many_items.",
               {"many-visual" + AC_SUFFIX: ac_hostile_too_many(0, AC_MAX_VISUAL + 1)}, folder=False, deflate=True, hostile=True, module="audio_cues",
               expected={"codes": ac_codes("log_invalid"), "problems": ["too_many_items"], "pointers": ["/visualEvents"]}),
        Sample("hostile-audio-25-problems", "AC 8.6", "A log with 25 audio rows `[\"a\",0,0]`: 20 problems are reported, then more_problems.",
               {"problems" + AC_SUFFIX: lf("{" + AC_H + "," + AC_C + "," + AC_V + ',"audioEvents":[' + ",".join(['["a",0,0]'] * 25) + '],"visualEvents":[]}')},
               hostile=True, module="audio_cues",
               expected={"codes": ac_codes("log_invalid") * 21, "problems": [p for p, _ in ac_25_problems()],
                         "pointers": [q for _, q in ac_25_problems()]}),
    ]
    uc = uc_exports()
    uc_codes = lambda *names: [UC_PREFIX + name for name in names]  # noqa: E731
    uc_broken_codes = [f["code"] for f in uc_broken_findings()]
    uc_broken_tree = {UC_FILE: uc["broken"]}
    samples += [
        Sample("ui-complete", "UC 8.3", "The complete export: every pair passes its requirement (the large score text only because it is large) and none "
               "collapses under colour vision. No finding of ui_contrast.", {UC_FILE: uc["complete"]}, module="ui_contrast", expected={"codes": []}),
        Sample("ui-broken", "UC 8.4", "The same menu and HUD with the faults: three texts under their ratio (447, 407, 299 large), a divider at 1.57, and "
               "two pairs that pass in normal vision and collapse under protanopia (the 6 findings of the document).",
               uc_broken_tree, module="ui_contrast", expected={"codes": uc_broken_codes}),
        Sample("ui-wrapped", "UC 8.5", "The broken export packed from the folder Menu-0.4/ with a __MACOSX entry beside it: the findings of 8.4 "
               "with the prefix on the path (a zip only).",
               {**wrapped(uc_broken_tree, UC_WRAPPER), "__MACOSX/._" + UC_FILE: lf("AppleDouble-resource-fork")},
               folder=False, module="ui_contrast", expected={"codes": uc_broken_codes, "prefix": UC_WRAPPER + "/"}),
        Sample("ui-structure", "UC 8.6", "Four exports that are not what they should be: cut off (export_invalid, syntax, line 1), a top-level array "
               "(wrong_type), a format version 2 (unsupported_version) and a valid one with no element (export_empty).",
               {"cut" + UC_SUFFIX: lf(UC_CUT), "empty" + UC_SUFFIX: lf(UC_EMPTY), "version2" + UC_SUFFIX: lf(UC_VERSION_2),
                "wrongtype" + UC_SUFFIX: lf(UC_WRONG_TYPE)},
               module="ui_contrast", expected={"codes": uc_codes("export_invalid", "export_empty", "export_invalid", "export_invalid"),
                                               "problems": ["syntax", None, "unsupported_version", "wrong_type"], "pointers": ["", None, "/formatVersion", ""],
                                               "lines": [1, None, None, None]}),
        Sample("ui-many", "UC 8.6", "Five valid exports (one passing element each): the first four are judged, one finding says the fifth was not "
               "(exports_not_analyzed).",
               {f"export-{n}{UC_SUFFIX}": lf(UC_PASSING) for n in range(1, 6)}, module="ui_contrast",
               expected={"codes": uc_codes("exports_not_analyzed")}),
        Sample("ui-failing-5000", "UC 8.6", "One valid export of 5000 failing text elements (#777777 on white, 4.47 to 1): the first 200 get "
               "text_contrast_low and one findings_truncated says the rest were left out; the result describes 12 elements and counts the other 4988.",
               {UC_FAILING_FILE: uc_failing_document()}, module="ui_contrast",
               expected={"codes": uc_codes("text_contrast_low") * UC_MAX_FINDINGS + uc_codes("findings_truncated")}),
        Sample("ui-not-candidates", "UC 8.6", "Valid exports under names that are not candidates (letter case, no stem, another suffix, a manifest, "
               "__MACOSX, an AppleDouble file): the module is skipped.",
               {name: lf(UC_SMALLEST) for name in ("Menus.UI-Contrast.JSON", UC_SUFFIX, "a" + UC_SUFFIX + ".txt", "__MACOSX/a" + UC_SUFFIX, "Saved/._a" + UC_SUFFIX)}
               | {MANIFEST_NAME: lf(MINIMAL)}, module="ui_contrast", expected={"codes": [], "moduleStatus": "skipped"}),
        # Deflated on purpose: over a size limit inside a zip is the highly compressed path that B17 fixed.
        Sample("hostile-ui-too-large", "UC 8.6", "An export of 8 MiB + 1 bytes (the limit is 8 MiB): too_large.",
               {"big" + UC_SUFFIX: uc_hostile_too_large()}, folder=False, deflate=True, hostile=True, module="ui_contrast",
               expected={"codes": uc_codes("export_invalid"), "problems": ["too_large"], "pointers": [""]}),
        Sample("hostile-ui-too-many-screens", "UC 8.6", "An export of 101 screens (the limit is 100): too_many_items.",
               {"many-screens" + UC_SUFFIX: uc_hostile_too_many_screens()}, folder=False, deflate=True, hostile=True, module="ui_contrast",
               expected={"codes": uc_codes("export_invalid"), "problems": ["too_many_items"], "pointers": ["/screens"]}),
        Sample("hostile-ui-too-many-elements", "UC 8.6", "An export of 5001 elements in one screen (the limit is 5000): too_many_items.",
               {"many-elements" + UC_SUFFIX: uc_hostile_too_many_elements()}, folder=False, deflate=True, hostile=True, module="ui_contrast",
               expected={"codes": uc_codes("export_invalid"), "problems": ["too_many_items"], "pointers": ["/screens/0/elements"]}),
        Sample("hostile-ui-25-problems", "UC 8.6", "An export with 25 elements of kind label: 20 problems are reported, then more_problems.",
               {"problems" + UC_SUFFIX: uc_25_problems_document()}, hostile=True, module="ui_contrast",
               expected={"codes": uc_codes("export_invalid") * 21, "problems": [p for p, _ in uc_25_problems()],
                         "pointers": [q for _, q in uc_25_problems()]}),
    ]
    ls = ls_exports()
    ls_codes = lambda *names: [LS_PREFIX + name for name in names]  # noqa: E731
    ls_broken_codes = [f["code"] for f in ls_broken_findings()]
    ls_broken_tree = {LS_FILE: ls["broken"]}
    samples += [
        Sample("layout-complete", "LS 8.3", "The complete export: every judged element is inside the viewport, its safe area and its clip, no pair of "
               "buttons overlaps and every target is at least 24 px (the quest scrolled out of its list is not judged). No finding of layout_stress.",
               {LS_FILE: ls["complete"]}, module="layout_stress", expected={"codes": []}),
        Sample("layout-broken", "LS 8.4", "The same inventory and HUD with the faults of other resolutions: a button off the screen and clipped, an icon "
               "partly outside, a text that overflows, a text off its safe area, two buttons that overlap, one hidden under a pop-up and two that are too "
               "small (the 10 findings of the document).", ls_broken_tree, module="layout_stress", expected={"codes": ls_broken_codes}),
        Sample("layout-wrapped", "LS 8.5", "The broken export packed from the folder Menu-0.4/ with a __MACOSX entry beside it: the findings of 8.4 "
               "with the prefix on the path (a zip only).",
               {**wrapped(ls_broken_tree, LS_WRAPPER), "__MACOSX/._" + LS_FILE: lf("AppleDouble-resource-fork")},
               folder=False, module="layout_stress", expected={"codes": ls_broken_codes, "prefix": LS_WRAPPER + "/"}),
        Sample("layout-structure", "LS 8.6", "Four exports that are not what they should be: cut off (export_invalid, syntax, line 1), a top-level array "
               "(wrong_type), a format version 2 (unsupported_version) and a valid one with no element (export_empty).",
               {"cut" + LS_SUFFIX: lf(LS_CUT), "empty" + LS_SUFFIX: lf(LS_EMPTY), "version2" + LS_SUFFIX: lf(LS_VERSION_2),
                "wrongtype" + LS_SUFFIX: lf(LS_WRONG_TYPE)},
               module="layout_stress", expected={"codes": ls_codes("export_invalid", "export_empty", "export_invalid", "export_invalid"),
                                                 "problems": ["syntax", None, "unsupported_version", "wrong_type"], "pointers": ["", None, "/formatVersion", ""],
                                                 "lines": [1, None, None, None]}),
        Sample("layout-many", "LS 8.6", "Five valid exports (one passing element each): the first four are judged, one finding says the fifth was not "
               "(exports_not_analyzed).",
               {f"export-{n}{LS_SUFFIX}": lf(LS_PASSING) for n in range(1, 6)}, module="layout_stress",
               expected={"codes": ls_codes("exports_not_analyzed")}),
        Sample("layout-failing-5000", "LS 8.6", "One valid export of 5000 interactive buttons of 16 by 16 pixels in 20 layouts of 250 (24 px is the smallest "
               "target): the first 200 get a target_too_small, one finding says the rest were left out (findings_truncated).",
               {LS_FAILING_FILE: ls_failing_document()}, module="layout_stress",
               expected={"codes": ls_codes("target_too_small") * LS_MAX_FINDINGS + ls_codes("findings_truncated")}),
        Sample("layout-not-candidates", "LS 8.6", "Valid exports under names that are not candidates (letter case, no stem, another suffix, a manifest, "
               "__MACOSX, an AppleDouble file): the module is skipped.",
               {name: lf(LS_SMALLEST) for name in ("Menus.Layout-Stress.JSON", LS_SUFFIX, "a" + LS_SUFFIX + ".txt", "__MACOSX/a" + LS_SUFFIX, "Saved/._a" + LS_SUFFIX)}
               | {MANIFEST_NAME: lf(MINIMAL)}, module="layout_stress", expected={"codes": [], "moduleStatus": "skipped"}),
        # Deflated on purpose: over a size limit inside a zip is the highly compressed path that B17 fixed.
        Sample("hostile-layout-too-large", "LS 8.6", "An export of 8 MiB + 1 bytes (the limit is 8 MiB): too_large.",
               {"big" + LS_SUFFIX: ls_hostile_too_large()}, folder=False, deflate=True, hostile=True, module="layout_stress",
               expected={"codes": ls_codes("export_invalid"), "problems": ["too_large"], "pointers": [""]}),
        Sample("hostile-layout-too-many-layouts", "LS 8.6", "An export of 121 layouts (the limit is 120): too_many_items.",
               {"many-layouts" + LS_SUFFIX: ls_hostile_too_many_layouts()}, folder=False, deflate=True, hostile=True, module="layout_stress",
               expected={"codes": ls_codes("export_invalid"), "problems": ["too_many_items"], "pointers": ["/layouts"]}),
        Sample("hostile-layout-too-many-elements", "LS 8.6", "An export of 1001 elements in one layout (the limit is 1000): too_many_items.",
               {"many-elements" + LS_SUFFIX: ls_hostile_too_many_elements()}, folder=False, deflate=True, hostile=True, module="layout_stress",
               expected={"codes": ls_codes("export_invalid"), "problems": ["too_many_items"], "pointers": ["/layouts/0/elements"]}),
        Sample("hostile-layout-25-problems", "LS 8.6", "An export with 25 elements of kind label: 20 problems are reported, then more_problems.",
               {"problems" + LS_SUFFIX: ls_25_problems_document()}, hostile=True, module="layout_stress",
               expected={"codes": ls_codes("export_invalid") * 21, "problems": [p for p, _ in ls_25_problems()],
                         "pointers": [q for _, q in ls_25_problems()]}),
    ]
    ss = ss_sessions()
    ss_codes = lambda *names: [SS_PREFIX + name for name in names]  # noqa: E731
    ss_broken_codes = [f["code"] for f in ss_broken_findings()]
    ss_broken_tree = {SS_FILE: ss["broken"]}
    samples += [
        Sample("session-complete", "SS 8.3", "The complete session: the memory climbs during the warm-up and then only wobbles, the handles and the "
               "threads are flat. No finding of session_stability.",
               {SS_FILE: ss["complete"]}, module="session_stability", expected={"codes": []}),
        Sample("session-broken", "SS 8.4", "A leak of 15 MiB per minute from minute 10, a step of 512 MiB of GPU memory at minute 30, handles that grow "
               "and stop (cleared, with a hole in the data) and a resource of 12 minutes that is too short to judge (the 4 findings of the document).",
               ss_broken_tree, module="session_stability", expected={"codes": ss_broken_codes}),
        Sample("session-wrapped", "SS 8.5", "The broken session packed from the folder Soak-0.3/ with a __MACOSX entry beside it: the findings of 8.4 "
               "with the prefix on the path (a zip only).",
               {**wrapped(ss_broken_tree, SS_WRAPPER), "__MACOSX/._" + SS_FILE: lf("AppleDouble-resource-fork")},
               folder=False, module="session_stability", expected={"codes": ss_broken_codes, "prefix": SS_WRAPPER + "/"}),
        # Three files, not four: a run judges at most three (SS1), so a fourth candidate would only be counted in `logs_not_analyzed`.
        Sample("session-structure", "SS 8.6", "Three files that are not what they should be: cut off (log_invalid, syntax, line 1), a format version 2 "
               "(unsupported_version) and a valid one with no sample (log_empty).",
               {"cut" + SS_SUFFIX: lf(SS_CUT), "empty" + SS_SUFFIX: lf(SS_EMPTY), "version2" + SS_SUFFIX: lf(SS_VERSION_2)},
               module="session_stability", expected={"codes": ss_codes("log_invalid", "log_empty", "log_invalid"),
                                                     "problems": ["syntax", None, "unsupported_version"], "pointers": ["", None, "/formatVersion"],
                                                     "lines": [1, None, None]}),
        Sample("session-wrong-type", "SS 8.6", "One file that is a top-level array, not an object (log_invalid, wrong_type).",
               {"wrongtype" + SS_SUFFIX: lf(SS_WRONG_TYPE)}, module="session_stability",
               expected={"codes": ss_codes("log_invalid"), "problems": ["wrong_type"], "pointers": [""]}),
        Sample("session-many", "SS 8.6", "Four valid files (a flat resource of exactly 15 minutes each): the first three are judged, one finding says the "
               "fourth was not (logs_not_analyzed).",
               {f"log-{n}{SS_SUFFIX}": ss_passing() for n in range(1, 5)}, module="session_stability",
               expected={"codes": ss_codes("logs_not_analyzed")}),
        Sample("session-many-resources", "SS 5.2", "One valid file of 16 resources (the most a file may declare): 15 flat ones of exactly 15 minutes and a last one "
               "of two samples that is too short to judge (resource_not_judged); the result describes 12 of them, that one first, and says 4 are left out.",
               {SS_MANY_FILE: ss_many_resources_document()}, module="session_stability",
               expected={"codes": ss_codes("resource_not_judged")}),
        Sample("session-not-candidates", "SS 8.6", "Valid files under names that are not candidates (letter case, no stem, another suffix, a manifest, "
               "__MACOSX, an AppleDouble file): the module is skipped.",
               {name: lf(SS_SMALLEST) for name in ("Soak.Session-Stability.JSON", SS_SUFFIX, "a" + SS_SUFFIX + ".txt", "__MACOSX/a" + SS_SUFFIX, "Saved/._a" + SS_SUFFIX)}
               | {MANIFEST_NAME: lf(MINIMAL)}, module="session_stability", expected={"codes": [], "moduleStatus": "skipped"}),
        # Deflated on purpose: over a size limit inside a zip is the highly compressed path that B17 fixed.
        Sample("hostile-session-too-large", "SS 8.6", "A file of 8 MiB + 1 bytes (the limit is 8 MiB): too_large.",
               {"big" + SS_SUFFIX: ss_hostile_too_large()}, folder=False, deflate=True, hostile=True, module="session_stability",
               expected={"codes": ss_codes("log_invalid"), "problems": ["too_large"], "pointers": [""]}),
        Sample("hostile-session-too-many-samples", "SS 8.6", "A file of 50001 samples in one resource (the limit is 50000): too_many_items.",
               {"many-samples" + SS_SUFFIX: ss_hostile_too_many_samples()}, folder=False, deflate=True, hostile=True, module="session_stability",
               expected={"codes": ss_codes("log_invalid"), "problems": ["too_many_items"], "pointers": ["/resources/0/samples"]}),
        Sample("hostile-session-too-many-file-samples", "SS 8.6", "A file of four resources of 50000 samples and a fifth of 1, 200001 in all (the limit of "
               "the file is 200000): too_many_items.",
               {"many-file-samples" + SS_SUFFIX: ss_hostile_too_many_file_samples()}, folder=False, deflate=True, hostile=True, module="session_stability",
               expected={"codes": ss_codes("log_invalid"), "problems": ["too_many_items"], "pointers": ["/resources"]}),
        Sample("hostile-session-25-problems", "SS 8.6", "A file with 25 sample rows whose time is a string: 20 problems are reported, then more_problems.",
               {"problems" + SS_SUFFIX: ss_25_problems_document()}, hostile=True, module="session_stability",
               expected={"codes": ss_codes("log_invalid") * 21, "problems": [p for p, _ in ss_25_problems()],
                         "pointers": [q for _, q in ss_25_problems()]}),
    ]
    for sample in samples:
        if sample.folder and any(len(segment.encode()) > NAME_MAX for path in sample.tree for segment in path.split("/")):
            raise AssertionError(f"{sample.name}: a segment is longer than {NAME_MAX} bytes, so it cannot be a folder")
    names = [sample.name for sample in samples]
    if len(set(names)) != len(names):
        raise AssertionError("two samples have the same name")
    return samples


# --- what the UI must show for each sample (task X8, `make e2e`): the one source of truth, next to the samples ----------
# docs/manifest.md 8.3 and 8.4 (the result document of Build Integrity) and docs/input-sequence.md 8.3 to 8.6.
BI_STATUSES = ("ok", "missing", "optional_missing", "size_mismatch", "hash_mismatch", "case_mismatch", "skipped", "unverified")


def bi_counts(**counts):
    return {name: counts.get(name, 0) for name in BI_STATUSES}


def finding(code, severity, path):
    return {"code": code, "severity": severity, "path": path}


def bi_result(state, expected=0, unexpected=0, broken=0, hashed=0, statuses=None, groups=None):
    return {"state": state, "expected": expected, "unexpected": unexpected, "broken": broken, "hashedBytes": hashed,
            "statuses": statuses or bi_counts(), "groups": groups or {}}


BI_COMPLETE = bi_result("ok", 7, 0, 0, 182, bi_counts(ok=7), {
    "audio": bi_counts(ok=2), "data": bi_counts(ok=2), "executable": bi_counts(ok=1), "graphics": bi_counts(ok=1), "shaders": bi_counts(ok=1)})
BI_BROKEN = bi_result("ok", 7, 1, 2, 119, bi_counts(ok=2, missing=1, optional_missing=1, size_mismatch=1, hash_mismatch=1, case_mismatch=1), {
    "audio": bi_counts(missing=1, case_mismatch=1), "data": bi_counts(ok=1, optional_missing=1), "executable": bi_counts(ok=1),
    "graphics": bi_counts(size_mismatch=1), "shaders": bi_counts(hash_mismatch=1)})


def bi_broken_findings(prefix=""):
    bi = "build_integrity."
    return [finding(bi + "file_case_mismatch", "high", prefix + "Starfall_Data/audio/sfx_jump.ogg"),
            finding(bi + "file_missing", "high", prefix + "Starfall_Data/audio/theme.ogg"),
            finding(bi + "broken_reference", "high", prefix + "Starfall_Data/level0"),
            finding(bi + "broken_reference", "high", prefix + "Starfall_Data/level0"),
            finding(bi + "file_hash_mismatch", "high", prefix + "Starfall_Data/shaders/lit.shader"),
            finding(bi + "file_size_mismatch", "high", prefix + "Starfall_Data/textures/hero.png"),
            finding(bi + "unexpected_file", "low", prefix + "Thumbs.db")]


def is_recording(path, state, events=0, applied=0, name=None, profile=None, curves=0):
    return {"path": path, "state": state, "name": name, "profile": profile, "events": events, "applied": applied, "curves": curves}


def is_result(found, analyzed, recordings):
    return {"found": found, "analyzed": analyzed, "recordings": recordings}


def is_session_recording(path, profile):
    return is_recording(path, "ok", IS_DOC_FILES[profile][2], IS_DOC_FILES[profile][3], "Racer calibration", IS_PROFILES[profile][0], curves=2)


def is_broken_findings(prefix=""):
    a, b = prefix + "session-a" + IS_SUFFIX, prefix + "session-b" + IS_SUFFIX
    return [finding(IS_PREFIX + "axes_dead_zone_mismatch", "medium", a), finding(IS_PREFIX + "axes_range_mismatch", "low", a),
            finding(IS_PREFIX + "axis_asymmetric", "low", a), finding(IS_PREFIX + "dead_zone_large", "medium", a),
            finding(IS_PREFIX + "dead_zone_small", "medium", b), finding(IS_PREFIX + "dead_zone_small", "medium", b),
            finding(IS_PREFIX + "input_ignored", "high", b), finding(IS_PREFIX + "response_slow", "medium", b)]


def is_broken_result(prefix=""):
    return is_result(2, 2, [is_session_recording(prefix + "session-a" + IS_SUFFIX, "a"), is_session_recording(prefix + "session-b" + IS_SUFFIX, "b")])


# --- docs/performance-budget.md 8.3 to 8.6: what the UI must show for the Performance Budget samples (task X14) -----------
# THE SWITCH. True since stage 2 of X14: the backend module (B14, B15) and the UI (F11) exist, so e2e_plan() appends pb_plan() and the
# e2e spec, the smoke and scenario.py read the same plan; samples.json says so (`performanceBudget.wired`). The version of the document
# is a constant here (the samples container has no docs/ folder); a test compares it with the document's own version row.
PB_WIRED = True
PB_DOC_VERSION = "0.1.2"


def pb_finding(code, severity, path, **params):
    """A finding with the params the document gives (8.4, 8.6); `path` None is the run itself."""
    return {"code": PB_PREFIX + code, "severity": severity, "path": path, "params": params}


def pb_capture(path, state, frames=0, markers=0, duration=0, name=None, scenes=(), charts=False):
    """One entry of the result's `captures` (5.2): the scene ids in the order the UI lists them (scenes with findings first). `charts`: the
    capture is long enough (the two sessions of 8.2) for the frame-time timeline of each scene to be pinned (the tiny captures of 8.1 are not)."""
    return {"path": path, "state": state, "name": name, "frames": frames, "markers": markers, "durationMs": duration, "scenes": list(scenes), "charts": charts}


def pb_result(found, analyzed, captures):
    return {"capturesTotal": found, "capturesAnalyzed": analyzed, "captures": captures}


def pb_broken_findings(prefix=""):
    """8.4, in the canonical order of the core: path, line, code, params (ids omitted)."""
    path = prefix + PB_FILE
    return [
        pb_finding("capture_gap", "medium", path, firstFrameIndex=3051, gaps=1, longestGapMs=1000, sceneId="boss_arena", startMs=65280),
        pb_finding("draw_calls_over", "medium", path, drawCallsP95=3400, firstFrameIndex=2630, maxDrawCalls=3000, peakDrawCalls=3400,
                   sceneId="boss_arena", startMs=52860),
        pb_finding("frame_spikes", "medium", path, firstFrameIndex=300, maxSpikes=0, sceneId="forest", spikeFrames=2, spikeMs=100,
                   startMs=6000, worstFrameMs=150),
        pb_finding("low_fps_sustained", "medium", path, firstFrameIndex=2652, longestLowFpsMs=6320, lowFpsRuns=1, lowestFps=25, minFps=45,
                   sceneId="boss_arena", startMs=53340, sustainMs=2000),
        pb_finding("memory_growth", "medium", path, firstFrameIndex=250, growthBytesPerMinute=157286400, maxGrowthBytesPerMinute=62914560,
                   memoryEndBytes=727711744, memoryStartBytes=633339904, sceneId="forest", startMs=5000),
    ]


def pb_broken_result(prefix=""):
    return pb_result(1, 1, [pb_capture(prefix + PB_FILE, "ok", 3250, 3, 69260, "Racer playtest", ("forest", "boss_arena", "menu"), True)])


def pb_plan():
    """The runs for the Performance Budget samples, in the shape of e2e_plan() (the same keys, plus `pb`): the sample and how it is given,
    the modules ticked, the findings (code, severity, path, params), the panel and the status of each module row."""
    only_pb = ["performance_budget"]
    others = {"build_integrity": "skipped", "input_sequence": "skipped"}  # not ticked: they do not run
    rows = {**others, "performance_budget": "completed"}
    invalid = lambda path, problem, pointer, **extra: pb_finding("capture_invalid", "high", path, captureProblem=problem, capturePointer=pointer, **extra)  # noqa: E731
    complete = pb_result(1, 1, [pb_capture(PB_FILE, "ok", 3250, 3, 65000, "Racer playtest", ("menu", "forest", "boss_arena"), True)])
    structure = [invalid("cut" + PB_SUFFIX, "syntax", ""), pb_finding("capture_empty", "medium", "empty" + PB_SUFFIX),
                 invalid("version2" + PB_SUFFIX, "unsupported_version", "/formatVersion"), invalid("wrongtype" + PB_SUFFIX, "wrong_type", "")]
    structure_result = pb_result(4, 4, [pb_capture("cut" + PB_SUFFIX, "invalid"), pb_capture("empty" + PB_SUFFIX, "empty"),
                                        pb_capture("version2" + PB_SUFFIX, "invalid"), pb_capture("wrongtype" + PB_SUFFIX, "invalid")])
    many = pb_result(7, 6, [pb_capture(f"capture-{n}{PB_SUFFIX}", "ok", 4, 2, 80, "Boss fight, first try", ("forest", "boss_arena")) for n in range(1, 7)])
    runs = [
        ("perf-complete", "folder", only_pb, [], complete, rows),
        ("perf-complete", "zip", only_pb, [], complete, rows),
        ("perf-broken", "folder", only_pb, pb_broken_findings(), pb_broken_result(), rows),
        ("perf-broken", "zip", only_pb, pb_broken_findings(), pb_broken_result(), rows),
        ("perf-wrapped", "zip", only_pb, pb_broken_findings(PB_WRAPPER + "/"), pb_broken_result(PB_WRAPPER + "/"), rows),
        ("perf-structure", "folder", only_pb, structure, structure_result, rows),
        ("perf-many", "folder", only_pb, [pb_finding("captures_not_analyzed", "medium", None, capturesTotal=7, maxCaptures=6)], many, rows),
        ("perf-many", "zip", only_pb, [pb_finding("captures_not_analyzed", "medium", None, capturesTotal=7, maxCaptures=6)], many, rows),
        ("perf-not-candidates", "folder", only_pb, [], None, {**others, "performance_budget": "skipped"}),
    ]
    return [{"sample": sample, "kind": kind, "modules": modules, "findings": found, "pb": panel, "moduleStatus": status}
            for sample, kind, modules, found, panel, status in runs]


# --- docs/audio-cues.md 8.3 to 8.6: what the Audio Cues samples must give (task X15) -----------------------------------------
# THE SWITCH. True since stage 2 of X15: the backend module (B20, B21) and the UI (F13) exist, so e2e_plan() appends ac_plan() and the
# module rows of the older runs gain `audio_cues`; the e2e spec, the smoke and scenario.py read the same plan, and samples.json says so
# (`audioCues.wired`). The version of the document is a constant here (the samples container has no docs/ folder); a test compares it
# with the document's own version row.
AC_WIRED = True
AC_DOC_VERSION = "0.1.2"


def ac_finding(code, severity, path, **params):
    """A finding with the params the document gives (8.4, 8.6); `path` None is the run itself."""
    return {"code": AC_PREFIX + code, "severity": severity, "path": path, "params": params}


def ac_broken_findings(prefix=""):
    """8.4, in the canonical order of the core: path, line, code, params (ids omitted)."""
    path = prefix + AC_FILE
    return [
        ac_finding("cue_direction_lost", "medium", path, cueId="enemy_footstep_near", directionLost=2, firstOccurrenceIndex=5, firstOccurrenceMs=20000,
                   maxUncoveredPermille=0, occurrences=6, windowMs=200),
        ac_finding("cue_never_covered", "high", path, cueId="timer_expired", firstOccurrenceIndex=18, firstOccurrenceMs=55000, occurrences=1, windowMs=200),
        ac_finding("cue_not_exercised", "low", path, cueId="boss_roar"),
        ac_finding("cue_sometimes_missed", "medium", path, cueId="enemy_footstep_near", firstOccurrenceIndex=12, firstOccurrenceMs=40000,
                   maxUncoveredPermille=0, missed=1, occurrences=6, windowMs=200),
        ac_finding("cue_sometimes_missed", "high", path, cueId="objective_complete", firstOccurrenceIndex=14, firstOccurrenceMs=45000,
                   maxUncoveredPermille=0, missed=2, occurrences=3, windowMs=200),
        ac_finding("cue_without_alternative", "high", path, cueId="low_health_beep", occurrences=4),
    ]


def ac_cue(cue, directional, window, alternatives, occurrences, covered, lost, missed, times):
    """One cue card of the page (5.2): the counts of its classes and the first uncovered times (whole ms from the origin)."""
    return {"id": cue, "directional": directional, "windowMs": window, "alternatives": alternatives, "occurrences": occurrences,
            "covered": covered, "directionLost": lost, "missed": missed, "uncoveredMs": times}


def ac_log(path, state, cues=(), name=None, declared=(0, 0), events=(0, 0), flavor=0, duration=0):
    """One entry of the result's `logs` (5.2). `marks`: the distinct uncovered times of the cards (the lines under the timeline) and `gapSlots`:
    the slices of the timeline that hold an uncovered occurrence (the bands behind it); both are counted on the page."""
    times = sorted({ms for cue in cues for ms in cue["uncoveredMs"]})
    slots = {min(15, ms * 16 // duration) for ms in times} if duration else set()
    return {"path": path, "state": state, "name": name, "declaredCues": declared[0], "declaredVisuals": declared[1], "audioEvents": events[0],
            "visualEvents": events[1], "flavorOccurrences": flavor, "durationMs": duration, "cues": list(cues),
            "timeline": state == "ok", "marks": len(times), "gapSlots": len(slots) if state == "ok" else 0}


def ac_result(found, analyzed, logs):
    return {"logsTotal": found, "logsAnalyzed": analyzed, "logs": logs}


def ac_complete_result():
    """8.3: four cards, in the order of the log (no finding), every occurrence covered."""
    cues = [ac_cue("enemy_footstep_near", True, 200, 1, 4, 4, 0, 0, []), ac_cue("objective_complete", False, 200, 2, 2, 2, 0, 0, []),
            ac_cue("door_open", False, 500, 1, 2, 2, 0, 0, []), ac_cue("timer_expired", False, 200, 1, 1, 1, 0, 0, [])]
    return ac_result(1, 1, [ac_log(AC_FILE, "ok", cues, "Dungeon run", (5, 5), (13, 11), 4, 55000)])


def ac_broken_result(prefix=""):
    """8.4: the five cues with a finding in the order of the log, then door_open."""
    cues = [ac_cue("enemy_footstep_near", True, 200, 1, 6, 3, 2, 1, [20000, 30000, 40000]),
            ac_cue("objective_complete", False, 200, 2, 3, 1, 0, 2, [45000, 58000]),
            ac_cue("timer_expired", False, 200, 1, 1, 0, 0, 1, [55000]),
            ac_cue("low_health_beep", False, 200, 0, 4, 0, 0, 4, [12000, 22000, 33000, 43000]),
            ac_cue("boss_roar", False, 200, 1, 0, 0, 0, 0, []),
            ac_cue("door_open", False, 500, 1, 2, 2, 0, 0, [])]
    return ac_result(1, 1, [ac_log(prefix + AC_FILE, "ok", cues, "Dungeon run", (7, 6), (20, 11), 4, 58000)])


def ac_plan():
    """The runs for the Audio Cues samples, in the shape of e2e_plan() (the same keys, plus `ac`, the panel): the sample and how it is given, the
    modules ticked, the findings (code, severity, path, params), the numbers the page shows and the status of each module row."""
    only_ac = ["audio_cues"]
    others = {"build_integrity": "skipped", "input_sequence": "skipped", "performance_budget": "skipped"}  # not ticked: they do not run
    rows = {**others, "audio_cues": "completed"}
    invalid = lambda path, problem, pointer: ac_finding("log_invalid", "high", path, logProblem=problem, logPointer=pointer)  # noqa: E731
    structure = [invalid("cut" + AC_SUFFIX, "syntax", ""), ac_finding("log_empty", "medium", "empty" + AC_SUFFIX),
                 invalid("version2" + AC_SUFFIX, "unsupported_version", "/formatVersion"), invalid("wrongtype" + AC_SUFFIX, "wrong_type", "")]
    # The empty log is valid: it declares its catalogue (8.6 `C` and `V`: one cue, one visual) and has no audio event.
    structure_result = ac_result(4, 4, [ac_log("cut" + AC_SUFFIX, "invalid"), ac_log("empty" + AC_SUFFIX, "empty", declared=(1, 1)),
                                        ac_log("version2" + AC_SUFFIX, "invalid"), ac_log("wrongtype" + AC_SUFFIX, "invalid")])
    not_analyzed = [ac_finding("logs_not_analyzed", "medium", None, logsTotal=7, maxLogs=6)]
    # 8.1: the smallest log is ok with no finding; the second footstep is missed (a statistic, not a finding: two occurrences).
    small = [ac_cue("enemy_footstep_near", True, 200, 1, 2, 1, 0, 1, [2000])]
    many = ac_result(7, 6, [ac_log(f"log-{n}{AC_SUFFIX}", "ok", small, "Tutorial, first try", (2, 1), (3, 1), 1, 2000) for n in range(1, 7)])
    runs = [
        ("audio-complete", "folder", [], ac_complete_result(), rows),
        ("audio-complete", "zip", [], ac_complete_result(), rows),
        ("audio-broken", "folder", ac_broken_findings(), ac_broken_result(), rows),
        ("audio-broken", "zip", ac_broken_findings(), ac_broken_result(), rows),
        ("audio-wrapped", "zip", ac_broken_findings(AC_WRAPPER + "/"), ac_broken_result(AC_WRAPPER + "/"), rows),
        ("audio-structure", "folder", structure, structure_result, rows),
        ("audio-many", "folder", not_analyzed, many, rows),
        ("audio-many", "zip", not_analyzed, many, rows),
        ("audio-not-candidates", "folder", [], None, {**others, "audio_cues": "skipped"}),
    ]
    return [{"sample": sample, "kind": kind, "modules": only_ac, "findings": found, "ac": panel, "moduleStatus": status}
            for sample, kind, found, panel, status in runs]


# --- docs/ui-contrast.md 8.3 to 8.6: what the UI Contrast samples must give (task X16) ----------------------------------------
# THE SWITCH. True since stage 2 of X16: the backend module (B25, B26) and the UI (F15) exist, so e2e_plan() appends uc_plan() and the
# module rows of the older runs gain `ui_contrast`; the e2e spec, the smoke and scenario.py read the same plan, and samples.json says so
# (`uiContrast.wired`). The version of the document is a constant here (the generator has no docs/ folder); a test compares it with the
# document's own version row.
UC_WIRED = True
UC_DOC_VERSION = "0.1.2"
# 8.6: one valid export of 5000 failing text elements (`#777777` on white, 16 px: 4.47, under the 4.5 of normal text), the biggest one a
# run can judge: 200 findings and the one that says the rest were left out.
UC_FAILING_FILE = "failing" + UC_SUFFIX
UC_FAILING_ELEMENTS = 5000
UC_MAX_FINDINGS = 200  # 4.6 (UC6): the findings of the rules kept per export
UC_MAX_ITEMS = 12  # 5.2: the elements described per export
UC_MODES = ("protanopia", "deuteranopia", "tritanopia")


def uc_finding(code, severity, path, **params):
    """A finding with the params the document gives (8.4, 8.6); `path` None is the run itself."""
    return {"code": UC_PREFIX + code, "severity": severity, "path": path, "params": params}


def uc_broken_findings(prefix=""):
    """8.4, in the canonical order of the core: path, line, code, params (ids omitted)."""
    path = prefix + UC_FILE
    return [
        uc_finding("component_contrast_low", "high", path, elementId="divider", ratioHundredths=157, requiredHundredths=300, screenId="main_menu"),
        uc_finding("cvd_collapse", "medium", path, elementId="danger_label", ratioHundredths=525, requiredHundredths=450, screenId="hud",
                   simulatedRatioHundredths=328, visionMode="protanopia"),
        uc_finding("cvd_collapse", "high", path, elementId="health_icon", ratioHundredths=302, requiredHundredths=300, screenId="hud",
                   simulatedRatioHundredths=181, visionMode="protanopia"),
        uc_finding("text_contrast_low", "high", path, elementId="caption_large", ratioHundredths=299, requiredHundredths=300, screenId="settings",
                   sizeClass="large"),
        uc_finding("text_contrast_low", "medium", path, elementId="error_text", ratioHundredths=407, requiredHundredths=450, screenId="main_menu",
                   sizeClass="normal"),
        uc_finding("text_contrast_low", "medium", path, elementId="label_hint", ratioHundredths=447, requiredHundredths=450, screenId="settings",
                   sizeClass="normal"),
    ]


def uc_item(screen, ident, kind, size, fg, bg, ratio, required, passes, simulated=None):
    """One element card (5.2 `items`). `simulated`: mode -> (fg, bg, ratio, collapses); None: the pair is the same under every mode."""
    modes = simulated or {mode: (fg, bg, ratio, False) for mode in UC_MODES}
    return {"screenId": screen, "id": ident, "kind": kind, "sizeClass": size, "fg": fg, "bg": bg, "ratioHundredths": ratio,
            "requiredHundredths": required, "passes": passes,
            "simulated": {mode: {"fg": a, "bg": b, "ratioHundredths": c, "collapses": d} for mode, (a, b, c, d) in modes.items()}}


def uc_export_entry(path, state, name=None, counts=(0, 0, 0, 0), failing=(0, 0), collapsing=(0, 0, 0), worst=None, screens=(), screens_omitted=0,
                    items=(), items_omitted=0, labeled=True):
    """One entry of the result's `exports` (5.2); `counts`: screens, text, component and exempt elements. An invalid export has no `export`."""
    return {"path": path, "state": state, "export": {"name": name, "engine": None, "build": None} if labeled else None,
            "screens": counts[0], "textElements": counts[1], "componentElements": counts[2], "exemptElements": counts[3],
            "failingText": failing[0], "failingComponent": failing[1], "collapsing": dict(zip(UC_MODES, collapsing)),
            "worstRatioHundredths": worst, "screenList": [{"id": a, "judged": b, "failing": c, "collapsing": d} for a, b, c, d in screens],
            "screensOmitted": screens_omitted, "items": list(items), "itemsOmitted": items_omitted}


def uc_result(total, analyzed, exports):
    """The `document` of the result: the thresholds are those of level AA (3.3)."""
    return {"exportsTotal": total, "exportsAnalyzed": analyzed, "exports": exports,
            "thresholds": {"level": "AA", "textHundredths": 450, "largeTextHundredths": 300, "componentHundredths": 300}}


def uc_complete_result():
    """8.3: eight elements in the order of the file (no finding, so no reordering), all passing, none collapsing."""
    sim = lambda a, b, c: {"protanopia": a + (False,), "deuteranopia": b + (False,), "tritanopia": c + (False,)}  # noqa: E731
    items = [
        uc_item("main_menu", "title", "text", "large", "#ffffff", "#202020", 1629, 300, True),
        uc_item("main_menu", "subtitle", "text", "normal", "#e0e0e0", "#202020", 1234, 450, True),
        uc_item("main_menu", "play_label", "text", "normal", "#202020", "#e0e0e0", 1234, 450, True),
        uc_item("main_menu", "play_border", "component", None, "#e0e0e0", "#202020", 1234, 300, True),
        uc_item("hud", "health_text", "text", "normal", "#00ff00", "#000000", 1530, 450, True,
                sim(("#ffe500", "#000000", 1649), ("#efd63a", "#000000", 1434), ("#00f7d9", "#000000", 1531))),
        uc_item("hud", "ammo_text", "text", "normal", "#d2d2d2", "#202020", 1077, 450, True),
        uc_item("hud", "score_text", "text", "large", "#949494", "#ffffff", 303, 300, True),
        uc_item("hud", "health_icon", "component", None, "#ff0000", "#000000", 525, 300, True,
                sim(("#6d5f00", "#000000", 328), ("#a39000", "#000000", 656), ("#ff000f", "#000000", 525))),
    ]
    return uc_result(1, 1, [uc_export_entry(UC_FILE, "ok", "Menu and HUD", (2, 6, 2, 1), worst=303, items=items,
                                            screens=[("main_menu", 4, 0, 0), ("hud", 4, 0, 0)])])


def uc_broken_result(prefix=""):
    """8.4: the nine elements in the order of the document (the six with a finding first, in the order of the file), three screens."""
    sim = lambda a, b, c: {"protanopia": a, "deuteranopia": b, "tritanopia": c}  # noqa: E731
    items = [
        uc_item("main_menu", "error_text", "text", "normal", "#ff0000", "#202020", 407, 450, False,
                sim(("#6d5f00", "#202020", 254, False), ("#a39000", "#202020", 509, False), ("#ff000f", "#202020", 408, False))),
        uc_item("main_menu", "divider", "component", None, "#404040", "#202020", 157, 300, False),
        uc_item("hud", "danger_label", "text", "normal", "#ff0000", "#000000", 525, 450, True,
                sim(("#6d5f00", "#000000", 328, True), ("#a39000", "#000000", 656, False), ("#ff000f", "#000000", 525, False))),
        uc_item("hud", "health_icon", "component", None, "#ff0000", "#004000", 302, 300, True,
                sim(("#6d5f00", "#423900", 181, True), ("#a39000", "#3b3407", 390, False), ("#ff000f", "#003e35", 303, False))),
        uc_item("settings", "label_hint", "text", "normal", "#777777", "#ffffff", 447, 450, False),
        uc_item("settings", "caption_large", "text", "large", "#959595", "#ffffff", 299, 300, False),
        uc_item("main_menu", "title", "text", "large", "#ffffff", "#202020", 1629, 300, True),
        uc_item("main_menu", "play_border", "component", None, "#e0e0e0", "#202020", 1234, 300, True),
        uc_item("settings", "label_ok", "text", "normal", "#767676", "#ffffff", 454, 450, True),
    ]
    return uc_result(1, 1, [uc_export_entry(prefix + UC_FILE, "ok", "Menu, HUD and settings", (3, 6, 3, 1), (3, 1), (2, 0, 0), 157, items=items,
                                            screens=[("main_menu", 4, 2, 0), ("hud", 2, 0, 2), ("settings", 3, 2, 0)])])


def uc_failing_findings():
    """8.6: 200 `text_contrast_low` (the first 200 elements of the file) and one `findings_truncated` on the export."""
    found = [uc_finding("text_contrast_low", "medium", UC_FAILING_FILE, elementId=f"e{n}", ratioHundredths=447, requiredHundredths=450, screenId="a",
                        sizeClass="normal") for n in range(UC_MAX_FINDINGS)]
    return found + [uc_finding("findings_truncated", "medium", UC_FAILING_FILE, maxFindings=UC_MAX_FINDINGS, findingsTotal=UC_FAILING_ELEMENTS)]


def uc_failing_result():
    """8.6: 5000 failing text elements: the first 12 are described, the rest counted (`itemsOmitted` 4988)."""
    items = [uc_item("a", f"e{n}", "text", "normal", "#777777", "#ffffff", 447, 450, False) for n in range(UC_MAX_ITEMS)]
    return uc_result(1, 1, [uc_export_entry(UC_FAILING_FILE, "ok", None, (1, UC_FAILING_ELEMENTS, 0, 0), (UC_FAILING_ELEMENTS, 0), worst=447,
                                            items=items, items_omitted=UC_FAILING_ELEMENTS - UC_MAX_ITEMS,
                                            screens=[("a", UC_FAILING_ELEMENTS, UC_FAILING_ELEMENTS, 0)])])


def uc_failing_document():
    """8.6: one screen `a` of 5000 elements `e0` to `e4999` (a valid export, about 0.35 MB)."""
    elements = ",".join('{"id":"e%d","kind":"text","fg":"#777777","bg":"#ffffff","sizePx":16}' % n for n in range(UC_FAILING_ELEMENTS))
    return lf("{" + UC_H + ',"screens":[{"id":"a","elements":[' + elements + "]}]}")


def uc_plan():
    """The runs for the UI Contrast samples, in the shape of e2e_plan() (the same keys, plus `uc`, the `document` of the result that the page draws
    from, 8.3 to 8.6): the sample and how it is given, the modules ticked, the findings (code, severity, path, params) and the status of each
    module row."""
    only_uc = ["ui_contrast"]
    others = {"build_integrity": "skipped", "input_sequence": "skipped", "performance_budget": "skipped", "audio_cues": "skipped"}  # not ticked
    rows = {**others, "ui_contrast": "completed"}
    invalid = lambda path, problem, pointer: uc_finding("export_invalid", "high", path, exportProblem=problem, exportPointer=pointer)  # noqa: E731
    structure = [invalid("cut" + UC_SUFFIX, "syntax", ""), uc_finding("export_empty", "medium", "empty" + UC_SUFFIX),
                 invalid("version2" + UC_SUFFIX, "unsupported_version", "/formatVersion"), invalid("wrongtype" + UC_SUFFIX, "wrong_type", "")]
    # The empty export is valid and has nothing to judge; an invalid one has no `export`, no count and no number (5.2 "What each task writes").
    structure_result = uc_result(4, 4, [
        uc_export_entry("cut" + UC_SUFFIX, "invalid", labeled=False), uc_export_entry("empty" + UC_SUFFIX, "empty", counts=(1, 0, 0, 0)),
        uc_export_entry("version2" + UC_SUFFIX, "invalid", labeled=False), uc_export_entry("wrongtype" + UC_SUFFIX, "invalid", labeled=False)])
    not_analyzed = [uc_finding("exports_not_analyzed", "medium", None, exportsTotal=5, maxExports=UC_MAX_EXPORTS)]
    # `ui-many`: the first four exports are judged; each has the one passing element `title` of 8.1 (white on black, 21 to 1; the rows of the
    # deuteranopia matrix sum to 0.999999 to 1.000001, so white loses 1e-6 and the simulated ratio is 20.99 to 1, still far above 4.5).
    passing = [uc_item("main_menu", "title", "text", "normal", "#ffffff", "#000000", 2100, 450, True,
                       {"protanopia": ("#ffffff", "#000000", 2100, False), "deuteranopia": ("#ffffff", "#000000", 2099, False),
                        "tritanopia": ("#ffffff", "#000000", 2100, False)})]
    many = uc_result(5, 4, [uc_export_entry(f"export-{n}{UC_SUFFIX}", "ok", None, (1, 1, 0, 0), worst=2100, items=passing,
                                            screens=[("main_menu", 1, 0, 0)]) for n in range(1, 5)])
    runs = [
        ("ui-complete", "folder", [], uc_complete_result(), rows),
        ("ui-complete", "zip", [], uc_complete_result(), rows),
        ("ui-broken", "folder", uc_broken_findings(), uc_broken_result(), rows),
        ("ui-broken", "zip", uc_broken_findings(), uc_broken_result(), rows),
        ("ui-wrapped", "zip", uc_broken_findings(UC_WRAPPER + "/"), uc_broken_result(UC_WRAPPER + "/"), rows),
        ("ui-structure", "folder", structure, structure_result, rows),
        ("ui-many", "folder", not_analyzed, many, rows),
        ("ui-many", "zip", not_analyzed, many, rows),
        ("ui-failing-5000", "folder", uc_failing_findings(), uc_failing_result(), rows),
        ("ui-not-candidates", "folder", [], None, {**others, "ui_contrast": "skipped"}),
    ]
    return [{"sample": sample, "kind": kind, "modules": only_uc, "findings": found, "uc": panel, "moduleStatus": status}
            for sample, kind, found, panel, status in runs]


# --- docs/layout-stress.md 8.3 to 8.6: what the Layout Stress samples must give (task X17) -----------------------------------
# THE SWITCH. True since stage 2 of X17: the backend module (B27, B28) and the UI (F16) exist, so e2e_plan() appends ls_plan() and the
# module rows of the older runs gain `layout_stress`; the e2e spec, the smoke and scenario.py read the same plan, and samples.json says so
# (`layoutStress.wired`). The version of the document is a constant here (the generator has no docs/ folder); a test compares it with the
# document's own version row.
LS_WIRED = True
LS_DOC_VERSION = "0.1.1"
# 8.6: one valid export of 5000 interactive buttons of 16 by 16 pixels on a grid with gaps (no pair overlaps), in 20 layouts of 250:
# `target_too_small` (medium: 2 * 16 = 32 >= 24) on every one, the biggest result a run can have: 200 findings and the one that says the rest
# were left out.
LS_FAILING_FILE = "failing" + LS_SUFFIX
LS_FAILING_LAYOUTS = 20
LS_FAILING_PER_LAYOUT = 250
LS_FAILING_ELEMENTS = LS_FAILING_LAYOUTS * LS_FAILING_PER_LAYOUT
LS_FAILING_COLUMNS = 25  # a grid of 25 columns and 10 rows at a pitch of 40 pixels: x 0 to 976, y 0 to 360
LS_FAILING_PITCH = 40
LS_MAX_FINDINGS = 200  # 4.9 (LS7): the findings kept per export
LS_MAX_RESULT_LAYOUTS = 8  # 5.2: the layouts described per export
LS_MAX_ITEMS = 4  # 5.2: the elements described per layout
LS_RULES = ("clipped", "covered", "offscreen", "outsideSafeArea", "outsideViewport", "overlap", "textOverflow", "tooSmall")
# 5.2 `issueBits`: the bit, the rule as the locale files and the page name it, and its key in `byRule`, in the order of the table.
LS_RULE_BITS = ((1, "offscreen", "offscreen"), (2, "outside_viewport", "outsideViewport"), (4, "outside_safe_area", "outsideSafeArea"),
                (8, "clipped", "clipped"), (16, "overlap", "overlap"), (32, "covered", "covered"), (64, "too_small", "tooSmall"),
                (128, "text_overflow", "textOverflow"))
LS_RULE_KEYS = tuple((rule, key) for _, rule, key in LS_RULE_BITS)


def ls_finding(code, severity, path, **params):
    """A finding with the params the document gives (8.4, 8.6); `path` None is the run itself."""
    return {"code": LS_PREFIX + code, "severity": severity, "path": path, "params": params}


def ls_broken_findings(prefix=""):
    """8.4, in the canonical order of the core: path, line, code, params as canonical JSON (ids included)."""
    path = prefix + LS_FILE
    wide = {"viewportWidthPx": 3440, "viewportHeightPx": 1440}
    hud = {"screenId": "hud", "viewportWidthPx": 1280, "viewportHeightPx": 720}
    return [
        ls_finding("element_clipped", "high", path, elementId="use_button", clippedPermille=1000, screenId="inventory", **wide),
        ls_finding("element_offscreen", "high", path, elementId="use_button", screenId="inventory", viewportWidthPx=1280, viewportHeightPx=720),
        ls_finding("element_outside_safe_area", "medium", path, elementId="health_text", outsideSafeAreaPermille=120, **hud),
        ls_finding("element_outside_viewport", "medium", path, elementId="item_icon", outsideViewportPermille=208, screenId="inventory", **wide),
        ls_finding("element_outside_viewport", "high", path, elementId="use_button", outsideViewportPermille=777, screenId="inventory", **wide),
        ls_finding("interactive_covered", "high", path, elementId="shop_button", coveringElementId="shop_popup_button", **hud),
        ls_finding("interactive_overlap", "medium", path, elementId="heal_button", otherElementId="buff_button", overlapPermille=400, **hud),
        ls_finding("target_too_small", "medium", path, elementId="menu_button", heightPx=20, requiredPx=24, widthPx=80, **hud),
        ls_finding("target_too_small", "high", path, elementId="mute_button", heightPx=10, requiredPx=24, widthPx=10, **hud),
        ls_finding("text_overflow", "medium", path, elementId="title", screenId="inventory", **wide),
    ]


def ls_box(ident, kind, interactive, x, y, w, h, bits):
    """One failing element of a layout of the result (5.2 `items`): the members as the document names them."""
    return {"id": ident, "kind": kind, "interactive": interactive, "x": x, "y": y, "w": w, "h": h, "issueBits": bits}


def ls_layout(screen, width, height, safe, judged, failing, items=(), omitted=0):
    """One entry of an export's `layouts` (5.2); `safe` is a rect or None."""
    return {"screenId": screen, "width": width, "height": height, "safeArea": safe, "judged": judged, "failing": failing, "items": list(items),
            "itemsOmitted": omitted}


def ls_entry(path, state, name=None, sizes=(0, 0, 0, 0, 0), failing=0, by_rule=None, layouts=(), omitted=0, labeled=True):
    """One entry of the result's `exports` (5.2); `sizes`: layouts, elements, judged, interactive and decor elements; `by_rule`: rule -> findings.
    An invalid export has no `export` and every number 0 (5.2 "What each task writes")."""
    counts = dict.fromkeys(LS_RULES, 0) | (by_rule or {})
    return {"path": path, "state": state, "export": {"name": name, "engine": None, "build": None} if labeled else None,
            "layoutsTotal": sizes[0], "elementsTotal": sizes[1], "judgedElements": sizes[2], "interactiveElements": sizes[3], "decorElements": sizes[4],
            "failingElements": failing, "byRule": counts, "layouts": list(layouts), "layoutsOmitted": omitted}


def ls_result(total, analyzed, exports):
    """The `document` of the result: the thresholds are those of level AA (3.3, 4.6)."""
    return {"exportsTotal": total, "exportsAnalyzed": analyzed, "exports": exports,
            "thresholds": {"level": "AA", "minTargetPx": 24, "overlapMinPercent": 10}}


def ls_complete_result():
    """8.3: three layouts, 19 elements (14 judged, 5 interactive, 2 decor), none failing."""
    return ls_result(1, 1, [ls_entry(LS_FILE, "ok", "Inventory and HUD", (3, 19, 14, 5, 2), layouts=[
        ls_layout("inventory", 1920, 1080, None, 4, 0),
        ls_layout("inventory", 3440, 1440, ls_rect(120, 0, 3200, 1440), 4, 0),
        ls_layout("hud", 1280, 720, ls_rect(64, 36, 1152, 648), 6, 0)])])


def ls_broken_result(prefix=""):
    """8.4: four layouts, the failing ones first (3440x1440 with 3, the HUD with 7 of which 4 are described, 1280x720 with 1, then 1920x1080)."""
    layouts = [
        ls_layout("inventory", 3440, 1440, ls_rect(120, 0, 3200, 1440), 4, 3, [
            ls_box("title", "text", False, 1140, 330, 400, 48, 128), ls_box("item_icon", "image", False, -20, 400, 96, 96, 2),
            ls_box("use_button", "button", True, 3400, 1040, 180, 56, 10)]),
        ls_layout("hud", 1280, 720, ls_rect(64, 36, 1152, 648), 7, 7, [
            ls_box("health_text", "text", False, 40, 36, 200, 32, 4), ls_box("heal_button", "button", True, 500, 600, 100, 48, 16),
            ls_box("buff_button", "button", True, 560, 600, 100, 48, 16), ls_box("shop_button", "button", True, 700, 500, 40, 40, 32)], 3),
        ls_layout("inventory", 1280, 720, None, 1, 1, [ls_box("use_button", "button", True, 1300, 600, 120, 56, 1)]),
        ls_layout("inventory", 1920, 1080, None, 4, 0)]
    rules = {"clipped": 1, "covered": 1, "offscreen": 1, "outsideSafeArea": 1, "outsideViewport": 2, "overlap": 1, "textOverflow": 1, "tooSmall": 2}
    return ls_result(1, 1, [ls_entry(prefix + LS_FILE, "ok", "Inventory and HUD, stressed", (4, 21, 16, 11, 2), 11, rules, layouts)])


def ls_grid(number):
    """The element `number` (0 to 249) of a layout of the failing export: its column and row on the grid, no pair sharing a pixel."""
    return (number % LS_FAILING_COLUMNS) * LS_FAILING_PITCH, (number // LS_FAILING_COLUMNS) * LS_FAILING_PITCH


def ls_failing_document():
    """8.6: 20 layouts `s0` to `s19` of 250 buttons `e0` to `e249` (ids repeat across layouts, which is allowed), a valid export of about 0.45 MB."""
    layouts = []
    for layout in range(LS_FAILING_LAYOUTS):
        buttons = ",".join('{"id":"e%d","kind":"button","interactive":true,"x":%d,"y":%d,"w":16,"h":16}' % ((n,) + ls_grid(n))
                           for n in range(LS_FAILING_PER_LAYOUT))
        layouts.append('{"screen":"s%d",' % layout + LS_V + ',"elements":[' + buttons + "]}")
    return lf("{" + LS_H + ',"layouts":[' + ",".join(layouts) + "]}")


def ls_failing_findings():
    """8.6: 200 `target_too_small` (the first 200 elements of the file: all of layout `s0` but the last 50) and one `findings_truncated`."""
    found = [ls_finding("target_too_small", "medium", LS_FAILING_FILE, elementId=f"e{n}", heightPx=16, requiredPx=24, screenId="s0",
                        viewportHeightPx=720, viewportWidthPx=1280, widthPx=16) for n in range(LS_MAX_FINDINGS)]
    return found + [ls_finding("findings_truncated", "medium", LS_FAILING_FILE, maxFindings=LS_MAX_FINDINGS, findingsTotal=LS_FAILING_ELEMENTS)]


def ls_failing_result():
    """8.6: 5000 failing elements: 8 layouts of 4 described elements (`itemsOmitted` 246), `layoutsOmitted` 12."""
    layouts = [ls_layout(f"s{n}", 1280, 720, None, LS_FAILING_PER_LAYOUT, LS_FAILING_PER_LAYOUT,
                         [ls_box(f"e{c}", "button", True, *ls_grid(c), 16, 16, 64) for c in range(LS_MAX_ITEMS)], LS_FAILING_PER_LAYOUT - LS_MAX_ITEMS)
               for n in range(LS_MAX_RESULT_LAYOUTS)]
    return ls_result(1, 1, [ls_entry(LS_FAILING_FILE, "ok", None, (LS_FAILING_LAYOUTS, LS_FAILING_ELEMENTS, LS_FAILING_ELEMENTS, LS_FAILING_ELEMENTS, 0),
                                     LS_FAILING_ELEMENTS, {"tooSmall": LS_FAILING_ELEMENTS}, layouts, LS_FAILING_LAYOUTS - LS_MAX_RESULT_LAYOUTS)])


def ls_plan():
    """The runs for the Layout Stress samples, in the shape of e2e_plan() (the same keys, plus `ls`, the `document` of the result that the page draws
    from, 8.3 to 8.6): the sample and how it is given, the modules ticked, the findings (code, severity, path, params) and the status of each
    module row (six modules)."""
    only_ls = ["layout_stress"]
    others = {"build_integrity": "skipped", "input_sequence": "skipped", "performance_budget": "skipped", "audio_cues": "skipped",
              "ui_contrast": "skipped"}  # not ticked
    rows = {**others, "layout_stress": "completed"}
    invalid = lambda path, problem, pointer: ls_finding("export_invalid", "high", path, layoutProblem=problem, layoutPointer=pointer)  # noqa: E731
    structure = [invalid("cut" + LS_SUFFIX, "syntax", ""), ls_finding("export_empty", "medium", "empty" + LS_SUFFIX),
                 invalid("version2" + LS_SUFFIX, "unsupported_version", "/formatVersion"), invalid("wrongtype" + LS_SUFFIX, "wrong_type", "")]
    # The empty export is valid and has nothing to judge (one layout, no element); an invalid one has no `export` and every number 0.
    structure_result = ls_result(4, 4, [
        ls_entry("cut" + LS_SUFFIX, "invalid", labeled=False), ls_entry("empty" + LS_SUFFIX, "empty", sizes=(1, 0, 0, 0, 0)),
        ls_entry("version2" + LS_SUFFIX, "invalid", labeled=False), ls_entry("wrongtype" + LS_SUFFIX, "invalid", labeled=False)])
    not_analyzed = [ls_finding("exports_not_analyzed", "medium", None, exportsTotal=5, maxExports=LS_MAX_EXPORTS)]
    # `layout-many`: the first four exports are judged; each has the one passing button `play` of 8.1 (a layout `menu` of 1280 by 720).
    many = ls_result(5, 4, [ls_entry(f"export-{n}{LS_SUFFIX}", "ok", None, (1, 1, 1, 1, 0), layouts=[ls_layout("menu", 1280, 720, None, 1, 0)])
                            for n in range(1, 5)])
    runs = [
        ("layout-complete", "folder", [], ls_complete_result(), rows),
        ("layout-complete", "zip", [], ls_complete_result(), rows),
        ("layout-broken", "folder", ls_broken_findings(), ls_broken_result(), rows),
        ("layout-broken", "zip", ls_broken_findings(), ls_broken_result(), rows),
        ("layout-wrapped", "zip", ls_broken_findings(LS_WRAPPER + "/"), ls_broken_result(LS_WRAPPER + "/"), rows),
        ("layout-structure", "folder", structure, structure_result, rows),
        ("layout-many", "folder", not_analyzed, many, rows),
        ("layout-many", "zip", not_analyzed, many, rows),
        ("layout-failing-5000", "folder", ls_failing_findings(), ls_failing_result(), rows),
        ("layout-not-candidates", "folder", [], None, {**others, "layout_stress": "skipped"}),
    ]
    return [{"sample": sample, "kind": kind, "modules": only_ls, "findings": found, "ls": panel, "moduleStatus": status}
            for sample, kind, found, panel, status in runs]


# --- docs/session-stability.md 8.3 to 8.6: what the Session Stability samples must give (task X18) -------------------------
# THE SWITCH. True since stage 2 of X18: the backend module (B29, B30) and the UI (F17) exist, so e2e_plan() appends ss_plan() and the
# module rows of the older runs gain `session_stability`; the e2e spec, the smoke and scenario.py read the same plan, and samples.json says
# so (`sessionStability.wired`). The version of the document is a constant here (the generator has no docs/ folder); a test compares it
# with the document's own version row.
SS_WIRED = True
SS_DOC_VERSION = "0.1.2"
SS_LIMITS = {"bytes": 5242880, "count": 10}  # 3.3: the two defaults, in the unit per minute
SS_THRESHOLDS = {"maxGrowthBytesPerMinute": SS_LIMITS["bytes"], "maxGrowthItemsPerMinute": SS_LIMITS["count"]}


def ss_finding(code, severity, path, **params):
    """A finding with the params the document gives (8.4, 8.6); `path` None is the run itself."""
    return {"code": SS_PREFIX + code, "severity": severity, "path": path, "params": params}


def ss_broken_findings(prefix=""):
    """8.4, in the canonical order of the core: path, line, code, params as canonical JSON."""
    path = prefix + SS_FILE
    return [
        ss_finding("bytes_leak_suspected", "medium", path, analyzedMs=3300000, endBytes=1558183936, maxTrendBytesPerMinute=5242880,
                   resourceId="process_memory", resourceKind="memory", startBytes=838860800, trendBytesPerMinute=15733657),
        ss_finding("bytes_step_up", "low", path, minStepBytes=52428800, resourceId="gpu_memory", resourceKind="gpu_memory", stepBytes=536870912,
                   stepMs=1898437),
        ss_finding("resource_not_judged", "low", path, analyzedMs=420000, binsFilled=32, minAnalyzedMs=900000, minBins=24, minSamples=64,
                   notJudgedReason="too_short", resourceId="scene_objects", windowSamples=43),
        ss_finding("series_gap", "low", path, firstGapMs=2690000, longestSampleGapMs=200000, maxGapMs=60000, resourceId="open_handles", sampleGaps=1),
    ]


def ss_resource(ident, kind, unit, samples, window, analyzed, bins, gaps, longest, series=None, trend=None, start=None, end=None, peak=None,
                rate=None, tail=None, step=(None, None)):
    """One described resource of a log (5.2): the counts of the window, the limit in force, and, when it was judged (`trend` given), the levels,
    the rates, the step and the 32 slots as the document writes them; a resource that was not judged has `null` for all of them."""
    judged = trend is not None and trend != "not_judged"
    return {"id": ident, "kind": kind, "unit": unit, "samples": samples, "windowSamples": window, "analyzedMs": analyzed, "binsFilled": bins,
            "gaps": gaps, "longestGapMs": longest, "maxGrowthPerMinute": SS_LIMITS["bytes" if unit == "bytes" else "count"],
            "trend": trend or "not_judged", "startLevel": start if judged else None, "endLevel": end if judged else None,
            "peakLevel": peak if judged else None, "ratePerMinute": rate if judged else None, "tailRatePerMinute": tail if judged else None,
            "stepSize": step[0], "stepMs": step[1], "series": series if judged else None}


def ss_flat(ident, kind, unit, level, samples, window, analyzed, longest, gaps=0):
    """A resource that is `stable` at one level in every one of the 32 slots (rates 0, no step)."""
    return ss_resource(ident, kind, unit, samples, window, analyzed, SS_SLOTS, gaps, longest, [level] * SS_SLOTS, "stable", level, level, level, 0, 0)


def ss_entry(path, state="ok", name=None, declared=0, samples=0, duration=0, warmup=0, resources=(), omitted=0, labeled=True):
    """One entry of the result's `logs` (5.2); an invalid log has no `session` and every number 0 (5.2 "What each implementing task writes")."""
    return {"path": path, "state": state, "session": {"name": name, "engine": None, "build": None} if labeled else None, "declaredResources": declared,
            "samples": samples, "durationMs": duration, "warmupMs": warmup, "resources": list(resources), "resourcesOmitted": omitted}


def ss_result(total, analyzed, logs):
    """The `document` of the result: the thresholds are the two defaults of 3.3."""
    return {"logsTotal": total, "logsAnalyzed": analyzed, "thresholds": dict(SS_THRESHOLDS), "logs": list(logs)}


SS_SESSION_NAME = "Soak test, 60 minutes"
SS_WINDOW = dict(window=331, analyzed=3300000)  # 8.2: the samples i = 30 ... 360 of an hour sampled every 10 s, after the warm-up of 300000


def ss_complete_result():
    """8.3: three flat resources (the memory with seven bins of 839 MiB in 840), none with a finding, in the order of the file."""
    memory = [(839 if k in (1, 5, 7, 18, 20, 24, 26) else 840) * SS_MIB for k in range(SS_SLOTS)]
    return ss_result(1, 1, [ss_entry(SS_FILE, "ok", SS_SESSION_NAME, 3, 1083, 3600000, 300000, [
        ss_resource("process_memory", "memory", "bytes", 361, **SS_WINDOW, bins=32, gaps=0, longest=10000, series=memory, trend="stable",
                    start=840 * SS_MIB, end=840 * SS_MIB, peak=840 * SS_MIB, rate=0, tail=0),
        ss_flat("open_handles", "handles", "count", 401, 361, longest=10000, **SS_WINDOW),
        ss_flat("worker_threads", "threads", "count", 32, 361, longest=10000, **SS_WINDOW)])])


# 8.4: the 32 bin medians of `process_memory`, in MiB (halves are exact), and the 32 slots of `open_handles` (bin 22 has no sample).
SS_LEAK_MIB = (800, 799, 800, 813, 839, 865, 891.5, 917.5, 943.5, 970, 996, 1022, 1048.5, 1074.5, 1100.5, 1119.5, 1153, 1172, 1198, 1224.5,
               1250.5, 1276.5, 1303, 1329, 1355, 1381.5, 1407.5, 1433.5, 1460, 1486, 1512, 1538.5)
SS_HANDLES = (480, 560, 640, 728, 808, 888, 976, 1056, 1136, 1224, 1304, 1384, 1472, 1552, 1632, 1712, 1800, 1880) + (1960,) * 4 + (None,) + (1960,) * 9


def ss_broken_result(prefix=""):
    """8.4: five resources, the four with a finding first, in the order of the file, then the flat threads."""
    leak = [int(v * SS_MIB) for v in SS_LEAK_MIB]
    return ss_result(1, 1, [ss_entry(prefix + SS_FILE, "ok", SS_SESSION_NAME, 5, 1498, 3600000, 300000, [
        ss_resource("process_memory", "memory", "bytes", 361, **SS_WINDOW, bins=32, gaps=0, longest=10000, series=leak, trend="growing",
                    start=838860800, end=1558183936, peak=1613234176, rate=15733657, tail=15963775),
        ss_resource("gpu_memory", "gpu_memory", "bytes", 361, **SS_WINDOW, bins=32, gaps=0, longest=10000,
                    series=[1024 * SS_MIB] * 15 + [1536 * SS_MIB] * 17, trend="step", start=1073741824, end=1610612736, peak=1610612736, rate=0, tail=0,
                    step=(536870912, 1898437)),
        ss_resource("open_handles", "handles", "count", 342, window=312, analyzed=3300000, bins=31, gaps=1, longest=200000, series=list(SS_HANDLES),
                    trend="plateau", start=560, end=1960, peak=1960, rate=32, tail=0),
        ss_resource("scene_objects", "objects", "count", 73, window=43, analyzed=420000, bins=32, gaps=0, longest=10000),
        ss_flat("worker_threads", "threads", "count", 32, 361, longest=10000, **SS_WINDOW)])])


def ss_many_entry(path):
    """One of the four files of `session-many`: a valid file, warm-up 0, one flat resource sampled every 12 s for exactly 15 minutes."""
    return ss_entry(path, "ok", None, 1, 76, 900000, 0, [ss_flat("mem", "memory", "bytes", SS_MIB, 76, 76, 900000, 12000)])


def ss_many_resources_result():
    """5.2: 16 declared resources, 12 described: `r15` (the one with a finding) first, then `r00` to `r10`; 4 left out."""
    short = ss_resource("r15", "handles", "count", 2, window=2, analyzed=1000, bins=2, gaps=0, longest=1000)
    flat = [ss_flat(f"r{n:02d}", "handles", "count", 100, 76, 76, 900000, 12000) for n in range(SS_DESCRIBED - 1)]
    return ss_result(1, 1, [ss_entry(SS_MANY_FILE, "ok", None, SS_MANY_RESOURCES, 15 * 76 + 2, 900000, 0, [short] + flat, SS_MANY_RESOURCES - SS_DESCRIBED)])


def ss_plan():
    """The runs for the Session Stability samples, in the shape of e2e_plan() (the same keys, plus `ss`, the `document` of the result that the page
    draws from, 8.3 to 8.5 and 5.2): the sample and how it is given, the modules ticked, the findings (code, severity, path, params) and the
    status of each module row (seven modules)."""
    only_ss = ["session_stability"]
    others = {"build_integrity": "skipped", "input_sequence": "skipped", "performance_budget": "skipped", "audio_cues": "skipped",
              "ui_contrast": "skipped", "layout_stress": "skipped"}  # not ticked
    rows = {**others, "session_stability": "completed"}
    invalid = lambda path, problem, pointer: ss_finding("log_invalid", "high", path, sessionProblem=problem, sessionPointer=pointer)  # noqa: E731
    structure = [invalid("cut" + SS_SUFFIX, "syntax", ""), ss_finding("log_empty", "medium", "empty" + SS_SUFFIX),
                 invalid("version2" + SS_SUFFIX, "unsupported_version", "/formatVersion")]
    # The empty log is valid and has nothing to judge (one declared resource, no sample, the warm-up in force); an invalid one has no `session`.
    structure_result = ss_result(3, 3, [
        ss_entry("cut" + SS_SUFFIX, "invalid", labeled=False), ss_entry("empty" + SS_SUFFIX, "empty", declared=1, warmup=300000),
        ss_entry("version2" + SS_SUFFIX, "invalid", labeled=False)])
    wrong_type = ss_result(1, 1, [ss_entry("wrongtype" + SS_SUFFIX, "invalid", labeled=False)])
    not_analyzed = [ss_finding("logs_not_analyzed", "medium", None, maxSessionLogs=SS_MAX_LOGS, sessionLogsTotal=4)]
    many = ss_result(4, 3, [ss_many_entry(f"log-{n}{SS_SUFFIX}") for n in range(1, 4)])
    many_resources = [ss_finding("resource_not_judged", "low", SS_MANY_FILE, analyzedMs=1000, binsFilled=2, minAnalyzedMs=900000, minBins=24, minSamples=64,
                                 notJudgedReason="too_short", resourceId="r15", windowSamples=2)]
    runs = [
        ("session-complete", "folder", [], ss_complete_result(), rows),
        ("session-complete", "zip", [], ss_complete_result(), rows),
        ("session-broken", "folder", ss_broken_findings(), ss_broken_result(), rows),
        ("session-broken", "zip", ss_broken_findings(), ss_broken_result(), rows),
        ("session-wrapped", "zip", ss_broken_findings(SS_WRAPPER + "/"), ss_broken_result(SS_WRAPPER + "/"), rows),
        ("session-structure", "folder", structure, structure_result, rows),
        ("session-wrong-type", "folder", [invalid("wrongtype" + SS_SUFFIX, "wrong_type", "")], wrong_type, rows),
        ("session-many", "folder", not_analyzed, many, rows),
        ("session-many", "zip", not_analyzed, many, rows),
        ("session-many-resources", "folder", many_resources, ss_many_resources_result(), rows),
        ("session-not-candidates", "folder", [], None, {**others, "session_stability": "skipped"}),
    ]
    return [{"sample": sample, "kind": kind, "modules": only_ss, "findings": found, "ss": panel, "moduleStatus": status}
            for sample, kind, found, panel, status in runs]


def e2e_plan():
    """The runs of `make e2e`, in order: the sample and how it is given, the modules ticked in the new-run form (none ticked: all of
    them), and everything the run page must show: the findings (code, severity, path; `None` is the run itself), the Build Integrity
    panel (`None`: no panel), the Input Sequence panel (`None`: no panel) and the status of each module row."""
    only_bi, only_is = ["build_integrity"], ["input_sequence"]
    bi_rows = {"build_integrity": "completed", "input_sequence": "skipped"}
    is_rows = {"build_integrity": "skipped", "input_sequence": "completed"}
    missing = finding("build_integrity.manifest_missing", "high", None)
    invalid = finding("build_integrity.manifest_invalid", "high", MANIFEST_NAME)
    many = is_result(7, 6, [is_recording(f"session-{n}{IS_SUFFIX}", "ok", 3, 3) for n in range(1, 7)])
    not_analyzed = [finding(IS_PREFIX + "sequences_not_analyzed", "medium", None)]
    structure = [finding(IS_PREFIX + "sequence_invalid", "high", "cut" + IS_SUFFIX), finding(IS_PREFIX + "sequence_empty", "medium", "empty" + IS_SUFFIX)]
    complete = is_result(1, 1, [is_session_recording("session1" + IS_SUFFIX, "complete")])
    runs = [
        ("starfall-complete", "folder", only_bi, [], BI_COMPLETE, None, bi_rows),
        ("starfall-complete", "zip", only_bi, [], BI_COMPLETE, None, bi_rows),
        ("starfall-broken", "folder", only_bi, bi_broken_findings(), BI_BROKEN, None, bi_rows),
        ("starfall-broken", "zip", only_bi, bi_broken_findings(), BI_BROKEN, None, bi_rows),
        ("starfall-wrapped", "zip", only_bi, bi_broken_findings("Starfall-0.3.1/"), BI_BROKEN, None, bi_rows),
        ("starfall-no-manifest", "folder", only_bi, [missing], bi_result("missing"), None, bi_rows),
        ("starfall-invalid-manifest", "folder", only_bi, [invalid] * 3, bi_result("invalid"), None, bi_rows),
        ("racer-complete", "folder", only_is, [], None, complete, is_rows),
        ("racer-complete", "zip", only_is, [], None, complete, is_rows),
        ("racer-broken", "folder", only_is, is_broken_findings(), None, is_broken_result(), is_rows),
        ("racer-broken", "zip", only_is, is_broken_findings(), None, is_broken_result(), is_rows),
        ("racer-wrapped", "zip", only_is, is_broken_findings("Racer-0.2/"), None, is_broken_result("Racer-0.2/"), is_rows),
        ("racer-structure", "folder", only_is, structure, None,
         is_result(2, 2, [is_recording("cut" + IS_SUFFIX, "invalid"), is_recording("empty" + IS_SUFFIX, "empty")]), is_rows),
        ("racer-many", "folder", only_is, not_analyzed, None, many, is_rows),
        ("racer-many", "zip", only_is, not_analyzed, None, many, is_rows),
        # The module choice: a module that is not ticked does not run; a ticked one that has nothing to read says so (or finds nothing).
        ("starfall-broken", "folder", only_is, [], None, None, {"build_integrity": "skipped", "input_sequence": "skipped"}),
        ("racer-complete", "folder", only_bi, [missing], bi_result("missing"), None, bi_rows),
        ("racer-broken", "zip", [], [missing] + is_broken_findings(), bi_result("missing"), is_broken_result(),
         {"build_integrity": "completed", "input_sequence": "completed"}),
    ]
    plan = [{"sample": sample, "kind": kind, "modules": modules, "findings": found, "bi": bi, "is": sequence, "moduleStatus": rows}
            for sample, kind, modules, found, bi, sequence, rows in runs]
    if PB_WIRED:  # X14 stage 2: the module rows of the older runs gain a third one, and the new runs have the keys of the other modules empty
        for run in plan:  # no capture in those inputs, so the module has nothing to read (an unticked one does not run)
            run["moduleStatus"] = {**run["moduleStatus"], "performance_budget": "skipped"}
        plan += [{**run, "bi": None, "is": None} for run in pb_plan()]
    if AC_WIRED:  # X15 stage 2: a fourth module row everywhere, and the new runs have the keys of the other modules empty
        for run in plan:
            run["moduleStatus"] = {**run["moduleStatus"], "audio_cues": "skipped"}
        plan += [{**run, "bi": None, "is": None, "pb": None} for run in ac_plan()]
    if UC_WIRED:  # X16 stage 2: a fifth module row everywhere, and the new runs have the keys of the other modules empty
        for run in plan:
            run["moduleStatus"] = {**run["moduleStatus"], "ui_contrast": "skipped"}
        plan += [{**run, "bi": None, "is": None, "pb": None, "ac": None} for run in uc_plan()]
    if LS_WIRED:  # X17 stage 2: a sixth module row everywhere, and the new runs have the keys of the other modules empty
        for run in plan:
            run["moduleStatus"] = {**run["moduleStatus"], "layout_stress": "skipped"}
        plan += [{**run, "bi": None, "is": None, "pb": None, "ac": None, "uc": None} for run in ls_plan()]
    if SS_WIRED:  # X18 stage 2: a seventh module row everywhere, and the new runs have the keys of the other modules empty
        for run in plan:
            run["moduleStatus"] = {**run["moduleStatus"], "session_stability": "skipped"}
        plan += [{**run, "bi": None, "is": None, "pb": None, "ac": None, "uc": None, "ls": None} for run in ss_plan()]
    return plan


def ordered(tree):
    return sorted(tree, key=lambda path: path.encode("utf-8"))


def tree_bytes(value):
    return value.target.encode("utf-8") if isinstance(value, Link) else value


def write_folder(root, tree):
    for path in ordered(tree):
        target = root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        value = tree[path]
        if isinstance(value, Link):
            os.symlink(value.target, target)
        else:
            target.write_bytes(value)
            os.chmod(target, 0o644)
    for folder, _, names in os.walk(root, topdown=False):  # the fixed time, children before their folder
        for name in names:
            if not os.path.islink(os.path.join(folder, name)):
                os.utime(os.path.join(folder, name), (EPOCH, EPOCH))
        os.chmod(folder, 0o755)
        os.utime(folder, (EPOCH, EPOCH))


def write_zip(path, tree, deflate):
    with zipfile.ZipFile(path, "w", allowZip64=True) as archive:
        for entry in ordered(tree):
            info = zipfile.ZipInfo(entry, date_time=ZIP_TIME)
            info.create_system = 3
            info.compress_type = zipfile.ZIP_DEFLATED if deflate else zipfile.ZIP_STORED
            value = tree[entry]
            info.external_attr = (0o120777 if isinstance(value, Link) else 0o100644) << 16
            archive.writestr(info, tree_bytes(value), compresslevel=9 if deflate else None)
    os.chmod(path, 0o644)
    os.utime(path, (EPOCH, EPOCH))


def index_of(samples, zip_hashes):
    entries = []
    for sample in samples:
        entries.append({
            "name": sample.name, "section": sample.section, "description": sample.description, "hostile": sample.hostile,
            "module": sample.module,
            "files": len(sample.tree),
            "folder": f"folders/{sample.name}" if sample.folder else None,
            "zip": f"zips/{sample.name}.zip" if sample.zip else None,
            "zipSha256": zip_hashes.get(sample.name),
            "expected": sample.expected,
        })
    return {"format": "shipcheck.samples", "formatVersion": 1, "manifestDocument": "docs/manifest.md 0.1.0",
            "inputSequenceDocument": "docs/input-sequence.md 0.1.0", "samples": entries, "e2e": e2e_plan(),
            "performanceBudgetDocument": f"docs/performance-budget.md {PB_DOC_VERSION}",
            "performanceBudget": {"wired": PB_WIRED},
            "audioCuesDocument": f"docs/audio-cues.md {AC_DOC_VERSION}",
            "audioCues": {"wired": AC_WIRED},
            "uiContrastDocument": f"docs/ui-contrast.md {UC_DOC_VERSION}",
            "uiContrast": {"wired": UC_WIRED},
            "layoutStressDocument": f"docs/layout-stress.md {LS_DOC_VERSION}",
            "layoutStress": {"wired": LS_WIRED, "plan": ls_plan()},
            "sessionStabilityDocument": f"docs/session-stability.md {SS_DOC_VERSION}",
            "sessionStability": {"wired": SS_WIRED, "plan": ss_plan()}}


def render_index(samples, zip_hashes):
    return (json.dumps(index_of(samples, zip_hashes), indent=2) + "\n").encode("utf-8")


def clear(directory):
    for name in OWN:
        path = directory / name
        if path.is_dir() and not path.is_symlink():
            shutil.rmtree(path)
        elif path.exists() or path.is_symlink():
            path.unlink()


def generate(directory, out):
    samples = build_samples()
    clear(directory)
    (directory / "folders").mkdir()
    (directory / "zips").mkdir()
    hashes = {}
    for sample in samples:
        if sample.folder:
            write_folder_sample(directory / "folders" / sample.name, sample.tree)
        if sample.zip:
            archive = directory / "zips" / f"{sample.name}.zip"
            write_zip(archive, sample.tree, sample.deflate)
            hashes[sample.name] = sha256(archive.read_bytes())
    (directory / "samples.json").write_bytes(render_index(samples, hashes))
    os.chmod(directory / "samples.json", 0o644)
    out.write(f"samples: wrote {len(samples)} samples to {directory}\n")
    return verify(directory, out)


def write_folder_sample(root, tree):
    root.mkdir()
    write_folder(root, tree)


def folder_state(root):
    """Path -> bytes (or Link) of what is on disk below root, without following a link."""
    found = {}
    for folder, dirs, names in os.walk(root, followlinks=False):
        for name in sorted(names) + [d for d in dirs if os.path.islink(os.path.join(folder, d))]:
            path = os.path.join(folder, name)
            relative = os.path.relpath(path, root).replace(os.sep, "/")
            found[relative] = Link(os.readlink(path)) if os.path.islink(path) else Path(path).read_bytes()
    return found


def zip_state(path):
    """Path -> bytes (or Link), and the problems with how the archive is made."""
    found, problems = {}, []
    with zipfile.ZipFile(path) as archive:
        names = [info.filename for info in archive.infolist()]
        if names != ordered(names):
            problems.append("the entries are not sorted")
        for info in archive.infolist():
            if info.date_time != ZIP_TIME:
                problems.append(f"{info.filename}: time {info.date_time}")
            if info.extra or info.flag_bits or info.create_system != 3 or info.comment:
                problems.append(f"{info.filename}: extra field, flag bits, system code or comment")
            mode = info.external_attr >> 16
            data = archive.read(info)
            found[info.filename] = Link(data.decode("utf-8")) if mode == 0o120777 else data
    return found, problems


def verify(directory, out):
    samples = build_samples()
    bad = []
    hashes = {}
    for sample in samples:
        if sample.folder:
            root = directory / "folders" / sample.name
            if not root.is_dir() or folder_state(root) != sample.tree:
                bad.append(f"{sample.name}: the folder is not what generate writes")
        elif (directory / "folders" / sample.name).exists():
            bad.append(f"{sample.name}: there is a folder that should not be there")
        archive = directory / "zips" / f"{sample.name}.zip"
        if sample.zip:
            if not archive.is_file():
                bad.append(f"{sample.name}: the zip is missing")
            else:
                try:
                    state, problems = zip_state(archive)
                except (zipfile.BadZipFile, OSError, ValueError) as problem:  # a changed byte fails the CRC of its entry
                    state, problems = None, [f"unreadable ({type(problem).__name__})"]
                bad += [f"{sample.name}: {problem}" for problem in problems]
                if state != sample.tree:
                    bad.append(f"{sample.name}: the zip does not hold what generate writes")
                hashes[sample.name] = sha256(archive.read_bytes())
        elif archive.exists():
            bad.append(f"{sample.name}: there is a zip that should not be there")
    index = directory / "samples.json"
    if not index.is_file() or index.read_bytes() != render_index(samples, hashes):
        bad.append("samples.json is missing or is not what generate writes")
    extra = sorted(set(p.name for p in (directory / "folders").iterdir()) - {s.name for s in samples}) if (directory / "folders").is_dir() else []
    extra += sorted(set(p.name for p in (directory / "zips").iterdir()) - {f"{s.name}.zip" for s in samples}) if (directory / "zips").is_dir() else []
    bad += [f"{name}: not a sample" for name in extra]
    for line in bad:
        out.write(f"FAIL {line}\n")
    if bad:
        out.write(f"samples: {len(bad)} problem(s) in {directory}\n")
        return 1
    folders = sum(1 for s in samples if s.folder)
    zips = sum(1 for s in samples if s.zip)
    out.write(f"samples: ok, {len(samples)} samples ({folders} folders, {zips} zips) in {directory}, byte for byte what the script writes\n")
    return 0


def main(argv, out, err):
    command = argv[0] if argv else ""
    if command == "list" and len(argv) == 1:
        for sample in build_samples():
            out.write(sample.name + "\n")
        return 0
    if command in ("generate", "verify") and len(argv) == 2:
        directory = Path(argv[1])
        if not directory.is_dir() or directory.resolve() == Path(directory.anchor):
            err.write(f"samples: {argv[1]} is not a directory that can be written to (and never the root of a file system)\n")
            return 2
        try:
            return generate(directory, out) if command == "generate" else verify(directory, out)
        except AssertionError as problem:
            err.write(f"samples: {problem}\n")
            return 1
    err.write("usage: samples.py generate DIR | verify DIR | list\n")
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:], sys.stdout, sys.stderr))
