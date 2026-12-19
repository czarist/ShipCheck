extends RefCounted
## The English text of every problem code of the core (DECISIONS.md #53: plugin texts stay English, and
## every message carries a stable `exporter.*` code with its parameters, so a later task can translate it).

const TEXTS := {
	"exporter.model_invalid": "The data is not valid: {problem} at \"{pointer}\".",
	"exporter.format_unknown": "\"{format}\" is not one of the seven formats.",
	"exporter.file_too_large": "The file would be {size} bytes, over the limit of {limit} bytes.",
	"exporter.name_invalid": "The file name \"{stem}\" + \"{suffix}\" is not allowed (letters, digits, - and _ only, 1 to 64).",
	"exporter.destination_refused": "The destination \"{destination}\" is outside the chosen folder.",
	"exporter.destination_missing": "The destination folder \"{folder}\" does not exist.",
	"exporter.names_exhausted": "Every name from {first} to {last} is taken; nothing was overwritten.",
	"exporter.file_exists": "\"{name}\" already exists; it is never overwritten.",
	"exporter.write_failed": "Writing \"{name}\" failed at the step \"{step}\" (error {error}); no partial file is left.",
	"exporter.capture_not_requested": "No capture was asked for: start one with a call, the --shipcheck-capture switch or the autostart setting.",
	"exporter.capture_release_blocked": "This is a release build: a capture starts only when the setting shipcheck/capture/allow_in_release is on.",
	"exporter.capture_already_running": "A capture is already running.",
	"exporter.config_invalid": "The setting \"{key}\" is not valid.",
	"exporter.switch_invalid": "The command-line argument \"{argument}\" is not valid.",
	"exporter.scene_id_invalid": "The scene id \"{scene}\" does not match the format of a scene id (a to z, 0 to 9 and _, from 1 to 32, starting with a letter); it is refused, never changed.",
	"exporter.scene_unmapped": "The scene \"{scene}\" is not in the scene table, so no marker was written for it ({count} times).",
	"exporter.frame_dropped": "{count} frame(s) were dropped, reason \"{reason}\": the format would refuse the row, and a row is never edited.",
	"exporter.marker_dropped": "{count} scene marker(s) were dropped, reason \"{reason}\".",
	"exporter.segment_empty": "A file with no frame was not written.",
	"exporter.segments_exhausted": "{max} files were written, the most set for this capture: the capture stopped writing.",
	"exporter.spool_failed": "The spool file failed at the step \"{step}\"; the capture stopped.",
	"exporter.spool_discarded": "The spool file \"{name}\" left by an earlier run was deleted.",
}


static func codes() -> Array:
	return TEXTS.keys()


## The English sentence of one problem, its code in front: `exporter.file_exists: "a.json" already exists...`.
static func text(problem: Dictionary) -> String:
	var code: String = problem.get("code", "")
	var template: String = TEXTS.get(code, "Unknown problem.")
	return code + ": " + template.format(problem)
