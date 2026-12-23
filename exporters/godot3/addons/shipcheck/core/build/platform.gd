extends Reference
## `build.platform` from the export features of the engine (docs/exporters.md 3.1): `windows-x64`, `windows-x86`,
## `linux-x64`, `linux-x86`. Godot 3.6.3 gives the feature `Windows` or `X11` for the system and `64` or `32` (and
## on Linux `x86_64`) for the word size, as `--export-pack` shows (12.3). A macOS preset gives no architecture
## (`OSX` and `64`: a universal binary can be either), so it maps to "" like any preset that does not map, and the
## member is left out.

const SYSTEMS = {"Windows": "windows", "X11": "linux"}


static func from_features(features) -> String:
	var found := Array(features)
	var system := ""
	for key in SYSTEMS:
		if found.has(key):
			system = SYSTEMS[key]
			break
	if system == "":
		return ""
	if found.has("x86_64") or found.has("64"):
		return system + "-x64"
	if found.has("32") or found.has("x86"):
		return system + "-x86"
	return ""
