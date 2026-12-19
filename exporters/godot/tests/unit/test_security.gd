extends "res://tests/case.gd"
## The shipped code (addons/shipcheck) opens no network connection and starts no process (docs/exporters.md
## 5: no network, no telemetry): a scan of its source for the engine classes and calls that would. A scan
## of names, not a proof: it is the check this task can make without the engine running a game.

const ROOT := "res://addons/shipcheck"
const FORBIDDEN := [
	"HTTPRequest", "HTTPClient", "StreamPeerTCP", "StreamPeerTLS", "TCPServer", "PacketPeerUDP", "UDPServer",
	"WebSocketPeer", "WebSocketMultiplayerPeer", "ENetConnection", "ENetMultiplayerPeer", "WebRTC",
	"MultiplayerAPI", "JavaScriptBridge", "OS.execute", "OS.create_process", "OS.create_instance",
	"OS.shell_open", "OS.shell_show_in_file_manager", "OS.kill", "IP.resolve",
]


func _sources(folder: String, found: Array) -> void:
	for name in DirAccess.get_files_at(folder):
		if name.ends_with(".gd") or name.ends_with(".cfg") or name.ends_with(".tscn") or name.ends_with(".tres"):
			found.append(folder.path_join(name))
	for name in DirAccess.get_directories_at(folder):
		_sources(folder.path_join(name), found)


func test_the_shipped_code_has_no_network_and_no_process() -> void:
	var files := []
	_sources(ROOT, files)
	check(files.size() >= 15, "the shipped sources are found (%d)" % files.size())
	for path in files:
		var text := FileAccess.get_file_as_string(path)
		for name in FORBIDDEN:
			check(not text.contains(name), "%s uses %s" % [path, name])


func test_the_shipped_code_has_no_secret_and_no_address() -> void:
	var files := []
	_sources(ROOT, files)
	# No dotted-quad pattern: the version (0.6.0.0) has that shape.
	var patterns := [RegEx.create_from_string("(?i)\\b(https?|wss?|ftp)://"),
		RegEx.create_from_string("(?i)(api[_-]?key|secret|password|token)\\s*[:=]")]
	for path in files:
		var text := FileAccess.get_file_as_string(path)
		for pattern in patterns:
			var hit: RegExMatch = pattern.search(text)
			check(hit == null, "%s has %s" % [path, hit.get_string() if hit != null else ""])
