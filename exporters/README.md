# ShipCheck exporters

Engine exporters that write the seven ShipCheck input files from inside the engine (`docs/exporters.md`, approved; this folder follows its current version). This folder is the **exporters lane** (`AGENTS.md`, `DECISIONS.md` #51 to #54). Task E1 is the base: the engine-free Godot core and its tests. Task E2 adds the Godot runtime capture and the performance capture. Task E3 adds the build manifest exporter (the walk and hashing core, the export hook for packs, a command for the other builds). Task E4 adds the session stability and input sequence captures, task E5 the audio cue log capture, and task E6 the UI contrast and layout stress exporters. Unity comes in later E tasks. Nothing here is installed in a game yet.

## Layout

```text
exporters/
  Makefile                         test, test-godot, unit, test-unity, unit-unity, version, licenses, build, package, fixture, package-godot3, fixture-godot3, test-unreal, unit-unreal, seam-unreal, package-unreal, fixture-unreal
  docker-compose.exporters.yml     services exporters-godot, exporters-unity and exporters-version (project shipcheck)
  conformance/                     engine-free vectors, shared by every engine
    vectors.json                   index: expected document, model, pin, compare (bytes or parsed)
    <format>/*.expected.json       the samples of each format's section 8.2, byte for byte
    <format>/*.model.json          the model that the canonical writer turns into that document
    <format>/invalid.json          models the validator must refuse, with their problems
  unity/
    Dockerfile                     .NET SDK 11.0.101 pinned by digest, NuGet test packages restored into the image
    Packages/com.shipcheck.exporter/Core/  the engine-free C# core (E8): the shipped source, netstandard2.1
    tests/                         the Core project, the xunit tests, the coverage gate (not shipped)
    tools/run-tests.sh             the in-container run
  unreal/                          the Unreal Engine 5 exporter (E20 base, E21 captures, E22 build and UI core, E23 seam, E24 fixture and package): the engine-free C++17 core under ShipCheck/Source/ShipCheckCore, tests and the coverage gate, no Unreal code
    Dockerfile                     the official gcc 16.2.0 image pinned by digest, doctest 2.5.3 fetched by SHA-256
    ShipCheck/Source/ShipCheckCore/ Public/Core (headers) and Private/Core (sources): model, exact JSON reader, seven validators and writers, sink, SHA-256, messages
    tests/core, tests/gate         doctest tests (conformance, parity, security, captures) and the gcov coverage gate with its own tests
    tests/memory                   the live-bytes memory test, its own program with the allocation functions replaced (E21)
    ShipCheck/ShipCheck.uplugin    the descriptor: three modules (Core, Runtime, Editor), Win64 and Linux only (E23)
    ShipCheck/Source/ShipCheckRuntime/ the runtime seam (E23): Plain/ (engine-free glue: recorder, backend, call queue, tables), the subsystem, input pre-processor, Blueprint library, settings
    ShipCheck/Source/ShipCheckEditor/  the editor seam (E23): EditorPlain/ (manifest and UI runs), the manifest commandlet, the ShipCheck.ExportUi console command, the widget reader
    tests/seam                     the seam tests (E21 queue model, E23): the plain glue with a fake host, the boundary and source scans, the ledger checks
    tests/stubs                    our own declarations of the Unreal API the seam calls, from the public documentation, and LEDGER.md (one row per symbol; E23)
    tools/run-tests.sh             the in-container run (C++17 and C++20, then the instrumented run and the gate)
    fixture/                       the SCRIPTED fixture (E24): scenes.json (a hand-written scene description), expectations.json, fixture_main.cpp (test-only, built in the image)
    tools/fixture.sh, package.py   `make fixture-unreal` and `make package-unreal` (E24); tools/test-package.py is the content test of the zip
    ShipCheck/README.md            the developer README shipped inside the package, with the label
  godot3/                          the Godot 3.6.3 port (E15 base, E16 captures, E17 editor part): GDScript 1, its own tree, the same conformance vectors
    Dockerfile                     Godot 3.6.3-stable headless, pinned by SHA-256 and SHA-512
    project.godot                  the test project (not shipped)
    addons/shipcheck/core/         the engine-free core: model, validator, writers, sink, messages, problems, the exact JSON reader, capture/, build/, ui/
    addons/shipcheck/editor/       the editor plugin, the manifest hook and command, the UI exports seam, run and command (E17): glue, outside the gate
    addons/shipcheck/plugin.cfg    the plugin descriptor (version written by `make version`)
    fixture-project/               the Godot 3 fixture game and its expectations.json (E17, not shipped)
    README.md, NOTICE.txt          the developer README and the notice that go into the package (E17)
    tests/                         runner, counter, unit tests, parity-allow.json (not shipped)
    tools/                         run-tests.sh, fixture.sh, package.sh, the ZIP writer and packager (E17)
  godot/
    Dockerfile                     Godot 4.8-stable headless, pinned by SHA-256 and SHA-512
    project.godot                  the test project (not shipped)
    addons/shipcheck/core/         the engine-free core: the shipped GDScript
    addons/shipcheck/core/capture/ the runtime capture core (E2 to E5): guard, rollover, spool, session, the captures, the direction helper
    addons/shipcheck/core/ui/      the UI exports core (E6): colours, backgrounds, marks and the class table, the contrast and layout builders
    addons/shipcheck/editor/       the editor plugin, the manifest hook and command (E3), the UI exports seam, run and command (E6): glue, outside the gate
    addons/shipcheck/runtime/      the `ShipCheck` autoload node (E2): engine glue over core/capture, outside the gate
    fixture-project/               the fixture game and its expectations.json (E7, not shipped)
    README.md, NOTICE.txt          the developer README and the notice that go into the package (E7)
    tests/                         runner, unit tests, coverage counter, helpers (not shipped)
    tools/                         run-tests.sh, set-version.sh, fixture.sh, package.sh, the ZIP writer and packager (E7)
```

## Commands

Everything runs in Docker (Compose project `shipcheck`, no network, read-only mounts). Nothing is installed on the host.

| Command | What it does |
| --- | --- |
| `make -C exporters build` | Builds the image `shipcheck-exporters-godot:4.8-stable` once. `test` builds it on first use. |
| `make -C exporters test` | Runs `check-compose`, then the Godot 4.8 unit tests and the coverage gate (the same tests again on an instrumented copy of the core), then the same for the Godot 3 port, then the Unity Core. Exit 0 only when all pass. |
| `make -C exporters test-godot3` | The Godot 3.6.3 port alone: the unit tests, the conformance vectors, the parity tests against the 4.8 core and the 80% gate on `godot3/addons/shipcheck/core/`. |
| `make -C exporters unit-godot3` | The Godot 3 unit tests only. |
| `make -C exporters package-godot3 [SHIPCHECK_VERSION=x]` | Writes `exporters/dist/shipcheck-godot3-<version>.zip` (the release asset of X26), deterministic, in the Godot 3.6.3 image as the host user; same rules as `package` (the plugin must already carry the version, else exit 1 and nothing is written). |
| `make -C exporters fixture-godot3` | Runs `godot3/tools/fixture.sh` and writes `exporters/dist/fixture-godot3/` (git-ignored): the same layout as `dist/fixture/` (one folder per module id and `expectations.json`), from the Godot 3 fixture game. |
| `make -C exporters unit` | Runs the unit tests only. |
| `make -C exporters test-godot` | The Godot 4.8 plugin only: unit tests, conformance and the 80% gate. |
| `make -C exporters test-unity` | The Unity Core only: xunit tests, coverlet and the 80% gate. `make -C exporters test` runs it between the Godot and the Unreal ones. |
| `make -C exporters unit-unity` | The Unity Core xunit tests only. |
| `make -C exporters version SHIPCHECK_VERSION=0.6.0.0` | Writes the version into `godot/addons/shipcheck/core/version.gd`, `godot/addons/shipcheck/plugin.cfg`, `godot3/addons/shipcheck/core/version.gd`, `godot3/addons/shipcheck/plugin.cfg`, `unity/Packages/com.shipcheck.exporter/Core/Version.cs`, `unity/Packages/com.shipcheck.exporter/package.json` (the first three parts), `unreal/ShipCheck/Source/ShipCheckCore/Public/Core/Version.h`, `unreal/ShipCheck/ShipCheck.uplugin` (the first three parts and an integer) and `renpy/shipcheck/core/version.py`. It refuses a value that is not `MAJOR.MINOR.PATCH.BUILD`, and ends non-zero, naming the file, before anything is written when one of its targets is missing, unreadable or not writable; each file is read back after it is written. The root `make version` passes the variable. |
| `make -C exporters licenses` | Prints the shipped dependency inventory in the `DECISIONS.md` #24 format: only the header `# shipcheck-inventory v1`, because the lane ships no third-party code. It runs no container. |

The root `Makefile` runs this lane (`make test-exporters`, `make version`, the licence check; X19), and `.github/workflows/exporters.yml` runs it on GitHub.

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

## The UI exports: UI contrast and layout stress (E6)

The last two Godot formats come from a laid-out scene, not from a running game (`docs/ui-contrast.md`, `docs/layout-stress.md`, `docs/exporters.md` 3.2 and 3.3). Nothing is read from pixels: no screenshot, no image is decoded. The developer names the scenes, the themes and the resolutions; the exporter lays each scene out headless, reads what Godot reports, and writes the files.

| File | Role |
| --- | --- |
| `core/ui/colour.gd` | Colours as four ints from 0 to 255: the engine's floats packed once (a half rounds up), a tint multiplied in integers, the format's compositing formula, `#rrggbb` or `#rrggbbaa` in lower case. |
| `core/ui/background.gd` | The colour behind an element from the backgrounds of the node and its ancestors: translucent flat layers flattened over the first opaque one, `unknown` for an image or a script that draws, a declared backdrop as the last layer. |
| `core/ui/classify.gd` | The marks, their checks, the id rule and the class tables of EX-7. |
| `core/ui/contrast.gd`, `layout.gd` | One screen of each export from the node records. |
| `core/ui/export.gd` | The config check, one file per theme, the split at the caps of the format, `strict`, the write through the E1 validator, writer and sink. |
| `core/ui/ledger.gd` | The counted notes of a run. |
| `editor/ui_snapshot.gd` | The seam: reads one scene into node records. Glue, outside the gate. |
| `editor/ui_run.gd`, `ui_settings.gd`, `write_ui.gd`, `plugin.gd` | The run (a coroutine), the settings, the command and the tool menu entry. Glue, outside the gate. |

**Command** (for the developer's CI; it runs the scenes' scripts as the game does):

```text
godot --headless --path <project> --script res://addons/shipcheck/editor/write_ui.gd -- [--ui-out=<folder>] [--formats=ui_contrast,layout_stress] [--strict]
```

Exit 0 every file written, 1 refused (nothing of that format is written, the reason is on stderr), 2 a wrong argument. The editor tool menu entry "ShipCheck: export UI contrast and layout stress" runs the same code from the editor; there the scripts of scenes that are not `@tool` do not run, so a text that a script sets is missing from the export. Use the command for such a game.

**Settings** (`ProjectSettings`, section `[shipcheck]`, `ui/...`; engine-native, not a ShipCheck format):

| Key | Meaning |
| --- | --- |
| `screens` | Array of `{id, scene, backdrop?}`: the screen states (`id` in the format's id grammar, `scene` a `res://` scene, `backdrop` the declared `#rrggbb` behind its root). Required. |
| `themes` | Array of `{id, name?, theme?}`: UI contrast writes one file per theme (at most four), `theme` a `res://` Theme assigned to the scene root. Default: one, the project's. |
| `reference_resolution` | `Vector2i` or `[w, h]`: where the scene is laid out for UI contrast. Default 1920 x 1080. |
| `resolutions` | Array of `Vector2i`, `[w, h]` or `{width, height, safe_area?}`: the layout stress matrix, one layout per screen and entry. Required for layout stress, no default. |
| `safe_area` | `{left, top, right, bottom}` in pixels, for every entry without its own: written as the rectangle it leaves. Declared, never taken from the platform. None means no safe area. |
| `frames` | 1 to 60, default 2: the frames to wait for the layout to settle. |
| `backdrop` | `#rrggbb`: the colour behind a screen's root when it declares none. |
| `strict` | bool, default false: any omission or unstable layout refuses the whole export. |
| `stem`, `name`, `build` | File name stem (default `ui`) and the labels. `engine` is `godot <major>.<minor> <status>`. |
| `output_folder` | A folder below the project, default `shipcheck-out`; `--ui-out` overrides it. |

**Marks** (metadata `shipcheck_<name>` on the node, or the group `shipcheck_decor` or `shipcheck_skip`). A wrong mark refuses the export (`exporter.mark_invalid`), it is never corrected.

| Mark | Value | Meaning |
| --- | --- | --- |
| `contrast` | `text`, `component`, `exempt` | The kind of the element in UI contrast. |
| `layout` | `button`, `text`, `image`, `container`, `decor` | The kind in layout stress. |
| `interactive` | bool | Whether the player can click or select it (layout stress). `true` on a `decor` is refused. |
| `scrolls` | bool | The clip scrolls (needs a clipping node). A `ScrollContainer` that clips scrolls without it. |
| `fg`, `bg` | `#rrggbb[aa]`, `#rrggbb` | The colour the element is drawn in, and the opaque colour behind it, when the engine cannot say. |
| `weight` | 1 to 1000 | The font weight, when the engine's is not the one shown. |
| `id` | the format's id grammar | The element id, for a node whose path is too long or has other characters. |
| `skip`, `decor` | bool | Leave the node and its subtree out; it is background (`exempt` in contrast, `decor` in layout stress). |

**The class table (EX-7 (b)).** A mark wins. Without one the most specific listed class of the node decides, and the run says it assumed it (`exporter.element_assumed`, one line per class and kind). A text control with no text, a mark that needs an `interactive` the table cannot give, and any class not listed are left out and counted (`exporter.element_unmarked`).

| Class | UI contrast | Layout stress |
| --- | --- | --- |
| `Label` (with text) | `text` | `text` |
| `LinkButton` (with text) | `text` | `button` |
| `LineEdit` (with text) | `text` | left out |
| `Button` and its subclasses (with text) | `text`, `exempt` when disabled | `button`, interactive unless disabled |
| `TextureButton` | left out | `button`, interactive unless disabled |
| `RichTextLabel` | left out | `text` |
| `TextureRect`, `NinePatchRect` | left out | `image` |
| `ScrollContainer` | structure | `container`, scrolls |
| Any other container, `Panel` | structure | structure, but a node that clips is a `container` so a clip is never lost |
| `ColorRect` | structure | left out |
| A plain `Control` | structure | structure (or the clipping `container`) |
| Any other class | left out | left out |

Structure means nothing to judge and nothing to say: it is not an element and not an omission (a panel still serves as a background layer). A node that is hidden, fully transparent, empty or under a `skip` is left out and only counted in the summary.

**What it reads from Godot 4.8** (all checked headless in the pinned image):

- The box is `get_global_transform_with_canvas() * Rect2(Vector2.ZERO, size)`, the bounding box of the four corners (`get_global_rect()` ignores rotation), rounded outward with a tolerance of 0.001 pixel; `clip` is the node's own box when `clip_contents` or `clip_children` is on; `z` is `z_index` summed up the tree.
- The text colour is the theme colour of the node's current state (`BaseButton.get_draw_mode()` and focus pick the name), times `modulate` of the node and its ancestors and its own `self_modulate`; `sizePx` is the theme font size in pixels times the node's scale; the weight is `Font.get_font_weight()` (the default theme font says 600).
- The colour behind is the fill of the node's own stylebox or `ColorRect.color`, then of each Control ancestor (`panel` of a Panel, PanelContainer or ScrollContainer, `normal` of a Label or LineEdit, the state's stylebox of a Button; a flat Button draws none in its normal state). An image, a stylebox that is not flat, a class the seam does not know or a script that defines `_draw` gives `unknown`, and the element is left out and counted (`exporter.background_unknown`), never guessed. Siblings drawn behind an element are not seen: declare `bg`.
- `textOverflow` is the engine's own report: `Label.get_line_count()` above `get_visible_line_count()` (lines were cut), or, for one line that is clipped or ellipsized, the engine's own `Font.get_multiline_string_size` of the shown text against the box. Written `true` or `false` for a Label, left out for a text the seam has no report for. The format limits `true` to `text`, so the clipped text of a `Button` cannot be reported.

**Limits and refusals.** 1000 elements and 256 interactive per layout, 5000 elements per contrast file, 120 layouts and 10000 elements per layout file: the screens or layouts are split in order into files at those caps and more than four files per run is refused (`exporter.limit_exports`); a single layout or screen over its cap is refused (`exporter.limit_elements`, `exporter.limit_interactive`). An id over 64 characters or outside the grammar is refused (`exporter.id_too_long`, `exporter.id_invalid`), a scene or theme that does not load too (`exporter.resource_unreadable`). A layout that moved between the last two frames is counted (`exporter.layout_unstable`) and written; `strict` refuses it. Files are named `<stem>-<theme>-<nnn>.ui-contrast.json` and `<stem>-<nnn>.layout-stress.json`, never overwritten. The files hold no path, time or machine name.

New problem codes: `exporter.mark_invalid`, `exporter.id_too_long`, `exporter.id_invalid`, `exporter.element_unmarked`, `exporter.element_assumed`, `exporter.background_unknown`, `exporter.element_unresolved`, `exporter.layout_unstable`, `exporter.limit_elements`, `exporter.limit_interactive`, `exporter.limit_exports`, `exporter.strict_failed`, `exporter.resource_unreadable`.

Tests: `test_ui_core.gd` drives the core with synthetic node records (every refusal, the rounding, the flattening, the split and the caps); `test_e6_acceptance.gd` writes a fixture scene set (labels, buttons, panels, a ScrollContainer, a clipped child, a button past the screen edge, overlapping and rotated buttons, a 20 pixel target, ellipsized and wrapped overflowing labels, a translucent text, a disabled button, a node under `skip`, a label over a script that draws, two themes) and runs the command on it in a fresh process at 1280x720, 1920x1080 and 800x600, checks the files with the E1 validators and for the expected boxes, colours and flags, runs it twice for the same bytes, checks `strict`, the wrong marks and ids and the arguments, starts the editor headless with the plugin enabled, and rebuilds the section 8.2 samples of both formats from node records through the exporters byte for byte.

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

## The fixture project and the package (E7)

`godot/fixture-project/` is a small Godot project (the game "Starfall") whose exports carry intentional defects in every area, so that the round trip through the real backend (X20) has something to find. `godot/README.md` is the developer README (install, settings, limits, what is not proved); it ships inside the package.

| Command | What it does |
| --- | --- |
| `make -C exporters fixture` | Runs `godot/tools/fixture.sh` in the pinned image and writes `exporters/dist/fixture/` (git-ignored): one folder per module id (`build_integrity`, `performance_budget`, `session_stability`, `input_sequence`, `audio_cues`, `ui_contrast`, `layout_stress`) and `expectations.json`. About 15 seconds. |
| `make -C exporters package [SHIPCHECK_VERSION=x]` | Writes `exporters/dist/shipcheck-godot-<version>.zip` (the release asset of X21). The version is the argument or the root `VERSION`; it exits 1 and writes nothing when `core/version.gd` or `plugin.cfg` does not carry that version (run `make version` first). |

**How X20 consumes the fixture.** Run `make -C exporters fixture`, copy `exporters/dist/fixture/<module>/` into the stack's samples volume (each as a folder, or zipped) and run the module on it. `expectations.json` is the machine-readable answer: `modules.<id>.findings` (code, severity, path inside the folder, the params the format document names; compare as a multiset, the order is the backend's), `modules.<id>.result` (key values of the result document), `files`, and `basis` (`document`: the file is the broken sample of the format's section 8.4, so the findings are that section's; `derived`: worked out by hand, layout stress only, X20 confirms or patches it). `ui_contrast` and `layout_stress` give the facts of their files (`file`) instead of a backend result, which X20 records. The build manifest has `clean` (no finding) and `tampered`: the defects of a build are made after the export, by applying `tampered.steps` (`delete`, `write`) to a copy of `build_integrity/` and leaving the manifest as written. The module ids are the folder names and the code prefixes.

**What the fixture is.**

| Area | How the files are made | Defects |
| --- | --- | --- |
| Build manifest | The command `write_manifest.gd` on `builds/starfall/` with the settings in `project.godot` (rules, `references`, `ignore`, `unexpected_report`) | None in the manifest (it is the `docs/manifest.md` 8.2 manifest); the build is tampered after (case mismatch, missing file, broken references, hash, size, unexpected file) |
| Performance, stability, input (two profiles), audio | `harness/replay.gd`: the rows of the broken conformance models fed one at a time to the real capture classes with a synthetic clock. The `ShipCheck` autoload node is not run (the wall clock would reach the bytes); E2 to E5 prove it | Section 8.4 of each document; the files equal the 8.2 samples byte for byte but for the `x-exporter` line |
| UI contrast | The scenes `ui/main_menu.tscn`, `hud.tscn`, `settings.tscn` through `write_ui.gd`, laid out headless by the engine | The six findings of `docs/ui-contrast.md` 8.4 (three screens equal the sample element for element) |
| Layout stress | The scene `ui/stress.tscn` (and the other three) at 1280x720 and 3440x1440 | A button off screen, a partly outside icon, a clipped button, overlapping buttons, two small targets, an ellipsized text: 12 findings |

The bytes are the same on every run (no clock, no machine value reaches a file); a test generates the fixture twice and compares every file. `tests/unit/test_e7_acceptance.gd` also validates every file with the E1 validators, compares them with the conformance samples, checks the layout expectations against an integer re-implementation of the rules of `docs/layout-stress.md` 4, checks that every expected code is named in its format document, applies the tamper steps, and checks the package: exactly `addons/shipcheck/**` plus `LICENSE`, `NOTICE.txt` and `README.md` inside `addons/shipcheck/`, a deterministic ZIP (`tools/zipper.gd`: stored entries, DOS time 1980-01-01, sorted names; Godot's own ZIPReader reads every entry and its bytes match the sources), a stray or hidden file refused rather than skipped, and the refusal when the requested version differs from the plugin's.

Not proved: the expectations of `layout_stress` and the facts of `ui_contrast` have not been run through a real backend (X20); the runtime files come from a scripted replay, not from a running game.

## The Unity Core (E8)

`unity/Packages/com.shipcheck.exporter/Core/` is the engine-free part of the Unity exporter, plain C# with no `UnityEngine` or `UnityEditor` reference. It is the same logic as the Godot core, ported and held to the same conformance vectors (`conformance/`): the seven validators and canonical writers, the strict JSON reader, the file sink (a temporary `.partial` file created new, then renamed; an existing file is never overwritten), the runtime capture logic (guard, rollover, spool, session, and the performance, stability, input and audio captures), the build manifest builder (`Build/`: walk, patterns, hashing, rules, references, notes, platform from features) and the UI exports core (`Ui/`: colours, backgrounds, marks and the class table mechanism, the contrast and layout builders, omission counting, `strict`, flattening and splitting, the write). Output is byte for byte the same as the vectors for the six module formats and the same parsed content for the manifest.

- **Language level.** The Core is compiled as `netstandard2.1` with C# 9 and warnings as errors, the ceiling Unity accepts. The tests run on net11.0. Whether a given Unity version compiles it is for `docs/manual-tests.md`.
- **Models.** A model is an ordered `Obj`, a `List<object>`, a `string`, a `bool`, a `long` or a `double`. A number outside the integers is refused (`wrong_type`), never rounded.
- **Namespaces.** `ShipCheck.Exporters.Core`, with `.Formats`, `.Capture`, `.Build` and `.Ui`. The format registry is `FormatTable`; `Exporter.Encode` checks a model, `Exporter.Write` also commits the file.
- **Messages.** The 54 `exporter.*` codes of `Messages` are checked against `godot/addons/shipcheck/core/messages.gd` by a test, so the two engines keep the same text.
- **Plain data in, plain data out.** A node of the UI exports is a `Node` record (path, classes, parent index, box, tint, marks, layer, text, overflow); the build walk uses `System.IO` and refuses a path, a link or an unreadable file the same way as the Godot core (same order: names sorted by code point, depth first). The counter declarations (`Capture/Counters`) and the input mapping (`Capture/InputMapping`) take the engine's table of sources as an argument; the float to millionths conversions are in `Conversion`.
- **What was left for the seam (E9, now done, see "The Unity seam").** Only what needs the engine: the table of Unity UI class names (`ClassTable`, which the Core takes as data and the tests fill with the Godot class names as test data), the grammar of scene and theme references (`UiOptions`), reading a laid-out hierarchy into `Node` records, the table of built-in counter sources and of raw input sources (`SourceInfo`, `SourceSpec`), the editor hook and the runtime component. A Unity `Rect` or `Color` has to be converted to the integers of `Node` by the seam (`Colour.Pack`).

`make -C exporters test-unity` runs: the xunit tests, then the same tests under coverlet, then `tests/CoverageGate`, which reads the Cobertura report and applies the AGENTS.md rule: 80% of lines, of methods, and of classes (a class counts only if one method ran and 80% of its methods ran every line; compiler-generated classes add lines only). Exit 0 only when all pass; 3 when the gate fails. `tests/CoverageGate/Gate.cs` is also compiled into the tests, which feed it hand-made Cobertura reports (below 80% for lines, for methods and for the class rule, each alone, an empty report, an unreadable one): the gate must answer 3, or 2 for a report it cannot read. The conformance test asserts the exact number of invalid cases (384). The last run (E9) measured 275 tests, lines 97.73% (3094 of 3166), methods 99.75% (405 of 406), classes 95.71% (67 of 70).

The image `shipcheck-exporters-dotnet:11.0.101` is pinned by digest and holds the NuGet test packages (`docs/testing.md` "Tools"), restored when it is built, so a test run needs no network. The repository is mounted read-only and copied to `/tmp`; the working tree gets no `bin` or `obj`. Nothing of the test tools is shipped; `make -C exporters licenses` still prints the empty inventory.


## The Unity seam (E9)

`unity/Packages/com.shipcheck.exporter/` is now a UPM package (`package.json`, the version from `make version`: the first three parts, `0.6.0`), with four assemblies (asmdef): `Core` (engine-free, `noEngineReferences`), `Shared` (always compiled: the calls `ShipCheckRecorder`, the marks `ShipCheckMark`, the settings asset), `Runtime` (the capture; compiled only in the editor, in development builds or with the define `SHIPCHECK_RELEASE_CAPTURE`, by a define constraint) and `Editor`. The developer README, the licence and the notice are in the package. Every file and folder has a `.meta` with the guid `md5("com.shipcheck.exporter/<path>")` (`unity/tools/meta.sh`; Unity ignores an asset without one in an immutable package), checked by the tests and rewritten by `make -C exporters unity-meta`.

**Label (EX-4): the Unity integration was never run inside Unity.** The Core and the wiring of the captures are tested in CI; `Shared`, `Runtime` (the host: `UnityHost`, `ShipCheckDriver`, `Bootstrap`) and `Editor` are only compiled against stubs of the Unity API that the lane wrote (`unity/tests/UnityStubs`: declarations that throw). A clean compile proves consistency with those declarations, not that Unity has the members. `docs/manual-tests.md` section 1 is what proves it, and no Unity version is claimed supported until it was run.

| Command | What it does |
| --- | --- |
| `make -C exporters seam-unity` | The compile check: `Shared`, `Runtime` and `Editor` as separate assemblies against only the stubs each may see, twice (legacy Input Manager on and off, `-warnaserror`), then the `.meta` check. `test-unity` and `test` run it too. |
| `make -C exporters unity-meta` | Writes the `.meta` files of the package. |
| `make -C exporters package-unity [SHIPCHECK_VERSION=x]` | `dist/shipcheck-unity-<version>.tgz`, deterministic (sorted names, fixed time, no owner, `gzip -n`, everything under `package/`); it exits 1 and writes nothing when `Core/Version.cs`, `package.json` or `LICENSE.md` do not carry that version, the `.meta` files are stale, or a file of another kind is in the package. |

| File | Role |
| --- | --- |
| `Runtime/Pure/Recorder.cs`, `RecorderBackend.cs`, `IHost.cs` | The wiring of the four captures to a host (the port of the Godot node): start all or nothing, the frame, the timer, polled input, applied values, the summary. No engine type: tested with a fake host (`tests/Core.Tests/SeamTests.cs`, outside the gate). |
| `Runtime/Pure/UnityTables.cs`, `SeamConfig.cs`, `SessionClock.cs` | The counter and input source tables, the class table and scene grammar of Unity, the settings JSON to the Core's configs, the integer microsecond clock. |
| `Runtime/UnityHost.cs`, `ShipCheckDriver.cs`, `Bootstrap.cs` | What reads Unity: `Stopwatch`, `Profiler`, `SceneManager`, the legacy `Input`, `Application`, the `Update` that gives frames, the quit that finishes files, the registration before the first scene. |
| `Editor/ManifestExport.cs` | `IPostprocessBuildWithReport` (Windows and Linux x64 standalone, never fails the build), the command and the menu entry. |
| `Editor/UiScreen.cs`, `UiSnapshot.cs`, `UiExportRun.cs` | Opens a scene (additive, closed without saving) or a prefab, lays each root canvas out in world space at the viewport size over the `CanvasScaler` factor, reads `RectTransform` boxes, `Graphic` colours, `Text` and `TMP_Text`, marks, masks, the engine's overflow report, into the Core's `Node` records; the command and menu entry. |

Decisions taken here (and written into `docs/exporters.md` 0.1.7): no Unity version is claimed; draw calls are left out of the performance capture; handles and threads are not offered; input is polled once a frame from the legacy Input Manager, and the Input System is not subscribed to (feed `InputValue`); `themes` is not offered for Unity; a `ConstantPhysicalSize` scaler is refused.

## The Godot 3 port (E15, `docs/exporters.md` 12)

`godot3/` is a second tree for Godot **3.6.3-stable** (the only Godot 3 release claimed), written in GDScript 1 and shaped like `godot/`. It shares `exporters/conformance/` with the other engines and nothing else. E15 is its base: the image, the runner and the line counter, the exact JSON reader, and the engine-free core outside the captures and the UI (model, the seven validators and canonical writers, sink, hash, messages, problems). E16 adds the runtime captures (below). The build walk, the UI exports and the editor part (E17) are **not** in the tree yet, and nothing in it is a plugin yet (no `plugin.cfg`, no editor script, no package).

- **Image.** `exporters/godot3/Dockerfile`: the official `Godot_v3.6.3-stable_linux_headless.64.zip`, SHA-256 `5164849c...ebe4` and SHA-512 checked, on the same pinned Debian base as the 4.8 image; local image `shipcheck-exporters-godot3:3.6.3-stable`. The 3.x headless build is the editor build with a dummy display, so the run needs no flag. The service `exporters-godot3` has no network, a read-only root, `cap_drop: ALL`, `no-new-privileges` and the host uid and gid, and passes `make -C exporters check-compose` in both modes.
- **Runner.** `tests/run.gd` and `tests/case.gd` are the 4.8 runner ported. Godot 3 has no `OS.add_logger`, so `tools/run-tests.sh` reads the whole output of each step and fails on any line that starts with `ERROR:` or `SCRIPT ERROR:`, naming the last test that started. A test file that loads with a parse error fails by name.
- **Coverage.** `tests/counting/` is the own line counter ported (source text, tabs, statements at bracket depth 0, a map file); only its hits holder changed (a constant Array, since GDScript 1 has no `static var`). The gate is at least 80% of lines, methods and classes of `godot3/addons/shipcheck/core/` (`DECISIONS.md` #52), measured on the instrumented copy in the container.
- **JSON.** `core/json_reader.gd` is a strict reader: an integer literal in 64 bits is an `int` (no rounding), a number with a fraction or an exponent is a float (so a validator says `wrong_type`), a duplicate key, a trailing comma, a leading zero, a control character, text after the value and containers nested over 128 levels are errors (the formats need 6), and a `\u0000` escape and a byte order mark are errors (`char(0)` is the empty string in Godot 3, so a NUL would vanish), and a lone surrogate escape is kept so the validator can refuse the label. The runner reads its own coverage map with Godot's `JSON.parse`, because the core is instrumented at that point. One difference from the 4.8 reader, on purpose: `1.0` is a float here (the 4.8 test reader made it an int); no vector holds one.
- **Conformance.** `tests/unit/test_conformance.gd` and `test_e1_acceptance.gd` feed the same vectors: the writers give each section 8.2 sample byte for byte (SHA-256 pinned in the documents), the manifest is compared as parsed content, and exactly 384 invalid cases give their codes.
- **Parity (EX-19).** `tests/unit/test_parity.gd` reads the 4.8 core as text (mounted read-only at `/repo/exporters/godot/addons/shipcheck/core`) and fails when the `exporter.*` codes, their English texts or their order differ, when a constant of the core (a limit, a grammar, the version) differs, or when the core files or the public function names differ. A difference is allowed only in `tests/parity-allow.json`, each with its reason, and an entry that stops differing fails too. `make -C exporters version` writes both `version.gd` files.
- **Traps hit** (`tests/unit/test_godot3_traps.gd`, `test_json_reader.gd`; each has a regression test named after it):

  | Trap in Godot 3.6.3 | What the port does |
  | --- | --- |
  | `PoolIntArray` is 32 bits (5000000000 reads back 705032704) | no pool of 64-bit values in the core; times and sizes stay `int` and are written whole |
  | `JSON.parse` makes every number a float, rounds above 2^53 and accepts a duplicate key | the exact reader |
  | `String.to_int()` of 20 digits logs an engine error | the reader counts digits and makes a float before `to_int` |
  | `Array.slice(a, b)` includes `b` | no `slice` in the core; the vector operations copy with a loop |
  | `String.right(n)` is "from index n", not "the last n" | the alpha of a colour is read with `substr(7)` |
  | a Dictionary is compared by reference (`{"a": [1]} == {"a": [1]}` is false) | `Case.same` compares by value and type; every `equal` goes through it |
  | a built-in function name (`sign`, `log`, `range`, `min`, `max`, `abs`, `floor`, `hash`, `round`, `len`, `str`, `load`, `char`, `pow`, ...) or a keyword (`class`, `match`, `enum`, `self`, `is`, `as`) cannot name a variable | `text.gd` uses `prefix` for `sign`; a test scans the core |
  | `var x := dictionary["a"]` (a Variant) is a parse error | an explicit type, `var x: String = ...` |
  | no `static var`, `String.contains`, `unicode_at`, `rpad`, `path_join`, `is_absolute_path`, `FileAccess`, `DirAccess`, `is_empty`, `to_utf8_buffer`, `Array[T]` | `const _CACHE = [{}]` (a constant Array can be changed in place), `find`, `ord_at`, a loop, `plus_file`, `is_abs_path`, `File`, `Directory`, `empty`, `to_utf8`, `Array` |
  | `OS.execute(path, args, blocking, output)` has another argument order; `File.get_as_text` re-splits lines | called in the 3.x order; text is read from the bytes |

- **Network class names** (12.6): `test_security.gd` checks the 3.x names against `ClassDB`: `HTTPClient`, `HTTPRequest`, `StreamPeerTCP`, `StreamPeerSSL`, `TCP_Server`, `PacketPeerUDP`, `UDPServer`, `WebSocketClient`, `WebSocketServer`, `NetworkedMultiplayerENet`, `WebRTCPeerConnection` and `MultiplayerAPI` all exist in 3.6.3, and the source scan uses them.

### The runtime captures (E16)

`godot3/addons/shipcheck/core/capture/` and `runtime/` are the 4.8 captures ported to GDScript 1: the bounded spool, the session (start, destination, stale spool files), the guard, the rollover, the counters, the direction helper, the four captures (performance, stability, input with its mapping, audio cues) and the `ShipCheck` autoload (`runtime/shipcheck.gd`) with the `CueTable` resource. The public functions, the constants (limits, grammars, the rollover numbers), the `exporter.*` codes and the English texts are those of 4.8: the parity test now reads `capture/` too, and the one difference is `Guard.user_args` (below).

- **The spool is 64-bit without `PoolIntArray`.** Rows of up to four cells are written into a `StreamPeerBuffer` (`put_64`, 8 bytes a cell) and flushed to a `File` when the buffer holds `buffer_rows` rows; the rows come back with `get_64`. Measured by `test_capture_core.gd` and the limit tests: a 1024-row buffer of four cells is 32768 bytes, 400000 rows put through it grew the process memory by 20 KiB, and the limit sessions (each in a fresh process; each test also checks that the measured peak is positive, so a peak that reads 0 cannot pass) peak at 4.5 to 7.9 MiB above their start, under the 16 MiB the tests allow. Which cap ends each session: the stability session (800000 samples) ends every file at the 180000-sample file cap and the audio session at the 100000-sound cap (both asserted exactly); the performance session (1.2 million frames, about 173000 a file) and the input session (1.8 million rows, about 250000 a file) end every file at the **6 MiB byte cap**, not at the 225000-frame or 450000-row cap (asserted: each file is under those caps and over 5 MiB). The frame and row caps at scale are proved only by the unit tests with a small `max_frames` or `max_rows`, not by a session of that size. `Spool.peak_cells` records the largest the buffer held, so the tests prove "rows times columns, never more".
- **The limits of the formats are kept** (225000 frames, 6 MiB with 2 MiB margin, 9000 markers, 45000 samples of a resource, 180000 of a file, 450000 input rows, 90% soft cut of the audio caps, six files and three for a series), checked before a file is committed; the limit tests run the same far-over-the-cap sessions as 4.8 and the same counts come out.
- **Switches and the release guard.** The user arguments are those after the first `--` of `OS.get_cmdline_args()` (`Guard.user_args`; Godot 3 has no `get_cmdline_user_args`): `--shipcheck-capture`, `--shipcheck-out=`, `--shipcheck-session=`, `--shipcheck-max-segments=`, `--shipcheck-kinds=`, and a typo is refused with `exporter.switch_invalid`. A release build (`OS.is_debug_build()` false) needs the setting `shipcheck/capture/allow_in_release` too.
- **Performance** reads `OS.get_ticks_usec()` for the session clock, the delta divided by `Engine.time_scale`, `Performance.MEMORY_STATIC` and `RENDER_DRAW_CALLS_IN_FRAME` (the 3.x name), the scene from `current_scene.filename` and the table of scene paths. **Stability** has the timer and the counters (`Performance` monitors, a `funcref` of the developer's, or `ShipCheck.counter`; Godot 3 has no `Callable`). **Input** has two routes. `_input` receives each event with its own time; because Godot 3 gives `_input` to the last child of the root first and an autoload is the first child, the node moves itself to the last place (`_raise_for_input`, at the start and every frame) and so, from the frame after a scene adds a node to the root, sees an event a game node marks handled. A node added to the root later in the same frame stands after it until the next `_process`, and for that window the poll is the only route. It also polls the pads and the mouse buttons every frame; the first poll of a control is its baseline and only a change between two polls becomes a row, so a poll never contradicts an event. The `applied` mapping reads `Input.get_action_strength` (an axis is positive minus negative, Godot 3 has no `get_axis`). **Audio cues** has the cue and visual calls, the catalogue (settings or a `CueTable`), `direction_2d`, `direction_3d` (`Transform.xform_inv`, a `Spatial` listener) and `direction_between`, and the quiet-point rollover.
- **The captured files equal the 4.8 files** where the formats allow it: the sample sessions of each section 8.2 (performance `complete` and `broken`, stability `complete` and `broken`, input `complete`, `a` and `b`, audio cues `complete` and `broken`) are played with a synthetic clock and compared byte for byte with the shared `conformance/*/*.expected.json`, the same bytes the 4.8 tests compare. A rolled-over session has no shared expected bytes (its file names and cut points depend on the limits), so there the two trees are proved by the same tests, not by a byte comparison of one with the other.
- **Traps hit in E16** (each has a regression test in `test_godot3_traps.gd`):

  | Trap in Godot 3.6.3 | What the port does |
  | --- | --- |
  | `String.count` is quadratic (a 400 KB text takes 0.6 s, a 6 MB one minutes); the JSON reader used it for the error line | the reader and the tests split instead (`Case.occurrences`) |
  | a `Pool*Array` is passed by value, and an element taken out of an `Array` is a copy | the file under construction is a member (`_out`) of the capture, not a parameter |
  | `min`, `max`, `abs` and `sign` are typed as floats by the parser (`return min(a, b)` in a `-> int` function is a parse error) | the core compares, or casts with `int()` |
  | an Array of Arrays cannot be sorted (`bad comparison function`) | the synthetic sessions sort one integer key |
  | `Array.resize` fills with `null`, not 0 | `fill(0)` after it |
  | `ProjectSettings.get_setting` of a missing setting logs an engine error | `has_setting` first |
  | `Input.parse_input_event` only buffers the event under the dummy display | `Input.flush_buffered_events()` in the tests |
  | a handled event never reaches an earlier node; an autoload is last | the node raises itself to the last place and polls |
  | `ResourceSaver.save(path, resource)` has the path first; `OS.execute` has another argument order | the 3.x order |

What is proved here is the engine-free core and the runtime captures in Godot 3.6.3, headless, in a container. Not proved: other 3.x versions, a real display or renderer, a release template, a real pad, a platform export, Windows, and a run through the backend (X26).

## The Godot 3 editor part (E17, `docs/exporters.md` 12)

`godot3/addons/shipcheck/core/build/` and `core/ui/` are the 4.8 build walk and UI exports ported to GDScript 1 (same file names, function names, codes, limits and texts, read as text by the parity test; `tests/parity-allow.json` now lists only the reviewed differences). `editor/` is the glue (the plugin, the manifest hook and command, the UI snapshot, run and command), outside the gate; the gate covers the whole of `core/` (99.34% lines, 100% methods, 100% classes at E17).

- **Build manifest.** `editor/manifest_hook.gd` is an `EditorExportPlugin`: `_export_begin(features, is_debug, path, flags)` keeps the platform from the features, `_export_end()` writes `shipcheck.manifest.json` beside a **pack** (`.pck`, `.zip`) when `shipcheck/manifest/write_on_export` is on, and says `exporter.hook_output_unsupported` for any other output. Checked in 3.6.3: `godot --path <project> --export-pack "<preset>" out.pck` with the plugin enabled calls both virtuals, and the pack is final at `_export_end` (a test runs it for a Linux/X11 preset; the Windows Desktop features were read in a probe and are covered by the platform tests, not by a second export). The command `editor/write_manifest.gd --manifest-folder=<folder>` does the same for any folder (an executable export). The features give `X11` and `Windows` (with `64` or `32`); the macOS export carries no architecture, so its platform is left out and counted (`exporter.platform_omitted`).
- **Links.** `Directory` has no `is_link`, but the OS resolves `..` physically: `core/build/walk.gd` walks a folder only when its real parent (the entries and modification time of `<folder>/..`) is the folder it came from or, climbing `..`, the build root. A link to a folder outside the build, or back over the root, is refused and counted as `exporter.link_skipped` (so that code is used in the Godot 3 tree and `UNUSED_IN_3` is empty); a link to a folder inside the build is followed; a loop inside the build ends in `exporter.file_unreadable` at the kernel's symlink depth. A link to a **file** cannot be told in 3.6.3 (nothing resolves a file) and is hashed as the file it names: this is the one containment gap, pinned by a test and listed as not proved. `godot3/tools/packager.gd` applies the same check under `addons/shipcheck` and refuses a link to a folder that is not in the folder it was found in (`a link is not shipped: <path>`).
- **UI exports.** Godot 3 has no `SubViewport`: `editor/ui_run.gd` lays each scene out in a `Viewport` child of the root with the size of the resolution, `UPDATE_DISABLED` and `gui_disable_input`, waits the configured number of idle frames and reads the controls (`rect_size`, the global transform with the canvas, `rect_clip_content`, the theme's styleboxes and colours, the font). Checked: the headless layout check works in 3.6.3 (about two idle frames settle it). A node's marks are `shipcheck_<name>` metadata (`__meta__` in a `.tscn`); the scroll bars of a `ScrollContainer` (`_h_scroll`, `_v_scroll`, children in Godot 3) are the engine's own parts and are not exported; a `Control` has no `z_index` in Godot 3, so its draw order is the tree order. The default theme's buttons and panels are textures, so their background is `unknown` and the element is counted (`exporter.background_unknown`) unless the developer sets a flat style or a `shipcheck_bg` mark. The font size is the `DynamicFont` size or the `BitmapFont` height (14 for the default font) times the absolute scale of the node; the weight is 400 unless the mark says otherwise.
- **Fixture.** `godot3/fixture-project/` is the 4.8 fixture rebuilt for Godot 3 (`project.godot` in `config_version=4`, scenes in `.tscn` format 2, the same `builds/starfall`, the same replay harness over the shared conformance models). Output paths for X26: `make -C exporters fixture-godot3` writes `exporters/dist/fixture-godot3/<module>/...` as `dist/fixture/` does, and `exporters/dist/fixture-godot3/expectations.json` (source `godot3/fixture-project/expectations.json`). The five non-UI modules are byte-equal to the 4.8 fixture's files but for the `x-exporter` label's version when the two were made at different versions (and equal at the same version); the contrast screens are the section 8.4 sample element for element but for `sizePx` (14 and 28, not 16, 18, 24 and 32: the default font is a 14 px bitmap font and large text is a node scaled by 2), with the same findings; the layout export has the same boxes and findings as the 4.8 one (the two small buttons are `TextureButton`s, because a `Button` keeps a minimum size from its font and theme).
- **Package.** `make -C exporters package-godot3` writes `dist/shipcheck-godot3-<version>.zip` with `godot3/tools/zipper.gd` (stored, fixed time, sorted names; the same bytes as the 4.8 writer for the same entries, pinned by a test) and `packager.gd` (only `gd`, `cfg`, `tres`, `md` and `txt`; a stray file is refused). A test reads the archive with an independent reader (`tests/support/zip_read.gd`: signatures, sizes, CRC-32 bit by bit), and the built file was also checked with Python's `zipfile`.
- **Not proved.** A link to a file that points outside the build (undetectable in 3.6.3), a link to a folder whose real parent has the same entries and modification time as the folder it was found in (taken for a plain subfolder), other 3.x versions, the editor menu entry and the plugin settings page in a real editor window (the plugin is only loaded by `--editor --quit`), a real display and fonts (the default bitmap font only), a platform export other than a Linux/X11 or Windows Desktop pack, an executable export at the time of the hook, the GLES2 renderer.

## The Unreal core and seam (E20 to E23, `docs/exporters.md` 13)

`make -C exporters test-unreal` (also a step of `make -C exporters test`; `unit-unreal` runs the C++17 tests only) builds and tests the engine-free core in `exporters/unreal/ShipCheck/Source/ShipCheckCore/`:

- C++17, also compiled as C++20, with `-fno-exceptions -fno-rtti -Wall -Wextra -Wpedantic -Wconversion -Werror`. It includes no Unreal header and no Epic text (a source scan test), names no network, process, thread or clock API, and keeps 64-bit integers, duplicate-key refusal and a depth bound in its own JSON reader.
- It writes the 13 byte vectors of the six module formats to the pinned SHA-256, the manifest as parsed content, and refuses the 384 invalid cases with the same codes. Parity tests read the Godot 4.8 and Godot 3 cores as text: the same `exporter.*` messages in the same order, the same limits, grammars, file names and public function names, with a reviewed allow-list for the differences.
- The gate is an own program (`tests/gate`, no third-party code) over `gcov --json-format`: lines, methods and classes at least 80% by the class rule of `AGENTS.md`, with its own fault-injection tests (a report below the limit in each measure alone, an empty or unreadable report, an unmeasurable source).
- Version: `make -C exporters version` writes `Public/Core/Version.h`.
- Tools: gcc 16.2.0 (GPL-3.0 with the runtime exception, a never-shipped build tool, EX-29), doctest 2.5.3 (MIT, fetched by SHA-256, never vendored). A second compile with Clang and libc++ is not done: the Debian trixie package is Clang 19, below the 20.1 that `docs/exporters.md` 13 names for Unreal.
- Captures (E21): `Core/Capture/` holds the session, spool, rollover, release guard, switch parser, direction function and the performance, stability, input and audio captures, with the thresholds, segment caps and the soft and forced audio cuts of the Godot 4.8 and Unity cores. Time is always passed in (no clock exists in the core). The core runs on the game thread only and has no thread, lock or atomic; calls from other threads go through a bounded multi-producer queue that belongs to the seam (E22), whose order and drop rule are tested here with a fake host and `std::thread`. A full queue drops the call and counts `exporter.event_dropped` with reason `queue_full`; the message of that code, identical in the four trees, now says it covers both "a row the format would refuse" and "a call the full game-thread queue refused", and that neither is edited or kept. The buffers of a capture are bounded by the format caps (rows, bytes, files, notes grouped by code and value), with one limit inherited from Godot 4.8 and the Unity core for parity and not bounded here: the set of scene paths that are not in the scene table (`PerfCapture::unmapped_`, with its `exporter.scene_unmapped` note, one per distinct path cut to 120 characters) grows with the number of distinct unmapped scenes of the game, not with the length of the session. Parity for the instance capture classes compares constants only (`functions=false`): the public function names of the classes are not compared, only their limits, grammars and messages.
- Memory test (E21): `tests/memory` is its own program with the global allocation functions replaced by a live-bytes counter. It feeds 20 times the caps of each format into the capture (5 000 000 frames, 4 000 000 samples, 10 000 000 input rows, 2 000 000 sounds with 3 000 000 visuals) in one process (the four drivers run one after the other with the meter re-baselined at the start of each; there is no fresh process per driver), checks and removes every file as it appears, compares the rows found in the files with the rows fed (input: with the seed rows of each file allowed for; audio: sounds and visuals), and requires the peak above the start under 16 MiB, the second half no more than 64 KiB above the first, and a peak above 64 KiB (the measurement is not zero; a probe allocation written through a volatile pointer, an over-aligned allocation and an overflowing size must move or refuse as the standard says). The counter replaces every `operator new` and `delete` form, including the `std::align_val_t` ones. `test-unreal` also runs every driver (performance, stability, input, audio) with `--inject=keep` and `--inject=leak` (the injected run stops once the ceiling is crossed) and counts a run as red only when it exits with code 1 and prints its own failure text: a crash, an OOM kill or a timeout fails the step. The core tests also run once under UBSan with every report fatal.
- Build and UI core (E22): `Core/Build/` walks a folder with `std::filesystem` and hashes it (`Walk`, `Builder`, `Pattern`, `Platform`, `Notes`); `Core/Ui/` builds the contrast and layout exports from a scene description (`Node`, `UiOptions` with the class tables and grammars as data) with the Godot and Unity limits and codes. Links are never followed: a symlink (and, on Windows only, a junction, which is not proved here) is skipped and noted, first path in code point order. A FIFO, socket or device refuses the walk with `exporter.file_unreadable` (Godot and Unity would list it and could hang). Wiring a scene into `Node` records is the seam (E23), not proved. Limits: the walk is not safe against a concurrent writer that swaps a file for a FIFO or a link between the check and the open (the Godot and Unity walks share this); a name that is not UTF-8 is shown with U+FFFD in notes and problems, and an inset beyond 32768 is refused as `config_invalid`; a node whose parent is not an earlier record is refused as `exporter.mark_invalid` key `parent`.
- The seam (E23), outside the gate: `ShipCheck.uplugin` and three modules. `ShipCheckRuntime` has the game-thread subsystem (one frame hook at the end of the frame, the call queue drained once a frame), a Slate input pre-processor, an Enhanced Input reader for `applied`, the Blueprint function library (`StartSession`, `StopSession`, `Cue`, `Visual`, `Counter`, `InputValue`, `RecordApplied`, `MarkScene`, `IsCaptureCompiledIn`) and `UShipCheckSettings` (Project Settings, Plugins, ShipCheck). `ShipCheckEditor` has the commandlet `-run=ShipCheckManifest -ShipCheckBuild=<folder>` and the console command `ShipCheck.ExportUi [out=] [formats=] [strict]`. What decides anything is plain C++ in `Plain/` and `EditorPlain/` (the recorder, the backend, the bounded call queue, the switch translation, the class table), tested with a fake host and a synthetic clock; the files that name Unreal are translation only.
- Release guard (limits: a Test build, `UE_BUILD_TEST`, keeps the capture and is not covered; `-DSHIPCHECK_CAPTURE` given to the compiler overrides the gate; the build tool does not track the environment variable, so clean the intermediate folder between Shipping builds with and without it): nothing starts on its own (a switch `-ShipCheckCapture`, the setting `bCaptureAutostart` or a Blueprint call asks); a Shipping build compiles the capture out unless the environment variable `SHIPCHECK_RELEASE_CAPTURE=1` is set for the build and the game also has `bAllowInRelease`. The compile check builds the glue for four define sets (Development, Editor, Shipping with no opt-in, Shipping with the opt-in) with warnings as errors and reads the objects: the Shipping object files hold no recorder, backend or bus code.
- Stubs and ledger: `tests/stubs` (545 lines, a budget of 800 is a test) are our own declarations written from memory of the public API reference (no network, not checked against it until checklist step U1), one file per Epic header the seam includes, a provenance line at the top of each; `LEDGER.md` has one row per stubbed symbol ("not seen in a real engine") and the step of `docs/manual-tests.md` section 3 that checks it in a real engine. Scans fail on Epic boilerplate, on a network, process or thread name, on a module that depends on `HTTP`, `Sockets`, `Networking` or `WebSockets`, and on a symbol the seam names that is in neither the stubs nor the ledger.
- Version: `make -C exporters version` also writes `Version` (an integer, `MAJOR*1000000 + MINOR*10000 + PATCH*100 + BUILD`) and `VersionName` (the first three parts) into `ShipCheck.uplugin`; the four-part version stays in `Core/Version.h`.
- Fixture and package (E24): `make -C exporters fixture-unreal` writes `dist/fixture-unreal/` (the layout of `dist/fixture/`: `build_integrity`, `performance_budget`, `session_stability`, `input_sequence`, `audio_cues`, `ui_contrast`, `layout_stress` and `expectations.json`), **scripted**: no Unreal Engine takes part. The sessions are the rows of the conformance models fed to the core's captures with a synthetic clock, the manifest is the Starfall build folder (the Godot fixture's) through the editor module's own `ManifestRun`, and the UI files come from `unreal/fixture/scenes.json`, a hand-written scene description served to its own `UiRun`. The program fails unless the non-UI files equal the conformance samples apart from the `x-exporter` line (so they are the Godot 4.8 fixture's files), the manifest equals `docs/manifest.md` 8.2 as parsed content, the contrast screens equal `docs/ui-contrast.md` 8.4, and the non-UI expectations equal the Godot 4.8 ones; the layout and contrast files (all four screens) equal, as content, committed copies of the 4.8 fixture's files in `unreal/fixture/godot48/` apart from the signature and engine labels (the contrast file has no `export.name`, because `themes` are refused in the Unreal settings), and their expectations stay `derived` and `document` as in 4.8, X27 confirms them through the backend. `make -C exporters package-unreal` writes `dist/shipcheck-unreal-<version>.zip`: the plugin folder `ShipCheck/` only (descriptor, three modules, `LICENSE`, `NOTICE`, the developer README), deterministic (sorted entries, one fixed time, the Python of the pinned image), no binary, stub, test or tool; it refuses a link, a stray or hidden file and a version that is not `VERSION` or not in the descriptor and `Version.h`. `tools/test-package.py` is its content test and runs with `test-unreal`. **A green round trip over the scripted fixture proves nothing about Unreal.**
- Limits of this version: there is **no menu entry** (the console command only); **text overflow is not read** from a widget, so `textOverflow` is never set; the layout is read at scale 1 and the project's DPI curve is not applied; there is **no UI commandlet**, so a headless layout is unproven and is a checklist step (U13); the manifest has no automatic hook after packaging (the commandlet is the entry point); only the first local player's Enhanced Input is read.
- **Label: Unreal Engine 5.9 target; core tested in CI; not verified in Unreal.** The compile check proves only that the seam agrees with our own stubs. Nothing was ever run inside Unreal: no module load, no `.uplugin` or `Build.cs` acceptance, no value read from the engine. `docs/manual-tests.md` section 3 is the checklist; no Unreal version may be called supported before it was run. A Windows path conversion branch (`Path.cpp`) is compiled only on Windows and is not tested.

## The MonoGame and FNA exporter (`docs/exporters.md` 15)

**MonoGame 3.8.6.1 DesktopGL and FNA 26.12 tested in CI on Linux x86_64, headless, on .NET 8 and 11 runtimes; Windows, macOS, a real GPU, audio device or gamepad and other versions not tested.**

`xna/` holds `ShipCheck.MonoGame.csproj` (`net8.0`; the Unity `Core/` linked, not copied; `src/` is the runtime seam), the console tool `xna/tool/` (`shipcheck-manifest`) and `xna/README.md`, the README for developers that ships in the package (install, limits, manifest settings). `ShipCheck.FNA.csproj` compiles the same files with `SHIPCHECK_FNA` against FNA's source (`ShipCheckFnaProject`, by default `../FNA/FNA.Core.csproj` relative to the folder of `ShipCheck.FNA.csproj`, so `exporters/FNA/FNA.Core.csproj` here and `FNA/` beside `shipcheck/` in the package; output in `obj/fna/` and `bin/fna/`). The UI exports (E53) are a **marks API**: XNA has no UI tree, so `options.UiLayout` (a `(width, height, recorder)` callback) or `options.UiCurrent` reports each element, and `session.ExportUi()` or `--shipcheck-ui` has the Core build and write the UI contrast and layout stress files, each only when elements of its kind are reported (`src/UiMarks.cs`, `src/ShipCheckSession.Ui.cs`; the full API is in `xna/README.md`). An element the game does not report cannot be counted.

A game references the project and makes one `ShipCheckSession`:

```csharp
// Initialize (after base.Initialize)
var options = new ShipCheckOptions { Kinds = new[] { "performance" } };
#if DEBUG
options.AllowCapture = true;   // default false: nothing is recorded or written, whatever the command line says
#endif
session = new ShipCheckSession(this, options);
#if DEBUG
session.Start();               // or leave this out and run the game with --shipcheck-capture
#endif

// Update
session.Update(gameTime);

// after all drawing, before the frame is presented
protected override void EndDraw() { session.Frame(); base.EndDraw(); }
```

- Where they happen: `Scene(name)` (mapped by `options.Scenes`), `Cue(id, direction)`, `Visual(id, direction)`, `RecordApplied(device, control, value)`, `Counter(id, value)`; `ShipCheckSession.DirectionOf(listener, emitter)` gives a direction from 1 to 8 (0 none). `Stop()` ends early; otherwise the files are written when the game is disposed (`Game.Disposed`) or when the process ends, not at `Game.Exiting`, which can still be cancelled. Calls may come from any thread; `Log`, a counter's callable and the UI callbacks run under the session's lock, so they must not wait for another thread that calls it. They must not call the session either: from inside them `Start`, `Stop`, `Update`, `Frame`, `Scene`, `Cue`, `Visual`, `RecordApplied` and `ExportUi` are refused with `exporter.call_in_callback` and change nothing (the line is logged once per session; `Start()` returns it, `Stop()` puts it in the summary's notes, `Cue`, `Visual` and `RecordApplied` answer false). `Counter` and `Running` are allowed. Disposing the game from a callback writes the files; `Environment.Exit` from a callback ends the game without them, so call it outside callbacks. At the end of the process the session waits at most 2 seconds for a call in progress on another thread (a slow `Log`, a slow disk); past that the files are not written. To restart after a failure, set a flag and call from the game loop.
- The exporter's calls do not throw into the game for these: a capture whose file cannot be written (a full disk) or read back, or whose read of the game (a counter source, an axis) throws an I/O error, ends with `exporter.spool_failed` (one log line per session) and the others go on; a data folder that cannot be listed or holds a null character refuses the start; a counter of your own that throws is a dropped sample; a `Log` that throws is ignored. Other exceptions are not caught.
- An unhandled exception or a killed process loses the open segment of each capture: finished segments stay, the `<stem>.<kind>.shipcheck-spool` files (and, if it died while committing, a `<file name>.partial` temporary file, yours to delete) stay in the data folder, and the next start deletes the spool files.
- A gamepad that is unplugged reads as released (0) and is recorded as that change.
- `options.Stability`, `Input` and `Audio` are the Core's settings (`new Obj().Set(...)` or `Model.FromJson`), as for the other engines; `Scenes` and `Budget` too.
- Built-in counter sources: `memory_managed`, `memory_working_set`, `threads`, `handles`. The working set is also the `memoryBytes` of a performance capture.
- Input sources, polled once per update (a shorter press is lost): `pad_axis` (0 left X, 1 left Y, 2 right X, 3 right Y), `pad_trigger` (0 left, 1 right), `pad_button` (a `Buttons` value, not 0), `key` (a `Keys` value, not 0: `Keys.None` is what every key the framework does not know reads as), `mouse_button` (0 left, 1 right, 2 middle, 3, 4); `joy_device` is the player, 0 to 3. `applied` is `{"negative": name, "positive": name}` for an axis, `{"action": name}` for a trigger or button, or `{"call": true}` with `RecordApplied`; the names are `{left,right}_{x,y}_{none,independent,circular}` and `{left,right}_trigger_{none,independent}`.
- Switches, read when the session is made; `--shipcheck-capture` starts it at once (a later `Start()` then answers `exporter.capture_already_running`), and its companions count only with it (an explicit `Start()` ignores them and uses `options`): `--shipcheck-capture`, `--shipcheck-out=<folder below the data folder>`, `--shipcheck-session=<stem>`, `--shipcheck-max-segments=<n>`, `--shipcheck-kinds=a,b`.
- Files go to `options.DataFolder` (absolute, outside the game's folder), by default `<local application data>/<entry assembly name>/shipcheck` (`~/.local/share/...` on Linux). The exporter's lines go to `options.Log` (default: standard error).

`shipcheck-manifest --manifest-folder <publish folder> [--settings <file.json>]` writes `shipcheck.manifest.json` into the folder with `x-exporter` `shipcheck-xna <version>`. The settings file holds any of `build`, `rules`, `list`, `ignore`, `unexpected_report`, `references`; without it every file is listed. It runs nothing from the folder and never overwrites a manifest. Exit code 0 written, 1 refused (the code is printed), 2 wrong arguments.

**Package.** `make -C exporters package-monogame` writes `dist/shipcheck-monogame-<version>.zip` (`xna/tools/Package`): one folder `shipcheck/` with the two projects and their sources, the Core copied beside them (the projects take `Core/` when it is there, else the Unity package's), `Directory.Build.props`, `LICENSE` and the README. No NuGet lock file, no binary, no framework file; deterministic.

**Fixture.** `make -C exporters fixture-monogame` writes `dist/fixture-monogame/` (seven module folders and `expectations.json`), inside a real MonoGame game under Xvfb (`xna/tests/SeamGame/Fixture.cs`). The data are the broken samples of the section 8.2 documents: the captures are their bytes but for the signature and engine labels, so the expectations are the Godot fixture's, marked `confirmed` for the five non-UI modules: X29's `make smoke-exporters` ran those files through the backend and every figure matched. The two UI files are hand-written marks carrying the ids, colours and boxes of the Godot 4.8 fixture (`unreal/fixture/godot48/`, byte for byte but for the signature and the engine label); their expectations are Godot's, marked `confirmed`: X30 ran them through the real backend and every figure matched. The session reads a scripted host (clock, counters, input states) and the performance rows go straight into the Core's capture, because the session measures frame times itself: the fixture proves no frame time, counter or device value of a real run.

`make -C exporters test-monogame` (part of `test`) runs, in `shipcheck-exporters-monogame:3.8.6.1` without network:

- **Level 1**, on the .NET **8.0.34** runtime: the xunit tests of `xna/tests/Unit` (the session over a fake host, the tool, the source scan of `src/` and `tool/`) and the Unity tree's Core tests compiled against the `net8.0` library (conformance vectors and the 384 invalid cases among them), then the Unity `CoverageGate` over the library and the tool: at least 80% of lines, methods and classes.
- **Level 2**, compile only: the library, the tool, a strict game on DesktopGL and on WindowsDX (never run), and the game of `xna/tests/SeamGame`, with warnings as errors.
- **Level 3**: `xna/tests/SeamGame` run in MonoGame under Xvfb and llvmpipe (`renpy/tools/xvfb-exec.sh`), on the 8.0 and the 11 runtime, its files checked with the Core validator against what each scripted frame did.
- **Level 4**: the fixture (`xna/tools/fixture.sh`), its files compared with the conformance samples and its expectations with the Godot fixture's.
- **Level 5**: the package built twice (same bytes) and checked entry by entry; unpacked outside the repository beside a strict clean game, which is published with the README's manifest target and run with and without the opt-in; the tool run where no 8.0 runtime is installed.

The 80% gate is over the linked Core, the engine-free part of `src/` (driven by a fake host) and the tool; `src/Glue/` is outside it and proved by level 3.

`make -C exporters test-fna` (part of `test`) runs, in `shipcheck-exporters-fna:26.12` (`xna/Dockerfile.fna`: FNA 26.12 sources and SDL3, FNA3D and FAudio built from source, every archive pinned by SHA-256) without network, **levels 2 to 5 on FNA** (`xna/tools/run-tests-fna.sh`), with the same test and game sources built with `SHIPCHECK_FNA`. Level 1 and the coverage gate are the MonoGame run's. `make -C exporters fixture-fna` writes `dist/fixture-fna/`: the MonoGame fixture's files but for the signature, the engine label and the absent draw-call column, with `fixture-game/expectations-fna.json` (no `draw_calls_over`; the non-UI modules marked `confirmed`: X30's `make smoke-exporters` ran these files through the backend and all 11 `exf.*` checks matched, 6 runs over 5 modules; the UI modules `confirmed` too: `make up smoke-exporters` of X30 stage 2 ran both fixtures, 8 runs, 13 of 13 checks each).

The NuGet lock files (`packages.lock.json`, and `tests/Unit/packages.fna.lock.json` for the FNA build of the tests) are restored in locked mode. After changing a package, write them again in a container with network with `dotnet restore <project> -p:RestorePackagesWithLockFile=true` for each project. The FNA build of the tests has its own file, which that command does not write: also run `dotnet restore tests/Unit/ShipCheck.MonoGame.Tests.csproj -p:ShipCheckFramework=FNA` in `xna/`, with the FNA 26.12 tree beside it (`exporters/FNA/`, or `ShipCheckFnaProject`), after deleting `tests/Unit/packages.fna.lock.json`.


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

The latest local run (E6) measured 99.22% of lines (2914 of 2937), 100% of methods (287 of 287) and 94.87% of classes (37 of 39); the E5 run measured 99.05% of lines (2406 of 2429), 100% of methods and 93.75% of classes (30 of 32); the E4 run measured 99.10% of lines (2197 of 2217), 100% of methods and 93.33% of classes (28 of 30); the E3 run measured 99.40% of lines (1664 of 1674), 100% of methods and 96.15% of classes (25 of 26); two lines of `builder.gd` did not run. The lines never run need a failing disk: two in `sink.gd` (the size-mismatch branch of `commit` and the branch of `_length` for a temporary file that cannot be read back), two in `spool.gd` and four in `perf_capture.gd` (E2), all failure branches of the disk (a buffer that cannot be written, the spool of the next file that cannot be opened at a rollover). The two classes not counted are `sink.gd` (7 of 9 methods fully executed) and `stability_capture.gd` (11 of 14); `audio_capture.gd` is counted, its disk failures are tested.

Measured: `addons/shipcheck/core/**`, which is the shipped engine-free code. Not measured: `tests/**` and `tools/**`. The editor and runtime glue that later E tasks add is outside the gate (EX-6). It will be covered by the fixture project and the round trip, with the number reported.

## Facts checked on Godot 4.8 (headless)

- `JSON` returns every number as a float. A NUL inside a JSON string is replaced with U+FFFD, so a model read from JSON cannot hold U+0000.
- `DirAccess.rename_absolute` replaces an existing file. So the sink checks that the final name is free just before the rename. A second writer that creates the same name in between would be replaced. The exporters are the only writers of their own folder.
- `FileAccess.open` on a folder that cannot be written returns null with an error code and logs nothing.
- A runtime error stops only the failing function. The runner counts engine errors through a `Logger` (`OS.add_logger`) and fails the test that caused them. It works in `_process`, because an error inside `_initialize` left the process running.
- The headless binary prints `libfontconfig.so.1: cannot open shared object file` at start. This is harmless: no font is rendered.

## What is not proved here

- **The Godot 3 port (E15 to E17) is proved in Godot 3.6.3 only**, headless, with a dummy display and renderer; the 3.x release templates, the GLES2 renderer, a real window and the other 3.x versions are not. See the section "The Godot 3 editor part (E17)".
- **Godot 3 runtime (E16), unverified.** `OS.is_debug_build()` is `true` in the headless editor build the tests run: the release-build guard (`shipcheck/capture/allow_in_release`) is proved on the core with `debug_build` false and on the node by passing the flag, not by running a real release template. Joypad input is proved only through `Input.parse_input_event` plus `Input.flush_buffered_events()`, never with a real pad (a pad that is not connected has no entry in `Input.get_connected_joypads()`, so a source without `joy_device` is polled only for a connected pad and reaches the recording through `_input` otherwise). With two pads and a source that has no `joy_device`, the poll reads the connected pad whose value is largest while `_input` reports the event's own pad, so the recording can hold a second row with the other pad's value (name the pad with `joy_device` to avoid it). A physical key is read from `_input` only (Godot 3 has no `Input.is_physical_key_pressed`). `Performance` draw calls and video memory read 0 under the dummy renderer, so the node leaves them out there (`exporter.counter_unavailable` for the video memory source); a real renderer is not proved. The scene marker reads `SceneTree.current_scene.filename` and a real scene switch is proved with nodes set as the current scene, not with `change_scene`.
- **The UI exports (E6) are proved only headless.** A `SubViewport` lays the scenes out with the engine's default font metrics; a real window, a real renderer, other fonts and the editor menu entry in a real editor window are not proved (the plugin is only loaded headless). Siblings drawn behind an element are not seen (declare `bg`); `CanvasLayer` order, `top_level`, hover and focus states, `visible_characters` and rich-text colours are not read; text overflow of a `Button` or a `RichTextLabel` is not reported; no locale matrix (text per language needs separate screens); content-scale stretch is not emulated; the platform safe area is deliberately not used.
- **The Unity Core is not proved inside Unity.** It compiles as netstandard2.1 and passes the vectors and the limit tests in a plain .NET runtime; no Unity version has compiled or run it, and the seam of E9 is compiled only against stubs (`docs/manual-tests.md`). The Godot runtime node has not run inside a game with a window, a real renderer or a real scene switch: a headless child process and a fake `current_scene` prove the plumbing. Real draw-call numbers, real frame times, a real release export (the guard is proved with the debug-build flag as an argument; `OS.is_debug_build()` is true in the test binary) and Windows are not proved. The performance, stability, input and audio captures are built on the runtime core. E4 is proved only with synthetic events, `Input.parse_input_event` in a headless child and a synthetic clock: no real gamepad, no real renderer (GPU memory is 0 headless and refused), no real window focus or paused game, and `window_input` ordering is proved headless only. The manifest hook is proved only for a pack export; a platform export (an executable) needs export templates, which the image does not have, so whether the executable is final when the hook runs is not proved (use the command). The plugin has not been used from the editor window (only headless). Windows paths and a build folder on another file system are not proved. A build of exactly 100000 files is tested through the lowered limit (`max_files`), not with 100000 real files.
- **Input events of a secondary window are not recorded.** The recording subscribes only to `window_input` of the root window, so an event that Godot delivers to another `Window` (a popup or a separate window of the game) is not recorded.
- **A key with only `keycode` set maps to code 0.** An `InputEventKey` with `physical_keycode` 0 (only `keycode` set) is recorded as the code 0 and is ignored unless the game maps code 0 (the Godot 3 port refuses a mapping of code 0, E56). The mapping uses the physical key only.
- **The audio log is proved only with synthetic calls.** `cue` and `visual` are proved with a synthetic clock and a headless node; no real `AudioStreamPlayer` was played, so whether the game calls them at the moment the sound is heard is the developer's, and no automatic hook exists (Godot 4.8 has no signal for the start of a sound). The direction helpers are proved on real `Camera2D`, `Camera3D`, `Node2D` and `Node3D` in the tree, headless: not with a moving listener, a `Camera2D` that ignores rotation (its view does not turn although `global_transform` does: pass the facing to `direction_2d`), a skewed or non-uniform scaled listener transform, or a game that has its own listener (`AudioListener2D` or `3D`, which may sit elsewhere than the camera). The quiet gap uses the backend's default window (200 ms) as the setting `shipcheck/audio/window_ms` says: if the backend's property `shipcheck.audio-cues.window-ms` is raised, raise the setting too, or a cut may fall inside a window. A log whose events never have a quiet moment is cut at the cap and may show a false finding at the seam (`exporter.rollover_forced` says so).
- **No real backend round trip.** The vectors prove the bytes and the limits of each format document. A round trip through the real backend is X20/X21.
- **The network scan reads names only.** `tests/unit/test_security.gd` scans the shipped source for network and process APIs, URLs and secret-like assignments. It proves nothing about the engine itself.
- **The GitHub run has not been checked for this task.** `.github/workflows/exporters.yml` (X19) runs this lane on GitHub, but its result for E6 is not known here. The image runs as uid 1000 with read-only mounts and copies the project to `/tmp`, so a runner whose checkout belongs to uid 1001 should work, but this has not been checked on GitHub.
