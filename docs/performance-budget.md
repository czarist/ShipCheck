# Performance capture format and the Performance Budget module

| | |
| --- | --- |
| Version | **0.1.2** (format version **1**) |
| Status | **approved**, 2026-12-17, by the owner (`DECISIONS.md`); implemented by B14 (P1) and B15 (P2, P3; the numbers of section 8 were confirmed by the reference implementation, 0.1.2). Was: draft of B13 (stage 1: no code before approval, as for B7 and B10). The sample numbers of section 8 were worked out by hand from the generator of 8.2 and are confirmed by the implementation (0.1.2). |
| Owner | backend lane (B13) |
| Consumers | backend (the implementing tasks of section 11), the sample captures of the infra lane, the Performance Budget UI of the frontend lane (charts), the AI summary |
| Module | id `performance_budget`, version `0.1.0`, `moduleApi` `0.1` (`docs/module-interface.md` 0.1.6) |
| Related | `docs/input-sequence.md` (the model of this document; its strict reader, discovery, result channel and AI summary are reused, not redefined), `docs/module-interface.md`, `docs/api.md` ("Findings", "Param naming rules", the module result endpoint, the AI report operations), `docs/i18n.md`, `docs/modules.md` (candidate 3), `docs/manifest.md` (3.1, the parse profile), `SECURITY.md` ("Analyzed inputs", "AI"), `DECISIONS.md` #9, #10, #36, #41, #42, #49 |

"Must", "never" and "may" are normative. Only the backend lane edits this file. A change after approval bumps the version, and the coordinator opens follow-up tasks for the consumers.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-17 | First draft: the capture format and its discovery, the budget (carried by the capture), the five rules and the structure findings, the result document, the AI summary, the generated sample pair, the decisions for the owner and the proposed delivery. |
| 0.1.1 | 2026-12-17 | Patch (B14, no change of meaning): the wrapped sample is `perf-wrapped.zip` (8.5; `racer-wrapped.zip` is the Input Sequence sample); the `{H}` row of 8.6 lists the two findings in the order they are stored (`/frames`, `/scenes`, sorted by params as JSON, 2.9). |
| 0.1.2 | 2026-12-17 | Patch (B15, no change of meaning; the implementation confirmed every number of 8.3 and 8.4): 8.2 gives the exact layout of the generated files and their sizes and SHA-256 (written by the reference implementation and byte-identical to the files of the infra generator, X14); the computed worst case of 5.2 is **56888 bytes** (margin 8648 bytes, 13.2 percent), not 56585, with the 1670 values and the 8 levels that the test now asserts (the same figure in PB-11); the text key of the labels of `captureProblem` is `values.capture_problem.<value>` (the frontend builds `values.<snake_case param>.<value>`), not `values.captureProblem.*` as `docs/api.md` said (5.1, PB-12); section 6 states how the module orders the scenes of the facts (most findings first, ties in the order of the document), that the labels of `input` are cut at 60 code points and that `spikes` is always listed. |

## 1. What this is, and where the captures are

A **performance capture** is a file written by a game (or by a test harness that plays it) from the engine's own profiler counters during a play session: for every frame, how long it took, and optionally how many draw calls it issued and how much memory the game held, plus **scene markers** that say which scene was running. It may carry the **budget** the developer wants to hold each scene to ("BossArena: at least 45 FPS, never below that for more than 2 seconds"). The **Performance Budget module** (`performance_budget`) reads such captures from the input of a run and reports, per scene, where the budget was broken: the first frame and the time, how long, how bad.

It is candidate 3 of `docs/modules.md` ("Per-Scene Performance Budget Enforcer"). It answers "the game runs at 60 FPS on my machine, but the boss scene drops to 25 FPS and I only find out late", from data that any engine can export with a small script (Godot, Unity and Unreal all expose frame time, draw calls and memory; 8.7 lists where, as guidance). The capture is the **data of a play session**, not a build: the module needs no engine knowledge and works on every engine and on `generic` (`DECISIONS.md` #10). There is no engine adapter, no capability and no import of a profiler's own file (Unity's profiler recording, Unreal Insights traces, Godot's debugger dumps): the producer writes this format (PB-13).

**What it does not do.**

- It does not execute, load or modify anything of the input, does not run the game and does not replay a session (`DECISIONS.md` #49). It reads numbers.
- It does not profile. It cannot say whether a slow frame was CPU or GPU, which system was responsible, or why. It reports **where** and **how long**; the optional AI summary (section 6) offers hypotheses, labelled as such.
- It does not authenticate a capture. It judges what the **capture says**, on the hardware and build the producer used (the optional `hardware` label is shown, never used by a rule). A development build with profiling overhead is slower than a release build; findings say "the capture shows".
- It does not compare captures with each other and keeps no history (the "historical comparisons" of `docs/modules.md` are a later feature, PB-11). Two sessions are two captures in one run, read side by side by the UI.
- It does not need AI. Every finding, severity and number is a rule. "Not enough data" is a `null` statistic, never a finding.

### 1.1 Where the captures are

A capture is a file **inside the input** (the folder, or the zip) whose **last path segment ends with `.perf-capture.json`** and has a non-empty stem (`playtest1.perf-capture.json`; `.perf-capture.json` alone is not a candidate). The match is case-sensitive. A path with a segment `__MACOSX`, or whose last segment starts with `._`, is not a candidate. A capture may be at **any depth**; no wrapper-folder rule applies.

**Discovery (rule PB1)** is exactly rule IS1 of `docs/input-sequence.md` section 2 with the suffix changed: the candidates are the entries of `InputFiles.entries()` and of `InputFiles.skippedEntries()` that match the name rule (a skipped entry's name is normalised as `docs/manifest.md` 2 does, a name that could not be a `location.path` matches nothing, two spellings of one path count once), the scan is linear in the number of entries, and:

| Candidates | Result |
| --- | --- |
| none | The module does not apply (1.2). The row is `skipped`, nothing is emitted, there is no result document. |
| one to six | Each is read and judged (sections 2 to 4), in the ordinal order of the path. |
| more than six | The first six are judged; one finding `performance_budget.captures_not_analyzed` (`medium`) says how many there were (`maxCaptures` 6, `capturesTotal`). |
| a candidate that is only a skipped entry | `performance_budget.capture_invalid` with `captureProblem` `unreadable` and `capturePointer` `""` (state `invalid`). It counts among the six. |
| an inventory candidate whose **read fails** | The same finding (`unreadable`): an `IOException`, a size that differs from the inventory's, or any exception except the cancellation of the run. Only that capture is lost; the others are judged and the result document is written. |

Six captures per run keep the result document inside the 64 KiB of the result channel (5.2) and the work inside the module's time budget. A long session that does not fit one capture (2.8) is written as several captures, one per stretch of play.

**Relation to other modules.** None (`docs/module-interface.md`, M6): `build_integrity` sees a capture as an ordinary file (an `unexpected_file` when the manifest asks for unexpected files and does not list it), and a capture is never a manifest candidate. A capture and a recording of `input_sequence` may be in the same input; each module finds its own files.

### 1.2 When the module runs

`appliesTo` is true when the input is a `folder` or a `zip` and **at least one candidate exists**. Otherwise the row is `skipped` and nothing is emitted: a run on a build with no capture gets no Performance Budget finding at all, as for `input_sequence`. The optional `moduleIds` member of the run request (`docs/api.md`, `POST /projects/{projectId}/runs`, REST 0.4.0) already lets a user run `["performance_budget"]` alone, so a folder of captures need not be noisy with `build_integrity.manifest_missing`. **No change to that member or to any existing contract is needed** (section 10, PB-12). A module that is named and finds no capture keeps its `skipped` row, as IS-2 settled.

`selfCheck` (start-up) parses a constant two-frame capture with `SafeJson`, runs the integer percentile, the window rule and the exact big-number rate on constants, and compares the results with constants; a failure makes the module `unavailable`, explained in the local log. It reads nothing outside the program.

## 2. The capture format

### 2.1 The JSON profile

A capture is one JSON document, [RFC 8259](https://www.rfc-editor.org/rfc/rfc8259), read with **the strict profile of `docs/manifest.md` 3.1, unchanged** and with the reader that `docs/input-sequence.md` 3.1 and 3.8 use (`SafeJson` of `io.shipcheck.backend.module.parse`): UTF-8 decoded by a decoder that reports what it cannot decode (one leading byte order mark skipped; UTF-16/UTF-32 marks, NUL bytes, invalid sequences and escaped lone surrogates are `encoding`), exactly JSON syntax (`syntax`, with `location.line`; an empty document is `syntax` on line 1; a top-level value that is not an object is `wrong_type`), 1-based line numbers, duplicate member names refused at every level (`duplicate_key`), strings counted in code points (more than 1024 is `too_long`; a control character is `invalid_value`) and numbers delivered as **text**, never converted before they are checked. No second parser exists.

**Every number of a capture is an integer.** Unlike a recording of `input_sequence`, a capture needs no decimals (time in microseconds, memory in bytes, counts, FPS as whole numbers), so the decimal reader is not used:

| Where | Grammar (checked on the text, then converted exactly; anything else is `invalid_value`, a non-number is `wrong_type`) |
| --- | --- |
| every number | A non-negative integer written as digits: no sign, fraction, exponent or leading zero, at most 16 characters, at most 2^53 - 1. A negative number, `1.0` and `1e3` are `invalid_value`. |
| inside an `x-` member | Skipped unread (up to 1000 characters; longer is `too_long`). |

### 2.2 Top level

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `format` | string | yes | Exactly `shipcheck.perf-capture`. Else `invalid_value` (missing: `missing_member`). |
| `formatVersion` | integer | yes | Exactly `1`. Another non-negative integer is `unsupported_version`; a non-integer is `wrong_type`; missing is `missing_member`. |
| `capture` | object | no | Labels, 2.3. |
| `scenes` | array of strings | yes | The scene ids, 2.4. 1 to 32 (`invalid_value` if empty, `too_many_items` over 32). |
| `metrics` | array of strings | no | The optional columns of a frame row, 2.5. Default `[]`. |
| `budget` | object | no | The budget, section 3. Without it every scene gets the defaults of 3.3. |
| `markers` | array of rows | yes, unless `scenes` has exactly one entry | Which scene is running, 2.4. |
| `frames` | array of rows | yes | The frames, 2.6. May be empty. |
| `x-...` | any | no | Ignored at every level of an object, for a producer's own notes. It still counts for the limits and for the duplicate-name rule. |

Any other member is `unknown_member`. **`format` and `formatVersion` are checked first**, as in `input_sequence`: a wrong or missing one is that one finding and the read ends.

### 2.3 `capture` (all members optional)

| Member | Type | Rule |
| --- | --- | --- |
| `name` | string | 1 to 120 code points. A label for the UI ("Boss fight, first try"). |
| `engine` | string | 1 to 120 code points. Free text (`godot 4.4`, `unity 6`). No rule uses it and the module has no list of engines. |
| `hardware` | string | 1 to 120 code points. Free text ("Steam Deck", "GTX 1060, Ryzen 5"). The UI shows it beside the numbers because a frame time means nothing without it. |

All three are plain, untrusted text. A string outside the length is `invalid_value`; any other member is `unknown_member`.

### 2.4 `scenes` and `markers`

A **scene id** is a string matching `^[a-z][a-z0-9_]{0,31}$`, unique in the capture (`duplicate_name`, pointer of the second one; any other string is `invalid_value`). Its **index** is its position in `scenes`, from 0, and is what a marker uses. The producer maps its own names (`Levels/BossArena.tscn`, `Scene_02`) to such an id; the module never guesses.

A **marker** is a row `[t, s]`: from time `t` (microseconds, an integer) the scene with index `s` is running, until the next marker. `s` out of range is `invalid_reference`. Markers never go backwards in time (`time_order`, pointer `/markers/3/0`); equal times are legal and the later marker wins. At most 10000 markers (`too_many_items`). `markers` may be missing or empty **only when `scenes` has exactly one entry**: then the whole capture is that scene (a producer that does not track scenes writes `"scenes": ["session"]` and no markers). With two or more scenes a missing `markers` is `missing_member` and an empty one is `invalid_value`.

**Which scene a frame belongs to.** The scene of the **last marker with `t_marker <= t_frame`** (the frame's start time). A frame that starts before the first marker is **unscoped**: it is counted (`unscopedFrames`, 5.1 and 5.2) and judged by no rule. A **visit** is a maximal run of consecutive frames governed by the same marker (by marker, not by scene: a second marker for the same scene, as when a boss fight restarts, starts a new visit). A scene may be visited many times; the statistics of a scene aggregate its visits (4.2).

### 2.5 `metrics`

`metrics` lists the optional columns that follow `t` and `ft` in **every** frame row, in order. Allowed members: `drawCalls` and `memoryBytes`, each at most once (`duplicate_name` for a repeat, `invalid_value` for another string, `too_many_items` is not reachable). Their order is free, because a row is read by position. A metric that the engine cannot give is left out of `metrics` for the whole capture; a row never holds a gap. A capture with neither metric has two-item rows and only the frame-time rules (4.3 to 4.4) apply to it.

| Metric | Meaning | Range |
| --- | --- | --- |
| `drawCalls` | Draw calls issued in that frame, a non-negative integer. | 0 to 100000000 |
| `memoryBytes` | Memory the game held at that frame, in bytes (the producer decides which counter, and says so in `capture.engine` or a `x-` note; the module compares a scene with itself). | 0 to 2^40 - 1 |

### 2.6 Frame rows

`frames` holds one row per frame, as an array of numbers: `[t, ft, ...metrics]`, so its length is exactly `2 + metrics.length` (another length is `invalid_value`, pointer: the row; a row that is not an array is `wrong_type`; an item that is not a number is `wrong_type`, pointer: the item).

| Item | Meaning | Range |
| --- | --- | --- |
| `t` | The start of the frame, in **microseconds**, on any monotonic clock (the producer's session clock: the module only uses differences). | 0 to 2^53 - 1 |
| `ft` | The frame time, in **microseconds**: how long the frame took, as the engine measured it (not derived from `t` by the module). | 1 to 60000000 (a frame longer than a minute is `invalid_value`) |
| the metrics | In the order of `metrics`. | 2.5 |

The unit is fixed so a capture needs no unit member and the same number never means two things. A producer that holds seconds or milliseconds as floating point rounds to integer microseconds when it writes (`round(delta * 1000000)`).

**Order.** `t` is **strictly increasing** along `frames`: a row whose `t` is not greater than the row before it is `time_order` (pointer `/frames/12/0`). Frames may overlap (a `t` smaller than the previous `t + ft`: engines measure `ft` and `t` separately) and may leave gaps (4.8, rule PB8); neither is a defect of the document. **A frame index** below is the position of the row in `frames` from 0, which is what a finding names ("frame 2652") and what a developer finds in their own export.

### 2.7 Normalisation

Done once, when the document is read; the rules see integers only (D5):

| What | Rule |
| --- | --- |
| Time | The **origin** is the smaller of the first frame's `t` and the first marker's `t`; every time in a finding or in the result is relative to it, in whole milliseconds, rounded half up (`(x + 500) / 1000`). A capture whose clock starts at 1000000 is the same as one that starts at 0. |
| Frame time and FPS | `ft` stays in microseconds. An FPS is always an integer, **the floor** of `n * 1000000 / sumFt` (4.3), never a float. A comparison with a budget never divides: a window is under `minFps` when `n * 1000000 < minFps * sumFt`. |
| Memory | Bytes. A budget in MiB is multiplied by 1048576 once. A rate per minute is computed with exact (arbitrary-precision) integers: `x * 60000000 / dt`, floor. |
| Scenes | By index inside the file, by id outside it. The order of a list in the result is the order of `scenes`, except where 5.2 says that scenes with findings come first. |

### 2.8 Limits

Constants of the module version for the parser (never dependent on memory, disk or time). A violation is `capture_invalid` with the `captureProblem` shown; a limit is a refusal, not a truncation.

| Limit | Value | `captureProblem` |
| --- | --- | --- |
| File size | **8 MiB** (8388608 bytes), as the manifest and the recordings. Checked from the inventory's `sizeBytes` before reading and again on the bytes read. | `too_large` |
| Nesting depth | 6 (the top-level object is 1, a frame row is 3, a budget entry is 4) | `too_deep` |
| Scenes, `budget.scenes` entries | 32 | `too_many_items` |
| Markers | 10000 | `too_many_items` |
| Frames | **250000** per capture (1500000 per run, six are judged) | `too_many_items` |
| Any string, any member name | 1024 code points | `too_long` |
| Reported content-level violations | 20, then one more finding `more_problems` (pointer `""`) and the read ends | `more_problems` |

**The row cap is reachable.** A frame row takes 8 bytes at the least (`[0,1],`) and about 36 in a real capture with both metrics (`[1234567890,16667,2150,734003200],`), so 8 MiB holds about 230000 frames of that kind and up to a million of the minimal ones; 250000 is a limit that a real file reaches (about 69 minutes at 60 FPS, about 29 minutes at 144 FPS, **when every frame is written**), and it is the cap of what is **held**. A session longer than that is written as several captures (up to 6 per run, so over four hours at 60 FPS), or by a producer that records a window of the session. This is a limit of 0.1, not a hidden truncation: a capture over it is `too_many_items`, not silently cut (PB-2).

**Memory.** As `docs/input-sequence.md` 3.7, measured against what `SafeJson` does: the peak is about 5N bytes for the largest file (40 MiB), and the frame arrays hold, as primitives, an 8-byte time, a 4-byte frame time, a 4-byte draw-call count and an 8-byte memory value per frame, about 6 MB at the cap; no tree is ever built, the decoded text of a reading is released before the next reading starts (the structure and the frames are two readings), and a file is read, judged and released before the next one is opened. The memory test of the implementing task is sized from this arithmetic in the same way (a child JVM with a capped heap and a control run with a smaller one that must fail). **Time:** linear apart from the percentile sort (`O(n log n)`): one decode, one pass over at most 250000 frames per rule, each frame visited a constant number of times (4.9); the module checks cancellation before each file and every 8192 tokens, and never reads a clock.

### 2.9 How a document is read, and how it fails

Steps 1 to 7 of `docs/input-sequence.md` 3.8 apply with these changes only: the file is read with `InputFiles.readUpTo(entry, 8 MiB + 1)`; a failed read is `unreadable` with pointer `""`; token-level errors end the read at the first one; `format` and `formatVersion` are checked before the content (a version 2 capture with 300000 frames is one `unsupported_version`, never `too_many_items`); content-level errors (`unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `time_order`, `too_many_items`) are collected in two readings, the **structure** first in document order (`capture`, `scenes`, `metrics`, `budget`, `markers`), then the **frames** in row order (a row can only be checked once `metrics` is known, whatever order the members have in the file), up to 20 and then `more_problems`; the pointer is an RFC 6901 pointer cut at 128 characters; with any finding the capture is **not used** (state `invalid`, no rule runs, because a partly wrong capture would give confident but wrong results); the stored order of the findings of one file is by `location.line`, then by their params as sorted JSON.

## 3. The budget

### 3.1 Where it comes from

**Proposal (PB-3): the budget travels in the capture**, in the optional `budget` member. A capture is then one self-contained file: the numbers and the limits they were judged against are in the same document, a generated sample needs one file, no second discovery rule or cross-file lookup exists, and nothing outside the input (no project setting, no database column, no REST change) is needed. The exporter script of a project reads its own budget file (a few lines per scene) and copies it into every capture it writes, so the budget is written once by the developer. The other two places are listed in section 10 as alternatives: a separate `*.perf-budget.json` in the input (additive in a later minor, if developers want to change a budget without re-exporting) and a budget kept in the project's settings (a change to the REST contract and the database, which this task does not need).

### 3.2 Members

`budget` is an object with two optional members:

| Member | Type | Rule |
| --- | --- | --- |
| `default` | object | A **budget entry** (below) that applies to every scene that does not say otherwise. |
| `scenes` | array of objects | Up to 32. Each is a budget entry plus a required `id`, the id of a scene of `scenes` (`missing_member`; an id that is not declared is `invalid_reference`, pointer `/budget/scenes/0/id`; a repeat is `duplicate_name`). |

A **budget entry** has these optional members, all integers (a value outside its range is `invalid_value`, a member that is not listed is `unknown_member`):

| Member | Range | Meaning |
| --- | --- | --- |
| `minFps` | 1 to 1000 | The scene must not average below this many frames per second over the smoothing window (4.3). |
| `sustainMs` | 0 to 600000 | How long a stretch under `minFps` may last before it is a finding. 0 means any stretch. |
| `spikeMs` | 1 to 60000 | A frame longer than this is a **spike** (4.4). |
| `maxSpikes` | 0 to 1000000 | How many spike frames a scene may have before it is a finding. 0 means none. |
| `maxDrawCalls` | 1 to 100000000 | The draw-call ceiling (4.5). Needs the metric `drawCalls`. |
| `maxMemoryMiB` | 1 to 1048576 | The memory ceiling, in MiB (4.6). Needs the metric `memoryBytes`. |
| `maxMemoryGrowthMiBPerMin` | 1 to 1048576 | How fast the memory may grow within one visit of the scene, in MiB per minute (4.6). Needs `memoryBytes`. |

A ceiling whose metric is not in `metrics` is accepted and has nothing to judge: its statistic is `null`. **The value in force** of each member for a scene is the entry of that scene if it has the member, else `default` if it has it, else the **property default** of 3.3, else none (the rule is off). It is recorded for every scene in the result document (5.2) and is a param of every finding that it decides, so a finding explains itself.

### 3.3 Defaults when a scene has no budget

A capture without any `budget` is judged with these backend properties (`shipcheck.performance-budget.*`, read like `shipcheck.input-sequence.*`: a system property or `application.properties`, not an environment variable; tests set them). They are the only budget members that have a default; **there is no default draw-call or memory ceiling** because a sensible one depends on the game and the hardware, so those rules run only when the capture's budget names them (PB-5).

| Property | Default | Range |
| --- | --- | --- |
| `min-fps` | 30 | 1 to 1000 |
| `sustain-ms` | 1000 | 0 to 600000 |
| `spike-ms` | 100 | 1 to 60000 |
| `max-spikes` | 0 | 0 to 1000000 |

A value outside its range stops the start with an error that names the property. These are the quality bars of `docs/module-interface.md` D7 (0.1.6: a threshold may be a backend property when the format document names it, gives its range and says that the value in force is in the finding and in the result document); the four values in force are in the result document's `thresholds`. The **amounts of evidence** and the **definitions** of the rules are constants of the module version (4.8).

## 4. The rules

The module reads names, sizes and captures. It runs on the `analyze` of `docs/module-interface.md`: deterministic, no randomness, no environment, no network, no AI, no clock. The same input bytes, module version and configuration give the same findings in the same canonical order (D1). All arithmetic is on integers (D5), in 64 bits except where 2.7 says exact; the products that can pass 2^63 (a rate of memory per minute) use arbitrary precision. Text is compared as code points (D4).

### 4.1 Steps

| Rule | Step | Emits |
| --- | --- | --- |
| PB1 | Find the candidates (1.1) and keep the first six. | `captures_not_analyzed` |
| PB2 | Read and validate each (section 2). A capture with a problem ends here. | `capture_invalid` |
| PB3 | Normalise (2.7), assign frames to scenes and visits (2.4), resolve the budget of each scene (3.2), note empty captures and unscoped frames. | `capture_empty`, `frames_without_scene` |
| PB4 | Sustained low FPS (4.3). | `low_fps_sustained` |
| PB5 | Frame-time spikes (4.4). | `frame_spikes` |
| PB6 | Draw-call ceiling (4.5). | `draw_calls_over` |
| PB7 | Memory ceiling and growth (4.6). | `memory_over`, `memory_growth` |
| PB8 | Structure of the capture over time: gaps and scenes without frames (4.7). | `capture_gap`, `scene_not_captured` |
| PB9 | Write the result document (5.2). | |

PB4 to PB8 run once per capture that is `ok`, on its own frames. A capture with no frame is `empty` and gets PB3's finding only.

### 4.2 Definitions that the rules share

- **Frame set of a scene.** All frames assigned to the scene (2.4), over all its visits. Percentiles, counts and peaks are taken over this set, in frame order. A **nearest-rank percentile** of `n` values at `p` is the value at rank `ceil(p * n / 100)` (1-based) of the values sorted ascending.
- **Segment.** A maximal run of consecutive frames of one visit with **no gap** between them, where the gap between frame `i` and frame `i+1` is `t[i+1] - t[i] - ft[i]` and it is a gap when it is **more than 250000 microseconds** (an overlap is a negative number, so never a gap). A gap ends a segment; so does a change of visit. Low-FPS stretches (4.3) never cross a segment boundary, so missing data is never counted as slow or fast.
- **Window at a frame** (the average that an on-screen FPS counter would show). For frame `i` of a segment, the window is the **shortest run of frames ending at `i`, inside the segment, whose `ft` add up to at least 500000 microseconds**; `n` is its number of frames and `sumFt` the sum of their `ft`. A frame for which the segment has not yet accumulated 500000 microseconds has **no window** (the evidence is not there) and is never slow. The windows of all frames of a segment come from one pass with two pointers and a running sum.
- **Window FPS** `= n * 1000000 / sumFt`, floor. A window is **under** a limit `L` when `n * 1000000 < L * sumFt` (exact, no division).
- **Evidence.** A rule needs a stated amount of frames or time (4.8). Below it the statistic is `null` and nothing is emitted.

### 4.3 Sustained low FPS (PB4)

For each scene whose resolved budget has `minFps` (always, thanks to the defaults of 3.3):

- A frame is **slow** when it has a window and that window is under `minFps`.
- A **low-FPS stretch** is a maximal run of consecutive slow frames of one segment. Its **duration** is the sum of the `ft` of its frames. Its **lowest FPS** is the smallest window FPS among its frames. Its **first frame** is the first slow frame (the frame at which the 500 ms average fell under the budget).
- A stretch **counts** when its duration is **more than `sustainMs`** (`sustainMs` 0: every stretch counts). `lowFpsRuns` is the number of counting stretches.
- **`performance_budget.low_fps_sustained`**, one finding per scene and capture, when `lowFpsRuns >= 1`: `medium`, and `high` when the lowest FPS of the counting stretches, doubled, is under `minFps` (the scene fell under half of its budget). The finding reports the **longest counting stretch** (ties: the earliest): `longestLowFpsMs` is its duration, `firstFrameIndex` and `startMs` are its first frame and the time of that frame; `lowestFps` is the lowest FPS over **all** counting stretches.

The window is why one hitch is not "low FPS for a second": a single 150 ms frame inside a 30 FPS budget leaves the 500 ms average above the budget (4.4 reports the hitch itself), while 25 FPS held for a few seconds crosses it. **Frames do not need to be uniformly slow:** alternating 10 ms and 40 ms frames average 25 ms, which is 40 FPS, and a 45 FPS budget catches it, which a per-frame rule would miss.

### 4.4 Frame-time spikes (PB5)

For each scene: a **spike** is a frame with `ft > spikeMs * 1000`. `spikeFrames` is their number over the scene's frame set. **`performance_budget.frame_spikes`**, one per scene and capture, when `spikeFrames > maxSpikes`: `medium`, and `high` when the worst frame is 500000 microseconds or longer (half a second of freeze, a constant of the module). It reports `worstFrameMs` (the longest `ft`, rounded), the first spike (`firstFrameIndex`, `startMs`) and the limits in force (`spikeMs`, `maxSpikes`). A frame that is both part of a low-FPS stretch and a spike is reported by both rules: they answer different questions (how long was it bad, was there a freeze).

### 4.5 Draw-call ceiling (PB6)

For each scene whose capture has `drawCalls` and whose resolved budget has `maxDrawCalls`, with **at least 30 frames** in its frame set (evidence): `drawCallsP95` is the nearest-rank 95th percentile of the draw calls of the frame set. **`performance_budget.draw_calls_over`** when `drawCallsP95 > maxDrawCalls`: `medium`, and `high` when `drawCallsP95 * 2 > maxDrawCalls * 3` (50 percent over). It reports `peakDrawCalls` (the largest value) and `firstFrameIndex`, `startMs` of the **first frame over the ceiling**. The ceiling is judged on the 95th percentile, not on the maximum, so a single frame of a loading burst does not fail a scene, while a scene that sits over the ceiling for one frame in twenty or more does (PB-6). The peak is always a statistic.

### 4.6 Memory ceiling and growth (PB7)

For each scene whose capture has `memoryBytes`:

- **Ceiling.** `peakMemoryBytes` is the largest value of the frame set. **`performance_budget.memory_over`** when the resolved budget has `maxMemoryMiB` and `peakMemoryBytes > maxMemoryMiB * 1048576`: `medium`, `high` when `peakMemoryBytes * 4 > ceiling * 5` (25 percent over). It reports the peak, the ceiling in bytes and the first frame over it (`firstFrameIndex`, `startMs`).
- **Growth within a visit.** Memory that only goes up while a scene runs is the signature of a leak or of an unbounded cache. For each **visit** of the scene with at least **300 frames** and at least **30000000 microseconds** (30 s) of summed `ft` (evidence), let `m` be its frames and `h = m / 10` (integer division). `memoryStartBytes` is the nearest-rank median of the memory of the first `h` frames, `memoryEndBytes` that of the last `h` frames, and `dt` the difference of `t` between the **middle frame** of the last block (index `m - h + h/2`) and the middle frame of the first block (index `h/2`), both indexes inside the visit. The growth rate is `growthBytesPerMinute = (memoryEndBytes - memoryStartBytes) * 60000000 / dt`, exact arithmetic, floor, and it is a statistic only when `memoryEndBytes > memoryStartBytes` (a visit that shrank has a `null` rate). The scene's rate is the **largest** among its visits that had evidence. **`performance_budget.memory_growth`**, when the resolved budget has `maxMemoryGrowthMiBPerMin` and the rate is over `maxMemoryGrowthMiBPerMin * 1048576` bytes per minute: `medium`, `high` when over four times the limit; it reports the rate, the limit, the two medians and the first frame of the visit that gave the rate. **There is no default growth limit**: the rate is a statistic in the result either way, but only a budget that names the limit raises the finding, because a game that streams in a level legitimately grows (PB-7).

### 4.7 Structure over time (PB8)

- **`performance_budget.capture_gap`** (`medium`), one per scene and capture: between two consecutive frames of the **same visit** there is a gap (4.2) of more than 250 ms. The capture lost frames (a producer that dropped them, a stall of the exporter, a frame the profiler did not report), so the other rules judged less than the session; a slow stretch may hide in the gap. `gaps` is how many, `longestGapMs` the longest, `firstFrameIndex` and `startMs` are the **frame after the first gap**. A gap between two visits (a loading screen) is not a finding; neither is an overlap.
- **`performance_budget.scene_not_captured`** (`medium`), one per scene: a scene that `scenes` declares has **no frame at all** in the capture. The session never reached it, so its budget was not checked, and the finding says so instead of letting an empty scene look like a passed one (`sceneId` only).
- **Frames without a scene (rule PB3, listed here with the other structure findings).** **`performance_budget.frames_without_scene`** (`low`), one per capture: some frames started before the first marker (`unscopedFrames`), so no budget applied to them. A producer whose first marker is written at scene load rather than at the first frame sees this once; the statistic is in the result either way.
- **Time going backwards** is not a finding of the rules but a defect of the document: `time_order` makes the capture `invalid` (2.6, and PB-10). **An unknown scene** is also a defect of the document: a marker whose index is not declared, or a budget entry whose id is not declared, is `invalid_reference` (the capture is `invalid`), so a typo in a budget never silently disables it.

### 4.8 Constants and evidence

A **constant** is how much evidence is enough or how a quantity is measured; it is part of the module version, and a change of it is a change of the rules and bumps the module's minor version (D7).

| Constant | Value |
| --- | --- |
| Smoothing window | 500000 microseconds of `ft` |
| Gap | more than 250000 microseconds between the end of a frame and the start of the next |
| Evidence | a frame has a window only after 500 ms of its segment; 30 frames for the draw-call percentile; 300 frames and 30 s in a visit for the growth rate |
| Percentile for draw calls | nearest-rank 95; the median of memory is nearest-rank 50 |
| Severe levels | `high` for a low-FPS scene when `2 * lowestFps < minFps`; a freeze of 500000 microseconds; draw calls 50 percent over; memory 25 percent over; growth 4 times the limit |
| Captures judged per run, scenes described per capture | 6, 3 |
| Strip slots, spans listed per scene | 16, 4 |
| Largest growth rate written | 2^53 - 1 bytes per minute (a larger exact value is written as 2^53 - 1; the finding compares the exact value) |

### 4.9 Bounded work, and properties

- The windows of a segment are one pass with two pointers (each frame enters and leaves the window once); the stretches, the spikes, the percentiles (a sort of at most 250000 integers per scene), the ceilings and the gaps are single passes. Total work is `O(frames log frames)` for a capture and at most 1500000 frames in a run.
- An **aggregate limit** that stopped the ingestion marks the input incomplete and the core skips every module but `core` (`core.files_limit_exceeded`, `core.bytes_limit_exceeded`). A per-entry skip is `unreadable` (1.1). A zip's wrapper folder changes only the prefix of paths.
- The module calls `cancellation().throwIfCancelled()` before each file and at least every 10000 frames. Nothing depends on the clock; the 300 second budget of the module is a backstop that a legal input does not reach.
- **Determinism (D1).** The same capture bytes, module version and the four properties give the same findings and result document, byte for byte, whatever the locale, time zone or thread count. The budget is part of the input bytes, so it never makes a result machine-dependent.

### 4.10 Known limits

Known and **not** fixed in 0.1.0; a finding never claims more than the capture shows.

- **The first slow frame is when the average crossed the budget, not when the drop began.** The window looks back up to 500 ms, so the reported frame is up to half a second later than the first slow frame of the drop (8.4 shows two frames), and the duration of a stretch includes up to 500 ms of recovery after the drop (the window is still under the limit while it refills). A stretch of any real length is dominated by neither effect; `sustainMs` 0 on a one-frame hitch reports a stretch of about half a second.
- **A scene is judged as one set across visits** for spikes, draw calls and memory ceiling; low-FPS stretches and growth are per segment and per visit. A scene that is fine on its first visit and bad on its second shows in the stretches, the spikes and the peaks, not in a per-visit table (the strip of 5.2 shows all visits in order).
- **VSync and frame caps quantise `ft`.** A game capped at 60 FPS shows 16.7 ms frames and a missed vsync is 33.3 ms; a 45 FPS budget on a vsynced 60 Hz display behaves like a 30 FPS budget. The window average helps and nothing more is done; the budget is the developer's.
- **Hardware and build.** The same game gives different captures on different machines and in development and release builds. The module compares nothing across captures and labels nothing as "slow hardware".
- **No cause.** Draw calls and memory are the only context; a coincidence in time (the strip of 5.2 and the first frames of the findings) is a hint for the developer and for the AI summary, never a rule.
- **Averages hide short stalls and spikes hide steady slowness**, which is why there are two rules; a stall of under 100 ms inside a 30 FPS budget (the defaults) is not a finding.

## 5. What the module outputs

### 5.1 Findings

The catalogue (severities, params, locations) will be the section "`FindingCode` catalogue (module `performance_budget`)" of `docs/api.md`, merged by the first implementing task as REST 0.5.0 (section 11). `location.path` is the capture's inventory path (with the wrapper folder of a zip), `location.line` is `null` except for `capture_invalid` with `syntax`, the excerpt is always `null`.

| Code | Severity | Params | Rule |
| --- | --- | --- | --- |
| `performance_budget.capture_invalid` | `high` | `captureProblem`, `capturePointer` | PB2 |
| `performance_budget.capture_empty` | `medium` | none | PB3 |
| `performance_budget.captures_not_analyzed` | `medium` | `maxCaptures`, `capturesTotal` (`location.path` `null`) | PB1 |
| `performance_budget.frames_without_scene` | `low` | `unscopedFrames` | PB3 |
| `performance_budget.low_fps_sustained` | `medium`, `high` | `sceneId`, `minFps`, `sustainMs`, `lowFpsRuns`, `longestLowFpsMs`, `lowestFps`, `firstFrameIndex`, `startMs` | PB4 |
| `performance_budget.frame_spikes` | `medium`, `high` | `sceneId`, `spikeMs`, `maxSpikes`, `spikeFrames`, `worstFrameMs`, `firstFrameIndex`, `startMs` | PB5 |
| `performance_budget.draw_calls_over` | `medium`, `high` | `sceneId`, `maxDrawCalls`, `drawCallsP95`, `peakDrawCalls`, `firstFrameIndex`, `startMs` | PB6 |
| `performance_budget.memory_over` | `medium`, `high` | `sceneId`, `maxMemoryBytes`, `peakMemoryBytes`, `firstFrameIndex`, `startMs` | PB7 |
| `performance_budget.memory_growth` | `medium`, `high` | `sceneId`, `maxGrowthBytesPerMinute`, `growthBytesPerMinute`, `memoryStartBytes`, `memoryEndBytes`, `firstFrameIndex`, `startMs` | PB7 |
| `performance_budget.capture_gap` | `medium` | `sceneId`, `gaps`, `longestGapMs`, `firstFrameIndex`, `startMs` | PB8 |
| `performance_budget.scene_not_captured` | `medium` | `sceneId` | PB8 |

**Param typing and naming** (`docs/api.md`, "Param naming rules"; `docs/module-interface.md` R5, R6). No param ends in `Count`; a unit is in the name (`...Ms`, `...Bytes`, `...BytesPerMinute`, `...Fps`); a limit in force is always a param beside the value it limits; no param is an array, a float or a sentence. Types: `sceneId` string `^[a-z][a-z0-9_]{0,31}$` (data, shown as it is); `captureProblem` an enum of the **same 17 values** as `sequenceProblem` of `input_sequence` (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `time_order`, `unsupported_version`, `unreadable`, `more_problems`), declared as its own param because a param name has one meaning and one set of values (R6), so it needs its own `values.capture_problem.<value>` texts; `capturePointer` string, at most 128 characters; every other param an integer: `minFps` 1 to 1000, `lowestFps` 0 to 1000, `sustainMs` 0 to 600000, `spikeMs` 1 to 60000, `maxSpikes` 0 or more, the rest 0 or more except `lowFpsRuns`, `spikeFrames`, `gaps` and `unscopedFrames` which are 1 or more, `maxCaptures` 1 or more and `capturesTotal` 7 or more. **Two params have one meaning in every code that uses them:** `firstFrameIndex` is the 0-based index in `frames` of the first frame of the stretch or event that the finding is about (the first slow frame of the longest stretch, the first spike, the first frame over a ceiling, the first frame of the visit, the frame after the first gap), and `startMs` is that frame's time from the capture's origin (2.7).

No finding carries a sentence; scene ids are data bounded by the format, never text.

### 5.2 The result document (`performance_budget.summary/1`)

Findings say what is wrong and nothing about what was fine, and the UI needs numbers to draw. The module writes one small document through the result sink (`docs/module-interface.md` 0.1.4) for every run in which it runs and ends `completed`, also when every capture is invalid. It is the `document` member of `GET /runs/{runId}/modules/{moduleId}/result`; the schema name is not a member of it. Shortened, one capture and one scene (the complete numbers of the samples are in 8.3 and 8.4):

```json
{
  "capturesTotal": 1,
  "capturesAnalyzed": 1,
  "thresholds": { "minFps": 30, "sustainMs": 1000, "spikeMs": 100, "maxSpikes": 0 },
  "captures": [ {
    "path": "playtest.perf-capture.json", "state": "ok",
    "capture": { "name": "Racer playtest", "engine": "godot 4.4", "hardware": "Steam Deck" },
    "metrics": ["drawCalls", "memoryBytes"],
    "frames": 3250, "markers": 3, "unscopedFrames": 0, "durationMs": 69260,
    "scenes": [ {
      "id": "boss_arena", "visits": 1, "frames": 1000, "durationMs": 23000,
      "budget": { "minFps": 45, "sustainMs": 2000, "spikeMs": 100, "maxSpikes": 0, "maxDrawCalls": 3000,
                  "maxMemoryBytes": 2147483648, "maxGrowthBytesPerMinute": null },
      "frameTimeUs": { "p50": 20000, "p95": 40000, "p99": 40000, "max": 40000 },
      "lowFps": { "runs": 1, "longestMs": 6320, "lowestFps": 25, "firstFrameIndex": 2652, "startMs": 53340, "spans": [ [53340, 6320] ] },
      "spikes": { "frames": 0, "worstMs": null },
      "drawCalls": { "p50": 1800, "p95": 3400, "peak": 3400 },
      "memory": { "peakBytes": 943718400, "startBytes": null, "endBytes": null, "growthBytesPerMinute": null },
      "gaps": { "count": 1, "longestMs": 1000 },
      "strip": { "avgUs": [ 20000, "...16 items" ], "maxUs": [ 20000, "...16 items" ] }
    } ],
    "scenesOmitted": 0
  } ]
}
```

| Member | Meaning |
| --- | --- |
| `capturesTotal`, `capturesAnalyzed` | The captures found, and how many were judged (`min(total, 6)`). |
| `thresholds` | The four properties of 3.3 in force for this run. |
| `captures` | One entry per judged candidate, in the ordinal order of the path. |
| `path`, `state` | The inventory path (untrusted text, shown as plain text in a bidi isolate); `ok` (read, valid, at least one frame), `empty` (valid, no frame), `invalid` (a finding of PB2, or a skipped file). |
| `capture` | `{ name, engine, hardware }`, each a string or `null`; `null` for an `invalid` capture. Untrusted text, at most 120 code points each. |
| `metrics`, `frames`, `markers`, `unscopedFrames`, `durationMs` | The declared metrics, the row counts, the unscoped frames, and the span from the origin to the end of the last frame in milliseconds (0 for `empty` and `invalid`). |
| `scenes` | The summary of **at most 3 scenes that have at least one frame**: first the scenes that have a finding, then the rest, each group in the order of `scenes`; the others are counted in `scenesOmitted`. `[]` for `empty` and `invalid`. |
| scene `id`, `visits`, `frames`, `durationMs` | The id, the number of visits, the frames of its frame set and their summed `ft` in milliseconds. |
| scene `budget` | The budget **in force** (3.2, 3.3): each member an integer or `null` when the rule is off; the memory members are in bytes. |
| `frameTimeUs` | The nearest-rank 50th, 95th and 99th percentiles and the maximum of the frame set, in microseconds (the UI computes FPS from them for display). |
| `lowFps` | `{ runs, longestMs, lowestFps, firstFrameIndex, startMs, spans }` of 4.3, with up to 4 `spans` of `[startMs, durationMs]`: **the first 4 counting stretches in time order** (`runs` keeps the full count); the heatmap of the frontend; `null` when no stretch counts. |
| `spikes` | `{ frames, worstMs }`; `worstMs` is `null` when there are no spikes. |
| `drawCalls` | `{ p50, p95, peak }`, or `null` without the metric or under 30 frames. |
| `memory` | `{ peakBytes, startBytes, endBytes, growthBytesPerMinute }`; the last three are `null` without evidence (4.6) or without growth; `null` when the metric is absent. |
| `gaps` | `{ count, longestMs }` or `null` when there is no gap. |
| `strip` | The timeline of the scene for the charts: the frames of the scene **in order, over all its visits**, divided into 16 slots (frame `k` of `n` goes to slot `min(15, k * 16 / n)`), and for each slot the integer mean (floor) and the maximum of `ft` in microseconds. Both lists have exactly 16 items, each an integer or `null` (an empty slot, when `n < 16`, is `null`). |

**What each implementing task writes.** Everything above is computable from the capture alone and the whole document is written by the implementing tasks of section 11 (the format-and-parse task writes the file-level members with the rule statistics and `thresholds` as `null`, the rules task fills them, exactly as B10 and B11 did for `input_sequence`): from the rules task on a member is `null` only where 4 says "without evidence" or the metric is absent, and `thresholds` always holds the four values. For an `invalid` capture the entry is `{ path, state: "invalid", capture: null, metrics: [], frames: 0, markers: 0, unscopedFrames: 0, durationMs: 0, scenes: [], scenesOmitted: 0 }`.

**Size.** The sink accepts at most 64 KiB of canonical JSON, 10000 values and 8 levels (`docs/module-interface.md` M19). The bounded parts are: at most 6 captures; each with a path (4096 bytes at the worst: 1024 four-byte characters), three labels of at most 120 code points (480 bytes each) and at most 3 scenes (budget, percentiles, 4 spans, two strips of 16 items). **Computed worst case** (a scratch script outside the repository, canonical JSON as the sink measures it: sorted member names, no white space, UTF-8; every path and label of four-byte characters, a 32-character scene id, every number at its widest, the growth rate at 2^53 - 1, `scenesOmitted` 32, six identical entries): **56888 bytes (55.6 KiB), 1670 values, 8 levels**, so a margin of 8648 bytes (13.2 percent) under 64 KiB, with the six paths and the 18 labels (33 KB) the largest part. The caps first imagined, 6 scenes, 8 spans and 24 slots, came to 87977 bytes (85.9 KiB) and were refused; 3 scenes with 4 spans and 24 slots came to 59177 bytes, with 16 slots to 56888 (the figures of the refused caps are from the first scratch script and are history). **Nesting is exactly 8 levels at the deepest** (document 1, `captures` 2, a capture 3, `scenes` 4, a scene 5, `lowFps` 6, `spans` 7, a `[startMs, durationMs]` pair 8) and the sink refuses anything deeper, so no member may be added below the pair. **The test computes the worst case and does not hard-code it, as `InputSequenceResultSizeTest` does**: it builds the largest capture that the reader accepts (longest labels and paths, 32 scenes, 250000 frames, a span of 2^53 - 1 microseconds, every statistic at its widest), runs it through the production path that makes the entry, repeats the entry six times and **asserts that it is below 64 KiB, 10000 values and 8 levels**, so a later change of a cap or a member fails the test and not a run. The caps (6 captures, 3 scenes, 4 spans, 16 slots) are constants of the module version.

**What the document does not carry** is the series of frames. The UI draws the heatmap and the timeline from `spans`, `strip` and the per-scene statistics; a chart of every frame would need a paged endpoint and a table of up to 1500000 rows, a possible later additive change (PB-11), not part of 0.5.0.

## 6. The AI summary

The module's results are complete without AI. The summary is an **explanation**, written when the user asks for it, **exactly as the Input Sequence summary** (`docs/input-sequence.md` 6) and the Build Integrity report are: on demand, previewed (system message, instruction, facts), asynchronous, queued one at a time, plain text of at most 4000 characters, never changing a severity, with a deterministic result that is identical with AI off, unconfigured, slow or failing.

**It reuses the three operations that exist** (`GET .../ai-report/preview`, `POST .../ai-report`, `GET .../ai-report`, generic over the module id); the module becomes eligible when its bean implements `ReportEnricher` (`GET /modules` then says `aiReport` `true`). **What changes in the contract: only the instruction id** (`performance_budget.report/1`, a string already open in the schemas) and the module's row in `GET /modules`.

- **What is sent: findings and counts, never files.** One `AiPrompt`: an instruction that is a constant of the module, and facts, which are data, within the caps of B5 (`max-facts` 50, `max-value-chars` 500, `max-data-chars` 12000), without raising them, in this order, so that when the renderer drops facts it drops the last:

  | Order | Fact label | Value (each at most 360 characters, cut by the module) |
  | --- | --- | --- |
  | 1 | `input` | `captures=<analyzed>/<total>`, how many are `invalid` and `empty`, the totals of frames, the largest `durationMs`, the `engine` and `hardware` labels of the first capture whose `capture` has at least one of them non-null (each cut at 60 code points, last in the line), as one line of `key=value` pairs |
  | 2 | `thresholds` | the four values of `thresholds`, as one line |
  | 3 | `omitted` | `findings=N scenes=M`: how many findings and described scenes are **not** among the facts below |
  | 4 | `scene1` ... `scene10` | one fact per scene, the scene with the most findings first (ties in the order of the document, scenes without findings last), as `key=value` pairs in this order: `scene` (the id), `frames`, `ftP95Ms`, `ftMaxMs`, the statistics that are not `null` (`lowFpsRuns`, `longestLowFpsMs`, `lowestFps`, `spikes` (also 0), `dcP95`, `memPeakMiB`, `growthMiBPerMin`; an empty slot of `ft16` is `-`), then `ft16` (the 16 slot maxima of `strip.maxUs` in whole milliseconds, comma separated: the shape of the session, where a recurring peak or a plateau shows), and, **last**, `file`. The budget in force is not repeated here: it is in `thresholds` and in the limit params of the findings |
  | 5 | `finding1` ... `finding16` | one finding each, as `key=value` pairs: `severity`, `code`, the params in the alphabetical order of their names and, **last**, `path`; the first 16 by severity, then code, then path |

  **Cut order of a fact:** a value longer than 360 characters is cut at the end, at a code point boundary, so the last field (`file`, `path`) is the one that loses characters; every other field is bounded, so a long path never pushes a param out of its fact. **The bound holds at the widest values** (counted for this draft: a scene fact without its `file` is at most about 320 characters with a 32-character id, 6-digit counts, 8-digit milliseconds, 9-digit draw calls, 7-digit MiB and sixteen 5-digit slots; a finding fact without its `path` is at most about 300 characters, the longest being `memory_growth` with 16-digit rates), so at least 40 characters of a path always remain, and a test builds those values and asserts that no param is cut. At most 29 facts of at most 360 characters, about 11400 characters of JSON for ordinary text; **the renderer of B5 is the guarantee** (it drops the last facts that do not fit and says `truncated` in the preview and in the report), and a test builds the worst case. Paths, labels, scene ids and hardware text are file-derived and travel only as fact values, which the renderer cleans, cuts and quotes as data between random delimiters (`SECURITY.md`: prompt injection); they are never part of the instruction.
- **The instruction** (constant `performance_budget.report/1`, English; the model is asked to answer in the user's UI language by the system message of B5):

  > You are helping a game developer read the result of a performance budget check. The data block holds the facts of one check of frame time, draw calls and memory recorded during play sessions: the thresholds in force, up to 10 scenes with their measurements and a 16-value shape of the maximum frame time over the scene, and up to 16 findings, each with a severity, a code and a path. Write a short report in plain text, at most 250 words. First, one sentence on whether the scenes stay inside their budget. Then, for each scene that breaks its budget, describe the pattern you see (a steady drop, a slow rise, a few isolated spikes, a drop that starts when draw calls or memory rise) in a line, and list at most three possible causes, each clearly marked as a hypothesis to check with a profiler, not as a fact. Then suggest what to measure next. You may name a kind of change (batching, pooling, level of detail, streaming, texture size); you must not give a command or code. Use only the facts given. If they are not enough to judge something, say so. Do not invent scene names.

  250 words and 800 tokens: as in `docs/manifest.md` 6, so a `ready` report is not cut in the middle of a sentence.
- **Not in 0.1.0:** a per-finding opinion, a comparison of two captures in words, an automatic summary.

## 7. Security

The requirements of `SECURITY.md` "Analyzed inputs" and "AI" that this module meets, and the test that proves each:

| Requirement | How |
| --- | --- |
| Never execute, load or modify the input | The module reads through `InputFiles` only; the sandbox test forbids processes, reflection, class loading, the file system, the network and the parsers of the JDK and Jackson databind. A capture is data: a JSON document of integers has nothing to evaluate. |
| A hostile capture ends in findings, not a crash or a read outside the input | Section 2 is a list of refusals with hard limits (size, depth, scenes, markers, frames, string length, duplicate names, encodings, the integer grammar). A scene index is checked against the scenes of the same file and a budget id against the declared ids; they are only ever compared and printed, and nothing in a capture is used as a path. Hostile fixtures: an 8 MiB + 1 file, an 8 MiB file of compact valid rows (the peak of the memory test), 100000-deep nesting, a billion-element array header, 250001 frames, 10001 markers, 33 scenes, a scene id that occurs twice, a lone surrogate, UTF-16, an integer of 5000 digits, a marker index of 2^53 - 1, a `t` of 2^53 - 1 and an `ft` of 60000000 for every frame (sums and products stay in range), a memory of 2^40 - 1 with a one-microsecond `dt` (the exact rate), 25 problems (20 and a marker), 100000 identical frames, a symbolic link called `x.perf-capture.json` (skipped by the core as `symlink`, a finding here), seven candidates (six judged and a marker), and the worst-case result document (5.2). |
| Bounded work and memory | 2.8 and 4.9; a child JVM with a capped heap runs the hostile fixtures as `BuildIntegrityMemoryTest` and the Input Sequence memory test do; a 250000-frame file under a generous time bound catches a quadratic implementation. |
| Untrusted text | Paths, labels and scene ids enter findings and the result as data that the sink validates and sanitises; no sentence comes from a file; the UI shows them as plain text in a bidi isolate (`docs/api.md`, "Untrusted text"). |
| Not authenticated | The documents say it (1): findings say "the capture shows". |
| AI | Section 6: on demand, previewed, facts as data with random delimiters, plain-text output, no execution, no secret, off by default (`DECISIONS.md` #9), deterministic result unaffected. |

## 8. Examples

### 8.1 What a capture looks like

The smallest useful capture: two scenes, one metric, a budget for the second scene, four frames (the file ends with one LF).

```json
{ "format": "shipcheck.perf-capture", "formatVersion": 1,
  "capture": { "name": "Boss fight, first try", "engine": "godot 4.4", "hardware": "Steam Deck" },
  "scenes": ["forest", "boss_arena"],
  "metrics": ["drawCalls"],
  "budget": { "default": { "minFps": 30 },
              "scenes": [ { "id": "boss_arena", "minFps": 45, "sustainMs": 2000, "maxDrawCalls": 3000 } ] },
  "markers": [ [0, 0], [40000, 1] ],
  "frames": [ [0, 20000, 900], [20000, 20000, 900], [40000, 20000, 1800], [60000, 20000, 1850] ] }
```

It is `ok` (4 frames, `durationMs` 80) and has no finding: no frame has a window yet (the segments are shorter than 500 ms), so every window statistic is `null`, and the draw-call percentile has fewer than 30 frames.

### 8.2 The generated sessions

The generator is exact; all numbers are integers. Two **profiles** share one script:

| Profile | `capture.name` | Differences |
| --- | --- | --- |
| `complete` | `Racer playtest` | none: every frame is 20000 microseconds (50 FPS) |
| `broken` | `Racer playtest` | the five faults below |

```text
SCENES: menu 250 frames, forest 2000 frames, boss_arena 1000 frames          (3250 frames in all; global frame index g = 0..3249)
FT        = 20000 for every frame, except in profile broken:
              forest frames 50 and 1950 (g 300 and 2200): ft 150000            (two freezes)
              boss_arena frames 400..549 (g 2650..2799): ft 40000              (25 FPS for 150 frames)
DRAWCALLS = menu 200, forest 1200, boss_arena 1800, except in broken: boss_arena frames 380..579: 3400
MEMORY    = (MiB x 1048576): menu 300, forest 600 (complete) or 600 + (forest frame // 20) (broken), boss_arena 900
GAP       = none, except in broken: 1000000 added to the clock between boss_arena frames 800 and 801
CLOCK     : t(0) = 1000000; t(g+1) = t(g) + ft(g) (+ GAP before boss_arena frame 801)
MARKERS   : [1000000, 0], [t(250), 1], [t(2250), 2]
BUDGET    : default { minFps 30, sustainMs 1000, spikeMs 100, maxSpikes 0, maxDrawCalls 2500, maxMemoryMiB 2048 }
            scenes  boss_arena { minFps 45, sustainMs 2000, maxDrawCalls 3000 }
                    forest { maxMemoryGrowthMiBPerMin 60 }
```

Each file is `{`, the lines `"format"`, `"formatVersion"`, `"capture"`, `"scenes": ["menu", "forest", "boss_arena"]`, `"metrics": ["drawCalls", "memoryBytes"]`, `"budget"` and `"markers"` (one per line), then `"frames": [` with **one row per line**, `[t,ft,dc,mem],` (no comma on the last), `]`, `}` and one LF. **The exact layout** (the generator of the infra lane writes it and the backend's `SampleCaptures` writes the same bytes): the lines `{`, `"format": "shipcheck.perf-capture",`, `"formatVersion": 1,`, `"capture": {"name": "Racer playtest"},` (only the name: the engine and hardware labels of 5.2 are optional and this file has none), `"scenes": ["menu", "forest", "boss_arena"],`, `"metrics": ["drawCalls", "memoryBytes"],`, `"budget": ` and the budget above as a JSON object with `", "` and `": "` separators, `"markers": ` and the three markers as `[[1000000, 0], [t, 1], [t, 2]]`, then `"frames": [`, one row `[t,ft,dc,mem]` per line with `,` after every row but the last, `]` and `}` and one LF. **Size and SHA-256** (pinned by `SampleCapturesTest`, so a change of the generator fails a test): `complete` **107076 bytes**, `1b8f084b8c8cab935d16e6f166c546c8d889764240f043017f8e60c2b93bbaf3`; `broken` **107084 bytes**, `99bec3026052ad8b48d56cf478c6789d0d0a6bd82f0c69276a64364d929d7703`. The samples are marked `-text` in `.gitattributes`, or stored only as the generated output of the script, so line-ending normalisation never changes a byte.

### 8.3 The complete sample (`perf-complete`: the folder holds `playtest.perf-capture.json`)

Result: **no finding of `performance_budget`** and none of `core`. The module ran: `capturesTotal` 1, `capturesAnalyzed` 1. Every scene has `frameTimeUs` 20000 in all four members, `lowFps` `null`, `spikes` `{ "frames": 0, "worstMs": null }`, draw calls and memory at their constants, `gaps` `null`, and `memory.growthBytesPerMinute` `null` (the forest visit has the evidence of 4.6 and its memory is constant, so the rate is not positive). Two points the test pins: the 500-millisecond window of a 50 FPS stream holds exactly 25 frames (`25 * 1000000 = 25000000`, not under `45 * 500000 = 22500000`, so the 45 FPS budget of the boss scene is met), and a scene at exactly its limit is not a finding (equal is not over).

### 8.4 The broken sample (`perf-broken`: the folder holds `playtest.perf-capture.json`)

Findings of `performance_budget`, in the canonical order of the core (path, line, code, params with sorted names), ids omitted, `line` and `excerpt` `null`, `location.path` `playtest.perf-capture.json`:

```json
[
  { "code": "performance_budget.capture_gap", "severity": "medium",
    "params": { "firstFrameIndex": 3051, "gaps": 1, "longestGapMs": 1000, "sceneId": "boss_arena", "startMs": 65280 } },
  { "code": "performance_budget.draw_calls_over", "severity": "medium",
    "params": { "drawCallsP95": 3400, "firstFrameIndex": 2630, "maxDrawCalls": 3000, "peakDrawCalls": 3400, "sceneId": "boss_arena", "startMs": 52860 } },
  { "code": "performance_budget.frame_spikes", "severity": "medium",
    "params": { "firstFrameIndex": 300, "maxSpikes": 0, "sceneId": "forest", "spikeFrames": 2, "spikeMs": 100, "startMs": 6000, "worstFrameMs": 150 } },
  { "code": "performance_budget.low_fps_sustained", "severity": "medium",
    "params": { "firstFrameIndex": 2652, "longestLowFpsMs": 6320, "lowFpsRuns": 1, "lowestFps": 25, "minFps": 45, "sceneId": "boss_arena", "startMs": 53340, "sustainMs": 2000 } },
  { "code": "performance_budget.memory_growth", "severity": "medium",
    "params": { "firstFrameIndex": 250, "growthBytesPerMinute": 157286400, "maxGrowthBytesPerMinute": 62914560, "memoryEndBytes": 727711744,
                "memoryStartBytes": 633339904, "sceneId": "forest", "startMs": 5000 } }
]
```

Why each (worked by hand; the reference implementation confirms):

- **`low_fps_sustained`.** The boss scene's frames 400 to 549 take 40000 microseconds. Frame 400 (g 2650) is the first slow frame, but the window of 500 ms still holds mostly fast frames: at frame 401 the window is 23 frames (2 slow, 21 fast, `sumFt` 500000, `23000000` not under `22500000`), at **frame 402** it is 22 frames (3 slow, 19 fast, `sumFt` 500000, `22000000` under `22500000`): the 500 ms average falls under 45 FPS at frame 402 (g 2652) at 53340 ms, 80 ms after the drop began, and stays under until the window has refilled with fast frames at frame 569 (the 20th fast frame after the drop: 23 frames, `sumFt` 520000, `23000000` under `23400000`; one frame later 23 frames and `sumFt` 500000 are over). The stretch is frames 402 to 569, 148 of 40000 and 20 of 20000 microseconds: **6320 ms**, over the 2000 ms of the scene's budget. The lowest window is 13 frames of 40000 (`sumFt` 520000), 25 FPS; `2 * 25 = 50` is not under 45, so the severity is `medium`.
- **`draw_calls_over`.** 200 of the 1000 boss frames (380 to 579) have 3400 draw calls, so the rank-950 value is 3400, over the ceiling of 3000, and not over 50 percent more (`6800 > 9000` is false): `medium`. The first frame over is frame 380 (g 2630), at 52860 ms: **the draw calls rose 20 frames before the drop began** (frame 380 against frame 400), which is the coincidence that the AI summary is asked to notice.
- **`frame_spikes`.** Two forest frames of 150 ms (g 300 and 2200), over `spikeMs` 100 and `maxSpikes` 0; the worst is 150 ms (not 500 ms: `medium`). The first is g 300 at 6000 ms. These frames do **not** make a low-FPS stretch of the forest: the window of the frame holds 19 frames, `sumFt` 510000, `19000000` is not under `30 * 510000 = 15300000`.
- **`memory_growth`.** The forest visit has 2000 frames and 40.26 s. `h` is 200, the medians of the first and last 200 frames are 604 and 694 MiB (`633339904` and `727711744` bytes), and the middle frames (forest 100 and 1900) are 36000000 microseconds apart (the two spikes are outside them, so they do not move it): `90 MiB * 60000000 / 36000000` is `157286400` bytes per minute (150 MiB/min), over the 60 MiB/min of the forest budget (`62914560`), and not over four times it: `medium`.
- **`capture_gap`.** The clock jumps 1000000 microseconds between boss frames 800 and 801: `1000000` is over 250000, inside one visit. The first frame after the gap is g 3051, at 65280 ms. The gap cuts the segment, so it neither creates nor hides a stretch of the other rules.

The menu scene and the boss memory are clean. **The result document** has `capturesTotal` 1, `frames` 3250, `markers` 3, `durationMs` 69260 (the 3250 frames sum to 68260 ms of `ft`, and the clock gap adds 1000; the complete sample has 65000) and the scenes in the order forest, boss_arena (the two with findings, in the order of `scenes`), then menu (all three fit the cap of 3 scenes, so `scenesOmitted` is 0). The boss entry is the one shown in 5.2 (`frameTimeUs` 20000, 40000, 40000, 40000 and `durationMs` 23000); the forest entry has `durationMs` 40260, `spikes` `{ "frames": 2, "worstMs": 150 }` and `memory` `{ "peakBytes": 732954624, "startBytes": 633339904, "endBytes": 727711744, "growthBytesPerMinute": 157286400 }`. The complete document is a golden file of P2.

### 8.5 The same folder in a zip with a wrapper folder

`perf-wrapped.zip` is the broken folder packed as `Racer-0.2/playtest.perf-capture.json`. The findings are those of 8.4 with the wrapper on `location.path` and on the result's `path`. An entry `__MACOSX/._playtest.perf-capture.json` is not a candidate and is never read.

### 8.6 Captures that are not valid

`H` stands for `"format":"shipcheck.perf-capture","formatVersion":1`, and `S` for `"scenes":["a"]`. Each document is one line and one LF. Every finding is `capture_invalid` (`high`) with `location.path` the file; the table gives `captureProblem` and `capturePointer` (and `location.line` for `syntax`). The state is `invalid` and no rule runs.

| Document (shortened) | `captureProblem` | `capturePointer` |
| --- | --- | --- |
| `{ "format": ` (cut off) / an empty file | `syntax` (`location.line` 1) | `""` |
| `[]` | `wrong_type` | `""` |
| `{"format":"other","formatVersion":1}` | `invalid_value` | `/format` |
| `{H` with `formatVersion` 2 and `"frames":[[true]]}` (the only finding) | `unsupported_version` | `/formatVersion` |
| `{H}` (two findings; the reader finds `/scenes` first, but the findings of one file are stored sorted by their params as JSON, 2.9, so they are stored and listed as shown) | `missing_member`, `missing_member` | `/frames`, `/scenes` |
| `{H,S}` | `missing_member` | `/frames` |
| `{H,"scenes":["a","b"],"frames":[]}` (two scenes, no markers) | `missing_member` | `/markers` |
| `{H,"scenes":["a","b"],"markers":[],"frames":[]}` | `invalid_value` | `/markers` |
| `{H,"scenes":["a","a"],"markers":[[0,0]],"frames":[]}` | `duplicate_name` | `/scenes/1` |
| `{H,"scenes":["Boss"],"frames":[]}` | `invalid_value` | `/scenes/0` |
| `{H,"scenes":["a","b"],"markers":[[0,2]],"frames":[]}` | `invalid_reference` | `/markers/0/1` |
| `{H,"scenes":["a","b"],"markers":[[5,0],[4,1]],"frames":[]}` | `time_order` | `/markers/1/0` |
| `{H,S,"metrics":["gpuMs"],"frames":[]}` | `invalid_value` | `/metrics/0` |
| `{H,S,"metrics":["drawCalls","drawCalls"],"frames":[]}` | `duplicate_name` | `/metrics/1` |
| `{H,S,"budget":{"scenes":[{"id":"zz","minFps":30}]},"frames":[]}` (a typo that would disable the budget) | `invalid_reference` | `/budget/scenes/0/id` |
| `{H,S,"budget":{"default":{"minFps":0}},"frames":[]}` | `invalid_value` | `/budget/default/minFps` |
| `{H,S,"budget":{"default":{"fps":30}},"frames":[]}` | `unknown_member` | `/budget/default/fps` |
| `{H,S,"frames":[[2,10],[1,10]]}` | `time_order` | `/frames/1/0` |
| `{H,S,"frames":[[5,10],[5,10]]}` (equal `t`) | `time_order` | `/frames/1/0` |
| `{H,S,"frames":[[1,10,5]]}` (a row longer than the metrics) | `invalid_value` | `/frames/0` |
| `{H,S,"frames":[[1,0]]}` (a zero frame time) | `invalid_value` | `/frames/0/1` |
| `{H,S,"frames":[[1.5,10],[2,-1],[3,"x"]]}` (three findings) | `invalid_value`, `invalid_value`, `wrong_type` | `/frames/0/0`, `/frames/1/1`, `/frames/2/1` |
| `{H,S,"frames":[],"frames":[]}` | `duplicate_key` | `/frames` |
| `{H,S,"x-a":[[[[[[1]]]]]]}` (seven levels) | `too_deep` | `""` |
| 25 rows `["a",10]` | 20 x `wrong_type`, then 1 x `more_problems` | `/frames/0/0` ... `/frames/19/0` and `""` |
| 250001 frames `[n,1]` (about 3 MB) | `too_many_items` | `/frames` |
| a version 2 file with 250001 frames (the version is checked first) | `unsupported_version` | `/formatVersion` |
| 8 MiB + 1 bytes | `too_large` | `""` |
| a candidate whose read fails (the file grew or vanished, an unexpected exception); the others are judged | `unreadable` | `""` |

**A valid capture with nothing in it:** `{H,S,"frames":[]}` is `ok` as a document but has no frame: state `empty`, and one `performance_budget.capture_empty` (`medium`). A capture with frames and no `metrics` is `ok`: the frame-time rules run and the draw-call and memory statistics are `null`. **Files that are not candidates:** `Playtest.Perf-Capture.JSON`, `.perf-capture.json`, `a.perf-capture.json.txt`, `shipcheck.manifest.json`, `__MACOSX/a.perf-capture.json`, `Saved/._a.perf-capture.json`. An input with only these has the module `skipped`. Seven valid captures: the first six are judged and one `performance_budget.captures_not_analyzed` (`medium`, `location.path` `null`) has `maxCaptures` 6 and `capturesTotal` 7.

### 8.7 Producing a capture (guidance, not a rule)

A producer needs three counters per frame and a way to write one JSON file at the end of the session. The names below are the engines' own and are **illustrative**: the frame-time and counter names must be checked against the engine version in use (the infra task that builds the samples does not depend on them).

| Engine | Frame time and clock | Draw calls | Memory |
| --- | --- | --- | --- |
| Godot 4 | `get_process_delta_time()` times 1000000, `Time.get_ticks_usec()` | `Performance.get_monitor(Performance.RENDER_TOTAL_DRAW_CALLS_IN_FRAME)` | `Performance.get_monitor(Performance.MEMORY_STATIC)` |
| Unity | `Time.unscaledDeltaTime`, `Time.realtimeSinceStartup`, or `FrameTimingManager` | `UnityEditor.UnityStats.drawCalls` in the editor, or a recorder in a build | `Profiler.GetTotalAllocatedMemoryLong()` |
| Unreal | `FApp::GetDeltaTime()`, `FPlatformTime::Seconds()` | `stat` counters or `GNumDrawCallsRHI` | `FPlatformMemory::GetStats()` |

The loop is the same everywhere: at the start of each frame append `[t, ft, drawCalls, memoryBytes]` as integers to an array, append `[t, sceneIndex]` to `markers` when the scene changes, and write the document when the session ends (or, for a long session, every N minutes into a new file). A producer that uses a harness (a headless run that loads each scene for a minute) gets the same data without a person playing.

## 9. Tests the tasks bring

Beyond the table of "Tests every module brings" in `docs/module-interface.md`:

| Test | Layer | Task | What it proves |
| --- | --- | --- | --- |
| Golden, sample inputs | unit | P1, P2 | The complete (8.3), the broken (8.4) and the wrapped zip (8.5), the empty capture and the invalid captures of 8.6 give exactly the findings and the result document written above, as JSON files in the test resources; one fixture per code at least. The sample captures are built in memory by the generator of 8.2 (`SampleCaptures`), and their size and hash are asserted once the reference implementation fixed them. |
| Capture parser | unit | P1 | Every row of sections 2.1 to 2.8: each `captureProblem` has a fixture (the table of 8.6 included), limits at their edge and one over, the 20-violation cap and its marker, a BOM, UTF-16, a lone surrogate, duplicate names at every level and inside `x-` members, the integer grammar (a sign, a fraction, an exponent, 17 digits, `0`, a leading zero), row length against `metrics`, the single-scene shortcut without markers, an unscoped start, format checked before the rest, structure before frames, pointer length 128, line numbers with LF, CRLF and CR. |
| Hostile captures | security | P1 | The fixtures of section 7 end in findings in bounded time and memory: a child JVM with a capped heap sized from 2.8 and the control run that must fail; a 250000-frame file under a generous time bound; a capture whose read fails (a fake `InputFiles` that throws `IOException`, a `RuntimeException`, a size that differs) is `unreadable` while the next capture is judged and the result is written. |
| Discovery, applicability, `selfCheck` | unit | P1 | The name rule (suffix, stem, case, depth, `skippedEntries()` with backslashes and `./`), six judged and a marker for the seventh, two spellings counted once, a skipped candidate, the module `skipped` with no candidate and with `moduleIds`, `selfCheck` failing makes it `unavailable`. |
| Windows and stretches | unit | P2 | The window of 4.2 (shortest run of at least 500000, no window before 500 ms, a segment cut by a gap and by a visit change); alternating 10 and 40 ms frames at a 45 FPS budget (found) and a 150 ms frame at 30 FPS (not found); the two edges of 8.4 (frame 401 not slow, frame 402 slow, frame 570 not slow); equal is not over; `sustainMs` 0 and exactly at the limit; severity at `2 * lowestFps` equal to and below `minFps`; a stretch that ends at a gap. |
| Rules | unit | P2 | One test per rule and code at the edge of its threshold and one over: spikes (`ft` equal to `spikeMs * 1000` is not a spike), the percentile of draw calls (rank at 29 and 30 frames, 5 percent of the frames over), the ceiling and its 25 and 50 percent severities, the growth rate with the exact arithmetic (a 2^40 - 1 memory and a 1 microsecond `dt`), a visit under 300 frames or 30 s, a visit that shrank, the largest rate over several visits, gaps (250000 and 250001, an overlap, a gap between two visits), a scene with no frame, frames before the first marker, a second marker for the same scene starting a new visit, the same result with the rows in a different locale, time zone and thread count. |
| Budget resolution | unit | P2 | Scene entry over `default` over the property over none, per member; a ceiling whose metric is absent has `null` statistics; each of the four properties takes effect, is in the finding and in `thresholds`, and a value out of range stops the start naming the property (`PerformanceBudgetPropertiesIT`). |
| Result document | unit, functional | P1, P2 | 5.2 for each state, the file-level members with the statistics and `thresholds` `null` in P1, scenes with findings first (at most 3 described), the `strip` of every `n` around 16 (fewer than 16 frames gives `null` slots), `spans` capped at the first 4 with `runs` the full count, the depth of 8 levels, the worst case of 5.2 (`PerformanceBudgetResultSizeTest` computes it and asserts the three limits of the channel), stored only when the module `completed`, the `GET` of `docs/api.md`. |
| AI summary | unit, functional | P3 | With a fake AI client: the facts, the system message and the instruction of section 6 exactly (a golden prompt), `preview.instruction` equals the string given to the `AiPrompt`, the preview facts equal the facts of the captured request, the worst-case facts fit or `truncated`, `GET /modules` says `aiReport` true, no change of any finding with AI off or failing. |
| Acceptance | acceptance | each | The acceptance test of each of P1 to P3 (named after its task id, as `docs/testing.md` requires): given the sample inputs, when a run is created through the API (with and without `moduleIds`), then the findings and the result document are those of this document. |

The samples of section 8 become fixtures for the integrated smoke and the end-to-end UI test of the infra lane, from a script that follows 8.2, as the Input Sequence recordings did; the unit tests use the same bytes from a map of path to bytes.

## 10. Decisions for the owner

Choices the documents did not fix. The recommended answer is what this draft says; each is easy to change before approval.

| # | Question | Recommended answer | Alternatives |
| --- | --- | --- | --- |
| PB-1 | The capture is **one strict JSON document** per file (`*.perf-capture.json`, 8 MiB), read with the existing `SafeJson` and the manifest's parse profile, with **integers only** (microseconds, bytes, counts), rows as compact arrays `[t, ft, ...metrics]`. | Yes. No new parser or dependency; every defence of the manifest and recordings is reused and tested; a producer script writes it in a few lines; no decimals to convert. | CSV or JSON Lines (a second hand-written parser, which the module interface forbids); a profiler's own binary format (an import per engine, a parser of untrusted binary files); decimals in seconds (rounding, a float risk, D5). |
| PB-2 | **Rows only, no compact columnar form** for long sessions. A capture holds up to 250000 frames (about 69 minutes at 60 FPS, 29 at 144) in 8 MiB; a longer session is several captures (up to 6 per run). | Yes. A columnar form (`{"t": [...], "ft": [...]}`) saves nothing in JSON text (the digits are the size) and delta-coded time would complicate the reader and the evidence arithmetic for a saving of about a third. Raising the caps instead means raising the memory peak of the reader (5N) for a case that is rare for a solo developer. | Raise the file limit to 16 MiB and the rows to 500000 (the memory test grows to `-Xmx128m`); a delta-time columnar form; a producer-side downsample (one row per 100 ms with the worst frame) defined in the format. |
| PB-3 | **The budget is carried by the capture** (`budget`, 3.1): per scene members over a `default`, written by the producer's exporter from the developer's own budget file. | Yes. One self-contained file, no second discovery rule, no REST or database change, and a finding always shows the limit it was judged against. | A separate `*.perf-budget.json` in the input, shared by several captures (additive in a later minor, needs a discovery and merge rule); the budget in the project's settings (an edit screen, a REST and database change, and a run is no longer reproducible from its input alone). |
| PB-4 | **Sustained low FPS is measured on a 500 ms window average**, not frame by frame (4.3). | Yes: a per-frame rule misses a scene that averages 40 FPS with jitter, while a single hitch does not look like a second of slowness. The cost is the documented offset of the first frame (4.10). | Per-frame slowness with a merge tolerance (false positives on alternating fast and slow frames); a fixed one-second grid (quantises small captures, depends on where the scene starts); a configurable window (a property that changes the definition of a measurement, which D7 forbids). |
| PB-5 | **Defaults without a budget:** 30 FPS for 1000 ms, a frame over 100 ms is a spike and none is allowed (four backend properties). **No default draw-call, memory or growth limit.** | Yes. A frame-time budget has a near-universal meaning; the other numbers depend on the game and the hardware, so those rules run only when the developer names them. | Defaults for draw calls and memory (guesses that raise false findings); every rule off without a budget; `maxSpikes` above 0 by default (a tolerance that hides hitches in a short capture). |
| PB-6 | **The draw-call ceiling is judged on the 95th percentile**, the peak is a statistic. | Yes: a loading frame does not fail a scene, a scene over the ceiling one frame in twenty does. | The maximum (noisy); a stretch rule like 4.3 (more code for the same signal); a configurable percentile. |
| PB-7 | **Memory growth** is a rate per minute within one visit, from the medians of the first and last tenth, judged only when the budget names `maxMemoryGrowthMiBPerMin`; a visit needs 300 frames and 30 s. | Yes: it finds leaks without a default that would flag every streaming game, and the medians resist a spike. | A linear regression (heavier to specify and to prove exact in integers); growth over the whole capture; a default limit. |
| PB-8 | **Severities:** `medium` for a broken budget, `high` only when it is broken by a lot (a scene under half its FPS budget, a freeze of 500 ms or more, draw calls 50 percent over the ceiling, memory 25 percent over, growth over four times the limit), `high` for an unreadable or invalid capture, `medium` for a lost capture stretch (`capture_gap`) and a scene that was never reached, `low` for frames before the first marker. | Yes. The constants are part of the module version, so tuning one is a minor of the module. | All `medium`; the severe levels as properties (more configuration, more variation between machines). |
| PB-9 | **Gaps and uncaptured scenes are findings** (`capture_gap` over 250 ms inside one visit, `scene_not_captured`), because a budget that was not checked must not look like a budget that passed. | Yes. | Statistics only (a clean report on a capture that lost the interesting minute). |
| PB-10 | **A marker or budget entry that names an undeclared scene makes the capture invalid** (`invalid_reference`), and time going backwards is `time_order` (invalid) rather than a sorted warning. | Yes: a typo in a budget must not silently disable it, and a producer bug that scrambles time would change which scene a frame belongs to (the same stance as IS-14). | A finding and the entry ignored; stable sort with a warning. |
| PB-11 | **The result document is a summary** (6 captures, 3 scenes each, a 16-slot strip, 4 stretches, nesting of exactly 8 levels; the worst case, computed by the test, is 56888 bytes of the 64 KiB, with 1670 values and 8 levels, and the test asserts the three), which the UI draws as a heatmap of stretches and a per-scene timeline. **Historical comparison** between runs and a **raw frame series endpoint** are out of 0.1. | Yes: the 64 KiB channel cannot hold frames; the documents of the UI task can compare two runs by reading two results. | A paged series endpoint and table now (a second copy of up to 1.5 million rows to keep in step and delete with the run); a stored history per project (a new data model). |
| PB-12 | **No approved contract is changed incompatibly; REST 0.5.0 is an additive minor of the backend's own contract.** The module is a new module id (`performance_budget`) that reuses `moduleIds` (REST 0.4.0), the result endpoint, the AI report operations and the properties clause of `docs/module-interface.md` 0.1.6 as they are. What is **added** is REST 0.5.0 (a minor, in the backend lane's own contract): eleven finding codes and their params in `FindingCode` and `Finding.params`, the schemas `PerformanceBudgetSummary` and its parts and `PerformanceBudgetResult` in the `ModuleResult` `oneOf`, the instruction id; and, for consumers, texts in the frontend locale files (`findings.<code>.title/description/remediation` and `values.capture_problem.<value>` in every shipped locale: `en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`, `docs/i18n.md`). | Yes. If the owner prefers the new module to bump `docs/module-interface.md` (for instance to add a nearest-rank percentile helper to the module kit), that is a separate additive patch and not required by this document. | Folding the module into `input_sequence` (a different meaning of "capture", a larger result document); a generic "metrics" module. |
| PB-13 | **Engine neutrality:** no engine adapter or capability and no import of a profiler's own files. The producer writes this format, with the snippets of 8.7 as guidance. | Yes: the first version needs no engine knowledge, as the manifest decided for engines in 0.1 (`DECISIONS.md` #35). A later task may add a converter script (outside the backend). | A converter for Unity's profiler recordings or Unreal Insights traces (untrusted binary parsers, a large attack surface); an adapter per engine. |
| PB-14 | **Analyzing never executes anything.** No replay, no headless run of the game, no reading of a binary; a capture is judged as data, and a capture does not prove what hardware produced it (`DECISIONS.md` #49). | Yes. | A harness that drives a build to produce captures (a different product; any such feature needs its own decision first). |
| PB-15 | **The AI summary** reuses the three operations of REST 0.3.0 by module id and changes no endpoint (only the instruction id and `aiReport`); it asks for hypotheses marked as such, never a command or code; the 16-value shape of the scene is sent as 16 integers of milliseconds so the model can see a plateau or a recurring peak; and the preview shows all of it before anything is sent. | Yes, as for Input Sequence. | A separate endpoint; an automatic summary at the end of a run (a surprise upload and cost). |
| PB-16 | **Names and units:** the module id `performance_budget`; the file suffix `.perf-capture.json`; the format name `shipcheck.perf-capture`; `ft` in microseconds, memory in bytes, params in whole milliseconds and bytes, FPS as a whole number (the floor). | Yes. | A different suffix (`.perf.json`); milliseconds with decimals (rounding and a float risk). |

## 11. Delivery

A proposal for the coordinator, split the way B10 and B11 split Input Sequence (the format and the structure first, the rules next, then the interface and the UI); the task IDs are the coordinator's to assign, so P1 to P5 below are placeholders (B13 is this documentation task only). Nothing is started before the owner approves this document.

| Task | Lane | Delivers | Does not |
| --- | --- | --- | --- |
| **P1, format and parse** | backend | This format, approved first; REST 0.5.0 merged into `docs/api.md` and `docs/api.openapi.yaml` behind pending sets (all eleven codes, the param schemas and the result schema published whole, as 0.3.0 and 0.4.0 were), its entry in `ModuleResult`; the module bean with its descriptor, discovery PB1, `appliesTo`, `selfCheck`, the parse and validation PB2 on `SafeJson`, the model PB3 (scenes, visits, unscoped frames), the codes `capture_invalid`, `capture_empty`, `captures_not_analyzed`, `frames_without_scene`; the file-level result document with every statistic `null` and `thresholds` `null`; the golden, parser, hostile, memory, discovery and result-size tests; its acceptance test. | The rules PB4 to PB8, the four properties, the AI summary. |
| **P2, rules** | backend | PB4 to PB8, the seven rule codes and their severities, the four properties and their validation, the statistics and `thresholds` of the result document, the sample captures as golden files with their sizes and hashes written into 8.2; the windows, rules, budget-resolution and property tests; its acceptance test. | New file formats. |
| **P3, AI summary** (small, may be folded into P2) | backend | `ReportEnricher` of the module, the facts, the instruction `performance_budget.report/1`, the golden prompt, the worst-case test; `GET /modules` says `aiReport` true. | A new endpoint. |
| **P4, UI** (frontend lane, after the REST client is regenerated) | frontend | The Performance Budget results screen: per-scene cards with the statistics, a heatmap of the stretches from `lowFps.spans`, a frame-time timeline from `strip`, the budget in force beside each number, the findings list with the first frame and time, the AI summary with its preview; the texts of the new codes in every shipped locale (`docs/i18n.md`); the module choice in the new-run form already exists for `moduleIds`. | A raw-series view; a replay. |
| **P5, samples and end-to-end** (infra lane) | infra | `make samples` also writes `perf-complete`, `perf-broken` and the wrapped zip, by script from 8.2 (and the hostile files of 8.6); the sample expectations; the smoke of the full flow; the end-to-end UI test (run on each sample with each module, the findings against the expected codes, screenshots) and the plan for the test-only MCP tester. | Product code. |

Order and dependencies: the format is approved first; P1, then the infra samples script of P5 (it needs only this document), can run in parallel with the frontend's generated client after REST 0.5.0 is merged; P2 comes before the UI of P4 is wired to real numbers; P3 and the UI's AI panel come last. The coordinator adds the CHANGELOG, ROADMAP and `SECURITY.md` lines with each task and the contract bump (`docs/api.md` 0.5.0, the text rows "Texts the frontend must provide") with P1.
