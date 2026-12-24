"""Performance capture, `docs/performance-budget.md` sections 2 and 3: validator and canonical writer. The Ren'Py seam does
not feed this format (docs/exporters.md 14.2, EX-43); the core writes it, proved by the shared vectors.

Model: `capture` {`name`, `engine`, `hardware`} (optional), `scenes` [ids], `metrics` (optional, `drawCalls` and
`memoryBytes`), `budget` {`default`, `scenes` [entry with `id`]} (optional), `markers` [[t, s]] (optional with one scene),
`frames` [[t, ft, ...metrics]]."""

from .. import check
from .. import problems as problems_module
from .. import text

FORMAT = "shipcheck.perf-capture"
SUFFIX = ".perf-capture.json"
ID = r"^[a-z][a-z0-9_]{0,31}\Z"
METRICS = {"drawCalls": 100000000, "memoryBytes": 1099511627775}
MAX_SCENES = 32
MAX_MARKERS = 10000
MAX_FRAMES = 250000
MAX_FT = 60000000
TOP = ["format", "formatVersion", "x-exporter", "capture", "scenes", "metrics", "budget", "markers", "frames"]
# The members of a budget entry and their ranges, in the order the writer uses (section 3.2).
ENTRY = ["minFps", "sustainMs", "spikeMs", "maxSpikes", "maxDrawCalls", "maxMemoryMiB", "maxMemoryGrowthMiBPerMin"]
RANGES = {
    "minFps": [1, 1000], "sustainMs": [0, 600000], "spikeMs": [1, 60000], "maxSpikes": [0, 1000000],
    "maxDrawCalls": [1, 100000000], "maxMemoryMiB": [1, 1048576], "maxMemoryGrowthMiBPerMin": [1, 1048576],
}


def validate(model):
    report = problems_module.Problems()
    if type(model) is not dict:
        report.add("wrong_type", "")
        return report.items
    check.header(report, model, FORMAT)
    check.object(report, model, "", TOP, ["scenes", "frames"])
    if not check.present(model, ["scenes", "frames"]):
        return report.items
    if "capture" in model:
        check.labels(report, model["capture"], "/capture", ["name", "engine", "hardware"])
    scenes = _scenes(report, model.get("scenes"))
    metrics = _metrics(report, model.get("metrics", []))
    if "budget" in model:
        _budget(report, model["budget"], scenes)
    if scenes:
        _markers(report, model, len(model["scenes"]))
    if report.ok():
        _frames(report, model["frames"], metrics)
    return report.items


def _scenes(report, scenes):
    """The scene ids; returns them (empty when the list is not valid)."""
    ids = {}
    if not check.array(report, scenes, "/scenes", 1, MAX_SCENES):
        return ids
    seen = {}
    for s in range(len(scenes)):
        if check.token(report, scenes[s], "/scenes/" + str(s), ID):
            check.unique(report, seen, scenes[s], "/scenes/" + str(s))
            ids[scenes[s]] = s
    return ids


def _metrics(report, metrics):
    """The metric columns; returns the upper bound of each column, in order."""
    highs = []
    if not check.array(report, metrics, "/metrics", 0, 16):
        return highs
    seen = {}
    for m in range(len(metrics)):
        at = "/metrics/" + str(m)
        if check.choice(report, metrics[m], at, list(METRICS.keys())):
            check.unique(report, seen, metrics[m], at)
            highs.append(METRICS[metrics[m]])
    return highs


def _budget(report, budget, scenes):
    if not check.object(report, budget, "/budget", ["default", "scenes"], []):
        return
    if "default" in budget:
        _entry(report, budget["default"], "/budget/default", False)
    if "scenes" not in budget or not check.array(report, budget["scenes"], "/budget/scenes", 0, MAX_SCENES):
        return
    seen = {}
    for e in range(len(budget["scenes"])):
        at = "/budget/scenes/" + str(e)
        entry = budget["scenes"][e]
        if not _entry(report, entry, at, True):
            continue
        if not check.token(report, entry["id"], at + "/id", ID):
            continue
        if entry["id"] not in scenes:
            report.add("invalid_reference", at + "/id")
        check.unique(report, seen, entry["id"], at + "/id")


def _entry(report, entry, at, scene):
    """One budget entry; `scene` entries need an `id`. Returns whether the object shape passed."""
    allowed = ENTRY + (["id"] if scene else [])
    if not check.object(report, entry, at, allowed, ["id"] if scene else []):
        return False
    for key in ENTRY:
        if key in entry:
            check.integer(report, entry[key], at + "/" + key, RANGES[key][0], RANGES[key][1])
    return True


def _markers(report, model, scenes):
    """`markers`: required and not empty with two or more scenes, `[t, s]` rows in time order."""
    several = scenes > 1
    if "markers" not in model:
        if several:
            report.add("missing_member", "/markers")
        return
    markers = model["markers"]
    if not check.array(report, markers, "/markers", 1 if several else 0, MAX_MARKERS):
        return
    last = -1
    for m in range(len(markers)):
        at = "/markers/" + str(m)
        if not check.row(report, markers[m], at, 2):
            continue
        if check.integer(report, markers[m][0], at + "/0", 0, check.MAX_SAFE):
            if markers[m][0] < last:
                report.add("time_order", at + "/0")
            last = markers[m][0]
        if markers[m][1] < 0 or markers[m][1] >= scenes:
            report.add("invalid_reference", at + "/1")


def _frames(report, frames, highs):
    """The frame rows: `[t, ft, ...metrics]`, `t` strictly increasing, `ft` 1 to 60000000."""
    if not check.array(report, frames, "/frames", 0, MAX_FRAMES):
        return
    last = -1
    for f in range(len(frames)):
        if report.full:
            return
        at = "/frames/" + str(f)
        row = frames[f]
        if not check.row(report, row, at, 2 + len(highs)):
            continue
        if check.integer(report, row[0], at + "/0", 0, check.MAX_SAFE):
            if row[0] <= last:
                report.add("time_order", at + "/0")
            last = row[0]
        check.integer(report, row[1], at + "/1", 1, MAX_FT)
        for m in range(len(highs)):
            check.integer(report, row[2 + m], at + "/" + str(2 + m), 0, highs[m])


def write(model):
    """The canonical text of a valid model: the layout of docs/performance-budget.md 8.2."""
    out = ["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"]
    if check.EXPORTER_MEMBER in model:
        out.append("\"x-exporter\": " + text.quote(model[check.EXPORTER_MEMBER]) + ",\n")
    if "capture" in model and model["capture"]:
        out.append("\"capture\": " + text.compact(model["capture"], ["name", "engine", "hardware"]) + ",\n")
    out.append("\"scenes\": " + text.strings(model["scenes"]) + ",\n")
    if "metrics" in model:
        out.append("\"metrics\": " + text.strings(model["metrics"]) + ",\n")
    if "budget" in model:
        out.append("\"budget\": " + _budget_text(model["budget"]) + ",\n")
    if "markers" in model:
        out.append("\"markers\": " + text.spaced_rows(model["markers"]) + ",\n")
    lines = [text.row(frame) for frame in model["frames"]]
    out.append("\"frames\": [\n" + text.block(lines) + "]\n}\n")
    return text.to_bytes("".join(out))


def _budget_text(budget):
    raw = {}
    if "default" in budget:
        raw["default"] = text.compact(budget["default"], ENTRY)
    if "scenes" in budget:
        entries = [text.compact(entry, ["id"] + ENTRY) for entry in budget["scenes"]]
        raw["scenes"] = "[" + ", ".join(entries) + "]"
    return text.compact(budget, ["default", "scenes"], raw)
