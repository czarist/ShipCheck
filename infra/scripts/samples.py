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
    return [{"sample": sample, "kind": kind, "modules": modules, "findings": found, "bi": bi, "is": sequence, "moduleStatus": rows}
            for sample, kind, modules, found, bi, sequence, rows in runs]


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
            "inputSequenceDocument": "docs/input-sequence.md 0.1.0", "samples": entries, "e2e": e2e_plan()}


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
