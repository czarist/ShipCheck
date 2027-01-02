# ShipCheck exporters for Godot 3.x

A Godot 3 plugin (GDScript 1, MIT) that writes the input files of the ShipCheck QA modules from inside your project: the build manifest, the performance capture, the session stability series, the input sequence recording, the audio cue log, the UI contrast export and the layout stress export. You then give the files, or the folder that holds them, to ShipCheck. The plugin reads what Godot already knows and asks you only for what the engine cannot know (which sounds matter, which buttons are interactive, your budget, your resolution matrix). It never guesses those.

It opens no network connection, sends no telemetry, reads no account or key, ships no third-party code and never runs or changes a build. Every file it writes stays inside the folder you choose.

This is the Godot **3.x** plugin. For Godot 4 use `shipcheck-godot-<version>.zip`: both plugins use the folder `addons/shipcheck`, so one project holds one of them (one engine per project). The files the two write follow the same formats, byte for byte wherever the same data goes in.

## Which Godot, which ShipCheck

- **Tested:** Godot 3.6.3-stable, the official Linux build, the headless server binary, in a container. Other 3.x versions (3.5, 3.4 and older), Windows, macOS, the GLES2 and GLES3 renderers on a real display are **not tested**: they may work, they are not claimed.
- **Needs:** ShipCheck 0.6.0.0 or later (the first release that reads all seven formats). The plugin writes `formatVersion` 1 of each format and never a newer one; a ShipCheck that does not read it says so with one finding.

## Install

1. Unzip `shipcheck-godot3-<version>.zip` into the root of your project, so that you get `res://addons/shipcheck/`. (From the repository: copy `exporters/godot3/addons/shipcheck/`.)
2. Project > Project Settings > Plugins > set **ShipCheck exporters** to Active. This adds the export hook of the build manifest and the menu entry Project > Tools > "ShipCheck: export UI contrast and layout stress".
3. For the runtime captures (performance, stability, input, audio) add an autoload: Project > Project Settings > AutoLoad, name `ShipCheck`, path `res://addons/shipcheck/runtime/shipcheck.gd`.
4. Set the `shipcheck/...` settings you need (below). They are engine settings in `project.godot`, not a ShipCheck format; no backend reads them. Godot 3 writes an array of dictionaries and a `Vector2` as Variant text; see `fixture-project/project.godot` in the repository for a complete example.

## What it writes, and how you run it

| Input | How | Where the files go |
| --- | --- | --- |
| Build manifest (`shipcheck.manifest.json`) | A **pack** export (`.pck`, `.zip`) with the setting `shipcheck/manifest/write_on_export`, or, for an executable build, the command below in your CI after the export | Into the build folder (the manifest must sit in the folder, not beside a zip) |
| UI contrast, layout stress | The command below, or the tool menu entry | `shipcheck-out/` in the project, or `--ui-out` |
| Performance, stability, input, audio | A call (`ShipCheck.start_session`), the switch `--shipcheck-capture` after `--`, or the setting `shipcheck/capture/autostart` during a play session | `user://shipcheck/` (`shipcheck/capture/output_folder`) |

```text
godot --path <project> --script res://addons/shipcheck/editor/write_manifest.gd -- --manifest-folder=<build folder>
godot --path <project> --script res://addons/shipcheck/editor/write_ui.gd -- [--ui-out=<folder>] [--formats=ui_contrast,layout_stress] [--strict]
```

Exit code 0 written, 1 refused (nothing of that file is written; the reason is on stderr), 2 a wrong argument. Godot 3 has no `--headless` flag: on a server without a display use the headless server build of the engine (as the test image does), or run the command with a display. Use the command, not the menu entry, for a game that fills its UI from scripts: the editor does not run scripts that are not `tool`.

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

What you must declare, because ShipCheck's formats have no default for it and the plugin never invents one: the `gameplay` or `flavor` role and the alternatives of every audio cue; the kind and unit of every stability resource, its growth limit and the warm-up; the screen, scene and resource ids; the mapping of controls to your game's actions; the budget; the reference resolution, the resolution matrix and the safe area; the `critical`, `required` and `group` of build files; and the UI marks on nodes the class table does not cover. An id that does not fit the format is refused, never rewritten. A label that ends up empty is left out, never written as an empty string.

### UI marks in Godot 3

Godot 3 has no `metadata/...` property in the inspector for a node's marks. A mark is node **metadata** named `shipcheck_<name>` (`shipcheck_id`, `shipcheck_contrast`, `shipcheck_fg`, `shipcheck_bg`, `shipcheck_weight`, `shipcheck_layout`, `shipcheck_interactive`, `shipcheck_skip`, and so on), set with `set_meta` in a `tool` script, or written into the `.tscn` as `__meta__ = { "shipcheck_id": "play_button" }` (an integer stays an integer). The same marks as the Godot 4 plugin, with the same meaning.

## Differences from the Godot 4 plugin

- **Font size and weight.** The default font of Godot 3 is a 14 px bitmap font; a `DynamicFont` has its `size`. The exported `sizePx` is that size times the node's own scale (`rect_scale`, an absolute value): scale a label by 2 to get "large text" with the default font. The weight is 400 unless the mark `shipcheck_weight` says otherwise (a bitmap font has no weight).
- **Links.** `Directory` has no `is_link`, but the operating system resolves `..` physically, so the walk can tell where a folder really is: a folder is walked only when its real parent is the folder it was found in or, climbing `..` from it, the build root. A link to a folder **outside** the build (or back over the root) is refused: its files are never listed and `exporter.link_skipped` counts it. A link to a folder **inside** the build is followed (its files are listed under both names). A link to a **file** cannot be told in Godot 3.6.3 and is hashed as the file it names, so a file link that points outside the build is not stopped. A loop that stays inside the build ends in `exporter.file_unreadable` at the kernel's symlink depth. Folders are identified by their modification time, the number of their entries and two order-free sums over the hashes of the entry names (no inode is available, and no list of names is held, so a folder of a million ignored files costs no memory); a foreign folder with the same time, count and both sums would be taken for the real parent, which is negligible but not exact.
- **Platform.** The platform of a manifest comes from the export features of a pack export (`Windows`, `X11`, with `64` or `32`); the macOS export has no architecture feature, so the platform is left out (and counted as `exporter.platform_omitted`) unless you set `shipcheck/manifest/build_platform`.
- **Layout.** There is no `SubViewport`: each screen is laid out in a `Viewport` of the size of the resolution, never drawn, and read after the number of frames in `shipcheck/ui/frames`.
- **Input sources.** The port reads each mapped source from `Input` by its number, so it takes only the numbers that the engine tells apart and a joypad driver can report: `joy_axis` 0 to 9, `joy_button` 0 to 127, `joy_device` 0 to 15, `mouse_button` 1 to 32, `physical_key` 1 to 33554430 (`KEY_UNKNOWN` is what every unmapped key reports, and 0 is no key). A virtual pad that the game itself injects outside these limits is refused too. Anything else is `exporter.input_mapping_invalid` with the reason `source_invalid`.
- **Integers.** Godot 3 has no integer vectors: a size written as `Vector2` is rounded down to whole pixels. Sessions use 64-bit integers (`OS.get_ticks_usec`, `Performance`).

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

- Only Godot 3.6.3-stable headless on Linux was run. No real window, renderer, gamepad, audio device, Windows or macOS machine: real draw-call numbers (the headless renderer is a dummy), real frame times, real fonts and text metrics (the default bitmap font only), and the editor menu entry in a real editor window are not proved.
- Godot 3.5 and older, and the other 3.x releases, are not run; some of the engine calls the plugin uses were only checked in 3.6.3.
- A link to a **file** inside the build folder that points outside it: Godot 3.6.3 cannot resolve a file link, so such a file is listed and hashed as if it were part of the build. Check the build folder for stray links, or use the Godot 4 plugin, which skips every link.
- The export hook is proved for a **pack** export (`.pck`, `.zip`). Whether an executable is final when the hook runs is not proved: use the command after the export.
- There is no automatic hook for sounds (Godot has no signal for the start of a sound): your game calls `ShipCheck.cue` and `ShipCheck.visual`.
- UI exports read Godot's own numbers, never pixels: a background that is an image or a gradient (the default theme's buttons and panels are textures, so their background is unknown), siblings drawn behind an element, hover and focus states the scene is not in, rich-text colours and the order of `CanvasLayer`s are not read; such elements are left out and counted, never guessed.
- The files are what the engine reports and what you declared. ShipCheck judges what the file says; it cannot tell whether it is true.
- A round trip of the fixture project through a real ShipCheck backend is planned in the repository (task X26) and is not part of this package.

## Licence

MIT, the same as ShipCheck (`LICENSE`). No third-party code is included (`NOTICE.txt`).
