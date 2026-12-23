extends SceneTree
## A child process of tests/unit/test_runtime.gd: the runtime node as a game would have it (an autoload
## named ShipCheck), a few frames of the engine's own loop, then a normal quit. It takes no part in the
## capture itself: the node reads the command line (`--shipcheck-capture ...`) and finalises on quit.

const Guard = preload("res://addons/shipcheck/core/capture/guard.gd")
const Shipcheck = preload("res://addons/shipcheck/runtime/shipcheck.gd")

var frames = 0


func _initialize() -> void:
	var node = Shipcheck.new()
	node.name = "ShipCheck"
	root.add_child(node)


func _idle(_delta: float) -> bool:
	frames += 1
	if frames >= 40:
		quit(0)
	return false
