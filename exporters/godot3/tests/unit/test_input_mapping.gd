extends "res://tests/case.gd"
## The developer's mapping of engine input to the devices and controls of a recording (docs/exporters.md 3.5):
## what is accepted, what is refused with a reason, and the one rounding of a float to millionths.

const Mapping = preload("res://addons/shipcheck/core/capture/input_mapping.gd")
const Format = preload("res://addons/shipcheck/core/formats/input_sequence.gd")


func _pad(controls: Array) -> Array:
	return [{"id": "pad", "kind": "gamepad", "controls": controls}]


func _reason(declared) -> String:
	var found = Mapping.parse(declared)
	if found["ok"]:
		return "ok"
	return found["problems"][0]["reason"]


func test_a_declaration_gives_the_format_devices_the_sources_the_applied_reads_and_the_names() -> void:
	var found = Mapping.parse([
		{"id": "pad", "kind": "gamepad", "controls": [
			{"name": "left_x", "type": "axis", "stick": "left", "source": {"joy_axis": 0}, "applied": {"negative": "left", "positive": "right"}},
			{"name": "left_y", "type": "axis", "stick": "left", "source": {"joy_axis": 1, "joy_device": 2}},
			{"name": "trigger_r", "type": "trigger", "source": {"joy_axis": 5}, "applied": {"action": "gas"}},
			{"name": "button_a", "type": "button", "source": {"joy_button": 0}, "applied": {"call": true}},
		]},
		{"id": "kb", "kind": "keyboard", "controls": [{"name": "space", "type": "button", "source": {"physical_key": 32}}]},
		{"id": "mouse", "kind": "mouse", "controls": [{"name": "left", "type": "button", "source": {"mouse_button": 1}}, {"name": "wheel", "type": "axis"}]},
	])
	equal(found["problems"], [], "no problem")
	equal(found["ok"], true, "ok")
	equal(found["devices"][0]["controls"][0], {"name": "left_x", "type": "axis", "stick": "left"}, "the engine members are not part of the format")
	equal(found["devices"][2]["controls"][1], {"name": "wheel", "type": "axis"}, "a control with no source is fed by a call")
	equal(Format.validate({"devices": found["devices"], "events": []}), [], "the devices are valid for the format")
	equal(found["sources"], {"joy_axis:0": [0, 0, -1], "joy_axis:1@2": [0, 1, 2], "joy_axis:5": [0, 2, -1], "joy_button:0": [0, 3, -1],
		"physical_key:32": [1, 0, -1], "mouse_button:1": [2, 0, -1]}, "the sources")
	equal(found["applied"], [{"d": 0, "c": 0, "negative": "left", "positive": "right"}, {"d": 0, "c": 2, "action": "gas"}, {"d": 0, "c": 3, "call": true}], "the applied controls")
	equal(found["names"]["kb/space"], [1, 0], "a name finds its control")
	equal(found["names"]["mouse/wheel"], [2, 1], "also with no source")


func test_a_wrong_declaration_is_refused_with_its_reason_and_nothing_is_renamed() -> void:
	var axis = {"name": "a", "type": "axis"}
	var button = {"name": "b", "type": "button"}
	var cases = {
		"none_declared": [[], "none_declared"], "not a list": ["x", "none_declared"], "device_invalid": [[5], "device_invalid"],
		"no controls": [[{"id": "pad", "kind": "gamepad"}], "device_invalid"], "no id": [[{"kind": "gamepad", "controls": []}], "device_invalid"],
		"control_invalid": [_pad([5]), "control_invalid"], "no name": [_pad([{"type": "axis"}]), "control_invalid"],
		"unknown_key": [_pad([{"name": "a", "type": "axis", "colour": 1}]), "unknown_key"],
		"source not an object": [_pad([{"name": "a", "type": "axis", "source": 5}]), "source_invalid"],
		"two sources": [_pad([{"name": "a", "type": "axis", "source": {"joy_axis": 0, "joy_button": 1}}]), "source_invalid"],
		"no source key": [_pad([{"name": "a", "type": "axis", "source": {}}]), "source_invalid"],
		"unknown source key": [_pad([{"name": "a", "type": "axis", "source": {"joy_stick": 0}}]), "source_invalid"],
		"negative code": [_pad([{"name": "a", "type": "axis", "source": {"joy_axis": -1}}]), "source_invalid"],
		"code type": [_pad([{"name": "a", "type": "axis", "source": {"joy_axis": "0"}}]), "source_invalid"],
		"pad on a key": [[{"id": "kb", "kind": "keyboard", "controls": [{"name": "b", "type": "button", "source": {"physical_key": 1, "joy_device": 0}}]}], "source_invalid"],
		"pad type": [_pad([{"name": "a", "type": "axis", "source": {"joy_axis": 0, "joy_device": "0"}}]), "source_invalid"],
		"button on an axis": [_pad([{"name": "a", "type": "button", "source": {"joy_axis": 0}}]), "source_type"],
		"axis on a button": [_pad([{"name": "a", "type": "axis", "source": {"joy_button": 0}}]), "source_type"],
		"key on a pad": [_pad([{"name": "b", "type": "button", "source": {"physical_key": 5}}]), "source_type"],
		"pad button on a keyboard": [[{"id": "kb", "kind": "keyboard", "controls": [{"name": "b", "type": "button", "source": {"joy_button": 0}}]}], "source_type"],
		"the same source twice": [_pad([{"name": "a", "type": "axis", "source": {"joy_axis": 0}}, {"name": "b", "type": "axis", "source": {"joy_axis": 0}}]), "source_duplicate"],
		"any pad then a pad": [_pad([{"name": "a", "type": "axis", "source": {"joy_axis": 0}}, {"name": "b", "type": "axis", "source": {"joy_axis": 0, "joy_device": 1}}]), "source_duplicate"],
		"a pad then any pad": [_pad([{"name": "a", "type": "axis", "source": {"joy_axis": 0, "joy_device": 1}}, {"name": "b", "type": "axis", "source": {"joy_axis": 0}}]), "source_duplicate"],
		"the same pad twice": [_pad([{"name": "a", "type": "axis", "source": {"joy_axis": 0, "joy_device": 1}}, {"name": "b", "type": "axis", "source": {"joy_axis": 0, "joy_device": 1}}]), "source_duplicate"],
		"applied type": [_pad([{"name": "a", "type": "axis", "applied": "x"}]), "applied_invalid"],
		"axis with an action": [_pad([{"name": "a", "type": "axis", "applied": {"action": "x"}}]), "applied_invalid"],
		"axis with one action": [_pad([{"name": "a", "type": "axis", "applied": {"negative": "x"}}]), "applied_invalid"],
		"axis action type": [_pad([{"name": "a", "type": "axis", "applied": {"negative": "x", "positive": 5}}]), "applied_invalid"],
		"button with two": [_pad([{"name": "b", "type": "button", "applied": {"negative": "x", "positive": "y"}}]), "applied_invalid"],
		"button action type": [_pad([{"name": "b", "type": "button", "applied": {"action": 5}}]), "applied_invalid"],
		"call is not true": [_pad([{"name": "b", "type": "button", "applied": {"call": false}}]), "applied_invalid"],
	}
	check(axis != button, "the shapes")
	for name in cases:
		equal(_reason(cases[name][0]), cases[name][1], name)
	var found = Mapping.parse(_pad([{"name": "a", "type": "axis", "colour": 1}]))
	equal(found["problems"][0], {"code": "exporter.input_mapping_invalid", "device": "pad", "control": "a", "reason": "unknown_key"}, "the problem names the device and the control")
	equal(Mapping.parse([{"id": "x".repeat(100), "kind": "gamepad", "controls": [5]}])["problems"][0]["device"].length(), 64, "a long name is cut in the message")
	equal(Mapping.parse(_pad([{"name": "a", "type": "axis"}, {"name": "a", "type": "axis"}]))["ok"], true, "the grammar and the duplicate names are the format validator's: one rule")
	equal(Format.validate({"devices": Mapping.parse(_pad([{"name": "a", "type": "axis"}, {"name": "a", "type": "axis"}]))["devices"], "events": []}).size(), 1, "and it refuses them")


func test_a_float_becomes_whole_millionths_half_away_from_zero_and_a_button_is_zero_or_one() -> void:
	equal(Mapping.millionths(0.0), 0, "zero")
	equal(Mapping.millionths(1.0), 1000000, "one")
	equal(Mapping.millionths(-1.0), -1000000, "minus one")
	equal(Mapping.millionths(0.123456), 123456, "six places")
	equal(Mapping.millionths(0.0000005), 1, "half rounds away from zero")
	equal(Mapping.millionths(-0.0000005), -1, "also below zero")
	equal(Mapping.millionths(0.0000004), 0, "below half")
	equal(Mapping.millionths(-0.0000004), 0, "never -0")
	equal(Mapping.millionths(0.75), 750000, "an exact binary fraction")
	equal(Mapping.millionths(INF), Mapping.UNREPRESENTABLE, "infinity")
	equal(Mapping.millionths(-INF), Mapping.UNREPRESENTABLE, "minus infinity")
	equal(Mapping.millionths(NAN), Mapping.UNREPRESENTABLE, "not a number")
	equal(Mapping.millionths(1.0e300), Mapping.UNREPRESENTABLE, "far out of range")
	check(Mapping.UNREPRESENTABLE > 1000000, "the sentinel is outside every control's range")
	equal(Mapping.button(true), 1000000, "pressed")
	equal(Mapping.button(false), 0, "released")
	equal(Mapping.key_of("joy_axis", 3, -1), "joy_axis:3", "any pad")
	equal(Mapping.key_of("joy_axis", 3, 0), "joy_axis:3@0", "pad 0")


func test_e55_a_pad_number_past_32_bits_is_refused_and_is_not_pad_0() -> void:
	# The engine takes a 32-bit device number, so 4294967296 would read pad 0.
	for pad in [2147483648, 4294967296]:
		equal(_reason(_pad([{"name": "a", "type": "button", "source": {"joy_button": 0, "joy_device": pad}}])), "source_invalid", str(pad))
	equal(_reason(_pad([{"name": "a", "type": "button", "source": {"joy_button": 0, "joy_device": 2147483647}}])), "ok", "the largest 32-bit number")


func test_e55_a_source_code_past_32_bits_is_refused_and_is_not_another_button() -> void:
	# The poll gives the code to `Input`, which takes 32 bits: 4294967297 would read mouse button 1.
	for which in [["joy_axis", "axis", "gamepad"], ["joy_button", "button", "gamepad"], ["physical_key", "button", "keyboard"], ["mouse_button", "button", "mouse"]]:
		for code in [2147483648, 4294967297]:
			var declared = [{"id": "d", "kind": which[2], "controls": [{"name": "a", "type": which[1], "source": {which[0]: code}}]}]
			equal(_reason(declared), "source_invalid", which[0] + " " + str(code))
		equal(_reason([{"id": "d", "kind": which[2], "controls": [{"name": "a", "type": which[1], "source": {which[0]: 2147483647}}]}]), "ok", which[0] + " at the limit")
