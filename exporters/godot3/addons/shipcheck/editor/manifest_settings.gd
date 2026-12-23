extends Reference
## The settings of the build manifest, read from the project settings into the plain config of
## core/build/builder.gd. Engine-native configuration, not a ShipCheck format (docs/exporters.md 4.2):
##   shipcheck/manifest/write_on_export    bool, false: the export hook writes the manifest after a pack export
##   shipcheck/manifest/build_name         String: `build.name`; empty means application/config/name
##   shipcheck/manifest/build_version      String: `build.version`; empty means application/config/version
##   shipcheck/manifest/build_platform     String: `build.platform`; empty means the one the export gives
##   shipcheck/manifest/rules              Array of {match, group, critical, required}
##   shipcheck/manifest/list               Array of patterns: list only these files
##   shipcheck/manifest/ignore             Array of paths: not listed, never reported as unexpected
##   shipcheck/manifest/unexpected_report  bool, false
##   shipcheck/manifest/references         Array of {match, paths}

const SETTINGS = "shipcheck/manifest/"


## The config for the build folder `root`; `platform` is the one the export gave ("" when unknown).
static func read(root: String, platform: String) -> Dictionary:
	var labels := {}
	labels["name"] = _text("build_name", str(_application("application/config/name")))
	labels["version"] = _text("build_version", str(_application("application/config/version")))
	labels["platform"] = _text("build_platform", platform)
	var found := {"root": root, "build": labels, "unexpected_report": bool(_setting("unexpected_report", false))}
	for key in ["rules", "list", "ignore", "references"]:
		found[key] = _array(_setting(key, []))
	return found


static func _application(key: String):
	return ProjectSettings.get_setting(key) if ProjectSettings.has_setting(key) else ""


static func _setting(key: String, fallback):
	if not ProjectSettings.has_setting(SETTINGS + key):
		return fallback
	return ProjectSettings.get_setting(SETTINGS + key)


static func _text(key: String, fallback: String) -> String:
	var value := str(_setting(key, ""))
	return value if value != "" else fallback


## An Array setting as plain data (a packed array becomes an Array; the integers of a project file are ints
## already); a value of another type is passed on as it is, and the builder refuses it with
## `exporter.config_invalid`.
static func _array(value):
	if typeof(value) == TYPE_STRING_ARRAY:
		return Array(value)
	return value
