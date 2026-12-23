extends "res://tests/case.gd"
## The shipped code (addons/shipcheck) opens no network connection and starts no process (docs/exporters.md
## 5, 12.6: no network, no telemetry): a scan of its source for the engine classes and calls that would. A scan
## of names, not a proof. The 3.x class names are checked against ClassDB, so the list names real classes
## and not the author's recollection (12.6, "U" until this test).

const ROOT = "res://addons/shipcheck"
## Classes of Godot 3.6.3 that reach a network or another process.
const CLASSES = [
	"HTTPClient", "HTTPRequest", "StreamPeerTCP", "StreamPeerSSL", "TCP_Server", "PacketPeerUDP", "UDPServer",
	"WebSocketClient", "WebSocketServer", "NetworkedMultiplayerENet", "WebRTCPeerConnection", "MultiplayerAPI",
]
const CALLS = [
	"JavaScript", "OS.execute", "OS.shell_open", "OS.kill", "OS.native_video", "IP.resolve_hostname",
	"IP.get_local_addresses", "OS.create_process",
]


func _sources(folder: String, found: Array) -> void:
	for name in names(folder):
		if name.ends_with(".gd") or name.ends_with(".cfg") or name.ends_with(".tscn") or name.ends_with(".tres"):
			found.append(folder.plus_file(name))
	for name in names(folder, true):
		_sources(folder.plus_file(name), found)


func test_the_listed_network_classes_exist_in_this_engine() -> void:
	for name in CLASSES:
		check(ClassDB.class_exists(name), name + " is a class of Godot 3.6.3")
	check(not ClassDB.class_exists("HTTPRequestX"), "and a made-up name is not")


func test_the_shipped_code_has_no_network_and_no_process() -> void:
	var files := []
	_sources(ROOT, files)
	check(files.size() >= 15, "the shipped sources are found (%d)" % files.size())
	for path in files:
		var text := read_text(path)
		for name in CLASSES + CALLS:
			check(text.find(name) == -1, "%s uses %s" % [path, name])


func test_the_shipped_code_has_no_secret_and_no_address() -> void:
	var files := []
	_sources(ROOT, files)
	# No dotted-quad pattern: the version (0.6.0.0) has that shape.
	var patterns := [regex("(?i)\\b(https?|wss?|ftp)://"), regex("(?i)(api[_-]?key|secret|password|token)\\s*[:=]")]
	for path in files:
		var text := read_text(path)
		for pattern in patterns:
			var hit: RegExMatch = pattern.search(text)
			check(hit == null, "%s has %s" % [path, hit.get_string() if hit != null else ""])


func test_every_shipped_script_loads() -> void:
	# A GDScript 1 parse error (a built-in name used as an identifier, a method Godot 3 lacks) leaves a script
	# that cannot be instanced; the run also fails on the SCRIPT ERROR line, this names the file.
	var files := []
	_sources(ROOT, files)
	var loaded := 0
	for path in files:
		if path.ends_with(".gd"):
			var script = load(path)
			check(script != null and script.can_instance(), path + " loads")
			loaded += 1
	check(loaded >= 15, "scripts loaded (%d)" % loaded)
