extends RefCounted
## The opt-in rules of a runtime capture (docs/exporters.md 4.3 and 9, EX-13): nothing starts unless it is
## asked for, and a release build asks twice. `decide` is the one place that answers; the runtime script
## passes it whether the build is a debug build, and the settings. `parse_switch` reads the command-line switch.

const Sink = preload("res://addons/shipcheck/core/sink.gd")

const SWITCH := "--shipcheck-capture"
const OUT := "--shipcheck-out="
const SESSION := "--shipcheck-session="
const SEGMENTS := "--shipcheck-max-segments="
const KINDS := "--shipcheck-kinds="
## The captures a session may run: the performance capture, the session stability series, the input sequence, the audio cue log.
const KIND_NAMES := ["performance", "stability", "input", "audio"]
const COUNT := "^[1-9][0-9]{0,2}\\z"


## The problems that stop a start, none when it may go ahead. `requested` is a call from game code, the
## command-line switch or the autostart setting; a release build (`debug_build` false) also needs the
## explicit `allow_release` setting.
static func decide(requested: bool, debug_build: bool, allow_release: bool) -> Array:
	if not requested:
		return [{"code": "exporter.capture_not_requested"}]
	if not debug_build and not allow_release:
		return [{"code": "exporter.capture_release_blocked"}]
	return []


## The user arguments of the command line (the ones after `--`): {"requested", "folder", "stem",
## "max_segments", "kinds" (the captures named, none: the settings decide), "problems"}. An argument that starts
## with `--shipcheck-` and is not one of the five, or whose value is wrong, is a problem, so a typo never
## silently turns a capture on or off.
static func parse_switch(args: PackedStringArray) -> Dictionary:
	var found := {"requested": false, "folder": "", "stem": "", "max_segments": 0, "kinds": [], "problems": []}
	for arg in args:
		if arg == SWITCH:
			found["requested"] = true
		elif arg.begins_with(OUT):
			found["folder"] = arg.trim_prefix(OUT)
			if not Sink.inside("/x", found["folder"])["ok"] or found["folder"] == "":
				_refuse(found, arg)
		elif arg.begins_with(SESSION):
			found["stem"] = arg.trim_prefix(SESSION)
			if RegEx.create_from_string(Sink.STEM).search(found["stem"]) == null:
				_refuse(found, arg)
		elif arg.begins_with(SEGMENTS):
			var count := arg.trim_prefix(SEGMENTS)
			if RegEx.create_from_string(COUNT).search(count) == null:
				_refuse(found, arg)
			else:
				found["max_segments"] = int(count)
		elif arg.begins_with(KINDS):
			found["kinds"] = Array(arg.trim_prefix(KINDS).split(","))
			for kind in found["kinds"]:
				if not KIND_NAMES.has(kind) or found["kinds"].count(kind) > 1:
					found["kinds"] = []
					_refuse(found, arg)
					break
		elif arg.begins_with("--shipcheck-"):
			_refuse(found, arg)
	return found


static func _refuse(found: Dictionary, arg: String) -> void:
	found["problems"].append({"code": "exporter.switch_invalid", "argument": arg.left(64)})
