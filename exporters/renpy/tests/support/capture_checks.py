"""The checks of the Ren'Py runtime captures (docs/exporters.md 14.5, E28) that run twice, as the checks of shared.py do: as
`unittest` tests at level 1 (tests/unit/test_captures.py wraps each `check_*` function) and as plain calls on the interpreter
inside the Ren'Py SDK at level 2 (tools/run_level2.py). A check raises AssertionError. The synthetic clock is a number the
test moves; no wall clock reaches a file."""

import os
import sys
import tracemalloc

from shipcheck import runtime as runtime_module
from shipcheck.core import exporter
from shipcheck.core import messages
from shipcheck.core import sink
from shipcheck.core.capture import audio_capture
from shipcheck.core.capture import clock as clock_module
from shipcheck.core.capture import counters
from shipcheck.core.capture import direction
from shipcheck.core.capture import guard
from shipcheck.core.capture import memory
from shipcheck.core.capture import rollover
from shipcheck.core.capture import session as session_module
from shipcheck.core.capture import spool
from shipcheck.core.capture import stability_capture

from . import vectors
from .shared import eq, ok, put, scratch

MS = 1000000  # nanoseconds in a millisecond


class Host:
    """A synthetic engine: the clock is `now` (nanoseconds) and moves only when the test says so."""

    def __init__(self, developer=True, basedir="", gamedir="/nowhere/game", statm="1 2500 3\n", page=4096):
        self.now = 5000 * MS  # the clock starts anywhere: time counts from its first reading
        self.is_developer = developer
        self.base = basedir
        self.game = gamedir
        self.statm = statm
        self.page = page
        self.objects = 1000
        self.lines = []

    def developer(self):
        return self.is_developer

    def basedir(self):
        return self.base

    def gamedir(self):
        return self.game

    def engine(self):
        return "Ren'Py 8.6.2"

    def monotonic_ns(self):
        return self.now

    def read_statm(self):
        return self.statm

    def page_size(self):
        return self.page

    def object_count(self):
        return self.objects

    def log(self, text):
        self.lines.append(text)


class Settings:
    out_dir = ""
    auto_start = False
    release_capture = False
    session = ""
    max_segments = 0
    name = ""
    build = ""
    engine = ""
    cues = []
    visuals = []
    files = {}
    prefixes = {}
    window_ms = 200
    counters = []
    interval_ms = 1000
    warmup_ms = None
    queue_max = 4096


CUES = [{"id": "door", "role": "gameplay", "alternatives": []},
        {"id": "step", "role": "flavor", "alternatives": ["door_open"], "windowMs": 300},
        {"id": "alarm", "role": "gameplay", "alternatives": [], "directional": True}]
VISUALS = ["door_open", "alarm_light"]
RESOURCES = [{"id": "mem", "kind": "memory", "unit": "bytes"}, {"id": "obj", "kind": "objects", "unit": "count"}]


def canonical(path, format_id):
    """Reads a written file with the strict reader, checks that the validator accepts it and that the canonical writer gives the
    same bytes back: the layout of the streamed file is the writer's layout. Returns the model."""
    with open(path, "rb") as stream:
        data = stream.read()
    model = vectors.parse(data.decode("utf-8"))
    encoded = exporter.encode(format_id, model)
    ok(encoded["ok"], path + " validates: " + str(encoded["problems"][:2]))
    ok(encoded["bytes"] == data, path + " is the bytes of the canonical writer")
    return model


def stability(folder, **extra):
    config = {"requested": True, "developer": True, "folder": folder, "stem": "run", "resources": RESOURCES}
    config.update(extra)
    capture = stability_capture.StabilityCapture()
    return capture, capture.start(config)


def audio(folder, **extra):
    config = {"requested": True, "developer": True, "folder": folder, "stem": "run", "cues": CUES, "visuals": VISUALS}
    config.update(extra)
    capture = audio_capture.AudioCapture()
    return capture, capture.start(config)


def names(folder):
    return sorted(os.listdir(folder))


def codes(summary):
    return [note["code"] for note in summary["notes"]]


# ---------------------------------------------------------------- the small pieces

def check_the_rollover_constants_and_functions():
    eq(rollover.BYTES, 6291456, "6 MiB")
    eq(rollover.SOFT_BYTES, 5662305, "90% of 6 MiB, in integers")
    eq(rollover.SEGMENTS["audio_cues"], 6, "audio files")
    eq(rollover.SEGMENTS["session_stability"], 3, "series files")
    for number, count in [[0, 1], [9, 1], [10, 2], [999, 3], [1000, 4], [9007199254740991, 16], [10 ** 15, 16], [10 ** 30, 16]]:
        eq(rollover.digits(number), count, "digits of " + str(number))
    eq(rollover.soft(100000), 90000, "soft of the audio cap")
    eq(rollover.soft(1), 1, "soft is at least 1")
    eq(rollover.soft(0), 1, "soft of nothing is 1")
    ok(rollover.stability_full(5, 0, 0, 0, 5, 100), "own samples at the cap")
    ok(rollover.stability_full(0, 7, 0, 0, 5, 7), "file samples at the cap")
    ok(rollover.stability_full(0, 0, rollover.BYTES, 0, 5, 7), "bytes at the cap")
    ok(not rollover.stability_full(4, 6, 10, 10, 5, 7), "below every cap")
    eq(rollover.audio_hard(False, 0, 0, rollover.BYTES, 0, 5, 5), "bytes", "bytes first")
    eq(rollover.audio_hard(True, 0, 5, 0, 0, 5, 5), "visual_events", "visual cap")
    eq(rollover.audio_hard(False, 5, 0, 0, 0, 5, 5), "audio_events", "audio cap")
    eq(rollover.audio_hard(False, 0, 5, 0, 0, 5, 5), "", "the other array's cap does not force a row of this one")
    ok(rollover.audio_soft(90, 0, 0, 0, 100, 100), "audio at 90%")
    ok(rollover.audio_soft(0, 90, 0, 0, 100, 100), "visual at 90%")
    ok(rollover.audio_soft(0, 0, rollover.SOFT_BYTES, 0, 100, 100), "bytes at 90%")
    ok(not rollover.audio_soft(89, 89, 0, 0, 100, 100), "below 90%")


def check_the_direction_sectors():
    expected = {0: 1, 22: 1, -22: 1, 23: 2, 67: 2, 68: 3, 90: 3, 112: 3, 113: 4, 157: 4, 158: 5, 180: 5, 202: 5, 203: 6, 247: 6,
                248: 7, 270: 7, 292: 7, 293: 8, 337: 8, 338: 1, 360: 1, -90: 7, -23: 8, 720: 1, 383: 2}
    for degrees in expected:
        eq(direction.sector(degrees), expected[degrees], "sector of " + str(degrees))
    for bad in [True, 1.5, "90", None]:
        eq(direction.sector(bad), 0, "not an int: " + repr(bad))


def check_resident_memory_is_read_from_statm_text():
    eq(memory.resident_bytes("100 2500 30\n", 4096), 10240000, "pages times the page size")
    for bad in ["", "1", "1 x 3", "1 -5 3", "1 ٣ 3", "1 " + "9" * 16 + " 3"]:
        eq(memory.resident_bytes(bad, 4096), -1, "refused: " + repr(bad[:20]))
    eq(memory.resident_bytes("1 5 3", 0), -1, "no page size")
    eq(memory.resident_bytes("1 5 3", True), -1, "a bool is not a page size")
    eq(memory.resident_bytes(None, 4096), -1, "not text")


def check_the_clock_counts_integers_from_its_first_reading():
    now = [123456789012]
    clock = clock_module.Clock(lambda: now[0])
    eq(clock.micros(), 0, "starts at 0")
    now[0] += 2500999
    eq(clock.micros(), 2500, "microseconds, floored")
    eq(clock.millis(), 2, "milliseconds, floored")
    now[0] += 7 * 10 ** 9
    eq(clock.millis(), 7002, "seven seconds on")


def check_the_switch_values_are_checked_and_a_wrong_one_starts_nothing():
    good = guard.parse_switch({"--out": "/tmp/x", "--kinds": "audio,stability", "--session": "run_1", "--max-segments": "3"})
    eq(good, {"folder": "/tmp/x", "stem": "run_1", "max_segments": 3, "kinds": ["audio", "stability"], "problems": []}, "all valid")
    eq(guard.parse_switch({}), {"folder": "", "stem": "", "max_segments": 0, "kinds": [], "problems": []}, "none given")
    for values in [{"--out": ""}, {"--out": "relative/x"}, {"--out": "/a/../b"}, {"--out": "/a\\..\\b"}, {"--out": "/a\nb"},
                   {"--session": "a b"}, {"--session": ""}, {"--session": "x" * 65}, {"--max-segments": "0"}, {"--max-segments": "1000"},
                   {"--max-segments": "3\n"}, {"--max-segments": "x"}, {"--kinds": "audio,audio"}, {"--kinds": "performance"},
                   {"--kinds": ""}, {"--kinds": "audio,"}]:
        found = guard.parse_switch(values)
        eq(len(found["problems"]), 1, "one problem for " + str(values))
        eq(found["problems"][0]["code"], "exporter.switch_invalid", "the code for " + str(values))
        ok(len(found["problems"][0]["argument"]) <= 64, "the argument is cut")
        ok(found["kinds"] == [] or "--kinds" not in values, "no kinds taken from a wrong value")
    long = guard.parse_switch({"--out": "x" * 200})
    eq(len(long["problems"][0]["argument"]), 64, "an argument is cut to 64")


def check_the_release_guard_and_the_output_folder_rules():
    eq(guard.decide(False, True, True), [{"code": "exporter.capture_not_requested"}], "not asked for")
    eq(guard.decide(True, False, False), [{"code": "exporter.release_blocked"}], "a release build")
    eq(guard.decide(True, False, True), [], "release_capture set")
    eq(guard.decide(True, True, False), [], "a developer build")
    eq(guard.out_folder("/x/y", False, "/p"), {"folder": "/x/y", "problems": []}, "an explicit folder is taken in any build")
    eq(guard.out_folder("", True, "/p"), {"folder": "/p/shipcheck-out", "problems": []}, "the developer default")
    eq(guard.out_folder("", False, "/p")["problems"], [{"code": "exporter.out_missing"}], "a build writes nothing by default")
    eq(guard.out_folder("", True, "")["problems"], [{"code": "exporter.out_missing"}], "no project folder")
    root = scratch("guard")
    game = put(root, "game/a.rpy")[:-len("/a.rpy")]
    os.makedirs(root + "/out")
    ok(guard.inside(game, game), "the game folder itself")
    ok(guard.inside(game + "/sub/deeper", game), "below the game folder")
    ok(not guard.inside(root + "/out", game), "a sibling")
    ok(not guard.inside(game + "x", game), "a name that only starts the same")
    ok(guard.inside(root, ""), "no game folder known: refused, a folder cannot be shown to lie outside it")
    if hasattr(os, "symlink"):
        os.symlink(game, root + "/out/link")
        ok(guard.inside(root + "/out/link", game), "a link into the game folder is resolved")


# ---------------------------------------------------------------- the spool

def check_the_spool_keeps_rows_in_order_and_refuses_what_a_format_cannot_write():
    folder = scratch("spool")
    row = spool.Spool()
    ok(row.open(folder + "/a.shipcheck-spool", 3, 4), "opens")
    eq(row.rows, 0, "no rows")
    for i in range(10):
        ok(row.put(i, i * 2, i * 3), "row %d" % i)
    for bad in [[-1, 0, 0], [0, -1, 0], [0, 0, -1], [spool.MAX_VALUE + 1, 0, 0], [True, 0, 0], [0, 1.5, 0], [0, "1", 0], [0, 0, None]]:
        ok(not row.put(*bad), "refused " + repr(bad))
    ok(row.put(spool.MAX_VALUE, spool.MAX_VALUE, spool.MAX_VALUE), "the largest value is accepted")
    eq(row.rows, 11, "refused rows are not counted")
    ok(not row.failed, "refusing a value does not fail the spool")
    ok(row.rewind(), "rewinds")
    first = list(row.chunk(4))
    eq(first, [0, 0, 0, 1, 2, 3, 2, 4, 6, 3, 6, 9], "the first four rows")
    rest = list(row.chunk(100))
    eq(len(rest), 7 * 3, "the other seven")
    eq(rest[-3:], [spool.MAX_VALUE] * 3, "the last row")
    eq(list(row.chunk(5)), [], "empty at the end")
    row.discard()
    eq(names(folder), [], "discard deletes the file")
    ok(not row.put(1, 1, 1), "no row after discard")
    row.discard()


def check_the_spool_columns_past_the_count_are_ignored():
    folder = scratch("spool2")
    row = spool.Spool()
    row.open(folder + "/a.shipcheck-spool", 2, 4)
    ok(row.put(1, 2, "not a number", -5), "columns past 2 are not looked at")
    row.rewind()
    eq(list(row.chunk(4)), [1, 2], "two columns")
    row.discard()
    wide = spool.Spool()
    wide.open(folder + "/b.shipcheck-spool", 4, 2)
    ok(wide.put(1, 2, 3, 4), "four columns")
    ok(not wide.put(1, 2, 3, -1), "the fourth is checked")
    wide.rewind()
    eq(list(wide.chunk(2)), [1, 2, 3, 4], "four columns back")
    wide.discard()


def check_the_spool_reports_a_file_it_cannot_create_or_write():
    folder = scratch("spool3")
    row = spool.Spool()
    ok(not row.open(folder + "/missing/a.shipcheck-spool", 2, 4), "no folder")
    ok(row.failed and row.error != 0, "the error is kept")
    ok(not row.put(1, 1), "a failed spool takes no row")
    ok(not row.rewind(), "and cannot be rewound")
    row.discard()
    if os.path.exists("/dev/full"):
        full = spool.Spool()
        ok(full.open("/dev/full", 2, 2), "the device opens")
        ok(full.put(1, 1), "the first row is buffered")
        ok(not full.put(2, 2), "the flush fails on the full device")
        ok(full.failed and full.error != 0, "and says so")
        ok(not full.rewind(), "a failed spool does not rewind")
        try:
            full._file.close()
        except OSError:
            pass  # closing a file whose last write failed reports it again
        full._file = None
        full.discard()


# ---------------------------------------------------------------- the session

def begin(folder, **extra):
    config = {"requested": True, "developer": True, "folder": folder, "stem": "run"}
    config.update(extra)
    session = session_module.Session()
    return session, session.begin(config, 3)


def check_a_session_refuses_a_bad_start_and_changes_nothing():
    folder = scratch("session")
    session, problems = begin(folder, requested=False)
    eq(problems, [{"code": "exporter.capture_not_requested"}], "not requested")
    eq(session.state, session_module.IDLE, "still idle")
    session, problems = begin(folder, developer=False)
    eq(problems, [{"code": "exporter.release_blocked"}], "a release build")
    eq(names(folder), [], "nothing written, nothing created")
    ok(begin(folder, developer=False, release_capture=True)[1] == [], "release_capture opens it")
    eq(begin(folder + "/nope")[1], [{"code": "exporter.destination_missing", "folder": folder + "/nope"}], "no folder")
    eq(begin("relative")[1][0]["code"], "exporter.destination_missing", "a relative folder")
    eq(begin(folder, stem="a b")[1], [{"code": "exporter.name_invalid", "stem": "a b", "suffix": ""}], "a bad stem")
    for value in [0, 1000, "3", True]:
        eq(begin(folder, max_segments=value)[1], [{"code": "exporter.config_invalid", "key": "max_segments"}], "segments " + repr(value))
    eq(begin(folder, signature="a\nb")[1], [{"code": "exporter.config_invalid", "key": "signature"}], "a bad signature")
    eq(begin(folder, signature=5)[1], [{"code": "exporter.config_invalid", "key": "signature"}], "a signature that is not text")
    game = folder + "/game"
    os.makedirs(game + "/out")
    eq(begin(game + "/out", game_dir=game)[1], [{"code": "exporter.destination_in_game", "destination": game + "/out"}], "below game/")
    ok(begin(folder, game_dir=game)[1] == [], "a folder beside game/ is fine")
    session, problems = begin(folder)
    eq(problems, [], "a good start")
    eq(session.begin({"requested": True, "developer": True, "folder": folder, "stem": "run"}, 3), [{"code": "exporter.capture_already_running"}], "twice")


def check_a_start_deletes_the_spool_files_a_killed_run_left_and_says_so():
    folder = scratch("stale")
    for name in ["run.audio_ev.shipcheck-spool", "old-1.stab_mem.shipcheck-spool", "keep.json", "x.shipcheck-spool", "a b.k.shipcheck-spool"]:
        put(folder, name, b"1234")
    session, problems = begin(folder)
    eq(problems, [], "starts")
    eq(names(folder), ["a b.k.shipcheck-spool", "keep.json", "x.shipcheck-spool"], "only the spool files of ours are gone")
    eq(sorted(note["name"] for note in session.notes()), ["old-1.stab_mem.shipcheck-spool", "run.audio_ev.shipcheck-spool"], "and said")
    eq(session.notes()[0]["code"], "exporter.spool_discarded", "the code")
    put(folder, "run.audio_ev.shipcheck-spool", b"live")
    begin(folder, discard_stale=False)
    ok("run.audio_ev.shipcheck-spool" in names(folder), "the second capture of one start leaves the first's live spools")


def check_a_session_counts_notes_and_stops_at_its_caps():
    folder = scratch("notes")
    session, problems = begin(folder, max_segments=2)
    session.note("exporter.sample_dropped", "reason", "time_order")
    session.note("exporter.sample_dropped", "reason", "time_order", times=4)
    session.note("exporter.sample_dropped", "reason", "value_range")
    session.note("exporter.segment_empty")
    for i in range(500):
        session.note("exporter.cue_file_unmapped", "file", "f%d" % i, first_only=True)
    eq(session.notes(), [{"code": "exporter.sample_dropped", "count": 5, "reason": "time_order"},
                         {"code": "exporter.sample_dropped", "count": 1, "reason": "value_range"},
                         {"code": "exporter.segment_empty", "count": 1},
                         {"code": "exporter.cue_file_unmapped", "count": 500, "file": "f0"}], "grouped, first value kept")
    ok(session.may_write(), "no file yet")
    session.files.append("a")
    session.files.append("b")
    ok(not session.may_write(), "the cap")
    session.exhaust()
    eq(session.state, session_module.EXHAUSTED, "exhausted")
    eq(session.notes()[-1], {"code": "exporter.segments_exhausted", "count": 1, "max": "2"}, "said once")
    session.fail({"code": "exporter.spool_failed", "step": "write", "error": 28})
    eq(session.state, session_module.FAILED, "failed")
    eq(session.summary()["state"], "failed", "the summary says so")
    eq(session.summary()["files"], ["a", "b"], "and lists the files")


# ---------------------------------------------------------------- counters

def check_the_counter_declarations_are_checked_one_by_one():
    parsed = counters.parse([{"id": "mem", "source": "memory_resident"}, {"id": "mine", "kind": "other", "unit": "count", "maxGrowthPerMinute": 5},
                             {"id": "fn", "kind": "handles", "unit": "count", "callable": len}])
    ok(parsed["ok"], "valid")
    eq(parsed["resources"], [{"id": "mem", "kind": "memory", "unit": "bytes"}, {"id": "mine", "kind": "other", "unit": "count", "maxGrowthPerMinute": 5},
                             {"id": "fn", "kind": "handles", "unit": "count"}], "resources")
    eq(parsed["sources"], ["memory_resident", "", ""], "sources")
    eq(parsed["callables"], [None, None, len], "callables")
    cases = [[[], "none_declared"], [None, "none_declared"], [[5], "not_an_object"], [[{"id": 5, "kind": "x", "unit": "y"}], "id_missing"],
             [[{"kind": "other", "unit": "count"}], "id_missing"], [[{"id": "a", "source": "nothing"}], "source_unknown"],
             [[{"id": "a", "source": 7}], "source_unknown"], [[{"id": "a", "source": "object_count", "unit": "count"}], "source_with_kind"],
             [[{"id": "a", "source": "object_count", "callable": len}], "source_with_kind"], [[{"id": "a", "unit": "count"}], "kind_missing"],
             [[{"id": "a", "kind": "other"}], "kind_missing"], [[{"id": "a", "kind": "other", "unit": "count", "callable": 5}], "callable_invalid"],
             [[{"id": "a", "kind": "other", "unit": "count", "extra": 1}], "unknown_key"]]
    for declared, reason in cases:
        found = counters.parse(declared)
        ok(not found["ok"], "refused " + reason)
        eq(found["problems"][0]["reason"], reason, "the reason of " + repr(declared))
        eq(found["problems"][0]["code"], "exporter.counter_invalid", "the code")
    long = counters.parse([{"id": "x" * 200}])
    eq(len(long["problems"][0]["id"]), 64, "an id in a problem is cut")
    for value in [100, 1000, 60000]:
        ok(counters.interval_ok(value), "interval " + str(value))
    for value in [99, 60001, "1000", True, None, 1.5]:
        ok(not counters.interval_ok(value), "interval " + repr(value))


# ---------------------------------------------------------------- session stability

def check_a_stability_capture_writes_the_canonical_bytes_and_rolls_over():
    folder = scratch("stab")
    capture, problems = stability(folder, max_file_samples=5, max_segments=4, warmup_ms=1500, name="My Game", build="1.0")
    eq(problems, [], "starts")
    eq(len(names(folder)), 2, "two spool files, one per resource")
    for step in range(9):
        t = step * 1000
        if capture.tick_due(t):
            ok(capture.sample(0, t, 1000 + step), "memory sample")
            ok(capture.sample(1, t, 50 + step), "object sample")
    summary = capture.stop()
    eq(summary["state"], "stopped", "stopped")
    eq(len(summary["files"]), 4, "9 ticks of 2 samples at 5 a file: 18 samples, 4 files")
    eq(names(folder), sorted(os.path.basename(path) for path in summary["files"]), "only the files are left, no spool")
    counts = []

    for number, path in enumerate(summary["files"]):
        ok(os.path.basename(path).startswith("run-00%d." % (number + 1)), "the series name " + path)
        model = canonical(path, "session_stability")
        eq(model["x-exporter"], exporter.signature(), "the signature")
        eq(model["session"], {"name": "My Game", "build": "1.0", "warmupMs": 1500 if number == 0 else 0}, "labels, warm-up 0 in a continuation")
        eq([resource["id"] for resource in model["resources"]], ["mem", "obj"], "the resources")
        counts.append(sum(len(resource["samples"]) for resource in model["resources"]))
    eq(counts, [5, 5, 5, 3], "samples per file")
    eq(capture.samples_written, 18, "counted")


def check_a_stability_capture_drops_rows_the_format_would_refuse_and_never_edits_them():
    folder = scratch("stab2")
    capture, problems = stability(folder)
    eq(problems, [], "starts")
    ok(capture.sample(0, 1000, 5), "first")
    for bad, reason in [[(0, 1000, 6), "time_order"], [(0, 999, 6), "time_order"], [(0, -1, 6), "time_range"], [(0, 2 ** 40, 6), "time_range"],
                        [(0, 2000, -1), "value_range"], [(0, 2000, 2 ** 53), "value_range"], [(0, 2000, 1.5), "value_range"], [(0, 2000, True), "value_range"],
                        [(0, 2000.0, 1), "time_range"], [(2, 2000, 1), "unknown_resource"], [(-1, 2000, 1), "unknown_resource"], [("0", 2000, 1), "unknown_resource"]]:
        ok(not capture.sample(*bad), "dropped " + repr(bad))
    ok(capture.sample(0, 2000, 7), "a good row after the bad ones")
    summary = capture.stop()
    reasons = sorted(note["reason"] for note in summary["notes"] if note["code"] == "exporter.sample_dropped")
    eq(reasons, ["time_order", "time_range", "unknown_resource", "value_range"], "each reason once, counted")
    eq(sum(note["count"] for note in summary["notes"]), 12, "twelve dropped")
    model = canonical(summary["files"][0], "session_stability")
    eq(model["resources"][0]["samples"], [[1000, 5], [2000, 7]], "only the good rows")
    eq(model["resources"][1]["samples"], [], "an empty list is written")
    ok(capture.stop() == capture.session.summary(), "stop twice is safe")
    ok(not capture.sample(0, 3000, 1), "a stopped capture takes nothing")
    eq(capture.session.ignored, 1, "and counts it")
    ok(not capture.tick_due(9000), "no tick after the stop")


def check_a_stability_capture_stops_at_its_file_cap_and_says_so():
    folder = scratch("stab3")
    capture, problems = stability(folder, max_samples=2, max_segments=2)
    eq(problems, [], "starts")
    for step in range(10):
        capture.sample(0, step * 10, step)
    summary = capture.stop()
    eq(summary["state"], "exhausted", "the cap is reached")
    eq(len(summary["files"]), 2, "two files")
    ok("exporter.segments_exhausted" in codes(summary), "said")
    eq(summary["ignored"], 6, "six ignored")
    eq(canonical(summary["files"][0], "session_stability")["resources"][0]["samples"], [[0, 0], [10, 1]], "the first file")
    eq(canonical(summary["files"][1], "session_stability")["resources"][0]["samples"], [[20, 2], [30, 3]], "the second")


def check_a_stability_capture_refuses_a_bad_declaration_before_it_writes():
    folder = scratch("stab4")
    for extra, key in [[{"interval_ms": 99}, "interval_ms"], [{"interval_ms": "x"}, "interval_ms"], [{"max_samples": 45001}, "max_samples"],
                       [{"max_samples": 0}, "max_samples"], [{"max_file_samples": 180001}, "max_file_samples"], [{"resources": "x"}, "resources"],
                       [{"resources": [5]}, "resources"]]:
        capture, problems = stability(folder, **extra)
        eq(problems, [{"code": "exporter.config_invalid", "key": key}], "refused " + key)
        eq(capture.session.state, session_module.IDLE, "idle")
        eq(names(folder), [], "nothing written")
    capture, problems = stability(folder, resources=[])
    eq(problems[0]["code"], "exporter.model_invalid", "the format refuses no resource")
    capture, problems = stability(folder, resources=[{"id": "Bad Id", "kind": "memory", "unit": "bytes"}])
    eq(problems[0]["code"], "exporter.model_invalid", "an id is refused, never rewritten")
    capture, problems = stability(folder, resources=[{"id": "a", "kind": "memory", "unit": "count"}])
    eq(problems[0]["code"], "exporter.model_invalid", "a kind and unit that do not go together")
    eq(names(folder), [], "still nothing written")
    capture, problems = stability(folder + "/gone")
    eq(problems[0]["code"], "exporter.destination_missing", "no folder")
    capture, problems = stability(folder, name="\u0001\u0002")
    eq(problems, [], "a label that cleans to nothing is left out")
    capture.sample(0, 5, 5)
    model = canonical(capture.stop()["files"][0], "session_stability")
    ok("session" not in model, "no empty session object")


def check_a_stability_capture_that_cannot_open_or_write_its_spool_fails_cleanly():
    folder = scratch("stab5")
    capture, problems = stability(folder)
    eq(problems, [], "starts")
    capture.sample(0, 10, 1)
    for row in capture._spools:
        row._file.close()
    ok(not capture.stop()["files"], "a spool that cannot be read writes no file")
    eq(capture.session.state, session_module.FAILED, "and says failed")
    ok("exporter.spool_failed" in codes(capture.session.summary()), "with the code")
    eq([name for name in names(folder) if name.endswith(".json")], [], "no file")
    capture, problems = stability(folder)
    eq(problems, [], "starts again")
    os.remove(folder + "/run.stab_mem.shipcheck-spool")
    os.remove(folder + "/run.stab_obj.shipcheck-spool")
    os.rmdir(folder)
    capture.sample(0, 10, 1)
    capture.sample(1, 10, 1)
    summary = capture.stop()
    eq(summary["files"], [], "a folder that vanished writes nothing")
    eq(summary["state"], "failed", "failed")


def check_a_stability_capture_survives_a_roll_whose_new_spool_cannot_be_opened():
    folder = scratch("stab6")
    capture, problems = stability(folder, max_samples=1)
    eq(problems, [], "starts")
    ok(capture.sample(0, 1, 1), "first")
    capture.session.spool_path = lambda kind: folder + "/missing/x"
    ok(not capture.sample(0, 2, 2), "the roll needs a spool in a folder that is gone")
    eq(capture.session.state, session_module.FAILED, "failed")
    ok("exporter.spool_failed" in codes(capture.session.summary()), "and says so")
    eq(len(capture.session.files), 1, "the first file was written")


def check_the_stability_tick_never_catches_up():
    folder = scratch("stab7")
    capture, problems = stability(folder, interval_ms=500)
    ok(capture.tick_due(0), "the first call is due")
    ok(not capture.tick_due(499), "not yet")
    ok(capture.tick_due(500), "due")
    ok(capture.tick_due(10000), "a stall gives one tick")
    ok(not capture.tick_due(10001), "not a burst")
    ok(capture.tick_due(10500), "and the next after one interval")
    capture.stop()


# ---------------------------------------------------------------- audio cues

def check_an_audio_capture_writes_the_canonical_bytes():
    folder = scratch("audio")
    capture, problems = audio(folder, name="Demo", window_ms=250, files={"audio/door.ogg": "door"}, prefixes={"audio/step_": "step"})
    eq(problems, [], "starts")
    eq(names(folder), ["run.audio_ev.shipcheck-spool", "run.audio_vi.shipcheck-spool"], "two spools")
    eq(capture.feed([(1000, "file", "audio/door.ogg", 0), (1500, "visual", "door_open", 0), (3000, "file", "audio/step_1.ogg", 0)]), 3, "three rows")
    ok(capture.cue(4000, "alarm", 3), "a directional cue with a sector")
    ok(capture.visual(4000, "alarm_light", 3), "its visual")
    summary = capture.stop()
    eq(summary["state"], "stopped", "stopped")
    eq(len(summary["files"]), 1, "one file")
    model = canonical(summary["files"][0], "audio_cues")
    eq(model["audioEvents"], [[1000, 0, 0], [3000, 1, 0], [4000, 2, 3]], "audio rows: t in microseconds, cue index, direction")
    eq(model["visualEvents"], [[1500, 0, 0], [4000, 1, 3]], "visual rows")
    eq(model["log"], {"name": "Demo"}, "labels")
    eq(model["cues"], CUES, "the catalogue is written as given")
    eq(names(folder), [os.path.basename(summary["files"][0])], "no spool left")


def check_an_audio_capture_maps_files_exactly_then_by_the_longest_prefix_and_counts_the_rest():
    folder = scratch("audio2")
    capture, problems = audio(folder, files={"voice/a.ogg": "door"}, prefixes={"voice/": "step", "voice/long_": "alarm"})
    eq(problems, [], "starts")
    eq(capture.cue_of("voice/a.ogg"), "door", "exact wins over a prefix")
    eq(capture.cue_of("voice/b.ogg"), "step", "a prefix")
    eq(capture.cue_of("voice/long_x.ogg"), "alarm", "the longest prefix")
    eq(capture.cue_of("music/x.ogg"), None, "none")
    eq(capture.cue_of(5), None, "not a name")
    for i in range(300):
        capture.feed([(i, "file", "music/%d.ogg" % i, 0)])
    eq(capture.audio_written, 0, "nothing written for an unmapped file")
    summary = capture.stop()
    eq(summary["files"], [], "no row, no file")
    unmapped = [note for note in summary["notes"] if note["code"] == "exporter.cue_file_unmapped"]
    eq(unmapped, [{"code": "exporter.cue_file_unmapped", "count": 300, "file": "music/0.ogg"}], "one note, the first name kept, memory bounded")
    ok("exporter.segment_empty" in codes(summary), "and the empty file is said")
    capture, problems = audio(scratch("audio2b"), files={"x.ogg": "door"})
    capture.stop()
    ok(not capture.feed([(1, "file", "x.ogg", 0)]), "a stopped capture takes no file")
    eq(capture.session.ignored, 1, "counted as ignored")
    ok(not capture.feed([(1, "file", "y.ogg", 0)]), "nor an unmapped one")
    eq(capture.session.ignored, 2, "ignored too")


def check_an_audio_capture_enters_a_batch_in_timestamp_order():
    folder = scratch("audio3")
    capture, problems = audio(folder)
    eq(problems, [], "starts")
    # the order the audio thread and the game thread produced them in is not the order of their times
    batch = [(900, "cue", "step", 0), (500, "cue", "door", 0), (500, "visual", "door_open", 0), (700, "cue", "step", 0), (500, "cue", "step", 0)]
    eq(capture.feed(batch), 5, "all five")
    model = canonical(capture.stop()["files"][0], "audio_cues")
    eq(model["audioEvents"], [[500, 0, 0], [500, 1, 0], [700, 1, 0], [900, 1, 0]], "a stable sort by t: equal times keep the order given")
    eq(model["visualEvents"], [[500, 0, 0]], "visuals")
    capture, problems = audio(scratch("audio3b"))
    capture.feed([(5, "cue", "door", 0), ("x", "cue", "door", 0), (None, "visual", "door_open", 0)])
    summary = capture.stop()
    eq([note["reason"] for note in summary["notes"] if note["code"] == "exporter.cue_event_dropped"], ["time_range"], "a time that is not an int is dropped")


def check_an_audio_capture_drops_rows_the_format_would_refuse():
    folder = scratch("audio4")
    capture, problems = audio(folder)
    ok(capture.cue(100, "door"), "good")
    for call, args, reason in [["cue", (50, "door"), "time_order"], ["cue", (200, "nothing"), "unknown_cue"], ["cue", (200, 5), "unknown_cue"],
                               ["visual", (200, "nothing"), "unknown_visual"], ["cue", (-1, "door"), "time_range"], ["cue", (2 ** 53, "door"), "time_range"],
                               ["cue", (200, "door", 9), "direction_range"], ["cue", (200, "door", -1), "direction_range"], ["cue", (200, "door", True), "direction_range"],
                               ["cue", (200.0, "door"), "time_range"], ["visual", (200, "door_open", 99), "direction_range"]]:
        ok(not getattr(capture, call)(*args), "dropped " + repr(args))
        ok(reason in [note.get("reason") for note in capture.session.notes()], "noted as " + reason)
    ok(not capture.cue(300, "door", 2), "a sector for a cue that is not directional")
    ok(not capture.cue(300, "alarm", 0), "no sector for a directional cue")
    ok(capture.visual(300, "alarm_light", 0), "a visual may say nothing about direction")
    summary = capture.stop()
    eq([note["cue"] for note in summary["notes"] if note["code"] == "exporter.direction_mismatch"], ["door", "alarm"], "mismatches named")
    eq(canonical(summary["files"][0], "audio_cues")["audioEvents"], [[100, 0, 0]], "only the good row")


def check_an_audio_capture_refuses_a_bad_catalogue_before_it_writes():
    folder = scratch("audio5")
    no_role = [{"id": "x", "alternatives": []}]
    for extra, expected in [[{"cues": no_role}, {"code": "exporter.cue_role_missing", "cue": "x"}], [{"cues": []}, {"code": "exporter.config_invalid", "key": "cues"}],
                            [{"cues": [5]}, {"code": "exporter.config_invalid", "key": "cues"}], [{"visuals": "x"}, {"code": "exporter.config_invalid", "key": "visuals"}],
                            [{"window_ms": 0}, {"code": "exporter.config_invalid", "key": "window_ms"}], [{"window_ms": 10001}, {"code": "exporter.config_invalid", "key": "window_ms"}],
                            [{"max_audio": 100001}, {"code": "exporter.config_invalid", "key": "max_audio"}], [{"max_visual": 0}, {"code": "exporter.config_invalid", "key": "max_visual"}],
                            [{"files": {"a.ogg": "nothing"}}, {"code": "exporter.config_invalid", "key": "files"}], [{"files": {"": "door"}}, {"code": "exporter.config_invalid", "key": "files"}],
                            [{"files": []}, {"code": "exporter.config_invalid", "key": "files"}], [{"prefixes": {"a": "nothing"}}, {"code": "exporter.config_invalid", "key": "prefixes"}]]:
        capture, problems = audio(folder, **extra)
        eq(problems, [expected], "refused " + str(sorted(extra)))
        eq(names(folder), [], "nothing written")
    capture, problems = audio(folder, cues=[{"id": "x" * 41, "role": "gameplay", "alternatives": []}])
    eq(problems[0]["code"], "exporter.model_invalid", "an id is refused, never rewritten")
    capture, problems = audio(folder, cues=[{"id": "x", "role": "loud", "alternatives": []}])
    eq(problems[0]["code"], "exporter.model_invalid", "a role the format does not have")
    capture, problems = audio(folder + "/gone")
    eq(problems[0]["code"], "exporter.destination_missing", "no folder")
    eq(names(folder), [], "still nothing written")
    capture, problems = audio(folder)
    eq(problems, [], "a good one starts")
    capture.stop()


def check_an_audio_capture_ends_a_file_at_a_quiet_moment_and_only_forces_it_at_the_cap():
    folder = scratch("audio6")
    capture, problems = audio(folder, max_audio=10, max_visual=10, window_ms=100)
    eq(problems, [], "starts")
    t = 0
    for i in range(9):  # 9 of 10 audio rows: at 90% the file looks for a quiet moment
        ok(capture.cue(t, "door"), "row %d" % i)
        t += 50000  # 50 ms: never quiet (the gap is 300 ms: the largest window of the catalogue)
    ok(capture.cue(t, "door"), "no quiet moment yet, so it goes on into the same file")
    eq(capture.session.files, [], "no file ended")
    t += 400000
    ok(capture.cue(t, "door"), "after a quiet moment the file ends and the row opens the next")
    eq(len(capture.session.files), 1, "one file written")
    eq(capture.session.notes(), [], "a chosen cut says nothing")
    ok(capture.visual(t, "door_open"), "the visual of the same moment")
    for i in range(10):
        t += 10000
        capture.cue(t, "door")
    summary = capture.stop()
    ok("exporter.rollover_forced" in codes(summary), "a cut at the cap with no quiet moment is said")
    forced = [note for note in summary["notes"] if note["code"] == "exporter.rollover_forced"]
    eq(forced[0]["reason"], "audio_events", "with its reason")
    for path in summary["files"]:
        canonical(path, "audio_cues")
    first = canonical(summary["files"][0], "audio_cues")
    eq(len(first["audioEvents"]), 10, "the first file holds ten rows")
    eq(first["audioEvents"][-1][0], 9 * 50000, "the quiet cut came after the tenth")
    second = canonical(summary["files"][1], "audio_cues")
    eq(second["audioEvents"][0][0], 9 * 50000 + 400000, "the next starts at the row after the quiet moment")
    eq(second["visualEvents"], [[9 * 50000 + 400000, 0, 0]], "the visual of that moment is with its sound")


def check_an_audio_capture_stops_at_its_file_cap_and_reads_what_it_wrote():
    folder = scratch("audio7")
    capture, problems = audio(folder, max_audio=1, max_segments=2, window_ms=1)
    eq(problems, [], "starts")
    for i in range(5):
        capture.cue(i * 10000000, "door")
    summary = capture.stop()
    eq(summary["state"], "exhausted", "exhausted")
    eq(len(summary["files"]), 2, "two files")
    ok("exporter.segments_exhausted" in codes(summary), "said once")
    eq(summary["ignored"], 3, "three ignored")


def check_an_audio_capture_that_loses_its_spool_fails_cleanly():
    folder = scratch("audio8")
    capture, problems = audio(folder)
    capture.cue(10, "door")
    capture._audio._file.close()
    ok(not capture.stop()["files"], "a spool that cannot be read writes no file")
    eq(capture.session.state, session_module.FAILED, "failed")
    ok("exporter.spool_failed" in codes(capture.session.summary()), "with the code")
    capture, problems = audio(folder, max_audio=1, window_ms=1)
    capture.cue(10, "door")
    capture.session.spool_path = lambda kind: folder + "/missing/x"
    ok(not capture.cue(20000000, "door"), "a roll whose new spool cannot be opened")
    eq(capture.session.state, session_module.FAILED, "fails")
    ok("exporter.spool_failed" in codes(capture.session.summary()), "and says so")


# ---------------------------------------------------------------- the failure paths of the two file captures (class rule)

class Patched:
    """Replaces attributes of modules or classes for the length of a `with` block and puts them back, whatever happens."""

    def __init__(self, *changes):
        self.changes = changes
        self.saved = []

    def __enter__(self):
        for owner, name, value in self.changes:
            self.saved.append((owner, name, getattr(owner, name)))
            setattr(owner, name, value)
        return self

    def __exit__(self, *failure):
        for owner, name, value in reversed(self.saved):
            setattr(owner, name, value)
        return False


def _lost_folder(self, kind):
    return "/nowhere-at-all/x"


def check_a_session_that_cannot_remove_a_stale_spool_does_not_say_it_discarded_it():
    folder = scratch("stale2")
    put(folder, "old.audio_ev.shipcheck-spool", b"1234")

    def refusing(path):
        raise OSError(13, "Permission denied")

    with Patched((os, "remove", refusing)):
        session, problems = begin(folder)
    eq(problems, [], "starts anyway")
    eq(session.notes(), [], "the file that stayed is not reported as deleted")
    ok("old.audio_ev.shipcheck-spool" in names(folder), "and it is still there")


def check_a_spool_whose_file_goes_away_after_the_rows_are_written_cannot_be_rewound():
    folder = scratch("spool4")
    row = spool.Spool()
    ok(row.open(folder + "/a.shipcheck-spool", 2, 4), "opens")
    ok(row.put(1, 1), "a row")
    ok(row.rewind(), "rewinds once, the buffer is written")
    row._file.close()
    ok(not row.rewind(), "a closed file cannot be rewound")
    ok(row.failed and row.error != 0, "and the error is kept")


def check_the_file_captures_say_a_first_spool_that_cannot_open_and_start_nothing():
    folder = scratch("lost1")
    with Patched((session_module.Session, "spool_path", _lost_folder)):
        capture, problems = audio(folder)
        eq([problem["code"] + ":" + problem["step"] for problem in problems], ["exporter.spool_failed:open"], "audio says the open failed")
        eq(capture.session.state, session_module.IDLE, "and is idle")
        capture, problems = stability(folder)
        eq([problem["code"] + ":" + problem["step"] for problem in problems], ["exporter.spool_failed:open"], "stability says the open failed")
        ok(problems[0]["error"] != 0, "with the error of the spool that failed")


def check_a_spool_that_refuses_a_row_fails_the_capture_and_leaves_no_file():
    folder = scratch("lost2")
    capture, problems = audio(folder)
    eq(problems, [], "audio starts")
    capture._audio.put = lambda t, k, direction: False
    capture._audio.error = 28
    ok(not capture.cue(10, "door"), "the row is not taken")
    eq(capture.session.state, session_module.FAILED, "failed")
    ok({"code": "exporter.spool_failed", "step": "write", "error": 28} in capture.session.summary()["notes"] or "exporter.spool_failed" in codes(capture.session.summary()), "with the code")
    capture, problems = stability(folder)
    eq(problems, [], "stability starts")
    capture._spools[0].put = lambda t, v: False
    capture._spools[0].error = 28
    ok(not capture.sample(0, 10, 1), "the sample is not taken")
    eq(capture.session.state, session_module.FAILED, "failed")
    ok("exporter.spool_failed" in codes(capture.session.summary()), "with the code")
    eq([name for name in names(folder) if name.endswith(".json")], [], "no file")


def check_a_file_that_cannot_be_written_ends_the_session_and_stops_the_roll():
    folder = scratch("lost3")

    def refusing(folder, stem, suffix, data):
        return {"ok": False, "path": "", "problems": [{"code": "exporter.write_failed", "name": "x", "step": "write", "error": 28}]}

    with Patched((sink, "write_series", refusing)):
        capture, problems = audio(folder, max_audio=1, window_ms=1)
        eq(problems, [], "audio starts")
        ok(capture.cue(10, "door"), "the first cue")
        ok(not capture.cue(20000000, "door"), "the roll fails: the file cannot be written")
        eq(capture.session.state, session_module.FAILED, "audio failed")
        ok("exporter.write_failed" in codes(capture.session.summary()), "with the sink's problem")
        capture, problems = stability(folder, max_samples=1)
        eq(problems, [], "stability starts")
        ok(capture.sample(0, 1, 1), "the first sample")
        ok(not capture.sample(0, 2, 2), "the roll fails: the file cannot be written")
        eq(capture.session.state, session_module.FAILED, "stability failed")
        ok("exporter.write_failed" in codes(capture.session.summary()), "with the sink's problem")


def check_a_header_that_cannot_be_written_or_has_no_place_for_the_rows_fails_the_capture():
    folder = scratch("lost4")
    refused = {"ok": False, "bytes": b"", "problems": [{"code": "exporter.model_invalid", "problem": "wrong_type", "pointer": ""}]}
    no_place = {"ok": True, "bytes": b"{}", "problems": []}
    for label, answer in [("a refused header", refused), ("a header without the place of the rows", no_place)]:
        capture, problems = audio(folder)
        capture.cue(10, "door")
        with Patched((exporter, "encode", lambda format_id, model, answer=answer: answer)):
            capture.stop()
        eq(capture.session.state, session_module.FAILED, "audio: " + label)
        capture, problems = stability(folder)
        capture.sample(0, 10, 1)
        with Patched((exporter, "encode", lambda format_id, model, answer=answer: answer)):
            capture.stop()
        eq(capture.session.state, session_module.FAILED, "stability: " + label)
        eq([name for name in names(folder) if name.endswith(".json") or name.endswith(".shipcheck-spool")], [], "nothing is left after " + label)


def check_a_spool_that_gives_no_row_back_fails_the_capture_instead_of_looping():
    folder = scratch("lost5")
    capture, problems = audio(folder)
    capture.cue(10, "door")
    capture._audio.chunk = lambda count: []
    capture.stop()
    eq(capture.session.state, session_module.FAILED, "audio failed")
    capture, problems = stability(folder)
    capture.sample(0, 10, 1)
    capture._spools[0].chunk = lambda count: []
    capture.stop()
    eq(capture.session.state, session_module.FAILED, "stability failed")
    eq([name for name in names(folder) if name.endswith(".json")], [], "no file")


# ---------------------------------------------------------------- the runtime

def runtime_for(host, **settings):
    chosen = Settings()
    for key in settings:
        setattr(chosen, key, settings[key])
    return runtime_module.Runtime(host, chosen)


def check_a_release_build_records_nothing_unless_release_capture_is_set():
    out = scratch("rt1")
    host = Host(developer=False)
    runtime = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS)
    problems = runtime.start()
    eq(problems, [{"code": "exporter.release_blocked"}], "refused")
    ok(not runtime.running(), "not running")
    eq(names(out), [], "nothing written, no spool")
    ok("exporter.release_blocked" in host.lines[0], "said in the log: " + host.lines[0])
    runtime.audio_file("a.ogg")
    runtime.periodic()
    eq(runtime.stop(), runtime.last, "a stop with nothing running is the last summary")
    eq(names(out), [], "still nothing")
    allowed = runtime_for(Host(developer=False), out_dir=out, release_capture=True, cues=CUES, visuals=VISUALS, files={"a.ogg": "door"})
    eq(allowed.start(), [], "release_capture opens it")
    allowed.audio_file("a.ogg")
    summary = allowed.stop()
    eq(len(summary["files"]), 1, "and it records")
    eq(canonical(summary["files"][0], "audio_cues")["audioEvents"], [[0, 0, 0]], "the row")


def check_the_output_folder_is_chosen_by_the_rules_and_never_under_game():
    base = scratch("rt2")
    os.makedirs(base + "/game/sub")
    host = Host(basedir=base, gamedir=base + "/game")
    runtime = runtime_for(host)
    eq(runtime.start(), [], "the developer default needs no setting")
    ok(os.path.isdir(base + "/shipcheck-out"), "and is created")
    runtime.stop()
    eq(names(base + "/shipcheck-out"), [], "an empty capture leaves no file")
    for explicit in [base + "/game", base + "/game/sub"]:
        refused = runtime_for(Host(basedir=base, gamedir=base + "/game"), out_dir=explicit)
        eq(refused.start(), [{"code": "exporter.destination_in_game", "destination": explicit}], "never inside game/: " + explicit)
        ok(not refused.running(), "not running")
    eq(names(base + "/game/sub"), [], "nothing written below game/")
    release = runtime_for(Host(developer=False, basedir=base, gamedir=base + "/game"), release_capture=True)
    eq(release.start(), [{"code": "exporter.out_missing"}], "a build with no explicit folder writes nothing")
    eq(runtime_for(host).start(out=base + "/nope")[0]["code"], "exporter.destination_missing", "a folder that does not exist")
    put(base, "afile")
    bad_default = runtime_for(Host(basedir=base + "/afile", gamedir=base + "/game"))
    eq(bad_default.start()[0]["code"], "exporter.destination_missing", "a default folder that cannot be created is said, not raised")


def check_a_runtime_starts_once_and_a_second_start_changes_nothing():
    out = scratch("rt3")
    host = Host()
    runtime = runtime_for(host, out_dir=out)
    eq(runtime.start(), [], "starts")
    eq(runtime.start(), [{"code": "exporter.capture_already_running"}], "a second start (a reload runs the init again)")
    eq(sorted(names(out)), ["shipcheck.stab_memory.shipcheck-spool", "shipcheck.stab_objects.shipcheck-spool"], "one session's spools")
    ok(not runtime.auto_start(), "auto_start does not start a second one either")
    runtime.stop()
    eq(runtime.stop(), runtime.last, "stop twice")
    auto = runtime_for(Host(), out_dir=out, auto_start=True)
    ok(auto.auto_start(), "auto_start in developer mode")
    ok(auto.running(), "running")
    auto.stop()
    ok(not runtime_for(Host(), out_dir=out).auto_start(), "auto_start is off by default")
    ok(not runtime_for(Host(developer=False), out_dir=out, auto_start=True, release_capture=True).auto_start(), "auto_start never runs in a release build")


def check_the_command_starts_nothing_on_a_wrong_argument():
    out = scratch("rt4")
    host = Host()
    runtime = runtime_for(host, cues=CUES, visuals=VISUALS)
    ok(not runtime.command({"--out": out, "--kinds": "performance"}), "a kind that is not offered")
    ok(not runtime.running(), "not running")
    eq(names(out), [], "nothing written")
    ok("exporter.switch_invalid" in host.lines[0], "said: " + host.lines[0])
    ok(not runtime.command({"--out": "relative"}), "a relative folder")
    ok(runtime.command({"--out": out, "--kinds": "audio", "--session": "ci_1", "--max-segments": "2"}), "a good command lets the game start")
    ok(runtime.running(), "with the capture running")
    eq(names(out), ["ci_1.audio_ev.shipcheck-spool", "ci_1.audio_vi.shipcheck-spool"], "only the audio capture, with the session stem")
    runtime.stop()
    refused = runtime_for(Host(developer=False))
    ok(not refused.command({"--out": out}), "a release build: nothing starts")
    ok(not runtime_for(Host(), cues=[]).command({"--out": out, "--kinds": "audio"}), "no cues declared")
    eq(names(out), [], "and nothing is left behind")


def check_the_audio_thread_leaves_records_that_the_main_thread_places_by_time():
    out = scratch("rt5")
    host = Host()
    runtime = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS, files={"door.ogg": "door", "step.ogg": "step"})
    eq(runtime.start(kinds=["audio"]), [], "starts audio only")
    eq(runtime.audio_file("door.ogg"), "door.ogg", "the name is returned unchanged")
    host.now += 5 * MS
    runtime.audio_file("unknown.ogg")
    host.now += 5 * MS
    ok(runtime.visual("door_open"), "a visual call drains the queue first and records its own event")
    host.now += 5 * MS
    runtime.audio_file("step.ogg")
    host.now += 5 * MS
    runtime.periodic()
    host.now += 5 * MS
    ok(runtime.cue("alarm", 3), "a cue call with a direction")
    summary = runtime.stop()
    model = canonical(summary["files"][0], "audio_cues")
    eq(model["audioEvents"], [[0, 0, 0], [15000, 1, 0], [25000, 2, 3]], "the sound before the visual, in time order")
    eq(model["visualEvents"], [[10000, 0, 0]], "the visual between them")
    ok("exporter.cue_file_unmapped" in codes(summary), "the unknown file is counted")
    ok(any("exporter.cue_file_unmapped" in line for line in host.lines), "and said at the stop")
    ok(not runtime.cue("door"), "a call after the stop records nothing")


def check_a_record_appended_while_the_main_thread_records_is_placed_by_its_time():
    out = scratch("rt6")
    host = Host()
    runtime = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS, files={"door.ogg": "door"})
    runtime.start(kinds=["audio"])
    host.now += 10 * MS
    runtime.visual("door_open")  # t = 10 ms, the call's own event, taken first
    original = runtime._drain

    def late():
        batch = original()
        host.now += MS
        runtime.audio_file("door.ogg")  # the audio thread appends while the main thread is recording: t = 11 ms
        return batch

    runtime._drain = late
    runtime.visual("alarm_light")  # t = 10 ms again; the record of 11 ms stays in the queue
    runtime._drain = original
    runtime.periodic()  # the next drain takes it
    model = canonical(runtime.stop()["files"][0], "audio_cues")
    eq(model["audioEvents"], [[11000, 0, 0]], "the late record is in the open file with its own time")
    eq(model["visualEvents"], [[10000, 0, 0], [10000, 1, 0]], "the visuals")


def check_the_closed_flag_makes_a_callback_after_the_stop_record_nothing():
    out = scratch("rt7")
    host = Host()
    runtime = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS, files={"door.ogg": "door"})
    runtime.start(kinds=["audio"])
    runtime.audio_file("door.ogg")
    original = runtime._audio.stop

    def stop_then_call():
        runtime.audio_file("door.ogg")  # a late callback while the files are finalised
        return original()

    runtime._audio.stop = stop_then_call
    summary = runtime.stop()
    eq(runtime._queue, [], "the late callback left nothing")
    eq(canonical(summary["files"][0], "audio_cues")["audioEvents"], [[0, 0, 0]], "only the record that came before the stop")
    runtime.audio_file("door.ogg")
    eq(runtime._queue, [], "and none after")


def check_a_full_queue_drops_the_new_record_and_counts_it():
    out = scratch("rt8")
    host = Host()
    runtime = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS, files={"door.ogg": "door"}, queue_max=3)
    runtime.start(kinds=["audio"])
    for i in range(7):
        host.now += MS
        runtime.audio_file("door.ogg")
    runtime.periodic()
    summary = runtime.stop()
    dropped = [note for note in summary["notes"] if note["code"] == "exporter.event_dropped"]
    eq(dropped, [{"code": "exporter.event_dropped", "count": 4, "reason": "queue_full"}], "four dropped, the reason named")
    eq(canonical(summary["files"][0], "audio_cues")["audioEvents"], [[1000, 0, 0], [2000, 0, 0], [3000, 0, 0]], "the first three kept")


def check_the_audio_callback_never_raises_into_the_engine():
    host = Host()
    runtime = runtime_for(host, out_dir=scratch("rt9"), cues=CUES, visuals=VISUALS, files={"door.ogg": "door"})
    runtime.start(kinds=["audio"])

    def broken():
        raise RuntimeError("clock")

    runtime._clock._source = broken
    eq(runtime.audio_file("door.ogg"), "door.ogg", "the name comes back")
    eq(runtime.audio_file(5), 5, "even an odd argument")
    runtime._clock._source = host.monotonic_ns
    runtime.stop()


def check_the_sampler_reads_the_counters_once_per_interval_on_the_injected_clock():
    out = scratch("rt10")
    host = Host(statm="1 100 0\n", page=4096)
    declared = [{"id": "memory", "source": "memory_resident"}, {"id": "objects", "source": "object_count"},
                {"id": "rollback", "kind": "other", "unit": "count"}, {"id": "cache", "kind": "other", "unit": "count", "callable": lambda: host.objects * 2},
                {"id": "broken", "kind": "other", "unit": "count", "callable": lambda: 1 // 0}]
    runtime = runtime_for(host, out_dir=out, counters=declared, interval_ms=100, warmup_ms=0)
    eq(runtime.start(kinds=["stability"]), [], "starts")
    for step in range(4):
        runtime.counter("rollback", step * 10)
        runtime.counter("not_declared", 1)
        host.objects = 1000 + step
        host.statm = "1 %d 0\n" % (100 + step)
        runtime.periodic()  # 0 ms: due
        runtime.periodic()  # same time: not due again
        host.now += 100 * MS
    summary = runtime.stop()
    model = canonical(summary["files"][0], "session_stability")
    got = {resource["id"]: resource["samples"] for resource in model["resources"]}
    eq(got["memory"], [[0, 409600], [100, 413696], [200, 417792], [300, 421888]], "live resident bytes: pages times the page size")
    eq(got["objects"], [[0, 1000], [100, 1001], [200, 1002], [300, 1003]], "the object count")
    eq(got["rollback"], [[0, 0], [100, 10], [200, 20], [300, 30]], "a counter the game feeds")
    eq(got["cache"], [[0, 2000], [100, 2002], [200, 2004], [300, 2006]], "a counter with a callable")
    eq(got["broken"], [], "a callable that fails gives no sample and no crash")
    eq(model["session"], {"engine": "Ren'Py 8.6.2", "warmupMs": 0}, "the engine label")
    ok("not_declared" not in runtime._fed, "a counter nobody declared is not kept")


def check_the_default_counters_are_memory_and_objects_and_memory_is_left_out_off_linux():
    out = scratch("rt11")
    host = Host()
    runtime = runtime_for(host, out_dir=out)
    eq(runtime.start(kinds=["stability"]), [], "starts with no declaration")
    runtime.periodic()
    model = canonical(runtime.stop()["files"][0], "session_stability")
    eq([resource["id"] for resource in model["resources"]], ["memory", "objects"], "the two built-in counters")
    eq(model["resources"][0]["samples"], [[0, 2500 * 4096]], "memory")
    elsewhere = Host(statm="")
    other = runtime_for(elsewhere, out_dir=out)
    eq(other.start(kinds=["stability"]), [], "starts without memory")
    other.periodic()
    model = canonical(other.stop()["files"][0], "session_stability")
    eq([resource["id"] for resource in model["resources"]], ["objects"], "the objects counter alone, never a made-up memory value")
    explicit = runtime_for(elsewhere, out_dir=out, counters=[{"id": "mem", "source": "memory_resident"}])
    eq(explicit.start(kinds=["stability"]), [{"code": "exporter.source_unavailable", "id": "mem", "source": "memory_resident"}], "a declared one that cannot be read is refused")
    eq([name for name in names(out) if name.endswith(".shipcheck-spool")], [], "nothing started")
    eq(runtime_for(Host(), out_dir=out, counters=[{"id": "x"}]).start(kinds=["stability"])[0]["code"], "exporter.counter_invalid", "a bad declaration")
    eq(runtime_for(Host(), out_dir=out, interval_ms=5).start(kinds=["stability"]), [{"code": "exporter.config_invalid", "key": "interval_ms"}], "a bad interval")


def check_a_start_with_both_captures_stops_the_first_when_the_second_is_refused():
    out = scratch("rt12")
    runtime = runtime_for(Host(), out_dir=out, cues=CUES, visuals=VISUALS, counters=[{"id": "x"}])
    eq(runtime.start()[0]["code"], "exporter.counter_invalid", "refused")
    ok(not runtime.running(), "not running")
    eq(names(out), [], "the audio spools are gone")
    eq(runtime_for(Host(), out_dir=out, cues=[]).start(kinds=["audio"])[0]["code"], "exporter.config_invalid", "audio without cues")
    both = runtime_for(Host(), out_dir=out, cues=CUES, visuals=VISUALS)
    eq(both.start(), [], "both together")
    eq(len(names(out)), 4, "four spools, none discarded by the second capture")
    both.stop()
    ok(len(both.last["files"]) == 0, "no row, no file")


def check_settings_written_as_ren_py_lists_and_dictionaries_are_read_as_plain_data():
    """Regression: Ren'Py turns the lists and dictionaries of a game's `init python` block into subclasses (RevertableList and
    RevertableDict), and the core's exact type checks refused the catalogue with `exporter.config_invalid cues` in the engine."""
    class RevertableList(list):
        pass

    class RevertableDict(dict):
        pass

    out = scratch("rt14")
    cues = RevertableList([RevertableDict({"id": "door", "role": "gameplay", "alternatives": RevertableList()})])
    runtime = runtime_for(Host(), out_dir=out, cues=cues, visuals=RevertableList(["door_open"]), files=RevertableDict({"a.ogg": "door"}),
                          counters=RevertableList([RevertableDict({"id": "mem", "source": "memory_resident"})]))
    eq(runtime.start(), [], "starts")
    runtime.audio_file("a.ogg")
    runtime.periodic()
    summary = runtime.stop()
    eq(len(summary["files"]), 2, "an audio file and a stability file")
    eq(runtime_module.plain((1, RevertableList([RevertableDict({"k": (2,)})]), len)), [1, [{"k": [2]}], len], "nested, functions kept")
    ok(type(runtime_module.plain(cues)) is list and type(runtime_module.plain(cues)[0]) is dict, "exact types")


def check_the_module_functions_work_without_a_seam_and_with_one():
    saved = runtime_module.instance
    runtime_module.instance = None
    try:
        eq(runtime_module.start(), [{"code": "exporter.config_invalid", "key": "host"}], "no seam: said, not raised")
        eq(runtime_module.stop()["state"], "idle", "stop")
        ok(not runtime_module.cue("x") and not runtime_module.visual("x"), "no events")
        runtime_module.counter("x", 1)
        ok(not runtime_module.running(), "not running")
        out = scratch("rt13")
        installed = runtime_module.install(Host(), Settings())
        ok(runtime_module.install(Host(developer=False), Settings()) is installed, "a second install (a reload) returns the same runtime")
        installed.settings.out_dir = out
        eq(runtime_module.start(), [], "starts through the module function")
        ok(runtime_module.running(), "running")
        runtime_module.counter("x", 1)
        ok(not runtime_module.cue("door"), "no audio capture: no event")
        eq(runtime_module.stop()["state"], "stopped", "stopped")
    finally:
        runtime_module.instance = saved


def check_the_engine_host_reads_the_engine_and_the_machine():
    from shipcheck import host as host_module

    class Config:
        developer = True
        basedir = "/p"
        gamedir = "/p/game"

    lines = []
    engine = host_module.EngineHost(Config, "8.6.2", lines.append)
    ok(engine.developer(), "developer")
    eq((engine.basedir(), engine.gamedir(), engine.engine()), ("/p", "/p/game", "Ren'Py 8.6.2"), "folders and label")
    ok(engine.monotonic_ns() > 0, "a clock")
    ok(engine.object_count() > 100, "objects")
    ok(engine.page_size() >= 0, "a page size")
    engine.log("hello")
    eq(lines, ["hello"], "log")
    Config.developer = "auto"
    ok(not engine.developer(), "an unresolved value is not a developer build")
    bare = host_module.EngineHost(object(), "")
    eq((bare.basedir(), bare.gamedir(), bare.engine()), ("", "", ""), "missing attributes")
    if sys.platform.startswith("linux"):
        ok(memory.resident_bytes(engine.read_statm(), engine.page_size()) > 0, "this process has resident memory")


def check_the_engine_only_messages_have_texts():
    for code in ["exporter.release_blocked", "exporter.out_missing", "exporter.cue_file_unmapped", "exporter.source_unavailable", "exporter.internal_error", "exporter.destination_in_game", "exporter.manifest_written", "exporter.id_collision", "exporter.screen_timeout", "exporter.screen_stuck", "exporter.screen_left", "exporter.screen_failed"]:
        ok(code in messages.codes() and code in messages.ENGINE_TEXTS and code not in messages.TEXTS, code + " is the Ren'Py exporter's own")
        ok(not messages.text({"code": code, "count": 2, "file": "x.ogg", "id": "m", "source": "s"}).endswith("Unknown problem."), code + " has a text")
    ok(not messages.text({"code": "exporter.cleanup_failed", "name": "a.partial", "error": 13}).endswith("Unknown problem.") and "exporter.cleanup_failed" in messages.TEXTS, "exporter.cleanup_failed is shared by every tree (E31)")
    ok("x.ogg" in messages.text({"code": "exporter.cue_file_unmapped", "count": 2, "file": "x.ogg"}), "parameters fill")


def check_e55_a_destination_with_a_null_character_is_refused_not_thrown():
    """E55: `start(out=...)` from a game with a null character in the folder let a ValueError of `realpath` fly into the game."""
    base = scratch("rt-nul")
    os.makedirs(base + "/game")
    out = base + "/out\0x"
    host = Host(basedir=base, gamedir=base + "/game")
    runtime = runtime_for(host)
    eq(runtime.start(out=out), [{"code": "exporter.destination_refused", "destination": out}], "refused with its code")
    ok(not runtime.running(), "not running")
    ok(not os.path.exists(base + "/out"), "no folder of the part before the null character")
    for root, relative in [(base, "a\0b"), (base + "\0", "a")]:
        found = sink.inside(root, relative)
        eq(found["ok"], False, "the sink refuses it too")
        eq(found["problems"], [{"code": "exporter.destination_refused", "destination": relative}], "with the same code")


def check_a_folder_in_the_game_folder_is_not_said_to_be_outside_the_chosen_folder():
    """E32 (R4): a folder under `game/` was refused with the shared text "The destination ... is outside the chosen folder.", which reads
    wrong for it. The shared code keeps its text (the five trees agree on it); the Ren'Py refusal of the game folder has its own."""
    said = messages.text({"code": "exporter.destination_in_game", "destination": "C:/p/game/out"})
    ok("game folder" in said and "C:/p/game/out" in said, said)
    ok("outside the chosen folder" not in said, "not the sentence of the sink")
    ok("outside the chosen folder" in messages.text({"code": "exporter.destination_refused", "destination": "x"}), "the shared text is unchanged")


# ---------------------------------------------------------------- memory (docs/exporters.md 14.11 item 7, EX-14, E12)

ROWS = 40000


def drive_stability(folder, fault=None, rows=ROWS):
    """A long synthetic session through the real capture, measured with tracemalloc: the live bytes after the first half and at
    the end (a collection first, so only what is kept counts) and the peak. `fault(row)` is called once per row to inject a
    defect: the test then shows that the measurement sees it."""
    capture, problems = stability(folder, max_samples=rows // 4, max_file_samples=rows // 2, max_segments=3, interval_ms=100)
    eq(problems, [], "starts")
    import gc
    tracemalloc.start()
    try:
        gc.collect()
        half = 0
        for row in range(rows):
            capture.sample(row % 2, row // 2 + 1, row)
            if fault is not None:
                fault(row)
            if row == rows // 2:
                gc.collect()
                half = tracemalloc.get_traced_memory()[0]
        gc.collect()
        end, peak = tracemalloc.get_traced_memory()
    finally:
        tracemalloc.stop()
    summary = capture.stop()
    return {"half": half, "end": end, "peak": peak, "files": len(summary["files"]), "written": capture.samples_written}


def bounded(measure, growth=64 * 1024, peak=4 * 1024 * 1024):
    """The live heap grew by less than `growth` bytes between the middle and the end, and the peak stayed under `peak`."""
    return measure["end"] - measure["half"] < growth and measure["peak"] < peak


def check_a_long_stability_session_holds_a_bounded_live_heap_while_it_rolls_over():
    clean = drive_stability(scratch("mem1"))
    ok(clean["files"] >= 2, "the session rolled over (%d files)" % clean["files"])
    ok(clean["written"] > ROWS // 2, "most rows were taken (%d)" % clean["written"])
    ok(bounded(clean), "bounded: grew %d bytes, peak %d" % (clean["end"] - clean["half"], clean["peak"]))


def check_the_memory_measurement_sees_kept_rows_and_a_per_row_leak():
    kept = []
    rows_kept = drive_stability(scratch("mem2"), fault=lambda row: kept.append([row, row, row]))
    ok(not bounded(rows_kept), "fault injection 1, every row kept: seen (grew %d bytes)" % (rows_kept["end"] - rows_kept["half"]))
    leak = []
    leaked = drive_stability(scratch("mem3"), fault=lambda row: leak.append(bytes(16)) if row % 2 == 0 else None)
    ok(not bounded(leaked), "fault injection 2, one 16-byte `bytes` object (%d bytes with its header) kept every second row: seen (grew %d bytes)" % (sys.getsizeof(bytes(16)), leaked["end"] - leaked["half"]))


def drive_audio(folder, fault=None, rows=ROWS):
    """A long synthetic audio session through the real capture, sized to roll over a few times but never to reach the cap of
    files, measured as `drive_stability` does. Also says whether rows were still taken in the second half and whether the
    session was still running at the end, so that a session that exhausted early cannot pass as bounded."""
    import gc
    capture, problems = audio(folder, max_audio=rows // 4, max_visual=rows // 4, max_segments=6, window_ms=1)
    eq(problems, [], "starts")
    tracemalloc.start()
    try:
        gc.collect()
        half = 0
        taken_at_half = 0
        for row in range(rows):
            capture.feed([(row * 5000000 // 1000, "cue" if row % 3 else "visual", "door" if row % 3 else "door_open", 0)])
            if fault is not None:
                fault(row)
            if row == rows // 2:
                gc.collect()
                half = tracemalloc.get_traced_memory()[0]
                taken_at_half = capture.audio_written + capture.visual_written
        gc.collect()
        end, peak = tracemalloc.get_traced_memory()
    finally:
        tracemalloc.stop()
    state = capture.session.state
    taken = capture.audio_written + capture.visual_written
    summary = capture.stop()
    return {"half": half, "end": end, "peak": peak, "files": len(summary["files"]), "state": state, "second_half": taken - taken_at_half}


def check_a_long_audio_session_holds_a_bounded_live_heap_while_it_rolls_over():
    clean = drive_audio(scratch("mem4"))
    ok(clean["files"] >= 2, "rolled over: %d files" % clean["files"])
    eq(clean["state"], session_module.RUNNING, "still running at the end: the file cap was not reached")
    ok(clean["second_half"] > ROWS // 4, "rows kept flowing in the second half (%d)" % clean["second_half"])
    ok(bounded(clean), "bounded: grew %d, peak %d" % (clean["end"] - clean["half"], clean["peak"]))


def check_the_audio_memory_measurement_sees_kept_rows_and_a_per_row_leak():
    kept = []
    rows_kept = drive_audio(scratch("mem5"), fault=lambda row: kept.append([row, row, row]))
    ok(not bounded(rows_kept), "fault injection 1, every row kept: seen (grew %d bytes)" % (rows_kept["end"] - rows_kept["half"]))
    leak = []
    leaked = drive_audio(scratch("mem6"), fault=lambda row: leak.append(bytes(16)))
    ok(not bounded(leaked), "fault injection 2, one 16-byte `bytes` object (%d bytes with its header) kept per row: seen (grew %d bytes)" % (sys.getsizeof(bytes(16)), leaked["end"] - leaked["half"]))


def check_one_file_at_the_real_caps_is_assembled_within_the_documented_peak():
    """The largest file the defaults produce: 16-digit times, sounds and visuals in the proportion of their caps (100000 and
    150000 rows), until the row caps end the file at about 5.8 MB (the 6 MiB byte rule is the guard behind them). The file is
    assembled in memory once, a `bytearray` written as it is, after the spools are read back, so the peak of that moment is the
    file plus the buffers of the next file; the bound asserted is 9 MiB."""
    import gc
    folder = scratch("mem7")
    capture, problems = audio(folder, window_ms=1)
    eq(problems, [], "starts with the default caps")
    start = 10 ** 15
    tracemalloc.start()
    try:
        gc.collect()
        row = 0
        while not capture.session.files and row < 400000:
            capture.cue(start + row * 4, "door") if row % 5 < 2 else capture.visual(start + row * 4, "door_open")
            row += 1
        gc.collect()
        end, peak = tracemalloc.get_traced_memory()
    finally:
        tracemalloc.stop()
    ok(len(capture.session.files) == 1, "the first file was ended by a cap after %d rows" % row)

    size = os.path.getsize(capture.session.files[0])
    ok(size > 5 * 1024 * 1024 and size <= rollover.BYTES, "a file of the largest size the caps allow: %d bytes" % size)
    ok(peak < 9 * 1024 * 1024, "the peak while it was assembled stayed under 9 MiB: %d (file %d bytes)" % (peak, size))
    capture.stop()


def check_a_full_audio_queue_holds_a_bounded_live_heap_through_the_runtime():
    """The audio thread's list (docs/exporters.md 14.5): 4096 records at most, the rest dropped and counted, so a game that plays
    sounds for hours without a drain keeps the memory of the list and no more."""
    import gc
    host = Host()
    runtime = runtime_for(host, out_dir=scratch("mem8"), cues=CUES, visuals=VISUALS, files={"door.ogg": "door"})
    eq(runtime.start(kinds=["audio"]), [], "starts")

    def measure(callbacks):
        tracemalloc.start()
        try:
            gc.collect()
            half = 0
            for i in range(callbacks):
                host.now += 1000
                runtime.audio_file("door.ogg")
                if i == callbacks // 2:
                    gc.collect()
                    half = tracemalloc.get_traced_memory()[0]
            gc.collect()
            end, peak = tracemalloc.get_traced_memory()
        finally:
            tracemalloc.stop()
        return end - half, peak

    grown, peak = measure(100000)
    ok(grown < 64 * 1024 and peak < 4 * 1024 * 1024, "bounded: grew %d, peak %d" % (grown, peak))
    ok(runtime._dropped > 90000, "and the rest were counted as dropped: %d" % runtime._dropped)
    runtime.stop()
    # fault injection: a queue with no bound is seen by the same measurement
    host = Host()
    runtime = runtime_for(host, out_dir=scratch("mem9"), cues=CUES, visuals=VISUALS, files={"door.ogg": "door"}, queue_max=10 ** 9)
    eq(runtime.start(kinds=["audio"]), [], "starts again")
    grown, peak = measure(100000)
    ok(grown >= 64 * 1024, "fault injection, no bound on the queue: seen (grew %d bytes)" % grown)
    runtime.stop()


# ---------------------------------------------------------------- a capture failure never reaches the game (E28 review)

def _full_device_link(folder, name="zz.shipcheck-spool"):
    """A path in `folder` that is a link to /dev/full: every flush to it fails with ENOSPC, and removing the link does not touch
    the device. None when the system has no /dev/full."""
    if not os.path.exists("/dev/full"):
        return None
    link = folder + "/" + name
    os.symlink("/dev/full", link)
    return link


def check_discarding_a_spool_whose_last_write_failed_never_raises():
    """Regression (E28 review): `Spool.discard` closed the file unguarded; closing a file whose write failed flushes again and
    raises OSError, which escaped through `session.fail` into the game."""
    folder = scratch("full1")
    link = _full_device_link(folder)
    if link is None:
        return
    row = spool.Spool()
    ok(row.open(link, 2, 2), "the link opens")
    ok(row.put(1, 1), "the first row is buffered")
    ok(not row.put(2, 2), "the flush fails on the full device (a small write stays in the file's own buffer)")
    row.discard()  # no manual close, no `_file = None`
    ok(not os.path.exists(link) and not os.path.islink(link), "the link is gone")
    ok(os.path.exists("/dev/full"), "and the device is not")


def check_reading_rows_back_from_a_spool_that_fails_gives_an_empty_answer():
    folder = scratch("full2")
    row = spool.Spool()
    ok(row.open(folder + "/a.shipcheck-spool", 2, 4), "opens")
    ok(row.put(1, 1), "a row")
    ok(row.rewind(), "rewinds")
    row._file.close()
    eq(len(row.chunk(4)), 0, "a closed file gives no rows")
    ok(row.failed and row.error != 0, "and the spool says it failed")


def check_a_folder_that_cannot_be_listed_does_not_stop_a_start():
    folder = scratch("stale3")
    real = os.listdir

    def refusing(path):
        raise OSError(13, "Permission denied")

    os.listdir = refusing
    try:
        session, problems = begin(folder)
    finally:
        os.listdir = real
    eq(problems, [], "starts")
    eq(session.notes(), [], "nothing was deleted, nothing is said")


def check_a_full_device_under_the_runtime_fails_the_capture_and_never_raises():
    """Regression (E28 review): the real failing path, with no manual `close()`: a write to a full device inside `cue` raised
    OSError out of the runtime."""
    out = scratch("full3")
    link = _full_device_link(out)
    if link is None:
        return
    host = Host()
    runtime = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS)
    with Patched((audio_capture, "BUFFER_ROWS", 2), (session_module.Session, "spool_path", lambda self, kind: link if kind == "audio_ev" else out + "/" + kind + ".shipcheck-spool")):
        eq(runtime.start(kinds=["audio"]), [], "starts")
        for i in range(20000):
            host.now += MS
            runtime.cue("door")
            if runtime._audio.session.state != session_module.RUNNING:
                break
    eq(runtime._audio.session.state, session_module.FAILED, "the capture failed on the full device")
    runtime.periodic()
    runtime.stop()
    eq(runtime.last["state"], "failed", "and said failed")
    ok(any("exporter.spool_failed" in line or "exporter.internal_error" in line for line in host.lines), "with a code in the log: " + str(host.lines[:2]))


def _runtime_that_runs(name, **extra):
    out = scratch(name)
    host = Host()
    runtime = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS, **extra)
    eq(runtime.start(), [], "starts both captures")
    return runtime, host


def _boom(*arguments, **keywords):
    raise RuntimeError("a bug in the capture")


def _crashed_cleanly(runtime, host, label):
    ok(not runtime.running(), label + ": the capture stopped")
    eq(runtime.last["state"], "failed", label + ": failed")
    ok(any("exporter.internal_error" in line for line in host.lines), label + ": said in the log with its code: " + str(host.lines[-1:]))
    eq(runtime.stop()["state"], "failed", label + ": a later stop is quiet")


def check_an_exception_in_a_capture_becomes_a_failed_session_at_every_entry_point():
    """Regression (E28 review): only the audio callback caught exceptions; `cue`, `visual`, `periodic`, `stop`, `counter`,
    `start`, `command` and `auto_start` let a capture bug fly into the game, the quit callback or the command."""
    for entry in ["cue", "visual"]:
        runtime, host = _runtime_that_runs("boom-" + entry)
        runtime._audio.feed_each = _boom
        eq(getattr(runtime, entry)("door"), False, entry + " answers false")
        _crashed_cleanly(runtime, host, entry)
    runtime, host = _runtime_that_runs("boom-periodic")
    runtime._stability.tick_due = _boom
    runtime.periodic()
    _crashed_cleanly(runtime, host, "periodic")
    runtime, host = _runtime_that_runs("boom-drain")
    runtime._drain = _boom
    runtime.periodic()
    _crashed_cleanly(runtime, host, "periodic drain")
    runtime, host = _runtime_that_runs("boom-stop")
    runtime._audio.stop = _boom
    runtime.stop()
    _crashed_cleanly(runtime, host, "stop")
    runtime, host = _runtime_that_runs("boom-counter")
    runtime._ids = None
    runtime.counter("mem", 1)
    _crashed_cleanly(runtime, host, "counter")
    out = scratch("boom-start")
    host = Host()
    runtime = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS)
    runtime._begin = _boom
    problems = runtime.start()
    eq(problems, [{"code": "exporter.internal_error", "error": "RuntimeError"}], "start answers with the code")
    ok(not runtime.running(), "and nothing runs")
    ok(any("exporter.internal_error" in line for line in host.lines), "said in the log")
    eq(runtime.command({"--out": out}), False, "a command whose start crashes ends the run")
    runtime = runtime_for(host, out_dir=out, auto_start=True)
    runtime._begin = _boom
    eq(runtime.auto_start(), False, "auto_start does not start and does not raise")


def check_the_command_wins_over_an_auto_started_session():
    """Regression (E28 review): in a developer build with `auto_start` the session was already running, so
    `shipcheck_capture --out X` failed with `capture_already_running` and the game did not run."""
    auto_out = scratch("cmdauto-a")
    command_out = scratch("cmdauto-b")
    host = Host()
    runtime = runtime_for(host, out_dir=auto_out, auto_start=True, cues=CUES, visuals=VISUALS)
    ok(runtime.auto_start(), "the setting started a session")
    host.now += 3000 * MS
    runtime.periodic()
    host.now += 3000 * MS
    runtime.periodic()
    ok(runtime.command({"--out": command_out, "--kinds": "audio", "--session": "ci_run"}), "the command starts and lets the game run")
    ok(runtime.running(), "its session runs")
    eq(runtime.sessions, 2, "a second session began")
    eq([name for name in names(auto_out) if name.endswith(".shipcheck-spool")], [], "the auto session was finalised, no spool is left")
    ok(any(name.endswith(".session-stability.json") for name in names(auto_out)), "with its file")
    runtime.cue("door")
    runtime.stop()
    ok(any(name.startswith("ci_run-001") for name in names(command_out)), "the command's session wrote into its own folder with its own stem")
    ok(not any("capture_already_running" in line for line in host.lines), "and nothing was refused")
    host2 = Host()
    runtime = runtime_for(host2, out_dir=auto_out)
    ok(not runtime.command({"--kinds": "performance"}), "a wrong argument still ends the run")
    ok(not runtime.running(), "and starts nothing")
    runtime = runtime_for(host2, out_dir=auto_out, auto_start=True)
    runtime.auto_start()
    ok(not runtime.command({"--kinds": "performance"}), "a wrong argument ends the run")
    ok(runtime.running(), "and leaves the auto session alone: it was not replaced by a refused command")


def check_a_refused_start_leaves_no_folder_behind():
    """Regression (E28 review): the default folder was created before the captures' settings were validated, so a refused start
    left an empty `shipcheck-out`."""
    base = scratch("lowa")
    for label, settings in [("a bad cue table", {"cues": [{"id": "x"}], "visuals": VISUALS}), ("a bad counter", {"counters": [{"id": "x"}]}),
                            ("a bad session name", {"session": "a b"}), ("a bad interval", {"interval_ms": 5})]:
        host = Host(basedir=base, gamedir=base + "/game")
        runtime = runtime_for(host, **settings)
        ok(runtime.start() != [], label + " is refused")
        ok(not os.path.exists(base + "/shipcheck-out"), label + " leaves no folder")
    host = Host(basedir=base, gamedir=base + "/game")
    os.mkdir(base + "/shipcheck-out")
    runtime = runtime_for(host, session="a b")
    ok(runtime.start() != [] and os.path.isdir(base + "/shipcheck-out"), "a folder that was there before is left alone")


def check_only_the_boolean_true_opens_a_release_build():
    """Regression (E28 review): `bool(release_capture)` took the string "false" and the number 1 for yes."""
    out = scratch("lowb")
    for value in ["false", "no", 1, "True", [1]]:
        host = Host(developer=False)
        problems = runtime_for(host, out_dir=out, release_capture=value, cues=CUES, visuals=VISUALS).start(kinds=["audio"])
        eq(problems, [{"code": "exporter.release_blocked"}], "release_capture=%r does not open a release build" % (value,))
    host = Host(developer=False)
    runtime = runtime_for(host, out_dir=out, release_capture=True, cues=CUES, visuals=VISUALS)
    eq(runtime.start(kinds=["audio"]), [], "True does")
    runtime.stop()


def check_a_host_that_does_not_know_the_game_folder_refuses_the_start():
    """Regression (E28 review): an empty game folder made `inside` answer False, so any folder was accepted."""
    out = scratch("lowc")
    host = Host(gamedir="")
    problems = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS).start(kinds=["audio"])
    eq(problems, [{"code": "exporter.destination_in_game", "destination": out}], "refused")


def check_the_kinds_a_game_asks_for_are_checked_like_the_command_checks_them():
    """Regression (E28 review): `shipcheck.start(kinds="audio")` was read as the letters a, u, d, i, o."""
    out = scratch("lowd")
    for kinds in ["audio", ["audio", "audio"], ["video"], ("audio", "nothing"), [1], {"audio": 1}, 5]:
        host = Host()
        problems = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS).start(kinds=kinds)
        eq([problem["code"] for problem in problems], ["exporter.switch_invalid"], "kinds=%r is refused" % (kinds,))
    for kinds in [["audio"], ("audio",), ["audio", "stability"], ["stability", "audio"]]:
        runtime = runtime_for(Host(), out_dir=out, cues=CUES, visuals=VISUALS)
        eq(runtime.start(kinds=kinds), [], "kinds=%r is fine" % (kinds,))
        runtime.stop()


def check_the_shared_release_message_that_names_a_godot_setting_is_never_emitted_here():
    """E28 review: `exporter.capture_release_blocked` is in the shared table (parity with the other cores) but its text names a
    Godot setting; the Ren'Py seam must say `exporter.release_blocked` and nowhere name the shared code."""
    root = os.path.dirname(os.path.dirname(runtime_module.__file__))
    package = os.path.dirname(runtime_module.__file__)
    found = []
    for folder, _, files in os.walk(package):
        for name in files:
            path = os.path.join(folder, name)
            if (name.endswith(".py") or name.endswith(".rpy")) and not path.endswith(os.path.join("core", "messages.py")):
                with open(path, "r", encoding="utf-8") as stream:
                    if "capture_release_blocked" in stream.read():
                        found.append(path)
    eq(found, [], "no file of the shipped package uses it")
    eq(guard.decide(True, False, False), [{"code": "exporter.release_blocked"}], "the guard says the Ren'Py code")


def check_the_problem_of_a_wrong_kinds_value_names_it_and_never_raises():
    eq(guard.kinds_problem(["audio", "nothing"]), {"code": "exporter.switch_invalid", "argument": "kinds=audio,nothing"}, "a list is joined")
    eq(guard.kinds_problem("audio")["argument"], "kinds=audio", "a string as it is")
    eq(guard.kinds_problem(5)["argument"], "kinds=5", "a number")

    class Hostile:
        def __str__(self):
            raise ValueError("no text")

    eq(guard.kinds_problem(Hostile())["argument"], "kinds", "a value whose text cannot be made")
    eq(len(guard.kinds_problem(["x" * 500])["argument"]), guard.ARGUMENT_MAX, "cut")


def check_a_drive_letter_path_is_a_destination_only_where_the_host_takes_it_as_absolute():
    """Regression (E27 review): `C:/captures` passed the text check on Linux and `os.path.isdir` then resolved it under the current
    folder, so a relative folder was used as the destination."""
    if os.path.isabs("C:/captures"):
        return  # a Windows host: the path is absolute there
    root = scratch("drive")
    here = os.getcwd()
    os.makedirs(root + "/C:/captures")
    os.chdir(root)
    try:
        eq(sink.is_absolute("C:/captures"), True, "the text rule alone says yes")
        eq(sink.is_native_absolute("C:/captures"), False, "the host says no")
        eq(sink.is_native_absolute(root), True, "a real absolute path passes both")
        ok(os.path.isdir("C:/captures"), "the relative folder exists, which is the trap")
        session, problems = begin("C:/captures")
        eq(problems, [{"code": "exporter.destination_missing", "folder": "C:/captures"}], "the session refuses it")
        eq(sink.write_series("C:/captures", "a", ".x.json", b"x")["problems"][0]["code"], "exporter.destination_missing", "and so does the sink")
        eq(guard.parse_switch({"--out": "C:/captures"})["problems"][0]["code"], "exporter.switch_invalid", "and the command")
    finally:
        os.chdir(here)


def _failing_commit_notes(make):
    """Runs a capture whose file cannot be renamed and whose temporary file cannot be removed; returns its summary notes."""
    folder = scratch("notes")
    real_replace, real_remove = os.replace, os.remove

    def failing_replace(source, target):
        raise OSError(18, "Invalid cross-device link")

    def failing_remove(path):
        raise OSError(13, "Permission denied")

    capture = make(folder)
    os.replace, os.remove = failing_replace, failing_remove
    try:
        summary = capture.stop()
    finally:
        os.replace, os.remove = real_replace, real_remove
    for name in names(folder):
        if name.endswith(".partial"):
            os.remove(folder + "/" + name)
    return capture, summary


def check_a_failed_write_keeps_every_problem_the_sink_returned_in_both_captures():
    """Regression (E27 review): the note of a failed write kept only the step (its text then showed `{name}` and `{error}`), and the
    `cleanup_failed` problem that followed was dropped."""
    def audio_capture_with_a_row(folder):
        capture, problems = audio(folder)
        capture.cue(10, "door")
        return capture

    def stability_capture_with_a_sample(folder):
        capture, problems = stability(folder)
        capture.sample(0, 10, 1)
        return capture

    for label, make in [("audio", audio_capture_with_a_row), ("stability", stability_capture_with_a_sample)]:
        capture, summary = _failing_commit_notes(make)
        eq(summary["state"], "failed", label + " is failed")
        written = [note for note in summary["notes"] if note["code"] == "exporter.write_failed"]
        cleanup = [note for note in summary["notes"] if note["code"] == "exporter.cleanup_failed"]
        eq(len(written), 1, label + ": the write failure is kept")
        eq((written[0]["step"], written[0]["error"]), ("rename", 18), label + ": with its step and error")
        ok(written[0]["name"].endswith(".json"), label + ": and its name")
        eq(len(cleanup), 1, label + ": the cleanup failure is kept")
        eq((cleanup[0]["error"], cleanup[0]["name"] == written[0]["name"] + ".partial"), (13, True), label + ": with its error and the leftover's name")
        codes_in_order = [note["code"] for note in summary["notes"] if note["code"] in ("exporter.write_failed", "exporter.cleanup_failed")]
        eq(codes_in_order, ["exporter.write_failed", "exporter.cleanup_failed"], label + ": the write failure first")
        for note in summary["notes"]:
            ok("{" not in messages.text(note), label + ": " + note["code"] + " renders no placeholder: " + messages.text(note))


def check_kinds_that_arrive_as_a_renpy_list_are_accepted_and_a_string_is_not():
    """Regression (E27 review): `kinds` was checked before `plain()`, and a script list arrives as a RevertableList."""
    class RevertableList(list):
        pass

    out = scratch("kinds2")
    runtime = runtime_for(Host(), out_dir=out, cues=CUES, visuals=VISUALS)
    eq(runtime.start(kinds=RevertableList(["audio"])), [], "a RevertableList of names starts")
    runtime.stop()
    runtime = runtime_for(Host(), out_dir=out, cues=CUES, visuals=VISUALS)
    eq([problem["code"] for problem in runtime.start(kinds="audio")], ["exporter.switch_invalid"], "a string stays refused")
    eq([problem["code"] for problem in runtime.start(kinds=RevertableList(["nothing"]))], ["exporter.switch_invalid"], "an unknown name stays refused")


def check_a_start_that_fails_after_the_audio_capture_started_leaves_no_spool_and_no_folder():
    """Regression (E27 review): a bug in the stability setup (here `counters = None`) left the audio capture's spool files and the
    folder the start had made."""
    base = scratch("partial")
    host = Host(basedir=base, gamedir=base + "/game")
    runtime = runtime_for(host, cues=CUES, visuals=VISUALS, counters=None)
    problems = runtime.start()
    eq([problem["code"] for problem in problems], ["exporter.internal_error"], "the start says it crashed")
    ok(not runtime.running(), "nothing runs")
    ok(not os.path.exists(base + "/shipcheck-out"), "the folder the start made is gone, so the spool files are too: " + str(names(base)))
    out = scratch("partial2")
    runtime = runtime_for(Host(), out_dir=out, cues=CUES, visuals=VISUALS, counters=None)
    runtime.start()
    eq([name for name in names(out) if name.endswith(".shipcheck-spool")], [], "a folder that was there keeps no spool file")
    runtime = runtime_for(Host(), out_dir=out, cues=CUES, visuals=VISUALS, counters=[{"id": "x"}])
    ok(runtime.start() != [], "a refused stability setup after audio is refused as before")
    eq([name for name in names(out) if name.endswith(".shipcheck-spool")], [], "and leaves no spool file")


def check_the_same_failure_twice_is_one_note_with_a_count():
    session, problems = begin(scratch("twice"))
    problem = {"code": "exporter.write_failed", "name": "a.json", "step": "write", "error": 28}
    session.fail(problem)
    session.fail(dict(problem))
    session.fail(dict(problem, error=5))
    eq(session.state, session_module.FAILED, "failed")
    eq([(note["error"], note["count"]) for note in session.notes()], [(28, 2), (5, 1)], "the same problem is counted, another is kept apart")


def check_a_call_answers_whether_its_own_event_was_written_not_whether_a_drained_row_was():
    """Regression (E27 review): `_event` returned `feed(batch) > 0`, so a refused cue passed when a file row had been drained."""
    out = scratch("own")
    host = Host()
    runtime = runtime_for(host, out_dir=out, cues=CUES, visuals=VISUALS, files={"door.ogg": "door"})
    eq(runtime.start(kinds=["audio"]), [], "starts")
    host.now += MS
    runtime.audio_file("door.ogg")
    host.now += MS
    eq(runtime.cue("not_declared"), False, "an undeclared cue is not written, though a drained file row was")
    host.now += MS
    runtime.audio_file("nothing.ogg")
    host.now += MS
    eq(runtime.cue("door"), True, "a declared cue is written, though a drained file was not")
    host.now += MS
    eq(runtime.visual("door_open"), True, "a visual too")
    summary = runtime.stop()
    eq(len(canonical(summary["files"][0], "audio_cues")["audioEvents"]), 2, "the file row and the cue are in the file")


def check_failed_wins_over_exhausted_and_stopped_when_the_captures_end_in_mixed_states():
    """Regression (E27 review): the last capture that was not `stopped` decided the state."""
    for first, second, expected in [("failed", "exhausted", "failed"), ("exhausted", "failed", "failed"), ("stopped", "exhausted", "exhausted"),
                                    ("exhausted", "stopped", "exhausted"), ("failed", "stopped", "failed"), ("stopped", "failed", "failed"),
                                    ("stopped", "stopped", "stopped"), ("exhausted", "exhausted", "exhausted")]:
        out = scratch("mixed")
        runtime = runtime_for(Host(), out_dir=out, cues=CUES, visuals=VISUALS)
        eq(runtime.start(), [], "starts both")
        runtime._audio.session.state = first
        runtime._stability.session.state = second
        eq(runtime.stop()["state"], expected, "%s and %s end %s" % (first, second, expected))
        for name in names(out):
            os.remove(out + "/" + name)


# ---------------------------------------------------------------- E60: the game's tables, changed during a capture

def _owned_run(folder, capture, problems, drive):
    eq(problems, [], "starts")
    drive(capture)
    summary = capture.stop()
    files = []
    for name in names(folder):
        with open(folder + "/" + name, "rb") as stream:
            files.append((name, stream.read()))
    return files, summary["state"], codes(summary)


def _owned_stability(change):
    folder = scratch("owned-stab")
    resources = [dict(resource) for resource in RESOURCES]
    capture, problems = stability(folder, resources=resources, max_samples=2)
    if change:
        change(resources)

    def drive(capture):
        for step in range(3):
            capture.sample(0, step * 1000, 1)
            capture.sample(1, step * 1000, 2)
            capture.sample(2, step * 1000, 3)  # not declared: dropped, also after the game adds a third

    return _owned_run(folder, capture, problems, drive)


def _owned_audio(change):
    folder = scratch("owned-audio")
    cues = [{"id": "door", "role": "gameplay", "alternatives": []},
            {"id": "step", "role": "flavor", "alternatives": ["door_open"]}]
    visuals = list(VISUALS)
    capture, problems = audio(folder, cues=cues, visuals=visuals, max_audio=1)
    if change:
        change(cues, visuals)

    def drive(capture):
        capture.cue(1000, "step")
        capture.visual(1001, "alarm_light")
        capture.cue(2000000, "door")

    return _owned_run(folder, capture, problems, drive)


def check_a_resource_added_during_a_capture_does_not_raise():
    eq(_owned_stability(lambda r: r.append({"id": "new", "kind": "objects", "unit": "count"})), _owned_stability(None), "the same files")


def check_a_resource_removed_during_a_capture_stays_in_the_file():
    eq(_owned_stability(lambda r: r.pop()), _owned_stability(None), "the same files")


def check_a_resource_renamed_during_a_capture_keeps_its_id():
    eq(_owned_stability(lambda r: r[0].update(id="other")), _owned_stability(None), "the same files")


def check_a_cue_removed_during_a_capture_does_not_shift_the_catalogue():
    eq(_owned_audio(lambda c, v: c.pop(0)), _owned_audio(None), "the same files")


def check_a_cue_edited_during_a_capture_does_not_reach_the_file():
    eq(_owned_audio(lambda c, v: c[1]["alternatives"].clear()), _owned_audio(None), "the same files")


def check_a_visual_removed_during_a_capture_does_not_shift_the_catalogue():
    eq(_owned_audio(lambda c, v: v.pop(0)), _owned_audio(None), "the same files")


def check_the_runtime_keeps_its_tables_when_the_game_changes_them():
    def run(change):
        out = scratch("owned-rt")
        cues = [dict(cue, alternatives=list(cue["alternatives"])) for cue in CUES]
        visuals, files = list(VISUALS), {"a.ogg": "door"}
        counters_given = [{"id": "mine", "kind": "other", "unit": "count"}]
        host = Host()
        runtime = runtime_for(host, out_dir=out, cues=cues, visuals=visuals, files=files, counters=counters_given)
        eq(runtime.start(), [], "starts")
        if change:
            cues.clear()
            visuals.clear()
            files.clear()
            counters_given[0]["id"] = "other"
        runtime.audio_file("a.ogg")
        runtime.periodic()
        summary = runtime.stop()
        return [(name, open(out + "/" + name, "rb").read()) for name in names(out)], codes(summary)

    eq(run(True), run(False), "the same files")


CHECKS = sorted(name for name in dir(sys.modules[__name__]) if name.startswith("check_") and callable(globals()[name]))
