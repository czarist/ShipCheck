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
2. **Level 2** (`exporters-renpy-sdk`): the same checks on the interpreter inside the SDK, whose standard library has no `unittest`.
3. **Level 3**: `lint` and `compile` of an empty project that holds the plugin folder; a planted syntax error and a planted import
   error in the seam must fail them.

## Limits

The core does not read JSON (the tests' own strict reader does), measures no text and decodes no image. The seam does nothing yet.
