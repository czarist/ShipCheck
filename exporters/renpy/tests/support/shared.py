"""The checks of the Ren'Py core that run twice (docs/exporters.md 14.3): on CPython 3.12.8 as `unittest` tests (level 1,
tests/unit/test_shared.py wraps every `check_*` function in a test method) and on the interpreter inside the Ren'Py SDK as
plain functions (level 2, tools/run_level2.py), whose standard library has no `unittest`. A check raises AssertionError; it
imports nothing outside the standard library modules both interpreters ship, and no `unittest`."""

import ntpath
import os
import shutil
import signal
import socket
import stat
import sys
import tempfile
import tracemalloc

from shipcheck.core import check as check_module
from shipcheck.core import exporter
from shipcheck.core import formats
from shipcheck.core import hash as hashing
from shipcheck.core import messages
from shipcheck.core import problems as problems_module
from shipcheck.core import sink
from shipcheck.core import text
from shipcheck.core import version
from shipcheck.core.build import builder
from shipcheck.core.build import notes as notes_module
from shipcheck.core.build import pattern
from shipcheck.core.build import walk
from shipcheck.core.formats import manifest

from . import vectors

# The number of cases of the seven invalid.json files: a vector that is dropped or skipped fails here.
EXPECTED_INVALID_CASES = 384
EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

_scratch = []


def eq(actual, expected, label):
    if actual != expected:
        raise AssertionError("%s: got %r, expected %r" % (label, _short(actual), _short(expected)))


def ok(condition, label):
    if not condition:
        raise AssertionError(label)


def _short(value):
    shown = repr(value)
    return shown if len(shown) <= 300 else shown[:300] + "..."


def scratch(name):
    """A fresh empty folder, removed by `cleanup`."""
    folder = tempfile.mkdtemp(prefix="shipcheck-" + name + "-")
    _scratch.append(folder)
    return folder


def cleanup():
    while _scratch:
        shutil.rmtree(_scratch.pop(), ignore_errors=True)


def put(root, relative, content=b""):
    path = root + "/" + relative
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as stream:
        stream.write(content)
    return path


def is_root():
    return hasattr(os, "geteuid") and os.geteuid() == 0


class Guard:
    """A 30 second alarm around a call that must not block (a FIFO opened for reading waits for a writer forever)."""

    def __enter__(self):
        self.armed = hasattr(signal, "SIGALRM")
        if self.armed:
            self.previous = signal.signal(signal.SIGALRM, self._fire)
            signal.alarm(30)
        return self

    def __exit__(self, *arguments):
        if self.armed:
            signal.alarm(0)
            signal.signal(signal.SIGALRM, self.previous)

    @staticmethod
    def _fire(number, frame):
        raise AssertionError("blocked for 30 seconds: a file that is not a regular file was opened")


# ---------------------------------------------------------------- the conformance vectors (docs/exporters.md 4.4)


def check_every_format_has_a_vector():
    seen = {}
    for vector in vectors.index()["vectors"]:
        seen[vector["format"]] = True
    eq(len(seen), 7, "formats with a vector")
    for id in formats.ids():
        ok(id in seen, "a vector for " + id)


def check_expected_bytes_are_the_size_and_sha256_the_document_prints():
    pinned = 0
    for vector in vectors.index()["vectors"]:
        if vector["compare"] != "bytes":
            continue
        data = vectors.read_bytes(vectors.ROOT + "/" + vector["expected"])
        printed = vectors.printed(vector["document"], vector["pin"])
        eq(printed.get("matches"), 1, vector["expected"] + ": the pin printed once in " + vector["document"])
        eq(len(data), printed.get("size"), vector["expected"] + " size")
        eq(hashing.bytes_sha256(data), printed.get("sha256"), vector["expected"] + " SHA-256")
        pinned += 1
    eq(pinned, 13, "vectors pinned byte for byte (six module formats)")


def check_the_writer_produces_each_expected_document_byte_for_byte():
    for vector in vectors.index()["vectors"]:
        if vector["compare"] != "bytes":
            continue
        model = vectors.load_json(vectors.ROOT + "/" + vector["model"])
        module = formats.script(vector["format"])
        eq(vectors.pairs(module.validate(model)), [], vector["model"] + " validates")
        written = module.write(model)
        expected = vectors.read_bytes(vectors.ROOT + "/" + vector["expected"])
        eq(len(written), len(expected), vector["model"] + " written size")
        eq(hashing.bytes_sha256(written), hashing.bytes_sha256(expected), vector["model"] + " written SHA-256")
        eq(written, expected, vector["model"] + " written bytes")


def check_the_manifest_is_the_parsed_content_of_the_document():
    vector = vectors.index()["vectors"][-1]
    eq(vector["format"], "manifest", "the manifest vector")
    block = vectors.json_block(vector["document"], vector["block"])
    ok(block.startswith("{"), "the 8.2 block found in docs/manifest.md")
    from_document = vectors.parse(block)
    expected = vectors.parse(vectors.read_text(vectors.ROOT + "/" + vector["expected"]))
    eq(expected, from_document, "the vector copy is the document's manifest")
    model = vectors.load_json(vectors.ROOT + "/" + vector["model"])
    eq(vectors.pairs(manifest.validate(model)), [], "the manifest model validates")
    written = vectors.parse(manifest.write(model).decode("utf-8"))
    eq(written, from_document, "the written manifest, parsed")


def check_each_model_still_equals_its_document():
    for vector in vectors.index()["vectors"]:
        content = vectors.read_text(vectors.ROOT + "/" + vector["expected"])
        model = vectors.load_json(vectors.ROOT + "/" + vector["model"])
        eq(model, vectors.document_to_model(vector["format"], content), vector["model"] + " is " + vector["expected"])


def check_the_streaming_sha256_gives_the_build_files_of_the_document():
    """docs/manifest.md 8.1: each file is the content shown, then one LF; the streaming hash (in chunks of 7 bytes here, so
    every file takes several) gives the size and SHA-256 of the table, which are also the `size` and `sha256` of the manifest
    vector."""
    import re
    content = vectors.read_text(vectors.DOCS + "/docs/manifest.md")
    start = content.find("### 8.1 The files")
    section = content[start:start + 2000]
    rows = re.findall("\\| `([^`]+)` \\| `([^`]+)` \\| (\\d+) \\| `([0-9a-f]{64})` \\|", section)
    eq(len(rows), 7, "rows of the 8.1 table")
    model = vectors.load_json(vectors.ROOT + "/manifest/starfall.model.json")
    listed = {file["path"]: file for file in model["files"]}
    folder = scratch("build-files")
    for path, shown, size, digest in rows:
        full = put(folder, path, (shown + "\n").encode("utf-8"))
        hashed = hashing.file_sha256(full, 7)
        eq(hashed["size"], int(size), path + " size")
        eq(hashed["sha256"], digest, path + " SHA-256")
        eq(listed[path]["sha256"], hashed["sha256"], path + " in the manifest")
        eq(listed[path]["size"], hashed["size"], path + " size in the manifest")
    eq(hashing.file_sha256(folder + "/missing")["ok"], False, "a file that cannot be opened")
    eq(hashing.bytes_sha256(b""), EMPTY_SHA256, "the empty input")


def check_every_invalid_case_is_refused_with_its_problems():
    cases = 0
    for name in vectors.index()["invalid"]:
        invalid = vectors.load_json(vectors.ROOT + "/" + name, floats=True)
        module = formats.script(invalid["format"])
        ok(module is not None, name + ": format " + str(invalid.get("format")))
        for case in invalid["cases"]:
            base = case["model"] if "model" in case else invalid["bases"][case.get("base", "base")]
            model = vectors.patched(base, case)
            found = vectors.pairs(module.validate(model))
            expect = case["expect"]
            label = name + " " + case["name"]
            if type(expect) is dict:
                eq(len(found), expect["count"], label + ": count")
                eq(found[0] if found else None, expect["first"], label + ": first")
                eq(found[-1] if found else None, expect["last"], label + ": last")
            else:
                eq(found, expect, label)
            cases += 1
    eq(cases, EXPECTED_INVALID_CASES, "the number of invalid cases run")


# ---------------------------------------------------------------- grammars and the traps of Python (docs/exporters.md 14.4)

GRAMMARS = [
    (formats.AudioCues, "ID", "cue_a"),
    (formats.InputSequence, "ID", "dev_a"),
    (formats.LayoutStress, "ID", "a/b"),
    (formats.Manifest, "GROUP", "data"),
    (formats.Manifest, "PLATFORM", "windows-x64"),
    (formats.Manifest, "SHA256", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"),
    (formats.PerformanceBudget, "ID", "scene_a"),
    (formats.SessionStability, "ID", "mem"),
    (formats.UiContrast, "ID", "title"),
    (formats.UiContrast, "COLOUR", "#aabbcc"),
    (sink, "STEM", "session"),
    (sink, "SUFFIX", ".perf-capture.json"),
]


def check_a_trailing_line_feed_is_not_part_of_any_grammar():
    """Regression test for the trailing line feed (E18): a grammar anchored with `$` accepts `"#aabbcc\\n"`, because `$` also
    matches before a final line feed. Every grammar of the core ends with `\\Z`: its sample is accepted, the same sample with
    `\\n`, `\\r\\n` or `\\r` after it is not."""
    for module, name, sample in GRAMMARS:
        pattern_text = getattr(module, name)
        label = module.__name__ + "." + name
        ok(pattern_text.endswith("\\Z"), label + " ends with \\Z")
        ok(check_module.matches(pattern_text, sample), label + " accepts its sample")
        for tail in ["\n", "\r\n", "\r"]:
            ok(not check_module.matches(pattern_text, sample + tail), label + " refuses a trailing " + repr(tail))
    report = problems_module.Problems()
    eq(check_module.token(report, "#aabbcc\n", "/c", formats.UiContrast.COLOUR), False, "a colour with a line feed")
    eq(report.items[0]["problem"], "invalid_value", "its problem")


def _models():
    """One small valid model per format, from the conformance vectors."""
    found = {}
    for vector in vectors.index()["vectors"]:
        if vector["format"] not in found:
            found[vector["format"]] = vectors.load_json(vectors.ROOT + "/" + vector["model"])
    return found


def check_a_bool_is_never_a_number():
    """`bool` is an `int` in Python: `True` where a number belongs is `wrong_type`, in every place a number is read."""
    report = problems_module.Problems()
    eq(check_module.integer(report, True, "/x", 0, 5), False, "True as an integer")
    eq(check_module.integer(report, False, "/x", 0, 5), False, "False as an integer")
    eq(vectors.pairs(report.items), [["wrong_type", "/x"], ["wrong_type", "/x"]], "wrong_type twice")
    report = problems_module.Problems()
    eq(check_module.row(report, [1, True], "/r", 2), False, "a row with a bool")
    eq(vectors.pairs(report.items), [["wrong_type", "/r/1"]], "the cell")
    models = _models()
    sequence = vectors.patched(models["input_sequence"], {"ops": [["set", "/events/0/0", True]]})
    eq(vectors.pairs(formats.InputSequence.validate(sequence)), [["wrong_type", "/events/0/0"]], "a bool time")
    audio = vectors.patched(models["audio_cues"], {"ops": [["set", "/cues/0/windowMs", True]]})
    eq(vectors.pairs(formats.AudioCues.validate(audio)), [["wrong_type", "/cues/0/windowMs"]], "a bool window")
    eq(vectors.pairs(formats.AudioCues.validate(vectors.patched(models["audio_cues"], {"ops": [["set", "/cues/0/directional", 1]]}))),
       [["wrong_type", "/cues/0/directional"]], "an int where a bool belongs")
    eq(text.scalar(True), "true", "a bool is written as a bool")
    eq(text.scalar(1), "1", "an int is written as an int")


def check_a_float_is_never_a_number_and_the_reader_refuses_one():
    models = _models()
    audio = vectors.patched(models["audio_cues"], {"ops": [["set", "/cues/0/windowMs", 5.0]]})
    eq(vectors.pairs(formats.AudioCues.validate(audio)), [["wrong_type", "/cues/0/windowMs"]], "1.0 is not an integer")
    for source in ["{\"a\": 1.0}", "{\"a\": 1e3}", "[NaN]", "[Infinity]", "{\"a\": 1, \"a\": 2}"]:
        try:
            vectors.parse(source)
        except vectors.Refused:
            continue
        raise AssertionError("the reader accepted " + source)
    eq(vectors.parse("{\"a\": [1, -2, 3]}"), {"a": [1, -2, 3]}, "plain integers are read")
    eq(vectors.parse("[1.5]", floats=True), [1.5], "an invalid case may hold a float on purpose")


def check_a_number_of_thousands_of_digits_is_refused_not_formatted():
    """In 3.12 `str()` of an int over 4300 digits raises `ValueError`: the validator compares, it never formats one."""
    huge = 10 ** 5000
    models = _models()
    capture = vectors.patched(models["performance_budget"], {"ops": [["set", "/frames/0/0", huge]]})
    found = vectors.pairs(formats.PerformanceBudget.validate(capture))
    eq(found, [["invalid_value", "/frames/0/0"]], "a huge time is out of range")
    result = exporter.encode("performance_budget", capture)
    eq(result["ok"], False, "and nothing is written")


def check_labels_count_code_points_and_refuse_surrogates():
    report = problems_module.Problems()
    eq(check_module.label(report, "\U0001F600" * 120, "/l", 120), True, "120 non-BMP characters are 120 code points")
    eq(check_module.label(report, "\U0001F600" * 121, "/l", 120), False, "121 are too many")
    eq(check_module.label(report, "a\ud800", "/l", 120), False, "a lone surrogate is refused")
    eq(check_module.label(report, "a\x7f", "/l", 120), False, "DEL is a control character")
    eq(check_module.label(report, "a\x9f", "/l", 120), False, "U+009F is a control character")
    eq(check_module.label(report, "a\xa0b", "/l", 120), True, "U+00A0 is not")
    eq(check_module.label(report, "", "/l", 120), False, "an empty label is never written")
    eq(check_module.clean_label("a\x01b\ud800c" + "d" * 200, 5), "abcdd", "clean_label removes then cuts")
    eq(check_module.clean_label("\x01"), "", "clean_label may give an empty label")
    eq(check_module.printable_code(0xD7FF), True, "just below the surrogates")
    eq(check_module.printable_code(0xE000), True, "just above the surrogates")


def check_integer_text_floors_toward_minus_infinity_where_the_formats_say():
    eq(text.millionths(0), "0", "zero")
    eq(text.millionths(1000000), "1", "one")
    eq(text.millionths(-1000000), "-1", "minus one")
    eq(text.millionths(5000), "0.005", "5000 millionths")
    eq(text.millionths(-1), "-0.000001", "minus one millionth")
    eq(text.millionths(-123456), "-0.123456", "negative fraction")
    eq(text.millionths(-1500000), "-1.5", "negative with whole part")
    eq(text.millionths(1230000), "1.23", "trailing zeros dropped")
    eq(-7 // 2, -4, "the language floors toward minus infinity")
    eq(-7 % 2, 1, "and the remainder follows it")
    eq(text.millionths(-2500000), "-2.5", "no floor leaks into the sign")
    eq(text.millionths(-999999), "-0.999999", "the largest fraction")


def check_text_pieces_are_the_layouts_of_the_formats():
    eq(text.quote("a\"b\\c"), "\"a\\\"b\\\\c\"", "quote escapes only the quote and the backslash")
    eq(text.quote("é\u2028"), "\"é\u2028\"", "other characters stay as they are")
    eq(text.compact({"a": 1, "b": "x", "c": True}, ["a", "b", "c", "d"]), "{\"a\": 1, \"b\": \"x\", \"c\": true}", "compact")
    eq(text.spaced({"a": 1}, ["a"]), "{ \"a\": 1 }", "spaced")
    eq(text.compact({"a": 1}, ["a", "r"], {"r": "[]"}), "{\"a\": 1, \"r\": []}", "a raw member")
    eq(text.strings([]), "[]", "no strings")
    eq(text.strings(["a", "b"]), "[\"a\", \"b\"]", "strings")
    eq(text.row([1, 2, 3]), "[1,2,3]", "row")
    eq(text.spaced_rows([[1, 2], [3, 4]]), "[[1, 2], [3, 4]]", "spaced rows")
    eq(text.block([]), "", "an empty block")
    eq(text.block(["a", "b"]), "a,\nb\n", "a block")
    eq(text.to_bytes("é"), b"\xc3\xa9", "UTF-8 without a byte order mark")
    eq(text.boolean(False), "false", "boolean")


def check_problems_are_bounded_and_pointers_escaped():
    report = problems_module.Problems()
    for i in range(100):
        report.add("invalid_value", "/" + str(i))
    eq(len(report.items), 21, "20 problems and one more_problems")
    eq(report.items[-1], {"code": "exporter.model_invalid", "problem": "more_problems", "pointer": ""}, "the last")
    eq(report.full, True, "full")
    report.add("invalid_value", "/x")
    eq(len(report.items), 21, "nothing is added after more_problems")
    long = problems_module.Problems()
    long.add("invalid_value", "/" + "p" * 300)
    eq(len(long.items[0]["pointer"]), 128, "a pointer is cut to 128")
    eq(problems_module.at("", "a/b~c"), "/a~1b~0c", "RFC 6901 escapes")
    eq(problems_module.at("/x", 3), "/x/3", "an index")
    ok(problems_module.Problems().ok(), "an empty report is ok")


def check_messages_fill_their_parameters():
    eq(messages.text({"code": "exporter.file_exists", "name": "a.json"}), "exporter.file_exists: \"a.json\" already exists; it is never overwritten.", "a text")
    eq(messages.text({"code": "exporter.file_too_large", "size": 9, "limit": 8}), "exporter.file_too_large: The file would be 9 bytes, over the limit of 8 bytes.", "ints")
    eq(messages.text({"code": "exporter.file_exists"}), "exporter.file_exists: \"{name}\" already exists; it is never overwritten.", "a missing parameter stays as it is")
    eq(messages.text({"code": "exporter.nothing_like_this"}), "exporter.nothing_like_this: Unknown problem.", "an unknown code")
    eq(messages.text({}), ": Unknown problem.", "no code")
    eq(len(messages.codes()), len(messages.TEXTS) + len(messages.ENGINE_TEXTS), "codes")
    for code in messages.codes():
        ok(code.startswith("exporter."), code + " is an exporter code")


def check_the_version_is_four_numeric_parts():
    parts = version.VERSION.split(".")
    eq(len(parts), 4, "four parts")
    for part in parts:
        ok(part.isdigit() and (part == "0" or not part.startswith("0")), "a plain number: " + part)
    eq(exporter.signature(), "shipcheck-renpy " + version.VERSION, "the x-exporter label")


# ---------------------------------------------------------------- the validators beyond the invalid vectors


def check_the_models_of_the_vectors_are_accepted_by_encode_and_the_unknown_format_is_refused():
    for id, model in _models().items():
        result = exporter.encode(id, model)
        eq(result["ok"], True, id + " encodes")
        eq(result["problems"], [], id + " has no problem")
        ok(len(result["bytes"]) > 0, id + " has bytes")
    result = exporter.encode("gamepad", {})
    eq(result, {"ok": False, "bytes": b"", "problems": [{"code": "exporter.format_unknown", "format": "gamepad"}]}, "unknown format")
    eq(exporter.encode("manifest", [])["problems"][0]["problem"], "wrong_type", "a model that is not an object")
    eq(formats.script("nothing"), None, "no module for an unknown id")
    eq(formats.suffix("manifest"), "", "the manifest has no suffix")
    eq(formats.suffix("nothing"), "", "an unknown id has none")
    eq(formats.suffix("audio_cues"), ".audio-cues.json", "a series suffix")
    eq(len(formats.ids()), 7, "seven formats")
    for id in formats.ids():
        eq(vectors.pairs(formats.script(id).validate(7)), [["wrong_type", ""]], id + " refuses a number")


def check_a_file_over_the_limit_is_refused_before_it_is_written():
    old = sink.MAX_BYTES
    sink.MAX_BYTES = 100
    try:
        result = exporter.encode("session_stability", _models()["session_stability"])
    finally:
        sink.MAX_BYTES = old
    eq(result["ok"], False, "refused")
    eq(result["problems"], [{"code": "exporter.model_invalid", "problem": "too_large", "pointer": ""}], "too_large")


def check_the_exporter_writes_a_series_and_the_manifest():
    folder = scratch("exporter")
    model = _models()["audio_cues"]
    first = exporter.write("audio_cues", model, folder, "log")
    eq(first["ok"], True, "first written")
    eq(first["path"], folder + "/log-001.audio-cues.json", "first name")
    second = exporter.write("audio_cues", model, folder, "log")
    eq(second["path"], folder + "/log-002.audio-cues.json", "second name")
    eq(vectors.read_bytes(first["path"]), formats.AudioCues.write(model), "the file is the canonical text")
    bad = exporter.write("audio_cues", {}, folder, "log")
    eq(bad["ok"], False, "an invalid model writes nothing")
    eq(bad["path"], "", "no path")
    eq(sorted(os.listdir(folder)), ["log-001.audio-cues.json", "log-002.audio-cues.json"], "only the two files")
    wrote = exporter.write("manifest", _models()["manifest"], folder)
    eq(wrote["path"], folder + "/shipcheck.manifest.json", "the manifest has its fixed name")
    again = exporter.write("manifest", _models()["manifest"], folder)
    eq(again["problems"], [{"code": "exporter.file_exists", "name": "shipcheck.manifest.json"}], "never overwritten")


# ---------------------------------------------------------------- the sink


def check_the_sink_names_a_series_and_never_overwrites():
    folder = scratch("sink")
    for number in [1, 2, 3]:
        result = sink.write_series(folder, "s", ".x.json", b"a")
        eq(result["path"], folder + "/s-%03d.x.json" % number, "serial " + str(number))
    put(folder, "s-004.x.json.partial", b"left by a crash")
    eq(sink.write_series(folder, "s", ".x.json", b"a")["path"], folder + "/s-005.x.json", "a stale .partial blocks its name")
    os.mkdir(folder + "/s-006.x.json")
    eq(sink.write_series(folder, "s", ".x.json", b"a")["path"], folder + "/s-007.x.json", "a folder blocks its name")
    eq(vectors.read_bytes(folder + "/s-001.x.json"), b"a", "the content")
    ok(not any(name.endswith(".partial") and name != "s-004.x.json.partial" for name in os.listdir(folder)), "no temporary file is left")
    old = sink.MAX_SERIAL
    sink.MAX_SERIAL = 7
    try:
        full = sink.write_series(folder, "s", ".x.json", b"a")
    finally:
        sink.MAX_SERIAL = old
    eq(full["problems"], [{"code": "exporter.names_exhausted", "first": "s-001.x.json", "last": "s-007.x.json"}], "exhausted")
    eq(full["ok"], False, "not ok")


def check_the_sink_writes_a_fixed_name_once():
    folder = scratch("fixed")
    first = sink.write_fixed(folder, "f.json", b"one")
    eq(first["ok"], True, "written")
    again = sink.write_fixed(folder, "f.json", b"two")
    eq(again["problems"], [{"code": "exporter.file_exists", "name": "f.json"}], "refused")
    eq(vectors.read_bytes(folder + "/f.json"), b"one", "the first content stays")
    put(folder, "g.json.partial", b"")
    eq(sink.write_fixed(folder, "g.json", b"x")["problems"][0]["code"], "exporter.file_exists", "a .partial blocks the name")
    os.symlink(folder + "/nowhere", folder + "/h.json")
    eq(sink.write_fixed(folder, "h.json", b"x")["problems"][0]["code"], "exporter.file_exists", "a dangling link blocks the name")


def check_the_sink_refuses_bad_names_sizes_and_folders():
    folder = scratch("refuse")
    for stem, suffix in [("", ".x.json"), ("a/b", ".x.json"), ("a b", ".x.json"), ("x" * 65, ".x.json"), ("a", ".json"), ("a", ".x.json\n"), ("a", "x.json"), ("a\n", ".x.json")]:
        result = sink.write_series(folder, stem, suffix, b"a")
        eq(result["problems"], [{"code": "exporter.name_invalid", "stem": stem, "suffix": suffix}], "name %r %r" % (stem, suffix))
    eq(sink.write_series(folder, "x" * 64, ".x.json", b"a")["ok"], True, "a stem of 64 is allowed")
    big = sink.write_series(folder, "big", ".x.json", b"x" * (sink.MAX_BYTES + 1))
    eq(big["problems"], [{"code": "exporter.file_too_large", "size": sink.MAX_BYTES + 1, "limit": sink.MAX_BYTES}], "over 8 MiB")
    eq(sink.write_series(folder, "edge", ".x.json", b"x" * sink.MAX_BYTES)["ok"], True, "exactly 8 MiB")
    for missing in [folder + "/nowhere", "relative", ""]:
        eq(sink.write_series(missing, "a", ".x.json", b"a")["problems"], [{"code": "exporter.destination_missing", "folder": missing}], "folder " + repr(missing))
    eq(sink.write_fixed(folder + "/nowhere", "a.json", b"a")["problems"][0]["code"], "exporter.destination_missing", "fixed, missing folder")


def check_the_sink_cleans_up_after_each_failed_step():
    folder = scratch("steps")
    # open: no such folder
    eq(sink.commit(folder + "/nowhere", "a.json", b"x")["problems"][0]["step"], "open", "open")
    # exists: the final name appeared meanwhile
    put(folder, "b.json", b"other")
    result = sink.commit(folder, "b.json", b"x")
    eq(result["problems"][0]["step"], "exists", "exists")
    eq(vectors.read_bytes(folder + "/b.json"), b"other", "the other file is untouched")
    ok(not os.path.lexists(folder + "/b.json.partial"), "the temporary file is removed")
    # write: the disk fills
    real_fdopen = os.fdopen

    def failing_fdopen(descriptor, *arguments, **keywords):
        os.close(descriptor)
        raise OSError(28, "No space left on device")

    os.fdopen = failing_fdopen
    try:
        result = sink.commit(folder, "c.json", b"x")
    finally:
        os.fdopen = real_fdopen
    eq(result["problems"], [{"code": "exporter.write_failed", "name": "c.json", "step": "write", "error": 28}], "write")
    ok(not os.path.lexists(folder + "/c.json.partial"), "the temporary file is removed after a failed write")
    # size: the file is not what was written
    real_length = sink._length
    sink._length = lambda path: -1
    try:
        result = sink.commit(folder, "d.json", b"x")
    finally:
        sink._length = real_length
    eq(result["problems"][0]["step"], "size", "size")
    ok(not os.path.lexists(folder + "/d.json.partial"), "the temporary file is removed after a wrong size")
    eq(real_length(folder + "/nowhere"), -1, "the length of a missing file")
    # rename: the replace fails
    real_replace = os.replace

    def failing_replace(source, target):
        raise OSError(18, "Invalid cross-device link")

    os.replace = failing_replace
    try:
        result = sink.commit(folder, "e.json", b"x")
    finally:
        os.replace = real_replace
    eq(result["problems"], [{"code": "exporter.write_failed", "name": "e.json", "step": "rename", "error": 18}], "rename")
    ok(not os.path.lexists(folder + "/e.json.partial"), "the temporary file is removed after a failed rename")
    eq(sink.commit(folder, "f.json", b"fine")["ok"], True, "and a normal commit still works")


def check_a_temporary_file_that_cannot_be_removed_is_reported_beside_the_first_failure():
    """Regression (E27 review): the cleanup error was swallowed, so a failed write could leave `x.partial` and say nothing."""
    folder = scratch("cleanup")
    real_replace, real_remove = os.replace, os.remove

    def failing_replace(source, target):
        raise OSError(18, "Invalid cross-device link")

    def failing_remove(path):
        raise OSError(13, "Permission denied")

    os.replace, os.remove = failing_replace, failing_remove
    try:
        result = sink.commit(folder, "g.json", b"x")
    finally:
        os.replace, os.remove = real_replace, real_remove
    eq(result["ok"], False, "refused")
    eq(result["problems"], [{"code": "exporter.write_failed", "name": "g.json", "step": "rename", "error": 18}, {"code": "exporter.cleanup_failed", "name": "g.json.partial", "error": 13}], "the first failure first, the leftover named")
    ok(os.path.lexists(folder + "/g.json.partial"), "the leftover is really there")
    ok("remove it by hand" in messages.text(result["problems"][1]), "and the text says what to do")
    os.remove(folder + "/g.json.partial")


def check_the_sink_cannot_write_into_a_folder_that_refuses_it():
    if is_root():
        return
    folder = scratch("readonly")
    os.chmod(folder, 0o500)
    try:
        result = sink.write_series(folder, "a", ".x.json", b"x")
    finally:
        os.chmod(folder, 0o700)
    eq(result["problems"][0]["code"], "exporter.write_failed", "refused by the system")
    eq(result["problems"][0]["step"], "open", "at the open")
    ok(result["problems"][0]["error"] != 0, "with its error number")


def check_inside_refuses_what_leaves_the_chosen_folder():
    root = "/data/out"
    eq(sink.inside(root, "")["path"], "/data/out", "the folder itself")
    eq(sink.inside(root, "a/b")["path"], "/data/out/a/b", "a relative folder")
    eq(sink.inside(root, "a/b/")["path"], "/data/out/a/b", "a trailing slash")
    eq(sink.inside("/data/out/", "a")["path"], "/data/out/a", "a root with a slash")
    for refused in ["/etc", "\\x", "C:/x", "a\\b", "a:b", "../x", "a/../b", "a//b", "./a", "a/./b", "..", "/"]:
        result = sink.inside(root, refused)
        eq(result["problems"], [{"code": "exporter.destination_refused", "destination": refused}], "refuses " + repr(refused))
        eq(result["path"], "", "no path for " + repr(refused))
    eq(sink.inside("relative", "a")["problems"][0]["code"], "exporter.destination_refused", "a relative root")
    eq(sink.inside("", "")["problems"][0]["code"], "exporter.destination_refused", "an empty root")


def check_absolute_paths_are_decided_on_the_text_for_every_host():
    for path in ["/x", "\\x", "C:/x", "C:\\x", "z:/", "\\\\server\\share", "d:\\a b"]:
        ok(sink.is_absolute(path), path + " is absolute")
    for path in ["x", "x/y", "C:", "C:x", "1:/x", "\u00e9:/x", "", ".", "./x"]:
        ok(not sink.is_absolute(path), repr(path) + " is not")
    for path in ["C:/x", "C:\\x", "\\\\server\\share"]:
        ok(ntpath.isabs(path) and sink.is_absolute(path), "ntpath agrees on " + path)
    eq(sink.join("/a", "b"), "/a/b", "join")
    eq(sink.join("/a/", "b"), "/a/b", "join with a slash")
    eq(sink.join("C:\\a\\", "b"), "C:\\a\\b", "join with a backslash")


# ---------------------------------------------------------------- the hash, the walk and the manifest builder


def check_the_hash_never_waits_for_a_fifo_or_reads_a_socket():
    """E25: a FIFO or a socket is not a regular file. Opened for reading, a FIFO blocks until a writer appears."""
    folder = scratch("special-hash")
    if hasattr(os, "mkfifo"):
        os.mkfifo(folder + "/pipe")
        with Guard():
            result = hashing.file_sha256(folder + "/pipe")
        eq(result, {"ok": False, "sha256": "", "size": -1}, "a FIFO is not hashed")
    if hasattr(socket, "AF_UNIX"):
        listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        try:
            listener.bind(folder + "/sock")
            with Guard():
                eq(hashing.file_sha256(folder + "/sock")["ok"], False, "a socket is not hashed")
        finally:
            listener.close()
    eq(hashing.file_sha256(folder)["ok"], False, "a folder is not hashed")
    put(folder, "plain", b"abc")
    eq(hashing.file_sha256(folder + "/plain"), {"ok": True, "sha256": "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "size": 3}, "a regular file")
    put(folder, "big", b"x" * 100)
    eq(hashing.file_sha256(folder + "/big", 1)["size"], 100, "a chunk of one byte")
    if hasattr(os, "symlink") and hasattr(os, "O_NOFOLLOW"):
        os.symlink(folder + "/plain", folder + "/link")
        eq(hashing.file_sha256(folder + "/link")["ok"], False, "a link is not followed")


def check_a_fifo_in_the_build_is_refused_by_name_and_never_hangs():
    """Regression test (E25): the walk listed a FIFO as a file and the hash opened it, blocking for ever. It is refused as
    `exporter.file_unreadable` with its path, and never opened."""
    if not hasattr(os, "mkfifo"):
        return
    root = scratch("fifo")
    put(root, "a.txt", b"a")
    put(root, "sub/b.txt", b"b")
    os.mkfifo(root + "/sub/pipe")
    with Guard():
        result = builder.build({"root": root})
    eq(result["ok"], False, "refused")
    eq(result["problems"], [{"code": "exporter.file_unreadable", "path": "sub/pipe"}], "named by its path")
    top = scratch("fifo-top")
    os.mkfifo(top + "/pipe")
    with Guard():
        eq(builder.build({"root": top})["problems"], [{"code": "exporter.file_unreadable", "path": "pipe"}], "at the top")
    with Guard():
        eq(builder.build({"root": root, "ignore": ["sub"]})["ok"], False, "an ignored folder is still walked, so it is still refused")


def check_the_refused_path_is_cut_like_path_invalid():
    """Regression test (E27 review): `exporter.file_unreadable` carried the whole path of a special file, while `path_invalid`
    cuts it to 200 characters; both are cut the same way."""
    if not hasattr(os, "mkfifo"):
        return
    root = scratch("fifo-long")
    os.mkfifo(root + "/" + "p" * 250)
    with Guard():
        problems = builder.build({"root": root})["problems"]
    eq(problems, [{"code": "exporter.file_unreadable", "path": "p" * 200}], "cut to 200")
    nested = scratch("fifo-long-nested")
    os.makedirs(nested + "/" + "d" * 100)
    os.mkfifo(nested + "/" + "d" * 100 + "/" + "p" * 200)
    with Guard():
        problems = builder.build({"root": nested})["problems"]
    eq(problems, [{"code": "exporter.file_unreadable", "path": ("d" * 100 + "/" + "p" * 200)[:200]}], "a nested path is cut too")


def check_a_unix_socket_in_the_build_is_refused_by_name_and_never_hangs():
    if not hasattr(socket, "AF_UNIX"):
        return
    root = scratch("socket")
    put(root, "a.txt", b"a")
    listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    try:
        listener.bind(root + "/s.sock")
        with Guard():
            result = builder.build({"root": root})
    finally:
        listener.close()
    eq(result["problems"], [{"code": "exporter.file_unreadable", "path": "s.sock"}], "named by its path")


def check_the_walk_lists_files_in_code_point_order_and_counts_what_it_skips():
    root = scratch("walk")
    names = ["b.txt", "a/z.txt", "a/b/c.txt", "a.txt", "A.txt", "_x", "a/B.txt"]
    for name in names:
        put(root, name, name.encode("utf-8"))
    put(root, "shipcheck.manifest.json", b"{}")
    put(root, "sub/shipcheck.manifest.json", b"{}")
    notes = notes_module.Notes()
    result = walk.run(root, [], [], {}, 100, notes)
    eq(result["ok"], True, "walked")
    eq(result["paths"], ["A.txt", "_x", "a.txt", "a/B.txt", "a/b/c.txt", "a/z.txt", "b.txt", "sub/shipcheck.manifest.json"], "sorted by code point")
    eq(result["walked"], 8, "the root manifest is not counted")
    eq(notes.all(), [], "no note")
    notes = notes_module.Notes()
    result = walk.run(root, ["a", "b.txt"], ["*.txt", "sub"], {"_x": False, "a/z.txt": False}, 100, notes)
    eq(result["paths"], ["A.txt", "a.txt", "sub/shipcheck.manifest.json"], "ignore and the subset")
    eq([result["ignored"], result["unlisted"]], [4, 1], "counted: ignored and outside the subset")
    eq(result["found"], {"shipcheck.manifest.json": True, "_x": True, "a/z.txt": True}, "reference targets found, and the root manifest")
    eq(result["hits"], [True, True], "each pattern hit")
    limited = walk.run(root, [], [], {}, 3, notes_module.Notes())
    eq(limited["problems"], [{"code": "exporter.limit_files", "limit": 3}], "the limit")


def check_a_huge_integer_key_is_a_validation_problem_not_a_value_error():
    """Regression (E27 review): `str(10 ** 5000)` raises ValueError in Python 3.12 (4300 digit limit), and the pointer of an
    unknown member was built from `str(key)`."""
    huge = 10 ** 5000
    eq(problems_module.at("/x", huge), "/x", "a key that cannot be written is reported at its container")
    eq(problems_module.at("/x", -huge), "/x", "negative too")
    eq(problems_module.at("/x", 12), "/x/12", "an ordinary int key is written")
    for id in formats.ids():
        result = exporter.encode(id, {huge: 1})
        eq(result["ok"], False, id + " refuses it")
        ok(any(problem["problem"] == "unknown_member" and problem["pointer"] == "" for problem in result["problems"]), id + " names the container: " + str(result["problems"][:2]))
    result = exporter.encode("audio_cues", {"cues": {huge: 1}, "visuals": [], "audioEvents": [], "visualEvents": []})
    eq(result["ok"], False, "nested too")
    ok(any(problem["pointer"] == "/cues" for problem in result["problems"]), "the nested container is named: " + str(result["problems"][:3]))


def check_the_walk_keeps_only_the_names_the_result_needs_in_bounded_memory():
    """Regression (E27 review): a folder of many ignored files held every name until the folder was done."""
    root = scratch("walkmem")
    os.makedirs(root + "/ignored")
    for i in range(40000):
        with open(root + "/ignored/file-with-a-longer-name-%06d.dat" % i, "wb"):
            pass
    put(root, "kept.txt", b"x")
    put(root, "unlisted.txt", b"x")
    tracemalloc.start()
    try:
        result = walk.run(root, ["ignored"], ["kept.txt"], {}, 100, notes_module.Notes())
        peak = tracemalloc.get_traced_memory()[1]
    finally:
        tracemalloc.stop()
    eq(result["paths"], ["kept.txt"], "the one file the manifest lists")
    eq([result["walked"], result["ignored"], result["unlisted"]], [40002, 40000, 1], "every file counted")
    ok(peak < 512 * 1024, "the peak is %d bytes: ignored names are counted, never kept" % peak)
    many = walk.run(root, [], [], {}, 50, notes_module.Notes())
    eq(many["problems"], [{"code": "exporter.limit_files", "limit": 50}], "the limit still holds")
    kept = tracemalloc_peak_of_limit(root)
    ok(kept < 512 * 1024, "a folder over the limit holds at most limit + 1 names: peak %d" % kept)


def tracemalloc_peak_of_limit(root):
    tracemalloc.start()
    try:
        walk.run(root, [], [], {}, 50, notes_module.Notes())
        return tracemalloc.get_traced_memory()[1]
    finally:
        tracemalloc.stop()


def check_the_walk_orders_non_bmp_names_by_code_point_not_by_utf16():
    if sys.getfilesystemencoding().lower().replace("-", "") != "utf8":
        return
    root = scratch("codepoints")
    names = ["\U0001F600.txt", "\uff5e.txt", "z.txt"]
    try:
        for name in names:
            put(root, name, b"x")
    except OSError:
        return
    result = walk.run(root, [], [], {}, 10, notes_module.Notes())
    eq(result["paths"], ["z.txt", "\uff5e.txt", "\U0001F600.txt"], "U+FF5E sorts before U+1F600 (UTF-16 would reverse them)")


def check_links_are_never_followed_and_are_counted():
    if not hasattr(os, "symlink"):
        return
    root = scratch("links")
    outside = scratch("outside")
    put(outside, "secret.txt", b"secret")
    put(root, "real.txt", b"real")
    put(root, "dir/inner.txt", b"inner")
    os.symlink(outside, root + "/to-outside")
    os.symlink(root + "/real.txt", root + "/file-link")
    os.symlink(root, root + "/dir/loop")
    os.symlink(root + "/nowhere", root + "/dangling")
    notes = notes_module.Notes()
    result = walk.run(root, [], [], {}, 100, notes)
    eq(result["paths"], ["dir/inner.txt", "real.txt"], "only the real files")
    eq(len(notes.all()), 1, "one note")
    eq(notes.all()[0]["count"], 4, "four links counted")
    ok(notes.all()[0]["path"] in ["dir/loop", "to-outside", "file-link", "dangling"], "one of them is named")
    built = builder.build({"root": root})
    eq(built["ok"], True, "the manifest of a folder with links")
    eq([entry["path"] for entry in built["model"]["files"]], ["dir/inner.txt", "real.txt"], "links are not listed")


def check_an_unreadable_folder_or_file_is_refused():
    if is_root():
        return
    root = scratch("unreadable")
    put(root, "ok.txt", b"ok")
    put(root, "locked/in.txt", b"x")
    os.chmod(root + "/locked", 0)
    try:
        result = builder.build({"root": root})
    finally:
        os.chmod(root + "/locked", 0o700)
    eq(result["problems"], [{"code": "exporter.file_unreadable", "path": "locked"}], "an unreadable folder")
    os.chmod(root + "/ok.txt", 0)
    try:
        result = builder.build({"root": root})
    finally:
        os.chmod(root + "/ok.txt", 0o600)
    eq(result["problems"], [{"code": "exporter.file_unreadable", "path": "ok.txt"}], "the first unreadable one, in path order")


def check_the_walk_refuses_a_path_the_manifest_cannot_list():
    root = scratch("badpaths")
    put(root, "fine.txt", b"x")
    put(root, "ctl\x01.txt", b"x")
    result = builder.build({"root": root})
    eq(result["problems"], [{"code": "exporter.path_invalid", "path": "ctl\x01.txt"}], "a control character")
    root = scratch("backslash")
    put(root, "a\\b.txt", b"x")
    eq(builder.build({"root": root})["problems"][0]["code"], "exporter.path_invalid", "a backslash")
    root = scratch("long")
    put(root, "x" * 200 + ".txt", b"x")
    eq(builder.build({"root": root})["ok"], True, "a long name inside the limit")
    result = walk.run(root, [], [], {}, 10, notes_module.Notes())
    ok(result["ok"], "walk of a long name")
    deep = "/".join(["d" * 120] * 9) + "/f.txt"
    root = scratch("deep")
    put(root, deep, b"x")
    long_result = builder.build({"root": root})
    eq(long_result["problems"][0]["code"], "exporter.path_invalid", "a path over 1024 code points")
    eq(len(long_result["problems"][0]["path"]), 200, "cut to 200 for the message")


def check_the_manifest_builder_lists_hashes_and_writes():
    root = scratch("build")
    put(root, "game.bin", b"binary")
    put(root, "data/a.txt", b"a")
    put(root, "data/b.txt", b"bb")
    put(root, "data/sub/c.txt", b"ccc")
    config = {
        "root": root,
        "build": {"name": "My\x01 Game", "version": "1.0", "platform": "linux-x64"},
        "rules": [
            {"match": "game.bin", "critical": True, "group": "code"},
            {"match": "data", "group": "content", "required": False},
            {"match": "data/b.txt", "group": "default", "required": True, "critical": False},
        ],
        "references": [{"match": "game.bin", "paths": ["data/a.txt", "data/sub/c.txt"]}],
        "ignore": ["data/sub"],
        "unexpected_report": True,
    }
    result = builder.build(config)
    eq(result["problems"], [], "no problem")
    eq(result["ok"], True, "built")
    files = result["model"]["files"]
    eq([file["path"] for file in files], ["data/a.txt", "data/b.txt", "game.bin"], "ignored folder not listed")
    eq(files[0], {"path": "data/a.txt", "group": "content", "required": False, "size": 1, "sha256": hashing.bytes_sha256(b"a")}, "a rule sets its members")
    eq(files[1], {"path": "data/b.txt", "size": 2, "sha256": hashing.bytes_sha256(b"bb")}, "the format's defaults are left out")
    eq(files[2]["critical"], True, "critical kept")
    eq(files[2]["references"], ["data/a.txt", "data/sub/c.txt"], "references are the declared ones, even into an ignored folder")
    eq(result["model"]["build"], {"name": "My Game", "version": "1.0", "platform": "linux-x64"}, "labels cleaned")
    eq(result["model"]["unexpected"], {"report": True, "ignore": ["data/sub"]}, "unexpected")
    eq(result["model"]["x-exporter"], "shipcheck-renpy " + version.VERSION, "the label")
    eq(result["summary"], {"walked": 4, "listed": 3, "ignored": 1, "unlisted": 0, "bytes": 9}, "summary")
    written = builder.write(dict(config, chunk=2))
    eq(written["ok"], True, "written")
    eq(written["path"], root + "/shipcheck.manifest.json", "in the build folder")
    again = builder.write(config)
    eq(again["ok"], False, "the second write is refused")
    eq(again["problems"], [{"code": "exporter.file_exists", "name": "shipcheck.manifest.json"}], "never overwritten")
    eq(again["path"], "", "no path")
    parsed = vectors.parse(vectors.read_text(written["path"]))
    eq([file["path"] for file in parsed["files"]], ["data/a.txt", "data/b.txt", "game.bin"], "the file lists the same three")
    third = builder.build(config)
    eq(third["ok"], True, "the manifest itself is never listed")
    eq(len(third["model"]["files"]), 3, "still three")


def check_the_builder_refuses_a_wrong_setting_by_its_name():
    root = scratch("config")
    put(root, "a.txt", b"a")
    cases = [
        ({"root": root, "nothing": 1}, "nothing"),
        ({}, "root"),
        ({"root": "relative"}, "root"),
        ({"root": 5}, "root"),
        ({"root": root, "build": 5}, "build"),
        ({"root": root, "build": {"name": 5}}, "build"),
        ({"root": root, "build": {"colour": "x"}}, "build"),
        ({"root": root, "signature": 5}, "signature"),
        ({"root": root, "signature": "a\x01"}, "signature"),
        ({"root": root, "max_files": 0}, "max_files"),
        ({"root": root, "max_files": True}, "max_files"),
        ({"root": root, "max_files": manifest.MAX_FILES + 1}, "max_files"),
        ({"root": root, "chunk": "1"}, "chunk"),
        ({"root": root, "unexpected_report": 1}, "unexpected_report"),
        ({"root": root, "rules": {}}, "rules"),
        ({"root": root, "rules": [{"match": "a"}] * 1001}, "rules"),
        ({"root": root, "rules": [5]}, "rules"),
        ({"root": root, "rules": [{"group": "x"}]}, "rules"),
        ({"root": root, "rules": [{"match": "a", "colour": 1}]}, "rules"),
        ({"root": root, "rules": [{"match": "a", "group": "Bad Group"}]}, "rules"),
        ({"root": root, "rules": [{"match": "a", "group": 5}]}, "rules"),
        ({"root": root, "rules": [{"match": "a", "critical": "yes"}]}, "rules"),
        ({"root": root, "rules": [{"match": "a", "required": 1}]}, "rules"),
        ({"root": root, "rules": [{"match": "../a"}]}, "rules"),
        ({"root": root, "list": ["a\\b"]}, "list"),
        ({"root": root, "list": [5]}, "list"),
        ({"root": root, "ignore": ["a/"]}, "ignore"),
        ({"root": root, "ignore": [5]}, "ignore"),
        ({"root": root, "list": ["a.txt"], "unexpected_report": True}, "unexpected_report"),
        ({"root": root, "references": [{"match": "a", "paths": []}]}, "references"),
        ({"root": root, "references": [{"match": "a", "paths": ["../x"]}]}, "references"),
        ({"root": root, "references": [{"match": "a", "paths": 5}]}, "references"),
        ({"root": root, "references": [{"match": "a", "paths": ["x"] * 1001}]}, "references"),
        ({"root": root, "references": [{"paths": ["x"]}]}, "references"),
        ({"root": root, "references": ["x"]}, "references"),
    ]
    for config, key in cases:
        eq(builder.build(config)["problems"], [{"code": "exporter.config_invalid", "key": key}], "setting " + key + " in " + _short(config))
    eq(builder.build({"root": root + "/nowhere"})["problems"], [{"code": "exporter.build_folder_missing", "folder": root + "/nowhere"}], "a missing folder")
    eq(builder.build({"root": root, "signature": ""})["model"].get("x-exporter"), None, "an empty signature leaves the member out")
    result = builder.write({"root": "relative"})
    eq([result["ok"], result["path"]], [False, ""], "write refuses too")


def check_a_setting_named_by_the_empty_string_is_refused_not_taken_for_success():
    """Regression (E27 review): `_check` answered "" for success, so the key "" looked like success and `build({"": 1})` went on."""
    root = tempfile.mkdtemp()
    for config in [{"root": root, "": 1}, {"root": root, 10 ** 5000: 1}]:
        result = builder.build(config)
        eq(result["ok"], False, "refused")
        eq(result["problems"], [{"code": "exporter.config_invalid", "key": ""}], "named by the empty string")


def check_the_builder_notes_what_matched_nothing_and_what_it_left_out():
    root = scratch("notes")
    put(root, "a.txt", b"a")
    put(root, "b.txt", b"b")
    result = builder.build({
        "root": root,
        "build": {"platform": "Not A Platform", "name": "\x01"},
        "rules": [{"match": "nothing/here", "group": "x"}, {"match": "a.txt", "group": "x"}],
        "list": ["a.txt", "zzz*"],
        "references": [{"match": "no/such", "paths": ["a.txt"]}],
    })
    eq(result["ok"], True, "built")
    eq([entry["code"] for entry in result["notes"]], ["exporter.pattern_unmatched", "exporter.platform_omitted"], "one note per code")
    eq(result["notes"][0]["count"], 3, "three patterns matched nothing")
    eq(result["notes"][0]["pattern"], "zzz*", "the first value is kept")
    eq(result["model"].get("build"), None, "an empty label and a bad platform leave the member out")
    eq(result["summary"]["unlisted"], 1, "b.txt is outside the subset")
    eq([file["path"] for file in result["model"]["files"]], ["a.txt"], "the subset")
    eq(result["notes"][1]["platform"], "Not A Platform", "the platform is named")


def check_a_reference_to_a_missing_file_refuses_the_manifest_and_counts_them():
    root = scratch("refs")
    put(root, "a.txt", b"a")
    put(root, "b.txt", b"b")
    put(root, "skipped/c.txt", b"c")
    result = builder.build({"root": root, "references": [{"match": "*.txt", "paths": ["skipped/c.txt", "gone.bin", "shipcheck.manifest.json"]}], "ignore": ["skipped"]})
    eq(result["problems"], [{"code": "exporter.reference_missing", "file": "a.txt", "target": "gone.bin", "count": 2}], "the first missing, and the count")
    eq(builder.build({"root": root, "references": [{"match": "a.txt", "paths": ["skipped/c.txt"]}], "ignore": ["skipped"]})["ok"], True, "a target in an ignored folder exists")


def check_a_manifest_that_would_hold_too_many_references_is_stopped_early():
    root = scratch("manyrefs")
    for i in range(501):
        put(root, "f%03d.txt" % i, b"x")
    targets = ["t%04d.bin" % i for i in range(1000)]
    result = builder.build({"root": root, "references": [{"match": "*.txt", "paths": targets}]})
    eq(result["problems"], [{"code": "exporter.model_invalid", "problem": "too_many_items", "pointer": "/files/500/references"}], "stopped at the 501st file")


def check_the_builder_stops_at_the_file_limit_and_a_subset_lifts_it():
    root = scratch("limit")
    for i in range(6):
        put(root, "f%d.txt" % i, b"x")
    eq(builder.build({"root": root, "max_files": 5})["problems"], [{"code": "exporter.limit_files", "limit": 5}], "limit")
    subset = builder.build({"root": root, "max_files": 5, "list": ["f1.txt", "f2.txt"]})
    eq([file["path"] for file in subset["model"]["files"]], ["f1.txt", "f2.txt"], "a subset is a valid manifest")
    eq(subset["summary"]["unlisted"], 4, "the rest is counted")


def check_the_builder_refuses_a_group_over_its_grammar_and_cuts_a_long_version():
    root = scratch("invalid")
    put(root, "a.txt", b"a")
    result = builder.build({"root": root, "rules": [{"match": "a.txt", "group": "x" * 41}]})
    eq(result["problems"], [{"code": "exporter.config_invalid", "key": "rules"}], "a group over its grammar is refused as a setting")
    result = builder.build({"root": root, "build": {"version": "v" * 100}})
    eq(result["model"]["build"]["version"], "v" * 64, "a long version is cut")


def check_patterns_match_the_way_the_settings_say():
    eq(pattern.valid("a/b*"), True, "a glob")
    eq(pattern.valid("a/b/"), True, "a trailing slash")
    for bad in ["", "/a", "a//b", "a/../b", "a\\b", "a\x01", 5, None, "x" * 1025]:
        eq(pattern.valid(bad), False, "invalid " + repr(bad)[:20])
    eq(pattern.covers("a", "a"), True, "equal")
    eq(pattern.covers("a", "a/b"), True, "below")
    eq(pattern.covers("a", "ab"), False, "a longer name is not below")
    eq(pattern.matches("a", "a/b/c"), True, "a folder covers what is below")
    eq(pattern.matches("a/", "a/b"), True, "trailing slash")
    eq(pattern.matches("a/b", "a"), False, "not above")
    eq(pattern.matches("*.txt", "x.txt"), True, "glob")
    eq(pattern.matches("*.txt", "dir/x.txt"), False, "a star stays inside one segment")
    eq(pattern.matches("**/x.txt", "a/b/x.txt"), True, "** is any number of segments")
    eq(pattern.matches("**/x.txt", "x.txt"), True, "even none")
    eq(pattern.matches("a/**", "a/b/c"), True, "** at the end")
    eq(pattern.matches("a/*/c", "a/b/c/d"), True, "a folder above a match")
    eq(pattern.matches("a/*/c", "a/b/d"), False, "no match")
    eq(pattern.matches("d?ta", "data/x"), True, "?")
    eq(pattern.matches("d?ta", "dta"), False, "? is one character")
    eq(pattern.matches("Data*", "data/x"), False, "case is never folded")
    eq(pattern.glob("a*b*c", "aXXbYYc"), True, "two stars")
    eq(pattern.glob("a*b*c", "aXXbYY"), False, "needs the end")
    eq(pattern.glob("*", ""), True, "a star matches nothing")
    eq(pattern.glob("**", "abc"), True, "two stars")
    eq(pattern.glob("a?", "a"), False, "? needs a character")
    eq(pattern.glob("", ""), True, "empty")
    eq(pattern.glob("*a", "bab"), False, "backtracking")
    eq(pattern.glob("*a", "baa"), True, "backtracking forward")
    eq(pattern.has_wildcard("a"), False, "no wildcard")
    eq(pattern.has_wildcard("a?"), True, "a wildcard")


def check_the_exporter_label_is_written_in_every_format():
    """The one optional `x-exporter` member (docs/exporters.md 3): written right after `formatVersion`, in the spelling of
    `exporter.signature()`, and the written document reads back as the model plus the two format members."""
    label = exporter.signature()
    for id, model in _models().items():
        labelled = dict(model, **{"x-exporter": label})
        eq(vectors.pairs(formats.script(id).validate(labelled)), [], id + " accepts the label")
        data = formats.script(id).write(labelled).decode("utf-8")
        ok(("\"x-exporter\": \"" + label + "\",\n") in data, id + " writes the label")
        ok(data.index("\"formatVersion\": 1,") < data.index("\"x-exporter\""), id + " writes it after formatVersion")
        if id != "input_sequence":
            back = vectors.parse(data)
            eq(back["x-exporter"], label, id + " reads back")
    bad = dict(_models()["audio_cues"], **{"x-exporter": ""})
    eq(vectors.pairs(formats.AudioCues.validate(bad)), [["invalid_value", "/x-exporter"]], "an empty label is never written")
    eq(vectors.pairs(formats.AudioCues.validate(dict(bad, **{"x-exporter": 5}))), [["wrong_type", "/x-exporter"]], "a label is a string")


def check_the_manifest_writes_each_optional_member_only_when_it_has_content():
    base = {"files": [{"path": "a", "size": 1, "sha256": "0" * 64}]}
    eq(manifest.write(base).decode("utf-8"), "{\n  \"format\": \"shipcheck.manifest\",\n  \"formatVersion\": 1,\n  \"files\": [\n    { \"path\": \"a\", \"size\": 1, \"sha256\": \"" + "0" * 64 + "\" }\n  ]\n}\n", "no optional member")
    plain = dict(base, build={}, unexpected={})
    eq(manifest.write(plain), manifest.write(base), "an empty build and an empty unexpected are not written")
    only_report = dict(base, unexpected={"report": True})
    ok("\"unexpected\": { \"report\": true }," in manifest.write(only_report).decode("utf-8"), "unexpected without ignore")
    with_ignore = dict(base, unexpected={"report": False, "ignore": ["x", "y/z"]})
    ok("\"unexpected\": { \"report\": false, \"ignore\": [\"x\", \"y/z\"] }," in manifest.write(with_ignore).decode("utf-8"), "unexpected with ignore")
    eq(vectors.pairs(manifest.validate(with_ignore)), [], "and it validates")
    refs = {"files": [{"path": "a", "references": ["b", "c"], "critical": True, "required": False, "group": "g"}]}
    ok("\"references\": [\"b\", \"c\"] }" in manifest.write(refs).decode("utf-8"), "references written as a list")
    empty = {"files": []}
    eq(manifest.write(empty).decode("utf-8"), "{\n  \"format\": \"shipcheck.manifest\",\n  \"formatVersion\": 1,\n  \"files\": [\n  ]\n}\n", "no files")


def check_a_read_error_while_hashing_is_a_failed_file_not_a_crash():
    folder = scratch("readerror")
    path = put(folder, "a", b"abc")
    real = os.read

    def failing(descriptor, size):
        raise OSError(5, "Input/output error")

    os.read = failing
    try:
        result = hashing.file_sha256(path)
    finally:
        os.read = real
    eq(result, {"ok": False, "sha256": "", "size": -1}, "the error is a failed file")
    root = scratch("vanished")
    put(root, "a.txt", b"a")
    real_hash = hashing.file_sha256
    hashing.file_sha256 = lambda path, chunk=0: {"ok": False, "sha256": "", "size": -1}
    try:
        result = builder.build({"root": root})
    finally:
        hashing.file_sha256 = real_hash
    eq(result["problems"], [{"code": "exporter.file_unreadable", "path": "a.txt"}], "a file that cannot be hashed refuses the manifest")


def check_a_temporary_file_that_cannot_be_removed_does_not_hide_the_failure():
    folder = scratch("stuck")
    put(folder, "a.json", b"other")
    real = os.remove

    def failing(path):
        raise OSError(1, "Operation not permitted")

    os.remove = failing
    try:
        result = sink.commit(folder, "a.json", b"x")
    finally:
        os.remove = real
    eq(result["problems"][0]["step"], "exists", "the failure is still reported")
    os.remove(folder + "/a.json.partial")


def check_a_choice_that_is_not_a_string_is_wrong_type():
    report = problems_module.Problems()
    eq(check_module.choice(report, 5, "/k", ["a"]), False, "a number")
    eq(check_module.choice(report, ["a"], "/k", ["a"]), False, "a list")
    eq(vectors.pairs(report.items), [["wrong_type", "/k"], ["wrong_type", "/k"]], "wrong_type")


def check_the_builder_hands_back_what_the_validator_refuses():
    root = scratch("validated")
    put(root, "a.txt", b"a")
    result = builder.build({"root": root, "signature": "s" * 121})
    eq(result["ok"], False, "refused")
    eq(vectors.pairs(result["problems"]), [["invalid_value", "/x-exporter"]], "a signature over 120 code points")
    eq(builder.build({"root": root, "signature": "s" * 120})["ok"], True, "120 is allowed")


def check_a_manifest_with_too_many_references_in_all_is_refused_by_the_validator():
    old = manifest.MAX_ALL_REFERENCES
    manifest.MAX_ALL_REFERENCES = 2500
    try:
        names = ["r%04d" % i for i in range(1000)]
        files = [{"path": "f%d" % i, "references": list(names)} for i in range(3)]
        found = vectors.pairs(manifest.validate({"files": files}))
    finally:
        manifest.MAX_ALL_REFERENCES = old
    eq(found, [["too_many_items", "/files/2/references"]], "the third list passes the total")


def check_the_default_group_of_an_ungrouped_file_counts_among_the_64_groups():
    """Regression (E27 review): a file without `group` is in `default` (docs/manifest.md 3.5), which is a 65th group beside 64 named ones."""
    files = [{"path": "g%d" % i, "group": "g%d" % i} for i in range(64)]
    eq(manifest.validate({"files": files}), [], "64 named groups pass")
    eq(vectors.pairs(manifest.validate({"files": files + [{"path": "z"}]})), [["too_many_items", "/files/64"]], "one ungrouped file is a 65th")
    eq(manifest.validate({"files": files[:63] + [{"path": "z"}]}), [], "63 named and the default make 64")
    eq(manifest.validate({"files": files[:63] + [{"path": "z"}, {"path": "y"}, {"path": "x", "group": "default"}]}), [], "default counted once")


def check_the_largest_safe_integer_is_the_same_everywhere():
    from shipcheck.core import model
    eq(model.MAX_SAFE, 2 ** 53 - 1, "2^53 - 1")
    eq(check_module.MAX_SAFE, model.MAX_SAFE, "the check")
    eq(vectors.pairs(manifest.validate({"files": [{"path": "a", "size": model.MAX_SAFE}]})), [], "the largest size")
    eq(vectors.pairs(manifest.validate({"files": [{"path": "a", "size": model.MAX_SAFE + 1}]})), [["invalid_value", "/files/0/size"]], "one more")


def check_the_notes_count_each_code_once():
    notes = notes_module.Notes()
    notes.note("exporter.link_skipped", "path", "a")
    notes.note("exporter.link_skipped", "path", "b")
    notes.note("exporter.platform_omitted")
    eq(notes.all(), [{"code": "exporter.link_skipped", "count": 2, "path": "a"}, {"code": "exporter.platform_omitted", "count": 1}], "notes")


CHECKS = sorted(name for name in dir(sys.modules[__name__]) if name.startswith("check_") and callable(globals()[name]))
