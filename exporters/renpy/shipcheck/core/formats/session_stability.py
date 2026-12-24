"""Session stability series, `docs/session-stability.md` section 2: validator and canonical writer.

Model: `session` {`name`, `engine`, `build`, `warmupMs`} (optional), `resources` [{`id`, `kind`, `unit`,
`maxGrowthPerMinute` (optional), `samples` [[t, v]]}], `t` in milliseconds."""

from .. import check
from .. import problems as problems_module
from .. import text

FORMAT = "shipcheck.session-stability"
SUFFIX = ".session-stability.json"
ID = r"^[a-z][a-z0-9_]{0,39}\Z"
# Each kind and the units it may have (2.5: `other` is either).
UNITS_OF = {
    "memory": ["bytes"], "gpu_memory": ["bytes"], "handles": ["count"], "threads": ["count"],
    "objects": ["count"], "other": ["bytes", "count"],
}
UNITS = ["bytes", "count"]
MAX_RESOURCES = 16
MAX_SAMPLES = 50000
MAX_FILE_SAMPLES = 200000
MAX_FILES = 3
MAX_T = 1099511627775  # 2^40 - 1
MAX_GROWTH = 1099511627776  # 2^40
MAX_WARMUP = 3600000
TOP = ["format", "formatVersion", "x-exporter", "session", "resources"]
SESSION = ["name", "engine", "build", "warmupMs"]
RESOURCE = ["id", "kind", "unit", "maxGrowthPerMinute", "samples"]


def validate(model):
    report = problems_module.Problems()
    if type(model) is not dict:
        report.add("wrong_type", "")
        return report.items
    check.header(report, model, FORMAT)
    check.object(report, model, "", TOP, ["resources"])
    if not check.present(model, ["resources"]):
        return report.items
    if "session" in model:
        _session(report, model["session"])
    resources = model.get("resources")
    if not check.array(report, resources, "/resources", 1, MAX_RESOURCES):
        return report.items
    ids = {}
    total = 0
    for r in range(len(resources)):
        at = "/resources/" + str(r)
        resource = resources[r]
        if not check.object(report, resource, at, RESOURCE, ["id", "kind", "unit", "samples"]):
            continue
        if check.token(report, resource["id"], at + "/id", ID):
            check.unique(report, ids, resource["id"], at + "/id")
        kind_ok = check.choice(report, resource["kind"], at + "/kind", list(UNITS_OF.keys()))
        if check.choice(report, resource["unit"], at + "/unit", UNITS) and kind_ok:
            if resource["unit"] not in UNITS_OF[resource["kind"]]:
                report.add("invalid_value", at + "/unit")
        if "maxGrowthPerMinute" in resource:
            check.integer(report, resource["maxGrowthPerMinute"], at + "/maxGrowthPerMinute", 1, MAX_GROWTH)
        if type(resource["samples"]) is not list:
            report.add("wrong_type", at + "/samples")
            continue
        total += len(resource["samples"])
        if total > MAX_FILE_SAMPLES:
            report.add("too_many_items", "/resources")
            return report.items
    if report.ok():
        for r in range(len(resources)):
            _samples(report, resources[r]["samples"], "/resources/" + str(r) + "/samples")
    return report.items


def _session(report, session):
    if not check.object(report, session, "/session", SESSION, []):
        return
    for key in ["name", "engine", "build"]:
        if key in session:
            check.label(report, session[key], "/session/" + key, check.LABEL_MAX)
    if "warmupMs" in session:
        check.integer(report, session["warmupMs"], "/session/warmupMs", 0, MAX_WARMUP)


def _samples(report, rows, pointer):
    """The samples of one resource: at most 50000, `[t, v]`, `t` strictly increasing."""
    if len(rows) > MAX_SAMPLES:
        report.add("too_many_items", pointer)
        return
    last = -1
    for s in range(len(rows)):
        if report.full:
            return
        at = pointer + "/" + str(s)
        if not check.row(report, rows[s], at, 2):
            continue
        if check.integer(report, rows[s][0], at + "/0", 0, MAX_T):
            if rows[s][0] <= last:
                report.add("time_order", at + "/0")
            last = rows[s][0]
        check.integer(report, rows[s][1], at + "/1", 0, check.MAX_SAFE)


def write(model):
    """The canonical text of a valid model: the layout of docs/session-stability.md 8.2."""
    out = ["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"]
    if check.EXPORTER_MEMBER in model:
        out.append("\"x-exporter\": " + text.quote(model[check.EXPORTER_MEMBER]) + ",\n")
    if "session" in model and model["session"]:
        out.append("\"session\": " + text.compact(model["session"], SESSION) + ",\n")
    resources = []
    for resource in model["resources"]:
        lines = [text.row(sample) for sample in resource["samples"]]
        head = text.compact(resource, RESOURCE, {"samples": "["})  # ends with `"samples": [}`: the `}` is dropped
        resources.append(head[:-1] + "\n" + text.block(lines) + "]}")
    out.append("\"resources\": [\n" + text.block(resources) + "]\n}\n")
    return text.to_bytes("".join(out))
