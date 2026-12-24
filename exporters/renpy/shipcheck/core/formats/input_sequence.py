"""Input sequence recording, `docs/input-sequence.md` section 3: validator and canonical writer.

Model (plain data, the format's members): `recording` {`name`, `profile`} (optional), `devices` [{`id`, `kind`, `controls`
[{`name`, `type`, `stick`}]}], `events` and the optional `applied`: rows [t, d, c, v] where `v` is an int count of
millionths (the writer turns it into the decimal of 3.1)."""

from .. import check
from .. import problems as problems_module
from .. import text

FORMAT = "shipcheck.input-sequence"
SUFFIX = ".input-sequence.json"
ID = r"^[a-z][a-z0-9_]{0,31}\Z"
KINDS = ["gamepad", "keyboard", "mouse"]
TYPES = ["axis", "trigger", "button"]
TYPES_OF = {"gamepad": ["axis", "trigger", "button"], "keyboard": ["button"], "mouse": ["axis", "button"]}
MAX_DEVICES = 8
MAX_CONTROLS = 64
MAX_ROWS = 500000
ONE = 1000000
TOP = ["format", "formatVersion", "x-exporter", "recording", "devices", "events", "applied"]


def validate(model):
    report = problems_module.Problems()
    if type(model) is not dict:
        report.add("wrong_type", "")
        return report.items
    check.header(report, model, FORMAT)
    check.object(report, model, "", TOP, ["devices", "events"])
    if not check.present(model, ["devices", "events"]):
        return report.items
    if "recording" in model:
        check.labels(report, model["recording"], "/recording", ["name", "profile"])
    types = _devices(report, model.get("devices"))
    if not report.ok():
        return report.items
    total = 0
    for name in ["events", "applied"]:
        if name in model:
            total = _rows(report, model[name], "/" + name, types, total)
    return report.items


def _devices(report, devices):
    """The devices; returns, per device, the type of each control (empty when a device is not valid)."""
    types = []
    if not check.array(report, devices, "/devices", 1, MAX_DEVICES):
        return types
    ids = {}
    for d in range(len(devices)):
        pointer = "/devices/" + str(d)
        device = devices[d]
        types.append([])
        if not check.object(report, device, pointer, ["id", "kind", "controls"], ["id", "kind", "controls"]):
            continue
        if check.token(report, device["id"], pointer + "/id", ID):
            check.unique(report, ids, device["id"], pointer + "/id")
        kind_ok = check.choice(report, device["kind"], pointer + "/kind", KINDS)
        types[d] = _controls(report, device["controls"], pointer + "/controls", device["kind"] if kind_ok else "")
    return types


def _controls(report, controls, pointer, kind):
    types = []
    if not check.array(report, controls, pointer, 1, MAX_CONTROLS):
        return types
    names = {}
    sticks = {}
    for c in range(len(controls)):
        at = pointer + "/" + str(c)
        control = controls[c]
        types.append("")
        if not check.object(report, control, at, ["name", "type", "stick"], ["name", "type"]):
            continue
        if check.token(report, control["name"], at + "/name", ID):
            check.unique(report, names, control["name"], at + "/name")
        if check.choice(report, control["type"], at + "/type", TYPES):
            if kind != "" and control["type"] not in TYPES_OF[kind]:
                report.add("invalid_value", at + "/type")
            types[c] = control["type"]
        if "stick" in control:
            _stick(report, control, at, sticks)
    for stick in sticks:
        if len(sticks[stick]) == 1:
            report.add("invalid_value", sticks[stick][0])
    return types


def _stick(report, control, at, sticks):
    """A `stick` label, only on an axis; a label shared by exactly two controls (a third is refused at the third)."""
    if not check.token(report, control["stick"], at + "/stick", ID):
        return
    if control["type"] != "axis":
        report.add("invalid_value", at + "/stick")
        return
    users = sticks.get(control["stick"], [])
    users.append(at + "/stick")
    sticks[control["stick"]] = users
    if len(users) == 3:
        report.add("invalid_value", at + "/stick")


def _rows(report, rows, pointer, types, total):
    """The rows of one array, checked against the devices; returns the row total so far."""
    if type(rows) is not list:
        report.add("wrong_type", pointer)
        return total
    if total + len(rows) > MAX_ROWS:
        report.add("too_many_items", pointer)
        return total + len(rows)
    last = -1
    for r in range(len(rows)):
        if report.full:
            break
        at = pointer + "/" + str(r)
        row = rows[r]
        if not check.row(report, row, at, 4):
            continue
        if check.integer(report, row[0], at + "/0", 0, check.MAX_SAFE):
            if row[0] < last:
                report.add("time_order", at + "/0")
            last = row[0]
        if row[1] < 0 or row[1] >= len(types):
            report.add("invalid_reference", at + "/1")
            continue
        controls = types[row[1]]
        if row[2] < 0 or row[2] >= len(controls):
            report.add("invalid_reference", at + "/2")
            continue
        _value(report, row[3], at + "/3", controls[row[2]])
    return total + len(rows)


def _value(report, value, pointer, kind):
    """`v` in millionths: an axis -1 to 1, a trigger 0 to 1, a button exactly 0 or 1."""
    low = -ONE if kind == "axis" else 0
    if value < low or value > ONE:
        report.add("invalid_value", pointer)
    elif kind == "button" and value != 0 and value != ONE:
        report.add("invalid_value", pointer)


def write(model):
    """The canonical text of a valid model: the layout of docs/input-sequence.md 8.2."""
    out = ["{\n\"format\": \"" + FORMAT + "\",\n\"formatVersion\": 1,\n"]
    if check.EXPORTER_MEMBER in model:
        out.append("\"x-exporter\": " + text.quote(model[check.EXPORTER_MEMBER]) + ",\n")
    if "recording" in model and model["recording"]:
        out.append("\"recording\": " + text.spaced(model["recording"], ["name", "profile"]) + ",\n")
    devices = []
    for device in model["devices"]:
        controls = [text.spaced(control, ["name", "type", "stick"]) for control in device["controls"]]
        devices.append("{ \"id\": " + text.quote(device["id"]) + ", \"kind\": " + text.quote(device["kind"])
                       + ", \"controls\": [\n" + ",\n".join(controls) + " ] }")
    out.append("\"devices\": [ " + ",\n".join(devices) + " ],\n")
    out.append("\"events\": [\n" + _rows_text(model["events"]))
    if "applied" in model:
        out.append("],\n\"applied\": [\n" + _rows_text(model["applied"]))
    out.append("]\n}\n")
    return text.to_bytes("".join(out))


def _rows_text(rows):
    lines = []
    for row in rows:
        lines.append("[" + str(row[0]) + "," + str(row[1]) + "," + str(row[2]) + "," + text.millionths(row[3]) + "]")
    return text.block(lines)
