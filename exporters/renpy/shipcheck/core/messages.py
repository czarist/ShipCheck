"""The English text of every problem code of the core (DECISIONS.md #53: plugin texts stay English, and every message
carries a stable `exporter.*` code with its parameters, so a later task can translate it). The same table, in the same
order, as the Godot 4.8 core's messages.gd: a test compares them as text with the 4.8, 3.x and Unreal trees."""

import re

TEXTS = {
    "exporter.model_invalid": "The data is not valid: {problem} at \"{pointer}\".",
    "exporter.format_unknown": "\"{format}\" is not one of the seven formats.",
    "exporter.file_too_large": "The file would be {size} bytes, over the limit of {limit} bytes.",
    "exporter.name_invalid": "The file name \"{stem}\" + \"{suffix}\" is not allowed (letters, digits, - and _ only, 1 to 64).",
    "exporter.destination_refused": "The destination \"{destination}\" is outside the chosen folder.",
    "exporter.destination_missing": "The destination folder \"{folder}\" does not exist.",
    "exporter.names_exhausted": "Every name from {first} to {last} is taken; nothing was overwritten.",
    "exporter.file_exists": "\"{name}\" already exists; it is never overwritten.",
    "exporter.write_failed": "Writing \"{name}\" failed at the step \"{step}\" (error {error}); the file was not published. The temporary file is removed; if that fails too, exporter.cleanup_failed follows.",
    "exporter.capture_not_requested": "No capture was asked for: start one with a call, the --shipcheck-capture switch or the autostart setting.",
    # Never emitted by the Ren'Py seam, which says `exporter.release_blocked` (ENGINE_TEXTS) with its own wording: the shared table
    # must keep the codes and texts of the other cores in the same order (the parity test), so the entry stays.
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
    "exporter.event_dropped": "{count} record(s) were dropped, reason \"{reason}\": an input row the format would refuse, or an input call or a sound or visual record that the full game-thread queue refused (queue_full); a dropped record is never edited or kept.",
    "exporter.counter_invalid": "The counter {position} (\"{id}\") is not valid: {reason}.",
    "exporter.counter_unavailable": "The counter \"{id}\" reads \"{source}\", which Godot cannot measure here (the renderer is a dummy under the headless display server); nothing was started.",
    "exporter.input_mapping_invalid": "The input mapping of the device \"{device}\", control \"{control}\" is not valid: {reason}.",
    "exporter.input_action_missing": "The input action \"{action}\" of the device \"{device}\", control \"{control}\" is not in the InputMap; nothing was started.",
    "exporter.hook_output_unsupported": "The export wrote \"{path}\", which is not a pack (.pck or .zip): the manifest is not written on export for it, run the manifest command after the export.",
    "exporter.cue_role_missing": "The cue \"{cue}\" has no role: the developer says \"gameplay\" or \"flavor\" for every cue, the exporter never decides it; nothing was started.",
    "exporter.cue_event_dropped": "{count} sound or visual event(s) were dropped, reason \"{reason}\": the format would refuse the row, and a row is never edited.",
    "exporter.direction_mismatch": "{count} sound(s) of the cue \"{cue}\" were dropped: a directional cue needs a direction from 1 to 8 and any other cue needs 0; a row is never edited.",
    "exporter.mark_invalid": "The mark \"{key}\" on the node \"{path}\" is not valid (a wrong type, a kind that the format does not have, a colour that is not #rrggbb, or a value the format refuses); nothing was written.",
    "exporter.id_too_long": "The id of the element \"{path}\" is {length} characters, over the limit of {limit}; ids are never shortened, give the node a shorter one with the mark \"id\"; nothing was written.",
    "exporter.id_invalid": "The id of the element \"{path}\" does not match the id grammar of the format (letters, digits and _ . / : -, from 1 to 64, starting with a letter or digit); ids are never rewritten, give the node one with the mark \"id\"; nothing was written.",
    "exporter.element_unmarked": "{count} node(s) of the class \"{class}\" were left out because neither a mark nor the class table says what they are, the first is \"{element}\"; mark them or set the mark \"skip\".",
    "exporter.element_assumed": "{count} node(s) of the class \"{class}\" were exported as \"{kind}\" by the class table, not by a mark.",
    "exporter.background_unknown": "{count} element(s) were left out because the colour behind them is not known (reason \"{reason}\"), the first is \"{element}\"; declare it with the mark \"bg\" or the setting \"backdrop\".",
    "exporter.element_unresolved": "{count} element(s) were left out because the engine gave no usable value (reason \"{reason}\"), the first is \"{element}\"; declare it with a mark.",
    "exporter.layout_unstable": "{count} element(s) of the layout \"{screen}\" moved between the last two frames, the first is \"{element}\": the layout may not be final; raise the setting \"frames\".",
    "exporter.limit_elements": "The layout \"{screen}\" has {count} elements, over the limit of {limit} the format allows in one; nothing was written.",
    "exporter.limit_interactive": "The layout \"{screen}\" has {count} interactive elements, over the limit of {limit} the format allows in one; nothing was written.",
    "exporter.limit_exports": "The export needs {count} files, over the {limit} the format allows per run; nothing was written.",
    "exporter.strict_failed": "Strict mode: {count} omission(s) or unstable element(s) were counted, so nothing was written.",
    "exporter.resource_unreadable": "\"{path}\" could not be loaded as a scene or theme; nothing was written.",
    "exporter.rollover_forced": "{count} file(s) ended at a cap (\"{reason}\"), not at a quiet moment: a sound and its visual may be in two files, so the backend may report a gap at the seam.",
    "exporter.cleanup_failed": "The temporary file \"{name}\" could not be removed (error {error}); remove it by hand.",
}

# The codes only the Ren'Py exporter has (docs/exporters.md 14.5): kept apart from TEXTS, whose codes and order a test compares
# with the other trees, so a code of the engine's own never breaks that comparison.
ENGINE_TEXTS = {
    "exporter.release_blocked": "This build is not a developer build (config.developer is false): a capture starts only when the setting release_capture is on; nothing was started.",
    "exporter.out_missing": "No output folder was given and this is not a developer build: give one with --out or the setting out_dir; nothing was written.",
    "exporter.cue_file_unmapped": "{count} sound file(s) with no entry in the cue table were not written, the first is \"{file}\"; add them to the settings \"files\" or \"prefixes\", or call shipcheck.cue.",
    "exporter.internal_error": "The capture stopped after an unexpected error ({error}); the game goes on and nothing more is recorded.",
    "exporter.source_unavailable": "The counter \"{id}\" reads \"{source}\", which this platform cannot measure; nothing was started.",
    # The shared `exporter.destination_refused` says "outside the chosen folder", which is wrong for a folder under `game/` (E32, R4): the
    # Ren'Py seam refuses a destination in the game folder, or any destination when the game folder is not known, with its own code.
    "exporter.destination_in_game": "The destination \"{destination}\" is the game folder, below it, or cannot be told apart from it (the game folder is not known); that folder is packed into builds and is never written to: choose an absolute folder outside game/.",
    # EX-54: the ids of the Ren'Py elements are derived from the render path without its structure-only segments; two elements of one screen that
    # come out with the same id are refused, never merged or numbered. The other trees take ids from the game's own names, so the code is Ren'Py's.
    "exporter.id_collision": "The elements \"{path}\" and \"{other}\" both get the id \"{id}\"; ids are never merged or numbered, give one of them an id with the screen-language id or the mark \"id\"; nothing was written.",
    # E59: the time limit of one declared screen of the UI export, and a screen whose action leaves the export. Only the Ren'Py export runs the
    # game's screens live in an interaction, so the codes are its own.
    "exporter.screen_timeout": "The screen \"{screen}\" did not finish within {limit} seconds (setting ui_screen_timeout) and was stopped; the export fails and writes no file.",
    "exporter.screen_stuck": "The screen \"{screen}\" did not finish within {limit} seconds (setting ui_screen_timeout) and the engine has not come back from it, so it may be impossible to stop from inside the game: end the run from outside if it does not end by itself; screens still waiting: {rest}.",
    "exporter.screen_left": "The screen \"{screen}\" handed the game back to the engine ({error}) while the export showed or hid it: the export ends without a file; screens not reached: {rest}.",
    "exporter.screen_failed": "The screen \"{screen}\" raised an error ({error}) while it was shown or hidden (an action that starts a second interaction does too): the export ends without a file; screens not reached: {rest}.",
    # Not a problem: the one line of a successful `shipcheck_manifest` (E32, R4), in the log of the developer's CI. The code is stable like the others.
    "exporter.manifest_written": "The manifest \"{name}\" was written to \"{folder}\": {listed} file(s) listed, {walked} file(s) walked, {bytes} bytes in the listed files.",
}

_PARAMETER = re.compile(r"\{([A-Za-z0-9_]+)\}")


def codes():
    return list(TEXTS.keys()) + list(ENGINE_TEXTS.keys())


def text(problem):
    """The English sentence of one problem, its code in front: `exporter.file_exists: "a.json" already exists...`."""
    code = problem.get("code", "")
    template = TEXTS.get(code) or ENGINE_TEXTS.get(code, "Unknown problem.")

    def fill(found):
        key = found.group(1)
        return str(problem[key]) if key in problem else found.group(0)

    return code + ": " + _PARAMETER.sub(fill, template)
