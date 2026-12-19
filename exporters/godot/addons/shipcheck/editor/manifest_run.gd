extends RefCounted
## One manifest run for the hook and the command: the settings, the core builder, the messages on the log.

const Builder = preload("res://addons/shipcheck/core/build/builder.gd")
const Messages = preload("res://addons/shipcheck/core/messages.gd")
const Settings = preload("res://addons/shipcheck/editor/manifest_settings.gd")


## Writes the manifest of the build folder `root`; prints what it did and what it left out. Returns 0 when
## the manifest was written, 1 when it was refused (nothing was written).
static func run(root: String, platform: String) -> int:
	var result := Builder.write(Settings.read(root, platform))
	for note in result["notes"]:
		print("shipcheck: " + Messages.text(note))
	for problem in result["problems"]:
		printerr("shipcheck: " + Messages.text(problem))
	if not result["ok"]:
		return 1
	var summary: Dictionary = result["summary"]
	print("shipcheck: manifest written to %s: %d files listed (%d bytes), %d ignored, %d outside the list" % [result["path"], summary["listed"], summary["bytes"], summary["ignored"], summary["unlisted"]])
	return 0
