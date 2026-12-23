extends Reference
## Fixture build folders for the manifest exporter tests (E3, E17): small files made by the test itself, the
## Starfall build of docs/manifest.md 8.1, and `sha256sum` as the independent check of every hash.


static func put(root: String, relative: String, content = "") -> void:
	var path := root.plus_file(relative)
	Directory.new().make_dir_recursive(path.get_base_dir())
	var file := File.new()
	file.open(path, File.WRITE)
	if typeof(content) == TYPE_STRING:
		file.store_buffer(content.to_utf8())
	else:
		file.store_buffer(content)
	file.close()


## `sha256sum` of a file, run in the container: the independent value that the streaming hash must equal.
static func sha256sum(path: String) -> String:
	var output := []
	OS.execute("sha256sum", [path], true, output)
	return str(output[0]).split(" ")[0]


## A shell command in the container (touch, chmod, ln); the exit code.
static func sh(program: String, args: Array) -> int:
	return OS.execute(program, args, true)


## A deterministic file a little over the 1 MiB read chunk of core/hash.gd.
static func big_bytes() -> PoolByteArray:
	var block := PoolByteArray()
	block.resize(4096)
	for i in 4096:
		block[i] = (i * 31 + i / 251) % 256
	var data := PoolByteArray()
	for i in 270:
		data.append_array(block)
	data[1048576] = 7
	return data


## The build of docs/manifest.md 8.1 (each file: the content shown, then LF), plus a log the game writes.
static func starfall(root: String) -> void:
	put(root, "Starfall.exe", "MZ-starfall-executable\n")
	put(root, "Starfall_Data/level0", "level0 needs textures/hero.png audio/theme.ogg audio/sfx_jump.ogg shaders/lit.shader\n")
	put(root, "Starfall_Data/textures/hero.png", "PNG-hero-sprite-v1\n")
	put(root, "Starfall_Data/audio/theme.ogg", "OGG-theme-music\n")
	put(root, "Starfall_Data/audio/sfx_jump.ogg", "OGG-jump\n")
	put(root, "Starfall_Data/shaders/lit.shader", "shader-lit\n")
	put(root, "Starfall_Data/credits.txt", "Thanks for playing\n")
	put(root, "Starfall_Data/Logs/player.log", "a log the game writes at run time\n")


## The settings that make the manifest of docs/manifest.md 8.2 from `starfall`.
static func starfall_config(root: String) -> Dictionary:
	return {
		"root": root,
		"build": {"name": "Starfall", "version": "0.3.1", "platform": "windows-x64"},
		"unexpected_report": true,
		"ignore": ["Starfall_Data/Logs"],
		"rules": [
			{"match": "Starfall.exe", "group": "executable", "critical": true},
			{"match": "Starfall_Data/level0", "group": "data"},
			{"match": "Starfall_Data/textures", "group": "graphics"},
			{"match": "Starfall_Data/audio", "group": "audio"},
			{"match": "Starfall_Data/shaders", "group": "shaders"},
			{"match": "Starfall_Data/credits.txt", "group": "data", "required": false},
		],
		"references": [
			{"match": "Starfall_Data/level0", "paths": ["Starfall_Data/textures/hero.png", "Starfall_Data/audio/theme.ogg", "Starfall_Data/audio/sfx_jump.ogg", "Starfall_Data/shaders/lit.shader"]},
		],
	}
