# ShipCheck exporter for Ren'Py (base and core, E27)

Status: **base only**. The design is `docs/exporters.md` section 14 (approved, `DECISIONS.md` #57). This folder holds the pure-Python
core and its tests; the captures (E28), the manifest command and the screen export (E29), the fixture and the package (E30) come
next. Nothing here is a release asset yet.

Tested: Ren'Py **8.6.2** on **Linux x86_64**, headless, in Docker. Windows, macOS, a real GPU or audio device and other Ren'Py
versions are not tested.

## What is here

| Path | What |
| --- | --- |
| `shipcheck/` | the folder that will be unzipped into a project's `game/` |
| `shipcheck/core/` | the engine-free core: model, validators and canonical writers of the seven formats, sink, SHA-256, messages, the manifest walk. No `renpy` import, no wall clock, no network, no process, no thread, no float |
| `shipcheck/seam.rpy` | the empty seam: it only names the core |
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
