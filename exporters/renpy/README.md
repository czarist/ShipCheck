# ShipCheck exporter for Ren'Py (core, captures, manifest and UI exports; E27 to E29)

Status: **in progress, not a release asset yet**. The design is `docs/exporters.md` section 14 (approved, `DECISIONS.md` #57 and #58).
This folder holds the pure-Python core and its tests, the runtime captures (audio cues and session stability, E28), the manifest
command and the UI exports (contrast and layout stress, E29); the fixture and the package (E30) come next.

Tested: Ren'Py **8.6.2** on **Linux x86_64**, headless, in Docker. Windows, macOS, a real GPU or audio device and other Ren'Py
versions are not tested.

## What is here

| Path | What |
| --- | --- |
| `shipcheck/` | the folder that will be unzipped into a project's `game/` |
| `shipcheck/core/` | the engine-free core: model, validators and canonical writers of the seven formats, sink, SHA-256, messages, the manifest walk. No `renpy` import, no wall clock, no network, no process, no thread, no float |
| `shipcheck/*.py`, `*.rpy` | the seam, outside the coverage gate: `seam.rpy` (the init blocks), `wire.py`, `runtime.py` (captures), `ui.rpy`, `ui.py`, `uiwalk.py`, `engine.py` (UI exports), `manifest_command.py` |
| `tests/` | unit, conformance, parity and scan tests (`unittest`), the checks shared with level 2, the empty project for `lint` |
| `tools/` | the coverage gate, the level 2 runner and the two container entry scripts |
| `Dockerfile`, `Dockerfile.sdk` | the pinned test images (Python 3.12.8 by digest; the Ren'Py 8.6.2 SDK by SHA-256) |

## Commands (everything runs in Docker; nothing is installed on the host)

```text
make -C exporters build              builds every test image once, the two of this folder included
make -C exporters unit-renpy         level 1, no coverage
make -C exporters test-renpy         levels 1 to 3, coverage and the gate
```

1. **Level 1** (`exporters-renpy`, CPython 3.12.8): the conformance vectors of `exporters/conformance/` (six formats byte for byte at
   the SHA-256 printed in the format documents, the manifest as parsed content, 384 invalid cases with their codes), the walk and
   sink tests, parity of messages, limits and public names with the other trees, the source scans, then `coverage` 7.18.0 and the
   gate of `tools/gate.py` (80% of lines, methods and classes of `core/`; a class is covered when one method ran and 80% of its
   methods ran every statement), shown red on a run that executes little.
2. **Level 2** (`exporters-renpy-sdk`): the shared core and conformance checks (the `check_*` functions) and the source scans, on the interpreter inside the SDK, whose standard library has no `unittest`. The parity, version-script and gate tests run at level 1 only.
3. **Level 3**: `lint` and `compile` of an empty project that holds the plugin folder; a planted syntax error and a planted import
   error in the seam must fail them.

## Limits

The core does not read JSON (the tests' own strict reader does), measures no text and decodes no image. The seam does nothing yet.

## Runtime captures (E28)

The audio cue log and the session stability series, in the real engine (Ren'Py 8.6.2, Linux x86_64 tested):

- Start: `shipcheck.start()` from game code, `renpy.sh <project> shipcheck_capture --out <absolute folder> --kinds audio,stability`
  (a wrong argument starts nothing, `exporter.switch_invalid`; on success the game starts normally), or `shipcheck.settings.auto_start`
  in a developer build. No capture starts when `config.developer` is false unless `shipcheck.settings.release_capture` is set
  (`exporter.release_blocked`); files never go under `game/`; with no folder in a non-developer build nothing is written
  (`exporter.out_missing`). The plugin excludes itself from distributions with `build.classify("game/shipcheck/**", None)` in
  `seam.rpy`.
- Settings are the plain module `shipcheck.settings` (set it in your own `init python` block): the cue catalogue (`role` is mandatory),
  the visual ids, the table of sound file names (exact) and prefixes to cue ids, and the stability counters (`memory_resident`, Linux
  only, `object_count`, and counters you feed with `shipcheck.counter(id, value)` or a `callable`).
- Calls: `shipcheck.cue(id, direction)`, `shipcheck.visual(id, direction)` (a sector 1 to 8 from `shipcheck.sector(degrees)`, or 0),
  `shipcheck.counter(id, value)`, `shipcheck.stop()`.
- Limits: a file is reported when the engine opens it, not when it is audible, and a looped file once per repeat; a reload (Shift+R)
  finalises the running session; with `auto_start` a new one begins, without it nothing restarts and the game must call
  `shipcheck.start()` again; the sampler runs only while an interaction runs.
- Tests: `make -C exporters test-renpy` (levels 1 to 4; level 4 drives the real engine under Xvfb with the dummy audio driver).

## Manifest command and UI exports (E29)

Both are tested in the real engine (Ren'Py 8.6.2, Linux x86_64) and neither executes a build.

- **Manifest**: after `launcher distribute <project> --package pc --format directory --destination <dir>`, run
  `renpy.sh <project> shipcheck_manifest --folder <the folder it made>` (absolute, no `..`, never under the project's `game/`). It walks
  and hashes the folder and writes `shipcheck.manifest.json` into it; a second run refuses (`exporter.file_exists`) and the exit status
  is 1 on any refusal. The rules, `list`, `ignore`, `references` and the build labels are `shipcheck.settings.manifest` (the members of
  `core/build/builder.py` but `root`). The plugin is not in the distribution (`seam.rpy` excludes it; 1550 files listed, none of them
  under `game/shipcheck/`, measured on the level 5 fixture project only).
- **UI exports, contrast and layout stress**: `renpy.sh <project> test shipcheck_export_ui` under a display (Xvfb). It shows each screen of
  `shipcheck.settings.ui_screens` (`{"id", "screen", "args", "kwargs", "set", "backdrop"}`), renders it at the game's **virtual size**
  (`config.screen_width` by `config.screen_height`), walks the render and writes `ui-001.ui-contrast.json` and `ui-001.layout-stress.json` (both or neither, the next number of each series on a later run) into `out_dir` (never inside
  `game/`; a release build needs `release_capture`). The class table is data (`ui_classes`, the most specific class first); `ui_marks`
  (`"<screen id>/<widget id or path>": {fg, bg, weight, id, contrast, layout, interactive, scrolls, skip, decor}`) is the only way to give what the engine cannot
  (a text over an image). A text on anything but a flat `Solid` background is left out and counted (`exporter.background_unknown`),
  a text whose markup has any text tag other than `{i}`, `{u}` and `{s}` (a colour or size tag, `{=style}`, a hyperlink, ruby, a custom tag)
  is left out and counted (`exporter.element_unresolved`, reason `tagged_text`) unless `fg` is declared and the markup holds colour tags only (`{color}`, `{alpha}`); a tag that can change the size or weight (`{size}`, `{b}`, `{font}`, `{plain}`, `{=style}`, a custom tag) leaves it out whatever `fg` says; `{{` is a literal brace. No pixel is read. Anything left out is said in the log; `ui_strict` refuses the whole file
  instead. A refusal or failure (a wrong table, `ui_strict`, the release guard, an internal error) ends the testcase with exit status 1.
  `ui_marks` accepts only the marks one of the two builders reads: contrast `contrast`, `fg`, `bg`, `weight`; layout `layout`, `interactive`, `scrolls`; both `id`, `skip`, `decor`. A `layout` mark that changes the kind the class table gives (a `button` mark on a `Text`, say) is not enough on its own: `interactive` must be declared too, or the node is left out and counted as unmarked (as in the Godot core).
  Both files are staged (written and size-checked as `.partial` files) before either is renamed, so a write that fails never leaves a final-named file. **Limit**: the two renames are not one atomic step. If the second rename fails the first file is removed again, and a removal that fails is said as `exporter.cleanup_failed` (the file is named, remove it by hand); a crash between the two renames can leave one file without its pair. A table class value `component` or `exempt` (`ui_classes` `contrast`) is honoured as given.
- **Layout stress is made at one size: the game's virtual size** (`DECISIONS.md` #58, `docs/exporters.md` EX-53). A resized real window
  is only scaled and letterboxed by the engine (measured, level 4 `window`): the screen is always laid out at
  `config.screen_width` by `config.screen_height`, so `render` at another size is a view the player never sees, and no resolution
  matrix is offered. The viewport of the layout is that size. To check another size, set other `config.screen_width` and
  `config.screen_height` at init and run the testcase again (a second file; level 4 `ui_size` runs 640 by 480). The class table has a
  `layout` column (`ui_classes`: `{"Class": {"contrast": "text", "layout": "button"}}`): `Button` is an interactive button, `Text` a
  text, `Image` and `Frame` images, `Viewport` a container; a window that clips is a container, other windows and boxes are structure.
  `ui_safe_area` (`{"left", "top", "right", "bottom"}`, pixels) gives the layout's safe area; nothing is guessed. The boxes are the
  engine's, rounded outward to whole pixels; the draw order is the document order (no `z`).
  - **A `Viewport` clips and scrolls, and its contents are left out**: below a viewport the engine hands crop pieces whose size is what
    is left of the viewport (measured: a one-line text read 200 by 60 in a 200 by 60 viewport), so those elements are counted and said
    as `exporter.element_unresolved` with the reason `scrolled`, never written with a wrong box.
  - The `Frame` or image a window draws behind its content (its `style.background`) is a layer, not an `image` element.
  - **No text overflow is reported** (Ren'Py wraps text and gives no truncation flag; the exporter never measures text), and the seam
    reads **one settled frame** (`renpy.pause(0.5, hard=True)` after the screen is shown): an animation that moves a box for longer is
    read where it stood.
- Not read: a Transform's rotation, a matrix colour, an ATL animation, the disabled state of a button, images with words baked in.
