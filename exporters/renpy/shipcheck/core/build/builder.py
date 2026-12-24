"""The build manifest exporter (docs/exporters.md 3.1, docs/manifest.md): walks an exported build folder, hashes every file it
lists, checks the references the developer declared against that folder, and writes `shipcheck.manifest.json` into it through
the validator, writer and sink. Plain data in, plain data out: no engine state, so a command and the tests call it.

Config (every member optional but `root`):
  root               the absolute build folder (the manifest is written there)
  build              {name, version, platform}: labels, cleaned and cut; a `platform` outside its grammar is left out
  rules              [{match, group, critical, required}]: path patterns (core/build/pattern.py), in order; the last rule
                     that matches a file sets each of its members; the defaults are the format's
  list               [pattern]: list only the files these match (a subset is a valid manifest, and the only way to list a
                     build of more than 100000 files); `unexpected_report` must stay off then
  ignore             [path]: files and folders that are not listed and that `unexpected.report` never reports
  unexpected_report  bool, default False (docs/manifest.md 3.4)
  references         [{match, paths}]: the files each match refers to; every path must exist in the build
  signature          the `x-exporter` label ("" for none; default `shipcheck-renpy <VERSION>`)
  max_files, chunk   test hooks: a lower file limit, a smaller read chunk for the SHA-256

Result: {"ok", "model", "problems", "notes", "summary"}; `write` adds "path". A problem is {"code", ...}."""

import os

from .. import check
from .. import exporter
from .. import hash as hashing
from .. import problems as problems_module
from ..formats import manifest
from . import notes as notes_module
from . import pattern
from . import walk
from .. import sink

KEYS = ["root", "build", "rules", "list", "ignore", "unexpected_report", "references", "signature", "max_files", "chunk"]
RULE = ["match", "group", "critical", "required"]
REFERENCE = ["match", "paths"]
LABELS = ["name", "version", "platform"]
MAX_ENTRIES = 1000
DEFAULT_GROUP = "default"


def build(config):
    """Builds the model of the manifest of the folder `config["root"]`, or says why not. Nothing is written."""
    notes = notes_module.Notes()
    bad = _check(config)
    if bad is not None:
        return _failed([{"code": "exporter.config_invalid", "key": bad}], notes)
    root = config["root"]
    if not os.path.isdir(root):
        return _failed([{"code": "exporter.build_folder_missing", "folder": root}], notes)
    rules = config.get("rules", [])
    references = config.get("references", [])
    targets = {}
    for rule in references:
        for target in rule["paths"]:
            targets[target] = False
    listed = config.get("list", [])
    found = walk.run(root, config.get("ignore", []), listed, targets, config.get("max_files", manifest.MAX_FILES), notes)
    if not found["ok"]:
        return _failed(found["problems"], notes)
    for i in range(len(listed)):
        if not found["hits"][i]:
            notes.note("exporter.pattern_unmatched", "pattern", listed[i])
    paths = found["paths"]
    files = _entries(paths, rules, notes)
    linked = _references(paths, files, references, notes)
    if linked:
        return _failed([linked], notes)
    missing = _missing(paths, files, found["found"])
    if missing:
        return _failed([missing], notes)
    unreadable = _hash(root, paths, files, config.get("chunk", hashing.CHUNK))
    if unreadable:
        return _failed([unreadable], notes)
    model = _model(config, files, notes)
    problems = manifest.validate(model)
    if problems:
        return _failed(problems, notes)
    total = 0
    for file in files:
        total += file["size"]
    summary = {"walked": found["walked"], "listed": len(files), "ignored": found["ignored"], "unlisted": found["unlisted"], "bytes": total}
    return {"ok": True, "model": model, "problems": [], "notes": notes.all(), "summary": summary}


def write(config):
    """`build`, then the writer and sink: `shipcheck.manifest.json` in the build folder, never overwritten."""
    built = build(config)
    if not built["ok"]:
        built["path"] = ""
        return built
    written = exporter.write("manifest", built["model"], config["root"])
    built["ok"] = written["ok"]
    built["path"] = written["path"]
    built["problems"] = written["problems"]
    return built


def _failed(problems, notes):
    return {"ok": False, "model": {}, "problems": problems, "notes": notes.all(), "summary": {}}


def _check(config):
    """The first member of the config that is wrong (it can be the empty string), `None` when it is right."""
    for key in config.keys():
        if key not in KEYS:
            return _name(key)
    if type(config.get("root")) is not str or not sink.is_native_absolute(config["root"]):
        return "root"
    for key in ["build", "signature", "max_files", "chunk", "unexpected_report"]:
        if key in config and not _typed(key, config[key]):
            return key
    for key in ["rules", "list", "ignore", "references"]:
        if key in config and (type(config[key]) is not list or len(config[key]) > MAX_ENTRIES):
            return key
    for rule in config.get("rules", []):
        if not _rule(rule):
            return "rules"
    for entry in config.get("list", []):
        if not pattern.valid(entry):
            return "list"
    for base in config.get("ignore", []):
        if not _path(base):
            return "ignore"
    if config.get("unexpected_report", False) and config.get("list", []):
        return "unexpected_report"
    for rule in config.get("references", []):
        if not _reference(rule):
            return "references"
    return None


def _name(key):
    try:
        return str(key)
    except ValueError:  # an integer too long to write
        return ""


def _typed(key, value):
    if key == "build":
        return type(value) is dict and _labels(value)
    if key == "signature":
        return type(value) is str and check.printable(value)
    if key == "unexpected_report":
        return type(value) is bool
    return type(value) is int and value >= 1 and (key != "max_files" or value <= manifest.MAX_FILES)


def _labels(labels):
    for key in labels.keys():
        if key not in LABELS or type(labels[key]) is not str:
            return False
    return True


def _path(value):
    """A normalised relative path of the settings (docs/manifest.md 3.6)."""
    return type(value) is str and manifest.normalized(value) and len(value) <= manifest.MAX_PATH


def _rule(rule):
    """A rule: a dict of the allowed members, a valid `match` pattern, a group in its grammar, booleans."""
    if not _members(rule, RULE):
        return False
    if "group" in rule and (type(rule["group"]) is not str or not check.matches(manifest.GROUP, rule["group"])):
        return False
    for flag in ["critical", "required"]:
        if flag in rule and type(rule[flag]) is not bool:
            return False
    return True


def _reference(rule):
    if not _members(rule, REFERENCE):
        return False
    paths = rule.get("paths")
    if type(paths) is not list or not paths or len(paths) > MAX_ENTRIES:
        return False
    for target in paths:
        if not _path(target):
            return False
    return True


def _members(rule, allowed):
    """A dict of the allowed members only, with a valid `match` pattern."""
    if type(rule) is not dict:
        return False
    for key in rule.keys():
        if key not in allowed:
            return False
    return pattern.valid(rule.get("match"))


def _entries(paths, rules, notes):
    """One entry per listed path, with the members the rules gave it (the last matching rule wins each)."""
    used = [False] * len(rules)
    files = []
    for path in paths:
        file = {"path": path}
        for i in range(len(rules)):
            if not pattern.matches(rules[i]["match"], path):
                continue
            used[i] = True
            for key in ["group", "critical", "required"]:
                if key in rules[i]:
                    file[key] = rules[i][key]
        files.append(file)
    for i in range(len(rules)):
        if not used[i]:
            notes.note("exporter.pattern_unmatched", "pattern", rules[i]["match"])
    return files


def _references(paths, files, references, notes):
    """Adds the declared references to the files they match. Returns {} or the problem of a manifest that would hold more
    references than the format allows (stopped before the memory is spent, not after)."""
    total = 0
    used = [False] * len(references)
    for at in range(len(files)):
        for i in range(len(references)):
            if not pattern.matches(references[i]["match"], paths[at]):
                continue
            used[i] = True
            total += len(references[i]["paths"])
            if total > manifest.MAX_ALL_REFERENCES:
                return {"code": problems_module.CODE, "problem": "too_many_items", "pointer": "/files/" + str(at) + "/references"}
            if "references" not in files[at]:
                files[at]["references"] = []
            files[at]["references"].extend(references[i]["paths"])
    for i in range(len(references)):
        if not used[i]:
            notes.note("exporter.pattern_unmatched", "pattern", references[i]["match"])
    return {}


def _missing(paths, files, found):
    """The first reference whose target is in neither the walked build folder nor the manifest's own path, with the number of
    such references; {} when every one exists. The check is against the folder, never against the list of listed files
    (docs/manifest.md 3.5)."""
    first = {}
    count = 0
    for at in range(len(files)):
        for target in files[at].get("references", []):
            if target == manifest.NAME or target in found:
                continue
            count += 1
            if not first:
                first = {"code": "exporter.reference_missing", "file": paths[at], "target": target, "count": 0}
    if first:
        first["count"] = count
    return first


def _hash(root, paths, files, chunk):
    """Size and SHA-256 of every listed file, streamed. Returns {} or the problem of the first unreadable one."""
    for at in range(len(files)):
        digest = hashing.file_sha256(sink.join(root, paths[at]), chunk)
        if not digest["ok"]:
            return {"code": "exporter.file_unreadable", "path": paths[at]}
        files[at]["size"] = digest["size"]
        files[at]["sha256"] = digest["sha256"]
        _defaults(files[at])
    return {}


def _defaults(file):
    """The members the format has a default for are left out when they equal it."""
    if file.get("group", DEFAULT_GROUP) == DEFAULT_GROUP:
        file.pop("group", None)
    if file.get("critical", False) is False:
        file.pop("critical", None)
    if file.get("required", True) is True:
        file.pop("required", None)


def _model(config, files, notes):
    model = {"files": files}
    signature = config.get("signature", exporter.signature())
    if signature != "":
        model[check.EXPORTER_MEMBER] = signature
    labels = _build(config.get("build", {}), notes)
    if labels:
        model["build"] = labels
    ignore = config.get("ignore", [])
    if config.get("unexpected_report", False) or ignore:
        model["unexpected"] = {"report": config.get("unexpected_report", False)}
        if ignore:
            model["unexpected"]["ignore"] = ignore
    return model


def _build(labels, notes):
    """The labels of `build`: control characters removed and cut to the member's own length (a label may be altered where an
    id may not), an empty one left out; a platform outside its grammar left out, and said."""
    result = {}
    name = check.clean_label(labels.get("name", ""), check.LABEL_MAX)
    if name != "":
        result["name"] = name
    version = check.clean_label(labels.get("version", ""), manifest.VERSION_MAX)
    if version != "":
        result["version"] = version
    platform = labels.get("platform", "")
    if platform != "":
        if check.matches(manifest.PLATFORM, platform):
            result["platform"] = platform
        else:
            notes.note("exporter.platform_omitted", "platform", platform[:64])
    return result
