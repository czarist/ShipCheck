# Engine exporters

| | |
| --- | --- |
| Version | **0.1.2** |
| Status | **approved** 2026-12-19 (`DECISIONS.md` #51 to #54). |
| Owner | the exporters lane (section 5); the seven input formats stay owned by the backend lane. |
| Consumers | the proposed exporters lane (E tasks, section 11), infra (the lane's Makefile entry, workflow, release assets, the round-trip smoke) |
| Reads, never changes | `docs/manifest.md` 0.1.5, `docs/input-sequence.md`, `docs/performance-budget.md`, `docs/audio-cues.md`, `docs/ui-contrast.md`, `docs/layout-stress.md`, `docs/session-stability.md` (each: format section 2 or 3, limits, section 8 samples; five of them, `performance-budget.md`, `audio-cues.md`, `ui-contrast.md`, `layout-stress.md` and `session-stability.md`, also have a section 8.7 "Producing ..." guidance; `manifest.md` and `input-sequence.md` end at 8.6 and have none) |
| Related | `docs/modules.md`, `docs/module-interface.md` ("Engine adapters"), `docs/testing.md`, `SECURITY.md`, `DECISIONS.md` #6, #10, #11, #13, #21, #24, #49, `AGENTS.md` ("Rules for all agents", "Testing doctrine") |

"Must", "never" and "may" are normative once the document is approved. Unknown engine facts are marked **to be checked in the implementing task**; this document names only engine APIs that the author is sure exist and invents none.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-19 | First draft (B31): scope, engines, the mapping of each of the seven formats, architecture, lane, tests, versioning, distribution, security, decisions EX-1 to EX-16 and the tasks. |
| 0.1.1 | 2026-12-19 | approved 2026-12-19, DECISIONS.md #51-#54; ownership moves to the exporters lane. E1 settles EX-6 as (b): no GDScript coverage tool is adopted (the one found, a GUT-based MIT addon, would add a test framework and is not proved on Godot 4.8), so the gate on Godot `core/` is the test runner's own line counter (`exporters/README.md`, "Coverage"). |
| 0.1.2 | 2026-12-19 | E2 settles, for Godot 4.8 (checked headless in the pinned image): `OS.get_cmdline_user_args()` carries the switch; `Performance.get_monitor` has `MEMORY_STATIC` and `RENDER_TOTAL_DRAW_CALLS_IN_FRAME` and answers in the headless run (draw calls 0, a dummy renderer: the capture leaves `drawCalls` out under the headless display server, so a zero is never taken for a measurement); the rule for what a killed process leaves (4.3): at the next start the spool files of ours in the capture folder (`*.shipcheck-spool`, a valid stem and kind) are deleted and said (`exporter.spool_discarded`), one capture runs per folder at a time; frames that come before the first scene marker are written, as `docs/performance-budget.md` 2.4 allows (unscoped; the backend reports them as `frames_without_scene`); only a file of two or more scenes with no marker at all, which 2.4 refuses (`missing_member`, `invalid_value`), is not written: its frames are counted (`exporter.frame_dropped`, reason `no_scene`). The frame time is `round(delta / Engine.time_scale * 1000000)`, so a slowed game is measured as the machine ran it. A wrong `--shipcheck-*` argument starts nothing (`exporter.switch_invalid`). A capture with no frame writes no file (`exporter.segment_empty`). |

## 1. Goal and scope

Every module of ShipCheck reads a file that the game's developer has to produce: a manifest, a recording, a capture, a log, an export. The formats are engine-neutral on purpose (`DECISIONS.md` #10), and five of them (not the manifest and not the input sequence, whose documents end at 8.6) have a section 8.7 that says "a producer needs ...". Writing a producer by hand is the main barrier to using the product. **An exporter is a small engine plugin that is that producer**: it reads what the engine already knows, asks the developer only for what the engine cannot know, and writes the file exactly as the format says.

| # | Input (file name suffix) | Kind | When the exporter runs | Needs a running game |
| --- | --- | --- | --- | --- |
| 1 | Build manifest (`shipcheck.manifest.json`) | editor-time | after a build, over its output folder | no |
| 2 | UI contrast export (`*.ui-contrast.json`) | editor-time | a script opens each screen state and walks the UI tree | a scene tree, not a player |
| 3 | Layout stress export (`*.layout-stress.json`) | editor-time | the same, once per resolution of a matrix | a scene tree, not a player |
| 4 | Performance capture (`*.perf-capture.json`) | runtime | a play session (a person or a harness) | yes |
| 5 | Input sequence recording (`*.input-sequence.json`) | runtime | a play session | yes |
| 6 | Audio cue log (`*.audio-cues.json`) | runtime | a play session | yes |
| 7 | Session stability series (`*.session-stability.json`) | runtime | a long play session or a soak harness | yes |

"Editor-time" means no player is needed: a command or a build step produces the file, so it can run in the game's own CI. "Runtime" means a **capture** that is started and stopped and holds bounded memory (section 4).

**Out of scope, always.**

- **No execution of builds.** Nothing here runs a build of an analysed game (`AGENTS.md`, `DECISIONS.md` #49). The exporters run **inside the developer's own project** (the editor, or the game being developed with the plugin enabled), which is the developer's own code. The manifest exporter reads the bytes of a build folder to hash them and never runs or modifies them.
- **No screenshots and no image decoding** (as `docs/ui-contrast.md` decision UC-1 and `docs/layout-stress.md`): exported data only.
- **No network, no telemetry, no account** (section 9).
- No change of any format, of any REST contract or of the backend. If a format would need a change, it is a decision of section 10, never done here.
- No engine-file parsing by the backend and no profiler-file import (`docs/performance-budget.md`, PB-13): the exporter runs in the engine and writes the ShipCheck format; nothing converts a foreign file.
- `docs/SPEC.md` lists "deep, automated engine instrumentation" as a non-goal. An exporter reads a handful of counters, walks a UI tree and wraps three calls; it is **light** instrumentation. EX-12 asks the owner to confirm that reading.

## 2. Engines and versions

| Engine | Licence of the engine | Can its tooling run in our Docker without an account | Verdict |
| --- | --- | --- | --- |
| **Godot 4** | MIT | **Yes.** The editor binary runs headless (`--headless`) on Linux with no sign-in; official binaries are public downloads that can be pinned by SHA-256 | **First** |
| **Unity** | proprietary (EULA) | **No.** The editor needs an activated licence, which even the free Personal tier ties to a Unity account; CI images for Unity activate with an account-derived licence file. `AGENTS.md` forbids accounts and paid services for the project | **Second, with limits** (below) |
| **Unreal** | source-available under Epic's EULA | **No.** Getting the engine needs an Epic account and the EULA; a source build is tens of GB; the plugin is C++ built against that tree | **Not planned** |

**Godot first, and why.** It is MIT, so the project's own rules (MIT, no accounts, everything in Docker) hold completely: the real engine runs in CI, a fixture project produces every file, and the files go through the real backend. Its editor API is small (`EditorPlugin`, `EditorExportPlugin`) and its counters cover the performance and session formats (`Performance.get_monitor`). A GDScript plugin works with the standard Godot build; the C# (.NET) build is not required of users (EX-5). It also matches `docs/modules.md`, which names Godot as the MVP engine in several examples.

**Unity second, with a split that makes most of it testable.** Unity is the engine most indie developers use, so leaving it out would leave out most of the audience. The part that needs an account is only the part that touches the Unity API. The design therefore has two layers (section 4.2):

- **Core**: plain C# with no `UnityEngine` or `UnityEditor` reference (the writer, the limit checks, the canonical serializer, the capture buffers, the rollover logic). It targets `netstandard2.1`, which the Unity versions in use accept (**to be checked in the implementing task**: the minimum Unity version and its supported API surface). It compiles and its tests run with the .NET SDK in Docker, against the golden files of section 6. This is the part that carries the format rules and where a bug would produce a wrong file.
- **Seam**: thin `MonoBehaviour`, `EditorWindow` and `IPostprocessBuildWithReport` classes that read Unity data into the Core's plain model. **It cannot be compiled or run in our CI**, because the real `UnityEngine.dll` comes with the editor. What can be done without an account: compile the seam files against **stubs written by us** that declare only the Unity members we call. That proves our code is internally consistent and names no member that we did not stub; it does **not** prove that the real Unity has those members with those signatures. Section 6.4 lists what stays unproved and how it is covered (a manual checklist run by a person with a Unity licence, and a README label that says so).

**Unreal** has no free, account-less, containerisable path, and a C++ plugin tied to an engine tree is a large cost for the benefit. Not planned; the formats are documented, so a developer can write a producer by hand. A later owner decision can add it; this document would be revised.

**Versions.** Nothing is pinned here (`DECISIONS.md` #6). The first task of each engine pins: the Godot 4.x release (latest stable at that moment, official Linux binary by SHA-256, recorded in `docs/testing.md` "Tools"), the Unity minimum version (the oldest LTS that supports `netstandard2.1` and the editor APIs used; the exporter claims only versions that were checked), the .NET SDK image, the test frameworks. A claim of compatibility covers **only the versions the tests ran**: the Godot version in CI, and for Unity the Core's target framework (the seam's range is stated as "not tested in CI"). EX-15 asks whether to run a second Godot version.

## 3. Mapping to each format

For each input: what the engine fills, what the exporter computes or copies, what the developer must declare (the format has **no default** for it, so the exporter must not invent one), and how the limits are met. The rules are the formats' own; sections are cited as `<document> <section>`.

**Rules that hold for all seven.**

- **Integers only.** Every number that a format reads as an integer is written as an integer, produced by integer arithmetic where the engine gives a float (time in microseconds or milliseconds by the unit of the format, values in millionths, sizes rounded as the format says). A decimal is written from an integer count of millionths by text, never through a float-to-string call, so the bytes do not depend on the language, the locale or the engine's number formatting (`docs/input-sequence.md` 3.1, `docs/performance-budget.md` 2.7).
- **Strings.** Ids are mapped by the developer's table to the format's id grammar (`^[a-z][a-z0-9_]{0,31}$` and the others); the exporter **refuses** an id that does not match and never rewrites a name silently, because two names that collapse to one id would merge two things. Free-text labels have control characters removed and are cut **to the length of their own member**: `name`, `engine`, `build`, `hardware`, `profile` to 120 code points (1 to 120 in the formats, so a label that is empty after cleaning is **omitted**, see below); `build.version` of the manifest to 64 code points (1 to 64). `build.platform` is not a free label: it has a grammar (`^[a-z0-9][a-z0-9_.-]{0,39}$`) and a value that does not match is omitted, not cut. A label is allowed to be altered where an id is not. **An optional label that is empty is never written as an empty string** (every label member is 1 or more code points, and an empty one is `invalid_value`, `docs/performance-budget.md` 2.3): the member is left out.
- **No wall-clock time, no path, no user name in a file.** The clock inside a file is the session's monotonic clock; labels never default to a machine or user name (section 9). Wall-clock time may appear only in a **file name** (section 4.3), never in the content.
- **The limits of each format are guarded before a file is committed** (the tables of each section 2.8, 3.7, 2.7): the exporter counts as it writes, and a file that would break a limit is never written whole. The runtime exporters **roll over** to a new file before the cap; the editor-time exporters **fail with a clear message** (or split into several files where the format allows several, as `layout-stress`: up to four per run). Nothing is silently cut. The backend refuses a file over its limit with `too_many_items` or `too_large`; an exporter that produces one is a bug of the exporter.
- **Strict profile.** UTF-8 without a byte order mark, LF line ends, no duplicate member names, no `NaN`, no exponent, no leading zeros, no member that the format does not list. The only free members are `x-`; an exporter may write **one** top-level `"x-exporter": "shipcheck-godot 0.1.0"` (a short string, counted by the limits, accepted at the top level of every format: confirmed at E1, all seven accept a top-level `x-` member; `docs/layout-stress.md` 2.2 refuses it only inside `export`, `viewport`, `safeArea` and `clip`).
- **What the exporter says it did.** Besides the files, an exporter prints a summary through the engine's own log and returns it to the caller: counts per file, and every element omitted or assumed, each with a **stable code** and parameters (EX-8). No extra file is written (a summary file next to the outputs could itself be mistaken for an input).

### 3.1 Build manifest (`docs/manifest.md`)

| Field | Source |
| --- | --- |
| `files[].path`, `size` | **Computed** by walking the build output folder after the build: normalised relative path (`/`, no `..`, at most 1024 code points with the build prefix, `docs/manifest.md` 3.6), size in bytes. The manifest itself is never listed (3.5). |
| `files[].sha256` | **Computed**: streaming SHA-256 (lowercase hex) in chunks, never loading a file whole. Godot has `FileAccess.get_sha256` (**to be checked**: static signature and chunking); C# uses `System.Security.Cryptography`. |
| `build.name`, `version`, `platform` | Copied from the engine's project settings and the export preset or build target, mapped to `build.platform`'s grammar (`windows-x64`, `linux-x64`); a preset that does not map is left out (the member is optional). |
| `files[].required`, `critical`, `group` | **Declared by the developer** in the exporter's settings (a list of path patterns to the three labels, expanded **by the exporter** over the real file list, so the manifest holds exact paths: globs are not in the format: `docs/manifest.md` BI-5 and 3.4 "Glob patterns (`allow`) are not part of 0.1.0"). Defaults are the format's own (`required` true, `critical` false, group `default`). |
| `files[].references` | **Not filled by an engine exporter in 0.x.** The format has the developer declare references, and packed engine builds do not expose them as files (a Godot export is mostly an executable and one `.pck`: the resources inside are not entries of the inventory). The developer may declare references in the settings; a target need not be listed in `files` and may even be the manifest itself (`docs/manifest.md` 3.5); rule BI7 checks that it **exists in the build**. The exporter therefore checks each target against the **walked build folder** (or the manifest's own path), not against the list it wrote, and refuses a reference to a path that is in neither (a manifest that fails its own check is a bug). |
| `unexpected.report`, `ignore` | Declared (default off, `docs/manifest.md` 3.4). |

Where it runs: **after** the engine has written the build, because the hashes are of the final bytes. Unity has `IPostprocessBuildWithReport` and `BuildSummary.outputPath`. Godot's `EditorExportPlugin` is called around an export; whether a hook runs **after** the platform files are final is **to be checked in the implementing task**, and the fallback is a command (`godot --headless --script ...`) run by the developer's CI after the export. Either way the manifest is written **into the build folder**, because a manifest beside a zip is not read (`docs/manifest.md` 1) and the developer then zips the folder.

Limits: 100000 files, 1000 references per file and 500000 in all, 64 groups, 1000 ignore entries, 8 MiB. A build of more than 100000 files cannot have **every** file listed in format version 1 (a manifest is a statement of what the build must contain, and a subset is a valid one: `docs/manifest.md` 3.2 and 3.4). The exporter does not silently list a subset: it refuses with `exporter.limit_files` unless the developer's settings name what to list (the critical and required files, by the patterns above) and say whether `unexpected.report` stays off (it must, since unlisted files would all be reported); whether the format should allow more entries is a decision for the format owner (section 10, EX-2 lists it with the other format observations).

### 3.2 UI contrast (`docs/ui-contrast.md`)

| Field | Source |
| --- | --- |
| `screens[].id` | **Declared**: the developer lists the screen states to export (scene paths or a UI table), each with an id. The exporter instantiates each, lets it lay out, and walks it. |
| `elements[].id` | Computed from the node path under the screen, mapped to the id grammar `^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$`; an over-long path is **refused** with `exporter.id_too_long`, not shortened (a shortened id could collide). |
| `kind` (`text`, `component`, `exempt`) | **Declared**: an explicit mark on the node (a Godot metadata key or group, a Unity component) wins. EX-7 decides whether a documented table from node class to kind is used for unmarked nodes. A node with neither is **omitted and counted** with `exporter.element_unmarked`; it is never written as `exempt`, because `exempt` means "not judged" and would hide the omission. |
| `fg` | **Computed**: the resolved colour that reaches the screen: the style or theme colour (Godot `Control.get_theme_color`; Unity `Graphic.color`) with the node's own and its ancestors' opacity multiplied into the alpha (`modulate`, `CanvasGroup.alpha`). Converted to `#rrggbb` or `#rrggbbaa` by integer rounding of each channel, one rule, documented. |
| `bg` | The format needs **one opaque colour immediately behind** the element (`docs/ui-contrast.md` 2.7). The engine does not know it for a gradient, an image or a 3D scene. The exporter resolves it only when the nearest ancestor with a visible background is a **flat opaque colour** (a `StyleBoxFlat` background colour, a flat `Image` colour); otherwise the element is omitted with `exporter.background_unknown`, unless the developer declares the background colour or the light and dark samples on the node (the format's own answer for varying backgrounds, UC-16). Never an average, never a guess. |
| `sizePx`, `weight` | **Computed** from the font size as the player sees it at the **reference resolution the developer sets** (one setting per export); points converted by the format's rule (points times 4/3, rounded by the exporter and documented). Weight is declared where the engine has no weight (a font file's weight is not an engine property in every engine: **to be checked**). |

Limits: 100 screens, 5000 elements per export, four exports per run (one per theme: the exporter writes one file per theme and names it by the theme), ids at most 64, colours 9 characters, depth within 6.

Needs a layout pass without a player: a scene opened by a script, let to lay out for a frame or two, then walked. Whether this works in Godot's `--headless` mode (the dummy display and text servers), and what Unity needs for the same in batch mode, is **to be checked in the implementing task** and is the main risk of E7 (section 11).

### 3.3 Layout stress (`docs/layout-stress.md`)

| Field | Source |
| --- | --- |
| `layouts[]`: `screen`, `viewport.width`, `height` | **Declared**: the screen list (as 3.2) and the **resolution matrix** (a setting; the suggested set is in `docs/layout-stress.md` 8.7). The exporter sets the viewport size and lets the UI lay out once per entry. |
| `safeArea` | **Declared** by the developer (the game's promise); absent means the rule does not run. The exporter never derives it from the platform. |
| `elements[].x`, `y`, `w`, `h` | **Computed** in viewport pixels after the layout pass (Godot `Control.get_global_rect()`; Unity `RectTransform.GetWorldCorners` converted to the canvas's pixels, after `Canvas.ForceUpdateCanvases`), rotation as the bounding box, **rounded outward** (floor of the origin, ceiling of the far edge) so a box never shrinks (`docs/layout-stress.md` 8.7 step 3). |
| `id`, `parent`, `z`, `clip`, `scrolls` | `id` as 3.2; `parent` the nearest **exported** ancestor (an unexported container is skipped in the chain; the chain is at most 16 deep and a parent must come first, so the walk is a depth-first preorder); `z` from the engine's sort order; `clip` from the node's clipping property (Godot `Control.clip_contents` with the node's own rectangle); `scrolls` true for the engine's scroll container. |
| `kind`, `interactive` | **Declared** as in 3.2. `interactive` has no default in the format: a button that is not marked and not in the class table is omitted and counted, so it is never silently unjudged. `decor` is declared. |
| `textOverflow` | **Copied from the engine's own report** where it has one (the format names the idea; Unity's `TMP_Text.isTextOverflowing` is cited there as an example). Where the engine has no cheap report, the member is left out (default `false`), which the format allows; the exporter does not measure text. **To be checked** per engine. |

Limits: 120 layouts, 1000 elements per layout, 10000 per export, 256 interactive per layout, 16 ancestors, four exports per run. An export that would pass a cap is split by screen into up to four files; a fifth is refused with `exporter.limit_exports`.

The same lay-out-in-a-script risk as 3.2 applies, plus: some engines lay a UI out lazily or per-frame; the exporter waits a fixed, documented number of frames per layout, which is a **setting**, and says in the summary if an element's box changed between the last two frames (`exporter.layout_unstable`) so a half-finished layout is not exported as final.

### 3.4 Performance capture (`docs/performance-budget.md`)

| Field | Source |
| --- | --- |
| `frames[]`: `t`, `ft` | **Computed** per frame: `t` the session clock in microseconds (Godot `Time.get_ticks_usec()`; C# `System.Diagnostics.Stopwatch`, not a float `Time.realtimeSinceStartup`, which loses precision over hours); `ft` the engine's own frame time (Godot `Node.get_process_delta_time()`, Unity `Time.unscaledDeltaTime`) converted by `round(delta * 1000000)` with one documented rounding. `ft` is clamped to the format's range 1 to 60000000 **only by refusing the row and counting it** (`exporter.frame_dropped`), never by editing. `t` must be **strictly increasing**: a row whose `t` is not greater than the previous one is dropped and counted. |
| `metrics`: `drawCalls`, `memoryBytes` | **Computed**: Godot `Performance.get_monitor(Performance.RENDER_TOTAL_DRAW_CALLS_IN_FRAME)` and `Performance.MEMORY_STATIC`; Unity `Profiler.GetTotalAllocatedMemoryLong()`, and for draw calls a recorder (**to be checked**: in a Unity player build the per-frame draw-call counter is not the editor-only `UnityStats`). A metric the engine cannot give is **left out of `metrics` for the whole capture** (the format has no gaps in a row). Headless Godot reports no real draw calls (a dummy renderer): tests prove the plumbing, not the number. |
| `scenes`, `markers` | **Declared**: a table from the scene (a Godot scene path, a Unity scene name) to the format's scene id. The exporter writes `[t, sceneIndex]` when the table says the current scene changed (Godot `SceneTree.current_scene`; Unity `SceneManager`'s active-scene change, **to be checked**), and a session without scene tracking writes `"scenes": ["session"]` and no markers, as the format allows. A scene not in the table is not a marker: its frames stay under the previous marker, and the exporter says so once (`exporter.scene_unmapped`). |
| `budget` | **Copied** from the developer's own budget table (the format's members, `minFps`, `sustainMs`, ...), validated against the ranges of `docs/performance-budget.md` 3.2 before writing. The exporter never sets a budget by itself. |
| `capture.name`, `engine`, `hardware` | Labels. `engine` is the engine name and version string. **`hardware` is omitted unless the developer sets it** (never an empty string, see the rules at the head of section 3; section 9: it is a machine fingerprint that would travel in a shared file). |

Limits: 250000 frames per capture, 10000 markers, 32 scenes, 8 MiB. **Rollover** (section 4.3): at about 90% of the frame cap, or when the file would pass about 6 MiB, the exporter finishes the file and starts the next. Each continuation file **starts with a marker for the scene running at its first frame**, so no frame is "unscoped" (`docs/performance-budget.md` 2.4), and repeats the `budget`. A scene visit that spans two files is two visits (the backend judges files alone: the sustained-low-FPS window does not cross files; the exporter says so in its README as a known limit of segmenting).

### 3.5 Input sequence (`docs/input-sequence.md`)

| Field | Source |
| --- | --- |
| `devices[]`, `controls[]` | **Declared** by the developer's mapping: which device (the format's ids, `gamepad`, `keyboard`, `mouse`) and which controls (`name`, `type` `axis`, `trigger` or `button`, and the `stick` label that pairs two axes). The engine's own device names are mapped to the id grammar by the developer (the exporter never uses a vendor string as an id). |
| `events` rows `[t, d, c, v]` | **Computed** from the engine's raw input events (Godot `InputEventJoypadMotion` with `axis` and `axis_value`, `InputEventJoypadButton`, `InputEventKey`; Unity: the Input System's events, **to be checked** for the exact subscription point). `t` in microseconds from the session clock, `v` converted to millionths by a documented rounding and written as the format's decimal (at most six digits), a button as exactly 0 or 1. Raw means before any dead zone: the exporter must read the event, not an action strength. |
| `applied` rows | The value **the game used**: what the engine reports after the game's own dead zone, curve and smoothing. The engine cannot know which of the game's variables that is. The developer maps each control to the game's **action** (Godot: the `InputMap` action's strength, `Input.get_action_strength`, after the action's own dead zone; Unity: the Input System action's value), or calls an explicit `record_applied(control, value)` for a custom pipeline. Without a mapping the document has no `applied`, and the format says the dead-zone and response rules then do not run (`docs/input-sequence.md` 3.2). Whether sampling an action each frame gives the same value the game really used is **to be checked** (it depends on the game's own pipeline). |
| `recording.name`, `profile` | Labels, declared. |

Rows are written only on a **change** of a value or at the start (a producer may write changes, samples or both, `docs/input-sequence.md` 3.5): the exporter writes changes plus one row per control at the first frame, so a resting stick is evidence of rest. `t` never goes backwards within an array, which the exporter's own queue guarantees by timestamping at the point it receives each event, and `v` ranges are checked per control type (an `axis` outside -1 to 1 is a bug of the mapping and is refused).

Limits: 500000 rows in `events` and `applied` together, 8 devices, 64 controls per device, 8 MiB. The rollover is by **row total**, with the header (devices and controls) repeated and **each continuation starting with one row per control with its current value**, so the file is self-contained.

### 3.6 Audio cue log (`docs/audio-cues.md`)

| Field | Source |
| --- | --- |
| `cues[]`: `id`, `role`, `alternatives`, `directional`, `windowMs` | **Declared**: the game's sound table, which the exporter reads from the developer's own table resource (Godot: a `Resource`; Unity: a `ScriptableObject`; **the engine-native shape is designed in the implementing task** and is not a ShipCheck format). `role` (`gameplay` or `flavor`) has **no default** in the format and none in the exporter: a cue without a role is refused (`exporter.cue_role_missing`). The AI never classifies it (AC-2) and neither does the exporter. |
| `visuals[]` | Declared: the ids of the visual events that may be an alternative. |
| `audioEvents` `[t, c, d]` | **Computed** at the call site: the game routes its sounds through **one function** (`ShipCheck.cue(id, direction)`) or the exporter's wrapper node around the engine's player (Godot `AudioStreamPlayer`, Unity `AudioSource`). **There is no engine-wide hook** that sees every sound, so this is not automatic: the developer changes the call sites (or the wrapper replaces them in one place). `d` is the sector 0 to 8 from the **producer's** camera; the exporter offers a helper that turns an angle into the sector index of `docs/audio-cues.md` 2.7 (integer arithmetic on a whole-degree angle) and otherwise takes the developer's value. A directional cue logged with `d` 0, or a non-directional one with `d` above 0, is refused at the call (`exporter.direction_mismatch`), because the backend would refuse the file. |
| `visualEvents` `[t, v, d]` | The same: `ShipCheck.visual(id, direction)` at the place the game shows the icon, caption or flash. A caption system logs each caption it displays. |

Limits: 64 cues, 64 visuals, 16 alternatives per cue, 100000 audio events, 150000 visual events, 8 MiB. **Rollover points are chosen, not forced**: the backend judges a file alone, so a sound at the end of one file and its visual at the start of the next would be reported as uncovered. The exporter starts looking for a cut at about 90% of a cap and cuts only after a quiet moment longer than the **largest `windowMs` of the catalogue** (at most 10000 ms) with no cue pending; it forces the cut at 100%. A forced cut is reported (`exporter.rollover_forced`) because it can create a false finding at the seam.

### 3.7 Session stability (`docs/session-stability.md`)

| Field | Source |
| --- | --- |
| `resources[]`: `id`, `kind`, `unit`, `maxGrowthPerMinute` | **Declared**: the developer lists what to sample, with the kind and unit that the format pairs (`memory` and `gpu_memory` are `bytes`; `handles`, `threads`, `objects` are `count`; a disagreement is refused by the exporter before the backend would). A growth limit is written only when the developer sets one. |
| `samples` `[t, v]` | **Computed** by a timer (default one sample per second, a setting; the format needs enough samples for a trend, `docs/session-stability.md` 4.4): `t` in milliseconds from the session clock, **strictly increasing** per resource (a tick whose `t` is not greater is skipped and counted), `v` an integer in the declared unit. Sources: Godot `Performance.get_monitor` (`MEMORY_STATIC`, `OBJECT_COUNT`, `OBJECT_NODE_COUNT`) and `OS.get_static_memory_usage()`; Unity `Profiler.GetTotalAllocatedMemoryLong()` and, for handle and thread counts, the .NET process counters (`System.Diagnostics.Process`, **to be checked** under Unity's runtime). Godot has no handle or thread counter in its API as far as the author knows (**to be checked**): those kinds are then **not offered** for Godot, not faked. |
| `session.warmupMs` | **Declared** (the game knows when it has settled). A **continuation file** declares `warmupMs` 0: the warm-up of a file is counted from that file's own first sample (`docs/session-stability.md` 2.7), and the game is already warm. |

Limits: 16 resources, 50000 samples per resource and 200000 per file, 8 MiB, three files judged per run. At one sample a second the per-resource cap is about 13.9 hours; the rollover is by the first cap reached.

### 3.8 What no exporter can know (summary of the declarations)

The developer must state, once, in the engine's own settings, and the format refuses to default it: element `kind` and `interactive` and the `exempt` and `decor` classes (UI formats); the `gameplay` or `flavor` role and the alternatives of every cue; the resource `kind` and `unit`, the growth limits and the warm-up; the screen, scene and resource ids; the reference resolution, the resolution matrix and the safe area; the budget; the mapping of controls to the game's actions; and `critical`, `required` and `group` of build files. Everything else is read from the engine.

## 4. Architecture

### 4.1 Layers (the same in every engine)

```text
 engine data  ->  [engine seam]  ->  plain model  ->  [validator]  ->  [canonical writer]  ->  [file sink]
 (nodes, counters,                   (the format's    (limits, ranges,   (integers, strict      (temp file,
  build folder)                       members as       ids, order)        profile, fixed layout)   rename, size check)
                                      plain data)
```

- **Model**: plain data with the format's members and nothing else (no engine type crosses into it).
- **Validator**: applies the format's checks to the model, mirroring the backend's content-level rules (members, ranges, id grammar, uniqueness, order, references, counts) and reports problems with stable codes. A model that fails is never written. It is **not** a second authority: the backend remains the authority and the round trip (6.2) is what catches disagreement.
- **Canonical writer**: serialises the model. The layout is the one that each format's section 8.2 uses for its generated samples (header lines, one row per line, LF at the end), so the bytes are reproducible. Section 8.2 of each of the six module formats pins "Size and SHA-256" of every sample file, so those goldens are byte for byte; only the manifest (pretty-printed, SHA-256 of the build files only) is compared as parsed content (4.4).
- **File sink**: writes to a temporary file in the destination folder, checks the size (at most 8 MiB, with margin), then renames; a name that exists gets the next counter and **is never overwritten**; a failed write removes its temporary file.

The first three layers have **no engine dependency**, which is what makes them testable in Docker for both engines.

### 4.2 Per engine

**Godot (GDScript, folder `addons/shipcheck/`)**

- `core/`: model, validator, writer, sink, segment (rollover) logic: plain `RefCounted` classes, no `Node`.
- `editor/` (`@tool` scripts): an `EditorPlugin` that adds tool-menu entries (`EditorPlugin.add_tool_menu_item`), an `EditorExportPlugin` for the manifest hook, the settings, and a headless command script for CI use (`godot --headless --path <project> --script <script> -- <args>`; **to be checked**: a script run with `--script` can walk a scene's `Control` layout in headless mode).
- `runtime/`: an autoload singleton (the capture session: `start`, `stop`, `cue`, `visual`, `scene`, `record_applied`), the per-frame sampler, the sampling timer, the spool and rollover. Autoloads are the engine's own mechanism for a global; the plugin registers it when enabled.
- Settings in the project's own settings (`ProjectSettings` keys under `shipcheck/`), tables in `Resource` files. These are **engine-native configuration, not a ShipCheck format**: no backend reads them, no contract defines them, and the exporter README lists them.

**Unity (C#, UPM package `com.shipcheck.exporter`)**

- `Core/` (plain C#, no Unity reference, `netstandard2.1`): model, validator, writer, sink, segment logic, capture buffers. Compiled by Unity from source (a `.asmdef` includes the folder) and by the .NET SDK from **the same source files** (`<Compile Include>` in the test project), so there is one copy of the logic.
- `Editor/` (seam, editor-only assembly): `IPostprocessBuildWithReport` for the manifest, a menu command or `EditorWindow` for the UI exports.
- `Runtime/` (seam): a `MonoBehaviour` that samples and a static entry point for `cue`, `visual`, `scene`.
- Settings and tables as a `ScriptableObject`.

### 4.3 The runtime capture

- **Start and stop.** Four ways, all opt-in: a call from game code (`ShipCheck.start_session`), a **command-line switch** read at start (Godot `OS.get_cmdline_user_args()`; a Unity player's command line, **to be checked**) for a harness or CI run, a developer-chosen hotkey (off by default), and the editor's own play button through a setting. Stop is a call, a quit notification or the editor stopping play; a quit always **finalises** the files (best effort: if the process is killed the spool files remain and the next start deletes them, say `exporter.spool_discarded`, by the rule of 0.1.2).
- **Bounded memory.** The capture never holds a session in memory. Rows go into a **fixed-size buffer** (a few thousand rows, preallocated primitive arrays) and are written to a **spool file** per array when it fills; at the end, or at a rollover, the spools are joined into the one JSON document (the formats put the arrays in one object, in a fixed order). The memory held is the buffer plus the counters, whatever the session length, and a test proves it with a synthetic session far over the caps (6.1).
- **Per-frame cost.** The sampler appends integers and reads the counters; it allocates nothing in the steady state (preallocated buffers, no string building per frame). The cost per frame is **measured** (6.1) and stated in the README; a capture that costs the game its budget is useless for performance work.
- **Rollover.** At the thresholds of section 3 the segment is finalised and the next starts, with the header and the "current state" rows each format needs to stand alone. The number of segments is **bounded by the number the backend judges** (six for captures, recordings and logs, three for session series, `docs/performance-budget.md` 1.1 and the others): after that the capture stops writing and says `exporter.segments_exhausted`, so a forgotten session does not fill a disk (EX-14 decides the default and an override setting).
- **Where files go.** Runtime: the engine's per-user data folder by default (Godot `user://`, Unity `Application.persistentDataPath`), in a `shipcheck/` subfolder, a setting can change it. Editor-time: a folder the developer chooses (default inside the project, in a git-ignorable `shipcheck-out/`; the manifest goes into the build folder). A destination outside the chosen folder (`..`, an absolute path inside a setting that must be relative) is refused. The developer then points ShipCheck at that folder (or zips it): ShipCheck's discovery finds the files at **any depth** by the suffixes of section 1 (`docs/input-sequence.md` 2 and its siblings), with none of the discovery exclusions (`__MACOSX`, a leading `._`) matching.
- **File names.** `<session>-<nnn>.<suffix>` with a stem of letters, digits, `-` and `_` only (`docs/input-sequence.md` 2: the suffix is case-sensitive and the stem must be non-empty), where `<session>` may carry a **start date and time from the wall clock**; the content never does. Names sort in session order, so the backend's ordinal order of judgement is the session order.

### 4.4 Keeping the two engines in step

The two engines implement the **same** model, validator and writer, written twice. To keep them identical, the lane owns **conformance vectors** in `exporters/conformance/`: for each format, a few logical inputs (a JSON "model" file of the Core's data, engine-free) and the expected output. Each engine's unit tests feed the models to its writer and compare. **Byte for byte for the six module formats, parsed content for the manifest.** Section 8.2 of `input-sequence`, `performance-budget`, `audio-cues`, `ui-contrast`, `layout-stress` and `session-stability` pins the size and SHA-256 of each sample file, so their vectors are the exact bytes and a test pins each copy to the size and hash in its document. `docs/manifest.md` 8.2 is pretty-printed and pins the SHA-256 of the **build files** that the manifest lists, not of the manifest, so the manifest vector is compared as parsed content (and the hashes of its build files are checked as the SHA-256 computation test). The vectors also include the invalid cases (a model the validator must refuse, with the expected code). A third engine later gets conformance for free.

## 5. Repository and lane

A new top-level folder and a new lane.

```text
exporters/                                  lane "exporters", prefix E
  Makefile                                  test, version, licenses (DECISIONS.md #21, #24)
  README.md                                 install, settings, limits, what is not proved
  conformance/                              engine-free models and expected bytes (4.4)
  godot/addons/shipcheck/                   the Godot plugin (4.2)
  godot/tests/ , godot/fixture-project/     unit tests, the fixture game
  unity/Packages/com.shipcheck.exporter/    the UPM package (Core, Editor, Runtime)
  unity/tests/                              the .NET test project over Core, the Unity stubs
```

**Proposal (EX-3): lane `exporters`, prefix `E`, one implementer (`exporters-implementer`), contracts as consumer.**

- **Ownership.** The lane owns `exporters/` and, after approval, this document. The seven formats stay with the backend lane; the exporters lane **reads** them and never edits one. A format change an exporter needs is requested through the coordinator (`AGENTS.md` "Contracts").
- **Plugging in.** `DECISIONS.md` #21 says lanes plug in through `<lane>/Makefile` and never edit the root `Makefile`; but the root `Makefile` holds the lane list (`LANES := backend frontend desktop`), so a **new lane needs a one-line infra task** (add `exporters` to the list; the `test-<lane>`, `licenses` and `version` rules are generated from it). EX-3 asks the owner to accept that infra task as the exception, or to amend #21.
- **CI.** A workflow `exporters.yml` (infra-owned, as every workflow) with path filters on `exporters/**` **and the seven format documents**, validated with `actionlint`; the release job (X4) gains the exporter assets (section 8).
- **Alternatives considered.** (b) *Inside `backend/`*: the backend owns the formats, but a JVM lane with GDScript and C# toolchains has nothing in common and its coverage and image would mix. (c) *Inside `infra/`*: infra already generates the samples, but it is a shell-and-Python lane that owns no product code. (d) *One lane per engine (`godot`, `unity`)*: two implementers in parallel, at the cost of duplicated lane machinery and two documents; worth it only if the owner wants both engines in the same wave. (a) is recommended: one lane, two folders, engines in sequence.
- **Paperwork for the coordinator on approval:** the lane row and the folder in `AGENTS.md`, `exporters-implementer` in `.claude/agents/`, the tasks of section 11 in the task table and the waves, `ROADMAP.md` Phase 6, the exporters line in the READMEs (all seven languages, `AGENTS.md` "Project documents"), the `SECURITY.md` lines of section 9, and `docs/SPEC.md` EX-12.

## 6. Testing in Docker

Layers and the coverage rule are `docs/testing.md` and `AGENTS.md`; the one amendment proposed, the coverage gate on the engine-free core only, is EX-4 and EX-6 and is the owner's to approve.

### 6.1 What is tested, and where

| Layer | What |
| --- | --- |
| Unit | Writer, validator, number conversion, id and label rules, rollover logic, spool, the sink, against the **conformance vectors** (byte for byte for the six module formats, whose 8.2 pins size and SHA-256; parsed content for the manifest, 4.4) and the refusals (every limit, order and range rule of each format, one test each). **Godot**: a headless runner in the pinned Godot image. **Unity Core**: `dotnet test` in a pinned .NET SDK image over the same source files. |
| Property and limit | A synthetic session of far more rows than every cap: memory stays inside a stated ceiling, every output stays inside its format's limits, the numbers of segments and rows add up, nothing is dropped without a counted code. Time per frame measured (a bound, not a promise about real hardware). |
| Integration (Godot) | A small **fixture project** run headless in the pinned Godot image that produces **every file**: input events synthesised with `Input.parse_input_event`, a scripted scene changing, a UI with known colours and boxes at several viewport sizes, a timer-driven session, and a fake build folder for the manifest. The plugin also loads in the editor headlessly without a script error. |
| Round trip (the real backend) | The files of the fixture go into a folder of the integrated stack (X2) and a **real run** (`POST .../runs` with the module chosen, as `infra/scripts/smoke_*.py` do) must finish with **no `*_invalid` finding**, no `*_not_analyzed`, the module row `completed`, and the **expected findings and result document** of the fixture's intentional defects (a low-contrast text, a button off-screen at 21:9, a frame-time spike, a cue without a visual, a growing counter, a dead zone). This needs an infra task for the stack wiring (X19, section 11). It is the test that proves an exporter and a backend agree; the unit golden files prove only the exporter agrees with the document. |
| Acceptance, regression | One test file per task ID (`E3AcceptanceTest`-style), one test per fixed bug named after it (`docs/testing.md`). |
| Security | A source scan that fails on any network API (Godot `HTTPRequest`, `HTTPClient`, `StreamPeerTCP`, `TCPServer`, `PacketPeerUDP`, `WebSocketPeer`, `ENetConnection`; C# `System.Net`, `UnityWebRequest`, sockets) in shipped code, tests that a destination outside the chosen folder is refused, that no file in the output carries an absolute path, and that a release build does not start a capture without the opt-in (section 9). |
| Coverage | The gate is on the **engine-free core of both engines** (Godot `core/`, Unity `Core/`): at least 80% of lines, methods and classes, as `AGENTS.md` defines them (a class counts only if one method ran and at least 80% of its methods were fully executed). Unity Core: coverlet (MIT) plus a small script for the class rule. Godot `core/`: EX-6. **The 80% gate cannot hold for the Unity seam** (it cannot run in CI at all) **nor for the Godot editor and runtime glue** (engine-bound scripts, covered only by the fixture project and the round trip, with the measured number reported and not gated). That is an amendment of the `AGENTS.md` coverage rule, and it is the owner's to approve (EX-4, EX-6). |

### 6.2 Docker images

One image per engine, built once (testing doctrine item 4): the pinned Godot Linux binary downloaded by SHA-256 (an MIT binary; no account), and the pinned .NET SDK. The lane's Makefile exposes `test`, `version` and `licenses` as `DECISIONS.md` #21 and #24 say; `licenses` prints the **shipped** inventory, which is **empty by design** (the exporters ship no third-party code: zero runtime dependencies, EX-9). The test tools (a GDScript test framework such as GUT or gdUnit4, both MIT as far as the author knows; xUnit or NUnit; coverlet) are development-only, outside the shipped inventory, and each must be checked for licence and pinned when it is chosen; none may be GPL or AGPL.

### 6.3 Godot, what the headless run proves and does not

Proves: the writers, the validators, the capture logic with synthetic events and a synthetic clock, the plugin loading, the layout walk **if** headless layout works (to be checked), the files end to end through the backend. Does not prove: real draw-call numbers (a dummy renderer), real gamepads, the real display's layout and font metrics (a headless text server may measure differently from a real one), a hook that only runs in a full editor export with export templates (the templates are a large download; whether a pack export without templates is enough to exercise `EditorExportPlugin` is **to be checked**), other Godot versions than the pinned one, Windows.

### 6.4 Unity, what cannot be proved without an engine account

Provable in Docker: the Core's whole behaviour (the part that decides the bytes), against the same vectors; that the seam compiles against our stubs. **Not provable**: that the seam compiles against the real Unity of any version, that `IPostprocessBuildWithReport` runs, that the UI walk reads the right values, that the Input System subscription sees every event, the performance cost inside a real player. The consequence is **stated, not hidden**: the Unity README and the release notes say "Core tested in CI; the Unity integration is checked by hand against the versions listed", the versions listed are only those a person ran a manual checklist on. `docs/manual-tests.md` does not exist yet (`docs/testing.md` only names it as layer 12), so **E9 creates it** with the Unity checklist (and the Godot items that only a real editor can show) (EX-4). Compiling against the real Unity assemblies in CI is not offered: it needs the editor installed under its EULA, and running it needs a licence.

## 7. Versioning and compatibility

- **Exporter version = the `VERSION` file** (`DECISIONS.md` #12; `AGENTS.md` "Versioning"): the lane's `version` target receives `SHIPCHECK_VERSION`. Where four parts are not allowed the first three are used (the UPM `package.json`, as the npm lanes do); Godot's `plugin.cfg` and the .NET project take the string as the format allows (**to be checked**). Exporters are tagged and released with the app (EX-10).
- **Format versions written.** Each exporter release writes **`formatVersion` 1** of each of the seven formats, and `docs/exporters.md` carries a table "exporter version -> formats written -> first backend release that reads them" (all seven formats are read from the release that ships their module; the table is filled by the first E task, from `CHANGELOG.md`). An exporter never writes a format version the matching backend does not read.
- **Backend newer than the exporter.** The backend reads `formatVersion` 1 and refuses another version with `unsupported_version` (one clear finding, never partial reading). If a format moves to version 2, **that format's document must say whether version 1 stays readable** (it is a decision of the backend lane and its owner, not of this document); until a new exporter release writes 2, files of version 1 keep working or fail with that one finding. The exporter never guesses.
- **Backend older than the exporter.** An exporter does not write a newer format than the release it is published with, so a new exporter used with an old backend can only meet a backend that predates the module, which answers with the module simply absent. The README tells the developer the backend release each exporter needs.
- **A format document changes**: a minor of a format (say a new optional member) is not used by the exporter until an E task adopts it; a change to a format's section 8.2 sample changes the conformance vectors in the same task (the test of 4.4 fails otherwise), which is how the lanes find out.
- **Engine versions.** The supported range of each engine is the set the tests ran (section 2); an engine release newer than the range is "not tested" in the README, not "supported".

## 8. Distribution

- **A GitHub release asset, per engine**, built by the release workflow of X4 (an infra task extends it, X21): `shipcheck-godot-<version>.zip` (the `addons/shipcheck/` folder to unzip into a project) and `shipcheck-unity-<version>.tgz` (a UPM package tarball, installed in Unity as a package from a tarball), with their lines in `SHA256SUMS.txt`. A UPM **git URL** with a path to the package folder also works from the repository itself and is the same code; it is documented, not published anywhere.
- **Registries** (Godot Asset Library, the Unity Asset Store and OpenUPM, Epic's Fab) are **external publishing** that needs the owner's explicit request each time (`AGENTS.md`: no external action without an explicit request), and some need accounts. Not part of any task here.
- **Licence of the exporter code**: MIT, like the product. **What it links**: only the engine it runs inside, which is the developer's own. It ships no third-party library (EX-9), so it adds nothing to `THIRD_PARTY_NOTICES.md`. Test and build tools are development-only and never shipped.
- **Dependency rule** (`AGENTS.md`, `DECISIONS.md` #13): no GPL or AGPL anywhere, including test tools; LGPL, MPL or EPL only with a `DECISIONS.md` row first (a test framework with such a licence is replaced, not approved by default). The conformance copy of any third-party code is out: the lane writes its own serializer.
- **Not in the desktop installer.** The exporters are developer-side tools for a different machine and another program; the packaged ShipCheck app does not bundle them, and its jlink runtime and installers do not change.

## 9. Security and privacy

Lines proposed for `SECURITY.md` on approval; each is claimed only when a test (6.1) proves it.

- **Local files only.** The exporters write only the files of their own output, in the destination folder chosen by the developer; they read only the project (the UI walk, the counters) and, for the manifest, the build folder given to them. They do not read anything else, open no network connection and contain no telemetry, update check or crash report; a source scan makes that a failing test.
- **No secrets.** No key, token or credential is read or written; the exporters never touch the AI settings or the app's session token. A `hardware` label, a build name or a path never defaults to a user name, a machine name or an absolute path.
- **Paths are relative.** The manifest holds paths relative to the build root; no file carries an absolute path or a home folder; a setting that names a destination is refused when it escapes the chosen folder.
- **Never overwrite, never modify.** A name that exists gets a new counter. The manifest exporter reads the build folder and writes only the manifest. Nothing is modified in the project or the build.
- **Bounded.** Every file is at most 8 MiB and within the format's limits; a runtime capture has a bounded memory and a bounded number of files (4.3); a failed write leaves no partial file.
- **Off in a shipped game by default.** The runtime capture starts only when asked (a call, a command-line switch, a setting) and is **disabled in a release build unless the developer sets an explicit opt-in** (Godot `OS.is_debug_build()` and an opt-in setting; Unity `UNITY_EDITOR` or `DEVELOPMENT_BUILD` or a scripting define the developer adds). The runtime part is **left out of release exports** where the engine allows it (Godot's `EditorExportPlugin` can skip files, **to be checked**; Unity by the assembly's define constraints) and, where it is not, it does nothing in a release build. A capture in players' hands would write local files on their machine; the default makes that impossible by accident.
- **Treated as untrusted:** names, ids and labels from the developer's tables are validated (grammar, length, control characters) before they are written; a bad one is refused, so an exporter cannot write a document the backend would call hostile.
- **What the exporters cannot promise:** that a file is true. They write what the engine reports and what the developer declared; ShipCheck judges "what the file says" (the formats say so in each section 1).

## 10. Decisions for the owner

Each has options and a recommended answer. They are settled before any task of section 11 starts.

| # | Decision | Options | Recommended |
| --- | --- | --- | --- |
| EX-1 | **Which engines, in what order** | (a) Godot 4 only; (b) Godot first, Unity second, Unreal never; (c) Godot, Unity and Unreal; (d) Unity first | **(b).** Godot is the only engine whose real tooling runs in our Docker with no account; Unity second with a testable Core and an honestly unproved seam (EX-4); Unreal needs an Epic account and a C++ engine build (section 2). The Unity tasks start only after the Godot lane has shipped one full flow, so the model, validator and conformance vectors are settled by then. |
| EX-2 | **Which inputs, in what order** | all seven at once; or the order below | **Order: shared core, performance capture, build manifest, session stability, input sequence, audio cues, UI contrast, layout stress** (by value and by what the engine knows: the first four need no developer classification or only a small table; audio needs call-site changes; the two UI exports need a layout pass in a script and the most declarations). Format observations to carry to the backend owner, **not done here**: (1) a manifest cannot list a packed engine build's inner resources (`references` stays developer-declared); (2) a build of more than 100000 files cannot have every file listed in format 1 (a subset is a valid manifest, so the exporter lists what the developer names; a larger cap would be a format minor); (3) rollover splits a long session into judged-alone files (a sustained window or a cue and its alternative cannot cross a seam), so a one-file-per-session option would need a format minor with bigger caps. None is needed to start. |
| EX-3 | **Lane and folder** | (a) new lane `exporters`, prefix E, one implementer, folder `exporters/` with `godot/`, `unity/`, `conformance/`; (b) inside `backend/`; (c) inside `infra/`; (d) one lane per engine | **(a)**, with a one-line infra task to add the lane to the root `Makefile` list and an `exporters.yml` workflow (an exception to the letter of `DECISIONS.md` #21, which that task makes explicit). |
| EX-4 | **Unity testing limits** | (a) ship Unity with the Core tested in Docker, the seam unproved in CI, a manual checklist and a README that says so; (b) do not ship Unity until a Unity licence can be used in CI; (c) CI with an account-derived licence | **(a).** (c) is forbidden by the no-accounts rule. A Unity version is "supported" in the README only after someone ran the checklist that E9 creates. **(a) includes an explicit amendment of the `AGENTS.md` coverage rule, for the owner to approve: the 80% gate is on the engine-free `Core/`, and the Unity seam (Editor and Runtime assemblies) is outside the gate because it cannot run in CI.** See EX-6 for the same amendment on the Godot glue. |
| EX-5 | **Godot plugin language** | GDScript; or C# (.NET build of Godot) | **GDScript**: it works in the standard Godot build and needs no .NET install. A C# Godot plugin could reuse the Unity Core later; not now. |
| EX-6 | **Coverage rule for GDScript and for engine-bound code** (`AGENTS.md`: at least 80% of lines, methods and classes, which cannot hold for the Godot editor and runtime glue nor for the Unity seam) | (a) use a GDScript coverage tool if one is found and licence-clean (none is known to the author: **to be checked**); (b) amend the rule for this lane: logic kept in the engine-free `core/` is covered by a counter built into the test runner, the thin editor and runtime glue is covered by the fixture project and the round trip, the measured number is reported but the gate is on `core/` only; (c) no coverage gate for Godot | **In every case the gate is on the engine-free core of both engines** (Godot `core/`, Unity `Core/`; Godot with a tool if one exists at E1, otherwise the runner's own counter, (a) or (b)), and the engine-bound glue (Godot editor and runtime scripts, the whole Unity seam) is outside the gate, covered by the fixture project and the round trip where an engine can run. Written into `docs/testing.md`; the Unity Core uses coverlet and the full rule. This is an explicit amendment of the `AGENTS.md` coverage rule for this lane and **the owner must approve it**; without that approval the lane cannot meet the rule as written. |
| EX-7 | **Unmarked UI elements** (what `kind` and `interactive` an exporter assumes) | (a) never assume: an unmarked node is omitted and counted; (b) a documented table from node class to `kind` and `interactive` (a button class is `button` and interactive, a label class is `text`) with an explicit mark overriding it; (c) everything unmarked becomes judged | **(b) plus the omission rule of (a)**: the table applies only to classes whose meaning is unambiguous, shown in the settings so the developer can edit it, the summary lists every assumed value (`exporter.element_assumed`), anything else is omitted (`exporter.element_unmarked`) and a `--strict` setting fails the export on any omission. The formats say the producer states these values; the table is the producer's declared default, visible and versioned. |
| EX-8 | **All user-facing strings of the plugins** (editor menu entries, settings labels and descriptions, dialogs, console and summary messages): does `AGENTS.md` "No user-facing text in code; every string is an i18n key present in every shipped locale" apply to them? | (a) the rule does not apply: every plugin string is English, and messages carry a stable `exporter.*` code and parameters so a later task can translate them; (b) the rule applies in full: every string a key in the seven locales (`en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`); (c) split: codes and parameters everywhere, English text for menus, settings and console messages, translated only the strings of an engine dialog | **(a), as a question on the rule, not an assumption.** The rule was written for ShipCheck's own UI (the `docs/i18n.md` contract, with its locale files and checks); the plugins run inside another program's editor, whose own language setting they do not know, and a locale contract for a GDScript or C# plugin does not exist. What stays English and why: menu entries, settings labels, dialogs and console text, because the engine editors are used by developers who read English tool text and there is no shared locale mechanism; the stable codes and parameters are the part that does not depend on a language. The owner decides whether the rule covers plugin strings. |
| EX-9 | **Dependencies** | (a) zero shipped third-party code; (b) allow small libraries | **(a)**: the writer is about a hundred lines per format; this keeps the licence inventory empty and the supply-chain surface nil. |
| EX-10 | **Version and release** | (a) exporter version = `VERSION`, released with the app; (b) independent version and tags | **(a)** (one source of truth, `AGENTS.md` "Versioning"). A release with no exporter change still carries the same exporter code under the new number (a `BUILD` change). |
| EX-11 | **Privacy of labels** | `hardware` and the build and machine labels are omitted until the developer sets them; or filled from the machine | **Omitted** (the member is left out, never written as an empty string, which the formats refuse), filled only by the developer. |
| EX-12 | **`docs/SPEC.md` non-goal "deep, automated engine instrumentation"** | confirm that light exporters are not that non-goal and add one line to the SPEC (coordinator); or keep exporters out | **Confirm and add the line**; exporters read a few counters and walk a UI tree, they do not hook the engine or profile it. |
| EX-13 | **Runtime capture in a release build** | off unless an explicit opt-in; or never possible | **Off unless explicit opt-in** (section 9). |
| EX-14 | **After the segments the backend judges** (six for captures, recordings and logs; three for session series) | (a) stop writing and say so (`exporter.segments_exhausted`), a setting raises the number; (b) keep writing without limit | **(a)**, default the backend's number. A forgotten session must not fill a disk, and the files past the limit would only be reported as "not analysed". |
| EX-15 | **Godot version matrix** | (a) one pinned Godot version; (b) the pinned plus the latest 4.x | **(a)** for the first release; (b) as its own task if users report version drift. |
| EX-16 | **Where the round trip runs** | (a) the integrated stack (X2) with an infra smoke for the exporter fixture, as the other modules have; (b) a backend-side fixture test with files copied in | **(a)**: it proves the real chain. Needs infra tasks X19 and X20 (section 11). |

## 11. Tasks proposed after approval

Order follows EX-1 and EX-2. Each task is small, testable in Docker, and has an acceptance test named after its ID. IDs are placeholders: the coordinator assigns the real ones (the next free X is X19) and the wave, and adds the ROADMAP items under a "Phase 6: engine exporters" heading.

| ID | Lane | Task |
| --- | --- | --- |
| X19 | infra | The lane `exporters` in the root `Makefile` list, `exporters.yml` (path filters: `exporters/**` and the seven format documents, `actionlint`), pinned by the workflow tests; `.env.example` and the lane README entries if any. No product code. |
| E1 | exporters | Lane base: `exporters/Makefile` (`test`, `version`, `licenses` printing an empty inventory), the pinned Godot image, the conformance vectors (the samples of each section 8.2; the SHA-256 pin test covers the six module formats, the manifest is compared as parsed content, 4.4), the GDScript model, validator, canonical writer and file sink for all seven formats, unit tests, README; `docs/testing.md` "Tools" lines; EX-6 settled. |
| E2 | exporters | Godot runtime session core: start, stop, command-line switch, bounded buffers, spool, rollover and the release-build guard; the limit and memory tests with a synthetic session; **Performance capture** on top of it (frame sampler, scene markers from a table, the budget copy). |
| E3 | exporters | Godot **build manifest**: the settings, the walk and hashing, the export hook or the command (to be checked), tests on a fixture build folder. |
| E4 | exporters | Godot **session stability** and **input sequence** (the timer and counters; the event capture, the `applied` mapping), tests with synthetic events and a synthetic clock. |
| E5 | exporters | Godot **audio cues** (the cue and visual calls, the catalogue table, the direction helper, quiet-point rollover). |
| E6 | exporters | Godot **UI contrast** and **layout stress** (the editor plugin and the headless command, the marks and the class table of EX-7, the omission reporting, the resolution matrix); the headless layout check of 3.2 first, with a stop-and-ask if it does not work. |
| X20 | infra | Round trip: the fixture's output written to the stack's samples volume and a smoke (`infra/scripts/smoke_*.py` pattern, `make smoke-exporters`) that runs each module on it and compares findings and result documents to the fixture's expectations; the e2e untouched. |
| E7 | exporters | Godot fixture project with intentional defects and its expectations (the input of X20), the plugin packaging into `shipcheck-godot-<version>.zip`, the README for developers (install, settings, limits, what is not proved). |
| X21 | infra | The release workflow (X4) attaches the exporter assets and their checksums. |
| E8 | exporters | Unity Core in C# over the same conformance vectors: `dotnet test` image, coverlet, class-rule script; the model, validator, writer, sink and capture logic. |
| E9 | exporters | Unity seam: the editor part (manifest postprocess, UI exports), the runtime part, the UPM package, the stubs for the compile check, **creates `docs/manual-tests.md`** (it does not exist yet) with the Unity checklist, README labelled as in EX-4. |
| B-x | backend | Only if the owner takes a format observation of EX-2: a format minor and its tasks, through the normal contract cycle. Not planned. |

Each exporter task updates `CHANGELOG.md`, checks its `ROADMAP.md` item, and the lane keeps the section 9 claims in `SECURITY.md` only as far as its tests prove them.
