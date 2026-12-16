# Input sequence format and the Input Sequence module

| | |
| --- | --- |
| Version | **0.1.0** (format version **1**) |
| Status | **approved** (B10 stage 1, 2026-12-15, by the coordinator under the standing instruction after one review pass, `DECISIONS.md` #41 to #43; the owner ratifies at the end of wave 5). **B10 implements** the discovery, the strict parse, the three structure codes, the nullable result document and the thresholds as backend properties (stage 2); **B11 implements** the rules, the statistics and the AI summary (done, 2026-12-16: the sample sessions of section 8 give exactly the findings and the result documents written there, and the pending sets of the contract tests are empty). |
| Owner | backend lane (B10) |
| Consumers | backend (B10, B11), the sample recordings of X3, the Input Sequence UI of F4 (the timeline and the curve charts), the AI summary of B11 |
| Module | id `input_sequence`, version `0.1.0`, `moduleApi` `0.1` (`docs/module-interface.md` 0.1.6) |
| Related | `docs/api.md` 0.4.0 (the REST additions and the finding catalogue of this module), `docs/module-interface.md`, `docs/manifest.md` (the model of this document, and the parse profile of 3.1 that this one reuses), `docs/api.md` ("Ingestion", "Findings", "Param naming rules"), `docs/i18n.md`, `SECURITY.md` ("Analyzed inputs", "AI"), `DECISIONS.md` #8, #9, #10, #34 to #40 |

"Must", "never" and "may" are normative. Only the backend lane edits this file. A change after approval bumps the version, and the coordinator opens follow-up tasks for the consumers.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-15 | First draft: the recording format, its discovery, the strict parse limits, the rules of the module (axis consistency, dead zone, response), the finding codes and params, the result document, the AI summary, the sample recordings that X3 turns into fixtures. Revised after the review of the same day: file limit 8 MiB like the manifest and the real memory peak of the reader (3.7), `too_many_items` read after the version check (3.8), the greedy partition into holds (4.2), a failed read is `unreadable` (2, 3.8), the rules that look at a gamepad only (4.3), the cut order of the AI facts (6), "Known limits" (4.10), the settled choice of modules (2.1). |

## 1. What this is

An **input sequence** is a recording, written by a game (or by a test harness that drives it), of what a player's devices did and, optionally, of what the game then used. It names its devices (a gamepad, a keyboard, a mouse) and their controls (sticks, triggers, buttons), and lists timestamped values. The **Input Sequence module** (`input_sequence`) reads such recordings from the input of a run and reports where the controls would feel wrong: a dead zone that swallows too much of the stick, a stick that leaks resting noise into movement, an axis that does not reach as far in one direction as in the other, a stick whose two axes disagree, a game that answers a press late or not at all.

It is the second module of the MVP (`docs/modules.md`, #1 "Controller sensitivity curve and dead zone validator" and #5 "Sequence capture"; `docs/SPEC.md` section 3). The recording is the **data of a test session**, not a build: the module needs no engine knowledge and works on every engine and on `generic` (`DECISIONS.md` #10).

**What it does not do.**

- It does not execute, load or modify anything of the input, and it does not replay a recording into a game. The "basic replay" of `docs/SPEC.md` section 3 is **not** part of B10, B11 or F4: the UI draws a timeline and curves from the result document (section 5.2); a replay player is a later task (decision IS-13).
- It does not produce recordings. How a game writes one (a few lines in the input handler, or a harness) is the producer's choice; section 8.1 shows what a recording looks like.
- It does not need AI. Every finding, severity and number below is a rule. The optional AI summary (section 6) is an explanation written afterwards, on demand.
- It does not authenticate a recording: it judges what the **recording says**, not what a device can really do. A stick that never reached the edge in the recording has not been shown to be unable to. Findings say "the recording shows"; the rules therefore need **evidence** (a minimum number of rows or samples, section 4) and say nothing without it. "Not enough data" is a statistic, never a finding.
- It does not compare recordings with each other, and it does not keep a library of reference profiles. Each file is judged on its own; comparing two profiles is two recordings in one run, read side by side by the UI (decision IS-3).
- It does not read mouse deltas, keyboard repeat, touch or motion input, and it does not know key layouts (decision IS-13). A mouse axis is given as a normalised axis (section 3.4).

**What a recording must hold to be worth analysing** (guidance for producers, not a rule of the module). Axis consistency needs the **raw** rows only (`events`). Dead zone and response need the game's **applied** rows too (`applied`): what the game's logic used after its own dead zone, curve and smoothing. Dead-zone evidence comes from the stick held steady for a quarter of a second or longer at many values (a calibration sweep, a harness that steps the stick); response evidence comes from presses and steps (a button, a trigger, an axis that jumps from rest to full). A recording made only of hand movement gives reach and asymmetry and little else.

## 2. Where the recordings are

A recording is a file **inside the input** (the folder, or the zip) whose **last path segment ends with `.input-sequence.json`** and has a non-empty stem (`session1.input-sequence.json`; `.input-sequence.json` alone is not a candidate). The match is case-sensitive: `Session1.Input-Sequence.JSON` is not a candidate. A path with a segment `__MACOSX`, or whose last segment starts with `._`, is **not** a candidate either (the resource-fork files that macOS adds to a zip are not recordings, and the manifest module ignores `__MACOSX` for the same reason). It may be at **any depth** (recordings are usually collected in a folder of their own), so a build with a `Saved/Input/` folder and a folder of nothing but recordings are both fine. No wrapper-folder rule applies (unlike the manifest, nothing here is relative to a build root).

**Discovery (rule IS1).** A **candidate** is an entry of the inventory (`InputFiles.entries()`), or an entry of `InputFiles.skippedEntries()` (the ingestion did not read it), that matches the name rule above. For a skipped entry the module first normalises its name as `docs/manifest.md` 2 ("Names of skipped entries") does: every `\` becomes `/` and a segment `.` is dropped; a name that is absolute (a leading `/`, a drive prefix such as `C:`), contains `..`, has an empty segment (`a//x.input-sequence.json`) or has more than 1024 code points matches nothing, because it could not be the `location.path` of a finding (`docs/api.md`, "Entry names"). Two spellings of one path count as one candidate (the smallest reason). The scan is linear in the number of entries (at most 200000).

| Candidates | Result |
| --- | --- |
| none | The module does not apply (2.1). The row is `skipped`, nothing is emitted, there is no result document. |
| one to six | Each is read and judged (sections 3 and 4), in the ordinal order of the path. |
| more than six | The first six in ordinal order are judged; one finding `input_sequence.sequences_not_analyzed` (`medium`) says how many there were (`maxSequences` 6, `sequencesTotal`). The module never stops silently. |
| a candidate that is only a skipped entry | `input_sequence.sequence_invalid` with `sequenceProblem` `unreadable` and `sequencePointer` `""`, `location.path` that name (state `invalid`, 5.2). It counts among the six. |
| an inventory candidate whose **read fails** | The same finding (`unreadable`, `""`, state `invalid`): an `IOException` (also the reader's "the file grew", "the file shrank" and "the file vanished"), a size that differs from the inventory's, or **any other exception** except the cancellation of the run (which is never caught). Only that recording is lost: the others are judged and the result document is written, as for a manifest that cannot be read (`docs/manifest.md` 4.4). |

**One or several per input.** Several recordings in one run are normal (two controller profiles, three play sessions, a keyboard and a pad). Each is judged **on its own** and its findings have its path as `location.path`. A bound of six keeps the result document within the 64 KiB of the result channel (5.2) and the work within the 300-second budget.

**Relation to the build manifest.** None. The two modules are independent (`docs/module-interface.md`, M6): a build with a manifest and recordings in it is checked by both; `build_integrity` sees a recording as an ordinary file (it is an `unexpected_file` when the manifest has `unexpected.report` true and does not list or ignore it). The file `shipcheck.manifest.json` is never a candidate here and a recording is never a manifest candidate there.

### 2.1 When the module runs

`appliesTo` is true when the input is a `folder` or a `zip` (`inputKinds` of 0.1) and **at least one candidate exists** (an inventory entry or a skipped entry that matches IS1). Otherwise the row is `skipped` and nothing is emitted: **a run on a build with no recording gets no Input Sequence finding at all**, which is the opposite of `build_integrity`, which says `manifest_missing` on every non-empty input (`docs/manifest.md` 2.1). The reason is the one that module's own text gives: the point of that module is to say that a build was not checked, while a project without recordings has nothing to report here.

**Settles the open point of `docs/manifest.md` 2.1 (BI-12), by decision IS-2 (accepted by the owner's coordinator, 2026-12-15).** A run on a folder of recordings **still** gets `build_integrity.manifest_missing` (`high`) unless the user leaves that module out. The additive, optional `moduleIds` member of the run request (`docs/api.md`, `POST /projects/{projectId}/runs`) names the modules to run. **Absent (a `NULL` column in the run's row) means every module, exactly as in 0.3.0**, so nothing that exists changes. Present, a module that is not named gets a row `skipped`. **A module that is named and does not apply is not silent either:** `["input_sequence"]` on a folder with no recording gives the module's row `skipped` with the existing semantics of `appliesTo` false (the row is there, it has no finding and no result), and the run completes. `appliesTo` of `build_integrity` is **not** changed (a module that knew another module's file names would break M6). The choice in the new-run form belongs to F4.

`selfCheck` (start-up) parses a constant one-row recording with `SafeJson`, runs the integer percentile and the decimal reader on constants, and compares the results with constants; a failure makes the module `unavailable`, explained in the local log. It reads nothing outside the program.

## 3. The format

### 3.1 The JSON profile

A recording is one JSON document, [RFC 8259](https://www.rfc-editor.org/rfc/rfc8259), read with **the strict profile of `docs/manifest.md` 3.1, unchanged**: UTF-8 decoded by a decoder that reports what it cannot decode (one leading byte order mark skipped; UTF-16/UTF-32 byte order marks, NUL bytes, invalid sequences and escaped lone surrogates are `encoding`), exactly JSON syntax (`syntax`, with `location.line`; an empty or white-space-only document is `syntax` on line 1; a top-level value that is not an object is `wrong_type` with pointer `""`), 1-based line numbers (LF, CRLF and a lone CR each end a line), duplicate member names refused at every level (`duplicate_key`, the pointer of the second one), strings counted in code points after unescaping (more than 1024 is `too_long`; a control character inside a string is `invalid_value`), and numbers delivered as **text** and never converted before they are checked. The reader is `SafeJson` of `io.shipcheck.backend.module.parse` with the limits of 3.7; no second parser exists.

The profile differs from the manifest's in the numbers only, because a recording needs decimals:

| Where | Grammar (checked on the text, then converted exactly; anything else is `invalid_value`, a non-number is `wrong_type`) |
| --- | --- |
| `formatVersion`, `t`, `d`, `c` | A non-negative integer written as digits: no sign, fraction, exponent or leading zero, at most 16 characters, at most 2^53 - 1. |
| `v` | A decimal, `-?(0\|[1-9][0-9]*)(\.[0-9]+)?` with **at most 6 digits after the point** and at most 16 characters: no exponent, no `+`, no leading zero. `-0` is 0; `1.0` and `1.000000` are 1. The value is converted **exactly** to an integer count of millionths (`0.123456` is 123456) by shifting the text, never through a floating-point number (D5). |
| inside an `x-` member | Skipped unread (up to 1000 characters; longer is `too_long`). |

### 3.2 Top level

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `format` | string | yes | Exactly `shipcheck.input-sequence`. Else `invalid_value` (missing: `missing_member`). |
| `formatVersion` | integer | yes | Exactly `1`. Another non-negative integer is `unsupported_version`; a non-integer is `wrong_type`; missing is `missing_member`. |
| `recording` | object | no | Labels, 3.3. |
| `devices` | array of objects | yes | The devices and their controls, 3.4. 1 to 8 entries (`invalid_value` for an empty array, `too_many_items` over 8). |
| `events` | array of rows | yes | The **raw** input, as the device reported it, 3.5. May be empty. |
| `applied` | array of rows | no | The same rows for the value that **the game used** (after its dead zone, curve, smoothing). Default empty. Without it the dead-zone and response rules do not run (4.4, 4.5). |
| `x-...` | any | no | Ignored at every level of an object (top level, `recording`, a device, a control), for a producer's own notes. It still counts for the limits and for the duplicate-name rule. |

Any other member is `unknown_member`. **`format` and `formatVersion` are checked first**, as in the manifest: after the token-level checks, a wrong or missing one is that one finding and the read ends (a version 2 recording with new members is one `unsupported_version`, not twenty `unknown_member`).

### 3.3 `recording` (all members optional)

| Member | Type | Rule |
| --- | --- | --- |
| `name` | string | 1 to 120 code points. A label for the UI (plain text, untrusted). |
| `profile` | string | 1 to 120 code points. The input profile under test ("aggressive dead zone"), so two recordings can be told apart in the UI. |

No rule uses them. A string outside the length is `invalid_value`; any other member is `unknown_member`.

### 3.4 `devices[]` and `controls[]`

A **device** is `{ "id", "kind", "controls" }`; its **index** (its position in `devices`, from 0) is what the rows use. A **control** is `{ "name", "type", "stick"? }`; its index is its position in its device's `controls`.

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| device `id` | string | yes | `^[a-z][a-z0-9_]{0,31}$`, unique in the file (`duplicate_name` otherwise, the pointer of the second one). The **identity** of a device is this id; findings and the result name a device by it. Producers map their own device names (`DualSense Wireless Controller`, `xbox-1`) to such an id; the module never guesses a vendor or a slot. |
| device `kind` | string | yes | `gamepad`, `keyboard` or `mouse`; else `invalid_value`. |
| device `controls` | array of objects | yes | 1 to 64 (`invalid_value` if empty, `too_many_items` over 64). |
| control `name` | string | yes | `^[a-z][a-z0-9_]{0,31}$`, unique in its device (`duplicate_name`). `left_x`, `trigger_r`, `space`, `mouse_left`: the producer's choice. |
| control `type` | string | yes | `axis` (signed, -1 to 1), `trigger` (0 to 1) or `button` (0 or 1). A `keyboard` has `button` controls only; a `mouse` has `button` and `axis` (a normalised movement or wheel axis); a `gamepad` has all three. Else `invalid_value`. |
| control `stick` | string | no | `^[a-z][a-z0-9_]{0,31}$`; only on an `axis`. Exactly **two** controls of a device that share a label form a stick (the first declared is its x axis, the second its y axis); a label used once or more than twice is `invalid_value` (at the lone control, or at the third). Used by rule 4.3 only. |

### 3.5 Rows

`events` and `applied` hold **rows**: a row is a JSON array of exactly four numbers, `[t, d, c, v]`.

| Item | Meaning |
| --- | --- |
| `t` | Time in **microseconds**, an integer (3.1). The unit is fixed, so a recording needs no unit member and the same number never means two things. |
| `d` | The index of a device in `devices`. Out of range: `invalid_reference`. |
| `c` | The index of a control of that device. Out of range: `invalid_reference`. |
| `v` | The value, a decimal (3.1). `axis`: -1 to 1; `trigger`: 0 to 1; `button`: exactly `0` or `1` (an integer, no fraction). Anything else is `invalid_value`. |

A row that is not an array is `wrong_type`; an array of another length is `invalid_value` (pointer: the row); an item that is not a number is `wrong_type` (pointer: the item). A row is a **change**, a **sample** or both: a producer may write a row for every change, for every frame, or any mix. The dead-zone and response rules do not care (4.2 and 4.5 define them on "the row in force at a time" and on steps); **the reach rules of 4.3 count rows**, as evidence that the control was moved, and say so: a producer that logs only changes reaches the minimum of 20 active rows by moving the stick more, and a recording with fewer rows simply has no reach finding.

**Order.** Within one array, `t` never goes backwards: a row whose `t` is smaller than the row before it is `time_order` (pointer `/events/12/0`). Equal times are legal and keep array order (the later row is the later state). The two arrays are independent: `applied` has its own order and no relation to `events` is checked. Rows of different controls interleave freely.

### 3.6 Normalisation

All of it is done once, when the document is read, and what the rules see is integers only (D5):

| What | Rule |
| --- | --- |
| Time | `t` in microseconds. The **origin** is the smallest `t` of both arrays; times in the result are relative to it (a recording that starts at 1000000 is the same as one that starts at 0). `last` is the largest `t` of both arrays; the **span** is `last - origin`. `durationMs` is the span rounded half up to milliseconds. |
| Values | Millionths (`v` as an integer, -1000000 to 1000000). A **permille** is `pm(x) = abs(x) / 1000`, integer division (truncated): `0.8` is 800, `0.9999` is 999. A button is 0 or 1000000. |
| Devices and controls | By index inside the file (the row's `d` and `c`), by `id` and `name` outside it (findings, result). The order of a list in the result is the declaration order. |
| Row identity | A row has no id. "The row in force at time T" is the last row of the series (one control of one array) with `t <= T`, in array order; there is none before the first. |

### 3.7 Limits

Constants of the module version for the parser (they never depend on memory, disk or time). A violation is `sequence_invalid` with the `sequenceProblem` shown; a limit is a refusal, not a truncation.

| Limit | Value | `sequenceProblem` |
| --- | --- | --- |
| File size | **8 MiB** (8388608 bytes), the manifest's limit. Checked from the inventory's `sizeBytes` before reading, and again on the bytes read. | `too_large` |
| Nesting depth of arrays and objects | 6 (the top-level object is 1, a row is 3) | `too_deep` |
| Devices | 8 | `too_many_items` |
| Controls per device | 64 | `too_many_items` |
| Rows | **500000** in `events` and `applied` together (per recording; 3000000 in a run, because six are judged) | `too_many_items` |
| Any string, any member name | 1024 code points | `too_long` |
| Reported content-level violations | 20, then one more finding with `sequenceProblem` `more_problems` (pointer `""`) and the read ends | `more_problems` |

**The file limit is 8 MiB, and the row cap is reachable.** A row takes 10 bytes at the least (`[0,0,0,0],`) and about 24 in a real recording (`[12345678,0,3,-0.123456],`), so 8 MiB holds between about 350000 and 838860 rows. The cap of 500000 is therefore a limit that a compact file can reach, which is why it exists, and not a number that the size limit makes unreachable. It is counted over both arrays together because it bounds what is **held** (one set of primitive arrays for the rows of both) and the work of the rules; a cap per array would allow twice the memory for the same file. The pointer of `too_many_items` is the array in which the total was passed (`/events` or `/applied`).

**Memory, measured against what `SafeJson` really does** (`SafeJson.open(byte[], Limits)`). It receives the whole file as a `byte[]` (N bytes, at most 8 MiB), decodes it with a `CharsetDecoder` into a `CharBuffer` (about N chars, **2N bytes**), and copies that into a `String` (N bytes if every char is Latin-1, **2N bytes** otherwise). At the moment of `toString()` the three are alive: **the peak is about 4N bytes for Latin-1 text and 5N for other text, 32 to 40 MiB for the largest file**, and during the parse the bytes and the string stay alive (3N, 24 MiB at most) beside the row arrays. The row arrays hold, as primitives, an 8-byte time, two 1-byte indexes and a 4-byte value per row, about 7 MB at the cap; no generic tree is ever built. A file is read, judged and released before the next one is opened, so the peak of a run is that of its largest file, not the sum; inside one file, each of the three readings of `RecordingReader` lets go of its `SafeJson` reader (and with it the decoded text) before the next one decodes the file again, so two decoded texts are never alive together. **The memory test of B10 is sized from this:** a child JVM with `-Xmx64m` (5N for the largest file, 40 MiB, plus the row arrays, 7 MB, plus 16 MiB of margin for the module, the sink and the JVM) runs the hostile fixtures (an 8 MiB file of valid compact rows, the same file with one character outside Latin-1, which is the 5N case, an 8 MiB + 1 file, 500001 rows, the deepest and the longest names) and must end in findings; the **control** run of the same fixture with `-Xmx24m` must fail with `OutOfMemoryError`, which proves that the heap cap is what the test says it is (`ingest/IngestMemoryTest` does the same). B10 may raise the 64 only with the arithmetic written in the test, and a change of `SafeJson` that lowers the peak (decoding in chunks) lowers it in a patch of this document.

**Time.** The cost of a hostile file is the cost of reading its bytes and its rows, all linear: the decode of at most 8 MiB, one pass over at most 500000 rows (the explicit cap, 3000000 in a run), and the rules of 4.8, each row visited a constant number of times. That is a few seconds at the worst in a normal JVM (B10's performance test reads a 500000-row file and asserts a generous bound of 30 seconds, so a quadratic implementation is caught). The module calls `cancellation().throwIfCancelled()` before each file, and the reader inside each of its three readings every 8192 tokens (a row is at least six tokens, so at least every 10000 rows), and the **module timeout** of the core (300 seconds, `docs/module-interface.md`) ends a module that does not finish: it is `failed` with `core.module_failed` `timeout`, as for any module. The module never reads a clock.

### 3.8 How a document is read, and how it fails

1. The module reads the file with `InputFiles.readUpTo(entry, 8 MiB + 1)` and parses it with `SafeJson` (`SafeJson.open(bytes, limits)` with `maxBytes` 8 MiB, `maxDepth` 6, `maxStringCodePoints` 1024), the way the manifest is read. **A read that fails** (an `IOException`, a size other than the inventory's, any other exception except the cancellation of the run) is `sequence_invalid` with `unreadable` and pointer `""`: the recording is `invalid`, the other recordings are judged and the result document is still written (section 2). A stream that measures the pointer of every event is slower than one that does not; if the implementation of B10 finds that 500000 rows are too slow it may add an option to `SafeJson` that builds a pointer only on demand (an additive patch of `docs/module-interface.md`).
2. **Token-level** errors (`syntax`, `encoding`, `too_large`, `too_deep`, `duplicate_key`, `too_long`) end the read at the first one: one finding, nothing else of this file is reported. The `sequencePointer` of these is `""`, except `duplicate_key` (the second member).
3. If the document is well formed, `format` and `formatVersion` are checked (3.2); a problem there is one finding and the read ends. **`too_many_items` is not token-level here (it is content-level, as in the manifest, `docs/manifest.md` 3.8)**: the reader counts the items as it goes, stops **storing** the items of an array past its limit (so memory stays bounded) and remembers the overflow, and the finding is reported in step 4, after this check. A version 2 recording with 600000 rows therefore always gets the one `unsupported_version`, never `too_many_items`.
4. **Content-level** errors (`unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `time_order`, `too_many_items`) are collected in two passes: the structure first, in document order (`recording`, `devices` and the other members), then the rows, `events` before `applied`, in row order (a row can only be checked once `devices` is known, whatever order the members have in the file). Up to 20, then `more_problems`, and the read ends. The pointer of `too_many_items` is the array that went over (`/devices`, `/devices/0/controls`, `/events` or `/applied`); the items that were stored (up to the limit) are still checked.
5. If there is any finding, the recording is **not used**: state `invalid`, and the rules do not run. A recording that is partly wrong would give confident but wrong results.
6. `sequencePointer` is an RFC 6901 pointer of at most **128 characters** (cut as the manifest's is): the wrong value, or the member that should have existed (`/devices`, `/devices/0/controls/1/name`, `/events/12/3`), `""` for the document as a whole.
7. **Stored order is canonical, not document order** (`docs/module-interface.md`): the findings of one file have the file as `location.path`, so they are ordered by `location.line`, then by their params as sorted JSON, that is by `sequencePointer` and then `sequenceProblem`, compared ordinally.

## 4. The rules

The module reads names, sizes and the recordings. It runs on the `analyze` of `docs/module-interface.md`: deterministic, no randomness, no environment, no network, no AI, no clock (it has no time bound: its work is bounded by the limits, 4.8). The same input, module version and configuration give the same findings, in the same canonical order (D1). All arithmetic is on integers (D5): a ratio is `a * 1000 / b` with integer division, a rounding to milliseconds is `(x + 500) / 1000`. Text is compared as code points (D4).

### 4.1 Steps

| Rule | Step | Emits | Task |
| --- | --- | --- | --- |
| IS1 | Find the candidates (section 2) and keep the first six. | `sequences_not_analyzed` | B10 |
| IS2 | Read and validate each (section 3). A recording with a problem ends here. | `sequence_invalid` | B10 |
| IS3 | Normalise (3.6), index the rows by control, and note empty recordings. | `sequence_empty` | B10 |
| IS4 | Axis consistency: reach, asymmetry, the two axes of a stick (4.3). Raw rows only. | `axis_asymmetric`, `axes_range_mismatch` | B11 |
| IS5 | Dead zone: the steady samples, the effective dead zone and the leak of resting noise (4.4). Needs `applied`. | `dead_zone_large`, `dead_zone_small`, `axes_dead_zone_mismatch` | B11 |
| IS6 | Response: the latency between a step of the raw input and the game's answer (4.5). Needs `applied`. | `response_slow`, `input_ignored` | B11 |
| IS7 | Write the result document (5.2). | | B10 (B11 completes the statistics) |

IS4 to IS6 run once per recording that is `ok`, on its own rows, and look only at that recording. A recording with no row at all in either array is `empty` and gets IS3's finding only.

### 4.2 Definitions that the rules share

For one control of one device, `R` is its rows of `events` (array order) and `A` its rows of `applied`. A **value** below is in millionths, and `last` is the largest timestamp of the recording (3.6).

- **Holds: a greedy partition from left to right.** Number the rows of `R` in array order, `1..n`. The first hold starts at row 1. A hold that starts at row `i` has the **base value** `v0` of row `i` and takes rows `i, i+1, ...` while they stay within the **steady band** of the base: `|v - v0| <= 20000` (20 permille, always measured from the base, never from the previous row, so a slow drift ends a hold). It ends before the first row `j > i` outside the band, and **the next hold starts at row `j`**, with row `j`'s value as its base. The holds therefore **do not overlap**, follow one another with no gap and cover every row exactly once. A hold starts at `t_i` and ends at `t_j`, or at `last + 1` for the last hold (the recording lasts through its last timestamp); its duration is `D = end - t_i`, and it is 0 when the rows have equal times. The partition is a function of `R` alone, so two implementations that follow these words agree.
- **Steady sample.** A hold of duration `D` gives one sample at `t_i + k * 250000` for each `k` from 1 while `k * 250000 < D`, **at most 40 per hold** (so a long hold counts as at most ten seconds). At a sample time `T` the pair is `(raw, applied)`: `raw` is the value of the row of `R` in force at `T`, `applied` the value of the row of `A` in force at `T`; if `A` has no row at or before `T` the sample is not a pair (it is not counted). The 250 ms is the **settle time**: it lets the game's answer arrive before it is read, so a game that answers within a quarter of a second is read at rest. The number of pairs is `steadySamples`. A sample has two **magnitudes**, `r = |raw|` and `a = |applied|`; a game that inverts an axis therefore reads the same.
- **Evidence.** A rule needs a stated number of samples or rows; "enough" is a constant of the module version (4.7). Below it the statistic is `null` in the result document and nothing is emitted.

### 4.3 Axis consistency (IS4, raw rows only)

**Which controls.** IS4 and IS5 look at the controls of devices of kind **`gamepad`** only. A `mouse` axis is a normalised movement or wheel axis (3.4), whose range depends on the producer's scaling and whose rest is not a stick's, so an asymmetry or a dead zone computed from it would be a guess; a `keyboard` has buttons only. For a control of another kind the statistics of IS4 and IS5 (`reach*`, `steadySamples`, `deadZonePermille`, `curve`) are `null` and no finding is emitted. IS6 (response, 4.5) looks at every kind, because a keyboard key, a mouse button and a pad button are all presses.

For each `axis` control with rows (`R` non-empty), with `max+` the largest positive value in `R` and `max-` the largest magnitude of a negative one (0 if none):

- `reachPositive = pm(max+)`, `reachNegative = pm(max-)` (statistics, also for a `trigger`, which has `reachPositive` only).
- An **active row** is a row with `|v| >= 100000` (100 permille). `activePositive` and `activeNegative` count the active rows with `v > 0` and `v < 0`.
- **`axis_asymmetric`** (`low`) when `activePositive >= 20` and `activeNegative >= 20` and `|reachPositive - reachNegative| > maxAsymmetryPermille` (default 100). The recording shows the stick pushed far in both directions and farther one way than the other.
- **`axes_range_mismatch`** (`low`), for each stick (3.4), when both axes have `activePositive + activeNegative >= 20` and `|reachX - reachY| > maxAxisGapPermille` (default 150), where `reach` of an axis is the larger of its two reaches. The recording shows both axes moved and one never got as far as the other.

Both are **weak evidence** about the device (a player may simply not have pushed that way), which is why they are `low` and need active rows in both directions or on both axes (decision IS-10). **The evidence is counted in rows, not in samples of time**, on purpose and consistently with 3.5: a row at or above 100 permille is a recorded fact that the control was there, however often the producer logs; a producer that logs only changes needs more movement to reach 20 rows, and a recording that has fewer has no reach finding (the reach statistics themselves need only one row).

### 4.4 Dead zone (IS5, needs `applied`)

For each `axis` or `trigger` control **of a `gamepad`** (4.3) that has rows in both arrays, take its steady samples (4.2). Let `nz` be the pairs with `r > 0`.

- **Evidence:** at least **20** pairs with `r > 0` (five seconds of steady input), and at least one of them with `a > 0`. Otherwise `deadZonePermille` is `null`, `curve` is `null` if there are fewer than 20 such pairs, and nothing is emitted.
- Let `P` be the smallest `r` among the pairs with `r > 0` and `a > 0` (the smallest steady input that the game answered), and `L` the largest `r` among the pairs with `a == 0` and `0 < r < P`, or 0 if there is none. **`deadZonePermille = pm(L)`**: the largest steady input that the game provably ignored while it answered a larger one. It is a **lower bound** of the dead zone (a game whose real dead zone is 0.50, held at 0.30 and 0.90 and nothing between, gives 300); an input that the game ignored above `P` (a pause, a menu) is not counted.
- **`dead_zone_large`** when `deadZonePermille > maxDeadZonePermille` (default 150): `medium`, and `high` when `deadZonePermille > severeDeadZonePermille` (default 250). The game ignored a steady input of that size.
- **`dead_zone_small`** (`medium`): let the **leaked** pairs be those with `0 < r <= restNoisePermille * 1000` (default 50 permille) and `a > 0`; when there are at least **10** of them the game turned resting noise into movement. `leakPermille` is `pm` of the largest `r` among them. This is the stick drift that a dead zone exists to remove.
- **`axes_dead_zone_mismatch`** (`medium`), for each stick, when both axes have a `deadZonePermille` and `|dzX - dzY| > maxDeadZoneGapPermille` (default 50): the dead zone is not the same on the two axes of one stick.
- **The transfer curve** (a statistic for F4): 16 equal buckets over the raw magnitude; the pair with `r > 0` goes to bucket `min(15, pm(r) * 16 / 1000)`, and bucket `i` of `curve` is the integer mean (floor) of `pm(a)` of its pairs, `null` if it has none. `curve` is `null` under the evidence above.

The constants and the thresholds are in 4.7. `leakPermille` and `deadZonePermille` use `pm` (truncation), so `restNoisePermille` compares with `r` in millionths exactly.

### 4.5 Response (IS6, needs `applied`)

For each control (`axis`, `trigger` or `button`) that has rows in both arrays.

- An **onset** is a row of `R` that is active (`|v| >= 500000`; a button at 1 is 1000000) whose **predecessor in `R`** is at rest (`|v| < 100000`) or does not exist: a step from rest to full in one row. A ramp that the producer logged as many small rows has no onset; the rule measures presses and steps, not smooth movement (decision IS-8).
- For an onset at `t`: if the row of `A` in force at `t` is active (`|a| >= 100000`) the onset is **unmeasured** (the game's answer is already up; not counted at all). Otherwise the **answer** is the first row of `A` with `t' >= t` and `|a| >= 100000`; the **latency** is `t' - t`. No such row, or a latency over **500 ms** (the window), makes the onset **unanswered**. The answer search uses an index of "the next active row of `A`" built in one pass, so the work is linear in the rows whatever the recording does.
- `onsets` is the number of measured onsets (answered plus unanswered), `unanswered` the others. With at least **5** answered onsets, `p50` and `p95` are the nearest-rank percentiles of the sorted latencies (`rank = ceil(p * n / 100)`, 1-based) rounded half up to milliseconds; otherwise they are `null`. `response` is `null` when `onsets` is 0.
- **`response_slow`**: `p95 > maxResponseMs` (default 100), `medium`, and `high` when it is more than twice the limit.
- **`input_ignored`** (`high`): `onsets >= 5` and `unanswered * 1000 / onsets >= maxUnansweredPermille` (default 200). The game did not answer one press in five.

The comparison is made on the rounded millisecond value, so a finding never shows a value that is not over its limit.

### 4.6 Findings and statistics; severity

A **finding** is emitted when a rule had its evidence and crossed its threshold; it always names the limit in force as a param, so it explains itself. A **statistic** is a number of the result document (5.2); "not enough data" is a `null` statistic and never a finding. A defect of the **file** (not readable, not valid, empty) is a finding of IS2 and IS3 and does not depend on thresholds.

| Code | Severity |
| --- | --- |
| `sequence_invalid`, `input_ignored` | `high` |
| `sequence_empty`, `sequences_not_analyzed`, `dead_zone_small`, `axes_dead_zone_mismatch` | `medium` |
| `dead_zone_large`, `response_slow` | `medium`, `high` above the severe threshold of 4.4 and 4.5 |
| `axis_asymmetric`, `axes_range_mismatch` | `low` |

Severity is deterministic and never comes from the AI (`docs/module-interface.md`, "Severity").

### 4.7 Properties and constants

Two kinds of numbers. A **property** is a quality bar the owner of a project may reasonably want to move (the definition of "too large" or "too slow"); it is a backend property (`shipcheck.input-sequence.*`, read like `shipcheck.build-integrity.*`: a system property or `application.properties`, not an environment variable; tests set them), and the value in force is in every finding it decides and in the result document (5.2). A **constant** is how much evidence is enough or how a quantity is measured; it is part of the module version, so a change of it is a change of the rules and bumps the module's minor version (D7).

| Property | Default | Meaning |
| --- | --- | --- |
| `max-dead-zone-permille` | 150 | `dead_zone_large` above this (4.4). 1 to 1000. |
| `severe-dead-zone-permille` | 250 | `high` above this. At least `max-dead-zone-permille`, at most 1000. |
| `rest-noise-permille` | 50 | The resting noise that should not move the game (`dead_zone_small`). 1 to 1000. |
| `max-asymmetry-permille` | 100 | `axis_asymmetric` above this difference of reaches. 1 to 1000. |
| `max-axis-gap-permille` | 150 | `axes_range_mismatch` above this difference of reaches. 1 to 1000. |
| `max-dead-zone-gap-permille` | 50 | `axes_dead_zone_mismatch` above this difference. 1 to 1000. |
| `max-response-ms` | 100 | `response_slow` above this p95. 1 to 500. |
| `max-unanswered-permille` | 200 | `input_ignored` from this share of unanswered onsets. 1 to 1000. |

A value outside its range stops the start with an error that names the property (as `BuildIntegrityPropertiesIT` does for the hashing limits).

| Constant | Value |
| --- | --- |
| Steady band | 20 permille |
| Settle time | 250 ms; at most 40 samples per hold |
| Active row (reach rules), rest level (response) and answer level | 100 permille |
| Onset level | 500 permille |
| Response window | 500 ms |
| Evidence | 20 active rows per direction or axis (4.3); 20 steady pairs with `r > 0` (4.4); 10 leaked pairs (4.4); 5 onsets (4.5) |
| Curve buckets, activity slots | 16, 48 |
| Recordings judged per run, controls described per recording | 6, 8 |

`docs/module-interface.md` 0.1.6 states that a threshold may be a backend property when the module's format document says so and the value in force is recorded; D7 as written ("thresholds are constants of the module version") allowed only the constant form.

### 4.8 Interaction with ingestion, and bounded work

- An **aggregate limit** that stopped the ingestion marks the input incomplete and the core skips every module but `core`: no Input Sequence result exists, and `core.files_limit_exceeded` or `core.bytes_limit_exceeded` says why.
- A **per-entry skip** removes the entry from the inventory but not from `skippedEntries()`: a skipped candidate is `sequence_invalid` with `unreadable` (section 2). Unlike `build_integrity`, this module has no "missing" finding, so an incomplete skip list (`skippedEntriesComplete()` false) changes no result and needs no finding: a recording that is not listed is a recording the module could not have judged anyway.
- A zip's wrapper folder and a folder input give the same findings for the same relative layout, apart from the prefix of paths.
- **A failed read** of an inventory recording is `unreadable` and does not stop the others (2, 3.8).
- **Bounded work** (time and memory: 3.7). At most 6 files of at most 8 MiB and 500000 rows each, each row read and visited a constant number of times (the holds, the samples and the onset search are linear; the 40-sample cap and the next-active index are what keep a hostile recording, a hold of 2^53 microseconds or 250000 onsets in one window, from costing more than its rows). The module calls `cancellation().throwIfCancelled()` at least every 10000 rows and before each file. Nothing depends on the clock, so a recording never makes the result machine-dependent; the 300-second budget of the module is a backstop that a legal input does not reach.

### 4.9 What B10 and B11 deliver

| Task | Delivers | Does not |
| --- | --- | --- |
| **B10** | This format (approved first); the REST 0.4.0 draft merged into `docs/api.md` and `docs/api.openapi.yaml` as 0.4.0 behind pending sets (all ten codes and the result schema published whole, as 0.3.0 was); the optional `moduleIds` member (IS-2, accepted: its validation, the column of the run's row, the core's step 3); discovery IS1, the parse and validation IS2, the model IS3, the codes `sequence_invalid`, `sequence_empty`, `sequences_not_analyzed`; the result document with the file-level members (5.2: `state`, `recording`, `devices`, `events`, `applied`, `durationMs`, `activity`, and per control `samples` and `appliedSamples`), every statistic of B11 as `null` and `thresholds` as `null`; the sandbox, golden, determinism and hostile tests; `B10AcceptanceTest`. | The rules IS4 to IS6, the properties of 4.7, the AI summary. |
| **B11** | IS4 to IS6, the seven codes, the eight properties and their validation, the statistics of the result document and `thresholds`, the AI summary (section 6: `ReportEnricher`, the facts, the instruction), the golden fixtures of the sample sessions; `B11AcceptanceTest` with the fake AI client. | New file formats. |
| **F4** | The timeline (`activity`, `durationMs`), the per-control curves and statistics, the findings list, the AI summary with its preview, the texts of the new codes (`docs/api.md`, "Texts the frontend must provide"). | A raw-series view (decision IS-11). |

The module is `0.1.0` in its release; the descriptor of B10's commit declares the three codes it implements and the contract tests keep the seven others pending, exactly as for `build_integrity` (`docs/module-interface.md` 0.1.4, note 5).

### 4.10 Known limits

The rules say what they measure, and these are the cases in which what they measure is not what a reader might assume. They are known and **not** fixed in 0.1.0; a finding never claims more than the recording shows (section 1).

- **One magnitude for both directions of an axis (dead-zone corner).** The dead zone of 4.4 uses `r = |raw|` and `a = |applied|` for the whole axis, so a game with different dead zones for the positive and the negative direction (or for the two corners of a stick) gets one number, the larger lower bound that the pairs prove. `axis_asymmetric` (4.3) speaks of reach, not of dead zone. Direction-wise dead zones are a possible later change of the statistics (an additive minor of the document).
- **A pause counts as an ignored input.** A steady input below `P` that the game ignored because the game was paused, in a menu or loading (not because of a dead zone) is indistinguishable in the recording from a dead zone, and it raises `deadZonePermille`. The rule has no notion of the game's state; a recording made for this check should not include pauses (guidance for producers, section 1). An input above `P` that was ignored is not counted (4.4), which limits, not removes, the effect.
- **A control that never answers any steady pair raises no dead-zone finding.** When `a == 0` in every pair of a control with enough evidence (a stick that the game never reads), `P` does not exist, `deadZonePermille` is `null` and `dead_zone_large` is not emitted: the recording proves that the game ignored every input but not that it answered a larger one. Response (4.5) says it with `input_ignored` when the control also has onsets (presses or steps); an axis without onsets has no finding at all.
- **Smooth ramps are not measured for response** (decision IS-8), and a recording that is made only of hand movement gives reach and asymmetry and little else (section 1).

## 5. What the module outputs

### 5.1 Findings

The catalogue (severities, params, locations) is the section "`FindingCode` catalogue (module `input_sequence`)" of `docs/api.md`. In short; `location.path` is the recording's inventory path, `location.line` is `null` except for `sequence_invalid` with `syntax`:

| Code | Severity | Params | Task |
| --- | --- | --- | --- |
| `input_sequence.sequence_invalid` | `high` | `sequenceProblem`, `sequencePointer` | B10 |
| `input_sequence.sequence_empty` | `medium` | none | B10 |
| `input_sequence.sequences_not_analyzed` | `medium` | `maxSequences`, `sequencesTotal` (`location.path` `null`) | B10 |
| `input_sequence.dead_zone_large` | `medium`, `high` | `deviceId`, `controlName`, `deadZonePermille`, `maxDeadZonePermille` | B11 |
| `input_sequence.dead_zone_small` | `medium` | `deviceId`, `controlName`, `leakPermille`, `restNoisePermille` | B11 |
| `input_sequence.axes_dead_zone_mismatch` | `medium` | `deviceId`, `stickName`, `xDeadZonePermille`, `yDeadZonePermille`, `maxDeadZoneGapPermille` | B11 |
| `input_sequence.axis_asymmetric` | `low` | `deviceId`, `controlName`, `reachPositivePermille`, `reachNegativePermille`, `maxAsymmetryPermille` | B11 |
| `input_sequence.axes_range_mismatch` | `low` | `deviceId`, `stickName`, `xReachPermille`, `yReachPermille`, `maxAxisGapPermille` | B11 |
| `input_sequence.response_slow` | `medium`, `high` | `deviceId`, `controlName`, `responseP95Ms`, `maxResponseMs` | B11 |
| `input_sequence.input_ignored` | `high` | `deviceId`, `controlName`, `onsets`, `unansweredOnsets`, `maxUnansweredPermille` | B11 |

No finding carries a sentence. The excerpt is always `null` (the module quotes nothing from a file). A device id and a control name are identifiers that the format limits to `^[a-z][a-z0-9_]{0,31}$`, so they are data and never text. The params are named for what they are, because a param name has one type and one meaning in the whole catalogue (`docs/api.md`, "Param naming rules"): `deviceId`, `controlName` and `stickName` are not `device` or `name`, and the values are permille or milliseconds in the name.

### 5.2 The result document (`input_sequence.summary/1`)

Findings are capped at 1000 per code and say nothing about what was fine, and F4 needs numbers to draw. The module writes one small document through the result sink of `docs/module-interface.md` (0.1.4) for every run in which it runs and ends `completed`, also when every recording is invalid. It is the `document` member of `GET /runs/{runId}/modules/{moduleId}/result`; the schema name is not a member of it.

```json
{
  "sequencesTotal": 2,
  "sequencesAnalyzed": 2,
  "thresholds": { "maxDeadZonePermille": 150, "severeDeadZonePermille": 250, "restNoisePermille": 50, "maxAsymmetryPermille": 100,
                  "maxAxisGapPermille": 150, "maxDeadZoneGapPermille": 50, "maxResponseMs": 100, "maxUnansweredPermille": 200 },
  "sequences": [
    { "path": "session-a.input-sequence.json", "state": "ok",
      "recording": { "name": "Racer calibration", "profile": "aggressive dead zone" },
      "devices": [ { "id": "pad", "kind": "gamepad", "controls": 4 } ],
      "events": 196, "applied": 140, "durationMs": 58132,
      "activity": [8, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 5, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 3, 4, 4, 4, 3, 5, 4, 4],
      "controls": [
        { "device": "pad", "control": "left_x", "type": "axis", "samples": 91, "appliedSamples": 59,
          "reachPositivePermille": 1000, "reachNegativePermille": 800, "steadySamples": 130, "deadZonePermille": 200,
          "response": null, "curve": [0, 0, 0, 15, 93, 171, 249, 327, 406, 484, 562, 640, 718, 796, 874, 968] }
      ],
      "controlsOmitted": 0 }
  ]
}
```

(Shortened to one control: the complete document of the sample is in 8.4.)

| Member | Meaning |
| --- | --- |
| `sequencesTotal`, `sequencesAnalyzed` | The number of candidates found, and how many were judged (`min(total, 6)`). Their difference is what `sequences_not_analyzed` says. |
| `thresholds` | The eight properties of 4.7 in force for this run (written by B11; it was **`null` in B10's commit**). |
| `sequences` | One entry per judged candidate, in the ordinal order of the path. |
| `path` | The inventory path (untrusted text, shown as plain text in a bidi isolate). |
| `state` | `ok` (read, valid, at least one row), `empty` (valid, no row in either array), `invalid` (a finding of IS2, or a skipped file). |
| `recording` | `{ name, profile }`, each a string or `null`; `null` for an `invalid` recording. Untrusted text. |
| `devices` | `{ id, kind, controls }` for each device (`controls` is the number declared); `[]` for `invalid`. No device label exists, so the document cannot be made long by one. |
| `events`, `applied` | The number of rows of each array (0 for `invalid`). |
| `durationMs` | The span (3.6) in milliseconds; 0 for `empty` and `invalid`. |
| `activity` | 48 counts of the rows of `events` per slot of the span: a row at `t` is in slot `min(47, (t - origin) * 48 / (span + 1))`. `[]` for `empty` and `invalid`. The timeline of F4. |
| `controls` | A summary of each control that has at least one row in either array, in declaration order (device, then control), **at most 8** (more are counted in `controlsOmitted`). `[]` for `empty` and `invalid`. |
| control `device`, `control`, `type` | Identifiers, as declared. |
| `samples`, `appliedSamples` | The number of rows of the control in `events` and in `applied`. |
| `reachPositivePermille`, `reachNegativePermille` | 4.3; `null` for a `button`, and `reachNegativePermille` `null` for a `trigger`. B11. |
| `steadySamples` | The pairs of 4.2 (0 when `applied` has no row of the control); `null` for a `button`. B11. |
| `deadZonePermille` | 4.4, or `null` without evidence (also for a `button`). B11. |
| `response` | `{ onsets, unanswered, p50Ms, p95Ms }` of 4.5, or `null` when no onset was measured; `p50Ms` and `p95Ms` are `null` under 5 answered onsets. B11. |
| `curve` | 16 integers or `null`, 4.4. B11. |

**What B10 writes.** Everything above is written by B10 except the members marked B11, which are `null` there (`thresholds`, `reach*`, `steadySamples`, `deadZonePermille`, `response`, `curve`): the document never says "0" or "fine" for what was not computed. **B11 fills them**: from B11 on a member is `null` only where 4.2 to 4.5 say "without evidence" or "not for this kind of control", and `thresholds` always holds the eight values.

**For an `invalid` recording** the entry is `{ path, state: "invalid", recording: null, devices: [], events: 0, applied: 0, durationMs: 0, activity: [], controls: [], controlsOmitted: 0 }`. The reason is the finding.

**Size.** The sink accepts at most 64 KiB of canonical JSON, 10000 values and 8 levels of nesting (`docs/module-interface.md`, M19). The document is built from bounded parts: at most 6 entries, each with a path (at most 1024 code points, 4096 bytes), two labels of at most 120 code points, at most 8 devices, 48 activity slots and 8 controls of about 420 bytes. **The worst case, built with the longest paths and labels of four-byte characters and the longest numbers, came out at 55849 bytes and 2106 values at depth 6 with every statistic of B11 present at its widest (48976 bytes, 1146 values and depth 5 for the same recording as the rules of B11 judge it), as printed by the test** (a figure of this text, not a constant of the code), below the limits with 9 KiB to spare. **The test computes it and does not hard-code it:** `InputSequenceResultSizeTest` builds the largest recording that the reader accepts (the limits of 3.7: longest labels, eight devices of 64 controls, 500000 rows in both arrays, a span of 2^53 - 1 microseconds), runs it through `Summary.of`, the production path that makes the entry of the document, for the first figure replaces the statistics of its controls by the widest ones that B11 can write (with the widest thresholds), for the second keeps the statistics of `Rules.analyze`, repeats the entry six times with the longest path, serialises it as the sink does and **asserts that it is below 64 KiB, 10000 values and 8 levels**, so a later change of a bound or of a member fails the test and not a run. The file limit of 3.7 does not enter the arithmetic (the counts of the document are at most 500000, six digits, whatever the file size, except `steadySamples`, at most 40 samples for each of 500000 holds, 20000000, eight digits; the test uses 99999999 for it). The reason for the bounds of six and eight (and not more) is exactly this arithmetic.

**What the document does not carry** is the raw series. F4 draws the timeline from `activity` and the curves from `curve`; a chart of the rows themselves would need a paged endpoint and a table of up to 500000 rows kept in step with the run, which is a possible later additive change (decision IS-11), not part of 0.4.0.

## 6. The AI summary (B11)

The module's results are complete without AI. The summary is an **explanation**, written when the user asks for it, **exactly as the Build Integrity report is** (`docs/manifest.md` 6): on demand, previewed (system message, instruction, facts), asynchronous, queued one at a time, plain text of at most 4000 characters, never changing a severity, with a deterministic result that is identical with AI off, unconfigured, slow or failing.

**It reuses the three operations that exist.** `GET /runs/{runId}/modules/input_sequence/ai-report/preview`, `POST .../ai-report` and `GET .../ai-report` are generic over the module id (`docs/api.md` 0.3.0); the module becomes eligible when its bean implements `ReportEnricher` (`GET /modules` then says `aiReport` `true`). **What changes in the contract: nothing but the instruction id** (`input_sequence.report/1`, a string already open in `AiReportPreview`, `AiReport`) and the module's row in `GET /modules`. The storage (`ai_report`), the worker, the preview function, the settings checks and the errors (`ai.not_available`, `ai_report.in_progress`, ...) are B9's and are not touched. B11 writes `ReportFacts`-like code in its own package (`modules.input_sequence`) and nothing else (`backend/README.md`, "For the next tasks").

- **What is sent: findings and counts, never files.** One `AiPrompt`: an instruction that is a constant of the module, and facts, which are data. They fit the caps of B5 (`max-facts` 50, `max-value-chars` 500, `max-data-chars` 12000) without raising any of them, in this order, so that when the renderer has to drop facts it drops the last:

  | Order | Fact label | Value (each at most 360 characters, cut by the module) |
  | --- | --- | --- |
  | 1 | `input` | `sequences=<analyzed>/<total>`, how many are `invalid` and `empty`, the device kinds (a sorted list without repeats), the totals of `events` and `applied`, the largest `durationMs`, and up to three `profile` labels (sorted, cut), as one line of `key=value` pairs |
  | 2 | `thresholds` | the eight values of `thresholds`, as one line |
  | 3 | `omitted` | `findings=N controls=M`: how many findings and described controls are **not** among the facts below |
  | 4 | `control1` ... `control10` | one fact per control that has at least one finding, then the rest in order, as `key=value` pairs in this order: `device`, `control`, `type`, the statistics that are not `null` (`dz`, `reach`, `steady`, `p50Ms`, `p95Ms`, `unanswered/onsets`) and, **last**, `file` (the path); the ten with the most findings, ties by file path, device, control |
  | 5 | `finding1` ... `finding16` | one finding each, as `key=value` pairs in this order: `severity`, `code`, the params in the alphabetical order of their names, and, **last**, `path`; the first 16 by severity (most severe first), then code, then path |

  **Cut order of a fact.** A value that is longer than 360 characters is cut **at the end**, at a code point boundary and with no marker, so the **last field is the one that loses characters**: the path (`file`, `path`), or the profile labels of `input`. Every other field is bounded (a code is at most 60 characters, an id and a control name at most 32, a number at most 16, a `sequenceProblem` at most 19 as one of its 17 values, a `sequencePointer` at most 128) and the fixed part of any fact is far under 360 characters, so **a long path can never push a param out of its fact**, and a param is never cut in the middle: the cut can only fall inside the final path or label.

  At most 29 facts of at most 360 characters: **about 11400 characters of JSON with the quoting for ordinary text** (29 x (360 + 35)), under the 12000 of `max-data-chars`. This is not a guarantee, because JSON escaping can grow a value (a quote, a backslash or a control character takes two to six characters, and a path is untrusted text): **the renderer of B5 is the guarantee**. It drops the last facts that do not fit and says `truncated` in the preview and in the report. A test builds the worst case, with paths made of characters that escape, and asserts that the request fits or `truncated` is true, and that the facts that remain are whole. No excerpt exists to be sent. Paths, labels, device ids and control names are file-derived text and travel only as fact values, which the renderer cleans, cuts and quotes as data between random delimiters (`SECURITY.md`: prompt injection); they are never part of the instruction.
- **The instruction** (constant `input_sequence.report/1`, English; the model is asked to answer in the user's UI language by the system message of B5, `en` or `pt-BR`, falling back to `en`):

  > You are helping a game developer read the result of an input check. The data block holds the facts of one check of recorded controller, keyboard and mouse input: the number of recordings, the thresholds in force, up to 10 controls with their measurements and up to 16 findings, each with a severity, a code and a path. Write a short report in plain text, at most 250 words. First, one sentence on whether the controls look ready to ship. Then, for each kind of problem, an estimate of how much it changes the way the game feels to a player (high, medium or low) with a one-line reason. Then, for each kind of problem, a suggested change to the input settings (a dead zone, a curve, a mapping); you may name a setting but you must not give a command or a code. Use only the facts given. If they are not enough to judge something, say so. Do not invent device or control names.

  Why 250 words: as in `docs/manifest.md` 6, B5 asks for at most 800 tokens and keeps 4000 characters, and a `ready` report must not be cut in the middle of a sentence.
- **Not in 0.1.0 of the module:** a per-finding opinion, a comparison of two recordings in words, an automatic summary.

## 7. Security

The requirements of `SECURITY.md` "Analyzed inputs" and "AI" that this module meets, and the test that proves each:

| Requirement | How |
| --- | --- |
| Never execute, load or modify the input | The module reads through `InputFiles` only; the sandbox test forbids processes, reflection, class loading, the file system, the network and the parsers of the JDK and Jackson databind. A recording is data: JSON has nothing to evaluate. |
| A hostile recording ends in findings, not a crash or a read outside the input | Section 3 is a list of refusals with hard limits (size, depth, devices, controls, rows, string length, duplicate names, encodings, number grammar). An index in a row is checked against the devices of the same file and never used to reach anything else; a name or id is a bounded token that is only ever compared and printed. Hostile fixtures: an 8 MiB + 1 file, an 8 MiB file of compact valid rows (the peak of the memory test, 3.7), 100000-deep nesting, a billion-element array header, 500001 rows, a name that occurs twice, a lone surrogate, UTF-16, a number of 5000 digits, a row with a device index of 2^53 - 1, a timestamp of 2^53 - 1 (a hold of that length: 40 samples), 25 problems (20 and a marker), 250000 onsets in one 500 ms window (linear work), 100000 identical rows, a symbolic link called `x.input-sequence.json` (skipped by the core as `symlink`, a finding here), seven candidates (six judged and a marker), and the worst-case result document (5.2). |
| Bounded work and memory | 4.8 and 3.7; a child JVM with a capped heap runs the hostile fixtures as `BuildIntegrityMemoryTest` does. |
| Untrusted text | Paths, labels, device ids and control names enter findings and the result as data that the sink validates and sanitizes; no sentence comes from a file; the UI shows them as plain text in a bidi isolate (`docs/api.md`, "Untrusted text"). |
| Not authenticated | The documents say it (1): findings say "the recording shows". |
| AI | Section 6: on demand, previewed, facts as data with random delimiters, plain-text output, no execution, no secret, off by default, deterministic result unaffected. |

## 8. Examples

These are what X3 turns into sample inputs. **The text of every file is generated by the script below, so that X3 and the tests reproduce the sizes and hashes byte for byte** (they were computed with `sha256sum` on the output of a reference implementation of this section). The samples are marked `-text` in `.gitattributes`, or stored only as the generated output of the script, so that the line-ending normalisation of `DECISIONS.md` #20 never changes a byte.

### 8.1 What a recording looks like

The smallest useful recording: one keyboard key pressed and answered 32 ms later (the file ends with one LF).

```json
{ "format": "shipcheck.input-sequence", "formatVersion": 1,
  "devices": [ { "id": "kb", "kind": "keyboard", "controls": [ { "name": "space", "type": "button" } ] } ],
  "events":  [ [1000000,0,0,0], [1500000,0,0,1], [1700000,0,0,0] ],
  "applied": [ [1000000,0,0,0], [1532000,0,0,1], [1732000,0,0,0] ] }
```

It is `ok` (3 + 3 rows, `durationMs` 732) and has no finding: one onset is below the evidence of 5, so `response` is `{ "onsets": 1, "unanswered": 0, "p50Ms": null, "p95Ms": null }`. A producer writes this from the game's input handler with a few lines per change.

### 8.2 The generated sessions

The generator is exact; all numbers are integers and a value is written as the shortest decimal (`fmt(p)` writes the permille `p` as `-?int` with a fraction of up to three digits and no trailing zero: `0`, `0.005`, `0.625`, `-0.8`, `1`). A session is described by a **profile**:

| Profile | `profile` label | `dzx` | `dzy` | `xpos` | `xneg` | `ypos` | `yneg` | `lat` (µs) | `blat` (µs) | unanswered presses |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `complete` | `calibrated` | 100 | 100 | 1000 | 1000 | 1000 | 1000 | 32000 | 32000 | none |
| `a` | `aggressive dead zone` | 200 | 100 | 1000 | 800 | 700 | 700 | 32000 | 32000 | none |
| `b` | `zero dead zone, laggy button` | 0 | 0 | 1000 | 1000 | 1000 | 1000 | 32000 | 130000 | 2 and 5 (0-based) |

```text
LEVELS = [5,10,15,20,25,30,35,40,45,50] + [75,100,125, ..., 1000]        (steps of 25 from 75)
f(p, dz) = 0 if |p| <= dz else sign(p) * ((|p| - dz) * 1000 // (1000 - dz))     (the game's answer, in permille)
T0 = 1000000; HOLD = 300000
emit(stream, t, c, p)  -> row [t, 0, c, fmt(p)]; for "applied" the row is dropped when p equals the previous applied value of control c
for c in 0..3: emit(events, T0, c, 0); emit(applied, T0, c, 0)
t = T0 + HOLD
sweep(c, dz, pos, neg):                                  # one stick axis, one stage per HOLD
    stages = [v for v in LEVELS if v <= pos] + [0] + [-v for v in LEVELS if v <= neg] + [0]
    for p in stages: emit(events, t, c, p); emit(applied, t + lat, c, f(p, dz)); t += HOLD
sweep(0, dzx, xpos, xneg); sweep(1, dzy, ypos, yneg)
t += HOLD
for i in 0..5:                                           # trigger_r, six pulses
    ti = t + 600000 * i
    emit(events, ti, 2, 1000); emit(applied, ti + lat, 2, 1000)
    emit(events, ti + 300000, 2, 0); emit(applied, ti + 300000 + lat, 2, 0)
t = t + 600000 * 6 + HOLD
for i in 0..7:                                           # button_a, eight presses
    ti = t + 600000 * i
    emit(events, ti, 3, 1000); emit(events, ti + 200000, 3, 0)
    if i not in unanswered: emit(applied, ti + blat, 3, 1000); emit(applied, ti + 200000 + blat, 3, 0)
rows of each array are sorted by t (stable)
```

Each file is the following text, then the rows of `events` one per line, `,` at the end of every line but the last of an array, then `],`, `"applied": [`, the rows of `applied` in the same way, `]`, `}`, and one LF. `<profile>` is the label of the table. The `events` row is `[t,0,c,v]`.

```text
{
"format": "shipcheck.input-sequence",
"formatVersion": 1,
"recording": { "name": "Racer calibration", "profile": "<profile>" },
"devices": [ { "id": "pad", "kind": "gamepad", "controls": [
{ "name": "left_x", "type": "axis", "stick": "left" },
{ "name": "left_y", "type": "axis", "stick": "left" },
{ "name": "trigger_r", "type": "trigger" },
{ "name": "button_a", "type": "button" } ] } ],
"events": [
[1000000,0,0,0],
[1000000,0,1,0],
...
```

| File | Size | SHA-256 | Rows (`events` / `applied`) |
| --- | --- | --- | --- |
| `session1.input-sequence.json` (profile `complete`) | 9050 | `983e22d3f60c4d927a051187e50fc361ce53b33efcd1fb4d55a186edc6683592` | 228 / 180 |
| `session-a.input-sequence.json` (profile `a`) | 7480 | `4aa208395bc8d93696f55552ddfc7c600599c82383b48a7d2791086f26c7c786` | 196 / 140 |
| `session-b.input-sequence.json` (profile `b`) | 9952 | `285894eb7b12b61654212bf0540c8ef42a69a0c60e76597f6c6579d8aa96350c` | 228 / 224 |

(The first rows of `events` of `session-a`: `[1000000,0,0,0]`, `[1000000,0,1,0]`, `[1000000,0,2,0]`, `[1000000,0,3,0]`, `[1300000,0,0,0.005]`, `[1600000,0,0,0.01]`; the last two of `events`: `[58900000,0,3,1]`, `[59100000,0,3,0]`; the last two of `applied`: `[58932000,0,3,1]`, `[59132000,0,3,0]`, which is why `durationMs` is 58132 and not 58100.)

### 8.3 The complete sample (`racer-complete`: the folder holds `session1.input-sequence.json`)

Result: **no finding of `input_sequence`**, and `core` has none. The module ran: `sequencesTotal` 1, `sequencesAnalyzed` 1. The result document (B11), with the `activity` of the first slots shown in full:

```json
{
  "sequencesTotal": 1, "sequencesAnalyzed": 1,
  "thresholds": { "maxDeadZonePermille": 150, "severeDeadZonePermille": 250, "restNoisePermille": 50, "maxAsymmetryPermille": 100,
                  "maxAxisGapPermille": 150, "maxDeadZoneGapPermille": 50, "maxResponseMs": 100, "maxUnansweredPermille": 200 },
  "sequences": [ {
    "path": "session1.input-sequence.json", "state": "ok",
    "recording": { "name": "Racer calibration", "profile": "calibrated" },
    "devices": [ { "id": "pad", "kind": "gamepad", "controls": 4 } ],
    "events": 228, "applied": 180, "durationMs": 67732,
    "activity": [8,5,5,4,5,5,4,5,5,5,4,5,5,4,5,5,4,5,5,5,4,5,5,4,5,5,4,5,5,5,4,5,5,4,5,5,5,4,5,5,4,4,5,4,4,5,5,5],
    "controls": [
      { "device": "pad", "control": "left_x", "type": "axis", "samples": 99, "appliedSamples": 75, "reachPositivePermille": 1000, "reachNegativePermille": 1000,
        "steadySamples": 138, "deadZonePermille": 100, "response": null, "curve": [0,0,55,124,194,263,333,402,472,541,610,680,749,819,888,972] },
      { "device": "pad", "control": "left_y", "type": "axis", "samples": 99, "appliedSamples": 75, "reachPositivePermille": 1000, "reachNegativePermille": 1000,
        "steadySamples": 168, "deadZonePermille": 100, "response": null, "curve": [0,0,55,124,194,263,333,402,472,541,610,680,749,819,888,972] },
      { "device": "pad", "control": "trigger_r", "type": "trigger", "samples": 13, "appliedSamples": 13, "reachPositivePermille": 1000, "reachNegativePermille": null,
        "steadySamples": 71, "deadZonePermille": null, "response": { "onsets": 6, "unanswered": 0, "p50Ms": 32, "p95Ms": 32 }, "curve": null },
      { "device": "pad", "control": "button_a", "type": "button", "samples": 17, "appliedSamples": 17, "reachPositivePermille": null, "reachNegativePermille": null,
        "steadySamples": null, "deadZonePermille": null, "response": { "onsets": 8, "unanswered": 0, "p50Ms": 32, "p95Ms": 32 }, "curve": null }
    ],
    "controlsOmitted": 0 } ]
}
```

`deadZonePermille` 100 is the generator's `dzx` (the sweep holds 100 permille, which the game ignores, and 125, which it answers), the trigger has too few steady pairs with `r > 0` (6) for a dead zone or a curve, and the two sticks have no onset (the sweep moves in steps of at most 25 permille, never from rest to 500 in one row). With B10 alone the same document has `thresholds` `null` and every statistic of B11 `null`; the golden file of B10 pins that, the golden file of B11 pins this.

### 8.4 The broken sample (`racer-broken`: the folder holds `session-a.input-sequence.json` and `session-b.input-sequence.json`)

Findings of `input_sequence`, in the canonical order of the core (path, line, code, params with sorted names), ids and timestamps omitted, `line` and `excerpt` `null`:

```json
[
  { "code": "input_sequence.axes_dead_zone_mismatch", "severity": "medium", "location": { "path": "session-a.input-sequence.json" },
    "params": { "deviceId": "pad", "maxDeadZoneGapPermille": 50, "stickName": "left", "xDeadZonePermille": 200, "yDeadZonePermille": 100 } },
  { "code": "input_sequence.axes_range_mismatch", "severity": "low", "location": { "path": "session-a.input-sequence.json" },
    "params": { "deviceId": "pad", "maxAxisGapPermille": 150, "stickName": "left", "xReachPermille": 1000, "yReachPermille": 700 } },
  { "code": "input_sequence.axis_asymmetric", "severity": "low", "location": { "path": "session-a.input-sequence.json" },
    "params": { "controlName": "left_x", "deviceId": "pad", "maxAsymmetryPermille": 100, "reachNegativePermille": 800, "reachPositivePermille": 1000 } },
  { "code": "input_sequence.dead_zone_large", "severity": "medium", "location": { "path": "session-a.input-sequence.json" },
    "params": { "controlName": "left_x", "deadZonePermille": 200, "deviceId": "pad", "maxDeadZonePermille": 150 } },
  { "code": "input_sequence.dead_zone_small", "severity": "medium", "location": { "path": "session-b.input-sequence.json" },
    "params": { "controlName": "left_x", "deviceId": "pad", "leakPermille": 50, "restNoisePermille": 50 } },
  { "code": "input_sequence.dead_zone_small", "severity": "medium", "location": { "path": "session-b.input-sequence.json" },
    "params": { "controlName": "left_y", "deviceId": "pad", "leakPermille": 50, "restNoisePermille": 50 } },
  { "code": "input_sequence.input_ignored", "severity": "high", "location": { "path": "session-b.input-sequence.json" },
    "params": { "controlName": "button_a", "deviceId": "pad", "maxUnansweredPermille": 200, "onsets": 8, "unansweredOnsets": 2 } },
  { "code": "input_sequence.response_slow", "severity": "medium", "location": { "path": "session-b.input-sequence.json" },
    "params": { "controlName": "button_a", "deviceId": "pad", "maxResponseMs": 100, "responseP95Ms": 130 } }
]
```

Why each: `session-a` has a dead zone of 200 on `left_x` (the sweep holds 200, which the game ignores, and 225, which it answers: `deadZonePermille` 200, over 150 and not over 250) against 100 on `left_y`, so the two axes differ by 100 (over 50); `left_x` reaches 1000 forward and 800 back (a difference of 200, over 100, with 37 and 29 active rows); `left_y` reaches 700 each way and the larger reach of the stick is 1000 against 700 (a gap of 300, over 150). `session-b` has no dead zone at all (`deadZonePermille` 0), so the game answers the resting noise of 5 to 50 permille (20 leaked pairs on `left_x` and 16 on `left_y`, `leakPermille` 50); its button is answered after 130 ms (the p95 of six answers, over 100, not over 200), and two of its eight presses are not answered (250 permille, over 200). `trigger_r` is answered after 32 ms in both files: no finding.

The result document has `sequencesTotal` 2 and `sequencesAnalyzed` 2, `thresholds` as in 8.3, and two entries (the controls of `session-a`: `left_x` with `deadZonePermille` 200, `reachNegativePermille` 800, curve `[0,0,0,15,93,171,249,327,406,484,562,640,718,796,874,968]`; `left_y` with 100, `reachPositivePermille` 700, curve `[0,0,55,124,194,263,333,402,472,541,610,666,null,null,null,null]`; `trigger_r` and `button_a` as in 8.3; `session-a`: `events` 196, `applied` 140, `durationMs` 58132; of `session-b`: `left_x` and `left_y` with `deadZonePermille` 0 and curves that start `[27,87,150,...]` and `[31,87,150,...]` and end `...,900,975`, `button_a` with `response` `{ "onsets": 8, "unanswered": 2, "p50Ms": 130, "p95Ms": 130 }` and `appliedSamples` 13; `events` 228, `applied` 224, `durationMs` 67830). The complete document is a golden file of B11 (written by the reference implementation that also produced the sizes above, 3161 bytes).

### 8.5 The same folder in a zip with a wrapper folder

`racer-wrapped.zip` is the broken folder packed as `Racer-0.2/session-a.input-sequence.json` and `Racer-0.2/session-b.input-sequence.json`. The findings are those of 8.4 with the wrapper on every path (`location.path` `Racer-0.2/session-a.input-sequence.json`), and the result document's `path` members the same. An entry `__MACOSX/._session-a.input-sequence.json` is not a candidate (section 2) and is never read.

### 8.6 Recordings that are not valid

`H` stands for `"format":"shipcheck.input-sequence","formatVersion":1`, and `D` for `"devices":[{"id":"pad","kind":"gamepad","controls":[{"name":"left_x","type":"axis"},{"name":"a","type":"button"}]}]` (index 0 an axis, index 1 a button). Each document is one line and one LF. Every finding is `sequence_invalid` (`high`) with `location.path` the file; the table gives `sequenceProblem` and `sequencePointer`, and `location.line` for `syntax`. The state is `invalid` and no rule runs.

| Document (shortened) | `sequenceProblem` | `sequencePointer` |
| --- | --- | --- |
| `{ "format": ` (cut off, one line) | `syntax` (`location.line` 1) | `""` |
| (an empty file) | `syntax` (`location.line` 1) | `""` |
| `[]` | `wrong_type` | `""` |
| `{H` with `formatVersion` 2 and `"events":[[true]]}` (the only finding: the unknown format is not judged) | `unsupported_version` | `/formatVersion` |
| `{"format":"other","formatVersion":1}` | `invalid_value` | `/format` |
| `{H,"events":[]}` | `missing_member` | `/devices` |
| `{H,D,"events":[[200,0,0,0],[100,0,0,0.5]]}` | `time_order` | `/events/1/0` |
| `{H,D,"events":[[1,5,0,0],[2,0,9,0]]}` (two findings) | `invalid_reference`, `invalid_reference` | `/events/0/1`, `/events/1/2` |
| `{H,D,"events":[[1,0,0,1.5],[2,0,0,1e-1],[3,0,0,0.1234567],[4,0,1,0.5],[5,0,0,"x"]]}` (five findings: out of range, an exponent, seven decimals, a button that is not 0 or 1, not a number) | `invalid_value` x 4, `wrong_type` | `/events/0/3` ... `/events/4/3` |
| `{H,D,"events":[[1,0,0],5]}` | `invalid_value`, `wrong_type` | `/events/0`, `/events/1` |
| `{H,D,"events":[[1,0,0,0]],"applied":[[2,0,0,0],[1,0,0,0]]}` | `time_order` | `/applied/1/0` |
| `{H,"devices":[{"id":"kb","kind":"keyboard","controls":[{"name":"w","type":"axis"}]}],"events":[]}` | `invalid_value` | `/devices/0/controls/0/type` |
| `{H,"devices":[{"id":"p","kind":"gamepad","controls":[{"name":"a","type":"button"},{"name":"a","type":"button"}]}],"events":[]}` | `duplicate_name` | `/devices/0/controls/1/name` |
| `{H,"devices":[{"id":"p","kind":"gamepad","controls":[{"name":"x","type":"axis","stick":"left"}]}],"events":[]}` | `invalid_value` | `/devices/0/controls/0/stick` |
| `{H,"recording":{"name":"a"},"recording":{"name":"b"},D,"events":[]}` | `duplicate_key` | `/recording` |
| `{H,"deadZone":1,D,"events":[]}` | `unknown_member` | `/deadZone` |
| `{H,"recording":{"name":"\ud800"},D,"events":[]}` (and a file that starts with the bytes `FF FE`) | `encoding` | `""` |
| `{H,"x-a":[[[[[[1]]]]]]}` (seven levels) | `too_deep` | `""` |
| `{H,D,"events":[[1111...1 (5000 digits),0,0,0]]}` | `invalid_value` | `/events/0/0` |
| 25 rows `["a",0,0,0]` | 20 x `wrong_type`, then 1 x `more_problems` | `/events/0/0` ... `/events/19/0` and `""` |
| 500001 rows `[0,0,0,0]` (about 5 MB) | `too_many_items` | `/events` |
| a version 2 file (`"formatVersion":2`) with 500001 rows `[0,0,0,0]` (the only finding: the version is checked before the count) | `unsupported_version` | `/formatVersion` |
| 8 MiB + 1 bytes | `too_large` | `""` |
| a candidate whose read fails (`IOException`, the file grew or vanished between the inventory and the read, an unexpected exception); the other recordings are judged | `unreadable` | `""` |

**A valid recording with nothing in it:** `{H,D,"events":[]}` is `ok` as a document but has no row: state `empty`, and one `input_sequence.sequence_empty` (`medium`, `location.path` the file, no params). A recording with rows in `events` and none in `applied` is `ok`: the consistency rules run, the dead-zone and response statistics are `null`, and that is stated in `appliedSamples` 0.

**Files that are not candidates:** `Session.Input-Sequence.JSON`, `.input-sequence.json`, `session.input-sequence.json.txt`, `shipcheck.manifest.json`, `__MACOSX/a.input-sequence.json`, `Saved/._a.input-sequence.json`. An input with only these (or with none) has the module `skipped`. A symbolic link called `x.input-sequence.json` is a skipped entry (`symlink`) and a candidate: `sequence_invalid` with `unreadable`. Seven valid recordings: the first six are judged, and one `input_sequence.sequences_not_analyzed` (`medium`, `location.path` `null`) has `maxSequences` 6 and `sequencesTotal` 7.

## 9. Tests the tasks bring

Beyond the table of "Tests every module brings" in `docs/module-interface.md`:

| Test | Layer | Task | What it proves |
| --- | --- | --- | --- |
| Golden, sample inputs | unit | B10, B11 | The complete (8.3), the broken (8.4) and the wrapped zip (8.5), the empty recording and the invalid recordings of 8.6 give exactly the findings and the result document written above, as JSON files in the test resources; one fixture per code at least. The sample sessions are built in memory by the generator of 8.2 (`SampleSessions`) and their size and hash are asserted. |
| Recording parser | unit | B10 | Every row of sections 3.1 to 3.7: each `sequenceProblem` has a fixture (the table of 8.6 included), limits at their edge and one over, the 20-violation cap and its marker, a BOM, UTF-16, a lone surrogate, duplicate names at every level and inside `x-` members, the number grammar (a sign, a fraction on an integer, an exponent, seven decimals, 17 digits, `-0`, `1.000000`), exact decimal conversion (`0.123456`, `0.000001`, `1`), line numbers with LF, CRLF and CR, `x-` members, format checked before the rest, structure before rows, pointer length 128. |
| Hostile recordings | security | B10 | The fixtures of section 7 end in findings in a bounded time and memory: a child JVM with `-Xmx64m` as sized in 3.7 (peak of `SafeJson`, 5N) and the control run with `-Xmx24m` that must fail, as `ingest/IngestMemoryTest`; a 500000-row file read under the generous bound of 3.7; a recording whose read fails (a fake `InputFiles` that throws `IOException`, a `RuntimeException`, a size that differs) is `unreadable` while the next recording is judged and the result is written. |
| Discovery | unit | B10 | The name rule (suffix, stem, case, depth, `skippedEntries()` with backslashes and `./`), six judged and a marker for the seventh, two spellings of one path counted once, a skipped candidate, the module `skipped` with no candidate. |
| Applicability and `selfCheck` | unit | B10 | An input with no candidate skips the module with no finding; an empty input is skipped by the core; `selfCheck` failing makes it `unavailable`. |
| Result document | unit, functional | B10, B11 | 5.2 for each state, the B10-only nulls, the worst case of 5.2 (`InputSequenceResultSizeTest` computes it and asserts the three limits of the channel), no `schema` member inside the stored document, stored only when the module `completed`, the `GET` of `docs/api.md`. |
| Rules | unit | B11 | One test per rule and per code at the edge of its threshold and one over (equal is not a finding; evidence one short gives `null`); holds and samples (the greedy partition of 4.2: the base is the first row of the hold, a slow drift ends a hold, holds do not overlap and cover every row once; the band, the 40-sample cap, a hold of 2^53 microseconds, a hold of duration 0, an applied series that starts late, an inverted axis); a `mouse` axis and a `keyboard` button have `null` IS4 and IS5 statistics and no finding, while a keyboard press is measured by IS6; the leak; onsets (a predecessor that is not at rest, an applied row already active, an answer at 500 ms and at 500001 µs, no answer); the nearest-rank percentile; the three severities; the same result with the rows in a different locale, time zone and thread count. |
| Properties | unit | B11 | Each of the eight takes effect and is in the finding; a value outside its range stops the start naming the property (`InputSequencePropertiesIT`). |
| AI summary | unit, functional | B11 | With a fake AI client: the facts, the system message and the instruction of section 6 exactly (a golden prompt), `preview.instruction` equals the string given to the `AiPrompt`, the preview facts equal the facts of the captured request, the worst-case facts fit or `truncated`, `GET /modules` says `aiReport` true, no change of any finding with AI off or failing. |
| `B10AcceptanceTest`, `B11AcceptanceTest` | acceptance | each | Given the sample inputs, when a run is created through the API (with and without `moduleIds`, if IS-2 is approved), then the findings and the result document are those of this document (B11: and the summary). |

X3 builds the three sample inputs of section 8 (the folders `racer-complete` and `racer-broken`, the zip `racer-wrapped.zip`, and the hostile files of 8.6) as fixtures for the integrated smoke, from a script that follows 8.2; the unit tests use the same bytes from a map of path to bytes (`ModuleTestKit`).

## 10. Decisions for the owner

Choices the documents did not fix. The recommended default is what this draft says; each is easy to change before approval. **Accepted by the coordinator after the review of 2026-12-15:** IS-2 (`moduleIds`), IS-9 (the D7 clarification and the properties), IS-10 (the severities, `low` kept for the two weak rules) and the 17-value `sequenceProblem` enum; the others stand as recommended until the owner's approval.

| # | Choice | Alternatives |
| --- | --- | --- |
| IS-1 | **One strict JSON document**, read with `SafeJson` and the profile of the manifest (3.1), rows as compact arrays `[t, d, c, v]`. No new parser and no new dependency; the duplicate-name, depth, size and encoding defences already exist and are tested. | JSON Lines or CSV (natural for a logger and gives `location.line` for free, but a second hand-written parser, which the module interface forbids: "a module never builds its own parser"); a binary format. |
| IS-2 | **The module runs only when a candidate file exists** (2.1), silently skipped otherwise. The noise on the other side (`manifest_missing` on a folder of recordings) is removed by an **optional `moduleIds` member of the run request** (`docs/api.md`, `POST /projects/{projectId}/runs`): absent means every module, as today, so nothing existing changes; present limits the run to those modules (the others are `skipped` rows, `core` always runs). This is the choice that `docs/manifest.md` 2.1 left to B10. | Leave the noise (a high finding on every recordings-only run); a per-project "kind"; a rule in `build_integrity.appliesTo` that knows the recording names (breaks M6); a request member that lists modules to **leave out**. |
| IS-3 | **Recordings are found by name** (`*.input-sequence.json`, any depth, case-sensitive) and **up to six per run**, each judged alone; comparing two profiles is two recordings read side by side. | Exactly one fixed name per input (as the manifest); any `.json` file (would read every build's JSON); a manifest-like index file listing the recordings. |
| IS-4 | **No new `InputKind`.** The input is a folder or a zip, as today: a single recording is put in a folder. | `kind: "file"` for one recording (an additive request value, but a single-file mode in the ingestion of B4a and a picker call (`pickFile`) wired for it). |
| IS-5 | **Two arrays**: `events` (raw input) and optional `applied` (what the game used). Consistency needs only `events`; dead zone and response need both. | Raw only (no effective dead zone, no latency: the measure that the candidate module #1 asks for); one array with both values on a row (same-instant values cannot show latency). |
| IS-6 | **Integers at the boundary**: time in integer microseconds (one fixed unit), values as decimals in -1 to 1 with at most 6 digits, converted exactly to millionths; ratios in permille; latencies in rounded milliseconds. No floating point anywhere (D5). | Device units with a declared range; milliseconds with fractions; floats (D5 forbids them in a result). |
| IS-7 | **The dead zone is a lower bound that the recording proved**: the largest steady input that the game ignored while it answered a larger one; 20 steady pairs (five seconds) are the evidence. | The smallest input that was answered (overstates when the recording skips the range); a fitted curve (more code, not provable). |
| IS-8 | **Response is measured on steps** (rest to 50 percent or more in one row, or a press) as the time to the game's first answer of 10 percent, p95 rounded to milliseconds, window 500 ms. Smooth ramps are not measured. | Cross-correlation of the two series (heavier, harder to explain); onsets of ramps (needs a smoothing model). |
| IS-9 | **Eight thresholds are backend properties** (4.7: the quality bars), **the evidence minima and the definitions are constants of the module version**; the value in force is in every finding and in `thresholds`. Needs `docs/module-interface.md` 0.1.6 (a clarification of D7). | All constants (no tuning without a release); all properties (the definition of a measurement would then depend on configuration). |
| IS-10 | **Severities:** `high` for an unreadable recording and for a game that ignores one press in five; `medium` for a dead zone over 150 (`high` over 250), for leaked resting noise, for a stick whose axes have different dead zones and for a p95 over 100 ms (`high` over 200); **`low` for asymmetry and range mismatch** (weak evidence about the device). | Drop the two weak rules from 0.1 (fewer false positives, less value); all `medium`. |
| IS-11 | **The result document is a summary** (at most 6 recordings, 8 controls each, a 16-bucket transfer curve and a 48-slot activity strip, 57 KB at worst): the 64 KiB channel cannot hold rows. F4 draws a timeline and curves from it. A paged series endpoint is a possible later additive change. | A raw-series endpoint and table now (a second copy of up to 3 million rows to keep in step and delete with the run); fewer or more recordings and controls (5.2 shows the arithmetic). |
| IS-12 | **The AI summary reuses the three operations of 0.3.0** by module id and changes no endpoint: only the instruction id, the facts (at most 29, about 11.4 KB for ordinary text, the renderer's caps being the guarantee) and `aiReport` of the module. | A separate endpoint; a summary that is written automatically at the end of a run (a surprise cost and upload, BI-10). |
| IS-13 | **Out of 0.1:** mouse movement deltas (a mouse axis must be normalised by the producer), keyboard repeat and layout, hat and d-pad as one control, touch and motion, and the replay player of `docs/SPEC.md`. | A `delta` control type; a replay task (needs the game to be driven, a different product). |
| IS-14 | **A timestamp that goes backwards is invalid** (`time_order`): the recording is not used. | Stable sort and a warning (hides a producer bug and changes which row is "in force"). |
| IS-15 | **Findings are one per control or stick and per recording**, with the file as `location.path` and the device and control as params; **"not enough data" is never a finding**, only a `null` statistic. | One finding per sample or per run (noise); a finding when the evidence is missing (a defect that is not in the input). |
