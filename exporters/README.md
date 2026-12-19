# ShipCheck exporters

Engine exporters that write the seven ShipCheck input files from inside the engine (`docs/exporters.md`, approved, 0.1.3). This folder is the **exporters lane** (`AGENTS.md`, `DECISIONS.md` #51 to #54). Task E1 is the base: the engine-free Godot core and its tests. Task E2 adds the Godot runtime capture and the performance capture. Task E3 adds the build manifest exporter (the walk and hashing core, the export hook for packs, a command for the other builds). Task E4 adds the session stability and input sequence captures, and task E5 the audio cue log capture. The UI formats and Unity come in later E tasks. Nothing here is installed in a game yet.

## Layout

```text
exporters/
  Makefile                         test, unit, version, licenses, build
  docker-compose.exporters.yml     services exporters-godot and exporters-version (project shipcheck)
  conformance/                     engine-free vectors, shared by every engine
    vectors.json                   index: expected document, model, pin, compare (bytes or parsed)
    <format>/*.expected.json       the samples of each format's section 8.2, byte for byte
    <format>/*.model.json          the model that the canonical writer turns into that document
    <format>/invalid.json          models the validator must refuse, with their problems
  godot/
    Dockerfile                     Godot 4.8-stable headless, pinned by SHA-256 and SHA-512
    project.godot                  the test project (not shipped)
    addons/shipcheck/core/         the engine-free core: the shipped GDScript
    addons/shipcheck/core/capture/ the runtime capture core (E2 to E5): guard, rollover, spool, session, the captures, the direction helper
    addons/shipcheck/runtime/      the `ShipCheck` autoload node (E2): engine glue over core/capture, outside the gate
    tests/                         runner, unit tests, coverage counter, helpers (not shipped)
    tools/                         run-tests.sh, set-version.sh
```

## Commands

Everything runs in Docker (Compose project `shipcheck`, no network, read-only mounts). Nothing is installed on the host.

| Command | What it does |
| --- | --- |
| `make -C exporters build` | Builds the image `shipcheck-exporters-godot:4.8-stable` once. `test` builds it on first use. |
| `make -C exporters test` | Runs the unit tests, then runs the same tests again on an instrumented copy of the core and applies the coverage gate. Exit 0 only when both pass. |
| `make -C exporters unit` | Runs the unit tests only (about 15 s once the image exists). |
| `make -C exporters version SHIPCHECK_VERSION=0.6.0.0` | Writes the version into `godot/addons/shipcheck/core/version.gd`. It refuses a value that is not `MAJOR.MINOR.PATCH.BUILD`. The root `make version` passes the variable. |
| `make -C exporters licenses` | Prints the shipped dependency inventory in the `DECISIONS.md` #24 format: only the header `# shipcheck-inventory v1`, because the lane ships no third-party code. It runs no container. |

The root `Makefile` does not call this lane until X19 adds it to `LANES`.

The runner exits with 0 when every test passes, 1 when a test fails, 2 when the runner itself broke and 3 when the coverage gate failed. To run one file only: `docker compose -p shipcheck -f exporters/docker-compose.exporters.yml run --rm -T exporters-godot unit --filter test_sink.gd`.

## The core

Every core file is `extends RefCounted` with static functions. It has no `class_name`: files load each other with `preload`. It does not depend on the editor, a scene or a node, so a game, the editor plugin and the tests can all use it.

| File | Role |
| --- | --- |
| `formats/<format>.gd` | One per format. `validate(model)` checks every member, type and limit of the format document. `write(model)` gives the canonical bytes, in the section 8.2 layout. |
| `formats.gd` | Maps the seven ids (`manifest`, `input_sequence`, `performance_budget`, `audio_cues`, `ui_contrast`, `layout_stress`, `session_stability`) to their scripts and file suffixes. |
| `exporter.gd` | `encode(id, model)` validates, then writes. `write(id, model, folder, stem)` also saves the file. `signature()` gives the `x-exporter` label `shipcheck-godot <VERSION>`. |
| `sink.gd` | Writes `<name>.partial` in the destination folder, checks its size, then renames it. A series gets `<stem>-001<suffix>` to `-999`, taking the first free counter. The manifest has a fixed name and is refused when that name is taken. `inside(root, relative)` refuses any destination outside the folder the developer chose. A stale `<name>.partial` left by a crash blocks that final name: a series skips to the next counter, and the manifest is refused with `exporter.file_exists`. The developer deletes the `.partial` file by hand. |
| `check.gd`, `problems.gd`, `text.gd` | Shared checks, the bounded problem list, and the writer pieces (ints written from text, never through a float or a locale). |
| `model.gd`, `hash.gd` | Reads JSON into a model, turning integral floats of at most 2^53 - 1 into ints. Computes SHA-256 of a file in chunks. |
| `messages.gd` | The English text of every code (`DECISIONS.md` #53). |

A **model** is plain data: Dictionaries with the format's member names, Arrays, Strings, ints and bools. It holds no `format` or `formatVersion`, because the writer adds them. An optional member that the model holds is written, `false` included. An empty optional object (`log`, `export`, `session`, ...) is not written. The `x-exporter` label is written only when the model carries it, right after `formatVersion`. The core never adds it on its own; the later E tasks set it in the model from `exporter.gd` `signature()`. Input-sequence `v` values are ints that count millionths. The writer prints them as the shortest decimal (`-0.123456`, `0.005`, `1`). Colours are written in lower case.

### Problem codes

Every problem is a Dictionary with a stable `code` and its parameters. The text comes from `messages.gd`.

| Code | Parameters | When |
| --- | --- | --- |
| `exporter.model_invalid` | `problem`, `pointer` | A validator problem. `problem` is the format's own name (`wrong_type`, `missing_member`, `unknown_member`, `invalid_value`, `too_many_items`, `duplicate_name`, `duplicate_path`, `invalid_path`, `invalid_reference`, `time_order`, `too_deep`, `unsupported_version`, `too_large`). `pointer` is RFC 6901, at most 128 characters. The list holds at most 20 problems, then one `more_problems` with pointer `""`. |
| `exporter.format_unknown` | `format` | The id is not one of the seven. |
| `exporter.file_too_large` | `size`, `limit` | The bytes are over 8 MiB. Nothing is written. |
| `exporter.name_invalid` | `stem`, `suffix` | The stem is not `[A-Za-z0-9_-]{1,64}`, or the suffix is not a format suffix. |
| `exporter.destination_refused` | `destination` | An absolute path, a drive letter, a backslash, or an empty, `.` or `..` segment. |
| `exporter.destination_missing` | `folder` | The folder is not absolute or does not exist. |
| `exporter.names_exhausted` | `first`, `last` | Counters 001 to 999 are all taken. |
| `exporter.file_exists` | `name` | The manifest name is taken. It is never overwritten. |
| `exporter.write_failed` | `name`, `step`, `error` | Open, write, size check, a file that appeared, or the rename failed. The temporary file is removed. |

## The runtime capture (E2)

A capture records a play session into bounded buffers and writes files of the performance capture format (`docs/performance-budget.md`). The logic is in `core/capture/` and has no engine state: every time and counter is an argument, so a test drives it with a synthetic clock and no wall-clock value can reach a file. `runtime/shipcheck.gd` is the thin node that reads the engine and calls it.

| File | Role |
| --- | --- |
| `core/capture/guard.gd` | `decide(requested, debug_build, allow_release)`: nothing starts unless asked, and a release build also needs `allow_release` (EX-13). `parse_switch(args)` reads `--shipcheck-capture`, `--shipcheck-out=<folder below user://>`, `--shipcheck-session=<stem>` and `--shipcheck-max-segments=<1 to 999>`. Any other `--shipcheck-*` argument, or a wrong value, is `exporter.switch_invalid` and the node starts nothing. |
| `core/capture/rollover.gd` | The thresholds: a file is finished at 225000 frames (90% of the cap), 9000 markers, or 6 MiB (header reserve 16 KiB, 28 bytes a marker, the exact digits of every row), 2 MiB under the 8 MiB limit. The number of files per session: 6 (3 for session series, used by E4). |
| `core/capture/spool.gd` | A preallocated `PackedInt64Array` of 4096 rows; when full it goes to `<stem>.perf.shipcheck-spool` as 64-bit integers; read back in order at the end. |
| `core/capture/session.gd` | The start rules, the destination, the files written, the counted notes (`code`, `count`, the first parameter), the stop at the segment cap (EX-14). |
| `core/capture/perf_capture.gd` | `start(config)`, `scene(t, path)`, `frame(t, ft, drawCalls, memory)`, `stop()`. The header and the empty frame list come from the E1 canonical writer, the rows are streamed between them, so the bytes are the writer's bytes (a test plays the section 8.2 sessions and compares with the samples, and re-encodes every file). |
| `runtime/shipcheck.gd` | The autoload `ShipCheck`: `start_session(options)`, `stop_session()`, `mark_scene(path)`, `sample(t, delta)`. `_process` calls `sample` with `Time.get_ticks_usec()` and the frame time; a scene change is read from `SceneTree.current_scene`; leaving the tree or a close request finishes the files. |

**What a capture does, rule by rule**

- **Start and stop.** A call (`start_session`), the switch, or the setting `shipcheck/capture/autostart` is the request. Stop is a call, a close request or the node leaving the tree (a normal quit); the last file is written then. A killed process leaves `*.shipcheck-spool` files, which the next start in that folder deletes and reports (`exporter.spool_discarded`); run one capture per folder at a time.
- **Rows.** `t` is the session clock in microseconds, `ft` is `round(delta / Engine.time_scale * 1000000)` half up, `drawCalls` is `Performance.get_monitor(RENDER_TOTAL_DRAW_CALLS_IN_FRAME)` and `memoryBytes` is `MEMORY_STATIC`, as ints. A row the format would refuse (`t` not strictly increasing, `ft` outside 1 to 60000000, a metric out of range) is dropped and counted as `exporter.frame_dropped` with its reason; a row is never edited. Frames before the first scene marker are written (the format calls them unscoped and the backend reports `frames_without_scene`); a file of two or more scenes that has no marker at all is refused by the format, so its frames are counted as `exporter.frame_dropped` with the reason `no_scene` and no file is written. A wrong `--shipcheck-*` argument starts nothing (`exporter.switch_invalid`); a capture with no frame writes no file (`exporter.segment_empty`).
- **Scenes.** The developer's table maps a scene path to a scene id (`^[a-z][a-z0-9_]{0,31}$`; a bad id is refused, never changed). No table: the whole session is the scene `session` and no marker is written. A scene not in the table writes no marker and is said once (`exporter.scene_unmapped`). Each continuation file starts with a marker for the scene running at its first frame and repeats the budget.
- **Budget and labels.** The budget is copied from `shipcheck/capture/budget` and checked by the E1 validator before the first frame. `name` is cleaned (control characters removed, 120 code points) and left out when empty. `engine` is `godot <major>.<minor> <status>`. `hardware` is written only when the developer sets it. `x-exporter` is `shipcheck-godot <VERSION>`.
- **Files.** `<stem>-<nnn>.perf-capture.json` under `user://<output folder>`, the stem `session-<start date and time>` by default (the wall clock appears in the name only). A destination outside the chosen folder is refused. After 6 files (3 for a series; setting `shipcheck/capture/max_segments`, 1 to 999, default 0 = the backend's number) the capture stops writing and says `exporter.segments_exhausted`; the backend judges the first six files of a run and reports the others as not analysed, and a long session cut into files is judged file by file (a sustained low-FPS window does not cross a file).
- **Draw calls.** Under the headless display server the renderer is a dummy that counts nothing, so `drawCalls` is left out of `metrics` unless the caller names the metrics itself. The tests prove the plumbing there, not the number.

Settings (`ProjectSettings`, engine-native, not a ShipCheck format): `shipcheck/capture/autostart` (false), `allow_in_release` (false), `output_folder` ("shipcheck"), `session_name` ("session"), `max_segments` (0, the number the backend judges), `scenes` (Dictionary), `budget` (Dictionary), `name`, `hardware`. A game registers `addons/shipcheck/runtime/shipcheck.gd` as the autoload `ShipCheck`; the editor plugin that does it comes in a later task.

**Measured on Godot 4.8 headless** (this machine, in the pinned image; a bound, not a promise for a real game): one `frame` call costs about 3 microseconds including the spool writes (11 with the line counter on). A synthetic session of 1.2 million frames wrote 6 files (about 170000 frames, 6 MiB each) and ignored the rest; the session ran in a fresh process and its memory peak rose by about 9.5 MiB (the test bound is 16 MiB; holding every row would add about 38 MB of cells alone), from the finishing of one file. `frame` allocates nothing; a flush of the buffer allocates one 128 KiB copy and a file is built in one array of at most 6 MiB.

## Session stability and input sequence capture (E4)

Both captures sit on the E2 core (session, spools, rollover, guard) and write through the E1 writer. One session may run `performance`, `stability` and `input` together (`--shipcheck-kinds=performance,stability,input`, the setting `shipcheck/capture/kinds`, or `options.kinds`); they start all or nothing, share the stem and differ by file suffix.

| File | Role |
| --- | --- |
| `core/capture/counters.gd` | Parses the declared resources: `id`, `kind`, `unit`, optional `source` (`memory_static`, `video_memory`, `object_count`, `node_count`, `orphan_node_count`, `resource_count`) or a developer counter. |
| `core/capture/stability_capture.gd` | The timer (`tick_due`), `sample(index, t, v)` with strictly rising integer ms, one spool per resource, rollover at 45000 samples per resource, 180000 per file or 6 MiB, 3 files. A sample the format would refuse is dropped and counted (`exporter.sample_dropped`). |
| `core/capture/input_mapping.gd` | Parses the devices and controls: sources `joy_axis`, `joy_button`, `physical_key`, `mouse_button` (optional `joy_device`), `applied` as `{action}`, `{negative, positive}` or `{call: true}`; values to millionths (half away from zero). |
| `core/capture/input_capture.gd` | Rows `[t, d, c, v]` for `events` and `applied`, seed rows at the start of each file, change-only rows, rollover at 450000 rows or 6 MiB, 6 files. A row the format would refuse is dropped and counted (`exporter.event_dropped`). |

The node adds `ShipCheck.counter(id, value)`, `input_value(device, control, value)` and `record_applied(device, control, value)`. Settings: `shipcheck/stability/resources`, `interval_ms` (100 to 60000, default 1000), `warmup_ms`, `name`; `shipcheck/input/devices`, `name`, `profile`; `shipcheck/capture/kinds` (default `["performance"]`).

New problem codes: `exporter.sample_dropped`, `exporter.event_dropped`, `exporter.counter_invalid`, `exporter.counter_unavailable`, `exporter.input_mapping_invalid`, `exporter.input_action_missing`.

Tests: the section 8.2 samples of both formats (complete and broken series, the three recordings) are played through the capture and equal the vectors byte for byte; a child process proves the memory bound (540000 stability samples in 3 files and 1510375 input rows in 6 files, peak growth 6252 KiB and 7870 KiB against a bound of 16 MiB); a second child feeds real `Input.parse_input_event` events while a node marks each one handled. Measured cost: 2.16 microseconds per stability sample, 2.77 per raw input row. Found by the child test: a node added to the tree in a script's `_initialize` runs `_ready` after `start_session`, so `_ready` must not switch processing off, and `window_input` is connected on the first `_process` when the node was not yet inside the tree.

## The audio cue log (E5)

The fourth capture, `audio`, records the sounds and visual events that the game reports and writes files of the audio cue log format (`docs/audio-cues.md`). It sits on the same core (session, spool, guard, rollover) and writes through the E1 writer, with the catalogue repeated in every file.

| File | Role |
| --- | --- |
| `core/capture/audio_capture.gd` | `start(config)`, `cue(t, id, direction)`, `visual(t, id, direction)`, `stop()`. Two spools of `[t, index, d]` rows. A row the format would refuse is dropped and counted, never edited. |
| `core/capture/direction.gd` | `sector(degrees)` (whole degrees clockwise from the facing direction to the sector 1 to 8), `angle` and `from_vectors` (plain floats, the second axis down like Godot 2D; 0 when no angle exists). |
| `core/capture/rollover.gd` | `audio_soft` and `audio_hard`: 90% and 100% of 100000 sounds, 150000 visuals and 6 MiB. |
| `runtime/cue_table.gd` | A `Resource` for the developer's sound table (`cues`, `visuals`). |
| `runtime/shipcheck.gd` | `ShipCheck.cue(id, direction, t)`, `ShipCheck.visual(id, direction, t)`, `direction_2d`, `direction_3d`, `direction_between`. |

**Declare, never guess.** The developer gives the catalogue: for each cue `id`, `role` (`gameplay` or `flavor`, no default), `alternatives` (visual ids, possibly none), and optionally `directional` and `windowMs`; and the visual ids. The sources are the option `audio.cues` and `audio.visuals`, the settings `shipcheck/audio/cues` and `visuals`, or a `CueTable` resource named by `shipcheck/audio/table` (a `.tres`). A cue without a `role` refuses the whole start (`exporter.cue_role_missing`): the exporter never classifies a cue and never defaults it. An alternative that is not a declared visual, a bad id and every other catalogue error are refused by the validator before the first row.

**Calls.** There is no engine-wide hook, so the game calls `ShipCheck.cue("enemy_footstep_near", direction)` where it plays a sound and `ShipCheck.visual("radar_ping", direction)` where it shows the icon, caption or flash. With no audio capture running they do nothing and return false, so they can stay in the game. A directional cue needs a direction from 1 to 8 and any other cue 0, else the call is refused and counted (`exporter.direction_mismatch`); an unknown id, a time out of range or going back in its own array, and a direction over 8 are counted as `exporter.cue_event_dropped` with the reason.

**Direction.** Sectors 1 front, 2 front right, 3 right, 4 back right, 5 back, 6 back left, 7 left, 8 front left; 0 is none. The format has no sector 0 in a direction, so the wrap is 8 to 1: with whole degrees clockwise from the facing direction, -22 to 22 is the front, 23 is the front right, 337 is the front left and 338 is the front. `ShipCheck.direction_2d(listener, source, facing = Vector2.UP)`, `direction_3d(listener_transform, source)` (Godot looks along -Z, +X is right; only the horizontal angle counts) and `direction_between(listener_node, source_node)` (both `Node2D` or both `Node3D`, inside the tree) measure the angle and round it to a whole degree (half away from zero). A source at the listener has no direction: the helper gives 0 and a directional cue then refuses the call, it never invents a sector.

**Rollover is chosen, not forced.** The backend judges a file alone, so a sound at the end of one file and its visual at the start of the next would be reported as uncovered. From 90% of a cap (90000 sounds, 135000 visuals, or 90% of 6 MiB) a file ends at the first event that comes after a quiet moment: more than the largest window of the catalogue after the latest sound or visual (the largest `windowMs`, or the default window `shipcheck/audio/window_ms`, 200, if that is larger; an event exactly one window later still counts as in the window). At 100% of a cap the file ends at the next event whatever the gap and says so (`exporter.rollover_forced`, with the reason `audio_events`, `visual_events` or `bytes`), because the cut may create a false finding at the seam. After 6 files (`shipcheck/capture/max_segments` lowers it) the log stops writing and says `exporter.segments_exhausted`.

**No automatic hook.** In Godot 4.8 `AudioStreamPlayer`, `AudioStreamPlayer2D` and `AudioStreamPlayer3D` have one signal of their own, `finished`; nothing fires when a sound starts. Polling `playing` would miss every sound shorter than the poll and would need a walk of the tree, so no hook and no wrapper node is offered (a test lists the signals, so a Godot that adds one is noticed).

Settings: `shipcheck/audio/cues`, `visuals`, `table`, `window_ms` (200), `name`, `build`. The kind is named `audio` in `--shipcheck-kinds` and `options.kinds`.

New problem codes: `exporter.cue_role_missing`, `exporter.cue_event_dropped`, `exporter.direction_mismatch`, `exporter.rollover_forced`.

Tests: the two section 8.2 sessions are played through `cue` and `visual` with a synthetic clock and equal the vectors byte for byte, with the size and SHA-256 that the document prints; bursts at quiet moments give files of 18 bursts each (cap of 20) where every file is valid alone and every sound has its visual in the same file; the gap edge (exactly one window does not cut, one microsecond more does); forced cuts with their reason; a child process proves the memory bound (650000 bursts, 1080000 rows in 6 files cut at quiet moments, peak growth 6372 KiB against a bound of 16 MiB; a second child with no quiet moment gets 5 forced cuts and files of exactly 100000 sounds); the direction helper at every sector edge and at the wrap; the node's helpers on real `Camera2D`, `Camera3D`, `Node2D` and `Node3D` in the tree. Measured cost: 2.22 microseconds a call with the spool writes.

## The build manifest (E3)

The manifest exporter reads an exported build folder, hashes what it lists and writes `shipcheck.manifest.json` into that folder (`docs/manifest.md`, `docs/exporters.md` 3.1). It never runs, changes or deletes anything of the build, and it never overwrites a manifest (`exporter.file_exists`: clean the folder of the old one).

| File | Role |
| --- | --- |
| `core/build/builder.gd` | `build(config)` gives the model and the problems, `write(config)` also writes through the E1 validator, writer and sink, with `x-exporter` set. Engine-free. |
| `core/build/walk.gd` | The walk: names sorted in each folder, hidden files included, links not followed, an iterative stack. It holds at most the limit plus one path; a file that is only counted (ignored, outside the list) is not kept. |
| `core/build/pattern.gd` | The path patterns of the settings (`*`, `?`, a segment `**`; a pattern also covers what is below a folder it matches). The manifest holds exact paths only. |
| `core/build/platform.gd`, `notes.gd` | `build.platform` from the export features (`windows-x64`, `linux-x64`, ...; no match, no member), and the counted notes. |
| `editor/manifest_hook.gd`, `plugin.gd`, `plugin.cfg` | The export hook (`EditorExportPlugin`), registered by the plugin. Glue, outside the gate. |
| `editor/write_manifest.gd` | The command, for a CI step after the export. Glue, outside the gate. |
| `editor/manifest_settings.gd`, `manifest_run.gd` | Settings into the builder's config; the messages on the log. |

**What it lists.** Every file below the build folder, with `size` and the SHA-256 (streamed in chunks of 1 MiB, never loaded whole), in the ordinal order of the paths, with the format's defaults left out (`required` true, `critical` false, group `default`). Not listed: the manifest at the root, files that `ignore` covers, and, when `list` names a subset, the files outside it. `unexpected` is written only when `unexpected_report` is on or `ignore` is not empty; `build.name` and `build.version` come from the settings or the project (`application/config/name`, `application/config/version`), cleaned and cut, and a label that ends up empty is left out. The file holds no absolute path and no time.

**What it refuses (nothing is written, one code with its parameters).** `exporter.config_invalid` (the first wrong setting), `exporter.build_folder_missing`, `exporter.path_invalid` (a path the manifest cannot hold: never renamed), `exporter.file_unreadable`, `exporter.reference_missing` (a declared reference that is not in the build folder or the manifest's own path, checked before any hashing; the first one and the number of them), `exporter.limit_files` (more than 100000 files to list and no `list` that brings it under), and the E1 validator's own `exporter.model_invalid` (at most 20 problems). What it says and still writes: `exporter.pattern_unmatched`, `exporter.link_skipped`, `exporter.platform_omitted`.

**Settings** (`ProjectSettings`, in the `[shipcheck]` section of `project.godot`, `manifest/...`):

| Key | Meaning |
| --- | --- |
| `write_on_export` | bool, false. The export hook writes the manifest after a pack export. |
| `build_name`, `build_version`, `build_platform` | Labels; empty means the project's name and version and the platform of the export. |
| `rules` | Array of `{match, group, critical, required}`. In order, the last rule that matches a file sets each member. |
| `list` | Array of patterns. Lists only the files they match; `unexpected_report` must stay off. The way to describe a build of more than 100000 files. |
| `ignore` | Array of exact paths or folders: not listed, never reported as unexpected. |
| `unexpected_report` | bool, false (`docs/manifest.md` 3.4). |
| `references` | Array of `{match, paths}`: the files each match needs, as exact paths. |

**The hook never fails the export.** A refused manifest only prints its code on the log and the export still succeeds. A CI that needs a hard failure must use the command (exit 1 on a refusal).

**Command** (for an executable build, and for CI):

```text
godot --headless --path <project> --script res://addons/shipcheck/editor/write_manifest.gd -- --manifest-folder=<build folder>
```

Exit code 0 written, 1 refused (the reason is on stderr), 2 a wrong argument.

**The hook, what was checked.** In the pinned Godot 4.8, headless, without export templates: `--export-pack` runs the plugin, `_export_begin` gives the output path and `_export_end` runs after the pack is complete (its SHA-256 read there equals `sha256sum` of the final file; a test does this with a real export and checks the manifest). The hook therefore writes the manifest only after a `.pck` or `.zip` export. A platform export (an executable) stops without export templates here, so it is **not proved** that the executable is final at `_export_end`, and a platform may change it afterwards: for that use the command.

## Conformance vectors

`conformance/` is the same for every engine (`docs/exporters.md` 4.4). The vectors were made like this:

- **Expected files.** Copied from the output of `infra/scripts/samples.py generate`, which writes the section 8.2 samples. The test pins each of the 13 module files to the size and SHA-256 printed in its format document, read from `docs/` at test time. It also pins the manifest's `starfall` sample, which is compared as parsed content (`docs/manifest.md` 8.2 prints no hash of itself).
- **Models.** Made by `godot/tests/tools/make_models.gd` from the expected documents. A test checks that each model still equals its document.
- **Invalid models.** 395 models in all (`invalid.json`, one file per format), each with the problems it must report. A few must be accepted: the exact limits and the edge shapes.

An invalid case is a base model plus ordered operations:

| Operation | Effect |
| --- | --- |
| `["set", pointer, value]` | Sets a member or an item. The index equal to the length appends. Pointer `""` replaces the model. |
| `["remove", pointer]` | Removes a member or an item. |
| `["fill", pointer, count, item, vary]` | The array becomes `count` copies of `item`. `vary` is a list of `[key, step]`. An int step adds `step * i`. `"suffix"` appends `i`. `"previous"` appends `i - 1` and removes the key from copy 0. Key `""` is the item itself. |

`expect` is a list of `[problem, pointer]`, or `{count, first, last}` for the 20-problem cap. `"model"` replaces the base, for a model that is not an object.

Some limits are too large or too exact to write in JSON, so `tests/unit/test_formats.gd` checks them instead:

- the 1024 code points of a manifest path with its prefix;
- the 500000 references of a manifest;
- the 10000 elements of a layout export;
- an 8 MiB document.

## Coverage

`DECISIONS.md` #52 and `docs/exporters.md` EX-6 apply. No GDScript coverage tool is used. The one found, `godot-code-coverage` (MIT), is a GUT addon: it would add a test framework and has not been proved on 4.8. So the runner counts lines itself (EX-6 (b)):

- `tests/counting/instrument.gd` copies each file of `addons/shipcheck/core/` into the container's work copy. It inserts `__SCC.h(file, line)` before every statement of a function body and writes a map of the counted lines and methods. The repository is never changed.
- A **statement** is a line inside a `func` that starts at bracket depth 0 and is not:
  - a comment or a blank line,
  - an annotation,
  - `elif` or `else`.

  Lines inside brackets or after a `\` belong to the statement above them.
- The instrumenter refuses a source it cannot measure exactly:
  - indentation that has a space (tabs only),
  - line 1 other than `extends RefCounted`,
  - a one-line `func`,
  - a signature over several lines,
  - an inner `class`,
  - `match`,
  - `"""` strings,
  - a string that does not end on its line.

  These rules are tested in `tests/unit/test_instrument.gd`.
- The gate measures three numbers, and each must be at least 80%:

  | Measure | What counts |
  | --- | --- |
  | Lines | Executed statements over all statements. |
  | Methods | Methods with at least one executed line. |
  | Classes | One class per script. A script counts when at least one method ran and at least 80% of its methods ran every line. |

  A script with no method is left out.

The latest local run (E5) measured 99.05% of lines (2406 of 2429), 100% of methods (234 of 234) and 93.75% of classes (30 of 32); the E4 run measured 99.10% of lines (2197 of 2217), 100% of methods and 93.33% of classes (28 of 30); the E3 run measured 99.40% of lines (1664 of 1674), 100% of methods and 96.15% of classes (25 of 26); two lines of `builder.gd` did not run. The lines never run need a failing disk: two in `sink.gd` (the size-mismatch branch of `commit` and the branch of `_length` for a temporary file that cannot be read back), two in `spool.gd` and four in `perf_capture.gd` (E2), all failure branches of the disk (a buffer that cannot be written, the spool of the next file that cannot be opened at a rollover). The two classes not counted are `sink.gd` (7 of 9 methods fully executed) and `stability_capture.gd` (11 of 14); `audio_capture.gd` is counted, its disk failures are tested.

Measured: `addons/shipcheck/core/**`, which is the shipped engine-free code. Not measured: `tests/**` and `tools/**`. The editor and runtime glue that later E tasks add is outside the gate (EX-6). It will be covered by the fixture project and the round trip, with the number reported.

## Facts checked on Godot 4.8 (headless)

- `JSON` returns every number as a float. A NUL inside a JSON string is replaced with U+FFFD, so a model read from JSON cannot hold U+0000.
- `DirAccess.rename_absolute` replaces an existing file. So the sink checks that the final name is free just before the rename. A second writer that creates the same name in between would be replaced. The exporters are the only writers of their own folder.
- `FileAccess.open` on a folder that cannot be written returns null with an error code and logs nothing.
- A runtime error stops only the failing function. The runner counts engine errors through a `Logger` (`OS.add_logger`) and fails the test that caused them. It works in `_process`, because an error inside `_initialize` left the process running.
- The headless binary prints `libfontconfig.so.1: cannot open shared object file` at start. This is harmless: no font is rendered.

## What is not proved here

- **No scene reader and no Unity Core yet; the editor plugin is only the manifest hook.** The runtime node has not run inside a game with a window, a real renderer or a real scene switch: a headless child process and a fake `current_scene` prove the plumbing. Real draw-call numbers, real frame times, a real release export (the guard is proved with the debug-build flag as an argument; `OS.is_debug_build()` is true in the test binary) and Windows are not proved. The performance, stability, input and audio captures are built on the runtime core. E4 is proved only with synthetic events, `Input.parse_input_event` in a headless child and a synthetic clock: no real gamepad, no real renderer (GPU memory is 0 headless and refused), no real window focus or paused game, and `window_input` ordering is proved headless only. The manifest hook is proved only for a pack export; a platform export (an executable) needs export templates, which the image does not have, so whether the executable is final when the hook runs is not proved (use the command). The plugin has not been used from the editor window (only headless). Windows paths and a build folder on another file system are not proved. A build of exactly 100000 files is tested through the lowered limit (`max_files`), not with 100000 real files.
- **Input events of a secondary window are not recorded.** The recording subscribes only to `window_input` of the root window, so an event that Godot delivers to another `Window` (a popup or a separate window of the game) is not recorded.
- **A key with only `keycode` set maps to code 0.** An `InputEventKey` with `physical_keycode` 0 (only `keycode` set) is recorded as the code 0 and is ignored unless the game maps code 0. The mapping uses the physical key only.
- **The audio log is proved only with synthetic calls.** `cue` and `visual` are proved with a synthetic clock and a headless node; no real `AudioStreamPlayer` was played, so whether the game calls them at the moment the sound is heard is the developer's, and no automatic hook exists (Godot 4.8 has no signal for the start of a sound). The direction helpers are proved on real `Camera2D`, `Camera3D`, `Node2D` and `Node3D` in the tree, headless: not with a moving listener, a `Camera2D` that ignores rotation (its view does not turn although `global_transform` does: pass the facing to `direction_2d`), a skewed or non-uniform scaled listener transform, or a game that has its own listener (`AudioListener2D` or `3D`, which may sit elsewhere than the camera). The quiet gap uses the backend's default window (200 ms) as the setting `shipcheck/audio/window_ms` says: if the backend's property `shipcheck.audio-cues.window-ms` is raised, raise the setting too, or a cut may fall inside a window. A log whose events never have a quiet moment is cut at the cap and may show a false finding at the seam (`exporter.rollover_forced` says so).
- **No real backend round trip.** The vectors prove the bytes and the limits of each format document. A round trip through the real backend is X20/X21.
- **The network scan reads names only.** `tests/unit/test_security.gd` scans the shipped source for network and process APIs, URLs and secret-like assignments. It proves nothing about the engine itself.
- **CI does not run this lane yet.** That is X19. The image runs as uid 1000 with read-only mounts and copies the project to `/tmp`, so a runner whose checkout belongs to uid 1001 should work, but this has not been checked on GitHub.
