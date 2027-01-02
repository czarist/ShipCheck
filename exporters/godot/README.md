# ShipCheck exporters for Godot

A Godot 4 plugin (GDScript, MIT) that writes the input files of the ShipCheck QA modules from inside your project: the build manifest, the performance capture, the session stability series, the input sequence recording, the audio cue log, the UI contrast export and the layout stress export. You then give the files, or the folder that holds them, to ShipCheck. The plugin reads what Godot already knows and asks you only for what the engine cannot know (which sounds matter, which buttons are interactive, your budget, your resolution matrix). It never guesses those.

It opens no network connection, sends no telemetry, reads no account or key, ships no third-party code and never runs or changes a build. Every file it writes stays inside the folder you choose.

## Which Godot, which ShipCheck

- **Tested:** Godot 4.8-stable, the official Linux build, headless, in a container. Other Godot versions and Windows are **not tested**: they may work, they are not claimed.
- **Needs:** ShipCheck 0.6.0.0 or later (the first release that reads all seven formats). The plugin writes `formatVersion` 1 of each format and never a newer one; a ShipCheck that does not read it says so with one finding.

## Install

1. Unzip `shipcheck-godot-<version>.zip` into the root of your project, so that you get `res://addons/shipcheck/`. (From the repository: copy `exporters/godot/addons/shipcheck/`.)
2. Project > Project Settings > Plugins > enable **ShipCheck exporters**. This adds the export hook of the build manifest and the tool menu entry "ShipCheck: export UI contrast and layout stress".
3. For the runtime captures (performance, stability, input, audio) add an autoload: Project > Project Settings > Globals (Autoload), name `ShipCheck`, path `res://addons/shipcheck/runtime/shipcheck.gd`.
4. Set the `shipcheck/...` settings you need (below). They are engine settings in `project.godot`, not a ShipCheck format; no backend reads them.

## What it writes, and how you run it

| Input | How | Where the files go |
| --- | --- | --- |
| Build manifest (`shipcheck.manifest.json`) | A pack export with the setting `shipcheck/manifest/write_on_export`, or, for an executable build, the command below in your CI after the export | Into the build folder (the manifest must sit in the folder, not beside a zip) |
| UI contrast, layout stress | The command below, or the tool menu entry | `shipcheck-out/` in the project, or `--ui-out` |
| Performance, stability, input, audio | A call (`ShipCheck.start_session`), the switch `--shipcheck-capture` or the setting `shipcheck/capture/autostart` during a play session | `user://shipcheck/` (`shipcheck/capture/output_folder`) |

```text
godot --headless --path <project> --script res://addons/shipcheck/editor/write_manifest.gd -- --manifest-folder=<build folder>
godot --headless --path <project> --script res://addons/shipcheck/editor/write_ui.gd -- [--ui-out=<folder>] [--formats=ui_contrast,layout_stress] [--strict]
```

Exit code 0 written, 1 refused (nothing of that file is written; the reason is on stderr), 2 a wrong argument. Use the command, not the menu entry, for a game that fills its UI from scripts: the editor does not run scripts that are not `@tool`.

Files are named `<session>-<nnn>.<suffix>` and are never overwritten (a name that exists gets the next counter). Point ShipCheck at the folder: it finds the files at any depth by their suffix.

## Settings

All under `shipcheck/`. The full lists, with the exact value shapes, are in the comments at the top of `runtime/shipcheck.gd` (captures), `editor/manifest_settings.gd` (manifest) and `editor/ui_settings.gd` (UI exports).

| Group | Keys |
| --- | --- |
| `capture/` | `autostart`, `allow_in_release`, `kinds`, `output_folder`, `session_name`, `max_segments`, `scenes`, `budget`, `name`, `hardware` |
| `stability/` | `resources`, `interval_ms`, `warmup_ms`, `name`, `build` |
| `input/` | `devices`, `name`, `profile` |
| `audio/` | `cues`, `visuals`, `table`, `window_ms`, `name`, `build` |
| `manifest/` | `write_on_export`, `build_name`, `build_version`, `build_platform`, `rules`, `list`, `ignore`, `unexpected_report`, `references` |
| `ui/` | `screens`, `themes`, `reference_resolution`, `resolutions`, `safe_area`, `frames`, `backdrop`, `strict`, `stem`, `name`, `build`, `output_folder` |

What you must declare, because ShipCheck's formats have no default for it and the plugin never invents one: the `gameplay` or `flavor` role and the alternatives of every audio cue; the kind and unit of every stability resource, its growth limit and the warm-up; the screen, scene and resource ids; the mapping of controls to your game's actions; the budget; the reference resolution, the resolution matrix and the safe area; the `critical`, `required` and `group` of build files; and the UI marks (`shipcheck_contrast`, `shipcheck_layout`, `shipcheck_interactive`, and so on) on nodes the class table does not cover. An id that does not fit the format is refused, never rewritten. A label that ends up empty is left out, never written as an empty string.

## Limits

- The capture keeps its own copy of the tables you give it at start (scenes, budget, metrics, cues, visuals, devices, resources), so changing your dictionaries and arrays during a capture changes nothing. Do not change a table from another thread while the start call runs: that is not protected and can fail with an engine error.
- Every file is at most 8 MiB and inside its format's limits; the plugin checks before it writes, and a refused file is not written at all.
- A runtime capture holds bounded memory (a few thousand rows, then a spool file) however long the session. It rolls over to a new file before a cap and stops after the number of files the backend judges (6, and 3 for a stability series; `shipcheck/capture/max_segments` lowers it). The backend judges each file alone, so a sustained low-FPS window, a cue and its visual or a trend cannot cross a file.
- An audio log is cut at a quiet moment from 90% of a cap and forced at 100% (`exporter.rollover_forced` says so, because a forced cut can show a false finding at the seam).
- A manifest lists at most 100000 files; for a bigger build name the files to list with `shipcheck/manifest/list`.
- The UI exports: 1000 elements and 256 interactive per layout, 5000 per contrast file, 120 layouts per layout file, at most four files per run.
- Frames, samples and rows the format would refuse are dropped and counted (`exporter.*` codes), never edited.

## Privacy and the release build

A capture starts only when asked. In a release build it also needs `shipcheck/capture/allow_in_release`; without it the plugin does nothing there. No file holds an absolute path, a user name, a machine name or a wall-clock time (a file name may carry the start date and time). `hardware` is written only when you set it.

## What is not proved

- Only Godot 4.8-stable headless on Linux was run. No real window, renderer, gamepad, audio device or Windows machine: real draw-call numbers (the headless renderer is a dummy), real frame times, real fonts and text metrics, and the editor menu entry in a real editor window are not proved.
- The export hook is proved for a **pack** export (`.pck`, `.zip`). Whether an executable is final when the hook runs is not proved: use the command after the export.
- There is no automatic hook for sounds (Godot has no signal for the start of a sound): your game calls `ShipCheck.cue` and `ShipCheck.visual`.
- UI exports read Godot's own numbers, never pixels: a background that is an image or a gradient, siblings drawn behind an element, hover and focus states the scene is not in, rich-text colours and the order of `CanvasLayer`s are not read; such elements are left out and counted, never guessed.
- The files are what the engine reports and what you declared. ShipCheck judges what the file says; it cannot tell whether it is true.
- A round trip of the fixture project through a real ShipCheck backend is planned in the repository (task X20) and is not part of this package.

## Licence

MIT, the same as ShipCheck (`LICENSE`). No third-party code is included (`NOTICE.txt`).
