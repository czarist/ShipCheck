extends RefCounted
## `build.platform` from the export features of the engine (docs/exporters.md 3.1): `windows-x64`,
## `linux-x64`, `linux-arm64`, `macos-arm64`. A preset that does not map gives "" and the member is left out.

const SYSTEMS := ["windows", "linux", "macos"]
const ARCHITECTURES := {"x86_64": "x64", "arm64": "arm64", "x86_32": "x86", "arm32": "arm32"}


static func from_features(features: PackedStringArray) -> String:
	var system := ""
	for candidate in SYSTEMS:
		if features.has(candidate):
			system = candidate
			break
	if system == "":
		return ""
	for key in ARCHITECTURES:
		if features.has(key):
			return system + "-" + ARCHITECTURES[key]
	return ""
