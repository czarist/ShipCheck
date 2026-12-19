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
}


static func codes() -> Array:
	return TEXTS.keys()


## The English sentence of one problem, its code in front: `exporter.file_exists: "a.json" already exists...`.
static func text(problem: Dictionary) -> String:
	var code: String = problem.get("code", "")
	var template: String = TEXTS.get(code, "Unknown problem.")
	return code + ": " + template.format(problem)
