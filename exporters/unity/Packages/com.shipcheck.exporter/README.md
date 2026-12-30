# ShipCheck exporters for Unity

Writes the input files of the ShipCheck modules from a Unity project or a play session: build manifest, UI contrast, layout stress, performance capture, input sequence, audio cue log and session stability (`docs/exporters.md` in the ShipCheck repository). Local files only: no network, no telemetry, no account. MIT licence, no third-party code.

## Read this first: what is proved and what is not

| Part | Status |
| --- | --- |
| **Core** (`Core/`: the validators, canonical writers, file sink, capture logic, build walk and UI core) | **Tested in CI**, in a plain .NET runtime, byte for byte against the same conformance vectors as the Godot exporter, with an 80% coverage gate. It has no Unity reference. |
| **The wiring of the captures** (`Runtime/Pure/`) | Tested in CI with a fake host and a synthetic clock. Not covered by the gate. |
| **The Unity integration** (`Shared/` the calls and marks, `Runtime/` the host, `Editor/` the hooks, commands and UI snapshot) | **Not run inside Unity, by anyone, in CI.** It is compiled in CI only against stubs of the Unity API that we wrote (`tests/UnityStubs`). That proves the code is consistent with our own declarations and names nothing else; it does **not** prove that Unity has those members with those signatures, in any version, nor what they do. The Unity editor needs an account, which this project does not use. |
| **Unity versions** | **None is claimed as supported.** The code was written against the API of Unity 6 LTS (`6000.0`, uGUI `com.unity.ugui` 2.0) and the manual lists what to check. A version counts as supported only after a person ran `docs/manual-tests.md` on it and the result was recorded. |

If something in the Unity part fails on your version, that is expected until the checklist has been run: please report which line.

## Install

1. Unity Package Manager, **Add package from tarball**, `shipcheck-unity-<version>.tgz` (a release asset, with its SHA-256 in `SHA256SUMS.txt`); or **Add package from git URL** with the path `exporters/unity/Packages/com.shipcheck.exporter` of the repository.
2. Create the settings asset: **Assets > Create > ShipCheck > Settings**. For the runtime capture to find it in a player, name it `ShipCheckSettings` and put it in a `Resources` folder (it then travels in the build, with its text).

The package depends on `com.unity.ugui` (uGUI and TextMeshPro) for the UI exports.

## The settings asset

JSON text in three fields. A member that is not listed is refused (`exporter.config_invalid` with its name); nothing is corrected, nothing is guessed. Ids are refused, never rewritten.

### Build manifest (`manifestJson`, `writeManifestOnBuild`)

`build` (`name`, `version`, `platform`: the project name, version and the target when not set), `rules` (`[{match, group, critical, required}]`, the last rule that matches a file sets each member), `list` (list only what these patterns match: the way to describe a build of more than 100000 files; `unexpected_report` must stay off), `ignore`, `unexpected_report`, `references` (`[{match, paths}]`). Patterns have `*`, `?` and a whole segment `**`; the manifest holds exact paths. `hardware`-like labels are never filled from the machine.

* **Hook**: with `writeManifestOnBuild` on, `shipcheck.manifest.json` is written into the folder of a **Windows x64 or Linux x64 standalone** build when the build ends. It never fails the build: a refusal only prints its code. It is not proved that the build is final when the hook runs (a later post-processing step may change it).
* **Command** (the supported path for CI, after the whole build): `Unity -batchmode -quit -projectPath <project> -executeMethod ShipCheck.Exporters.Editor.ManifestCommand.Run --shipcheck-manifest-folder=<build folder> [--shipcheck-platform=windows-x64]`. Exit 0 written, 1 refused, 2 a wrong argument.
* A manifest that exists is never overwritten (`exporter.file_exists`): clean the folder of the old one. macOS builds (an `.app` folder) are not covered by the hook.

### UI contrast and layout stress (`uiJson`, `outputFolder`)

`screens` (`[{id, scene, backdrop?}]`: `scene` is `Assets/....unity` or `Assets/....prefab`, required), `reference` (`[w, h]`, default 1920 x 1080: where contrast is laid out), `resolutions` (`[{width, height, safe_area?}]`: the layout stress matrix, required for layout stress), `safe_area` (`{left, top, right, bottom}` pixels, declared, never taken from the device), `frames` (1 to 60, default 2), `backdrop` (`#rrggbb` behind a screen's root), `strict`, `stem`, `name`, `build`. `themes` is **not offered**: uGUI has no theme object to lay a screen out with; export each look as its own run with its own `stem`.

Run **Tools > ShipCheck > Export UI contrast and layout stress**, or `Unity -batchmode -quit -projectPath <project> -executeMethod ShipCheck.Exporters.Editor.UiExportCommand.Run [--shipcheck-ui-out=<folder below the project>] [--shipcheck-formats=ui_contrast,layout_stress] [--shipcheck-strict]`. Exit 0 every file written, 1 refused, 2 a wrong argument. Files go below the project, in `outputFolder` (default `shipcheck-out`), never outside it, never overwritten.

How a screen is read: the scene is opened **additively and closed without saving** (a scene already open in the editor is refused); each root canvas is turned into a world-space canvas of the viewport size divided by the scale factor of its `CanvasScaler` (constant pixel size, or scale with screen size in its three match modes; **constant physical size is refused**), the layout is rebuilt at once, and the boxes are the bounding box of `RectTransform.GetWorldCorners`, rounded outward. Nothing is read from pixels. This reimplements what the Game view does for a canvas; the manual checks it against the Game view.

**Marks.** Add the component **ShipCheck > Mark** to an object to declare what the formats refuse to default: `contrast` kind, `layout` kind, `interactive`, `scrolls`, `fg`, `bg`, `weight`, `id`, `skip`, `decor`. A mark wins. A wrong mark refuses the export.

**The class table** (when there is no mark; the run says what it assumed, `exporter.element_assumed`): `Text` and `TextMeshProUGUI` are `text` (a disabled one is `exempt`); `Button` and `Toggle` are `button` and interactive unless not interactable (their label is a child text); `Image` and `RawImage` are `image`; `ScrollRect` is a scrolling `container`; a `RectTransform` with nothing else, a `Mask` and a `RectMask2D` are structure (nothing to say; a clipping one is a `container`). **Every other class** (a `Slider`, a `Dropdown`, an input field, a custom graphic) **is left out and counted** (`exporter.element_unmarked`), never assumed. The colour behind an element is read only from an `Image` with no sprite (times the colour a `Selectable` tints it with); a sprite, a texture, a custom graphic or an animated transition makes it `unknown`: the element is left out and counted (`exporter.background_unknown`), or give `bg`. Unity's default names such as `Text (TMP)` are not in the id grammar: give those objects a mark `id` or rename them.

What it does not read: the colours inside rich text, hover and pressed states, `CanvasGroup` blocking, screen-space camera perspective, locale matrices. Text overflow is the engine's own report: `TMP_Text.isTextOverflowing`, and for a legacy `Text` only lines cut by vertical overflow set to Truncate.

### Runtime capture (`captureJson`, `captureAutostart`, `allowInRelease`)

Four captures, any of them in one session, named in `kinds` (default `["performance"]`): `performance`, `stability`, `input`, `audio`. They start all or nothing, share the stem and differ by suffix.

Members: `kinds`, `output_folder` (default `shipcheck`, below `Application.persistentDataPath`; `..` and absolute paths are refused), `session_name`, `max_segments` (files per capture before it stops, 1 to 999; default the number the backend judges: 6, and 3 for a series), `scenes` (scene path or name to scene id), `budget` (`docs/performance-budget.md` 3.2), `name`, `hardware` (left out unless you set it), `stability` (`resources`, `interval_ms`, `warmup_ms`, `name`, `build`), `input` (`devices`, `name`, `profile`), `audio` (`cues`, `visuals`, `window_ms`, `name`, `build`).

* **Start**: `ShipCheckRecorder.StartSession(optionsJson)`, the command-line switch `--shipcheck-capture` (with `--shipcheck-out=<folder>`, `--shipcheck-session=<stem>`, `--shipcheck-max-segments=<n>`, `--shipcheck-kinds=a,b`), or `captureAutostart`. A wrong `--shipcheck-*` argument starts nothing. **Stop**: `ShipCheckRecorder.StopSession()` or quitting (files are finished; a killed process leaves `*.shipcheck-spool` files that the next start in that folder deletes and says so).
* **Release builds.** The runtime assembly is compiled only in the editor, in development builds, or when you define `SHIPCHECK_RELEASE_CAPTURE`; the calls in `ShipCheckRecorder` then do nothing. Even then a release build needs `allowInRelease`. Capture in players' hands is off unless you opt in.
* **performance**: frame time is `Time.unscaledDeltaTime` in whole microseconds; `memoryBytes` is `Profiler.GetTotalAllocatedMemoryLong()`. **Draw calls are left out**: Unity has no per-frame draw-call counter in a player that we can name with certainty. The scene markers come from the active scene (`Scene.path`, else its name).
* **stability**: built-in sources `memory_total`, `memory_mono`, `memory_reserved` (the memory figures of `Profiler`); **handles and threads are not offered** (not proved under Unity's runtimes). Anything else is a counter of your own: declare `{id, kind, unit}` and call `ShipCheckRecorder.Counter(id, value)`.
* **input**: raw rows are polled **once a frame**, so changes inside one frame are not seen. Sources: `key` (the `KeyCode` number), `mouse_button`, `joy_button` 0 to 19, only with the legacy Input Manager enabled. **The Input System is not subscribed to**: feed an axis or an Input System control with `ShipCheckRecorder.InputValue(device, control, value)` (raw, before the dead zone). `applied` is `{action: name}` (an Input Manager button or axis), `{negative, positive}` (axis names: the same name twice reads that axis, two names read `positive - negative`), or `{call: true}` with `ShipCheckRecorder.RecordApplied`.
* **audio**: declare the catalogue (`cues` with `id`, `role` (`gameplay` or `flavor`, **no default**), `alternatives`, optional `directional` and `windowMs`; `visuals`). There is no engine-wide hook for a sound: call `ShipCheckRecorder.Cue(id, direction)` where the game plays one and `ShipCheckRecorder.Visual(id, direction)` where it shows the icon, caption or flash. `Direction2D(listener, source, facing)` and `Direction3D(listenerTransform, source)` give the sector 1 to 8 (0 when there is none).

Files are `<stem>-<nnn>.<suffix>`; the stem may carry the start date and time from the wall clock, the content never does. Every row the format would refuse is dropped and counted, never edited. Rollover keeps each file inside its format's limits; a long session is judged file by file.

## Limits

A capture keeps its own copy of the tables given at start (scenes, budget, cue catalogue, visuals, devices, resources), so changing them during a capture changes nothing. Do not change a table from another thread while the start call runs: that can throw into the game.

1000 elements and 256 interactive per layout, 5000 elements per contrast file, 120 layouts per file and at most four files per run, 100000 files in a manifest, 8 MiB per file. The files hold no absolute path, user name or machine name.

Known limit: on Linux and macOS a named pipe (FIFO) in the build folder blocks the manifest export, because the walk cannot tell a FIFO from an empty file without opening it and no managed API of netstandard2.1 exposes the file type. Windows has no FIFOs in the file system. Remove such entries from the build folder first. A Unix socket is refused as `exporter.file_unreadable`.

## Build and test (in the ShipCheck repository)

`make -C exporters test` (Godot and Unity), `make -C exporters seam-unity` (the compile check against the stubs), `make -C exporters package-unity` (this tarball). Everything runs in Docker.
