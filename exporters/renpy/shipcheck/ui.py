"""The UI export of the seam (docs/exporters.md 14.6, EX-49): the declared screens of the game are shown one at a time, rendered at
the game's virtual size, walked into plain node records and handed to the core's contrast and layout builders; the files go into the output
folder, never inside `game/`. The game's own tables (settings `ui_screens`, `ui_marks`, `ui_classes`, `ui_backdrop`) say what to
show and what the engine cannot know; nothing is guessed, nothing is read from a pixel, and a table is validated, never executed.

It imports no engine module: the engine's calls come in through an `engine` object (shipcheck/engine.py) and the host's facts
through a `host` (shipcheck/host.py), so a test drives it with fakes. `run` is the one entry point the testcase calls, and no
failure below it escapes: a bug becomes `exporter.internal_error` in the log and a failed result, never an exception in the game.

Both exports are made from the same walk at the game's virtual size (`config.screen_width` by `config.screen_height`): a real window never
lays out at another size, and no hypothetical size is offered to `render` (EX-53). Another size is another run of the testcase, with the
values set at init. The two files are validated and encoded before either is written."""

import os

from . import uiwalk
from . import watchdog
from .core import messages
from .core.capture import guard
from .core.ui import contrast_export
from .core.ui import contrast_screen
from .core.ui import layout_screen
from .core.ui import marks as marks_module
from .runtime import plain

instance = None

# The default and the most seconds of `ui_screen_timeout`: showing and reading a screen has the limit once, hiding it has it again. The
# testcase of ui.rpy has 120 s for all the screens together: the maximum, with the grace of the stuck message, fits in them once (showing
# the first screen), so later long limits can end at Ren'Py's own.
SCREEN_TIMEOUT_S = 20
MAX_SCREEN_TIMEOUT_S = 100


class UiExport:
    def __init__(self, host, settings, engine):
        self.host = host
        self.settings = settings
        self.engine = engine
        self.watch = watchdog.ScreenWatch(host.monotonic_ns)
        self.done = False
        self.last = {"state": "idle", "files": [], "problems": [], "notes": [], "summary": {}}

    def _get(self, name, default):
        return plain(getattr(self.settings, name, default))

    def periodic(self):
        """One of the engine's periodic callbacks (wire.py): ends a screen that is over its time limit."""
        self.watch.periodic()

    def finished(self):
        """Whether a run has ended."""
        return self.done

    def succeeded(self):
        """Whether the last run ended with the file written (the testcase asserts it: a refusal is a failed test)."""
        return self.done and self.last["state"] == "written"

    def run(self, settle):
        """Exports the contrast and the layout files of the declared screens. `settle` is called once after each screen is shown, so that one
        interaction passes (the testcase gives `renpy.pause`). Returns the result; the problems were also written to the log."""
        self.done = False
        try:
            self.last = self._run(settle)
        except Exception as failure:  # noqa: BLE001 - nothing may escape into the game, but the engine's own control flow is not a bug
            if self.engine.is_control(failure):
                # a quit, a jump or a restart that came out of an interaction: the engine's, so it goes on to the engine, and the run
                # is said to have ended without a file (never `exporter.internal_error`)
                self.last = {"state": "interrupted", "files": [], "problems": [], "notes": [], "summary": {}}
                self.done = True
                raise
            problem = {"code": "exporter.internal_error", "error": type(failure).__name__}
            self.last = {"state": "failed", "files": [], "problems": [problem], "notes": [], "summary": {}}
            self._say([problem])
        self.done = True
        return self.last

    def _say(self, items):
        for item in items:
            try:
                self.host.log(messages.text(item))
            except Exception:  # noqa: BLE001
                pass

    def _failed(self, problems, notes=None, summary=None):
        self._say(notes or [])  # what was left out comes first, so a refusal shows the elements behind it
        self._say(problems)
        return {"state": "failed", "files": [], "problems": problems, "notes": notes or [], "summary": summary or {}}

    def _run(self, settle):
        developer = bool(self.host.developer())
        release = self._get("release_capture", False) is True
        problems = guard.decide(True, developer, release)
        if problems:
            return self._failed(problems)
        config = self._config()
        bad = contrast_export.check_config(config)
        if bad != "":
            return self._failed([{"code": "exporter.config_invalid", "key": bad}])
        classes = marks_module.table(self._get("ui_classes", {}))
        if "problem" in classes:
            return self._failed([{"code": "exporter.config_invalid", "key": classes["problem"]}])
        declared = self._get("ui_marks", {})
        if not _marks_ok(declared):
            return self._failed([{"code": "exporter.config_invalid", "key": "ui_marks"}])
        explicit = self._get("out_dir", "")
        found = guard.out_folder(explicit, developer, self.host.basedir())
        if found["problems"]:
            return self._failed(found["problems"])
        folder = found["folder"]
        if guard.inside(folder, self.host.gamedir()):
            return self._failed([{"code": "exporter.destination_in_game", "destination": folder}])
        limit = self._get("ui_screen_timeout", SCREEN_TIMEOUT_S)
        if type(limit) is not int or not 1 <= limit <= MAX_SCREEN_TIMEOUT_S:
            return self._failed([{"code": "exporter.config_invalid", "key": "ui_screen_timeout"}])
        shots = []
        used = []
        timed_out = []
        size = self.engine.size()
        for index, screen in enumerate(config["screens"]):
            rest = ", ".join(later["id"] for later in config["screens"][index + 1:]) or "none"
            shown = self._shot(screen, size, settle, declared, limit, rest)
            if "timeout" in shown:
                self._say([shown["timeout"]])  # at once: a later screen may never give the main thread back
                timed_out.append(shown["timeout"])
                continue
            if "refused" in shown:
                failed = self._failed(shown["refused"])
                failed["problems"] = timed_out + failed["problems"]
                return failed
            shots.append({"screen": screen["id"], "nodes": shown["nodes"]})
            used.extend(shown["used"])
        if timed_out:  # already in the log; nothing is written, and the marks of a stopped screen cannot be matched
            return {"state": "failed", "files": [], "problems": timed_out, "notes": [], "summary": {}}
        unmatched = [{"code": "exporter.mark_invalid", "path": key, "key": "node"} for key in declared if key not in used]
        if unmatched:
            return self._failed(unmatched[0:20])
        contrast = contrast_export.contrast(config, shots, classes["table"])
        if not contrast["ok"]:
            return self._failed(contrast["problems"], contrast["notes"], {"contrast": contrast["summary"]})
        laid = contrast_export.layout(config, shots, list(size), classes["layout"])
        if not laid["ok"]:
            return self._failed(laid["problems"], contrast["notes"] + laid["notes"], {"contrast": contrast["summary"], "layout": laid["summary"]})
        # one result, so that the two exports are validated and encoded before either file is written
        built = {"ok": True, "files": contrast["files"] + laid["files"], "problems": [], "notes": contrast["notes"] + laid["notes"],
                 "summary": {"contrast": contrast["summary"], "layout": laid["summary"]}}
        created = False
        if not explicit:
            created = not os.path.isdir(folder)
            try:
                os.makedirs(folder, exist_ok=True)
            except OSError as failure:
                return self._failed([{"code": "exporter.destination_missing", "folder": folder, "error": failure.errno or 0}], built["notes"])
        written = contrast_export.write(built, folder)
        if not written["ok"] and created:
            try:
                os.rmdir(folder)
            except OSError:
                pass
        if not written["ok"]:
            return self._failed(written["problems"], written["notes"], written["summary"])
        self._say(written["notes"])
        return {"state": "written", "files": written["paths"], "problems": [], "notes": written["notes"], "summary": written["summary"]}

    def _config(self):
        config = {"screens": self._get("ui_screens", [])}
        for key, name in [("backdrop", "ui_backdrop"), ("safe_area", "ui_safe_area"), ("stem", "ui_stem"), ("name", "name"), ("build", "build")]:
            value = self._get(name, "")
            if value != "":
                config[key] = value
        if self._get("ui_strict", False) is True:
            config["strict"] = True
        config["engine"] = self._get("engine", "") or self.host.engine()
        return config

    def _shot(self, screen, size, settle, declared, limit, rest):
        """One declared screen shown, settled, rendered and walked, then hidden: each of the two, showing with the reading and hiding
        (the game's `on "hide"` runs there), within `limit` seconds. A screen is removed whatever happens; after anything went wrong it is
        removed at once, with no `on "hide"`, so that the next screen starts clean and the first problem is the one said."""
        walked = {}

        def show(own):
            own[0] = True  # the screen's own code runs: what it raises is the screen's
            self.engine.show(screen)
            settle()
            own[0] = False
            captured = self.engine.capture(screen, size[0], size[1])
            if captured is None:
                walked["problems"] = [{"code": "exporter.resource_unreadable", "path": screen["screen"]}]
            else:
                walked.update(uiwalk.walk(captured["root"], captured["render_type"], captured["widgets"], screen["id"], declared))

        def hide(own):
            own[0] = True
            self.engine.hide(screen)

        hidden = False
        try:
            failed = self._limited(screen["id"], limit, rest, show)
            if failed is None and not walked["problems"]:
                failed = self._limited(screen["id"], limit, rest, hide)
                hidden = failed is None
        finally:
            if not hidden:
                self.engine.hide(screen, immediately=True)
        if failed is not None:
            return failed
        if walked["problems"]:
            return {"refused": walked["problems"]}
        return walked

    def _limited(self, screen_id, limit, rest, step):
        """Runs `step` within `limit` seconds: None, or {"timeout": problem}, or {"refused": [problem]} for what the screen's code raised.
        `step` gets a one-item list and sets it while the screen's own code runs. The engine's control flow goes on to the engine."""
        problem = {"screen": screen_id, "limit": limit, "rest": rest}
        own = [False]
        expired = False
        try:
            try:
                self.watch.arm(limit, lambda: self._say([dict(problem, code="exporter.screen_stuck")]))
                step(own)
            finally:
                expired = self.watch.disarm()
        except watchdog.ScreenTimeout:
            expired = True
        except Exception as failure:  # noqa: BLE001 - looked at and sent on
            if self.engine.is_control(failure):
                self._say([{"code": "exporter.screen_left", "screen": screen_id, "error": type(failure).__name__, "rest": rest}])
                raise
            if not expired:
                if not own[0]:
                    raise
                return {"refused": [{"code": "exporter.screen_failed", "screen": screen_id, "error": type(failure).__name__, "rest": rest}]}
        return {"timeout": dict(problem, code="exporter.screen_timeout")} if expired else None


def _marks_ok(declared):
    """`ui_marks`: a dictionary of `<screen id>/<widget id or path>` to a dictionary of the marks that one of the two builders reads."""
    if type(declared) is not dict:
        return False
    for key in declared:
        entry = declared[key]
        if type(key) is not str or "/" not in key or type(entry) is not dict:
            return False
        for name in entry:
            if name not in contrast_screen.MARK_KEYS and name not in layout_screen.MARK_KEYS:  # a mark no builder reads is refused, not ignored
                return False
    return True


def install(host, settings, engine):
    """The one exporter of the process; a second call (the init blocks run again after a reload) returns it unchanged."""
    global instance
    if instance is None:
        instance = UiExport(host, settings, engine)
    return instance


def run(settle):
    """The call of the testcase: exports and returns the result; without an installed seam it answers `exporter.config_invalid`."""
    if instance is None:
        return {"state": "failed", "files": [], "problems": [{"code": "exporter.config_invalid", "key": "host"}], "notes": [], "summary": {}}
    return instance.run(settle)


def finished():
    return instance is not None and instance.finished()


def succeeded():
    return instance is not None and instance.succeeded()
