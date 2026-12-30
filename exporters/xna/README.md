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

**Not in this package: UI contrast and layout stress** (no way to report UI elements yet). One source, two projects: `ShipCheck.MonoGame.csproj` and `ShipCheck.FNA.csproj`; take the one of your framework. The runtime floor is `net8.0`, which is past its end of support and is what both frameworks target.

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

    // after all drawing, before the frame is presented
    protected override void EndDraw()
    {
        session.Frame();
        base.EndDraw();
    }
}
```

**The opt-in is yours to guard.** `AllowCapture` is off in every build until your code sets it. A game that sets it without a condition (`#if DEBUG` or a symbol of your own) ships a game in which the command-line switch works. Do not rely on the configuration name: a `Shipping` configuration without `Optimize` looks like a debug build.

- Where they happen: `Scene(name)` (mapped by `options.Scenes`), `Cue(id, direction)`, `Visual(id, direction)`, `RecordApplied(device, control, value)`, `Counter(id, value)`; `ShipCheckSession.DirectionOf(listener, emitter)` gives a direction from 1 to 8 (0 none). `Stop()` ends early; otherwise the files are written when the game is disposed (`Game.Disposed`) or when the process ends, not at `Game.Exiting`, which can still be cancelled. Calls may come from any thread; `Log` and a counter's callable run under the session's lock, so they must not wait for another thread that calls it. They must not call the session either: from inside them `Start`, `Stop`, `Update`, `Frame`, `Scene`, `Cue`, `Visual` and `RecordApplied` are refused with `exporter.call_in_callback` and change nothing (the line is logged once per session; `Start()` returns it, `Stop()` puts it in the summary's notes, `Cue`, `Visual` and `RecordApplied` answer false). `Counter` and `Running` are allowed. Disposing the game from a callback writes the files; `Environment.Exit` from a callback ends the game without them, so call it outside callbacks. At the end of the process the session waits at most 2 seconds for a call in progress on another thread (a slow `Log`, a slow disk); past that the files are not written. To restart after a failure, set a flag and call from the game loop.
- `options.Stability`, `Input` and `Audio` are settings objects (`new Obj().Set(...)` or `Model.FromJson`); `Scenes` and `Budget` too. A setting the exporter does not know is refused.
- Built-in counter sources: `memory_managed`, `memory_working_set`, `threads`, `handles`. The working set is also the `memoryBytes` of a performance capture.
- Input sources: `pad_axis` (0 left X, 1 left Y, 2 right X, 3 right Y), `pad_trigger` (0 left, 1 right), `pad_button` (a `Buttons` value, not 0), `key` (a `Keys` value, not 0), `mouse_button` (0 left, 1 right, 2 middle, 3, 4); `joy_device` is the player, 0 to 3. `applied` is `{"negative": name, "positive": name}` for an axis, `{"action": name}` for a trigger or button, or `{"call": true}` with `RecordApplied`; the names are `{left,right}_{x,y}_{none,independent,circular}` and `{left,right}_trigger_{none,independent}`.
- Switches, read when the session is made; `--shipcheck-capture` starts it at once, and the others count only with it: `--shipcheck-out=<folder below the data folder>`, `--shipcheck-session=<stem>`, `--shipcheck-max-segments=<n>`, `--shipcheck-kinds=a,b`.
- Files go to `options.DataFolder` (absolute, outside the game's folder), by default `<local application data>/<entry assembly name>/shipcheck` (`~/.local/share/...` on Linux). The exporter's lines go to `options.Log` (default: standard error).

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

- Input is polled once per update: a press shorter than one update is lost. Raw values are after SDL's own mapping. A gamepad that goes away reads as released (0).
- Audio cues are only what the game reports; nothing checks that a sound was played or a visual drawn.
- The frame time is the time between two `Frame()` calls. A figure from a software renderer says nothing about performance.
- A file that cannot be written (a full disk) or an I/O error reading the game ends that capture with `exporter.spool_failed` and the others go on; a counter of your own that throws is a dropped sample; a `Log` that throws is ignored. Other exceptions are not caught.
- An unhandled exception or a killed process loses the open segment of each capture: finished segments stay, the `*.shipcheck-spool` files (and possibly a `.partial` file, yours to delete) stay in the data folder, and the next start deletes the spool files.
- With single-file publish the manifest lists the files that exist, not what is inside the executable.
- A named pipe in the publish folder blocks the manifest export (Linux and macOS): it cannot be told from an empty file without opening it.
- NativeAOT, trimming, mobile, consoles, `net4.x` games and MonoGame's other platform packages are not claimed.

## Licence

This code is MIT (`LICENSE`). The package holds no third-party code and no framework or native library file; your game depends on MonoGame or FNA (both Ms-PL) as it already does.
