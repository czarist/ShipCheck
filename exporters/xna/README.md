# ShipCheck exporter for MonoGame and FNA

**MonoGame 3.8.6.1 DesktopGL and FNA 26.12 tested in CI on Linux x86_64, headless, on .NET 8 and 11 runtimes; Windows, macOS, a real GPU, audio device or gamepad and other versions not tested.**

Source code you add to your game. It writes the input files that ShipCheck analyses; it sends nothing anywhere and analyses nothing itself.

| ShipCheck module | What the exporter writes | What your game must give |
| --- | --- | --- |
| Build integrity | `shipcheck.manifest.json` over your `dotnet publish` folder (the tool `shipcheck-manifest`) | the manifest settings, if any |
| Performance budget | frame times, draw calls (MonoGame only), working set per scene | one call per update and per frame, scene names, the budget |
| Session stability | managed heap, working set, threads, handles, your own counters | the resources to sample |
| Input sequence | gamepad, keyboard and mouse states, polled once per update | the controls, and how the game treats them (`applied`) |
| Audio cues | the sounds and visual events **you report** | a call where each plays, and the cue table |
| UI contrast | the elements **you report**, with their colours | each element you want checked |
| Layout stress | the boxes **you report**, per size | each element's box, and a callback that lays out at a given size |

**The two UI files are only as true as your reports.** XNA has no UI tree: an element you do not report is not in the files, is not counted and nothing can notice it, also with `strict`. One source, two projects: `ShipCheck.MonoGame.csproj` and `ShipCheck.FNA.csproj`; take the one of your framework. The runtime floor is `net8.0`, which is past its end of support and is what both frameworks target.

## Install

### MonoGame

Unzip so that the folder `shipcheck/` sits **beside** your game project's folder, not inside it (an SDK-style project compiles every `.cs` file below its own folder). The paths below assume that. **If you put it inside the project's folder instead**, add `<Compile Remove="shipcheck/**" />` and `<EmbeddedResource Remove="shipcheck/**" />` to your project, and write `shipcheck/` wherever this file says `../shipcheck/`: in the `ProjectReference`, in the `dotnet run --project` command and in the MSBuild target. The nested layout is not tested. Then:

```xml
<ProjectReference Include="../shipcheck/ShipCheck.MonoGame.csproj" />
```

Your game keeps its own `MonoGame.Framework.*` package reference; the library's is private to it. The library is built against DesktopGL 3.8.6.1; `-p:ShipCheckMonoGameVersion=<3.8 patch>` selects another, which is not tested. The package holds no NuGet lock file, so your project's restore decides the versions.

### FNA

FNA is used from its source. Unzip so that `shipcheck/` sits beside your game project's folder **and beside the folder `FNA/`**, then:

```xml
<ProjectReference Include="../shipcheck/ShipCheck.FNA.csproj" />
<ProjectReference Include="../FNA/FNA.Core.csproj" />
```

If FNA is somewhere else, give the full path of the same `FNA.Core.csproj` your game references as the property `ShipCheckFnaProject` (an environment variable of that name, or `-p:ShipCheckFnaProject=...` on `dotnet restore`, `build` and `publish`); the default layout is the one tested. The library is compiled against your FNA tree; only 26.12 is tested. `FNA.NetFramework.csproj` and `FNA.NetStandard.csproj` games are not offered. FNA's native libraries (SDL3, FNA3D, FAudio) are your game's, as without the exporter; the package holds none. Everywhere below, `ShipCheck.FNA.csproj` stands for the MonoGame project.

What differs on FNA:

- **No draw calls.** FNA has no draw counter, so the performance capture has no `drawCalls` column at all (not zeros) and a `maxDrawCalls` budget has nothing to judge.
- The files say `shipcheck-fna`, the engine label is `fna 26.12`.
- FNA applies a dead zone to the triggers in its default state (MonoGame does not): `{left,right}_trigger_independent` is the value with it.
- An exit cannot be cancelled in FNA, so there is nothing to keep recording through one.

## Record

```csharp
using Microsoft.Xna.Framework;
using ShipCheck.Exporters.Xna;

public class MyGame : Game
{
    private ShipCheckSession session;

    public MyGame() { new GraphicsDeviceManager(this); }

    protected override void Initialize()
    {
        base.Initialize();
        var options = new ShipCheckOptions { Kinds = new[] { "performance" } };
#if DEBUG
        options.AllowCapture = true;   // default false: nothing is recorded or written, whatever the command line says
#endif
        options.UiLayout = (width, height, ui) => ReportMenu(ui, width, height);  // for the UI files, see below
        session = new ShipCheckSession(this, options);
#if DEBUG
        session.Start();               // or leave this out and run the game with --shipcheck-capture
#endif
    }

    protected override void Update(GameTime gameTime)
    {
        session.Update(gameTime);
        base.Update(gameTime);
    }

    // lay the menu out at width x height and say where each element is and what colours it has
    private static void ReportMenu(UiRecorder ui, int width, int height)
    {
        var menu = ui.Screen("main_menu", new UiSafeArea(16, 16, 16, 16));
        menu.Contrast("title", "text", width / 2 - 200, 40, 400, 50, fg: "#ffffff", bg: "#202020", size: 32, weight: 700);
        menu.Layout("title", "text", false, width / 2 - 200, 40, 400, 50, textOverflow: false);
        menu.Layout("play", "button", true, width / 2 - 100, height - 100, 200, 48);
    }

    // after all drawing, before the frame is presented
    protected override void EndDraw()
    {
        session.Frame();
        base.EndDraw();
    }
}
```

**The opt-in is yours to guard.** `AllowCapture` is off in every build until your code sets it. A game that sets it without a condition (`#if DEBUG` or a symbol of your own) ships a game in which the command-line switch works. Do not rely on the configuration name: a `Shipping` configuration without `Optimize` looks like a debug build.

- Where they happen: `Scene(name)` (mapped by `options.Scenes`), `Cue(id, direction)`, `Visual(id, direction)`, `RecordApplied(device, control, value)`, `Counter(id, value)`; `ShipCheckSession.DirectionOf(listener, emitter)` gives a direction from 1 to 8 (0 none). `Stop()` ends early; otherwise the files are written when the game is disposed (`Game.Disposed`) or when the process ends, not at `Game.Exiting`, which can still be cancelled. Calls may come from any thread; `Log`, a counter's callable and the UI callbacks run under the session's lock, so they must not wait for another thread that calls it. They must not call the session either: from inside them `Start`, `Stop`, `Update`, `Frame`, `Scene`, `Cue`, `Visual`, `RecordApplied` and `ExportUi` are refused with `exporter.call_in_callback` and change nothing (the line is logged once per session; `Start()` returns it, `Stop()` puts it in the summary's notes, `Cue`, `Visual` and `RecordApplied` answer false). `Counter` and `Running` are allowed. Disposing the game from a callback writes the files; `Environment.Exit` from a callback ends the game without them, so call it outside callbacks. At the end of the process the session waits at most 2 seconds for a call in progress on another thread (a slow `Log`, a slow disk); past that the files are not written. To restart after a failure, set a flag and call from the game loop.
- `options.Stability`, `Input` and `Audio` are settings objects (`new Obj().Set(...)` or `Model.FromJson`); `Scenes` and `Budget` too. A setting the exporter does not know is refused.
- Built-in counter sources: `memory_managed`, `memory_working_set`, `threads`, `handles`. The working set is also the `memoryBytes` of a performance capture.
- Input sources: `pad_axis` (0 left X, 1 left Y, 2 right X, 3 right Y), `pad_trigger` (0 left, 1 right), `pad_button` (a `Buttons` value, not 0), `key` (a `Keys` value, not 0), `mouse_button` (0 left, 1 right, 2 middle, 3, 4); `joy_device` is the player, 0 to 3. `applied` is `{"negative": name, "positive": name}` for an axis, `{"action": name}` for a trigger or button, or `{"call": true}` with `RecordApplied`; the names are `{left,right}_{x,y}_{none,independent,circular}` and `{left,right}_trigger_{none,independent}`.
- Switches, read when the session is made; `--shipcheck-capture` starts it at once, and the others count only with it: `--shipcheck-out=<folder below the data folder>`, `--shipcheck-session=<stem>`, `--shipcheck-max-segments=<n>`, `--shipcheck-kinds=a,b`.
- Files go to `options.DataFolder` (absolute, outside the game's folder), by default `<local application data>/<entry assembly name>/shipcheck` (`~/.local/share/...` on Linux). The exporter's lines go to `options.Log` (default: standard error).

## UI contrast and layout stress

`session.ExportUi()` from your code, or the switch `--shipcheck-ui` (exports at the first `Update`), runs your callback and writes into the data folder `ui-default-001.ui-contrast.json` when it reports contrast elements at the first size, and `ui-001.layout-stress.json` when it reports layout elements (`--shipcheck-out` applies). It needs `AllowCapture` like a capture: without it no callback runs and nothing is written. It returns a `UiResult` (`Ok`, `Paths`, `Problems`, `Notes`, `Summary`).

- `options.UiLayout = (width, height, ui) => ...` is called once per size of `options.Ui`'s `resolutions` (`[{width, height}]`, at most 120; without it the current back buffer size). Lay your screens out **at that size** and report them; put your own layout back afterwards. The contrast file takes its elements from the **first** size.
- `options.UiCurrent = ui => ...` is for a game that cannot lay out at a given size: it is called once and only the current back buffer is exported. Set one of the two, not both (and no `resolutions` with `UiCurrent`).
- `ui.Screen(id, safeArea, backdrop)` once per screen per call; `safeArea` is insets in pixels (left out: that rule does not run), `backdrop` the colour behind elements that say no background.
- `screen.Contrast(id, kind, x, y, width, height, fg, bg, size, weight)`: `kind` `text`, `component` or `exempt`; colours `#rrggbb` (`fg` may have alpha); `size` the text height in pixels. A text or component without `fg` or a background, and a text without `size` (1 to 1000), is **left out and counted**; with `strict` that refuses the export. Nothing is guessed.
- `screen.Layout(id, kind, interactive, x, y, width, height, parent, z, clip, scrolls, textOverflow)`: `kind` `button`, `text`, `image`, `container` or `decor`; `parent` the id of an element reported **before** on the same screen; `clip` cuts the children to this element's own box; `scrolls` needs `clip`; `textOverflow` (text only) is your own answer, left out when you have none. Boxes are viewport pixels and are rounded outward; an element more than 1000000 pixels away or wide is left out and counted.
- **An empty box (width or height 0) is hidden**: the element is not written. So an empty clip cannot be written: an element that clips and has an empty box hides **everything inside it** (nothing of it can be seen); the children of any other empty element are written, under the nearest ancestor that is.
- `options.Ui` is copied when the export starts: a callback that changes it changes nothing of that export.
- Other settings in `options.Ui`: `backdrop`, `strict`, `stem` (default `ui`), `name`, `build`.
- A value that cannot be taken (a NaN, infinite or negative box, an id outside `[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}`, a repeated id or screen, an unknown parent, an unknown kind or colour, a limit of the format) refuses the **whole** export, also when the element is hidden: neither file is written and the problems are logged with their codes. So does a callback that throws (`exporter.ui_callback_failed`, with the exception's type only); nothing is thrown into the game. If writing a file fails, `Ok` is false; the files already written stay and `Paths` names them.
- The callbacks are under the rules of the other callbacks: a call into the session from inside them (`ExportUi` included) is refused with `exporter.call_in_callback`. Report only on the thread that called you, during the call: a report made afterwards is ignored. At most 100000 element reports and 60000 `Screen` calls per export (`exporter.ui_limit`).
- What is not written is counted and logged: a screen with nothing to write at a size (not opened there, or opened with no element there, though it has some at another size; `exporter.ui_not_reported`. A single element missing at one size is **not** detected), a contrast element reported only after the first size (`exporter.ui_contrast_not_written`), both refused under `strict`, and hidden elements (`exporter.ui_hidden`), which do not fail `strict`. A contrast report is judged at every size, with the same backdrop, although only the first is written: what an element lacks at a later size only is counted too (once for each element) and `strict` refuses it; one hidden at a later size only is counted as hidden. In the summary, `ui_contrast.counts` describe the file; what only later sizes lack or hide is in `ui_contrast.laterSizes` (`omitted`, `hidden`).
- A file holds 120 screen layouts and 10000 elements (contrast: 100 screens and 5000), and a run writes at most four files of each kind, counting only what you reported; more refuses the export. One screen holds 1000 elements (256 interactive).
- The export runs inside your frame: a capture running at the same time records that long frame.

## Build manifest

After `dotnet publish`:

```sh
dotnet run --project ../shipcheck/tool -c Release -- --manifest-folder <publish folder> --settings shipcheck-manifest.json
```

`--settings` is optional: a JSON object with any of `build` (`name`, `version`, `platform`), `rules` (`match`, `group`, `critical`, `required`), `list`, `ignore`, `unexpected_report`, `references` (`match`, `paths`), for example:

```json
{
  "build": {"name": "Starfall", "version": "0.3.1", "platform": "windows-x64"},
  "rules": [{"match": "Starfall.exe", "group": "executable", "critical": true}],
  "ignore": ["Logs"],
  "unexpected_report": true
}
```

The tool lists and hashes the files and runs none of them. It never overwrites a manifest. Exit code 0 written, 1 refused (the reason is printed), 2 wrong arguments. It targets `net8.0` and rolls forward where only a later runtime is installed. To write the manifest as part of every publish, add this to your game project (the exporter adds nothing by itself):

```xml
<Target Name="ShipCheckManifest" AfterTargets="Publish">
  <Delete Files="$(PublishDir)shipcheck.manifest.json" />
  <Exec Command="dotnet run --project ../shipcheck/tool -c Release -- --manifest-folder &quot;$(PublishDir).&quot;" />
</Target>
```

## Limits

- The session keeps its own copy of the tables in `ShipCheckOptions` (`Scenes`, `Budget`, `Audio`, `Input`, `Stability`) as they were at start, so changing them while it records changes nothing until the next start. Do not change a table from another thread while the start call runs: that can throw into the game.
- Input is polled once per update: a press shorter than one update is lost. Raw values are after SDL's own mapping. A gamepad that goes away reads as released (0).
- Audio cues are only what the game reports; nothing checks that a sound was played or a visual drawn.
- The UI files are only what the game reports; nothing checks that it drew them there or in those colours, and an element not reported cannot be counted.
- The frame time is the time between two `Frame()` calls. A figure from a software renderer says nothing about performance.
- A file that cannot be written (a full disk) or an I/O error reading the game ends that capture with `exporter.spool_failed` and the others go on; a counter of your own that throws is a dropped sample; a `Log` that throws is ignored. Other exceptions are not caught.
- An unhandled exception or a killed process loses the open segment of each capture: finished segments stay, the `*.shipcheck-spool` files (and possibly a `.partial` file, yours to delete) stay in the data folder, and the next start deletes the spool files.
- With single-file publish the manifest lists the files that exist, not what is inside the executable.
- A named pipe in the publish folder blocks the manifest export (Linux and macOS): it cannot be told from an empty file without opening it.
- NativeAOT, trimming, mobile, consoles, `net4.x` games and MonoGame's other platform packages are not claimed.

## Licence

This code is MIT (`LICENSE`). The package holds no third-party code and no framework or native library file; your game depends on MonoGame or FNA (both Ms-PL) as it already does.
