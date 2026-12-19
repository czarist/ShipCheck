# ShipCheck exporters

Engine exporters that write the seven ShipCheck input files from inside the engine (`docs/exporters.md`, approved 0.1.1). This folder is the **exporters lane** (`AGENTS.md`, `DECISIONS.md` #51 to #54). Task E1 is the base: the engine-free Godot core and its tests. The Godot editor plugin, the runtime capture and Unity come in later E tasks. Nothing here is installed in a game yet.

## Layout

```text
exporters/
  Makefile                         test, unit, version, licenses, build
  docker-compose.exporters.yml     services exporters-godot and exporters-version (project shipcheck)
  conformance/                     engine-free vectors, shared by every engine
    vectors.json                   index: expected document, model, pin, compare (bytes or parsed)
    <format>/*.expected.json       the samples of each format's section 8.2, byte for byte
    <format>/*.model.json          the model that the canonical writer turns into that document
    <format>/invalid.json          models the validator must refuse, with their problems
  godot/
    Dockerfile                     Godot 4.8-stable headless, pinned by SHA-256 and SHA-512
    project.godot                  the test project (not shipped)
    addons/shipcheck/core/         the engine-free core: the shipped GDScript
    tests/                         runner, unit tests, coverage counter, helpers (not shipped)
    tools/                         run-tests.sh, set-version.sh
```

## Commands

Everything runs in Docker (Compose project `shipcheck`, no network, read-only mounts). Nothing is installed on the host.

| Command | What it does |
| --- | --- |
| `make -C exporters build` | Builds the image `shipcheck-exporters-godot:4.8-stable` once. `test` builds it on first use. |
| `make -C exporters test` | Runs the unit tests, then runs the same tests again on an instrumented copy of the core and applies the coverage gate. Exit 0 only when both pass. |
| `make -C exporters unit` | Runs the unit tests only (about 15 s once the image exists). |
| `make -C exporters version SHIPCHECK_VERSION=0.6.0.0` | Writes the version into `godot/addons/shipcheck/core/version.gd`. It refuses a value that is not `MAJOR.MINOR.PATCH.BUILD`. The root `make version` passes the variable. |
| `make -C exporters licenses` | Prints the shipped dependency inventory in the `DECISIONS.md` #24 format: only the header `# shipcheck-inventory v1`, because the lane ships no third-party code. It runs no container. |

The root `Makefile` does not call this lane until X19 adds it to `LANES`.

The runner exits with 0 when every test passes, 1 when a test fails, 2 when the runner itself broke and 3 when the coverage gate failed. To run one file only: `docker compose -p shipcheck -f exporters/docker-compose.exporters.yml run --rm -T exporters-godot unit --filter test_sink.gd`.

## The core

Every core file is `extends RefCounted` with static functions. It has no `class_name`: files load each other with `preload`. It does not depend on the editor, a scene or a node, so a game, the editor plugin and the tests can all use it.

| File | Role |
| --- | --- |
| `formats/<format>.gd` | One per format. `validate(model)` checks every member, type and limit of the format document. `write(model)` gives the canonical bytes, in the section 8.2 layout. |
| `formats.gd` | Maps the seven ids (`manifest`, `input_sequence`, `performance_budget`, `audio_cues`, `ui_contrast`, `layout_stress`, `session_stability`) to their scripts and file suffixes. |
| `exporter.gd` | `encode(id, model)` validates, then writes. `write(id, model, folder, stem)` also saves the file. `signature()` gives the `x-exporter` label `shipcheck-godot <VERSION>`. |
| `sink.gd` | Writes `<name>.partial` in the destination folder, checks its size, then renames it. A series gets `<stem>-001<suffix>` to `-999`, taking the first free counter. The manifest has a fixed name and is refused when that name is taken. `inside(root, relative)` refuses any destination outside the folder the developer chose. A stale `<name>.partial` left by a crash blocks that final name: a series skips to the next counter, and the manifest is refused with `exporter.file_exists`. The developer deletes the `.partial` file by hand. |
| `check.gd`, `problems.gd`, `text.gd` | Shared checks, the bounded problem list, and the writer pieces (ints written from text, never through a float or a locale). |
| `model.gd`, `hash.gd` | Reads JSON into a model, turning integral floats of at most 2^53 - 1 into ints. Computes SHA-256 of a file in chunks. |
| `messages.gd` | The English text of every code (`DECISIONS.md` #53). |

A **model** is plain data: Dictionaries with the format's member names, Arrays, Strings, ints and bools. It holds no `format` or `formatVersion`, because the writer adds them. An optional member that the model holds is written, `false` included. An empty optional object (`log`, `export`, `session`, ...) is not written. The `x-exporter` label is written only when the model carries it, right after `formatVersion`. The core never adds it on its own; the later E tasks set it in the model from `exporter.gd` `signature()`. Input-sequence `v` values are ints that count millionths. The writer prints them as the shortest decimal (`-0.123456`, `0.005`, `1`). Colours are written in lower case.

### Problem codes

Every problem is a Dictionary with a stable `code` and its parameters. The text comes from `messages.gd`.

| Code | Parameters | When |
| --- | --- | --- |
| `exporter.model_invalid` | `problem`, `pointer` | A validator problem. `problem` is the format's own name (`wrong_type`, `missing_member`, `unknown_member`, `invalid_value`, `too_many_items`, `duplicate_name`, `duplicate_path`, `invalid_path`, `invalid_reference`, `time_order`, `too_deep`, `unsupported_version`, `too_large`). `pointer` is RFC 6901, at most 128 characters. The list holds at most 20 problems, then one `more_problems` with pointer `""`. |
| `exporter.format_unknown` | `format` | The id is not one of the seven. |
| `exporter.file_too_large` | `size`, `limit` | The bytes are over 8 MiB. Nothing is written. |
| `exporter.name_invalid` | `stem`, `suffix` | The stem is not `[A-Za-z0-9_-]{1,64}`, or the suffix is not a format suffix. |
| `exporter.destination_refused` | `destination` | An absolute path, a drive letter, a backslash, or an empty, `.` or `..` segment. |
| `exporter.destination_missing` | `folder` | The folder is not absolute or does not exist. |
| `exporter.names_exhausted` | `first`, `last` | Counters 001 to 999 are all taken. |
| `exporter.file_exists` | `name` | The manifest name is taken. It is never overwritten. |
| `exporter.write_failed` | `name`, `step`, `error` | Open, write, size check, a file that appeared, or the rename failed. The temporary file is removed. |

## Conformance vectors

`conformance/` is the same for every engine (`docs/exporters.md` 4.4). The vectors were made like this:

- **Expected files.** Copied from the output of `infra/scripts/samples.py generate`, which writes the section 8.2 samples. The test pins each of the 13 module files to the size and SHA-256 printed in its format document, read from `docs/` at test time. It also pins the manifest's `starfall` sample, which is compared as parsed content (`docs/manifest.md` 8.2 prints no hash of itself).
- **Models.** Made by `godot/tests/tools/make_models.gd` from the expected documents. A test checks that each model still equals its document.
- **Invalid models.** 395 models in all (`invalid.json`, one file per format), each with the problems it must report. A few must be accepted: the exact limits and the edge shapes.

An invalid case is a base model plus ordered operations:

| Operation | Effect |
| --- | --- |
| `["set", pointer, value]` | Sets a member or an item. The index equal to the length appends. Pointer `""` replaces the model. |
| `["remove", pointer]` | Removes a member or an item. |
| `["fill", pointer, count, item, vary]` | The array becomes `count` copies of `item`. `vary` is a list of `[key, step]`. An int step adds `step * i`. `"suffix"` appends `i`. `"previous"` appends `i - 1` and removes the key from copy 0. Key `""` is the item itself. |

`expect` is a list of `[problem, pointer]`, or `{count, first, last}` for the 20-problem cap. `"model"` replaces the base, for a model that is not an object.

Some limits are too large or too exact to write in JSON, so `tests/unit/test_formats.gd` checks them instead:

- the 1024 code points of a manifest path with its prefix;
- the 500000 references of a manifest;
- the 10000 elements of a layout export;
- an 8 MiB document.

## Coverage

`DECISIONS.md` #52 and `docs/exporters.md` EX-6 apply. No GDScript coverage tool is used. The one found, `godot-code-coverage` (MIT), is a GUT addon: it would add a test framework and has not been proved on 4.8. So the runner counts lines itself (EX-6 (b)):

- `tests/counting/instrument.gd` copies each file of `addons/shipcheck/core/` into the container's work copy. It inserts `__SCC.h(file, line)` before every statement of a function body and writes a map of the counted lines and methods. The repository is never changed.
- A **statement** is a line inside a `func` that starts at bracket depth 0 and is not:
  - a comment or a blank line,
  - an annotation,
  - `elif` or `else`.

  Lines inside brackets or after a `\` belong to the statement above them.
- The instrumenter refuses a source it cannot measure exactly:
  - indentation that has a space (tabs only),
  - line 1 other than `extends RefCounted`,
  - a one-line `func`,
  - a signature over several lines,
  - an inner `class`,
  - `match`,
  - `"""` strings,
  - a string that does not end on its line.

  These rules are tested in `tests/unit/test_instrument.gd`.
- The gate measures three numbers, and each must be at least 80%:

  | Measure | What counts |
  | --- | --- |
  | Lines | Executed statements over all statements. |
  | Methods | Methods with at least one executed line. |
  | Classes | One class per script. A script counts when at least one method ran and at least 80% of its methods ran every line. |

  A script with no method is left out.

The latest local run measured 99.80% of lines (999 of 1001), 100% of methods (102 of 102) and 93.75% of classes (15 of 16). The two lines never run are in `sink.gd`: the size-mismatch branch of `commit` and the branch of `_length` for a temporary file that cannot be read back. Both need a failing disk to trigger.

Measured: `addons/shipcheck/core/**`, which is the shipped engine-free code. Not measured: `tests/**` and `tools/**`. The editor and runtime glue that later E tasks add is outside the gate (EX-6). It will be covered by the fixture project and the round trip, with the number reported.

## Facts checked on Godot 4.8 (headless)

- `JSON` returns every number as a float. A NUL inside a JSON string is replaced with U+FFFD, so a model read from JSON cannot hold U+0000.
- `DirAccess.rename_absolute` replaces an existing file. So the sink checks that the final name is free just before the rename. A second writer that creates the same name in between would be replaced. The exporters are the only writers of their own folder.
- `FileAccess.open` on a folder that cannot be written returns null with an error code and logs nothing.
- A runtime error stops only the failing function. The runner counts engine errors through a `Logger` (`OS.add_logger`) and fails the test that caused them. It works in `_process`, because an error inside `_initialize` left the process running.
- The headless binary prints `libfontconfig.so.1: cannot open shared object file` at start. This is harmless: no font is rendered.

## What is not proved here

- **No engine integration yet.** This task adds no editor plugin, no scene reader, no runtime capture and no Unity Core. It also does not check that the manifest's `references` exist in the build (that belongs to the scene reader, E3).
- **No real backend round trip.** The vectors prove the bytes and the limits of each format document. A round trip through the real backend is X20/X21.
- **The network scan reads names only.** `tests/unit/test_security.gd` scans the shipped source for network and process APIs, URLs and secret-like assignments. It proves nothing about the engine itself.
- **CI does not run this lane yet.** That is X19. The image runs as uid 1000 with read-only mounts and copies the project to `/tmp`, so a runner whose checkout belongs to uid 1001 should work, but this has not been checked on GitHub.
