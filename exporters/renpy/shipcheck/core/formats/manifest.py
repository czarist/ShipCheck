"""Build manifest, `docs/manifest.md` section 3: validator and canonical writer. The manifest is the one format whose 8.2
sample is compared as parsed content, not as bytes (docs/exporters.md 4.4).

Model: `build` {`name`, `version`, `platform`} (optional), `unexpected` {`report`, `ignore`} (optional),
`files` [{`path`, `size`, `sha256`, `required`, `critical`, `group`, `references`}]."""

from .. import check
from .. import problems as problems_module
from .. import text

FORMAT = "shipcheck.manifest"
NAME = "shipcheck.manifest.json"
GROUP = r"^[a-z][a-z0-9_]{0,39}\Z"
PLATFORM = r"^[a-z0-9][a-z0-9_.-]{0,39}\Z"
SHA256 = r"^[0-9a-f]{64}\Z"
MAX_FILES = 100000
MAX_REFERENCES = 1000
MAX_ALL_REFERENCES = 500000
MAX_GROUPS = 64
MAX_IGNORE = 1000
MAX_PATH = 1024
VERSION_MAX = 64
TOP = ["format", "formatVersion", "x-exporter", "build", "unexpected", "files"]
FILE = ["path", "size", "sha256", "group", "critical", "required", "references"]


def validate(model, prefix=0):
    """`prefix` is the length, in code points, of the folders above the build root in the input that ShipCheck will read
    (docs/manifest.md 3.6: `prefix + path` is at most 1024); 0 when the manifest is at the top."""
    report = problems_module.Problems()
    if type(model) is not dict:
        report.add("wrong_type", "")
        return report.items
    check.header(report, model, FORMAT)
    check.object(report, model, "", TOP, ["files"])
    if not check.present(model, ["files"]):
        return report.items
    if "build" in model:
        _build(report, model["build"])
    if "unexpected" in model:
        _unexpected(report, model["unexpected"], prefix)
    files = model.get("files")
    if not check.array(report, files, "/files", 0, MAX_FILES):
        return report.items
    paths = {}
    groups = {}
    references = 0
    for f in range(len(files)):
        if report.full:
            break
        at = "/files/" + str(f)
        file = files[f]
        if not check.object(report, file, at, FILE, ["path"]):
            continue
        if path(report, file["path"], at + "/path", prefix):
            if file["path"] == NAME:
                report.add("invalid_value", at + "/path")
            check.unique(report, paths, file["path"], at + "/path", "duplicate_path")
        _members(report, file, at, groups)
        if "references" in file:
            references = _references(report, file["references"], at + "/references", prefix, references)
    return report.items


def _build(report, build):
    if not check.object(report, build, "/build", ["name", "version", "platform"], []):
        return
    if "name" in build:
        check.label(report, build["name"], "/build/name", check.LABEL_MAX)
    if "version" in build:
        check.label(report, build["version"], "/build/version", VERSION_MAX)
    if "platform" in build:
        check.token(report, build["platform"], "/build/platform", PLATFORM)


def _unexpected(report, unexpected, prefix):
    if not check.object(report, unexpected, "/unexpected", ["report", "ignore"], []):
        return
    if "report" in unexpected:
        check.boolean(report, unexpected["report"], "/unexpected/report")
    if "ignore" in unexpected and check.array(report, unexpected["ignore"], "/unexpected/ignore", 0, MAX_IGNORE):
        for i in range(len(unexpected["ignore"])):
            path(report, unexpected["ignore"][i], "/unexpected/ignore/" + str(i), prefix)


def _members(report, file, at, groups):
    if "size" in file:
        check.integer(report, file["size"], at + "/size", 0, check.MAX_SAFE)
    if "sha256" in file:
        check.token(report, file["sha256"], at + "/sha256", SHA256)
    for key in ["required", "critical"]:
        if key in file:
            check.boolean(report, file[key], at + "/" + key)
    if "group" not in file:
        name = "default"  # a file without a group is in `default` (docs/manifest.md 3.5), and that group counts
    elif check.token(report, file["group"], at + "/group", GROUP):
        name = file["group"]
    else:
        return
    if name not in groups:
        groups[name] = True
        if len(groups) == MAX_GROUPS + 1:
            report.add("too_many_items", at + ("/group" if "group" in file else ""))


def _references(report, references, pointer, prefix, total):
    """One `references` list: at most 1000, at most 500000 in the manifest, no path twice. Returns the total."""
    if not check.array(report, references, pointer, 0, MAX_REFERENCES):
        return total
    if total + len(references) > MAX_ALL_REFERENCES:
        report.add("too_many_items", pointer)
        return total + len(references)
    seen = {}
    for r in range(len(references)):
        at = pointer + "/" + str(r)
        if path(report, references[r], at, prefix):
            check.unique(report, seen, references[r], at, "duplicate_path")
    return total + len(references)


def path(report, value, pointer, prefix=0):
    """A normalized relative path (docs/manifest.md 3.6): `/` separators, no leading or trailing `/`, no empty, `.` or `..`
    segment, no backslash, no control character, `prefix + path` at most 1024 code points."""
    if type(value) is not str:
        report.add("wrong_type", pointer)
        return False
    if not normalized(value) or prefix + len(value) > MAX_PATH:
        report.add("invalid_path", pointer)
        return False
    return True


def normalized(value):
    if value == "" or "\\" in value or not check.printable(value):
        return False
    for segment in value.split("/"):
        if segment == "" or segment == "." or segment == "..":
            return False
    return True


def write(model):
    """The canonical text of a valid model: the layout of docs/manifest.md 8.2 (two-space indent, one file per line)."""
    out = ["{\n  \"format\": \"" + FORMAT + "\",\n  \"formatVersion\": 1,\n"]
    if check.EXPORTER_MEMBER in model:
        out.append("  \"x-exporter\": " + text.quote(model[check.EXPORTER_MEMBER]) + ",\n")
    if "build" in model and model["build"]:
        out.append("  \"build\": " + text.spaced(model["build"], ["name", "version", "platform"]) + ",\n")
    if "unexpected" in model and model["unexpected"]:
        raw = {}
        if "ignore" in model["unexpected"]:
            raw = {"ignore": text.strings(model["unexpected"]["ignore"])}
        out.append("  \"unexpected\": " + text.spaced(model["unexpected"], ["report", "ignore"], raw) + ",\n")
    lines = []
    for file in model["files"]:
        raw = {}
        if "references" in file:
            raw = {"references": text.strings(file["references"])}
        lines.append("    " + text.spaced(file, FILE, raw))
    out.append("  \"files\": [\n" + text.block(lines) + "  ]\n}\n")
    return text.to_bytes("".join(out))
