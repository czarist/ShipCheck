# ShipCheck exporters for Unreal Engine

**Unreal Engine 5.9 target; core tested in CI; not verified in Unreal.**

This plugin has never been loaded, compiled or run inside Unreal Engine. Its engine-free core (everything that decides
what a file contains) is built and tested in a container against the same conformance vectors as the Godot and Unity
exporters. The part that talks to Unreal was compiled only against stubs of the Unreal API that we wrote ourselves from memory
of the public reference, so a compile or a run in your engine may fail, and nothing here says that any Unreal version, platform
or project type is supported. Read "What is not proved" below before you rely on it.

It writes the input files of the ShipCheck analyzer modules (build manifest, performance budget,
session stability, input sequence, audio cues, UI contrast and layout stress) from your project or from a play session.
Nothing leaves your machine: no network, no telemetry, no account, no key.

## Install

1. Unzip `shipcheck-unreal-<version>.zip` into your project's `Plugins/` folder, so that you have
   `Plugins/ShipCheck/ShipCheck.uplugin`.
2. The package holds source only, no binaries. Your engine builds it: the project must be a code project (a Blueprint-only
   project has to be converted before it can build a plugin). Open the project, or build the editor target, and accept the
   rebuild when Unreal asks.
3. Enable the plugin (**Edit > Plugins > ShipCheck Exporters**). It needs the Enhanced Input plugin, which the descriptor lists.

The version of the plugin is the version of ShipCheck. The files it writes carry `formatVersion` 1 and the line
`"x-exporter": "shipcheck-unreal <version>"` (the manifest too).

## Settings

**Project Settings > Plugins > ShipCheck** (stored in `Config/DefaultShipCheck.ini`). Each JSON text is an object; an unknown
member is refused with a message, never ignored.

| Setting | What it holds |
| --- | --- |
| `CaptureJson` | The capture options: `kinds` (`performance`, `stability`, `input`, `audio`; default performance), `folder` (relative, below the project's `Saved` folder; default `ShipCheck`), `stem`, `max_segments`, `scenes` (a map package path to a scene id), `budget` (copied as given), `name`, `hardware`, and the sections `stability`, `input`, `audio`. |
| `bCaptureAutostart` | Start a capture when the game starts. Off by default: nothing starts on its own. |
| `bAllowInRelease` | The second opt-in of a Shipping build (see "Release builds"). |
| `InputActions` | The Enhanced Input actions whose value, after the modifiers, is written as the `applied` value. |
| `ManifestJson` | The rules of the build manifest: `build`, `rules`, `list`, `ignore`, `unexpected_report`, `references`. |
| `UiJson` | The screens (`id`, widget Blueprint class path, optional `backdrop`), the resolutions, `frames`, `stem`, `name`, `safe_area`, `reference`. `themes` is refused, so the `ui_contrast` files carry no `export.name` (the layout files do carry `name`). |
| `Marks` | The marks of the UI exports, by widget path: the id of an element, its contrast kind (`text`, `component`, `exempt`), its layout kind and whether it is interactive. |

## Capture in a play session

A capture starts only when asked: the switch `-ShipCheckCapture` on the command line, the setting `bCaptureAutostart`, or a
Blueprint call. Switches (Unreal spelling): `-ShipCheckCapture`, `-ShipCheckOut=<folder>`, `-ShipCheckSession=<stem>`,
`-ShipCheckMaxSegments=<n>`, `-ShipCheckKinds=<a,b>`. An unknown `-ShipCheck...` switch is refused, so a typo never turns a
capture on or off.

Blueprint calls (library **ShipCheck**, always compiled so your game builds in every configuration; they do nothing when no
capture runs, and every one may be called from any thread):

| Call | Use |
| --- | --- |
| `StartSession(OptionsJson)` and `StopSession` | Start and stop the captures; the options override the settings. |
| `MarkScene(MapPath)` | A scene marker for the performance capture (the `scenes` table gives its id). |
| `Cue(Id, Direction)` and `Visual(Id, Direction)` | The sound of a cue started now, and the icon, caption or flash that stands for it. Direction is 0 (none) to 8. There is no engine-wide hook that sees every sound, so the game calls these where it plays one. |
| `Counter(Id, Value)` | The latest value of a counter of the game's own (session stability). |
| `InputValue(Device, Control, Value)` and `RecordApplied(Device, Control, Value)` | A raw input value the game feeds itself, and what the game used for a control that declares `{"call": true}`. |
| `IsCaptureCompiledIn` | Whether the capture code is in this build. |

Every number written is an integer; times come from a session clock, never from the wall clock. A file is closed before it
reaches a limit of its format (8 MiB, the row and sample caps) and a long session continues in a numbered file; the number of
files is capped and the capture says so when the cap is reached. A row the format would refuse is dropped and counted, never
edited. Memory is bounded: fixed buffers and a spool file, whatever the length of the session.

## Build manifest

After you package the game, run the commandlet over the packaged folder:

```text
UnrealEditor-Cmd <project>.uproject -run=ShipCheckManifest -ShipCheckBuild=<folder> -ShipCheckPlatform=windows-x64
```

It walks the folder, hashes every listed file (SHA-256), checks the references you declared and writes
`shipcheck.manifest.json` into it. It never overwrites a manifest, and an id or path that is not valid is refused, not
rewritten. Optional switches: `-ShipCheckName=`, `-ShipCheckVersion=`. Exit code 0 written, 1 refused, 2 a wrong argument.
There is no automatic hook after packaging: the commandlet is the entry point, and it can be called from your build script.

## UI contrast and layout stress

In the editor, with the screens listed in `UiJson`, open the console and run:

```text
ShipCheck.ExportUi [out=<folder>] [formats=ui_contrast,layout_stress] [strict]
```

The files go below the project's `Saved` folder (`ShipCheck-out` unless `out=` says otherwise). The `ui_contrast` files carry no `export.name`, because `themes` is refused in the settings. Widgets that carry no mark
and whose class is not in the exporter's table are left out and said in the log, never guessed. Limits of this version:

- there is no menu entry (the console command only) and no UI commandlet, so a layout in a headless editor is unproven;
- text overflow is not read from a widget, so `textOverflow` is never set;
- the layout is read at scale 1 and the project's DPI curve is not applied;
- only the first local player's Enhanced Input is read.

## Release builds

Runtime capture is off in a Shipping build. The capture code is compiled out of Shipping unless the environment variable
`SHIPCHECK_RELEASE_CAPTURE=1` is set for the build, and the game also has `bAllowInRelease` on. Two limits: a Test build
(`UE_BUILD_TEST`) keeps the capture and is not covered by this guard; and a `-DSHIPCHECK_CAPTURE=0` or `=1` given to the
compiler overrides the whole decision, so do not set it. The build tool does not track the environment variable: clean the
intermediate folder between Shipping builds with and without it.

## What is not proved

- **Nothing here was ever run in Unreal.** No module load, no `.uplugin` or `Build.cs` acceptance, no value read from the
  engine. The stubs the compile check used are ours (`LEDGER.md` of the source repository lists every symbol as "not seen in
  a real engine"). The manual checklist (`docs/manual-tests.md` section 3 of the source repository) is where a real engine
  is asked; no Unreal version may be called supported before it was run, and its table of verified versions is empty.
- The scripted fixture of the source repository (`make -C exporters fixture-unreal`) feeds the core a script and a
  hand-written scene description. A green round trip over it proves that the core's files are accepted and judged as
  expected by ShipCheck, and nothing about Unreal.
- The cost per frame, the behaviour under Windows and Linux packaging, Enhanced Input values and the layout read from a real
  widget tree are checklist items.

## Licence and third-party code

MIT, the same as ShipCheck (the file `LICENSE`). The plugin ships no third-party code, library, font or image and no Unreal
Engine file; see `NOTICE`.
