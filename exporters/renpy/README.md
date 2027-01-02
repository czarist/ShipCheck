# ShipCheck exporter for Ren'Py

**Ren'Py 8.6.2 tested in CI on Linux x86_64 (headless); Windows, macOS, a real GPU or audio device and other versions not tested.**

Writes the input files that the ShipCheck analyzers read, from a Ren'Py visual novel: the build manifest (Build Integrity), the audio
cue log (Audio Cues), the session stability series (Session Stability) and the screen exports of UI Contrast and Layout Stress. It is
a folder of Python and `.rpy` files that you unzip into your project's `game/`. MIT licence, no network, no telemetry, no third-party
code, no file of the Ren'Py engine inside. Design: `docs/exporters.md` section 14 (`DECISIONS.md` #57 and #58).

Not fed from a visual novel, by design: Performance Budget (the cadence of redraws is not a frame cost) and Input Sequence (no
gamepad axes, and no `applied` value without per-game wiring). The core still writes both formats.

## Install

1. Unzip `shipcheck-renpy-<version>.zip` into your project's `game/` folder, so that `game/shipcheck/__init__.py` exists.
2. Set what you need in an `init python` block of your own (a plain module, because Ren'Py locks `config` after init):

```python
init python:
    try:
        import shipcheck.settings as shipcheck_settings
    except ImportError:
        shipcheck_settings = None  # a built game has no plugin (see below)
    if shipcheck_settings is not None:
        shipcheck_settings.out_dir = "/absolute/folder/for/the/files"
```

**Guard every line of your own that names `shipcheck`.** The default distribution does not contain the plugin, so an unguarded
`import shipcheck.settings` (or a call such as `shipcheck.start()`) in your game's init or script makes the built game fail at start with an
`ImportError` or a `NameError`. Wrap the import as above and test `shipcheck_settings is not None`
before any call. The fixture does the same (`fixture-project/game/shipcheck_fixture.rpy`), and level 5 launches its default distribution
to prove it starts and ends cleanly.

Nothing starts by itself: a capture starts only by a call, by the command `shipcheck_capture`, or by `auto_start` in a developer build.
Every file is written into a folder you choose, never into `game/`, and never over a file that exists (`exporter.file_exists`).

The plugin removes itself from distributions with `build.classify("game/shipcheck/**", None)` in `seam.rpy`: a built game does not
contain it unless you delete that line. Even then a capture in a built game needs `shipcheck_settings.release_capture = True` set
explicitly (`exporter.release_blocked` otherwise).

## Runtime captures: audio cues and session stability

A capture keeps its own copy of the settings tables (cues, visuals, files, prefixes, counters) as they were at start, so changing them during a capture changes nothing until the next start. Do not change a table from another thread while the start call runs: that is not protected, and the start can fail.

- Start: `shipcheck.start()` from game code, `renpy.sh <project> shipcheck_capture --out <absolute folder> --kinds audio,stability`
  (a wrong argument starts nothing, `exporter.switch_invalid`; on success the game starts normally), or
  `shipcheck_settings.auto_start` in a developer build. No capture starts when `config.developer` is false unless
  `release_capture` is set (`exporter.release_blocked`); with no folder in a non-developer build nothing is written
  (`exporter.out_missing`).
- Settings: the cue catalogue (`cues`, `role` is mandatory), the visual ids (`visuals`), the table of sound file names (`files`, exact)
  and prefixes (`prefixes`) to cue ids, and the stability counters (`counters`: `memory_resident`, Linux only, `object_count`, and
  counters you feed with `shipcheck.counter(id, value)` or declare with a `callable`). `interval_ms`, `name`, `build`, `session` and
  `max_segments` are the other members; each is described in `shipcheck/settings.py`.
- Calls: `shipcheck.cue(id, direction)`, `shipcheck.visual(id, direction)` (a sector 1 to 8 from `shipcheck.sector(degrees)`, or 0),
  `shipcheck.counter(id, value)`, `shipcheck.stop()`.
- Limits: a sound file is reported when the engine opens it, not when it is audible, and a looped file once per repeat, **one repeat
  ahead and twice at its first play**: the engine queues the next repeat while the first one plays (a second row 20 to 50 ms after the
  first, measured on Linux and on Windows), so a looped file's rows are one more than its repeats and each later row stands for the repeat
  after the one that is starting (`docs/exporters.md` 14.11 item 6); a reload
  (Shift+R) finalises the running session, and with `auto_start` a new one begins, otherwise the game must call `shipcheck.start()`
  again; the sampler runs only while an interaction runs.

## Build manifest

After `launcher distribute <project> --package pc --format directory --destination <dir>`, run
`renpy.sh <project> shipcheck_manifest --folder <the folder it made>` (absolute, no `..`, never under the project's `game/`). It walks
and hashes the folder and writes `shipcheck.manifest.json` into it, saying one log line (`exporter.manifest_written`: the file, the folder
and the counts); a second run refuses (`exporter.file_exists`), a folder in `game/` is refused (`exporter.destination_in_game`) and the
exit status is 1 on any refusal. The rules, `list`, `ignore`, `references` and the build labels are `shipcheck_settings.manifest` (the members of
`core/build/builder.py` but `root`). The command only reads bytes: it never runs the build.

## UI exports: contrast and layout stress

`renpy.sh <project> test shipcheck_export_ui` under a display (Xvfb on a server). It shows each screen of
`shipcheck_settings.ui_screens` (`{"id", "screen", "args", "kwargs", "set", "backdrop"}`), renders it at the game's **virtual size**
(`config.screen_width` by `config.screen_height`), walks the render and writes `<stem>-001.ui-contrast.json` and
`<stem>-001.layout-stress.json` (both or neither; the next number of each series on a later run) into `out_dir`. The class table is data
(`ui_classes`, the most specific class first); `ui_marks` (`"<screen id>/<widget id or path>": {fg, bg, weight, id, contrast, layout,
interactive, scrolls, skip, decor}`) is the only way to give what the engine cannot (a text over an image). No pixel is read.

- A text on anything but a flat `Solid` background is left out and counted (`exporter.background_unknown`); a text with any text tag other than
  `{i}`, `{u}` and `{s}` is left out (`exporter.element_unresolved`, reason `tagged_text`) unless `fg` is declared and the markup holds colour
  tags only. Anything left out is said in the log; `ui_strict` refuses the whole file instead. A refusal or failure ends the testcase
  with exit status 1.
- **Each screen has a time limit**, `shipcheck_settings.ui_screen_timeout` (1 to 100 seconds, default 20): once for showing and
  reading it, and again for hiding it. A screen that keeps an
  interaction of its own open (the game menu, a new context; in the screen or in its `on "show"` or `on "hide"`) is stopped, named (`exporter.screen_timeout`), and the screens after it are
  still handled. A screen whose Python never returns (a loop) **cannot be stopped**: the log says `exporter.screen_stuck` with its name,
  and the run has to be ended from outside, so give your CI job a timeout. The same holds for a screen that catches everything (a bare
  `except:`) or blocks again in a `finally`. A screen that raises while it is shown or hidden, or starts a second interaction, is
  `exporter.screen_failed`; an error while it is read afterwards is `exporter.internal_error`, with no screen named.
  Any of these after the limit has passed is `exporter.screen_timeout`. A screen
  that jumps away or quits ends the export with `exporter.screen_left`; **a quit or a script reload keeps its own exit status, which can be 0**, so let CI
  start from an empty output folder and check that both files exist (files of an earlier run are never overwritten and would pass the check), or read the log for `exporter.screen_left`. In every case no file is written. The testcase's own 120 s cover all the screens together.
- **Layout stress is made at one size: the game's virtual size.** The engine only scales and letterboxes a resized window, so no
  resolution matrix is offered (measured, `DECISIONS.md` #58). To check another size, set other `config.screen_width` and
  `config.screen_height` at init and run the testcase again. `ui_safe_area` gives the safe area; nothing is guessed.
- **The two files are not published as one atomic step.** Both are staged (written and size-checked as `.partial` files) before either is
  renamed, so a failed write never leaves a final-named file. The two renames themselves are not atomic: if the second fails, the first
  file is removed again, and a removal that fails is said as `exporter.cleanup_failed` (the file is named). A crash between the two renames
  can leave one file without its pair. After any of those, look in the output folder and remove a leftover `.partial` file or a file without
  its pair by hand.
- **Element ids.** A node's **path** is the classes and positions down from the screen (`MultiBox.0/Window.1/.../Text.1`); it is the key
  of `ui_marks` (`ui_marks["<screen>/<path>"]`) and the name in every message. The **id** written in the files is the screen-language
  `id` or the mark `id` when there is one; otherwise it is derived from the path **without the structure-only segments** (`MultiBox`,
  `Window`, `Side`, `Viewport`, `Fixed`, `Grid`), after the nearest id above it: `Text.4` for a text in a vbox in a frame, `panel/Text.0`
  below a box whose `id` is `panel`. The number counts the nodes under the same kept ancestor in tree order, so two texts in two boxes
  never share one. The ids are the same on every run of the same game, but adding a node above another renumbers the ones after it: give
  an `id` to every element you want to follow from one build to the next. An id is never shortened: over 64 characters the whole export
  is refused with `exporter.id_too_long`, and two elements of one screen with the same id (for example a screen-language `id` equal to a
  derived one) are refused with `exporter.id_collision`, naming both paths; nothing is written. The default template's `preferences`
  screen (texts in a `Viewport`) exports with no mark. A `skip` mark, keyed by the full path, still leaves a node and everything below
  it out (`ui_marks["preferences/<path of the Viewport>"] = {"skip": True}`). The template's modal `confirm` screen is exported as any
  other (give its arguments in `args`: `["Are you sure?", None, None]`).
- A `Viewport` clips and scrolls and its contents are left out of the **layout** (`exporter.element_unresolved`, reason `scrolled`; the contrast file still judges their texts); no text overflow is
  reported (Ren'Py wraps text and gives no truncation flag); the seam reads one settled frame, so an animation that moves a box for longer
  is read where it stood. Not read: a rotation, a matrix colour, an ATL animation, the disabled state of a button, images with words baked in.

## What is tested, and what is not

Tested in Docker, headless, Ren'Py **8.6.2** on **Linux x86_64**: the pure-Python core (conformance vectors of the seven formats, 384
invalid cases, limits, memory), the same core on the engine's own Python, `lint` and `compile`, the seam in the real engine (audio
callback, sampler, commands, UI walk, a real `launcher distribute`), and a **fixture game** (below).

**Not tested, and not claimed:** Windows and macOS (the SDK holds their interpreters, nothing here runs them), a real GPU renderer, a
real audio device, real gamepads, a game's own screens beyond the fixture, Ren'Py 8.0 to 8.5, 7.x, the web build, Android and iOS. The
manual checks that only a person can run are `docs/manual-tests.md` section 4. The licence reading of `docs/exporters.md` 14.8 (a separate
MIT plugin that imports `renpy` inside your game and ships no Ren'Py file) is the author's, not legal advice.

## The fixture

`fixture-project/` is a small visual novel with intentional defects, written by this lane (no Ren'Py asset: flat `Solid` fills, text only,
and one silent sound written at run time). `make -C exporters fixture-renpy` runs it in the real engine and writes
`exporters/dist/fixture-renpy/`: one folder per module the seam feeds (`build_integrity`, `session_stability`, `audio_cues`,
`ui_contrast`, `layout_stress`) and `expectations.json`. The sessions are scripted with a synthetic clock, so the bytes are the same on
every run; the audio session sends two cues through the engine's real audio callback. The non-UI files equal the section 8.2 samples byte
for byte (but the signature line and the engine label) and the non-UI expectations are the Godot 4.8 fixture's, entry for entry; the UI
expectations are the fixture's own and `confirmed` (worked by hand, then confirmed figure by figure against the real backend by the round trip of X28).
A green round trip over it proves that the exporter and the backend agree through the real engine; it proves nothing about another game.

## Package

`make -C exporters package-renpy` writes `exporters/dist/shipcheck-renpy-<version>.zip`: the folder `shipcheck/` (`__init__.py`, `core/`,
the seam files, `LICENSE` and this `README.md`), deterministic (the same tree gives the same bytes). No test, tool, fixture or Ren'Py file
is in it; a content test lists it.

## For contributors

Everything runs in Docker (nothing is installed on the host). `shipcheck/core/` is pure Python (no `renpy` import, no wall clock, no
network, no process, no thread, no float) and is the only part under the 80% coverage gate of lines, methods and classes; the rest of
`shipcheck/` is the seam (`seam.rpy`, `wire.py`, `runtime.py`, `ui.rpy`, `ui.py`, `uiwalk.py`, `engine.py`, `manifest_command.py`).

```text
make -C exporters build              builds every test image once, the two of this folder included
make -C exporters unit-renpy         level 1, no coverage
make -C exporters test-renpy         levels 1 to 5, coverage, the gate and the fixture
make -C exporters fixture-renpy      dist/fixture-renpy/
make -C exporters package-renpy      dist/shipcheck-renpy-<version>.zip
```

1. **Level 1** (`exporters-renpy`, CPython 3.12.8): conformance vectors, walk and sink tests, parity of messages, limits and public names
   with the other trees, the source scans, the content test of the package, then `coverage` and the gate of `tools/gate.py`.
2. **Level 2** (`exporters-renpy-sdk`): the shared core and conformance checks (the `check_*` functions) and the source scans, on the interpreter inside the SDK, whose standard library has no `unittest`. The parity, version-script and gate tests run at level 1 only.
3. **Level 3**: `lint` and `compile` of an empty project that holds the plugin; planted syntax and import errors must fail them.
4. **Level 4**: the seam in the real engine under Xvfb with the software renderer and the dummy audio driver (`tools/run-engine-tests.sh`),
   then the fixture twice (the same bytes, checks shown red on planted defects: `tools/fixture.sh`, `tools/fixture_check.py`).
5. **Level 5**: `launcher distribute` of the fixture, the manifest command over the built package with an independent SHA-256 walk, the
   plugin absent from the default distribution, and the release guard run from a built package that holds the plugin
   (`tools/fixture-level5.sh`, `tools/level5_check.py`).
