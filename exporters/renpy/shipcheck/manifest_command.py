"""The `shipcheck_manifest` command (docs/exporters.md 14.2, EX-50): the manifest of a folder that `launcher distribute <project>
--format directory` wrote. It runs after the build, by the developer's CI, with no build hook (none was found in the engine); it
walks and hashes the folder with the core's builder and writes `shipcheck.manifest.json` into it, never over a file that exists.
The rules (`group`, `critical`, `required`), `list`, `ignore`, `unexpected_report` and `references` are the game's settings
(`shipcheck.settings.manifest`, the members of the builder's config but `root`), and the build labels too.

It imports no engine module: the facts come in through a `host`, so a test drives it with a fake. Nothing of the folder is
executed, only read as bytes. The folder must be absolute, free of control characters and `..` segments, and never the game folder
or below it (the distribution is a separate folder; the project's own `game/` is packed, not written to)."""

from . import runtime
from .core import check
from .core import messages
from .core import sink
from .core.build import builder
from .core.capture import guard

FOLDER = "--folder"


def run(host, settings, values):
    """Builds and writes the manifest. `values` is the option names to the text given (or None). Returns
    {"ok", "path", "problems", "notes", "summary"} and has said every problem and note in the host's log; never raises."""
    try:
        return _run(host, settings, values)
    except Exception as failure:  # noqa: BLE001 - a bug is a failed command with its code, never a traceback in the CI log
        problem = {"code": "exporter.internal_error", "error": type(failure).__name__}
        _say(host, [problem])
        return {"ok": False, "path": "", "problems": [problem], "notes": [], "summary": {}}


def _say(host, items):
    for item in items:
        try:
            host.log(messages.text(item))
        except Exception:  # noqa: BLE001
            pass


def _refused(host, problems):
    _say(host, problems)
    return {"ok": False, "path": "", "problems": problems, "notes": [], "summary": {}}


def _run(host, settings, values):
    folder = values.get(FOLDER)
    if folder is None or folder == "" or not sink.is_native_absolute(folder) or not _plain(folder):
        return _refused(host, [{"code": "exporter.switch_invalid", "argument": (FOLDER + "=" + (folder or ""))[:guard.ARGUMENT_MAX]}])
    if guard.inside(folder, host.gamedir()):
        return _refused(host, [{"code": "exporter.destination_in_game", "destination": folder}])
    declared = runtime.plain(getattr(settings, "manifest", {}))
    if type(declared) is not dict or "root" in declared:
        return _refused(host, [{"code": "exporter.config_invalid", "key": "manifest"}])
    config = dict(declared)
    config["root"] = folder
    built = builder.write(config)
    problems = built["problems"]
    _say(host, problems)
    _say(host, built["notes"])
    if built["ok"]:
        # E32 (R4): a successful run said nothing, so a CI log could not tell it from a command that never ran
        summary = built["summary"]
        _say(host, [{"code": "exporter.manifest_written", "name": built["path"].replace("\\", "/").split("/")[-1], "folder": folder,
                     "listed": summary["listed"], "walked": summary["walked"], "bytes": summary["bytes"]}])
    return {"ok": built["ok"], "path": built["path"], "problems": problems, "notes": built["notes"], "summary": built["summary"]}


def _plain(folder):
    """No control character and no `..` segment: a folder the developer names is taken as it is, never normalised away."""
    return check.printable(folder) and ".." not in folder.replace("\\", "/").split("/")
