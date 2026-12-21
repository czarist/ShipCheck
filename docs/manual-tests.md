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
