extends Reference
## The developer's mapping of the engine's input to the devices and controls of an input sequence recording
## (docs/exporters.md 3.5, docs/input-sequence.md 3.4). The format has no default for any of it, so the
## exporter takes it from the developer and never uses a vendor string as an id. A declaration is a list of
## devices in the format's own shape (`id`, `kind`, `controls` with `name`, `type`, optional `stick`), and each
## control may add two members that are not part of the format:
##   `source`   where the raw value comes from, exactly one of `joy_axis` (a JoyAxis), `joy_button` (a
##              JoyButton), `physical_key` (a Key, matched by position on the keyboard, not by layout) or
##              `mouse_button` (a MouseButton), and for a joypad source an optional `joy_device` (the index
##              of one pad; without it any pad). A control with no source is fed by a call (`ShipCheck.input_value`).
##   `applied`  what the game used, read each frame from the game's own input actions: `{"action": name}` for
##              a trigger or a button, `{"negative": name, "positive": name}` for an axis, or `{"call": true}` for
##              a game with its own pipeline that reports the value itself (`ShipCheck.record_applied`). Without it the
##              control has no `applied` rows, and the dead zone and response rules of the backend do not run.
## Names only: the node turns a source into an engine event test, and the engine-free capture sees ints.

const Check = preload("res://addons/shipcheck/core/check.gd")

const SOURCE_KEYS = ["joy_axis", "joy_button", "physical_key", "mouse_button"]
const SOURCE_TYPES = {"joy_axis": ["axis", "trigger"], "joy_button": ["button"], "physical_key": ["button"], "mouse_button": ["button"]}
const SOURCE_KINDS = {"joy_axis": "gamepad", "joy_button": "gamepad", "physical_key": "keyboard", "mouse_button": "mouse"}
const CONTROL_KEYS = ["name", "type", "stick", "source", "applied"]
## The last joypad the engine reports (16 of them). `Input` packs the pad as `pad << 20`, so 4096 reads pad 0.
const MAX_PAD = 15
## The first and the last code of each source that the engine tells apart and a joypad driver (or the OS) can
## report: JOY_AXIS_MAX - 1, JOY_BUTTON_MAX - 1, the bits of the 32-bit mouse button mask (33 reads button 1, 0 reads
## button 32), and a physical scancode below KEY_UNKNOWN, which every unmapped key reports (0 is no key).
const CODE_RANGES = {"joy_axis": [0, 9], "joy_button": [0, 127], "physical_key": [1, 33554430], "mouse_button": [1, 32]}
## A value that no control accepts, for a float that cannot become millionths (not a number, far too large).
const UNREPRESENTABLE = 1152921504606846976
const ONE = 1000000


## A float of the engine to whole millionths, half away from zero: the one rounding of the recording. A value
## that is not a number or is far out of range gives `UNREPRESENTABLE`, which the capture drops and counts.
static func millionths(value: float) -> int:
	if (is_inf(value) or is_nan(value)):
		return UNREPRESENTABLE
	var scaled = value * 1000000.0
	if abs(scaled) > 1.0e15:
		return UNREPRESENTABLE
	if scaled < 0.0:
		return -int(floor(-scaled + 0.5))
	return int(floor(scaled + 0.5))


## A button as the format writes it: exactly 0 or 1 (in millionths).
static func button(pressed: bool) -> int:
	return ONE if pressed else 0


## Reads a declaration. Returns {"ok", "problems", "devices" (the format's devices, no engine members),
## "sources" (key -> [device index, control index, joy device or -1]), "applied" ([{"d", "c", "action"}] or
## {"d", "c", "negative", "positive"}), "names" ("device/control" -> [d, c])}. The ids, the grammar and the
## limits are checked later by the format's validator, so there is one rule for them.
static func parse(declared) -> Dictionary:
	var found = {"ok": false, "problems": [], "devices": [], "sources": {}, "applied": [], "names": {}}
	if typeof(declared) != TYPE_ARRAY or declared.empty():
		found["problems"].append(_problem("", "", "none_declared"))
		return found
	for d in declared.size():
		var device = declared[d]
		if typeof(device) != TYPE_DICTIONARY or typeof(device.get("controls")) != TYPE_ARRAY or typeof(device.get("id")) != TYPE_STRING:
			found["problems"].append(_problem(str(device.get("id", "")) if typeof(device) == TYPE_DICTIONARY else "", "", "device_invalid"))
			continue
		var controls = []
		for c in device["controls"].size():
			var control = device["controls"][c]
			var reason = _control(control)
			if reason == "":
				reason = _source(found["sources"], control, d, c, device.get("kind"))
			if reason == "":
				reason = _applied(found["applied"], control, d, c)
			if reason != "":
				found["problems"].append(_problem(device["id"], str(control.get("name", "")) if typeof(control) == TYPE_DICTIONARY else "", reason))
				continue
			found["names"][device["id"] + "/" + control["name"]] = [d, c]
			var member = {}
			for key in ["name", "type", "stick"]:
				if control.has(key):
					member[key] = control[key]
			controls.append(member)
		found["devices"].append({"id": device["id"], "kind": device.get("kind"), "controls": controls})
	found["ok"] = found["problems"].empty()
	return found


## Why a control is refused, "" when it is fine.
static func _control(control) -> String:
	if typeof(control) != TYPE_DICTIONARY:
		return "control_invalid"
	for key in control:
		if not CONTROL_KEYS.has(key):
			return "unknown_key"
	if typeof(control.get("name")) != TYPE_STRING or typeof(control.get("type")) != TYPE_STRING:
		return "control_invalid"
	if control.has("source") and typeof(control["source"]) != TYPE_DICTIONARY:
		return "source_invalid"
	return ""


## Checks `source` and records it under its key; "" when fine. Two controls never share a source.
static func _source(sources: Dictionary, control: Dictionary, d: int, c: int, kind) -> String:
	if not control.has("source"):
		return ""
	var source = control["source"]
	var named = []
	for key in source:
		if SOURCE_KEYS.has(key):
			named.append(key)
		elif key != "joy_device":
			return "source_invalid"
	if named.size() != 1 or typeof(source[named[0]]) != TYPE_INT:
		return "source_invalid"
	var which = named[0]
	if source[which] < CODE_RANGES[which][0] or source[which] > CODE_RANGES[which][1]:
		return "source_invalid"
	if not SOURCE_TYPES[which].has(control["type"]) or SOURCE_KINDS[which] != kind:
		return "source_type"
	var pad = -1
	if source.has("joy_device"):
		if not which.begins_with("joy_") or typeof(source["joy_device"]) != TYPE_INT or source["joy_device"] < 0 or source["joy_device"] > MAX_PAD:
			return "source_invalid"
		pad = source["joy_device"]
	var key = key_of(which, source[which], pad)
	var base = key_of(which, source[which], -1)
	for taken in sources:
		# A source for any pad and one for a named pad would both take the same event.
		if taken == key or (pad == -1 and taken.begins_with(base + "@")) or (pad >= 0 and taken == base):
			return "source_duplicate"
	sources[key] = [d, c, pad]
	return ""


## The lookup key of a source: `joy_axis:0`, `physical_key:32`. A pad-specific source has `@<pad>` after it.
static func key_of(which: String, code: int, pad: int) -> String:
	return which + ":" + str(code) + ("@" + str(pad) if pad >= 0 else "")


## Checks `applied` and records it; "" when fine. An axis reads two actions, a trigger or button one.
static func _applied(applied: Array, control: Dictionary, d: int, c: int) -> String:
	if not control.has("applied"):
		return ""
	var spec = control["applied"]
	if typeof(spec) != TYPE_DICTIONARY:
		return "applied_invalid"
	if spec.size() == 1 and spec.get("call") == true:
		applied.append({"d": d, "c": c, "call": true})  # fed by `record_applied`, never read from an action
		return ""
	if control["type"] == "axis":
		if spec.size() != 2 or typeof(spec.get("negative")) != TYPE_STRING or typeof(spec.get("positive")) != TYPE_STRING:
			return "applied_invalid"
		applied.append({"d": d, "c": c, "negative": spec["negative"], "positive": spec["positive"]})
		return ""
	if spec.size() != 1 or typeof(spec.get("action")) != TYPE_STRING:
		return "applied_invalid"
	applied.append({"d": d, "c": c, "action": spec["action"]})
	return ""


static func _problem(device: String, control: String, reason: String) -> Dictionary:
	return {"code": "exporter.input_mapping_invalid", "device": device.left(64), "control": control.left(64), "reason": reason}
