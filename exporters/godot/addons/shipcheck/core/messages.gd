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
	"exporter.build_folder_missing": "The build folder \"{folder}\" does not exist.",
	"exporter.path_invalid": "The build holds a file whose path cannot be listed in a manifest: \"{path}\" (a control character, a backslash, or over 1024 code points); nothing was written.",
	"exporter.limit_files": "The manifest would list more than {limit} files, the most the format allows: name what to list with the setting \"list\" (the critical and required files); nothing was written.",
	"exporter.file_unreadable": "\"{path}\" could not be read, so it could not be hashed; nothing was written.",
	"exporter.reference_missing": "\"{file}\" declares the reference \"{target}\", which is not in the build folder ({count} such references); nothing was written.",
	"exporter.pattern_unmatched": "{count} pattern(s) in the settings matched no file of the build, the first is \"{pattern}\".",
	"exporter.link_skipped": "{count} link(s) in the build folder were not followed and are not listed, the first is \"{path}\".",
	"exporter.platform_omitted": "The platform \"{platform}\" is not a valid build.platform, so the member was left out.",
	"exporter.sample_dropped": "{count} sample(s) were dropped, reason \"{reason}\": the format would refuse the row, and a row is never edited.",
	"exporter.event_dropped": "{count} input row(s) were dropped, reason \"{reason}\": the format would refuse the row, and a row is never edited.",
	"exporter.counter_invalid": "The counter {position} (\"{id}\") is not valid: {reason}.",
	"exporter.counter_unavailable": "The counter \"{id}\" reads \"{source}\", which Godot cannot measure here (the renderer is a dummy under the headless display server); nothing was started.",
	"exporter.input_mapping_invalid": "The input mapping of the device \"{device}\", control \"{control}\" is not valid: {reason}.",
	"exporter.input_action_missing": "The input action \"{action}\" of the device \"{device}\", control \"{control}\" is not in the InputMap; nothing was started.",
	"exporter.hook_output_unsupported": "The export wrote \"{path}\", which is not a pack (.pck or .zip): the manifest is not written on export for it, run the manifest command after the export.",
	"exporter.cue_role_missing": "The cue \"{cue}\" has no role: the developer says \"gameplay\" or \"flavor\" for every cue, the exporter never decides it; nothing was started.",
	"exporter.cue_event_dropped": "{count} sound or visual event(s) were dropped, reason \"{reason}\": the format would refuse the row, and a row is never edited.",
	"exporter.direction_mismatch": "{count} sound(s) of the cue \"{cue}\" were dropped: a directional cue needs a direction from 1 to 8 and any other cue needs 0; a row is never edited.",
	"exporter.rollover_forced": "{count} file(s) ended at a cap (\"{reason}\"), not at a quiet moment: a sound and its visual may be in two files, so the backend may report a gap at the seam.",
}


static func codes() -> Array:
	return TEXTS.keys()


## The English sentence of one problem, its code in front: `exporter.file_exists: "a.json" already exists...`.
static func text(problem: Dictionary) -> String:
	var code: String = problem.get("code", "")
	var template: String = TEXTS.get(code, "Unknown problem.")
	return code + ": " + template.format(problem)
