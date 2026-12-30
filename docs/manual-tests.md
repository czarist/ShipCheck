# Manual tests

Checklists for a person, run last (`docs/testing.md` layer 12). They cover only what CI cannot prove. This file is owned by the exporters lane for the sections below (E9, `DECISIONS.md` #52); other lanes may add their own sections.

## 1. Unity exporters (`exporters/unity`, task E9)

**Why this exists.** The Unity Core is tested in CI against the conformance vectors. The Unity integration (the `Shared`, `Runtime` and `Editor` assemblies) is **compiled in CI only against stubs of the Unity API that the lane wrote** (`exporters/unity/tests/UnityStubs`): that proves the code agrees with our own declarations and nothing about Unity. The Unity editor needs an account, which the project does not use. Everything below is therefore what a person with a Unity licence must run. **A Unity version may be called supported in the README only after this checklist was run on it and the result written in the table at the end.**

**What you need.** A Unity 6 LTS editor (`6000.0` or newer, the version under test), a Windows or Linux machine, the ShipCheck repository at the tag under test, and ShipCheck (desktop app or a stack) to read the files. `<VERSION>` is the version of the tag.

### 1.1 Install and compile

| # | Step | Expected |
| --- | --- | --- |
| 1 | Make a new 3D project on the version under test. Open **Window > Package Manager > + > Add package from tarball** and choose `shipcheck-unity-<VERSION>.tgz` (from the release, after checking its line in `SHA256SUMS.txt`). | The package `ShipCheck Exporters` installs with no error. If the tarball is refused (layout, missing `.meta` warnings in the console), **write it down**: it decides whether the tarball layout of `package-unity` is right. |
| 2 | Look at the Console and at the package folder in the Project window. | No compile error, no warning from `ShipCheck.*`. No "has no meta file" warning. Four assemblies exist: `ShipCheck.Exporters.Core`, `.Shared`, `.Runtime`, `.Editor`. The uGUI dependency resolved (or note its version). |
| 3 | Install the same package a second time through **Add package from git URL** with the path `exporters/unity/Packages/com.shipcheck.exporter` in a second project. | The same result as steps 1 and 2. |
| 4 | **Assets > Create > ShipCheck > Settings**; name it `ShipCheckSettings` and move it into a `Resources` folder. | The asset exists with the sections Build manifest, UI contrast and layout stress, Runtime capture. |
| 5 | Add the component **ShipCheck > Mark** to a UI object. | The component adds, with its tooltips. |

### 1.2 Build manifest

| # | Step | Expected |
| --- | --- | --- |
| 6 | In the settings put `{"rules":[{"match":"**/*.dll","critical":true,"group":"code"}]}` in `manifestJson`, turn **writeManifestOnBuild** on. Build a **Windows x64 standalone** player (or Linux x64) into an empty folder. | The build succeeds, and `shipcheck.manifest.json` appears **in the folder that holds the game executable**, with the log line `shipcheck: wrote shipcheck.manifest.json`. The manifest holds `build.platform` (`windows-x64`), the product name and version, and no absolute path. |
| 7 | Compare with the folder: pick three files and run `sha256sum` (or `Get-FileHash`) on them. | The three hashes and sizes equal the manifest's. **If a later file of the build differs from the manifest (a file changed after the hook ran), write down which**: it decides whether the hook is final at that point. |
| 8 | Build again into the same folder. | The second manifest is refused (`exporter.file_exists`), the build **still succeeds**, the first manifest is untouched. |
| 9 | Delete the manifest. Run `Unity -batchmode -quit -projectPath <project> -executeMethod ShipCheck.Exporters.Editor.ManifestCommand.Run --shipcheck-manifest-folder=<the build folder>`. | Exit code 0, the manifest is written. Run it with a wrong folder: exit code 2. Run it twice: the second exits 1. |
| 10 | Zip the build folder and run a Build Integrity analysis in ShipCheck on the zip. | The module runs and reports no `manifest_invalid` and no `manifest_not_analyzed` finding. |

### 1.3 UI contrast and layout stress

Make a scene `Assets/Menu.unity` with a Screen Space Overlay canvas and a `CanvasScaler` (Scale With Screen Size, reference 1920 x 1080, match 0.5): a panel (`Image`, no sprite, dark), a title (`TextMeshProUGUI`, light), a `Button` with a child label, a low-contrast label (grey on grey) and an `Image` with a sprite. Give every exported object a mark `id` (Unity names such as `Text (TMP)` are refused by design).

| # | Step | Expected |
| --- | --- | --- |
| 11 | Put in `uiJson`: `{"screens":[{"id":"menu","scene":"Assets/Menu.unity"}],"resolutions":[{"width":1920,"height":1080},{"width":3440,"height":1440},{"width":1280,"height":720}]}`. Run **Tools > ShipCheck > Export UI contrast and layout stress**. | Files `ui-default-001.ui-contrast.json` (stem and theme) and `ui-001.layout-stress.json` appear in `shipcheck-out/` below the project, with the log lines. The open scene is not modified and is not left open: `git status` or the Project window shows no change to `Menu.unity`. |
| 12 | Open the contrast file. | The title and the button label are `text`; the colours equal the ones in the inspector (sRGB, rounded); the dark `Image` behind is the `bg` of the texts above it; the sprite `Image` is not a background (the element on it is left out with `exporter.background_unknown`, or has a `bg` mark). The summary lines say what was assumed and left out. |
| 13 | Open the layout file; open the Game view at 1920 x 1080 and compare **three element boxes** (x, y, w, h in pixels, origin top left) with the Game view (the Rect Transform plus the scaler's factor). | The boxes agree to the pixel (a box is rounded outward, so at most one pixel larger). Repeat for 3440 x 1440 and 1280 x 720: **this is the check that the world-space layout with our own `CanvasScaler` formula matches the Game view.** Write down any difference. |
| 14 | Add a `TextMeshProUGUI` with long text in a small box with overflow Truncate. | The layout file has `textOverflow: true` for it, and `false` for the others. |
| 15 | Make the scaler **Constant Physical Size**. | The export is refused (`exporter.resource_unreadable`), nothing is written. Restore it. |
| 16 | Open `Menu.unity` in the editor and run the export again. | The scene is refused (already open) and nothing is changed; close it and the export works. |
| 17 | Add the component **ShipCheck > Mark** with `skip` to the sprite `Image`. | It and its children are left out and counted only in the summary. |
| 18 | Run `Unity -batchmode -quit ... -executeMethod ShipCheck.Exporters.Editor.UiExportCommand.Run --shipcheck-ui-out=out`. | Exit 0 and the files in `out/` below the project. With `--shipcheck-ui-out=../x` exit 1 (destination refused), with `--shipcheck-oops` exit 2. |
| 19 | Run the two files through ShipCheck (UI Contrast and Layout Stress modules). | No `*_invalid` and no `*_not_analyzed` finding; the grey label is reported; a button you moved off the screen at 21:9 is reported. |

### 1.4 Runtime capture

| # | Step | Expected |
| --- | --- | --- |
| 20 | In `captureJson` put `{"kinds":["performance","stability"],"scenes":{"Assets/Menu.unity":"menu"},"stability":{"resources":[{"id":"mem","source":"memory_total"}],"interval_ms":1000}}` and turn **captureAutostart** on. Enter Play mode for 30 seconds, then leave it. | The log says `shipcheck: capture started` and, on leaving, the files written. Under `Application.persistentDataPath/shipcheck/` there are `session-<date>T<time>-001.perf-capture.json` and `...session-stability.json` and **no `*.shipcheck-spool` file**. |
| 21 | Open the performance file. | Frame rows `[t, ft, memoryBytes]` with strictly rising `t`; `ft` is about 16667 at 60 fps; **no `drawCalls`**; `engine` says `unity <version>`; no path and no user name anywhere. |
| 22 | Switch autostart off. Make a **development build** and run it with `--shipcheck-capture --shipcheck-out=run1 --shipcheck-kinds=performance`. Quit normally. | The files appear in `persistentDataPath/run1/`. Run it with `--shipcheck-oops`: no capture starts and the log (player log) names `exporter.switch_invalid`. |
| 23 | Make a **release build** (development build off) and run it with `--shipcheck-capture`. | Nothing is written: the runtime assembly is not compiled in. Add the scripting define `SHIPCHECK_RELEASE_CAPTURE`, rebuild, run again with the switch: still nothing (`exporter.capture_release_blocked`); turn **allowInRelease** on, rebuild: the capture runs. **This is the release guard of EX-13 and of the asmdef define constraint: write down if the first release build still contained the capture.** |
| 24 | Kill a running development build with the task manager, then start a capture again into the same folder. | The stale `*.shipcheck-spool` file is deleted and `exporter.spool_discarded` is said. |
| 25 | A script calls `ShipCheckRecorder.Counter("objects", n)` each second with a resource `{id:"objects", kind:"objects", unit:"count"}`. | The series holds the values; with no call there is no sample and `exporter.sample_dropped` (`no_value`) is said. |
| 26 | Input: with the legacy Input Manager enabled, declare a keyboard device with a `key` source (32, the space bar) and `applied` `{action: "Jump"}` (an Input Manager button). Press the space bar in Play mode. | `events` rows 0 then 1 then 0 at the right times, `applied` rows from the Input Manager button. Rows are polled once a frame. With **Active Input Handling set to Input System only**, a mapping with a `key` source is refused (`source_unavailable`); feeding `ShipCheckRecorder.InputValue` works. **The Input System is not subscribed to automatically: confirm that is true for your version.** |
| 27 | Audio: a catalogue with one `gameplay` cue and one visual; call `ShipCheckRecorder.Cue` and `Visual` from a script. Quit. | An `audio-cues.json` with the cue and visual events, no `exporter.*` refusal. A cue without `role` refuses the start. |
| 27a | Direction helpers, only what needs Unity: with a listener facing up in a 2D scene call `ShipCheckRecorder.Direction2D(listener, source, Vector2.up)` for a source straight ahead and to the right; and `Direction3D(cameraTransform, worldPoint)` for a point in front of and to the right of a camera. | The sectors are 1 (front) and 3 (right) in both. The sector arithmetic (the axis flips, all eight sectors, a source at the listener) is proved by the unit tests of the core (`Direction.FromYUp`, `Direction.FromLocalZForward`); this step only proves that Unity's own axes (+Y up in 2D, +Z forward and +X right in `InverseTransformPoint`) match what those tests assume. **Write down any mirrored side.** |
| 28 | Pause the game (`Time.timeScale = 0`) for 10 seconds. | The capture keeps writing frames at the real frame time (it uses the unscaled delta). |
| 29 | Play with the Domain Reload disabled (Enter Play Mode Options) twice in a row. | A second capture starts and writes; no stale driver object remains in the hierarchy. |

### 1.5 Round trip through ShipCheck

| # | Step | Expected |
| --- | --- | --- |
| 30 | Put the performance, stability, input, audio, contrast and layout files from the steps above in a folder (or a zip) and run each module on it in ShipCheck. | Each module is `completed`, with no `*_invalid` and no `*_not_analyzed` finding. A finding for a defect you made on purpose (a frame spike, a growing counter, a cue without a visual, a grey label) appears. |

### 1.6 Result of a run

Fill in one row per run; **do not edit the README's list of supported versions without one.**

| Date | Unity version | Package version | Tester | Steps failed (numbers) and what was seen |
| --- | --- | --- | --- | --- |
| (none yet) | | | | |

## 2. Godot items that only a real editor can show (from E1 to E7)

Not blocking, to be run by a person with a Godot 4.8 editor: the tool menu entry "ShipCheck: export UI contrast and layout stress" from a real editor window; a platform export (an executable) followed by the manifest command; a capture in a game with a window and a real renderer (real draw-call counts and frame times).

## 3. Unreal exporters (`exporters/unreal`, task E23)

**Why this exists.** The Unreal core (`ShipCheck/Source/ShipCheckCore`) is tested in CI against the shared conformance vectors, and the seam (the runtime and editor modules, the descriptor, the `Build.cs` files) is **compiled in CI only against stubs that the lane wrote** (`exporters/unreal/tests/stubs`, with the ledger `LEDGER.md`): that proves the code agrees with our own declarations and nothing about Unreal. The engine needs an Epic account and its EULA, which the project does not use, so the plugin is **Unreal Engine 5.9 target; core tested in CI; not verified in Unreal**. Everything below is therefore what a person with Unreal Engine 5.9 must run. **No Unreal version, platform or project type may be called supported in the README or the release notes before this checklist was run on it and the result written in the table at the end.**

**What you need.** Unreal Engine 5.9 (the version under test) on Windows and, for step U19, on Linux; a C++ project (a Blank or Third Person template, with the Enhanced Input plugin on); the ShipCheck repository at the tag under test (the plugin folder is `exporters/unreal/ShipCheck`, or the release zip once it exists); ShipCheck (desktop app or a stack) to read the files. Copy the plugin folder to `<project>/Plugins/ShipCheck` and regenerate the project files.

### 3.1 Compile, load and descriptor

| # | Step | Expected |
| --- | --- | --- |
| U1 | Build the project (Development Editor). Then open `exporters/unreal/tests/stubs/LEDGER.md` and compare every row with the engine's real header (the stub file has the path of the header the seam includes). Write down every mismatch. | The plugin compiles with **no error and no warning from `ShipCheck*`**. **This is the drift check of `docs/exporters.md` 13.3:** each mismatch is a bug of the stub and of the ledger, fixed with a regression row, and the row's state becomes `seen on 5.9 on <date>`. Known doubts to settle first: the parameter type of `UEnhancedPlayerInput::GetActionValue`, the return type of `FGeometry::GetAbsolutePosition` and `GetAbsoluteSize`, whether `FSlateApplication::RegisterInputPreProcessor` takes a shared pointer, every `#include` path the seam writes, and a collision of the core's `Core/...` include folder with an engine include path. |
| U2 | Start the editor. Open **Edit > Plugins**, find **ShipCheck Exporters**, and read the Output Log. | The three modules load (`ShipCheckCore`, `ShipCheckRuntime`, `ShipCheckEditor`) with no error. The `.uplugin` is accepted as written: `PlatformAllowList` and `SupportedTargetPlatforms` with `Win64` and `Linux`, `EngineVersion` `5.9.0`, `Version` the integer MAJOR×1000000 + MINOR×10000 + PATCH×100 + BUILD of the repository's `VERSION` and `VersionName` its first three parts (**the four-part version of the repository does not fit the descriptor: write down what the plugin list shows**), the `Plugins` entry that requires Enhanced Input. The `Build.cs` files are accepted (`bUseUnity`, `bEnableExceptions`, `bUseRTTI` as set, no dependency on a network module). The editor module loads only with `WITH_EDITOR`; a **packaged game** (U18) must not contain it. |
| U3 | **Project Settings > Plugins > ShipCheck**. | The page shows the sections Capture, Build manifest and UI with the fields of `UShipCheckSettings` (`CaptureJson`, `bCaptureAutostart`, `bAllowInRelease`, `InputActions`, `ManifestJson`, `UiJson`, `Marks`). The values are written to `Config/DefaultShipCheck.ini` and read back after a restart (the `Config = ShipCheck, DefaultConfig` specifiers). |

### 3.2 Runtime capture in the editor

| # | Step | Expected |
| --- | --- | --- |
| U4 | In `CaptureJson` put `{"kinds":["performance","stability"],"scenes":{"/Game/Maps/Main":"main"},"stability":{"resources":[{"id":"mem","source":"memory_physical"}],"interval_ms":1000}}` and turn **bCaptureAutostart** on. Press Play in Editor for 30 seconds, then stop. Repeat with autostart off and the switch `-ShipCheckCapture` (**Play > Advanced Settings > Additional launch parameters**, or a Standalone Game launch). | The Output Log (`LogShipCheck`) says `Unreal Engine 5.9 target; core tested in CI; not verified in Unreal`, then `shipcheck: capture started` and, on stopping, the files written. Under `<project>/Saved/ShipCheck/` there are `session-<date>T<time>-001.perf-capture.json` and `...session-stability.json` and **no `*.shipcheck-spool` file**. With autostart off and no switch nothing starts and nothing is logged. `-ShipCheckCaptur` (a typo) starts nothing and the log names `exporter.switch_invalid`. A dedicated server or a commandlet creates no subsystem unless the switch is given. |
| U5 | Open the performance file. | Frame rows `[t, ft, memoryBytes]` with strictly rising `t`; `ft` is about 16667 at 60 fps (**it is the time between two ends of frame, not the engine's delta: with `t.MaxFPS 30` it is about 33333**); no `drawCalls`; `engine` says `unreal 5.9.0`; no path and no user name anywhere. The clock does not stop with `slomo 0` or a pause. Write down the cost per frame of the capture with `stat unit` on and off (the design budget is below 0.1 ms). |
| U6 | Open the stability file. | The series `mem` has one value per second; the values are the process's physical memory, checked against the Task Manager or `ps` within a few percent. With `source: "object_count"` the series is the count of `UObject`s and with `memory_virtual` the virtual size. A counter the platform cannot give is a dropped sample (`exporter.sample_dropped`), never a made-up number. |
| U7 | Travel between two maps (`open /Game/Maps/Other`) during the capture. | A scene marker is written for each map in the `scenes` table (`PostLoadMapWithWorld`, the package path of the world). A map not in the table is not written. Write down whether the first map of a Play in Editor session carries the `UEDPIE_0_` prefix and, if so, whether the table needs it. |
| U8 | Input: declare a keyboard device with a `key` source (the code of `SpaceBar`, from `Tables.cpp`) and a gamepad with `pad_button` and `pad_axis` sources, and `input` in `kinds`. Press the space bar, a gamepad button and move a stick in Play. Also press the space bar while a UMG widget has keyboard focus. | `events` rows 0, 1, 0 at the right times; a stick gives values in -1 to 1. **The Slate pre-processor sees the key even when the focused widget consumes it** (EX-35): write it down if not. A held key (a repeat) is not recorded again. A key nothing of the mapping names is ignored. Without a Slate application (a server) a mapping with a source is refused with `source_unavailable`. |
| U9 | Enhanced Input: add the action assets to **InputActions**, declare a button control with `applied: {action: "<asset name>"}` and an axis with `applied: {negative, positive}`, and play with a modifier (dead zone, negate) on the mapping. | `applied` rows carry the value **after the modifiers** (`UEnhancedPlayerInput::GetActionValue`), read once a frame; a modifier that zeroes the value shows 0. An action that is not in `InputActions` gives 0 and is not an error. Write down the exact signature the compiler accepted. |
| U10 | Audio: a catalogue with one `gameplay` cue and one visual; call `Cue` and `Visual` from a Blueprint (category **ShipCheck**) and from C++ on a worker thread. Quit. | An `audio-cues.json` with the cue and visual events in the order called, no `exporter.*` refusal. A cue called while no capture runs does nothing. **With 5000 calls in one frame from a worker thread the log says `exporter.event_dropped` with `queue_full` once the 4096 bound was reached** (the queue is bounded and never blocks). |
| U11 | Look at the file names and the contents of a session. | The name has the UTC stamp `YYYYMMDDTHHMMSS` of the start, and **the contents hold no clock time**. The folder is the project's `Saved` folder; in a packaged game write down the folder each platform used. |

### 3.3 Build manifest

| # | Step | Expected |
| --- | --- | --- |
| U12 | Package the game for Windows (**Platforms > Windows > Package Project**) into an empty folder. In `ManifestJson` put `{"rules":[{"match":"**/*.dll","critical":true,"group":"code"}]}`. Run `UnrealEditor-Cmd <project>.uproject -run=ShipCheckManifest -ShipCheckBuild=<the folder> -ShipCheckPlatform=windows-x64`. Pick three files and run `sha256sum` (or `Get-FileHash`) on them. | Exit code 0 and `shipcheck.manifest.json` in the folder, with the log line `shipcheck: wrote shipcheck.manifest.json`. The three hashes and sizes equal the manifest's, no absolute path, `build.platform` `windows-x64`. Run it again: exit 1 (`exporter.file_exists`), the first manifest untouched. Run with no `-ShipCheckBuild` or a relative folder: exit 2. Zip the folder and run Build Integrity on the zip in ShipCheck: no `manifest_invalid`. **Write down whether the command needs `-unattended -nullrhi` and whether `-run=ShipCheckManifest` finds the class** (the commandlet is in the editor module). Repeat on Linux in U19. |

### 3.4 UI contrast and layout stress

| # | Step | Expected |
| --- | --- | --- |
| U13 | In `UiJson` put `{"screens":[{"id":"menu","scene":"/Game/UI/WBP_Menu.WBP_Menu_C"}],"resolutions":[{"width":1920,"height":1080},{"width":3440,"height":1440},{"width":1280,"height":720}]}`. In the editor open the console (the Output Log command line) and run `ShipCheck.ExportUi`. Then run `ShipCheck.ExportUi out=run2 formats=ui_contrast strict` and `ShipCheck.ExportUi out=../x`. | Files `ui-default-001.ui-contrast.json` and `ui-001.layout-stress.json` in `<project>/Saved/ShipCheck-out/`, with the log lines and `ShipCheck.ExportUi finished with code 0`. The second run goes to `Saved/run2/` with one format. `out=../x` is refused (code 1) and writes nothing. There is **no menu entry** in this version: the console command only. **Headless layout** (the open question of `docs/exporters.md` 13.6): try the same with `UnrealEditor-Cmd -nullrhi` and a small commandlet or `-ExecCmds="ShipCheck.ExportUi"`; write down whether Slate lays out and whether the boxes are right with no window. This version offers no UI commandlet. |
| U14 | Check that the export changed nothing: look at the Content Browser and the source control state for `WBP_Menu`; the asset must not be marked dirty (no asterisk) and no widget may remain in the editor world. Run the command again with the widget open in the Designer. Run it with a class path that does not exist. | **No asset is modified, saved or left dirty** (the open question of 13.9: write down whether creating the widget marks a package dirty). The missing class writes nothing and logs `exporter.resource_unreadable`. The widget tree is read from `UUserWidget::WidgetTree` after `CreateWidget` in the editor world. |
| U15 | Open the layout file; open the widget in the Designer at 1920 x 1080 and compare **three element boxes** (x, y, w, h in pixels, origin top left) with the Designer's. Repeat for 3440 x 1440 and 1280 x 720. | The boxes agree to the pixel (a box is rounded outward, so at most one pixel larger). **The layout is read at scale 1 and the project's DPI scale curve is not applied (`FGeometry::MakeRoot`, `SlatePrepass(1.0f)`): write down by how much the boxes differ with the DPI curve of the project, and at which resolution.** Write down whether `GetCachedWidget` is valid for every widget (an element with a zero box is wrong, not empty). |
| U16 | Open the contrast file: a `TextBlock` with a colour, a `Border` and an `Image` behind it, and a `Button`. Make a text longer than its box. Add a mark in `Marks` for a widget path. | The title and the label are `text`; their colours equal the colour in the Designer (sRGB, rounded); the `Border` colour is the `bg` of the text above it; an `Image` with a texture is not a background and the text on it is left out with `exporter.background_unknown`. A class that is not in the class table (a `Slider`) is left out and counted in the summary. **Text overflow is not read in this version** (`textOverflow` is never set): write down that the long text was not reported. A `Marks` entry changes the result. |
| U17 | Open `WBP_Menu` in the Designer and run the export again. | The same files: the export works with the widget open. |

### 3.5 Packages, guard and platforms

| # | Step | Expected |
| --- | --- | --- |
| U18 | **Between the Shipping builds with and without `SHIPCHECK_RELEASE_CAPTURE`, delete the project's `Intermediate` and `Binaries` folders of the plugin (or run a clean build): Unreal's build tool does not track environment variables, so it may reuse the objects of the other build and the test would prove nothing.** Also package a **Test** configuration (`UE_BUILD_TEST`) and run it with the switch: **the guard covers Shipping only, so a Test build keeps the capture and writes files** (write it down; it is documented, not a defect). A `-DSHIPCHECK_CAPTURE` given to the compiler overrides the whole guard and must never be set. Package a **Development** game and run it with `-ShipCheckCapture -ShipCheckOut=run1 -ShipCheckKinds=performance`. Then package a **Shipping** game (no environment variable) and run it with the same switch. Then set the environment variable `SHIPCHECK_RELEASE_CAPTURE=1` for the build, package Shipping again and run with the switch; then turn **bAllowInRelease** on (`DefaultShipCheck.ini`) and run again. In a Shipping build call `IsCaptureCompiledIn` from a Blueprint. | Development: the files are in the per-user folder under `run1/`. Shipping with no opt-in: **nothing is written, no `ShipCheck` log line appears and `IsCaptureCompiledIn` is false.** With the build opt-in and no `bAllowInRelease`: nothing is written and the log says `exporter.capture_release_blocked`. With both: the capture runs. **This is the release guard of EX-13: write down if the first Shipping build still contained the capture** (the CI check reads objects compiled against our stubs, not Unreal's). Check that no packaged game holds the `ShipCheckEditor` module or an editor-only file. |
| U19 | Repeat U4, U5, U8, U12 and U18 on **Linux** (the editor on Linux, a Linux Development package). Also build the plugin in a project on Linux with Unreal's own Clang and libc++. | The same results. Write down every compile error of the core (CI compiled it with GCC and libstdc++ only), every `std::filesystem` difference and the `Saved` folder used. |
| U20 | Pause the game, run `slomo 0.1`, and change the window focus for 10 seconds during a capture. | The capture keeps writing frames at the real frame time. Write down what happens to the frame time while the window is minimised. |

### 3.6 Round trip through ShipCheck

| # | Step | Expected |
| --- | --- | --- |
| U21 | Put the performance, stability, input, audio, contrast and layout files and the manifest from the steps above in a folder (or a zip) and run each module on it in ShipCheck. | Each module is `completed`, with no `*_invalid` and no `*_not_analyzed` finding. A finding for a defect you made on purpose (a frame spike, a growing counter, a cue without a visual, a grey label, a button moved off the screen at 21:9) appears. |

### 3.7 Result of a run

One line per run. **A version may be added to the README's supported list only by a line here with no failed step, written by a person who ran the steps.**

| Date | Unreal version | Platform | Plugin version | Tester | Steps failed (numbers) and what was seen |
| --- | --- | --- | --- | --- | --- |
| (none yet) | | | | | |

## 4. Ren'Py exporters (`exporters/renpy`, task E30)

**Why this exists.** Unlike Unity and Unreal, the Ren'Py plugin **really runs in the engine in CI**: Ren'Py 8.6.2 on Linux x86_64, headless, in Docker (Xvfb, the software renderer, the dummy audio driver): the audio callback, the sampler, the commands, the screen walk, a real `launcher distribute` and the plugin in a built package (`docs/exporters.md` 14.3, levels 1 to 5). **The label is "Ren'Py 8.6.2 tested in CI on Linux x86_64 (headless); Windows, macOS, a real GPU or audio device and other versions not tested".** This list is what CI cannot show: Windows and macOS (the SDK holds their interpreters, nothing in CI runs them), a real GPU renderer, a real audio device, a game that is not the fixture, and other Ren'Py versions. **No platform, renderer or Ren'Py version may be added to the README's or the release notes' tested list before this checklist was run on it and the result written in the table at the end.**

**What you need.** A real Ren'Py 8.6.2 project of yours (a game with its own images, fonts, sounds and screens, not the fixture), the SDK on the machine under test (Windows 10 or 11 for the Windows steps; a Linux desktop with a GPU for R7), the plugin zip of the tag under test (`shipcheck-renpy-<VERSION>.zip`, or `make -C exporters package-renpy` from the repository) and ShipCheck (desktop app or a stack) to read the files. `<VERSION>` is the version of the tag.

### 4.1 Install, guard and distribution

| # | Step | Expected |
| --- | --- | --- |
| R1 | Unzip the package into your project's `game/` so that `game/shipcheck/__init__.py` exists. Run the launcher's **Lint** on the project, then start the game. | Lint reports no error from `shipcheck`; the game starts and plays as before; nothing is written anywhere (no capture starts by itself) and the log has no `shipcheck` line. |
| R2 | **On a throw-away copy of your project** (never the real one; delete the copy and every build made from it at the end, step R13), make a distribution (**Build Distributions**, the Windows and Linux package, or `launcher distribute <copy> --package pc --format directory --destination <dir>`). List the built `game/` folder, then start the built game once. | **No `game/shipcheck` folder and no file of the plugin in the package** (the `build.classify` line of `seam.rpy`; CI proved it on the fixture only), and the built game starts and quits as before: **every line of your own code that names `shipcheck` must be guarded** (`docs/exporters.md` and the README, "Install"), or the built game fails at init. Write down every file the build holds that you did not expect. |
| R3 | **On the same throw-away copy only**: in its `seam.rpy` delete the exclusion line (keep the block valid, for example replace it with `pass`) and, in an `init python` block, declare one cue and its sound (`shipcheck_settings.cues = [{"id": "door", "role": "gameplay", "alternatives": []}]`, `shipcheck_settings.files = {"audio/<one of your sounds>": "door"}`) and make the game play that sound and then quit normally. Build the copy, and run the built game with `shipcheck_capture --out <absolute folder> --kinds audio` (Windows: `<game>.exe <package folder> shipcheck_capture ...`; the package launcher takes the package folder first, as CI measured on Linux). Then set `shipcheck_settings.release_capture = True` in the copy, build, and run again. | The first run says `exporter.release_blocked` and writes nothing; the second writes an audio cue file with a `door` row (without the cue declaration it says `exporter.config_invalid` instead). **Write down whether `config.developer` is false in your built game on Windows** (CI measured it false on Linux), and the exit status of the refused run (0 on Linux). |

### 4.2 Build manifest

| # | Step | Expected |
| --- | --- | --- |
| R4 | On **Windows**, set `shipcheck_settings.manifest` (rules, `ignore`, `references`) in an `init python` block of your own, then run the SDK's `renpy.exe <project> shipcheck_manifest --folder C:\absolute\build\folder` over the folder of R2. Pick three files and run `Get-FileHash -Algorithm SHA256` on them. Run it again, then with `--folder` under the project's `game\`, then with a relative folder. | Exit 0 and `shipcheck.manifest.json` in the folder, with the log line of the write. The three hashes and sizes equal the manifest's; paths use `/`; **no drive letter, user name or absolute path anywhere in the file**. The second run, the folder under `game\` and the relative folder are refused (exit 1: `exporter.file_exists`, `exporter.destination_in_game`, `exporter.switch_invalid`) and the first manifest is untouched. Zip the folder and run Build Integrity on the zip: no `manifest_invalid`. |
| R5 | Repeat R4 on a build of a few thousand files and about 1 GiB (your real game) and write down the time. | The manifest is written and Build Integrity reports the files `ok`. Write down the seconds and whether the launcher or the antivirus slowed the walk. |

### 4.3 Runtime capture with a real audio device and a real window

| # | Step | Expected |
| --- | --- | --- |
| R6 | In your game declare the cue catalogue (`cues`, `visuals`) and the table of sound files (`files`, `prefixes`), start with `shipcheck.start(out="<absolute folder>", kinds=["audio", "stability"])`, play for five minutes **with a real audio device** (music looped, effects, a queued voice line), call `shipcheck.visual(...)` where the screen shows the matching cue, and stop. Read `*.audio-cues.json` and `*.session-stability.json`. | A cue row for each effect, **a looped file once per repeat**, a queued file when it is opened. **Write down the delay between the row's time and what you hear** (the plugin reports the moment the engine opens the file, not when it is audible; CI used a silent dummy driver). The stability file has the counters you declared; `process_memory` (`memory_resident`) exists on Linux and is **unavailable on Windows** (a default declaration drops it silently; an explicit one says `exporter.source_unavailable`). Write down the cost of `object_count` per call in your game (it walks every tracked object; CI measured the fixture only) and whether the game stutters at your interval. |
| R7 | On a Linux desktop with a **GPU** and the `gl2` renderer, run R6 again, and run `renpy.sh <project> test shipcheck_export_ui` for your screens with the real renderer, then again with `RENPY_RENDERER=sw`. | The two UI exports of the two renderers have the **same boxes and colours** (CI used `sw` and measured `gl2` on Mesa software only). Write down every difference. |
| R8 | In the running game press Shift+R (reload) and roll back with the mouse wheel during a capture. | The capture is not rewound by a rollback; a reload finalises the running session (with `auto_start` a new session begins with the next number, otherwise the game must call `shipcheck.start()` again) and never leaves two at once. Write down what your game shows. |

### 4.4 UI export of your own screens

| # | Step | Expected |
| --- | --- | --- |
| R9 | List your real screens in `ui_screens` (with `set` for the variables each needs) and add a `say` screen with a sample line. Run `renpy.sh <project> test shipcheck_export_ui` under a display (a real window on Windows is fine). Read the log and the two files. | Both files are written, or the run ends with exit status 1 and says why. The log counts what was left out: **text over an image** (`exporter.background_unknown`), texts with colour or size tags (`exporter.element_unresolved`, `tagged_text`), `Viewport` contents (`scrolled`), unknown classes (`exporter.element_unmarked`). A text you mark with `fg` and `bg` appears with those colours; no pixel is read. Run each file through UI Contrast and Layout Stress: a defect you made on purpose (a grey label, a button moved off the 1280 by 720 screen) appears. Write down which of your screens the exporter could not judge and why. A screen whose texts sit in a scrolling list (the default template's `preferences`) needs no `skip` mark or `id` any more: its ids are short (EX-54), and the run is not refused with `exporter.id_too_long`; if two elements of one screen get the same id the run says `exporter.id_collision` and names both. |
| R10 | Set another `config.screen_width` and `config.screen_height` at init (for example 1920 by 1080) and run the testcase again. On **macOS or a high-DPI Windows display** also run with the window at 150 percent scaling. | A second pair of files at that virtual size (the next number in the series); the layout's viewport is the virtual size whatever the window or the display scale is (CI measured a resized window only). Write down any case where the boxes follow the window. |

### 4.5 Other platforms and versions, round trip

| # | Step | Expected |
| --- | --- | --- |
| R11 | **macOS (optional)**: run R1, R4, R6 and R9 with the macOS SDK. Also run R1 on **Ren'Py 8.5 or older** and on a **web or Android build** if you ship one. | Nothing is claimed for either. Write down what works and what fails, with the version, and open an item; the README is not changed by this line alone. |
| R12 | Put the files from R4, R6 and R9 in one folder per module (or a zip) and run each of the five modules on it in ShipCheck. | Each module is `completed`, with no `*_invalid` and no `*_not_analyzed` finding. A finding for each defect you made on purpose appears. |
| R13 | **Last, always**: delete the throw-away copy of R2 and R3 and every build made from it. Then make the normal release build of your **real** project (never edited by R2 or R3) and list its `game/` folder, and search it and the real `seam.rpy` for the exclusion line. | The real project still has the `build.classify("game/shipcheck/**", None)` line, no `release_capture` set to `True`, and **the real release build has no `game/shipcheck` folder**. Write down any difference. |

### 4.6 Result of a run

One line per run. **A platform, renderer or Ren'Py version may be added to the README's tested list only by a line here with no failed step, written by a person who ran the steps.**

| Date | Ren'Py version | Platform and renderer | Plugin version | Tester | Steps failed (numbers) and what was seen |
| --- | --- | --- | --- | --- | --- |
| 2026-12-24 | 8.6.2.26112614 | Windows 11 Pro 10.0.26100, NVIDIA GeForce RTX 3060, renderers `gl2` and `angle2`, a real audio device | 0.10.0.0 | Claude (coordinator), command line on the owner's machine, at the owner's request; not a person at the screen | **R1** (lint reported `game/shipcheck/seam.rpy:13 The init priority (1000) is not in the -999 to 999 range`); **R9** (the default template's `preferences` screen was refused whole by `exporter.id_too_long`, path ids of 117 characters; its `confirm` screen hung until the testcase's 120 s timeout and the quit then logged `exporter.internal_error`, `QuitException`). **Seen and not failed**: R4 had no log line for a successful write and read `exporter.destination_refused` ("is outside the chosen folder") for a folder under `game\`; R6 and R8 showed two audio rows 31 and 47 ms apart for the first play of a looped file. **All of these were fixed or documented in E32** (`docs/exporters.md` 0.4.11) and are **not re-run by a person here**. **Not run or not measurable**: R5 on a synthetic build of 4537 files and 1.8 GiB, not a real game (21 s); the audible delay of R6; R7 on Windows with `gl2` against `angle2` instead of Linux (the two exports were identical; `RENPY_RENDERER=sw` has no effect on Windows); the 150 percent display scaling of R10; R11. **Passed**: R2 (no plugin file in the package); R3 (`config.developer` is false on Windows; the refused run exits 0); R4 (hashes and sizes match, no drive letter or user name, the three refusals exit 1); R6 (`memory_resident` dropped silently on Windows); R8 (a rollback does not rewind the capture, Shift+R finalised session 001); R10 (the viewport is 1920 by 1080); R12 (the five modules completed with no `*_invalid`; `text_contrast_low` and `element_offscreen` appeared for the planted defects); R13 (no plugin in the real release build). **After the E32 fixes** (the plugin of the E32 branch copied into the same project, same machine, same command line): R1 `lint` reports no `shipcheck` line; R9 exports `main_menu`, `preferences` (with one `skip` mark on its `Viewport`), `say`, `confirm` and the defect screen in 5 s with exit 0 and no `internal_error`; R4 logs `exporter.manifest_written`, and a folder under `game/` gives `exporter.destination_in_game` with exit 1. The README label is unchanged. |

## 5. MonoGame exporter (`exporters/xna`, task E51)

**Not run.** No step below has been run by a person.

**Why this exists.** CI runs the exporter in real MonoGame 3.8.6.1 DesktopGL on Linux x86_64, headless (software renderer, dummy audio, virtual gamepad), and builds a clean game from the package. Windows, macOS, a real GPU, audio device or gamepad and a game other than CI's are not tested. The fixture's captures are scripted, so CI proves no real frame time, memory figure or device value. **A platform, device or version may be added to the README's label only after this checklist was run on it and the result written below.**

**What you need.** A MonoGame 3.8.6.1 DesktopGL game of your own (not CI's), the .NET SDK on the machine under test (Windows 10 or 11; a Linux desktop with a GPU), a real gamepad, the package of the tag under test (`shipcheck-monogame-<VERSION>.zip`, or `make -C exporters package-monogame`) and ShipCheck (desktop app or a stack) to read the files. Work on a copy of your game.

| # | Step | Expected |
| --- | --- | --- |
| M1 | Unzip the package beside your game project's folder, add the `ProjectReference` and the calls of the package README, `AllowCapture` under `#if DEBUG`. Build Debug and Release. | No warning or error from `shipcheck/`; the game plays as before; nothing is written. |
| M2 | Run the Release build with `--shipcheck-capture`. | `exporter.capture_release_blocked` is logged and no file or data folder appears. |
| M3 | In Debug, play five minutes with `Kinds` of performance, stability, input and audio, a real GPU, sound device and gamepad: change scenes, unplug the pad while holding a stick, report a few cues and visuals. Stop, and also quit once by closing the window. | One file per capture each time. Write down: the default data folder, the frame times against what you saw, draw calls, `memoryBytes` against the system's task manager, the dead-zone values of your pad, what the unplugged pad recorded. |
| M4 | On Windows, also run M3 with `threads` and `handles` declared. | The counters have plausible values. Write them down. |
| M5 | `dotnet publish` your game, then run `shipcheck-manifest` with a settings file over the publish folder, also as single-file publish and from a path with spaces and non-ASCII letters. Then add the README's MSBuild target and publish twice. | The manifest lists the files of the folder with `/` paths and no drive letter or user name; the second publish succeeds. |
| M6 | Use a small volume as the data folder and let it fill during a capture. | The game keeps running; `exporter.spool_failed` once. |
| M7 | Put the files of M3 and M5 in one folder per module and run each of the five modules in ShipCheck. | Each module is `completed`, with no `*_invalid` and no `*_not_analyzed` finding. |

| Date | MonoGame version | Platform, GPU, audio and gamepad | Plugin version | Tester | Steps failed (numbers) and what was seen |
| --- | --- | --- | --- | --- | --- |
