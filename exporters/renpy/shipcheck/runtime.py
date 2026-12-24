"""The runtime of the seam (docs/exporters.md 14.5): start and stop a capture session, take the engine's sound-file reports from the
audio thread, sample the counters from the main thread. It imports no engine module: every fact of the engine comes in through a
`host` object (developer flag, folders, monotonic clock, resident memory, object count, log), so a test drives it with a
synthetic host and a synthetic clock, and the engine-free core below it does all the capture logic.

State lives in this module and in the objects it makes, never in Ren'Py's default store: the store is saved and reverted by
rollback, and the module also survives a reload of the script (Shift+R), which runs the init blocks again (docs/exporters.md 14.5,
14.11 item 8; `start` is idempotent, so a second init never begins a second session).

Threads (docs/exporters.md 14.5): the engine calls the audio filename callback on its audio thread. That callback appends a small
tuple to a bounded list under one lock and returns the file name unchanged. Everything else runs on the main thread, which drains
the list before every `cue` and `visual` call records its own event, at each periodic call, and in `stop` before any file is
finalised; `stop` first sets a closed flag under the lock, so a callback after it records nothing. The drained records and the
call's own event enter the core in timestamp order (a stable sort by `t`, done by the core's `feed`)."""

import os
import threading

from .core import exporter
from .core import messages
from .core.capture import audio_capture
from .core.capture import counters
from .core.capture import guard
from .core.capture import memory
from .core.capture import stability_capture
from .core.capture.clock import Clock

QUEUE_MAX = 4096
STEM = "shipcheck"
DEFAULT_COUNTERS = [{"id": "memory", "source": "memory_resident"}, {"id": "objects", "source": "object_count"}]

instance = None


_RANK = {"stopped": 0, "exhausted": 2, "failed": 3}


def plain(value):
    """`value` with every list, tuple and dictionary (and subclass of them) rebuilt as a plain `list` or `dict`; other values,
    functions included, are kept as they are."""
    if isinstance(value, dict):
        return {plain(key): plain(item) for key, item in value.items()}
    if isinstance(value, (list, tuple)):
        return [plain(item) for item in value]
    return value


def _guarded(default):
    """The entry points the engine or the game calls: a bug anywhere below becomes a failed session with a code in the log, never
    an exception in the game, in the quit callback or in the command. `default` is what the entry point answers then."""
    def wrap(function):
        def run(self, *arguments, **keywords):
            try:
                return function(self, *arguments, **keywords)
            except Exception as failure:  # noqa: BLE001 - nothing may escape into the game
                self._crashed(failure)
                return default
        run.__name__ = function.__name__
        run.__doc__ = function.__doc__
        return run
    return wrap


class Runtime:
    def __init__(self, host, settings):
        self.host = host
        self.settings = settings
        self._lock = threading.Lock()
        self._queue = []
        self._dropped = 0
        self._listening = False
        self._running = False
        self.sessions = 0
        self._clock = None
        self._audio = None
        self._stability = None
        self._readers = []
        self._fed = {}
        self._ids = []
        self._stability_dict = {}
        self.last = {"state": "idle", "files": [], "ignored": 0, "notes": []}

    def _get(self, name, default):
        """A setting as plain data. Ren'Py turns the lists and dictionaries that a game's `init python` block writes into its own
        subclasses (so that rollback can revert them), and the core's checks are exact (`type(x) is list`), so a setting is
        copied into plain lists and dictionaries at the one place it is read."""
        return plain(getattr(self.settings, name, default))

    def running(self):
        return self._running

    def _crashed(self, failure):
        """A capture bug: stop recording, delete the spool files, keep what was already written, say it once. Never raises."""
        problem = {"code": "exporter.internal_error", "error": type(failure).__name__}
        try:
            with self._lock:
                self._listening = False
            self._running = False
            for capture in (self._audio, self._stability):
                if capture is not None:
                    try:
                        capture.session.fail(problem)
                        capture._discard_spools()
                    except Exception:  # noqa: BLE001
                        pass
            self._audio = None
            self._stability = None
            self.last = {"state": "failed", "files": [], "ignored": 0, "notes": [dict(problem, count=1)]}
            self.host.log(messages.text(problem))
        except Exception:  # noqa: BLE001
            pass
        return [problem]

    # ------------------------------------------------------------------------------------------ start

    def start(self, out="", kinds=None, session="", max_segments=0):
        """Starts a capture; returns the problems (none when it runs), after saying each one in the log. A second call while
        one runs is refused and changes nothing."""
        if self._running:
            return [{"code": "exporter.capture_already_running"}]
        try:
            problems = self._begin(out, kinds, session, max_segments)
            for problem in problems:
                self.host.log(messages.text(problem))
        except Exception as failure:  # noqa: BLE001 - a start that crashes is a refused start, never an exception in the game
            return self._crashed(failure)
        return problems

    def _begin(self, out, kinds, session, max_segments):
        developer = bool(self.host.developer())
        release = self._get("release_capture", False) is True  # only the boolean: the string "false" and 1 do not open a release build
        problems = guard.decide(True, developer, release)
        if problems:
            return problems
        kinds = plain(kinds)  # a list written in a script arrives as Ren'Py's RevertableList; a string stays a string
        if kinds and not guard.valid_kinds(kinds):
            return [guard.kinds_problem(kinds)]
        chosen = self._kinds(kinds)
        if not chosen:
            return [{"code": "exporter.config_invalid", "key": "kinds"}]
        explicit = out or self._get("out_dir", "")
        found = guard.out_folder(explicit, developer, self.host.basedir())
        if found["problems"]:
            return found["problems"]
        folder = found["folder"]
        game = self.host.gamedir()
        if guard.inside(folder, game):
            return [{"code": "exporter.destination_refused", "destination": folder}]
        created = False
        if not explicit:
            created = not os.path.isdir(folder)
            try:
                os.makedirs(folder, exist_ok=True)
            except OSError as failure:
                return [{"code": "exporter.destination_missing", "folder": folder, "error": failure.errno or 0}]
        base = {"requested": True, "developer": developer, "release_capture": release,
                "folder": folder, "game_dir": game, "stem": session or self._get("session", "") or STEM,
                "signature": exporter.signature(), "name": self._get("name", ""), "build": self._get("build", ""),
                "engine": self._get("engine", "") or self.host.engine()}
        limit = max_segments or self._get("max_segments", 0)
        if limit:
            base["max_segments"] = limit
        try:
            problems = self._start_captures(base, chosen)
        except Exception:
            self._abandon(folder, created)  # a bug in a setup step: nothing the start made stays, then the guard says it
            raise
        if problems:
            self._abandon(folder, created)
        return problems

    def _abandon(self, folder, created):
        """A start that did not complete: the spool files of the captures it began are deleted, and the folder it made is removed
        (`rmdir` only removes an empty one). Never raises."""
        for capture in (self._audio, self._stability):
            if capture is not None:
                try:
                    capture._discard_spools()
                except Exception:  # noqa: BLE001
                    pass
        self._audio = None
        self._stability = None
        if created:
            try:
                os.rmdir(folder)
            except OSError:
                pass

    def _start_captures(self, base, chosen):
        self._clock = Clock(self.host.monotonic_ns)
        self._queue = []
        self._dropped = 0
        self._fed = {}
        self._audio = None
        self._stability = None
        later = True
        if "audio" in chosen:
            self._audio = audio_capture.AudioCapture()  # held as soon as it exists, so a failure below can clean it up
            problems = self._audio.start(self._audio_config(base))
            if problems:
                return problems
            later = False
        if "stability" in chosen:
            self._stability = stability_capture.StabilityCapture()
            problems = self._stability_config(base, later)
            if not problems:
                problems = self._stability.start(self._stability_dict)
            if problems:
                return problems
        with self._lock:
            self._listening = self._audio is not None
        self._running = True
        self.sessions += 1
        return []

    def _kinds(self, kinds):
        """The captures to run: the ones asked for, else every one whose settings are declared."""
        if kinds:
            return list(kinds)
        settings = self.settings
        found = []
        if self._get("cues", []):
            found.append("audio")
        found.append("stability")
        return found

    def _audio_config(self, base):
        settings = self.settings
        config = dict(base)
        config.update({"cues": self._get("cues", []), "visuals": self._get("visuals", []),
                       "files": self._get("files", {}), "prefixes": self._get("prefixes", {}),
                       "window_ms": self._get("window_ms", audio_capture.DEFAULT_WINDOW_MS)})
        return config

    def _stability_config(self, base, first):
        """Builds `self._stability_dict` and the readers; returns the problems. `first` is whether no capture of this start
        has run before (so the stale spool files of the folder are deleted now, and only once)."""
        settings = self.settings
        declared = self._get("counters", [])
        explicit = len(declared) > 0
        parsed = counters.parse(declared if explicit else DEFAULT_COUNTERS)
        if not parsed["ok"]:
            return parsed["problems"]
        resources = []
        readers = []
        for i in range(len(parsed["resources"])):
            resource = parsed["resources"][i]
            source = parsed["sources"][i]
            reader = self._reader(resource["id"], source, parsed["callables"][i])
            if source in counters.PLATFORM and self._resident() < 0:
                if explicit:
                    return [{"code": "exporter.source_unavailable", "id": resource["id"], "source": source}]
                continue
            resources.append(resource)
            readers.append(reader)
        self._readers = readers
        self._ids = [resource["id"] for resource in resources]
        config = dict(base)
        config.update({"resources": resources, "interval_ms": self._get("interval_ms", stability_capture.DEFAULT_INTERVAL_MS),
                       "discard_stale": first})
        warmup = self._get("warmup_ms", None)
        if warmup is not None:
            config["warmup_ms"] = warmup
        self._stability_dict = config
        return []

    def _resident(self):
        return memory.resident_bytes(self.host.read_statm(), self.host.page_size())

    def _reader(self, identity, source, function):
        """The function that gives one counter's value now, None when it has none yet (never fed, or a callable that failed)."""
        if source == "memory_resident":
            return self._resident
        if source == "object_count":
            return self.host.object_count
        if function is not None:
            return function
        fed = self._fed
        return lambda: fed.get(identity)

    # ------------------------------------------------------------------------------------------ the audio thread

    def audio_file(self, name):
        """The engine's audio filename callback: the engine opens `name` for playing. Called on the audio thread. Records the
        time (the injected clock, taken here, so a delay of the drain does not change it) and the name under the lock, drops
        the record when the list is full, and returns the name unchanged. Never raises into the engine."""
        try:
            with self._lock:
                if self._listening:
                    if len(self._queue) >= getattr(self.settings, "queue_max", QUEUE_MAX):
                        self._dropped += 1
                    else:
                        self._queue.append((self._clock.micros(), audio_capture.EVENT_FILE, name, 0))
        except Exception:  # noqa: BLE001 - nothing may escape into the engine's audio thread
            pass
        return name

    def _drain(self):
        """The records the audio thread left, in the order appended; the dropped ones are counted. Main thread."""
        with self._lock:
            batch = self._queue
            self._queue = []
            dropped = self._dropped
            self._dropped = 0
        if dropped > 0 and self._audio is not None:
            self._audio.session.note("exporter.event_dropped", "reason", "queue_full", times=dropped)
        return batch

    # ------------------------------------------------------------------------------------------ the main thread

    @_guarded(False)
    def cue(self, id, direction=0):
        """The game reports a cue now, from `direction` (a sector 1 to 8, or 0). Drains the queue first, then records."""
        return self._event(audio_capture.EVENT_CUE, id, direction)

    @_guarded(False)
    def visual(self, id, direction=0):
        """The game reports a visual event now."""
        return self._event(audio_capture.EVENT_VISUAL, id, direction)

    def _event(self, kind, id, direction):
        if not self._running or self._audio is None:
            return False
        t = self._clock.micros()
        batch = self._drain()
        own = (t, kind, id, direction)
        batch.append(own)
        for event, written in self._audio.feed_each(batch):
            if event is own:
                return written
        return False

    @_guarded(None)
    def counter(self, id, value):
        """The game feeds a counter it declared without a callable; read at the next sample."""
        if self._running and type(id) is str and id in self._ids:
            self._fed[id] = value

    @_guarded(None)
    def periodic(self):
        """The engine's periodic callback (main thread, only while an interaction runs): drain the audio list, then sample
        the counters when one interval has passed."""
        if not self._running:
            return
        if self._audio is not None:
            batch = self._drain()
            if batch:
                self._audio.feed(batch)
        if self._stability is not None:
            t = self._clock.millis()
            if self._stability.tick_due(t):
                for index in range(len(self._readers)):
                    value = self._read(self._readers[index])
                    if value is not None:
                        self._stability.sample(index, t, value)

    @staticmethod
    def _read(reader):
        try:
            return reader()
        except Exception:  # noqa: BLE001 - a developer's callable that fails gives no sample, never a crash of the game
            return None

    # ------------------------------------------------------------------------------------------ stop

    def stop(self):
        """Ends the capture: sets the closed flag under the lock, drains the audio list, then finalises the files (best
        effort). Safe to call twice, when nothing runs and from the quit callback. Returns the summary; a bug below it gives the
        failed summary, never an exception."""
        try:
            return self._stop()
        except Exception as failure:  # noqa: BLE001 - the quit callback must never raise
            self._crashed(failure)
            return self.last

    def _stop(self):
        if not self._running:
            return self.last
        with self._lock:
            self._listening = False
        self._running = False
        files = []
        notes = []
        ignored = 0
        state = "stopped"
        if self._audio is not None:
            batch = self._drain()
            self._audio.feed(batch)
        for capture in (self._audio, self._stability):
            if capture is None:
                continue
            summary = capture.stop()
            files += summary["files"]
            notes += summary["notes"]
            ignored += summary["ignored"]
            if _RANK.get(summary["state"], 1) > _RANK[state]:
                state = summary["state"]  # failed wins over exhausted, which wins over stopped
        self._audio = None
        self._stability = None
        self.last = {"state": state, "files": files, "ignored": ignored, "notes": notes}
        for note in notes:
            self.host.log(messages.text(note))
        return self.last

    # ------------------------------------------------------------------------------------------ the command

    @_guarded(False)
    def command(self, values):
        """The `shipcheck_capture` command's arguments (the option names of `guard` to the text given, or None). A wrong
        argument starts nothing. True lets the game start normally with the capture running; False ends the run."""
        parsed = guard.parse_switch(values)
        if parsed["problems"]:
            for problem in parsed["problems"]:
                self.host.log(messages.text(problem))
            return False
        if self._running:
            self.stop()  # an `auto_start` session is running: the explicit command wins, the first session is finalised cleanly
        return len(self.start(parsed["folder"], parsed["kinds"], parsed["stem"], parsed["max_segments"])) == 0

    @_guarded(False)
    def auto_start(self):
        """Starts a capture when the setting `auto_start` is on and the build is a developer build, once (a reload that runs
        the init blocks again does not start a second one). Returns whether it started."""
        if not self._get("auto_start", False) or not self.host.developer() or self._running:
            return False
        return len(self.start()) == 0


def install(host, settings):
    """The one runtime of the process; a second call (the init blocks run again after a reload) returns it unchanged."""
    global instance
    if instance is None:
        instance = Runtime(host, settings)
    return instance


def _missing():
    return [{"code": "exporter.config_invalid", "key": "host"}]


def start(out="", kinds=None, session="", max_segments=0):
    return instance.start(out, kinds, session, max_segments) if instance is not None else _missing()


def stop():
    return instance.stop() if instance is not None else {"state": "idle", "files": [], "ignored": 0, "notes": []}


def cue(id, direction=0):
    return instance.cue(id, direction) if instance is not None else False


def visual(id, direction=0):
    return instance.visual(id, direction) if instance is not None else False


def counter(id, value):
    if instance is not None:
        instance.counter(id, value)


def running():
    return instance is not None and instance.running()
