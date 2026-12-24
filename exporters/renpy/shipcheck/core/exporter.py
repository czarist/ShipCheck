"""The engine-free entry of the core (docs/exporters.md 4.1): model -> validator -> canonical writer -> file sink. A model that
fails is never written; nothing is written whole that breaks a limit. Results are {"ok", "bytes" or "path", "problems"}; a
problem is {"code", ...its parameters}."""

from . import formats
from . import problems as problems_module
from . import sink
from . import version


def signature():
    """The one top-level `x-exporter` label an exporter may write (docs/exporters.md 3): `shipcheck-renpy <VERSION>`."""
    return "shipcheck-renpy " + version.VERSION


def encode(id, model):
    """The bytes of `model` in the format `id`, or the problems that stop it."""
    format = formats.script(id)
    if format is None:
        return {"ok": False, "bytes": b"", "problems": [{"code": "exporter.format_unknown", "format": id}]}
    problems = format.validate(model)
    if problems:
        return {"ok": False, "bytes": b"", "problems": problems}
    data = format.write(model)
    if len(data) > sink.MAX_BYTES:
        problems.append({"code": problems_module.CODE, "problem": "too_large", "pointer": ""})
        return {"ok": False, "bytes": b"", "problems": problems}
    return {"ok": True, "bytes": data, "problems": problems}


def write(id, model, folder, stem=""):
    """Encodes `model` and writes it into `folder` (absolute): the manifest as `shipcheck.manifest.json`, every other format
    as the next free `<stem>-<nnn><suffix>`."""
    encoded = encode(id, model)
    if not encoded["ok"]:
        return {"ok": False, "path": "", "problems": encoded["problems"]}
    if id == "manifest":
        return sink.write_fixed(folder, formats.Manifest.NAME, encoded["bytes"])
    return sink.write_series(folder, stem, formats.suffix(id), encoded["bytes"])


def stage(id, model, folder, stem=""):
    """The first half of `write`: the temporary file is written and checked, nothing is published. {"ok", "problems", "name", "temp", "final"};
    `sink.publish` or `sink.discard` finishes it."""
    encoded = encode(id, model)
    if not encoded["ok"]:
        return {"ok": False, "problems": encoded["problems"], "name": "", "temp": "", "final": ""}
    if id == "manifest":
        return sink.stage_fixed(folder, formats.Manifest.NAME, encoded["bytes"])
    return sink.stage_series(folder, stem, formats.suffix(id), encoded["bytes"])
