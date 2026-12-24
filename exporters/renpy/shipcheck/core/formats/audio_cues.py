"""Audio cue log, `docs/audio-cues.md` sections 2 and 3: validator and canonical writer.

Model: `log` {`name`, `engine`, `build`} (optional), `cues` [{`id`, `role`, `alternatives`, `directional`, `windowMs`}],
`visuals` [ids], `audioEvents` [[t, c, d]], `visualEvents` [[t, v, d]]."""

from .. import check
from .. import problems as problems_module
from .. import text

FORMAT = "shipcheck.audio-cues"
SUFFIX = ".audio-cues.json"
ID = r"^[a-z][a-z0-9_]{0,39}\Z"
ROLES = ["gameplay", "flavor"]
MAX_CUES = 64
MAX_VISUALS = 64
MAX_ALTERNATIVES = 16
MAX_AUDIO = 100000
MAX_VISUAL = 150000
MAX_WINDOW_MS = 10000
SECTORS = 8
TOP = ["format", "formatVersion", "x-exporter", "log", "cues", "visuals", "audioEvents", "visualEvents"]
CUE = ["id", "role", "alternatives", "directional", "windowMs"]


def validate(model):
    report = problems_module.Problems()
    if type(model) is not dict:
        report.add("wrong_type", "")
        return report.items
    check.header(report, model, FORMAT)
    check.object(report, model, "", TOP, ["cues", "visuals", "audioEvents", "visualEvents"])
    if not check.present(model, ["cues", "visuals", "audioEvents", "visualEvents"]):
        return report.items
    if "log" in model:
        check.labels(report, model["log"], "/log", ["name", "engine", "build"])
    visuals = _visuals(report, model.get("visuals"))
    directional = _cues(report, model.get("cues"), visuals)
    if not report.ok():
        return report.items
    _events(report, model["audioEvents"], "/audioEvents", MAX_AUDIO, len(directional), directional)
    _events(report, model["visualEvents"], "/visualEvents", MAX_VISUAL, len(visuals), [])
    return report.items


def _visuals(report, visuals):
    ids = {}
    if not check.array(report, visuals, "/visuals", 0, MAX_VISUALS):
        return ids
    for v in range(len(visuals)):
        at = "/visuals/" + str(v)
        if check.token(report, visuals[v], at, ID):
            check.unique(report, ids, visuals[v], at)
    return ids


def _cues(report, cues, visuals):
    """The catalogue; returns, per cue, whether it is directional."""
    directional = []
    if not check.array(report, cues, "/cues", 1, MAX_CUES):
        return directional
    ids = {}
    for c in range(len(cues)):
        at = "/cues/" + str(c)
        cue = cues[c]
        directional.append(False)
        if not check.object(report, cue, at, CUE, ["id", "role", "alternatives"]):
            continue
        if check.token(report, cue["id"], at + "/id", ID):
            check.unique(report, ids, cue["id"], at + "/id")
        check.choice(report, cue["role"], at + "/role", ROLES)
        _alternatives(report, cue["alternatives"], at + "/alternatives", visuals)
        if "directional" in cue and check.boolean(report, cue["directional"], at + "/directional"):
            directional[c] = cue["directional"]
        if "windowMs" in cue:
            check.integer(report, cue["windowMs"], at + "/windowMs", 1, MAX_WINDOW_MS)
    return directional


def _alternatives(report, alternatives, pointer, visuals):
    if not check.array(report, alternatives, pointer, 0, MAX_ALTERNATIVES):
        return
    seen = {}
    for a in range(len(alternatives)):
        at = pointer + "/" + str(a)
        if not check.token(report, alternatives[a], at, ID):
            continue
        if alternatives[a] not in visuals:
            report.add("invalid_reference", at)
        check.unique(report, seen, alternatives[a], at)


def _events(report, rows, pointer, cap, references, directional):
    """Event rows `[t, i, d]`: `t` never goes backwards, `i` an index below `references` (the cues or the visuals), `d` 0
    to 8. For audio events (`directional` has one entry per cue) a directional cue has `d` 1 to 8 and any other cue 0; a
    visual event (`directional` empty) may convey any direction."""
    if not check.array(report, rows, pointer, 0, cap):
        return
    last = -1
    for r in range(len(rows)):
        if report.full:
            return
        at = pointer + "/" + str(r)
        row = rows[r]
        if not check.row(report, row, at, 3):
            continue
        if check.integer(report, row[0], at + "/0", 0, check.MAX_SAFE):
            if row[0] < last:
                report.add("time_order", at + "/0")
            last = row[0]
        if row[1] < 0 or row[1] >= references:
            report.add("invalid_reference", at + "/1")
            continue
        if not check.integer(report, row[2], at + "/2", 0, SECTORS):
            continue
        if directional and (row[2] > 0) != directional[row[1]]:
            report.add("invalid_value", at + "/2")


def write(model):
    """The canonical text of a valid model: the layout of docs/audio-cues.md 8.2."""
    out = ["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"]
    if check.EXPORTER_MEMBER in model:
        out.append("\"x-exporter\": " + text.quote(model[check.EXPORTER_MEMBER]) + ",\n")
    if "log" in model and model["log"]:
        out.append("\"log\": " + text.compact(model["log"], ["name", "engine", "build"]) + ",\n")
    cues = []
    for cue in model["cues"]:
        cues.append(text.compact(cue, CUE, {"alternatives": text.strings(cue["alternatives"])}))
    out.append("\"cues\": [\n" + text.block(cues) + "],\n")
    out.append("\"visuals\": " + text.strings(model["visuals"]) + ",\n")
    out.append("\"audioEvents\": [\n" + _rows_text(model["audioEvents"]) + "],\n")
    out.append("\"visualEvents\": [\n" + _rows_text(model["visualEvents"]) + "]\n}\n")
    return text.to_bytes("".join(out))


def _rows_text(rows):
    return text.block([text.row(row) for row in rows])
