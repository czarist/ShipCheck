"""The audio cue log capture (docs/exporters.md 14.5, 3.6, docs/audio-cues.md 2 and 8.2): the developer declares the catalogue
(the cues with their `role`, alternatives and direction, the visual ids, and the table of sound file names to cue ids); the
engine reports each file it opens for playing as `file(t, name)` and the game reports each cue and visual event as
`cue(t, id, direction)` and `visual(t, id, direction)`. Rows `[t, index, d]` go into one bounded spool per array
(`audioEvents`, `visualEvents`) and each file is written through the canonical writer, with the catalogue repeated in every
file so that each stands alone.

The exporter never classifies a cue: a cue without a `role` refuses the start (`exporter.cue_role_missing`, AC-2). Time is never
read here: the caller passes `t` in microseconds of its session clock. `feed` takes a batch of events and enters them in
timestamp order (a stable sort by `t`), so the quiet-gap rollover cuts on the same order as the timeline.

Rollover is chosen, not forced (the backend judges a file alone, so a sound at the end of one file and its visual at the start
of the next would be reported as uncovered): from about 90% of a cap the file ends at the first event that comes after a quiet
moment, one longer than the largest window of the catalogue, with no sound and no visual inside it, so no sound has an open
window across the cut. A file that reaches 100% of a cap ends at the next event whatever the gap, and says so
(`exporter.rollover_forced`)."""

from .. import check
from .. import exporter
from .. import formats
from .. import model as model_data
from .. import sink
from . import rollover
from . import session as session_module
from . import spool

FORMAT = formats.AudioCues
BUFFER_ROWS = 4096
CHUNK_ROWS = 2048
KIND_AUDIO = "audio_ev"
KIND_VISUAL = "audio_vi"
AUDIO = "\"audioEvents\": [\n"
VISUAL = "],\n\"visualEvents\": [\n"
TAIL = "]\n}\n"
# The backend's default window (`shipcheck.audio-cues.window-ms`): a cue with no `windowMs` of its own has it.
DEFAULT_WINDOW_MS = 200
FILE_NAME_MAX = 64
EVENT_FILE = "file"
EVENT_CUE = "cue"
EVENT_VISUAL = "visual"


class AudioCapture:
    def __init__(self):
        self.session = session_module.Session()
        self.audio_written = 0
        self.visual_written = 0
        self._cues = []
        self._visuals = []
        self._labels = {}
        self._cue_index = {}
        self._visual_index = {}
        self._directional = []
        self._files = {}
        self._prefixes = []
        self._gap = 0
        self._audio = spool.Spool()
        self._visual = spool.Spool()
        self._audio_rows = 0
        self._visual_rows = 0
        self._last_audio = -1
        self._last_visual = -1
        self._bytes = 0
        self._head = 0
        self._max_audio = rollover.AUDIO_EVENTS
        self._max_visual = rollover.VISUAL_EVENTS

    def start(self, config):
        """Starts a capture. Besides the keys of `Session.begin`: `cues` (the catalogue, each `{id, role, alternatives,
        directional?, windowMs?}`), `visuals` (the ids), `files` (a sound file name to a cue id), `prefixes` (a file name
        prefix to a cue id: the longest wins, an exact name wins over both), `name`, `engine`, `build` (labels: cleaned, left
        out when empty), `window_ms` (the backend's default window, 1 to 10000, default 200), `max_audio` and `max_visual`
        (the caps at which a file is forced to end, 1 to 100000 and 1 to 150000). Returns the problems, none when it runs."""
        problems = self.session.begin(config, rollover.SEGMENTS["audio_cues"])
        if problems:
            return problems
        problems = self._declare(config)
        head = {"problems": []}
        if not problems:
            head = exporter.encode("audio_cues", self._header())
            problems = head["problems"]
        if problems:
            self.session.state = session_module.IDLE
            return problems
        # E60: the game keeps its catalogue and may change it; every file repeats the capture's own copy.
        self._cues = model_data.copy(self._cues)
        self._visuals = model_data.copy(self._visuals)
        self._head = len(head["bytes"])
        self.audio_written = 0
        self.visual_written = 0
        self._last_audio = -1
        self._last_visual = -1
        if not self._begin_segment():
            self.session.state = session_module.IDLE
            return [{"code": "exporter.spool_failed", "step": "open", "error": self._open_error()}]
        return []

    def _declare(self, config):
        cues = config.get("cues", [])
        visuals = config.get("visuals", [])
        window = config.get("window_ms", DEFAULT_WINDOW_MS)
        most_audio = config.get("max_audio", rollover.AUDIO_EVENTS)
        most_visual = config.get("max_visual", rollover.VISUAL_EVENTS)
        if type(cues) is not list or len(cues) == 0:
            return [{"code": "exporter.config_invalid", "key": "cues"}]
        if type(visuals) is not list:
            return [{"code": "exporter.config_invalid", "key": "visuals"}]
        if type(window) is not int or window < 1 or window > FORMAT.MAX_WINDOW_MS:
            return [{"code": "exporter.config_invalid", "key": "window_ms"}]
        if type(most_audio) is not int or most_audio < 1 or most_audio > rollover.AUDIO_EVENTS:
            return [{"code": "exporter.config_invalid", "key": "max_audio"}]
        if type(most_visual) is not int or most_visual < 1 or most_visual > rollover.VISUAL_EVENTS:
            return [{"code": "exporter.config_invalid", "key": "max_visual"}]
        self._cue_index = {}
        self._directional = []
        gap = window
        for i in range(len(cues)):
            cue = cues[i]
            if type(cue) is not dict:
                return [{"code": "exporter.config_invalid", "key": "cues"}]
            if "role" not in cue:
                return [{"code": "exporter.cue_role_missing", "cue": str(cue.get("id", ""))[:64]}]
            if type(cue.get("id")) is str and cue["id"] not in self._cue_index:
                self._cue_index[cue["id"]] = i
            self._directional.append(1 if cue.get("directional", False) is True else 0)
            if type(cue.get("windowMs")) is int and cue["windowMs"] > gap:
                gap = cue["windowMs"]
        self._visual_index = {}
        for i in range(len(visuals)):
            if type(visuals[i]) is str and visuals[i] not in self._visual_index:
                self._visual_index[visuals[i]] = i
        problems = self._tables(config.get("files", {}), config.get("prefixes", {}))
        if problems:
            return problems
        self._gap = gap * 1000
        self._cues = cues
        self._visuals = visuals
        self._max_audio = most_audio
        self._max_visual = most_visual
        self._labels = {}
        for key in ["name", "engine", "build"]:
            value = check.clean_label(str(config.get(key, "")))
            if value != "":
                self._labels[key] = value
        return []

    def _tables(self, files, prefixes):
        """The table of sound files: every name and prefix is a non-empty string and every target a declared cue."""
        for key, table in [["files", files], ["prefixes", prefixes]]:
            if type(table) is not dict:
                return [{"code": "exporter.config_invalid", "key": key}]
            for name in table:
                if type(name) is not str or name == "" or table[name] not in self._cue_index:
                    return [{"code": "exporter.config_invalid", "key": key}]
        self._files = dict(files)
        self._prefixes = sorted(prefixes.items(), key=lambda pair: -len(pair[0]))
        return []

    def _header(self):
        """The model of a file without its rows."""
        model = {"cues": self._cues, "visuals": self._visuals, "audioEvents": [], "visualEvents": []}
        if self.session.signature != "":
            model[check.EXPORTER_MEMBER] = self.session.signature
        if self._labels:
            model["log"] = self._labels
        return model

    def _begin_segment(self):
        self._audio_rows = 0
        self._visual_rows = 0
        self._bytes = 0
        opened = self._audio.open(self.session.spool_path(KIND_AUDIO), 3, BUFFER_ROWS)
        if opened:
            opened = self._visual.open(self.session.spool_path(KIND_VISUAL), 3, BUFFER_ROWS)
        if not opened:
            self._discard_spools()
        return opened

    def _discard_spools(self):
        self._audio.discard()
        self._visual.discard()

    def _open_error(self):
        return self._audio.error if self._audio.failed else self._visual.error

    def cue_of(self, name):
        """The cue id the table gives a sound file: the exact name, else the longest prefix; None when it has none."""
        if type(name) is not str:
            return None
        if name in self._files:
            return self._files[name]
        for prefix, cue in self._prefixes:
            if name.startswith(prefix):
                return cue
        return None

    def feed(self, events):
        """Takes a batch of events `(t, kind, id, direction)` in timestamp order (a stable sort by `t`: events with the same
        `t` stay in the order given). `kind` is `file` (a sound file the engine opened, `id` the file name, mapped by the
        table: a name with no entry is counted as `exporter.cue_file_unmapped`, never written), `cue` or `visual`. Returns
        the number of rows written."""
        written = 0
        for event, wrote in self.feed_each(events):
            written += 1 if wrote else 0
        return written

    def feed_each(self, events):
        """`feed` with the outcome of every event: [(event, written)] in the order the events were entered (the stable sort by
        `t`), the very tuples that were given."""
        outcomes = []
        for event in sorted(events, key=_time):
            t, kind, name, direction = event
            if kind == EVENT_FILE:
                cue = self.cue_of(name)
                if cue is None:
                    if self.session.state == session_module.RUNNING:
                        self.session.note("exporter.cue_file_unmapped", "file", str(name)[:FILE_NAME_MAX], first_only=True)
                    else:
                        self.session.ignored += 1
                    outcomes.append((event, False))
                    continue
                outcomes.append((event, self._take(False, t, cue, 0)))
            else:
                outcomes.append((event, self._take(kind == EVENT_VISUAL, t, name, direction)))
        return outcomes

    def cue(self, t, id, direction=0):
        """The sound of the cue `id` started at `t` (microseconds) and came from `direction` (0 to 8). A row the format would
        refuse is dropped and counted, never edited: an id that is not declared, a time out of range or back, a direction out
        of range (`exporter.cue_event_dropped`), and a direction that disagrees with the catalogue, a directional cue with 0 or any
        other cue with a sector (`exporter.direction_mismatch`). Returns whether a row was written."""
        return self._take(False, t, id, direction)

    def visual(self, t, id, direction=0):
        """The visual event `id` started at `t`, conveying `direction` (0 when it says nothing about direction)."""
        return self._take(True, t, id, direction)

    def _take(self, is_visual, t, id, direction):
        if self.session.state != session_module.RUNNING:
            self.session.ignored += 1
            return False
        table = self._visual_index if is_visual else self._cue_index
        k = table.get(id, -1) if type(id) is str else -1
        reason = self._refused(is_visual, t, k, direction)
        if reason != "":
            self.session.note("exporter.cue_event_dropped", "reason", reason)
            return False
        if not is_visual and (direction > 0) != (self._directional[k] == 1):
            self.session.note("exporter.direction_mismatch", "cue", id)
            return False
        if self._audio_rows + self._visual_rows > 0 and not self._make_room(is_visual, t):
            self.session.ignored += 1
            return False
        return self._put(is_visual, t, k, direction)

    def _refused(self, is_visual, t, k, direction):
        """The reason a row would be refused, "" when it is fine. The times of one array never go back; equal ones are legal."""
        if k < 0:
            return "unknown_visual" if is_visual else "unknown_cue"
        if type(t) is not int or t < 0 or t > check.MAX_SAFE:
            return "time_range"
        if t < (self._last_visual if is_visual else self._last_audio):
            return "time_order"
        if type(direction) is not int or direction < 0 or direction > FORMAT.SECTORS:
            return "direction_range"
        return ""

    def _make_room(self, is_visual, t):
        """Ends the file and starts the next when the row at `t` must not go into this one. False when the cap of files is
        reached or a write failed (the row is then counted as ignored)."""
        forced = rollover.audio_hard(is_visual, self._audio_rows, self._visual_rows, self._bytes, self._head, self._max_audio, self._max_visual)
        latest = max(self._last_audio, self._last_visual)
        quiet = t - latest > self._gap
        soft = rollover.audio_soft(self._audio_rows, self._visual_rows, self._bytes, self._head, self._max_audio, self._max_visual)
        if forced == "" and not (quiet and soft):
            return True
        if not self._roll():
            return False
        if forced != "" and not quiet:
            self.session.note("exporter.rollover_forced", "reason", forced)
        return True

    def _put(self, is_visual, t, k, direction):
        """Writes one row into the spool of its array and takes it into the state; false when the spool failed."""
        row = self._visual if is_visual else self._audio
        if not row.put(t, k, direction):
            self.session.fail({"code": "exporter.spool_failed", "step": "write", "error": row.error})
            self._discard_spools()
            return False
        self._bytes += rollover.digits(t) + rollover.digits(k) + rollover.digits(direction) + 6
        if is_visual:
            self._visual_rows += 1
            self.visual_written += 1
            self._last_visual = t
        else:
            self._audio_rows += 1
            self.audio_written += 1
            self._last_audio = t
        return True

    def _roll(self):
        """Finishes the file and starts the next one. False when the cap of files is reached or a write failed."""
        self._finish()
        if self.session.state != session_module.RUNNING:
            return False
        if not self.session.may_write():
            self.session.exhaust()
            return False
        if not self._begin_segment():
            self.session.fail({"code": "exporter.spool_failed", "step": "open", "error": self._open_error()})
            return False
        return True

    def stop(self):
        """Ends the capture: the last file is written (a capture with no row writes none) and the summary is returned. Safe
        to call twice and when nothing runs."""
        if self.session.state == session_module.RUNNING:
            self._finish()
            if self.session.state == session_module.RUNNING:
                self.session.state = session_module.STOPPED
        return self.session.summary()

    def _finish(self):
        """Writes the current file: the header from the canonical writer, the rows from the spools."""
        if self._audio_rows + self._visual_rows == 0:
            self._discard_spools()
            self.session.note("exporter.segment_empty")
            return
        encoded = exporter.encode("audio_cues", self._header())
        text = ""
        at = -1
        if encoded["ok"]:
            text = encoded["bytes"].decode("utf-8")
            at = text.find(AUDIO)
        if not encoded["ok"] or at < 0:
            self.session.fail(encoded["problems"][0] if not encoded["ok"] else {"code": "exporter.spool_failed", "step": "layout", "error": 0})
            self._discard_spools()
            return
        out = bytearray((text[:at] + AUDIO).encode("utf-8"))
        ok = self._stream(out, self._audio, self._audio_rows)
        if ok:
            out += VISUAL.encode("utf-8")
            ok = self._stream(out, self._visual, self._visual_rows)
        if not ok:
            self.session.fail({"code": "exporter.spool_failed", "step": "read", "error": 0})
            self._discard_spools()
            return
        out += TAIL.encode("utf-8")
        self._discard_spools()
        result = sink.write_series(self.session.folder, self.session.stem, FORMAT.SUFFIX, out)  # the bytearray as it is: a `bytes(out)` copy would double the peak
        if not result["ok"]:
            self.session.fail(*result["problems"])
            return
        self.session.files.append(result["path"])

    def _stream(self, out, row, count):
        """Appends the `count` rows of one spool as `[t,i,d]` lines, each followed by ",\\n" except the last, then "\\n"."""
        left = count
        if left == 0:
            return True
        if not row.rewind():
            return False
        while left > 0:
            rows = row.chunk(min(CHUNK_ROWS, left))
            got = len(rows) // 3
            if got == 0:
                return False
            lines = []
            for i in range(got):
                lines.append("[" + str(rows[i * 3]) + "," + str(rows[i * 3 + 1]) + "," + str(rows[i * 3 + 2]) + "]")
            out += ",\n".join(lines).encode("utf-8")
            left -= got
            out += b",\n" if left > 0 else b"\n"
        return True


def _time(event):
    """The sort key of an event: its time, or -1 for one that has none (the capture then drops it as `time_range`)."""
    return event[0] if type(event[0]) is int else -1
