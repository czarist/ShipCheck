extends SceneTree
## A child process of tests/unit/test_runtime_e4.gd: the runtime node as a game would have it (an autoload
## named ShipCheck) recording the input and a stability series while real input events (`parse_input_event`)
## arrive over several frames and a game node marks every one of them handled. The folder is the first
## argument after `--`. The test reads the files; nothing here checks anything.

const Shipcheck = preload("res://addons/shipcheck/runtime/shipcheck.gd")

var frames := 0
var began := 0


class Eater extends Node:
	func _input(_event: InputEvent) -> void:
		get_viewport().set_input_as_handled()


func _axis(value: float) -> void:
	var event := InputEventJoypadMotion.new()
	event.axis = JOY_AXIS_LEFT_X
	event.axis_value = value
	Input.parse_input_event(event)


func _button(pressed: bool) -> void:
	var event := InputEventJoypadButton.new()
	event.button_index = JOY_BUTTON_A
	event.pressed = pressed
	Input.parse_input_event(event)


func _initialize() -> void:
	InputMap.add_action("steer_left", 0.5)
	InputMap.add_action("steer_right", 0.5)
	var right := InputEventJoypadMotion.new()
	right.axis = JOY_AXIS_LEFT_X
	right.axis_value = 1.0
	InputMap.action_add_event("steer_right", right)
	var left := InputEventJoypadMotion.new()
	left.axis = JOY_AXIS_LEFT_X
	left.axis_value = -1.0
	InputMap.action_add_event("steer_left", left)
	InputMap.add_action("fire")
	var fire := InputEventJoypadButton.new()
	fire.button_index = JOY_BUTTON_A
	InputMap.action_add_event("fire", fire)
	began = Time.get_ticks_msec()
	var node := Shipcheck.new()
	node.name = "ShipCheck"
	root.add_child(node)
	root.add_child(Eater.new())
	var devices := [{"id": "pad", "kind": "gamepad", "controls": [
		{"name": "left_x", "type": "axis", "source": {"joy_axis": JOY_AXIS_LEFT_X}, "applied": {"negative": "steer_left", "positive": "steer_right"}},
		{"name": "button_a", "type": "button", "source": {"joy_button": JOY_BUTTON_A}, "applied": {"action": "fire"}}]}]
	var problems := node.start_session({"folder": OS.get_cmdline_user_args()[0], "stem": "inp", "kinds": ["input", "stability"],
		"input": {"devices": devices, "name": "child"}, "stability": {"resources": [{"id": "ram", "source": "memory_static"}], "interval_ms": 100}})
	if not problems.is_empty():
		print("PROBLEMS ", problems)


func _process(_delta: float) -> bool:
	frames += 1
	if frames == 3:
		_axis(0.3)
	elif frames == 5:
		_axis(0.75)
	elif frames == 7:
		_button(true)
	elif frames == 9:
		_axis(0.0)
		_button(false)
	elif frames >= 14 and Time.get_ticks_msec() - began > 450:
		quit(0)
	return false
