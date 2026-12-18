# Resource series format and the Session Stability module

| | |
| --- | --- |
| Version | **0.1.2** (format version **1**) |
| Status | **approved** by the owner (2026-12-18, `DECISIONS.md` Approvals). B29 (S1) implements the format and parse with REST 0.9.0; B30 (S2 + S3) the rules and the AI summary. |
| Owner | backend lane (B24) |
| Consumers | backend (the implementing tasks of section 11), the sample series of the infra lane, the Session Stability screen of the frontend lane (the trend chart per resource), the AI summary |
| Module | id `session_stability`, version `0.1.0`, `moduleApi` `0.1` (`docs/module-interface.md` 0.1.7) |
| Related | `docs/performance-budget.md` (its memory rules are the overlap of 1.3), `docs/audio-cues.md`, `docs/ui-contrast.md` and `docs/layout-stress.md` (the models of this document; their strict reader, discovery, result channel and AI summary are reused, not redefined), `docs/module-interface.md`, `docs/api.md` ("Findings", "Param naming rules", the module result endpoint, the AI report operations), `docs/i18n.md`, `docs/modules.md` (candidate 8), `docs/manifest.md` (3.1, the parse profile), `SECURITY.md` ("Analyzed inputs", "AI"), `DECISIONS.md` #9, #10, #36, #41, #42, #49 |

"Must", "never" and "may" are normative. Only the backend lane edits this file. A change after approval bumps the version, and the coordinator opens follow-up tasks for the consumers.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-18 | First draft: the resource series format (one strict JSON document per file, resources declared with a kind and a unit, samples as integer milliseconds and integer values) and its discovery, what the module adds to the memory rules of Performance Budget (1.3), the exact integer estimator (Theil-Sen on 32 bin medians), warm-up, evidence, gaps, step growth, plateau and recovery, the nine finding codes, the result document, the AI summary, the generated sample pair, the decisions for the owner and the proposed delivery. |
| 0.1.1 | 2026-12-18 | Approved (`DECISIONS.md` Approvals). Clarifications from B29, no change of format, rule or limit: the REST minor is **0.9.0** (5.1); `D = 0` (4.2) happens only when the single window sample lies exactly at `x = warmupMs` (a single window sample after it has `D > 0` and falls in bin 31); until the rules task, the resources of an entry are described in the order of the file (the ordering with those that have a finding first starts with B30); `maxGrowthPerMinute` is `null` in every resource until B30, as is every member of the rules (5.2). |
| 0.1.2 | 2026-12-18 | Clarification of the UI plan (S4, SS-12) from F17, no change of format, rule or limit: the 32-slot `series` covers only the analysed window, so the trend chart has no warm-up to shade, and the limit is a rate that the UI never recomputes over the document, so it is stated beside the rate on each card and no limit line is drawn. |

## 1. What this is, and where the series are

A **resource series file** is written by a game (or by a test harness that plays it) during a **long session**, 30 to 120 minutes of play or a soak test left running. It declares the **resources** that the game watches, each with a **kind** (`memory`, `gpu_memory`, `handles`, `threads`, `objects`, `other`) and a **unit** (`bytes` or `count`), and for each resource a **series of samples**: the time in milliseconds and the value, taken at intervals of seconds. The **Session Stability module** (`session_stability`) reads such files from the input of a run and reports, per resource, where a session that went on long enough shows **growth that does not stop**: a trend per minute over the limit after the warm-up (a suspected leak), a **step** (the resource jumped once and stayed up), a series that was **not judged** because the session was too short or had too few samples, and **gaps** in the data. It tells growth that **stopped** (a cache that filled: a plateau) and growth that was **given back** (a scene that unloaded: a recovery) from growth that keeps going, and shows them in the result without a finding.

It is candidate 8 of `docs/modules.md` ("Resource Stability Monitor for Long Sessions"): "a memory series that grows by 15 MB per minute after 10 minutes of gameplay: the tool flags the suspected leak". The data is what any engine can export with a small timer that reads its own counters (8.7 gives guidance), so the module needs no engine knowledge and works on every engine and on `generic` (`DECISIONS.md` #10). There is no engine adapter and no capability.

**What it does not do.**

- It does not execute, load or modify anything of the input, does not run the game, does not attach to a process and does not take samples itself (`DECISIONS.md` #49). It reads integers and identifiers that a file says.
- It does not find the cause. It says that a resource grew, how fast, since when it can tell, and whether it stopped. "Growth over a window" is evidence, not proof of a leak (4.10); the AI may offer causes only as hypotheses (section 6).
- It does not guess what a resource is or what is normal for it. **Kind and unit are declared by the game**, resource by resource (2.5), and the growth limit is a number (3.3), not a judgement about a game. There is no list of "normal" values, no name matching and no model deciding it.
- It does not set a ceiling or a budget. A peak above a number is the memory ceiling rule of Performance Budget (1.3) and is not repeated here; and it does not predict when a resource would run out (decision SS-17).
- It does not authenticate a file. A producer that samples the wrong counter, or writes a flat line, passes the module. Findings say "the series shows"; the module is a tool for the developer who wants to find the problem, not a certificate (as `docs/performance-budget.md` 1 says of captures).
- It does not compare files with each other and keeps no history. Two sessions are two files in one run.
- It does not need AI. Every finding, severity and number is a rule. "Not enough data" is a finding of its own (4.4), never a silent pass.

### 1.1 Where the files are

A file is **inside the input** (the folder, or the zip) and its **last path segment ends with `.session-stability.json`** and has a non-empty stem (`soak.session-stability.json`; `.session-stability.json` alone is not a candidate). The match is case-sensitive. A path with a segment `__MACOSX`, or whose last segment starts with `._`, is not a candidate. A file may be at **any depth**; no wrapper-folder rule applies.

**Discovery (rule SS1)** is exactly rule AC1 of `docs/audio-cues.md` 1.1 (which is rule PB1 of `docs/performance-budget.md` and rule IS1 of `docs/input-sequence.md` 2) with the suffix changed: the candidates are the entries of `InputFiles.entries()` and of `InputFiles.skippedEntries()` that match the name rule (a skipped entry's name is normalised as `docs/manifest.md` 2 does, a name that could not be a `location.path` matches nothing, two spellings of one path count once), the scan is linear in the number of entries, and:

| Candidates | Result |
| --- | --- |
| none | The module does not apply (1.2). The row is `skipped`, nothing is emitted, there is no result document. |
| one to three | Each is read and judged (sections 2 to 4), in the ordinal order of the path. |
| more than three | The first three are judged; one finding `session_stability.logs_not_analyzed` (`medium`) says how many there were (`maxSessionLogs` 3, `sessionLogsTotal`). |
| a candidate that is only a skipped entry | `session_stability.log_invalid` with `sessionProblem` `unreadable` and `sessionPointer` `""` (state `invalid`). It counts among the three. |
| an inventory candidate whose **read fails** | The same finding (`unreadable`): an `IOException`, a size that differs from the inventory's, or any exception except the cancellation of the run. Only that file is lost; the others are judged and the result document is written. |

Three files per run keep the result document inside the 64 KiB of the result channel (5.2) and the work inside the module's time budget. A session that does not fit one file (2.8) is written as several files, one per stretch, and each stretch is judged on its own (a limit, 4.10).

**Relation to other modules.** None (`docs/module-interface.md`, M6): `build_integrity` sees a file as an ordinary file (an `unexpected_file` when the manifest asks for unexpected files and does not list it), and a file is never a manifest candidate. A series file, a capture of `performance_budget`, a log of `audio_cues` and the other documents may be in the same input; each module finds its own files.

### 1.2 When the module runs

`appliesTo` is true when the input is a `folder` or a `zip` and **at least one candidate exists**. Otherwise the row is `skipped` and nothing is emitted: a run on a build with no series file gets no Session Stability finding at all. The optional `moduleIds` member of the run request (`docs/api.md`, `POST /projects/{projectId}/runs`, REST 0.4.0) already lets a user run `["session_stability"]` alone. **No change to that member or to any existing contract is needed** (section 10, SS-13). A module that is named and finds no file keeps its `skipped` row, as IS-2 settled.

`selfCheck` (start-up) parses a constant two-sample file with `SafeJson`, runs the bin rule (4.2) and the exact slope median (4.3) on a constant series of 32 points whose answer is known, and compares the results with constants; a failure makes the module `unavailable`, explained in the local log. It reads nothing outside the program.

### 1.3 What it adds to Performance Budget (and what it does not repeat)

Performance Budget already has two memory rules (`docs/performance-budget.md` 4.6, rule PB7): `memory_over`, a **ceiling** (the peak of a scene above `maxMemoryMiB`), and `memory_growth`, a **rate within one visit of a scene**, from the medians of the first and last tenth of the visit, judged only when the capture's budget names `maxMemoryGrowthMiBPerMin`, with 300 frames and 30 s of evidence. Both read the `memoryBytes` column of a **frame capture** (a row per frame, scenes, visits), and neither has a default limit. This module is not a second copy of them:

| | Performance Budget (PB7) | Session Stability (this document) |
| --- | --- | --- |
| Data | Frames, one row per frame, grouped in scenes and visits; at most 250000 frames. | **Samples at seconds** of several resources over 30 to 120 minutes, not tied to scenes or frames. |
| What is watched | Memory only (`memoryBytes`). | Memory, **GPU memory, handles, threads, objects** and `other`, in bytes or in counts, each with its own limit. |
| Ceiling (`memory_over`) | Yes. | **No.** Not repeated; the number a resource may reach is Performance Budget's. |
| Growth | The change between the first and last tenth of **one visit** (two numbers), only with a budget that names the limit. | A **trend over the whole analysed window** after a **warm-up**, from 32 medians, with a **default limit** per unit and per minute (3.3) that the game may override per resource. |
| Shape | None: two medians cannot tell a ramp from a jump. | **Steady growth versus a step** (4.5), **plateau** and **recovery** (4.6) that clear a suspicion, **gaps** and **not enough data** (4.4). |
| Warm-up | None (a visit is judged from its first frame). | Declared by the game, 5 minutes by default (2.3). |

A game that exports both gets both: the findings have different codes and different evidence, each module judges its own file, and neither reads the other's file (decision SS-2). Performance Budget is unchanged by this document.

## 2. The file format

### 2.1 The JSON profile

A file is one JSON document, [RFC 8259](https://www.rfc-editor.org/rfc/rfc8259), read with **the strict profile of `docs/manifest.md` 3.1, unchanged**, and with the reader that `docs/audio-cues.md` 2.1, `docs/performance-budget.md` 2.1 and `docs/input-sequence.md` 3.1 and 3.8 use (`SafeJson` of `io.shipcheck.backend.module.parse`): UTF-8 decoded by a decoder that reports what it cannot decode (one leading byte order mark skipped; UTF-16/UTF-32 marks, NUL bytes, invalid sequences and escaped lone surrogates are `encoding`), exactly JSON syntax (`syntax`, with `location.line`; an empty document is `syntax` on line 1; a top-level value that is not an object is `wrong_type`), 1-based line numbers, duplicate member names refused at every level (`duplicate_key`), strings counted in code points (more than 1024 is `too_long`; a control character is `invalid_value`) and numbers delivered as **text**, never converted before they are checked. No second parser exists.

**Every number of a file is an integer**, with the grammar of `docs/audio-cues.md` 2.1 (checked on the text, then converted exactly):

| Where | Grammar (anything else is `invalid_value`, a non-number is `wrong_type`) |
| --- | --- |
| every number | A non-negative integer written as digits: no sign, fraction, exponent or leading zero, at most 16 characters, at most 2^53 - 1. A negative number, `1.0` and `1e3` are `invalid_value`. |
| inside an `x-` member | Skipped unread (up to 1000 characters; longer is `too_long`). |

A value that does not fit the range of its member (2.5, 2.6) is `invalid_value` even when the grammar accepts it.

### 2.2 Top level

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `format` | string | yes | Exactly `shipcheck.session-stability`. Else `invalid_value` (missing: `missing_member`). |
| `formatVersion` | integer | yes | Exactly `1`. Another non-negative integer is `unsupported_version`; a non-integer is `wrong_type`; missing is `missing_member`. |
| `session` | object | no | Labels and the warm-up, 2.3. |
| `resources` | array of objects | yes | The declared resources with their samples, 2.5. 1 to 16 (`invalid_value` if empty, `too_many_items` over 16). |
| `x-...` | any | no | Ignored at every level of an object, for a producer's own notes. It still counts for the limits and for the duplicate-name rule. |

Any other member is `unknown_member`. **`format` and `formatVersion` are checked first**, as in the other modules: a wrong or missing one is that one finding and the read ends.

### 2.3 `session` (all members optional)

| Member | Type | Rule |
| --- | --- | --- |
| `name` | string | 1 to 120 code points. A label for the UI ("Soak test, 60 minutes"). |
| `engine` | string | 1 to 120 code points. Free text (`godot 4.4`, `unity 6`). No rule uses it. |
| `build` | string | 1 to 120 code points. Free text (the build or commit that was played). No rule uses it; the UI shows it. |
| `warmupMs` | integer | 0 to 3600000. The **warm-up**: the first milliseconds of the session, from its origin (2.7), that are left out of the judgement because the game is loading, filling caches and settling. **Absent means 300000** (5 minutes), a constant of the module version. The value in force is in the result (5.2). |

The three labels are plain, untrusted text. A string outside the length is `invalid_value`; any other member is `unknown_member`. The warm-up is declared by the game, not set by a property: it says what is measured, which `docs/module-interface.md` D7 keeps out of the properties (decision SS-4).

### 2.4 Identifiers

A **resource id** is a string matching `^[a-z][a-z0-9_]{0,39}$`, unique in `resources` (`duplicate_name`, pointer of the second one; any other string is `invalid_value`). The producer maps its own counter names (`Process/WorkingSet`, `GPU/VRAM`) to such ids; the module never guesses and never uses an id as a path.

### 2.5 `resources`

Each element is an object:

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `id` | string | yes | The resource id, 2.4. |
| `kind` | string | yes | `memory`, `gpu_memory`, `handles`, `threads`, `objects` or `other` (else `invalid_value`). **No default**, so the producer states what it measures. |
| `unit` | string | yes | `bytes` or `count` (else `invalid_value`). |
| `samples` | array of rows | yes | The series, 2.6. May be empty. At most 50000 rows (2.8). |
| `maxGrowthPerMinute` | integer | no | 1 to 2^40. The growth this resource may show, **in its unit per minute** (bytes per minute for `bytes`, units per minute for `count`), instead of the default of 3.3. The value in force is in the finding and in the result. |

Any other member is `unknown_member`. **Kind and unit agree:** `memory` and `gpu_memory` are `bytes`; `handles`, `threads` and `objects` are `count`; `other` is either. A disagreement is `invalid_value` (pointer `/resources/0/unit`), so a producer that writes a count as bytes surfaces as an invalid file and not as a wrong limit. The kind picks no rule (the unit does, 3.3) and is shown to the user and named to the AI.

### 2.6 Samples

One row per reading, as an array of two numbers `[t, v]`:

| Item | Meaning | Range |
| --- | --- | --- |
| `t` | The time of the reading, in **milliseconds**, on any monotonic clock of the producer's session (the module only uses differences and one origin, 2.7). | 0 to 2^40 - 1 |
| `v` | The value of the resource at that time, an integer **in the declared unit**: bytes, or a count. | 0 to 2^53 - 1 |

A row of another length is `invalid_value` (pointer: the row); a row that is not an array is `wrong_type`; an item that is not a number is `wrong_type` (pointer: the item). **Order:** `t` is **strictly increasing** along the samples of one resource: a row whose `t` is not larger than the row before it is `time_order` (pointer `/resources/0/samples/12/0`). Equal times are refused (two values at one instant are ambiguous), unlike the events of `audio_cues`. Different resources have their own times: they need not share a clock grid, a first sample or a last one.

### 2.7 Normalisation

Done once, when the document is read; the rules see integers only (D5):

| What | Rule |
| --- | --- |
| Origin | The smallest `t` of any sample of any resource of the file. A time in a finding or in the result is `t - origin`, in whole milliseconds, and called `x` below. A session whose clock starts at 7200000 is the same as one that starts at 0. |
| Duration | The largest `x` of the file (0 when the file has no sample). |
| Warm-up | `w = session.warmupMs`, or 300000. A sample is **in the window** of its resource when `x >= w`. |

### 2.8 Limits

Constants of the module version for the parser (never dependent on memory, disk or time). A violation is `log_invalid` with the `sessionProblem` shown; a limit is a refusal, not a truncation.

| Limit | Value | `sessionProblem` |
| --- | --- | --- |
| File size | **8 MiB** (8388608 bytes), as the manifest, the recordings, the captures and the logs. Checked from the inventory's `sizeBytes` before reading and again on the bytes read. | `too_large` |
| Nesting depth | 6 (the top-level object is 1, a resource object is 3, a sample row is 5) | `too_deep` |
| Resources | 16 | `too_many_items` (pointer `/resources`) |
| Samples of one resource | **50000** (pointer `/resources/N/samples`) | `too_many_items` |
| Samples of the file, all resources | **200000** (pointer `/resources`) | `too_many_items` |
| Any string, any member name | 1024 code points | `too_long` |
| Reported content-level violations | 20, then one more finding `more_problems` (pointer `""`) and the read ends | `more_problems` |

**The caps are reachable.** A row takes 6 bytes at the least (`[0,0],`) and about 34 at the widest (`[1099511627775,9007199254740991],` and a line feed), so 200000 samples take between 1.2 and 6.8 MB: a compact file reaches the **sample caps** before the 8 MiB, and a file with indentation or CRLF reaches the 8 MiB first (`too_large`). 50000 samples of one resource is 13.9 hours at one per second; a longer session is written as several files (up to 3 per run). A file over a cap is `too_many_items`, not silently cut.

**Memory.** As `docs/performance-budget.md` 2.8, measured against what `SafeJson` does: the peak is about 5N bytes for the largest file (40 MiB); the samples are held as primitives (an 8-byte time and an 8-byte value per row: 3.2 MB at the cap of 200000), no tree is ever built, the decoded text of a reading is released before the next reading starts (the structure and the samples are two readings), and a file is read, judged and released before the next one is opened. The rules (4) add the bins (at most 32 values per resource) and the sorting of the values of one bin at a time. The memory test of the implementing task is sized from this arithmetic (a child JVM with a capped heap and a control run with a smaller one that must fail). **Time:** linear apart from the sort of each bin's values (`O(n log n)` over the file) and the exact slope median of at most 496 + 28 slopes per resource (4.3); the module checks cancellation before each file and every 8192 tokens, and never reads a clock.

### 2.9 How a document is read, and how it fails

Steps 1 to 7 of `docs/input-sequence.md` 3.8, as `docs/audio-cues.md` 2.9 applies them, with these changes only: the file is read with `InputFiles.readUpTo(entry, 8 MiB + 1)`; a failed read is `unreadable` with pointer `""`; token-level errors end the read at the first one; `format` and `formatVersion` are checked before the content (a version 2 file with 50001 samples is one `unsupported_version`, never `too_many_items`); content-level errors (`unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `time_order`, `too_many_items`) are collected in two readings, the **structure** first in document order (`session`, then the members of each resource except `samples`), then the **samples** (resource by resource, in the order of `resources`; a row can only be checked once the kind and the unit of its resource are known, whatever order the members have in the file), up to 20 and then `more_problems`; the pointer is an RFC 6901 pointer cut at 128 characters; with any finding the file is **not used** (state `invalid`, no rule runs, because a partly wrong series would give confident but wrong results); the stored order of the findings of one file is by `location.line`, then by their params as sorted JSON.

## 3. What is judged, and the limits

### 3.1 The unit decides the rule

A resource is judged by its **unit** (2.5): a `bytes` resource against a growth limit in bytes per minute, a `count` resource against a limit in units per minute. The kind (`memory`, `handles`, ...) is for the person and for the AI. A resource that the game declares `other` is judged by its unit and nothing else.

### 3.2 What is a resource's limit

`L`, the **limit in force** of a resource, in its unit per minute:

1. its own `maxGrowthPerMinute` when it declares one (2.5), else
2. the property for its unit (3.3): `max-growth-bytes-mib-per-min` times 1048576 for `bytes`, `max-growth-items-per-min` for `count`.

`L` is a param beside every value it limits (5.1) and a member of the result (5.2).

### 3.3 Defaults

Two backend properties (`shipcheck.session-stability.*`, read like `shipcheck.input-sequence.*`: a system property or `application.properties`, not an environment variable; tests set them). They are the **quality bars** of `docs/module-interface.md` D7 (0.1.6: a threshold may be a backend property when the format document names it, gives its range and says that the value in force is in the finding and in the result document); the two values in force are in the result document's `thresholds`.

| Property | Default | Range | Meaning |
| --- | --- | --- | --- |
| `max-growth-bytes-mib-per-min` | 5 | 1 to 1048576 | The growth a `bytes` resource may show, in MiB per minute, **after the warm-up** (4.5). 5 MiB per minute is 300 MiB in an hour. |
| `max-growth-items-per-min` | 10 | 1 to 1000000 | The growth a `count` resource may show, in units per minute. 10 per minute is 600 handles, threads or objects in an hour. |

A value outside its range stops the start with an error that names the property. **There is a default**, unlike the growth limit of Performance Budget, because this module judges only what the warm-up has already settled, over at least 15 minutes (4.4), and a resource that still grows at that rate over that long is worth a look; a streaming game that fills a cache is cleared by the plateau rule (4.6), and a game that grows on purpose declares its own `maxGrowthPerMinute` (decision SS-5). The **amounts of evidence** and the **definitions** of the rules are constants of the module version (4.8).

## 4. The rules

The module reads names, sizes and files. It runs on the `analyze` of `docs/module-interface.md`: deterministic, no randomness, no environment, no network, no AI, no clock. The same input bytes, module version and configuration give the same findings in the same canonical order (D1). All arithmetic is on integers (D5), in 64 bits except where 4.3 says exact; the products that can pass 2^63 (a slope times a minute) use arbitrary precision. Text is compared as code points (D4).

### 4.1 Steps

| Rule | Step | Emits |
| --- | --- | --- |
| SS1 | Find the candidates (1.1) and keep the first three. | `logs_not_analyzed` |
| SS2 | Read and validate each (section 2). A file with a problem ends here. | `log_invalid` |
| SS3 | Normalise (2.7); note a file with no sample at all. | `log_empty` |
| SS4 | Per resource: the window, the evidence and the gaps (4.2, 4.4). A resource without evidence ends here. | `resource_not_judged`, `series_gap` |
| SS5 | Per judged resource: the 32 bins, the levels and the rate (4.2, 4.3). | |
| SS6 | The step (4.5). | `bytes_step_up`, `items_step_up` |
| SS7 | The verdict: growth over the limit that did not stop and was not given back (4.6). | `bytes_leak_suspected`, `items_leak_suspected` |
| SS8 | Write the result document (5.2). | |

SS4 to SS7 run once per resource of a file that is `ok`, on its own samples. A file whose resources have no sample is `empty` and gets SS3's finding only.

### 4.2 The window and the bins

For a resource, with `w` the warm-up of its file (2.3):

- **Window samples:** the samples with `x >= w`, in time order. `a = w` is the **start of the window**, `e` the `x` of its last sample, and `D = e - a` its **length** (the window is per resource: a resource that stops reporting early is judged up to its last sample).
- **Gaps.** Two consecutive window samples more than **60000 ms** apart are a **gap** (a game that was paused, a stalled exporter, a machine that slept). The number of gaps, the longest interval between consecutive window samples (a statistic even below 60000) and the `x` of the sample after the first gap are kept.
- **Bins.** For every resource whose window is not empty (the evidence of 4.4 is tested on them, and `binsFilled` is reported for a resource that is not judged). The window is divided into **32 bins of equal length**: a window sample at `x` is in bin `k = min(31, floor((x - a) * 32 / D))` (integer division; the last sample of the window is in bin 31; **when `D = 0`, which happens only when the window has exactly one sample and it lies at `x = a = w` (times are strictly increasing), the sample is in bin 0**, so `binsFilled` is 1 (a single window sample after `w` has `D > 0` and is in bin 31); a resource with an empty window has `binsFilled` 0). **The value of a bin is the lower median of the values of its samples** (sorted ascending, the element at index `(n - 1) div 2`, 0-based), and its **time** is `c_k = a + floor((2k + 1) * D / 64)`, the middle of the bin. Bins with no sample are skipped. The **points** `p_0 ... p_(m-1)` are the non-empty bins in order, each `(c, v)`; `m` is `binsFilled` and, with evidence, `m >= 24`. **For a resource with evidence** (`D >= 900000`) `c` is strictly increasing (the bins are at least 28000 ms apart); the rules of 4.3 to 4.6 run only on such resources, so a shorter window never needs distinct times.
- **Levels.** `start` is the lower median of the values of the first 4 points, `end` the lower median of the last 4, `peak` the largest value of the points. **The net rise** is `end - start`.

Why bins and medians: one reading is noise (a garbage collection, a frame hitch, a loading spike), and the 8 to 11 readings of a bin are not; a median ignores up to half of them, so a short spike never reaches the estimator, and the work no longer depends on how often the game samples (a sample every second or every ten seconds ends in the same 32 points).

### 4.3 The growth estimate: Theil-Sen on the points, exact

The rate of a resource is the **Theil-Sen estimate** of the line through its points, computed exactly on integers:

1. For every pair of points `i < j` the **slope** is the fraction `s = (v_j - v_i) / (c_j - c_i)` (the denominator is positive; the numerator may be negative or zero). `P = m(m - 1) / 2` slopes (at most 496).
2. Order the slopes **exactly**: `a/b < c/d` is decided by comparing `a*d` with `c*b` in arbitrary precision (the products pass 2^64). No division, no float, no rounding before the end.
3. The estimate is the **lower median**: the slope at index `(P - 1) div 2` (0-based) of the ordered list.
4. The **rate per minute** is `floor(60000 * num / den)` of that fraction, with a floor that rounds toward minus infinity (a shrinking resource has a negative rate), in the unit per minute. A rate is written to the result clamped to the range -(2^53 - 1) to 2^53 - 1; the rules compare the exact value.

The **tail rate** is the same estimate on the **last 8 points** (at most 28 slopes).

**Why this estimator.** Least squares on integers would be exact too, but one large point moves it: a single step or a loading spike drags the whole line, and the 32 points do not have the noise of a statistical sample, they have **outliers**. The median of pairwise slopes tolerates up to about 29 percent of wrong points, has no tuning parameter, needs no variance, and is a finite exact computation (a sort of at most 496 fractions). A leak that begins after 10 minutes in a 55-minute window still gives its slope, because 406 of the 496 pairs of 32 points lie in the ramp (8.4), and a resource that wanders around a level gives about zero, because more than half of the pairs are equal or opposite. Theil-Sen alone does **not** separate a steady ramp from a step (a jump in the middle of the window makes about half of the pairs positive), which is why 4.5 removes a step before the estimate is used. A median of the increments between neighbouring bins was also considered and rejected: it sees only 31 short baselines, so it is noisier at the same cost (decision SS-3).

### 4.4 Evidence, and a series that is not judged

A resource is judged only with all three: a window **length** `D >= 900000` ms (15 minutes after the warm-up, so a session of at least 20 minutes with the default warm-up), at least **64 window samples**, and at least **24 non-empty bins** (a series with long holes cannot give a trend). Otherwise:

**`session_stability.resource_not_judged`** (`low`), one per resource and file, with the first failing reason of `too_short` (`D` below the minimum, also when the window is empty), `too_few_samples`, `too_few_bins`. It says so instead of letting a series that was never checked look like one that passed (as `cue_not_exercised` does in `docs/audio-cues.md` 4.7). A resource with no sample at all is `too_short` with `analyzedMs` 0. A file with no judged resource and no sample at all is `empty` (`log_empty`, `medium`), and one `resource_not_judged` per resource would add nothing, so SS3 stops there.

**`session_stability.series_gap`** (`low`), one per resource and file, for a **judged or not judged** resource with at least one gap (4.2). The series lost data (an exporter that stalled, a game that was suspended), so the trend was measured on less than the session; a slow rise may hide in the hole. `sampleGaps` is how many, `longestSampleGapMs` the longest interval, `firstGapMs` the `x` of the sample after the first gap. It is `low`: the evidence rules above already refuse a series with too many holes.

### 4.5 Step growth versus steady growth

A **step** is a resource that rose once, by a lot, and stayed there (a scene that loaded a 500 MiB atlas and never released it; a pool that was created). It is **not** a leak: it does not keep growing, and the rate of a series with a step is wrong, because Theil-Sen alone reads the jump as a rise. For a judged resource with points `v_0 ... v_(m-1)` and the limit `L` (3.2):

1. The **increments** are `d_j = v_(j+1) - v_j` for `j = 0 ... m - 2`; `typ` is their lower median (the typical rise of a bin, which is large for a steady ramp and about 0 for a flat resource).
2. The **excess** of an increment is `d_j - typ`; `S` is the largest excess and `j*` the first `j` that has it. `S` is the size of the biggest jump **over the ramp the resource is already on**, so a steady leak has a small `S` (its increments are all about `typ`, noise only) and a step has an `S` of the size of the step.
3. There is a **step** when `S >= 10 * L` (the jump is worth ten minutes of the allowed growth, a constant of the module version) **and it stayed**: `2 * (end - v_(j*)) >= S` (the end level is at least half a step above the level before it; a plateau that rose for a while and fell back is not a step).
4. The step's **time** is `stepMs = c_(j*+1)`, the middle of the first bin that holds the new level (its accuracy is one bin, 1/32 of the window).
5. With a step, the rest of the rules use the series **with the step removed**: `v'_k = v_k - S` for `k > j*`, `v'_k = v_k` otherwise (signed integers). Without a step, `v' = v`.

**`session_stability.bytes_step_up`** or **`session_stability.items_step_up`** (`low`, by unit), one per resource and file, when there is a step: `stepBytes` or `stepItems` (the `S`), the minimum in force `minStepBytes` or `minStepItems` (`10 * L`), `stepMs`, and the kind. It is `low`: it says "this resource went up here and stayed", for a developer to check whether it was meant, and it does not grow with time.

### 4.6 The verdict: growth, plateau and recovery

On the series `v'` of 4.5, with `r` the rate (4.3), `t` the tail rate, `start'`, `end'`, `peak'` the levels of 4.2 computed on `v'`:

- **growing**: `r > L` (the floored integer rate against the limit in force).
- **plateau**: `4 * t <= L`. The **last quarter of the window** (the last 8 of 32 points) does not grow, or shrinks: the growth stopped (a cache that filled, a pool that reached its size).
- **recovered**: `peak' > start'` and `2 * (peak' - end') >= peak' - start'`. The resource came back **at least half** of the way from its peak to where it began (a scene that unloaded, a manual collection).

**`session_stability.bytes_leak_suspected`** or **`session_stability.items_leak_suspected`** (by unit), one per resource and file, when the resource is **growing and neither plateau nor recovered**: `medium`, and `high` when `r > 4 * L` (the rate is more than four times the limit; a constant of the module version). It reports the rate (`trendBytesPerMinute` or `trendItemsPerMinute`), the limit (`maxTrendBytesPerMinute` or `maxTrendItemsPerMinute`), the levels at the start and at the end of the window **as measured** (`startBytes`, `endBytes` or `startItems`, `endItems`), the length of the window (`analyzedMs`) and the kind. A resource that is growing and cleared is **not** a finding: the trend, the levels and the rate are in the result (5.2), so a plateau is seen and not hidden.

The result's **`trend`** of a judged resource is the first that holds, in this order: `growing` (the leak finding), `step` (a step), `recovered` (growing, and recovered), `plateau` (growing, and plateau), `stable` (everything else, including a resource that shrank). A resource that is not judged is `not_judged`.

### 4.7 Properties of the rules (for the tests)

- A resource that is flat, or that wanders with a pattern around one level, has `r = 0` or close and is `stable`.
- Shifting every value of a resource by a constant changes nothing but the levels; shifting every time of a file by a constant (a different origin) changes nothing at all.
- The verdict of a resource does not depend on the other resources of the file (adding or removing one changes no other finding).
- A series with a leak of `x` per minute from some minute `u` of the window onward, has an exact rate when the bin medians lie on the line from `u` onward and at least 23 of the 32 points are on it (the median of the 496 slopes reaches ramp pairs only when `C(p, 2) >= 249`, so `p >= 23`: with 20 ramp points the rate is 74 percent of `x`); the property test with the wobble of the samples uses at least 26 ramp points and a tolerance of 1 percent (the broken sample has 29 and gets 15733657 against 15728640).

### 4.8 Constants and evidence

A **constant** is how much evidence is enough or how a quantity is measured; it is part of the module version, and a change of it is a change of the rules and bumps the module's minor version (D7).

| Constant | Value |
| --- | --- |
| Warm-up when the file declares none | 300000 ms |
| Bins, points for the levels, points for the tail | 32, 4 (first and last), 8 |
| Evidence to judge a resource | window of 900000 ms, 64 window samples, 24 non-empty bins |
| Gap | more than 60000 ms between two consecutive window samples |
| Step | excess at least `10 * L`, and the end at least half a step above the level before it |
| Plateau, recovery | `4 * t <= L`; at least half of the way from the peak back to the start |
| Severe leak | `r > 4 * L` |
| Estimator | the lower median of the exact pairwise slopes; rate `floor(60000 * num / den)` |
| Logs judged per run, resources described per file, slots of the series | 3, 12, 32 |

### 4.9 Bounded work, and properties

- One pass per reading; the bins are one pass over the window samples, the median of each bin a sort of that bin's values; per resource at most one exact median of 496 slopes for the series, one of 28 for the tail: **at most about 75000 big-integer comparisons per file** (16 resources, `P log P`), whatever the samples are, so a hostile file cannot be quadratic. Total work is `O(samples log samples)` for a file, 600000 samples in a run.
- An **aggregate limit** that stopped the ingestion marks the input incomplete and the core skips every module but `core` (`core.files_limit_exceeded`, `core.bytes_limit_exceeded`). A per-entry skip is `unreadable` (1.1). A zip's wrapper folder changes only the prefix of paths.
- The module calls `cancellation().throwIfCancelled()` before each file and at least every 10000 samples. Nothing depends on the clock; the 300 second budget of the module is a backstop that a legal input does not reach.
- **Determinism (D1).** The same file bytes, module version and the two properties give the same findings and result document, byte for byte, whatever the locale, time zone or thread count.

### 4.10 Known limits

Known and **not** fixed in 0.1.0; a finding never claims more than the series shows.

- **Growth is evidence, not a cause.** A resource that grows steadily after the warm-up may be a leak, a cache that has not yet reached its size, a level that is still streaming in, or a counter that includes something that is meant to grow. The plateau rule needs the **last quarter of the window** to be flat, so a cache that fills slowly and was still filling when the session ended is a suspected leak. A longer session, or a `maxGrowthPerMinute` the game declares, is the remedy.
- **Absolute limits.** The limit is a rate in the unit, not a share of the current level: 5 MiB per minute is a leak for a game that holds 200 MiB and noise for one that holds 12 GiB. A game declares its own `maxGrowthPerMinute` for a resource.
- **One window per file.** A session in two files is judged in two windows, each with its own warm-up; a leak that needs both to show is seen in neither. A producer should write one file for the session.
- **A stop before the end.** A resource that stops reporting at minute 25 of a 60-minute session is judged on the 25 minutes it has, and says so in `analyzedMs` and in `durationMs` of the file.
- **The warm-up is the game's claim.** A producer that declares a warm-up of the whole session passes the module: the evidence rule (15 minutes after the warm-up) is the bound, and a file that leaves less is `resource_not_judged`.
- **A step that keeps rising.** A step followed by a leak is two findings (a step, and a leak on the series without it); a jump that is not at the 4-bin scale (a rise over several bins) is a ramp to the module, and is judged as growth.
- **Sampling.** The module cannot know that the producer read the counter it says it did, that a handle count includes every kind of handle, or that a `bytes` value is the resident set and not the virtual size. Sampling every second costs the game very little; the module accepts any interval, and a series sampled less than once a minute has gaps by definition (60000 ms) and gets `series_gap`.
- **Spikes inside a bin.** A spike shorter than half of a bin's samples is invisible by design (the median); a leak that is a short, repeated spike is seen only as its base level.

## 5. What the module outputs

### 5.1 Findings

The catalogue (severities, params, locations) is the section "`FindingCode` catalogue (module `session_stability`)" of `docs/api.md`, merged by B29 as REST **0.9.0**. `location.path` is the file's inventory path (with the wrapper folder of a zip), `location.line` is `null` except for `log_invalid` with `syntax`, the excerpt is always `null`.

| Code | Severity | Params | Rule |
| --- | --- | --- | --- |
| `session_stability.log_invalid` | `high` | `sessionProblem`, `sessionPointer` | SS2 |
| `session_stability.log_empty` | `medium` | none | SS3 |
| `session_stability.logs_not_analyzed` | `medium` | `maxSessionLogs`, `sessionLogsTotal` (`location.path` `null`) | SS1 |
| `session_stability.resource_not_judged` | `low` | `resourceId`, `notJudgedReason`, `analyzedMs`, `minAnalyzedMs`, `windowSamples`, `minSamples`, `binsFilled`, `minBins` | SS4 |
| `session_stability.series_gap` | `low` | `resourceId`, `sampleGaps`, `longestSampleGapMs`, `firstGapMs`, `maxGapMs` | SS4 |
| `session_stability.bytes_step_up` | `low` | `resourceId`, `resourceKind`, `stepBytes`, `minStepBytes`, `stepMs` | SS6 |
| `session_stability.items_step_up` | `low` | `resourceId`, `resourceKind`, `stepItems`, `minStepItems`, `stepMs` | SS6 |
| `session_stability.bytes_leak_suspected` | `medium`, `high` | `resourceId`, `resourceKind`, `trendBytesPerMinute`, `maxTrendBytesPerMinute`, `startBytes`, `endBytes`, `analyzedMs` | SS7 |
| `session_stability.items_leak_suspected` | `medium`, `high` | `resourceId`, `resourceKind`, `trendItemsPerMinute`, `maxTrendItemsPerMinute`, `startItems`, `endItems`, `analyzedMs` | SS7 |

**Param typing and naming** (`docs/api.md`, "Param naming rules"; `docs/module-interface.md` R5, R6). No param ends in `Count`; a unit is in the name (`...Ms`, `...Bytes`, `...Items` for a count of units, `...PerMinute`); a limit in force is always a param beside the value it limits; no param is an array, a float or a sentence. **There are two families of growth codes (bytes and items) because rule 2 of the naming rules forbids one name whose unit depends on another param**; a `bytes` and a `count` resource therefore never share a name. None of these names exists yet as a `Finding.params` name (`startBytes` and `endBytes` are members of the Performance Budget result, not params), so none reuses a name with another meaning (`sampleGaps`, `longestSampleGapMs`, `maxSessionLogs` and `sessionLogsTotal` are new on purpose: `gaps`, `longestGapMs`, `maxLogs` and `logsTotal` exist with the ranges of their own codes). Types: `resourceId` string `^[a-z][a-z0-9_]{0,39}$` (data, shown as it is); `resourceKind` an enum of `memory`, `gpu_memory`, `handles`, `threads`, `objects`, `other` (`values.resource_kind.<value>`); `notJudgedReason` an enum of `too_short`, `too_few_samples`, `too_few_bins` (`values.not_judged_reason.<value>`, phrases that fit a sentence); `sessionProblem` an enum of **16 values** (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `time_order`, `unsupported_version`, `unreadable`, `more_problems`: the values of `logProblem` without `invalid_reference`), declared as its own param because a param name has one meaning and one set of values (R6), so it needs its own `values.session_problem.<value>` texts; `sessionPointer` string, at most 128 characters; every other param an integer: `analyzedMs`, `firstGapMs`, `stepMs` 0 to 2^40 - 1, `minAnalyzedMs` 900000, `windowSamples` 0 to 50000, `minSamples` 64, `binsFilled` 0 to 32, `minBins` 24, `sampleGaps` 1 or more, `longestSampleGapMs` 60001 or more, `maxGapMs` 60000, `maxSessionLogs` 1 or more, `sessionLogsTotal` 4 or more, `trendBytesPerMinute` and `trendItemsPerMinute` 1 to 2^53 - 1, `maxTrendBytesPerMinute` and `maxTrendItemsPerMinute` 1 to 2^40, `minStepBytes` and `minStepItems` 10 to 10 * 2^40, `startBytes`, `endBytes`, `startItems`, `endItems`, `stepBytes`, `stepItems` 0 to 2^53 - 1 (a step is 1 or more). **Three params have one meaning in every code that uses them:** `analyzedMs` is the length of the window of that resource (4.2), `stepMs` is the time of the first bin that holds the new level, and the times of this module (`firstGapMs`, `stepMs`) are milliseconds from the origin of the file (2.7).

No finding carries a sentence; resource ids are data bounded by the format, never text.

### 5.2 The result document (`session_stability.summary/1`)

Findings say what is wrong and nothing about what was fine, and the UI needs numbers to draw. The module writes one small document through the result sink (`docs/module-interface.md` 0.1.4) for every run in which it runs and ends `completed`, also when every file is invalid. It is the `document` member of `GET /runs/{runId}/modules/{moduleId}/result`; the schema name is not a member of it. The complete document of the broken sample is in 8.4; shortened, with one file and one resource:

```json
{
  "logsTotal": 1,
  "logsAnalyzed": 1,
  "thresholds": { "maxGrowthBytesPerMinute": 5242880, "maxGrowthItemsPerMinute": 10 },
  "logs": [ {
    "path": "soak.session-stability.json", "state": "ok",
    "session": { "name": "Soak test, 60 minutes", "engine": null, "build": null },
    "declaredResources": 5, "samples": 1498, "durationMs": 3600000, "warmupMs": 300000,
    "resources": [ {
      "id": "process_memory", "kind": "memory", "unit": "bytes", "samples": 361,
      "windowSamples": 331, "analyzedMs": 3300000, "binsFilled": 32, "gaps": 0, "longestGapMs": 10000,
      "maxGrowthPerMinute": 5242880, "trend": "growing",
      "startLevel": 838860800, "endLevel": 1558183936, "peakLevel": 1613234176,
      "ratePerMinute": 15733657, "tailRatePerMinute": 15963775, "stepSize": null, "stepMs": null,
      "series": [ 838860800, "...32 items" ]
    } ],
    "resourcesOmitted": 0
  } ]
}
```

| Member | Meaning |
| --- | --- |
| `logsTotal`, `logsAnalyzed` | The files found, and how many were judged (`min(total, 3)`). |
| `thresholds` | The two properties of 3.3 in force for this run, in bytes per minute and in units per minute. |
| `logs` | One entry per judged candidate, in the ordinal order of the path. |
| `path`, `state` | The inventory path (untrusted text, shown as plain text in a bidi isolate); `ok` (read, valid, at least one sample), `empty` (valid, no sample at all), `invalid` (a finding of SS2, or a skipped file). |
| `session` | `{ name, engine, build }`, each a string or `null`; `null` for an `invalid` file. Untrusted text, at most 120 code points each. |
| `declaredResources`, `samples` | The number of resources and the total number of samples. |
| `durationMs` | The largest `x` of the file (0 for `empty` and `invalid`). |
| `warmupMs` | The warm-up in force: the declared one, or 300000 (0 for `invalid`). |
| `resources` | The declared resources, **at most 12**: first those that have a finding in this file, then the others, each group in the order of the file; the rest are counted in `resourcesOmitted`. `[]` for `empty` and `invalid`. |
| resource `id`, `kind`, `unit` | The declaration. |
| resource `samples`, `windowSamples`, `analyzedMs`, `binsFilled`, `gaps`, `longestGapMs` | The number of samples, the samples in the window, the length of the window (0 when it is empty), the non-empty bins (0 to 32), the number of gaps and the longest interval between consecutive window samples (0 with fewer than two). |
| resource `maxGrowthPerMinute` | The limit in force (3.2), in the unit per minute. |
| resource `trend` | `growing`, `step`, `recovered`, `plateau`, `stable` or `not_judged` (4.6). |
| resource `startLevel`, `endLevel`, `peakLevel` | The levels of 4.2, **as measured** (without the removal of a step); `null` when `not_judged`. |
| resource `ratePerMinute`, `tailRatePerMinute` | The rate and the tail rate of 4.3 on the series **with the step removed** when there is one, clamped to +-(2^53 - 1), in the unit per minute; `null` when `not_judged`. |
| resource `stepSize`, `stepMs` | The size and the time of the step (4.5); `null` when there is none. |
| resource `series` | The 32 values of the bins (for the chart): the value of bin `k` at the time `c_k` of 4.2, `null` for an empty bin; `null` when `not_judged`. The time of slot `k` is `warmupMs + floor((2k + 1) * analyzedMs / 64)` from the origin. |

**What each implementing task writes.** Everything above is computable from the file alone and the whole document is written by the implementing tasks of section 11. The format-and-parse task writes the members that are counts computable from the file alone (`declaredResources`, `samples`, `durationMs`, `warmupMs` and, per described resource, `id`, `kind`, `unit`, `samples`, `windowSamples`, `analyzedMs`, `binsFilled`, `gaps`, `longestGapMs`) and `logs`, with the members of the rules (`maxGrowthPerMinute`, `trend`, `startLevel`, `endLevel`, `peakLevel`, `ratePerMinute`, `tailRatePerMinute`, `stepSize`, `stepMs`, `series`) and `thresholds` `null`, exactly as B14 and B20 did; the rules task fills them. From the rules task on a member is `null` only where 4 says so (`not_judged`, no step) or the file is `empty` or `invalid`, and `thresholds` always holds the two values. For an `invalid` file the entry is `{ path, state: "invalid", session: null, declaredResources: 0, samples: 0, durationMs: 0, warmupMs: 0, resources: [], resourcesOmitted: 0 }`.

**Size.** The sink accepts at most 64 KiB of canonical JSON, 10000 values and 8 levels (`docs/module-interface.md` M19). The bounded parts are: at most 3 files; each with a path (4096 bytes at the worst: 1024 four-byte characters), three labels of at most 120 code points (480 bytes each), at most 12 resources with an id of 40 characters and 32 series values. **Computed worst case** (a scratch script outside the repository, canonical JSON as the sink measures it: sorted member names, no white space, UTF-8; every path and label of four-byte characters, every id of 40 characters, every level, rate and series value at 2^53 - 1 (a rate at its negative clamp), every time at 2^40 - 1, `logsTotal` 99999, `logsAnalyzed` 3, `declaredResources` 16, `samples` 200000 and 50000 per resource, `gaps` 49999, the limits in force at 2^40 (bytes) and 1000000 (items), `resourcesOmitted` 4, `kind` `gpu_memory`, `trend` `not_judged`, 12 resources, three identical entries): **54359 bytes (53.1 KiB), 1917 values, 6 levels** (values counted as the sink does: every member and every list item, not the root document), so a margin of 11177 bytes (17.1 percent) under 64 KiB; the three paths and nine labels (12288 + 4320 = 16608 bytes) and the 36 series (about 19.6 KB) are the largest parts. For comparison, 3 files of 10 resources would come to 48185 bytes, 4 files of 8 resources to 55970 and 3 files of 16 resources to 66707 (`resourcesOmitted` is 16 minus the described), which does not fit. **Nesting is exactly 6 levels at the deepest** (document 1, `logs` 2, an entry 3, `resources` 4, a resource 5, `series` 6; `session` is 4), so two levels of the sink's 8 are free; no member may be added below `series`. **The test computes the worst case and does not hard-code it**, as `AudioCuesResultSizeTest` does: it builds the largest file that the reader accepts (longest labels and paths, 16 resources, 50000 samples in each of four), runs it through the production path that makes the entry, repeats the entry three times and **asserts that it is below 64 KiB, 10000 values and 8 levels**, so a later change of a cap or a member fails the test and not a run. The caps (3 files, 12 resources, 32 slots) are constants of the module version.

**What the document does not carry** is the series of samples. The UI draws the trend from `series`, the levels and the limit; a chart of every sample would need a paged endpoint and a table of up to 200000 rows per file, a possible later additive change (SS-12), not part of the first minor.

## 6. The AI summary

The module's results are complete without AI. The summary is an **explanation**, written when the user asks for it, **exactly as the Audio Cues summary** (`docs/audio-cues.md` 6) and the Performance Budget summary are: on demand, previewed (system message, instruction, facts), asynchronous, queued one at a time, plain text of at most 4000 characters, never changing a severity, with a deterministic result that is identical with AI off, unconfigured, slow or failing.

**What the AI may do: describe.** It receives findings and counts and writes, in the user's language, what pattern they show (a resource that grows steadily, a jump that stayed, growth that stopped), why it matters in a long session (a slowdown, a crash after hours, running out of memory), and **what kind of cause is worth checking, as a hypothesis** (objects or listeners never released, a cache without a limit, handles opened and not closed, threads started and not ended, a scene that is not unloaded). **What it may not do:** change a finding, a severity, a rate or a trend; present a cause as a fact; say that growth over a window proves a leak; **estimate when the game would run out of memory** or any other projection (decision SS-17); name a resource, a time or a number that is not in the facts; give a command or code. The result a user acts on is the deterministic one (SS-9).

**It reuses the three operations that exist** (`GET .../ai-report/preview`, `POST .../ai-report`, `GET .../ai-report`, generic over the module id); the module becomes eligible when its bean implements `ReportEnricher` (`GET /modules` then says `aiReport` `true`). **What changes in the contract: only the instruction id** (`session_stability.report/1`, a string already open in the schemas) and the module's row in `GET /modules`.

- **What is sent: findings and counts, never files.** One `AiPrompt`: an instruction that is a constant of the module, and facts, which are data, within the caps of B5 (`max-facts` 50, `max-value-chars` 500, `max-data-chars` 12000), without raising them, in this order, so that when the renderer drops facts it drops the last:

  | Order | Fact label | Value (each at most 360 characters, cut by the module) |
  | --- | --- | --- |
  | 1 | `input` | `logs=<analyzed>/<total>`, how many are `invalid` and `empty`, the totals of resources, judged resources and resources in each `trend`, of samples, the largest `durationMs`, the `engine` and `build` labels of the first file that has at least one of them non-null (each cut at 60 code points, last in the line), as one line of `key=value` pairs |
  | 2 | `thresholds` | the two values of `thresholds`, as one line |
  | 3 | `omitted` | `findings=N resources=M`: how many findings and described resources are **not** among the facts below |
  | 4 | `resource1` ... `resource10` | one fact per described resource, across files, **in the order of the trend** (`growing` by rate, largest first; then `step` by size, largest first; then `recovered`, `plateau`, `not_judged` and `stable`; on a tie the order of the document), as `key=value` pairs in this order: `res` (the id), `kind`, `trend`, `rate` (`ratePerMinute`, or `-`), `limit` (`maxGrowthPerMinute`), `step` (`size@ms`, or `-`), `shape` (the series at slots 0, 6, 12, 18, 24 and 31, comma separated, `-` for an empty slot or without a series) and, **last**, `file` |
  | 5 | `finding1` ... `finding16` | one finding each, as `key=value` pairs: `severity`, `code`, the params in the alphabetical order of their names and, **last**, `path`; the first 16 by severity, then code, then path |

  **Cut order of a fact:** a value longer than 360 characters is cut at the end, at a code point boundary, so the last field (`file`, `path`) is the one that loses characters; every other field is bounded, so a long path never pushes a param out of its fact. **The bound holds at the widest values** (counted for this draft with a scratch script: a resource fact up to and including `file=` is at most 270 characters with a 40-character id, a 17-character rate, 13-digit limit and time and six 16-digit shape values; a finding fact up to and including `path=` is at most 294 characters with the full code (`session_stability.` is 18 of them), the longest being `session_stability.bytes_leak_suspected` with `maxTrendBytesPerMinute` at 2^40 (250 for `session_stability.resource_not_judged`); `input` is at most 294 with the widest counts and two 60-character labels), so at least 66 characters of a path always remain, and a test builds those values and asserts that no param is cut. At most 29 facts of at most 360 characters, 10440 characters of values as the hard bound (about 7800 at the widest widths counted above); **the renderer of B5 is the guarantee** (it drops the last facts that do not fit and says `truncated` in the preview and in the report), and a test builds the worst case. Paths, labels and resource ids are file-derived and travel only as fact values, which the renderer cleans, cuts and quotes as data between random delimiters (`SECURITY.md`: prompt injection); they are never part of the instruction.
- **The instruction** (constant `session_stability.report/1`, English; the model is asked to answer in the user's UI language by the system message of B5):

  > You are helping a game developer read the result of a stability check of a long play session. The data block holds the facts of one check of resource series that the game exported (memory, GPU memory, handles, threads, objects): for each resource, its kind, its trend (growing, step, recovered, plateau, stable or not judged), its growth rate per minute after the warm-up and the limit in force (bytes per minute for memory, units per minute for counts), the size and time of a step if there was one, and six points of its shape over the analysed window; the counts of the check; and up to 16 findings, each with a severity, a code and a path. A finding of suspected leak means the resource kept growing over the analysed window above the limit; a step means it rose once and stayed; a plateau means it grew and then stopped; a gap means that samples were missing. Write a short report in plain text, at most 250 words. First, one sentence on whether the session shows resources that keep growing. Then, for each resource with a finding, describe in a line what the facts show and why it matters in a long session, and say what kind of cause is worth checking (objects or listeners that are never released, caches without a limit, handles opened and not closed, threads started and not ended, a scene that is not unloaded). Mark every cause as a hypothesis to check in the game, not as a fact, and say that growth over a window is evidence and not proof of a leak. You must not change what the facts say, make up a rate or a time, estimate when the game would run out of memory, or give a command or code. Use only the facts given. If they are not enough to judge something, say so. Do not invent resource names.

  250 words and 800 tokens: as in `docs/manifest.md` 6, so a `ready` report is not cut in the middle of a sentence.
- **Not in 0.1.0:** a per-finding opinion, a comparison of two sessions in words, an automatic summary, a projection of when a limit would be reached (SS-17).

## 7. Security

The requirements of `SECURITY.md` "Analyzed inputs" and "AI" that this module meets, and the test that proves each:

| Requirement | How |
| --- | --- |
| Never execute, load or modify the input | The module reads through `InputFiles` only; the sandbox test forbids processes, reflection, class loading, the file system, the network and the parsers of the JDK and Jackson databind. A series file is data: a JSON document of integers and identifiers has nothing to evaluate, and the module never attaches to a process. |
| A hostile file ends in findings, not a crash or a read outside the input | Section 2 is a list of refusals with hard limits (size, depth, resources, samples per resource and per file, string length, duplicate names, encodings, the integer grammar, the time order). A resource id is only compared and printed; nothing in a file is used as a path. Hostile fixtures: an 8 MiB + 1 file, an 8 MiB file of compact valid samples (the peak of the memory test), 100000-deep nesting, a billion-element array header, 50001 samples in one resource, 200001 samples over five resources, 17 resources, a resource id that occurs twice, a lone surrogate, UTF-16, an integer of 5000 digits, a `t` of 2^40 and of 2^53 - 1, a `v` of 2^53 - 1 in every sample (the sums of the estimator stay exact), a `warmupMs` of 2^53 - 1, equal and decreasing times, 25 problems (20 and a marker), **a series of 50000 samples whose values alternate between 0 and 2^53 - 1** (every bin median and every slope at the extreme; the exact arithmetic never overflows), **200000 samples of one value** (all slopes zero, one sort of equal keys), **all but one sample of a resource inside one bin**, a symbolic link called `x.session-stability.json` (skipped by the core as `symlink`, a finding here), four candidates (three judged and a marker), and the worst-case result document (5.2). |
| Bounded work and memory | 2.8 and 4.9; a child JVM with a capped heap runs the hostile fixtures as `BuildIntegrityMemoryTest` and the Input Sequence, Performance Budget and Audio Cues memory tests do; a 200000-sample file under a generous time bound catches a quadratic implementation. |
| Untrusted text | Paths, labels and resource ids enter findings and the result as data that the sink validates and sanitises; no sentence comes from a file; the UI shows them as plain text in a bidi isolate (`docs/api.md`, "Untrusted text"). |
| Not authenticated | The documents say it (1): findings say "the series shows". |
| AI | Section 6: on demand, previewed, facts as data with random delimiters, plain-text output, no execution, no secret, off by default (`DECISIONS.md` #9), deterministic result unaffected, no authority over a trend, causes only as hypotheses, no projection. |

## 8. Examples

### 8.1 What a file looks like

The smallest useful file: one resource, a few samples (the file ends with one LF).

```json
{ "format": "shipcheck.session-stability", "formatVersion": 1,
  "session": { "name": "Soak test", "engine": "godot 4.4", "warmupMs": 0 },
  "resources": [ { "id": "process_memory", "kind": "memory", "unit": "bytes",
                   "samples": [ [0, 838860800], [10000, 841482240], [20000, 844103680] ] } ] }
```

It is `ok` (one resource, 3 samples, `durationMs` 20000) and has **one finding**, `resource_not_judged` (`low`): the window is 20000 ms, under the 900000 that a trend needs (`too_short`), with 3 samples and 3 filled bins. The module says it did not check, instead of calling the resource stable.

### 8.2 The generated sessions

The generator is exact; all numbers are integers. Two **profiles** share one script, sampling every 10 seconds (`i = 0 ... 360`, a 60-minute session) with the clock at `T0 = 7200000` milliseconds (the sample `i` has `t = 7200000 + 10000 * i`), `MiB = 1048576` and the wobble `w(i) = ((5 * i) mod 7 - 3) * MiB` (a small repeating swing of -3 to +3 MiB that a garbage collector would cause):

| Profile | `session.name` | Resources (index: id, kind, unit; value of sample `i`) |
| --- | --- | --- |
| `complete` | `Soak test, 60 minutes` | 0 `process_memory`, `memory`, `bytes`: `(600 + 8 * min(i, 30)) * MiB + w(i)` (it climbs during the first 5 minutes, the warm-up, and then only wobbles). 1 `open_handles`, `handles`, `count`: `400 + (i mod 3)`. 2 `worker_threads`, `threads`, `count`: `32`. All 361 samples each (1083 in all). |
| `broken` | `Soak test, 60 minutes` | 0 `process_memory`, `memory`, `bytes`: `800 * MiB + w(i) + 2621440 * max(0, i - 60)` (a leak of 2.5 MiB per sample, **15 MiB per minute, from minute 10**). 1 `gpu_memory`, `gpu_memory`, `bytes`: `1024 * MiB`, plus `512 * MiB` for `i >= 180` (**a step at minute 30**). 2 `open_handles`, `handles`, `count`: `200 + 8 * min(i, 220)` (grows 48 per minute until minute 36.7 and then stops), **no samples for `i = 250 ... 268`** (a hole of 200 s between two samples: 342 samples). 3 `worker_threads`, `threads`, `count`: `32`. 4 `scene_objects`, `objects`, `count`: `4000 + i`, only for `i = 0 ... 72` (**12 minutes**, 73 samples). 1498 samples in all. |

Each file is `{`, then the lines `"format": "shipcheck.session-stability",`, `"formatVersion": 1,`, `"session": {"name": "Soak test, 60 minutes"},`, `"resources": [`, and for each resource the line `{"id": "process_memory", "kind": "memory", "unit": "bytes", "samples": [` (members in the order `id`, `kind`, `unit`, `samples`, with the separators `", "` and `": "`), one row `[t,v]` per line (no spaces) with `,` after every row but the last, then `]}` (followed by `,` unless it is the last resource), then `]`, `}` and one LF. **Size and SHA-256** (computed by a scratch script that follows this layout; the sample test of the implementing task pins them, so a change of the generator fails a test, and patches this paragraph if the implementation differs): `complete` **18648 bytes**, `d920dec1636bb3f2e8f5248aaaa2b0a8d70a04840acf2d097ef63aee375b8793`; `broken` **28186 bytes**, `3288225c98971225d35d2ea3246b232bb576ac7e65100d9df82e67a87b07b5f6`. The samples are marked `-text` in `.gitattributes`, or stored only as the generated output of the script, so line-ending normalisation never changes a byte. The folder of a sample holds one file, `soak.session-stability.json`.

For both profiles: the origin is `7200000` (the first sample of every resource), so `x = 10000 * i`; the warm-up is the default 300000 (the file declares none), `a = 300000`, the window holds the samples `i = 30 ... 360`, `e = 3600000` and `D = 3300000`; a window sample is in bin `floor((i - 30) * 32 / 330)`, so a bin is 103125 ms and holds 10 or 11 samples; the middle of bin `k` is `c_k = 300000 + floor((2k + 1) * 3300000 / 64)`, for example `c_0 = 351562`, `c_1 = 454687`, `c_15 = 1898437` and `c_31 = 3548437`. The limits in force are the defaults: 5242880 bytes and 10 items per minute, so a step needs 52428800 bytes or 100 items. Bytes are written as MiB below where they are whole or half MiB.

### 8.3 The complete sample (`session-complete`)

Result: **no finding of `session_stability`** and none of `core`. The module ran: `logsTotal` 1, `logsAnalyzed` 1, `declaredResources` 3, `samples` 1083, `durationMs` 3600000, `warmupMs` 300000. Worked by hand:

- `process_memory`: 331 window samples, 32 filled bins, no gap (`longestGapMs` 10000). The wobble is 0 in most bins and the 32 bin medians are `840` MiB, except bins 1, 5, 7, 18, 20, 24 and 26, which are `839` MiB (7 bins). `start` is the lower median of `[840, 839, 840, 840]`, sorted `[839, 840, 840, 840]`, index 1: 840 MiB (880803840); `end` is 840 MiB; `peak` 840 MiB. Of the 496 pairs, `C(25,2) + C(7,2) = 300 + 21 = 321` join two bins of equal value (slope 0), more than half, so the median slope is exactly 0 and `r = 0`, `t = 0`. The increments have `typ = 0` and the largest excess is 1 MiB, under `10 * L = 52428800`. `0 > 5242880` is false: **`stable`**. The rise during the warm-up (600 to 840 MiB) is not in the window.
- `open_handles` (`400 + (i mod 3)`, bin medians all 401) and `worker_threads` (32): flat, `r = 0`, **`stable`**. For the handles `start` 401, `end` 401.
- The result document has the three resources in the order of the file (no finding), each with `trend` `stable`, `ratePerMinute` 0, `tailRatePerMinute` 0, `stepSize` and `stepMs` `null`, `maxGrowthPerMinute` 5242880 for the memory and 10 for the two counts, `windowSamples` 331, `analyzedMs` 3300000, `binsFilled` 32, `gaps` 0, `longestGapMs` 10000, `resourcesOmitted` 0. The complete document is a golden file of S2.

### 8.4 The broken sample (`session-broken`)

Findings of `session_stability`, in the canonical order of the core (path, line, code, params with sorted names), ids omitted, `line` and `excerpt` `null`, `location.path` `soak.session-stability.json`:

```json
[
  { "code": "session_stability.bytes_leak_suspected", "severity": "medium",
    "params": { "analyzedMs": 3300000, "endBytes": 1558183936, "maxTrendBytesPerMinute": 5242880, "resourceId": "process_memory",
                "resourceKind": "memory", "startBytes": 838860800, "trendBytesPerMinute": 15733657 } },
  { "code": "session_stability.bytes_step_up", "severity": "low",
    "params": { "minStepBytes": 52428800, "resourceId": "gpu_memory", "resourceKind": "gpu_memory", "stepBytes": 536870912, "stepMs": 1898437 } },
  { "code": "session_stability.resource_not_judged", "severity": "low",
    "params": { "analyzedMs": 420000, "binsFilled": 32, "minAnalyzedMs": 900000, "minBins": 24, "minSamples": 64,
                "notJudgedReason": "too_short", "resourceId": "scene_objects", "windowSamples": 43 } },
  { "code": "session_stability.series_gap", "severity": "low",
    "params": { "firstGapMs": 2690000, "longestSampleGapMs": 200000, "maxGapMs": 60000, "resourceId": "open_handles", "sampleGaps": 1 } }
]
```

Why each (worked by hand; the reference implementation confirms):

- **`bytes_leak_suspected` for `process_memory`.** The 32 bin medians in MiB are `800, 799, 800, 813, 839, 865, 891.5, 917.5, 943.5, 970, 996, 1022, 1048.5, 1074.5, 1100.5, 1119.5, 1153, 1172, 1198, 1224.5, 1250.5, 1276.5, 1303, 1329, 1355, 1381.5, 1407.5, 1433.5, 1460, 1486, 1512, 1538.5` (the leak starts at `i = 60`, inside bin 2: the first three bins are the wobble around 800 and the ramp of 15 MiB per minute is in bins 3 to 31). `start` is the lower median of `[800, 799, 800, 813]` = 800 MiB (838860800), `end` that of `[1460, 1486, 1512, 1538.5]` = 1486 MiB (1558183936), `peak` 1538.5 MiB (1613234176). **Step test:** the 31 increments have `typ` = 26 MiB (27262976) and the largest excess is 7.5 MiB (7864320, the increment 1119.5 - 1100.5 = 19 is below `typ` and the next, 33.5, is 7.5 above), under `10 * L = 52428800`: no step. **Rate:** 496 pairs; 406 of them (`C(29,2)`, the 29 bins 3 to 31) lie in the ramp; the 248th slope, index 247, is the fraction `102760448 / 391875` bytes per millisecond, and `floor(60000 * 102760448 / 391875)` is **15733657** bytes per minute (15.005 MiB; the ramp is exactly 15 MiB = 15728640). **Tail rate** (the last 8 points, 28 pairs, index 13): 15963775. **Verdict:** `r = 15733657 > L = 5242880`: growing; plateau needs `4 * 15963775 = 63855100 <= 5242880`: no; recovery needs `2 * (1613234176 - 1558183936) = 110100480 >= 1613234176 - 838860800 = 774373376`: no. A leak, `medium` because `r` is not over `4 * L = 20971520`.
- **`bytes_step_up` for `gpu_memory`.** The bin medians are `1024` MiB for bins 0 to 14 and `1536` MiB for bins 15 to 31: the step at `i = 180` (1800000 ms) falls inside bin 14, whose 10 samples are 5 low and 5 high, and the lower median of that bin is the low value, so the jump is between points 14 and 15. The increments are all 0 except `d_14` = 512 MiB; `typ` = 0 and `S = 536870912`; `S >= 10 * L = 52428800`, and `2 * (end - v_14) = 2 * (1610612736 - 1073741824) = 1073741824 >= S`: a **step**, `stepMs = c_15 = 1898437`. With the step removed the series is flat: `r = 0` and `t = 0`, **no leak**. Without the removal Theil-Sen alone would read the jump as growth: the exact rate of the series as measured is 11155759 bytes per minute, over the limit, which is why 4.5 removes the step before the estimate.
- **No finding for `open_handles`' growth: a plateau.** The handles grow 48 per minute until `i = 220` (36.7 minutes) and then stop. Bin 22 has no sample (the hole), so `m = 31`, `binsFilled` 31, `P = 465` pairs, index 232. The bin medians are `480, 560, 640, 728, 808, 888, 976, 1056, 1136, 1224, 1304, 1384, 1472, 1552, 1632, 1712, 1800, 1880` and then `1960` for all the remaining 13 points. `typ` = 80 and the largest excess is 8 (under 100): no step. The median slope is `56 / 103125` per millisecond, `floor(60000 * 56 / 103125)` = **32** per minute, over `L = 10`: growing. The tail (the last 8 points) is flat: `t = 0` and `4 * 0 <= 10`: a **plateau**, cleared, so no `items_leak_suspected`. The result says so: `trend` `plateau`, `ratePerMinute` 32, `tailRatePerMinute` 0, `startLevel` 560, `endLevel` 1960.
- **`series_gap` for `open_handles`.** The samples `i = 249` (`x` 2490000) and `i = 269` (`x` 2690000) are 200000 ms apart, over 60000: one gap, `longestSampleGapMs` 200000, `firstGapMs` 2690000. It is the only gap.
- **`resource_not_judged` for `scene_objects`.** 73 samples up to `x` 720000; the window starts at 300000: 43 samples (`i = 30 ... 72`), `D = 720000 - 300000 = 420000` under 900000: `too_short` (the first failing reason; the 43 samples are also under 64). The 43 samples fill all 32 bins (a bin is 13125 ms and the samples are 10000 apart), `binsFilled` 32.
- `worker_threads` is flat (**`stable`**).

**The result document** has `logsTotal` 1, `declaredResources` 5, `samples` 1498, `durationMs` 3600000, `warmupMs` 300000, `resourcesOmitted` 0, and, in this order (the four with a finding in the order of the file, then the other one):

| `id` | `samples` | `windowSamples` | `analyzedMs` | `binsFilled` | `gaps` | `longestGapMs` | `maxGrowthPerMinute` | `trend` | `startLevel` | `endLevel` | `peakLevel` | `ratePerMinute` | `tailRatePerMinute` | `stepSize` | `stepMs` |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `process_memory` | 361 | 331 | 3300000 | 32 | 0 | 10000 | 5242880 | `growing` | 838860800 | 1558183936 | 1613234176 | 15733657 | 15963775 | `null` | `null` |
| `gpu_memory` | 361 | 331 | 3300000 | 32 | 0 | 10000 | 5242880 | `step` | 1073741824 | 1610612736 | 1610612736 | 0 | 0 | 536870912 | 1898437 |
| `open_handles` | 342 | 312 | 3300000 | 31 | 1 | 200000 | 10 | `plateau` | 560 | 1960 | 1960 | 32 | 0 | `null` | `null` |
| `scene_objects` | 73 | 43 | 420000 | 32 | 0 | 10000 | 10 | `not_judged` | `null` | `null` | `null` | `null` | `null` | `null` | `null` |
| `worker_threads` | 361 | 331 | 3300000 | 32 | 0 | 10000 | 10 | `stable` | 32 | 32 | 32 | 0 | 0 | `null` | `null` |

The `series` of `process_memory` is the 32 bin medians listed above, each times 1048576 (the full list of bytes is in the golden file); that of `gpu_memory` is 15 times 1073741824 and then 17 times 1610612736, that of `scene_objects` is `null`, and in that of `open_handles` the slot of bin 22 is `null`. The complete document is a golden file of S2.

### 8.5 The same folder in a zip with a wrapper folder

`soak-wrapped.zip` is the broken folder packed as `Soak-0.3/soak.session-stability.json`. The findings are those of 8.4 with the wrapper on `location.path` and on the result's `path`. An entry `__MACOSX/._soak.session-stability.json` is not a candidate and is never read.

### 8.6 Files that are not valid

`H` stands for `"format":"shipcheck.session-stability","formatVersion":1` and `R` for `"resources":[{"id":"mem","kind":"memory","unit":"bytes","samples":[[0,1],[1000,2]]}]`. Each document is one line and one LF. Every finding is `log_invalid` (`high`) with `location.path` the file; the table gives `sessionProblem` and `sessionPointer` (and `location.line` for `syntax`). The state is `invalid` and no rule runs.

| Document (shortened) | `sessionProblem` | `sessionPointer` |
| --- | --- | --- |
| `{ "format": ` (cut off) / an empty file | `syntax` (`location.line` 1) | `""` |
| `[]` | `wrong_type` | `""` |
| `{"format":"other","formatVersion":1}` | `invalid_value` | `/format` |
| `{H` with `formatVersion` 2 and `"resources":[[true]]}` (the only finding) | `unsupported_version` | `/formatVersion` |
| `{H}` | `missing_member` | `/resources` |
| `{H,"resources":[]}` | `invalid_value` | `/resources` |
| 17 resources | `too_many_items` | `/resources` |
| a resource with `"id":"Mem"` | `invalid_value` | `/resources/0/id` |
| two resources with `"id":"mem"` | `duplicate_name` | `/resources/1/id` |
| a resource with no `kind` / with `"kind":"cpu"` | `missing_member` / `invalid_value` | `/resources/0/kind` |
| a resource with no `unit` / `"unit":"mb"` / `"kind":"memory"` with `"unit":"count"` | `missing_member` / `invalid_value` / `invalid_value` | `/resources/0/unit` |
| a resource with no `samples` | `missing_member` | `/resources/0/samples` |
| `"maxGrowthPerMinute":0` (and 1099511627777) | `invalid_value` | `/resources/0/maxGrowthPerMinute` |
| `"colour":1` in a resource | `unknown_member` | `/resources/0/colour` |
| `"samples":[[0]]` (a short row) | `invalid_value` | `/resources/0/samples/0` |
| `"samples":[[5,1],[5,2]]` (equal times) and `[[5,1],[4,2]]` | `time_order` | `/resources/0/samples/1/0` |
| `"samples":[[1.5,1],[2,-1],[3,"x"]]` (three findings) | `invalid_value`, `invalid_value`, `wrong_type` | `/resources/0/samples/0/0`, `/resources/0/samples/1/1`, `/resources/0/samples/2/1` |
| `"samples":[[1099511627776,1]]` (2^40) | `invalid_value` | `/resources/0/samples/0/0` |
| `"samples":[[0,9007199254740992]]` (2^53) | `invalid_value` | `/resources/0/samples/0/1` |
| `"session":{"warmupMs":3600001}` | `invalid_value` | `/session/warmupMs` |
| `"session":{"name":""}` | `invalid_value` | `/session/name` |
| `"session":{"mood":"x"}` | `unknown_member` | `/session/mood` |
| `{H,"resources":[...],"resources":[...]}` | `duplicate_key` | `/resources` |
| `{H,R,"x-a":[[[[[[1]]]]]]}` (seven levels) | `too_deep` | `""` |
| 25 rows `["a",0]` in one resource | 20 x `wrong_type`, then 1 x `more_problems`; the findings are stored in the canonical order of the core (path, line, code, params as canonical JSON by code point), not in the order of the read: `more_problems` (pointer `""`) first, then `/resources/0/samples/0/0`, `/resources/0/samples/1/0`, `/resources/0/samples/10/0` ... `/resources/0/samples/19/0`, `/resources/0/samples/2/0` ... `/resources/0/samples/9/0` | `""` and `/resources/0/samples/0/0` ... `/resources/0/samples/19/0` |
| 50001 samples in one resource (about 0.4 MB) | `too_many_items` | `/resources/0/samples` |
| four resources of 50000 samples and a fifth of 1 (200001 in all) | `too_many_items` | `/resources` |
| a version 2 file with 50001 samples (the version is checked first) | `unsupported_version` | `/formatVersion` |
| 8 MiB + 1 bytes | `too_large` | `""` |
| a candidate whose read fails (the file grew or vanished, an unexpected exception); the others are judged | `unreadable` | `""` |

**A valid file with nothing in it:** `{H,"resources":[{"id":"mem","kind":"memory","unit":"bytes","samples":[]}]}` is `ok` as a document but has no sample: state `empty`, and one `session_stability.log_empty` (`medium`). A file in which one resource is empty and another has samples is `ok`, and the empty resource has `resource_not_judged` (`too_short`, `analyzedMs` 0). **Equal times are not valid** here (2.6), unlike `audio_cues`. **A resource with one sample** is valid and `not_judged`. **Files that are not candidates:** `Soak.Session-Stability.JSON`, `.session-stability.json`, `a.session-stability.json.txt`, `shipcheck.manifest.json`, `__MACOSX/a.session-stability.json`, `Saved/._a.session-stability.json`. An input with only these has the module `skipped`. Four valid files: the first three are judged and one `session_stability.logs_not_analyzed` (`medium`, `location.path` `null`) has `maxSessionLogs` 3 and `sessionLogsTotal` 4.

### 8.7 Producing a series file (guidance, not a rule)

A producer needs a timer, a place to read each counter and a way to write one JSON file at the end of the session. Nothing below is engine API; the engine's own names are the producer's to find.

1. **At start** write the declaration: one entry per counter with an id, the kind and the unit, and, if the game grows by design (a cache that is meant to fill), a `maxGrowthPerMinute` for that counter. Declare a `warmupMs` as long as the game takes to load, fill its pools and reach its steady state.
2. **Every second or every few seconds** read each counter and append `[t, v]` with the engine's monotonic clock in milliseconds. Reading a handful of counters once a second costs the game nothing; a rate under one sample a minute leaves no data for the trend (4.4). Memory counters: the engine's allocated bytes (`Profiler.GetTotalAllocatedMemoryLong()` in Unity, `FPlatformMemory::GetStats()` in Unreal, `OS.get_static_memory_usage()` in Godot); handles and threads from the operating system's counters for the process.
3. **At the end** write the document, or, for a very long session, one file per stretch (4.10). A harness that plays a scripted loop for an hour gets the same data without a person.

## 9. Tests the tasks bring

Beyond the table of "Tests every module brings" in `docs/module-interface.md`:

| Test | Layer | Task | What it proves |
| --- | --- | --- | --- |
| Golden, sample inputs | unit | S1, S2 | The complete (8.3), the broken (8.4) and the wrapped zip (8.5), the empty file and the invalid files of 8.6 give exactly the findings and the result document written above, as JSON files in the test resources; one fixture per code at least. The sample files are built in memory by the generator of 8.2 (`SampleSessions`), and their size and hash are asserted. |
| File parser | unit | S1 | Every row of sections 2.1 to 2.8: each `sessionProblem` has a fixture (the table of 8.6 included), limits at their edge and one over, the 20-violation cap and its marker, a BOM, UTF-16, a lone surrogate, duplicate names at every level and inside `x-` members, the integer grammar (a sign, a fraction, an exponent, 17 digits, `0`, a leading zero), row length, kind and unit agreeing, strictly increasing times (equal and decreasing), format checked before the rest, structure before samples, the per-resource and the per-file sample caps, pointer length 128, line numbers with LF, CRLF and CR. |
| Hostile files | security | S1 | The fixtures of section 7 end in findings in bounded time and memory: a child JVM with a capped heap sized from 2.8 and the control run that must fail; the extreme-value series and the single-bin series under a generous time bound; a file whose read fails (a fake `InputFiles` that throws `IOException`, a `RuntimeException`, a size that differs) is `unreadable` while the next file is judged and the result is written. |
| Discovery, applicability, `selfCheck` | unit | S1 | The name rule (suffix, stem, case, depth, `skippedEntries()` with backslashes and `./`), three judged and a marker for the fourth, two spellings counted once, a skipped candidate, the module `skipped` with no candidate and with `moduleIds`, `selfCheck` failing makes it `unavailable`. |
| Window, bins and gaps | unit | S2 | The window start at the warm-up (a sample at exactly `w` is in, one millisecond before is out), the declared and the default warm-up, the bin of a sample at every edge (`D * 32` boundaries, the last sample in bin 31), empty bins skipped and counted, the lower median of a bin of even and odd size, the evidence minimums at their edge and one over (`D` 899999 and 900000, 63 and 64 samples, 23 and 24 bins), the reason order of `resource_not_judged`, a gap at 60000 and 60001. |
| Estimator | unit | S2 | The exact median of slopes against a brute-force `Fraction` reference on random series with a fixed seed (a test, not the module): a line, a line with outliers, a step, a flat series, a shrinking series (negative rate, the floor toward minus infinity), the extreme values of 2.8 without overflow, `P` of 496, 465 and 276 slopes, the tail on 8 points, equal slopes and negative zero. |
| Step, plateau, recovery | unit | S2 | The properties of 4.7 as tests; a step at 9 and 10 times the limit, one that does not stay (a rise and a return), a step and a leak on one series (two findings), a ramp that is not a step, a plateau at `4 * t = L` and one over, a recovery at exactly half and one unit under, a resource that is growing and cleared (no finding, `trend` in the result), the order `growing`, `step`, `recovered`, `plateau`, `stable`. |
| Rules | unit | S2 | One test per rule and code at the edge of its threshold and one over: `r` equal to and over `L`, `r` equal to and over `4 * L` (`medium` and `high`), the two units with the same shape giving the two families of codes, a per-resource `maxGrowthPerMinute` over the property, the same result with the samples in a different locale, time zone and thread count. |
| Property resolution | unit | S2 | Each of the two properties takes effect, is in the finding and in `thresholds`, and a value out of range stops the start naming the property (`SessionStabilityPropertiesIT`). |
| Result document | unit, functional | S1, S2 | 5.2 for each state, the file-level members in S1 with the rule members and `thresholds` `null`, resources with findings first (at most 12 described), `series` with `null` for an empty bin, the depth of 6 levels, the worst case of 5.2 (`SessionStabilityResultSizeTest` computes it and asserts the three limits of the channel), stored only when the module `completed`, the `GET` of `docs/api.md`. |
| AI summary | unit, functional | S3 | With a fake AI client: the facts, the system message and the instruction of section 6 exactly (a golden prompt), `preview.instruction` equals the string given to the `AiPrompt`, the preview facts equal the facts of the captured request, the worst-case facts fit or `truncated`, `GET /modules` says `aiReport` true, no change of any finding with AI off or failing, and the instruction never carries a file-derived string. |
| Acceptance | acceptance | each | The acceptance test of each of S1 to S3 (named after its task id, as `docs/testing.md` requires): given the sample inputs, when a run is created through the API (with and without `moduleIds`), then the findings and the result document are those of this document. |

The samples of section 8 become fixtures for the integrated smoke and the end-to-end UI test of the infra lane, from a script that follows 8.2, as the Audio Cues logs, the performance captures and the UI and layout exports did; the unit tests use the same bytes from a map of path to bytes.

## 10. Decisions for the owner

Choices the documents did not fix. The recommended answer is what this draft says; each is easy to change before approval.

| # | Question | Recommended answer | Alternatives |
| --- | --- | --- | --- |
| SS-1 | The input is **one strict JSON document** per file (`*.session-stability.json`, 8 MiB), read with the existing `SafeJson` and the manifest's parse profile, with **integers only** (milliseconds, bytes, counts), **one series per resource** as compact rows `[t, v]`, and the declarations (kind, unit, limit) inside the file. | Yes. No new parser or dependency; every defence of the manifest, recordings, captures and logs is reused and tested; one self-contained file; no REST or database change; each resource has its own times, so a hole in one series does not break the others. | One row per time with a value per resource (a shared grid: a missing reading has no representation); CSV or JSON Lines (a second hand-written parser, which the module interface forbids); the profiler's own export per engine (an import per engine). |
| SS-2 | **The overlap with Performance Budget: a separate module that does not read Performance Budget's captures and does not change PB7.** Performance Budget keeps its ceiling (`memory_over`) and its per-visit growth (`memory_growth`); this module adds the **long-session trend** (a window after a warm-up, 32 medians, an exact estimator), **several resources** and units, **a default limit**, **step, plateau and recovery**, **gaps** and **not enough data** (1.3). A game that exports both gets both, with different codes. | Yes. The two answer different questions with different data (frames of scenes against samples of a session), and a separate file keeps both formats small and strict. | Fold this into Performance Budget as a long-session mode of the capture (a larger capture format and one module that does two jobs); have this module read `memoryBytes` from a capture (a coupling between two formats and two approvals); remove `memory_growth` from Performance Budget (a breaking change of an approved contract). |
| SS-3 | **The estimator is Theil-Sen on 32 bin medians, exact on integers** (4.2, 4.3), the lower median of the pairwise slopes, rate `floor(60000 * num / den)`. | Yes: the median of the samples of a bin removes spikes, the median of slopes resists outliers (up to about 29 percent) with no tuning parameter and no float, the work is a sort of at most 496 fractions whatever the sampling rate, and it is reproducible byte for byte. | Least squares on integers (exact too, but one step or spike drags the line); a median of the increments between neighbouring bins (31 short baselines, noisier); Theil-Sen on every sample (`O(n^2)` pairs, 1.25 billion for one resource at the cap); a float regression (forbidden, D5). |
| SS-4 | **The warm-up is declared by the game** (`session.warmupMs`, 0 to 3600000; default 300000, a constant of the module version) and is not a property; a window must still hold 15 minutes, 64 samples and 24 bins after it. | Yes: only the game knows when it has loaded and filled its pools, the declaration is visible in the file and in the result, and `docs/module-interface.md` D7 keeps what is measured out of the properties. The evidence bound stops a producer from hiding a leak behind a huge warm-up. | A property (a second source of truth that is not in the file; against D7); a fraction of the session (10 percent: scales, but a 20-minute session would exclude 2 minutes and a 2-hour one 12); no warm-up (every game's loading would look like growth). |
| SS-5 | **A default limit per unit and per minute** (`max-growth-bytes-mib-per-min` 5, `max-growth-items-per-min` 10, properties), overridable per resource by `maxGrowthPerMinute`; the value in force is in the finding and in `thresholds`; **`high` above four times the limit**. | Yes. After a warm-up and over at least 15 minutes, a resource that still grows by 300 MiB an hour is worth a look, a team that disagrees moves the property or declares the exception, and the 15 MiB per minute of the candidate's demo is `medium` (three times the default). | No default as in PB-7 (the module would report nothing until a game says a limit, so the demo would find nothing); a limit relative to the current level (a share per hour: fairer between 200 MiB and 12 GiB games, but another definition to explain and test); one default per kind. |
| SS-6 | **Step growth is a finding of its own, `low`, and is removed before the rate is judged** (4.5): a jump of at least ten minutes of the limit that stayed is `bytes_step_up` or `items_step_up`, and the leak rule works on the series without it, so a jump never reads as a leak and a leak behind a jump is not hidden. | Yes: "went up once and stayed" and "keeps going up" are different problems with different fixes, and the exact rule needs only the increments between bins. | No step finding (a persistent 500 MiB rise would be silent when it stays under the leak limit); a step as `medium` (it does not grow with time, so it should not rank with a leak); a step rule on the raw samples (noisier). |
| SS-7 | **A plateau and a recovery clear a suspicion without hiding it** (4.6): growth that stopped in the last quarter of the window (`4 * t <= L`) or was given back by at least half is not a finding, and its `trend`, rate and levels are in the result. | Yes: a cache that filled or a scene that unloaded is the commonest false alarm of a leak check, and showing the cleared series keeps the check honest and lets a developer disagree. | No clearing (every streaming game is flagged); clearing only by recovery (a bounded cache would be flagged); a plateau tested on the whole window (it would clear a slow leak). |
| SS-8 | **Missing evidence and missing data are findings, `low`**: `resource_not_judged` (the session is too short, has too few samples or too few bins) and `series_gap` (more than 60 s between samples). | Yes: a check that was not made must not look like one that passed (as AC-12 of Audio Cues); both are `low` because they do not say the game is wrong. | Statistics only (a clean report on a 5-minute session); `medium` (they would rank with real problems). |
| SS-9 | **Severities:** `high` for an invalid file and for a leak above four times the limit; `medium` for a leak, an empty file and more files than are judged; `low` for a step, a gap and a resource that was not judged. **The AI never decides a trend, a rate or a severity.** | Yes. The constants (4 times, 10 minutes, 8 points, 60 s) are part of the module version, so tuning one is a minor of the module. | All `medium`; `critical` for a very fast leak (nothing in the module blocks a release). |
| SS-10 | **The unit splits the growth codes in two families** (`bytes_*` with `...Bytes` params, `items_*` with `...Items` params): four codes instead of two, because rule 2 of the param naming rules forbids one name whose unit depends on another param. | Yes: it keeps the naming rules unchanged and every message renderable from its own params. | One pair of codes with a `resourceUnit` enum and unit-neutral names (needs a change to the naming rules of `docs/api.md`, which the backend owns, but which is an approved contract); only `bytes` in 0.1 (no handle or thread leaks, which the candidate names). |
| SS-11 | **Caps:** 16 resources, 50000 samples per resource, 200000 per file, **3 files per run**, 12 described resources per file and 32 series slots in the result (2.8, 1.1, 5.2); the worst case, computed by the test, is **54359 bytes** of the 64 KiB, with 1917 values and 6 levels. | Yes: reachable by an hour of play with a dozen counters at a second each, and the margin is above 10 percent (17.1 percent). | 4 files of 8 resources (55970 bytes) or 3 files of 10 (48185) for more margin; 16 described resources (66707 bytes, does not fit). |
| SS-12 | **The result document is a summary** (the 32 bin medians, the levels, the rates, the step), which the UI draws as a trend chart of the analysed window, with the limit beside the rate; a raw series endpoint and the projection of a rate are out of 0.1. | Yes: the 64 KiB channel cannot hold 200000 samples; the UI task needs only the shape the module already has. | A paged series endpoint now (a second copy of up to 200000 rows per file); a downsampled series of every second (a second estimator for the UI). |
| SS-13 | **No approved contract is changed incompatibly; the next REST minor (the next REST minor after the modules approved before it, 0.7.0 if it is the first; the coordinator assigns it) is an additive minor of the backend's own contract.** The module is a new module id (`session_stability`) that reuses `moduleIds` (REST 0.4.0), the result endpoint, the AI report operations and the properties clause of `docs/module-interface.md` 0.1.6 as they are. What is **added** is the REST minor: nine finding codes and the params they use (`sessionProblem`, `sessionPointer`, `maxSessionLogs`, `sessionLogsTotal`, `resourceId`, `resourceKind`, `notJudgedReason`, `analyzedMs`, `minAnalyzedMs`, `windowSamples`, `minSamples`, `binsFilled`, `minBins`, `sampleGaps`, `longestSampleGapMs`, `firstGapMs`, `maxGapMs`, `stepBytes`, `minStepBytes`, `stepItems`, `minStepItems`, `stepMs`, `trendBytesPerMinute`, `maxTrendBytesPerMinute`, `trendItemsPerMinute`, `maxTrendItemsPerMinute`, `startBytes`, `endBytes`, `startItems`, `endItems`: 30 new names) in `FindingCode` and `Finding.params`, the schemas `SessionStabilitySummary` and its parts, `SessionStabilityState` and `SessionStabilityResult` in the `ModuleResult` `oneOf`, the instruction id; and, for consumers, texts in the frontend locale files (`findings.session_stability.<code>.title/description/remediation`, `values.session_problem.<value>`, `values.resource_kind.<value>` and `values.not_judged_reason.<value>` in every shipped locale: `en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`, `docs/i18n.md`). | Yes. | Folding the module into another (a different meaning of "file", a larger result document). |
| SS-14 | **Names and units:** the module id `session_stability`; the file suffix `.session-stability.json`; the format name `shipcheck.session-stability`; times in whole milliseconds, values in bytes or in units, rates per minute; params `...Bytes`, `...Items`, `...PerMinute`, `...Ms`. | Yes. | A different suffix (`.resources.json`); a time in seconds with decimals (rounding and a float risk, D5); MiB in the file (a rounding step the module would have to guess). |
| SS-15 | **A declared kind and unit, in agreement, no default:** `memory` and `gpu_memory` are bytes, `handles`, `threads` and `objects` are counts, `other` is either (2.5); a disagreement is an invalid file. | Yes: a producer that wrote a count as bytes would otherwise get a limit of 5 MiB per minute applied to a handle count. | A default unit from the kind (the producer states less, and a typo is silent); only the unit (the UI would lose the kind). |
| SS-16 | **No process attachment, no profiler, no execution and no replay.** The module never samples a game, never runs it and never attaches to a process (`DECISIONS.md` #49); the file is the game's claim and is not authenticated. | Yes. | A sampler shipped with ShipCheck that runs the build for an hour to produce the series (executes the build; any such feature needs its own decision first). |
| SS-17 | **No projection.** The module and the AI never say when a resource would reach a limit or run out; a rate is a statistic and the result does not carry an estimate of the future. | Yes: a projection needs a model of the game's own behaviour (a plateau, a level change), and a number the model invents carries false authority; it could be added later as an exact `limit / rate` computed by the module with its own evidence. | An exact "minutes to the declared ceiling" in the finding now (a ceiling is Performance Budget's, and a second place for a limit); the AI estimating it (not reproducible). |
| SS-18 | **The AI summary** reuses the three operations of REST 0.3.0 by module id and changes no endpoint (only the instruction id and `aiReport`); it describes, offers causes as hypotheses to check, never gives a command or code, never a projection, and the preview shows all of it before anything is sent. **This departs from `docs/modules.md` candidate 8 in one respect only:** there the AI "suggests possible causes", here it may suggest them as marked hypotheses and nothing else. | Yes, as for Audio Cues and Performance Budget. | A separate endpoint; an automatic summary at the end of a run (a surprise upload and cost); no causes at all (less useful to the developer the candidate is written for). |
| SS-19 | **Strictly increasing time** (equal times are `time_order`) and a time range of 0 to 2^40 - 1 milliseconds (34 years), values of 0 to 2^53 - 1. | Yes: two values at one instant are ambiguous, and the range keeps every time under 13 digits and every result under the 64 KiB. | Non-decreasing as the events of `audio_cues` (a rule for ties the module would have to invent); a 2^53 range (larger numbers in the result, a smaller margin). |
| SS-20 | **After approval the coordinator reconciles `docs/modules.md`** (a root-level document that the backend lane does not edit): its candidate 8 says the module "flags the suspected leak" from "a series that grows by 15 MB per minute after 10 minutes", which this document implements as the broken sample (15 MiB per minute from minute 10) with a warm-up, evidence and a plateau test added, and the comparison table and the list of modules built should name `docs/session-stability.md`. | Yes. | Leave `docs/modules.md` as the brainstorm it says it is. |

## 11. Delivery

A proposal for the coordinator, split the way B20 and B21 split Audio Cues (the format and the structure first, the rules and the AI next, then the interface and the samples); the task IDs are the coordinator's to assign, so S1 to S5 below are placeholders (B24 is this documentation task only). Nothing is started before the owner approves this document.

| Task | Lane | Delivers | Does not |
| --- | --- | --- | --- |
| **S1, format and parse** | backend | This format, approved first; the REST minor merged into `docs/api.md` and `docs/api.openapi.yaml` behind pending sets (all nine codes, the param schemas and the result schema published whole, as 0.4.0 to 0.6.0 were), its entry in `ModuleResult`; the module bean `io.shipcheck.backend.modules.session_stability` with its descriptor, discovery SS1, `appliesTo`, `selfCheck`, the parse and validation SS2 on `SafeJson`, the model SS3 (resources, samples as primitives), the codes `log_invalid`, `log_empty`, `logs_not_analyzed`; the file-level result document with every member of the rules and `thresholds` `null`; the golden, parser, hostile, memory, discovery and result-size tests; its acceptance test. | The rules SS4 to SS7, the two properties, the AI summary. |
| **S2, rules** | backend | SS4 to SS7, the six rule codes (`resource_not_judged`, `series_gap`, the two step codes and the two leak codes) and their severities, the two properties and their validation, the bins, the exact estimator, the statistics, `series` and `thresholds` of the result document, the sample files as golden files with their sizes and hashes confirmed or patched into 8.2 and the hand-worked numbers of 8.3 and 8.4 confirmed; the window, estimator, rules and property tests; its acceptance test. | New file formats. |
| **S3, AI summary** (small, may be folded into S2) | backend | `ReportEnricher` of the module, the facts, the instruction `session_stability.report/1`, the golden prompt, the worst-case test; `GET /modules` says `aiReport` true. | A new endpoint. |
| **S4, UI** (frontend lane, after the REST client is regenerated) | frontend | The Session Stability results screen: per-resource cards with the kind, the trend and the numbers, a trend chart from `series` (the analysed window only, so there is no warm-up to shade; the limit is a rate, so it is stated beside the rate on the card and no limit line is drawn over the document), the step marker at `stepMs` and the holes of a gap, the findings list, the AI summary with its preview; the texts of the new codes in every shipped locale (`docs/i18n.md`: the namespace `session_stability`, `session_stability.pointer_root`, `session_stability.state.*` and `session_stability.trend.*` with `enumLabels` entries, `values.session_problem.*`, `values.resource_kind.*`, `values.not_judged_reason.*`, and `modules.name.session_stability`, a translated description as 0.5.1 says: proposals `Session stability`, `Estabilidade de sessão`, `Estabilidad de sesión`, `セッションの安定性`, `세션 안정성`, `会话稳定性`, `工作階段穩定性`, for the F10-style review); a clarification patch of `docs/i18n.md` is the frontend lane's. | A raw-series view; a projection. |
| **S5, samples and end-to-end** (infra lane) | infra | `make samples` also writes `session-complete`, `session-broken` and the wrapped zip, by script from 8.2 (and the invalid documents of 8.6); the sample expectations; the smoke of the full flow; the end-to-end UI test (run on each sample with each module, the findings against the expected codes, screenshots) and the plan for the test-only MCP tester. | Product code. |

Order and dependencies: the format is approved first; S1, then the infra samples script of S5 (it needs only this document), can run in parallel with the frontend's generated client after the REST minor is merged; S2 comes before the UI of S4 is wired to real numbers; S3 and the UI's AI panel come last. The REST minor is merged by whichever of `docs/ui-contrast.md`, `docs/layout-stress.md` and this document is implemented first, and the others take the next numbers; the 30 params of this document are all new, so the order does not change any of them. The coordinator adds the CHANGELOG, ROADMAP and `SECURITY.md` lines with each task and the contract bump (`docs/api.md`, the text rows "Texts the frontend must provide") with S1, and reconciles `docs/modules.md` (SS-20) on approval.
