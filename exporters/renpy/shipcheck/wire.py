"""Wires the runtime to the engine's hooks (docs/exporters.md 14.5). `seam.rpy` calls `install` once from an `init` block; the
engine's `config` and `renpy` objects come in as arguments, so this module imports no engine module and a test hands it fakes.
Everything here is safe to run twice: a reload of the script (Shift+R) runs the init blocks again with the configuration
restored, and the runtime itself survives in `shipcheck.runtime`."""

from . import engine as engine_module
from . import host as host_module
from . import manifest_command
from . import runtime as runtime_module
from . import settings as settings_module
from . import ui as ui_module


def chain(runtime, previous):
    """The audio filename callback: a callback the game set before runs first and its answer is the name reported. It runs on
    the engine's audio thread and returns the name unchanged."""
    def callback(filename):
        if previous is not None:
            filename = previous(filename)
        return runtime.audio_file(filename)

    callback.shipcheck = True
    return callback


def command(runtime, renpy):
    """The function of `shipcheck_capture`: a wrong argument starts nothing; true lets the game start normally with the
    capture running (the true path of `register_command`)."""
    def run():
        parser = renpy.arguments.ArgumentParser(description="Starts a ShipCheck capture, then the game.")
        parser.add_argument("--out", default=None, help="The absolute folder the files go into.")
        parser.add_argument("--kinds", default=None, help="Comma separated: audio, stability.")
        parser.add_argument("--session", default=None, help="The file stem of the session.")
        parser.add_argument("--max-segments", dest="max_segments", default=None, help="The most files per capture.")
        args = parser.parse_args()
        return runtime.command({"--out": args.out, "--kinds": args.kinds, "--session": args.session, "--max-segments": args.max_segments})

    return run


def manifest(host, settings, renpy):
    """The function of `shipcheck_manifest`: writes the manifest of `--folder` and ends the run (false), with the exit status 0
    when it was written and 1 when it was refused, so the developer's CI sees the failure (`SystemExit` carried the status in
    the engine: measured in E29)."""
    def run():
        parser = renpy.arguments.ArgumentParser(description="Writes the ShipCheck build manifest of a folder made by `launcher distribute`.")
        parser.add_argument("--folder", default=None, help="The absolute folder of the built game; the manifest is written into it.")
        args = parser.parse_args()
        result = manifest_command.run(host, settings, {manifest_command.FOLDER: args.folder})
        if not result["ok"]:
            raise SystemExit(1)
        return False

    return run


def install(config, renpy, settings=settings_module):
    host = host_module.EngineHost(config, renpy.version_only)
    runtime = runtime_module.install(host, settings)
    export = ui_module.install(host, settings, engine_module.Engine(renpy, config))
    if export.periodic not in config.periodic_callbacks:
        config.periodic_callbacks.append(export.periodic)
    if not getattr(config.audio_filename_callback, "shipcheck", False):
        config.audio_filename_callback = chain(runtime, config.audio_filename_callback)
    if runtime.periodic not in config.periodic_callbacks:
        config.periodic_callbacks.append(runtime.periodic)
    if runtime.stop not in config.quit_callbacks:
        config.quit_callbacks.append(runtime.stop)
    renpy.arguments.register_command("shipcheck_capture", command(runtime, renpy), uses_display=True)
    renpy.arguments.register_command("shipcheck_manifest", manifest(host, settings, renpy), uses_display=False)
    runtime.auto_start()
    return runtime
