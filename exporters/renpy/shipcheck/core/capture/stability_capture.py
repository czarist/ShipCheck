"""The session stability capture (docs/exporters.md 14.5, 14.11 item 7, docs/session-stability.md 2 and 8.2): a sampler reads
the counters the developer declared and each reading is one sample `[t, v]` of a resource, `t` in milliseconds of the session
clock and `v` an int in the declared unit. Samples go into one bounded spool per resource; a file is finished before a cap of
the format and at the end. The header and the layout come from the canonical writer (the document with empty sample lists,
split where each list sits), the rows are streamed in between, so the bytes are the writer's bytes and the memory held is the
buffers plus one file of at most 6 MiB, whatever the session length.

Time is never read here: the caller passes `t` (a test, a synthetic clock; the runtime, the engine's), so no wall-clock value can
reach a file."""

from .. import check
from .. import exporter
from .. import formats
from .. import model as model_data
from .. import sink
from . import counters
from . import rollover
from . import session as session_module
from . import spool

FORMAT = formats.SessionStability
BUFFER_ROWS = 1024
CHUNK_ROWS = 2048
KIND_PREFIX = "stab_"
LIST = "\"samples\": [\n"
EMPTY_LIST = "\"samples\": [\n]}"
DEFAULT_INTERVAL_MS = 1000


class StabilityCapture:
    def __init__(self):
        self.session = session_module.Session()
        self.samples_written = 0
        self._resources = []
        self._spools = []
        self._open_error = 0
        self._counts = []
        self._last = []
        self._labels = {}
        self._warmup = None
        self._continued = False
        self._head = 0
        self._bytes = 0
        self._file_samples = 0
        self._max_own = rollover.RESOURCE_SAMPLES
        self._max_file = rollover.FILE_SAMPLES
        self._interval = DEFAULT_INTERVAL_MS
        self._next_due = 0

    def start(self, config):
        """Starts a capture. Besides the keys of `Session.begin`: `resources` (the format's `id`, `kind`, `unit` and optional
        `maxGrowthPerMinute`, 1 to 16), `warmup_ms` (the game's own warm-up, left out when not given; a continuation file
        always declares 0), `name`, `engine`, `build` (labels: cleaned, left out when empty), `interval_ms` (the sampler, 100
        to 60000, default 1000), `max_samples` (per resource, 1 to 45000) and `max_file_samples` (1 to 180000). Returns the
        problems."""
        problems = self.session.begin(config, rollover.SEGMENTS["session_stability"])
        if problems:
            return problems
        problems = self._declare(config)
        head = {"problems": []}
        if not problems:
            head = exporter.encode("session_stability", self._header(False))
            problems = head["problems"]
        if problems:
            return self._refuse(problems)
        # E60: the game keeps its resources and may change them; the lists below and every file follow the copy.
        self._resources = model_data.copy(self._resources)
        self._head = len(head["bytes"])
        self.samples_written = 0
        self._next_due = 0
        self._last = [-1] * len(self._resources)
        if not self._begin_segment(False):
            return self._refuse([{"code": "exporter.spool_failed", "step": "open", "error": self._open_error}])
        return []

    def _refuse(self, problems):
        self.session.state = session_module.IDLE
        return problems

    def _declare(self, config):
        resources = config.get("resources", [])
        if type(resources) is not list or any(type(resource) is not dict for resource in resources):
            return [{"code": "exporter.config_invalid", "key": "resources"}]
        limits = [["interval_ms", DEFAULT_INTERVAL_MS, counters.INTERVAL_MIN, counters.INTERVAL_MAX],
                  ["max_samples", rollover.RESOURCE_SAMPLES, 1, rollover.RESOURCE_SAMPLES],
                  ["max_file_samples", rollover.FILE_SAMPLES, 1, rollover.FILE_SAMPLES]]
        for key in limits:
            value = config.get(key[0], key[1])
            if type(value) is not int or value < key[2] or value > key[3]:
                return [{"code": "exporter.config_invalid", "key": key[0]}]
        self._interval = config.get("interval_ms", DEFAULT_INTERVAL_MS)
        self._max_own = config.get("max_samples", rollover.RESOURCE_SAMPLES)
        self._max_file = config.get("max_file_samples", rollover.FILE_SAMPLES)
        self._warmup = config.get("warmup_ms")
        self._resources = resources
        self._labels = {}
        for key in ["name", "engine", "build"]:
            value = check.clean_label(str(config.get(key, "")))
            if value != "":
                self._labels[key] = value
        return []

    def _header(self, continued):
        """The model of a file without its samples; a continuation declares a warm-up of 0."""
        resources = []
        for resource in self._resources:
            item = dict(resource)
            item["samples"] = []
            resources.append(item)
        model = {"resources": resources}
        if self.session.signature != "":
            model[check.EXPORTER_MEMBER] = self.session.signature
        labels = dict(self._labels)
        if continued:
            labels["warmupMs"] = 0
        elif self._warmup is not None:
            labels["warmupMs"] = self._warmup
        if labels:
            model["session"] = labels
        return model

    def _begin_segment(self, continued):
        """Opens the spools of a file; false (with every spool of it deleted) when one cannot be created."""
        self._continued = continued
        self._bytes = 0
        self._file_samples = 0
        self._counts = [0] * len(self._resources)
        self._spools = []
        for resource in self._resources:
            row = spool.Spool()
            self._spools.append(row)
            if not row.open(self.session.spool_path(KIND_PREFIX + str(resource.get("id", ""))), 2, BUFFER_ROWS):
                self._open_error = row.error  # kept: the discard below empties the list of spools
                self._discard_spools()
                return False
        return True

    def _discard_spools(self):
        for row in self._spools:
            row.discard()
        self._spools = []

    def tick_due(self, t):
        """True once per interval (the first call always): the caller reads the counters and calls `sample` for each. The
        sampler never catches up: a stall of the game gives one sample, not a burst."""
        if self.session.state != session_module.RUNNING or t < self._next_due:
            return False
        self._next_due = t + self._interval
        return True

    def sample(self, index, t, v):
        """One reading of resource `index` (its position in `resources`): `t` in milliseconds, `v` in the declared unit. A row
        the format would refuse is dropped and counted (`exporter.sample_dropped`), never edited. Returns whether the row was
        taken."""
        if self.session.state != session_module.RUNNING:
            self.session.ignored += 1
            return False
        reason = self._refused(index, t, v)
        if reason != "":
            self.session.note("exporter.sample_dropped", "reason", reason)
            return False
        if rollover.stability_full(self._counts[index], self._file_samples, self._bytes, self._head, self._max_own, self._max_file):
            if not self._roll():
                self.session.ignored += 1
                return False
        if not self._spools[index].put(t, v):
            self.session.fail({"code": "exporter.spool_failed", "step": "write", "error": self._spools[index].error})
            self._discard_spools()
            return False
        self._bytes += rollover.digits(t) + rollover.digits(v) + 5
        self._counts[index] += 1
        self._file_samples += 1
        self.samples_written += 1
        self._last[index] = t
        return True

    def _refused(self, index, t, v):
        """The reason a sample would be refused, "" when it is fine. Times of one resource strictly increase."""
        if type(index) is not int or index < 0 or index >= len(self._resources):
            return "unknown_resource"
        if type(t) is not int or t < 0 or t > FORMAT.MAX_T:
            return "time_range"
        if t <= self._last[index]:
            return "time_order"
        if type(v) is not int or v < 0 or v > check.MAX_SAFE:
            return "value_range"
        return ""

    def _roll(self):
        """Finishes the file and starts the next one; false when the cap of files is reached or a write failed."""
        self._finish()
        if self.session.state != session_module.RUNNING:
            return False
        if not self.session.may_write():
            self.session.exhaust()
            return False
        if not self._begin_segment(True):
            self.session.fail({"code": "exporter.spool_failed", "step": "open", "error": self._open_error})
            return False
        return True

    def stop(self):
        """Ends the capture: the last file is written (a capture with no sample writes none) and the summary is returned.
        Safe to call twice and when nothing runs."""
        if self.session.state == session_module.RUNNING:
            self._finish()
            if self.session.state == session_module.RUNNING:
                self.session.state = session_module.STOPPED
        return self.session.summary()

    def _finish(self):
        """Writes the current file (header and layout from the canonical writer, samples from the spools)."""
        if self._file_samples == 0:
            self._discard_spools()
            self.session.note("exporter.segment_empty")
            return
        encoded = exporter.encode("session_stability", self._header(self._continued))
        pieces = []
        if encoded["ok"]:
            pieces = encoded["bytes"].decode("utf-8").split(EMPTY_LIST)
        if not encoded["ok"] or len(pieces) != len(self._resources) + 1:
            self.session.fail(encoded["problems"][0] if not encoded["ok"] else {"code": "exporter.spool_failed", "step": "layout", "error": 0})
            self._discard_spools()
            return
        out = bytearray()
        for r in range(len(self._resources)):
            out += (pieces[r] + LIST).encode("utf-8")
            if not self._stream(out, r):
                self.session.fail({"code": "exporter.spool_failed", "step": "read", "error": self._spools[r].error})
                self._discard_spools()
                return
            out += ("\n]}" if self._counts[r] > 0 else "]}").encode("utf-8")
        out += pieces[len(self._resources)].encode("utf-8")
        self._discard_spools()
        result = sink.write_series(self.session.folder, self.session.stem, FORMAT.SUFFIX, out)  # the bytearray as it is: a `bytes(out)` copy would double the peak
        if not result["ok"]:
            self.session.fail(*result["problems"])
            return
        self.session.files.append(result["path"])

    def _stream(self, out, r):
        """Appends the rows of resource `r` as `[t,v]` lines joined with ",\\n"; false when the spool cannot be read."""
        left = self._counts[r]
        if left == 0:
            return True
        if not self._spools[r].rewind():
            return False
        while left > 0:
            rows = self._spools[r].chunk(min(CHUNK_ROWS, left))
            count = len(rows) // 2
            if count == 0:
                return False
            lines = []
            for i in range(count):
                lines.append("[" + str(rows[i * 2]) + "," + str(rows[i * 2 + 1]) + "]")
            out += ",\n".join(lines).encode("utf-8")
            left -= count
            if left > 0:
                out += b",\n"
        return True
