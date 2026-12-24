"""The state every runtime capture shares (docs/exporters.md 14.5, 4.3): the start rules, the destination, the files written so
far, the segment cap (EX-14) and the counted notes. A capture holds one. Time is never read here: every call that has a time
takes it from the caller, so a test drives a synthetic clock and no wall-clock value can reach a file."""

import os

from .. import check
from .. import exporter
from .. import sink
from . import guard
from . import spool

IDLE = "idle"
RUNNING = "running"
STOPPED = "stopped"
EXHAUSTED = "exhausted"
FAILED = "failed"
STALE = r"^[A-Za-z0-9_-]{1,64}\.[a-z0-9_]{1,48}\.shipcheck-spool\Z"


class Session:
    def __init__(self):
        self.state = IDLE
        self.folder = ""
        self.stem = ""
        self.signature = ""
        self.max_segments = 0
        self.files = []
        self.ignored = 0
        self._notes = {}

    def begin(self, config, default_segments):
        """Checks the request and the destination. Config keys: `requested`, `developer`, `release_capture`, `folder` (an
        absolute, existing folder), `game_dir` (the project's game folder, which a capture never writes into; "" for none),
        `stem`, `max_segments` (optional), `signature` (optional: the `x-exporter` label, "" for none) and `discard_stale`
        (optional, default true; false for the second and later capture of one start in a folder, whose first capture has
        live spool files there). Returns the problems, none when the session may run."""
        if self.state == RUNNING:
            return [{"code": "exporter.capture_already_running"}]
        problems = guard.decide(config.get("requested", False), config.get("developer", False), config.get("release_capture", False))
        if problems:
            return problems
        folder = config.get("folder", "")
        stem = config.get("stem", "")
        if not sink.is_native_absolute(folder) or not os.path.isdir(folder):
            return [{"code": "exporter.destination_missing", "folder": folder}]
        game_dir = config.get("game_dir", "")
        if game_dir != "" and guard.inside(folder, game_dir):
            return [{"code": "exporter.destination_in_game", "destination": folder}]
        if not check.matches(sink.STEM, stem):
            return [{"code": "exporter.name_invalid", "stem": stem, "suffix": ""}]
        segments = config.get("max_segments", default_segments)
        if type(segments) is not int or segments < 1 or segments > sink.MAX_SERIAL:
            return [{"code": "exporter.config_invalid", "key": "max_segments"}]
        signature = config.get("signature", exporter.signature())
        if type(signature) is not str or (signature != "" and not check.printable(signature)):
            return [{"code": "exporter.config_invalid", "key": "signature"}]
        self.folder = folder
        self.stem = stem
        self.max_segments = segments
        self.signature = signature
        self.files = []
        self.ignored = 0
        self._notes = {}
        if config.get("discard_stale", True):
            self._discard_stale()
        self.state = RUNNING
        return []

    def _discard_stale(self):
        """The documented rule for what a killed process leaves: every spool file of ours in the capture folder is deleted at
        the next start, and said (`exporter.spool_discarded`). One capture runs per folder at a time."""
        try:
            found = sorted(os.listdir(self.folder))
        except OSError:
            return  # a folder that cannot be listed has nothing we can delete; the capture goes on
        for name in found:
            if name.endswith(spool.SUFFIX) and check.matches(STALE, name):
                try:
                    os.remove(sink.join(self.folder, name))
                except OSError:
                    continue
                self.note("exporter.spool_discarded", "name", name)

    def spool_path(self, kind):
        return sink.join(self.folder, self.stem + "." + kind + spool.SUFFIX)

    def note(self, code, name="", value="", times=1, first_only=False):
        """Counts one occurrence of `code`; the first of each (code, value) keeps its parameter. Allocates only the first
        time, so a stream of dropped rows costs no memory. With `first_only` every value of the code is one group that keeps
        the first value, so a stream of different values (file names a game builds at run time) costs no memory either."""
        group = self._notes.setdefault(code, {})
        key = "" if first_only else value
        if key in group:
            group[key]["count"] += times
            return
        entry = {"code": code, "count": times}
        if name != "":
            entry[name] = value
        group[key] = entry

    def notes(self):
        """Every noted problem as {"code", "count", ...its parameter}, in the order first seen."""
        found = []
        for code in self._notes:
            for key in self._notes[code]:
                found.append(self._notes[code][key])
        return found

    def may_write(self):
        """One more file may be written (the number of files is below the cap)."""
        return len(self.files) < self.max_segments

    def exhaust(self):
        """The cap is reached: the capture stops writing and says so once (EX-14)."""
        self.state = EXHAUSTED
        self.note("exporter.segments_exhausted", "max", str(self.max_segments))

    def fail(self, problem, *more):
        """The capture cannot go on: a failed write or spool. The state is FAILED and every problem given is recorded as it
        came, with all its parameters (the first one first, the cleanup that failed after it next), so that its text renders no
        placeholder: `exporter.write_failed` keeps its `name`, `step` and `error`."""
        self.state = FAILED
        for one in (problem,) + more:
            self._record(one)

    def _record(self, problem):
        code = problem["code"]
        group = self._notes.setdefault(code, {})
        parameters = sorted((key, str(problem[key])) for key in problem if key != "code")
        key = repr(parameters)
        if key in group:
            group[key]["count"] += 1
            return
        entry = {"code": code, "count": 1}
        for name in problem:
            if name != "code":
                entry[name] = problem[name]
        group[key] = entry

    def summary(self):
        return {"state": self.state, "files": list(self.files), "ignored": self.ignored, "notes": self.notes()}
