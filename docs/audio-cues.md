# Audio cue log format and the Audio Cues module

| | |
| --- | --- |
| Version | **0.1.2** (format version **1**) |
| Status | **approved** by the owner on 2026-12-17 (`DECISIONS.md`, Approvals). B20 confirmed the sizes and hashes of 8.2 and the arithmetic of 5.2 (the test builds 58208 bytes, 1602 values, 6 levels from the real generator with every member at its widest, under the 58498 bytes bound of 5.2, which also counts a `cuesOmitted` of 64 that 64 cues cannot reach) and made 8.6 state the stored order of the findings. |
| Owner | backend lane (B19) |
| Consumers | backend (the implementing tasks of section 11), the sample logs of the infra lane, the Audio Cues UI of the frontend lane (timeline), the AI summary |
| Module | id `audio_cues`, version `0.1.0`, `moduleApi` `0.1` (`docs/module-interface.md` 0.1.6) |
| Related | `docs/performance-budget.md` and `docs/input-sequence.md` (the models of this document; their strict reader, discovery, result channel and AI summary are reused, not redefined), `docs/module-interface.md`, `docs/api.md` ("Findings", "Param naming rules", the module result endpoint, the AI report operations), `docs/i18n.md`, `docs/modules.md` (candidate 2), `docs/manifest.md` (3.1, the parse profile), `SECURITY.md` ("Analyzed inputs", "AI"), `DECISIONS.md` #9, #10, #36, #41, #42, #49 |

"Must", "never" and "may" are normative. Only the backend lane edits this file. A change after approval bumps the version, and the coordinator opens follow-up tasks for the consumers.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-17 | First draft (reviewed: worst case 58498 bytes with the state `ok`, decisions AC-15 to AC-18 added, integer division stated): the audio cue log format and its discovery, the cue catalogue (what is essential and what counts as a visual alternative, both declared by the game), the matching and the rules, the structure findings, the result document, the AI summary, the generated sample pair, the decisions for the owner and the proposed delivery. |
| 0.1.1 | 2026-12-17 | Status approved (owner, 2026-12-17); B20 confirmed 8.2 (sizes 1061 and 1329 bytes, the SHA-256 hashes) and 5.2; 8.6 states that the 20 + 1 problems of the 25-row log are stored in the canonical order of the core (`more_problems` first, then the pointers by code point). No format change. |
| 0.1.2 | 2026-12-17 | B21 (rules and AI summary): section 6 states the order of the cue facts (uncovered occurrences descending, then cues with a finding, then the order of the document); 5.2 says that the first implementing task (B20) fills the counts that are computable from the log alone (`declaredCues`, `declaredVisuals`, `audioEvents`, `visualEvents`, `flavorOccurrences`, `durationMs` and the `occurrences` of each cue), so only the members of the rules and the `timeline` are `null` there; the numbers of 8.3 and 8.4 (findings, counts, `uncoveredMs`, `timeline`) were confirmed by the implementation without a change; no format change. |

## 1. What this is, and where the logs are

An **audio cue log** is a file written by a game (or by a test harness that plays it) during a play session. It holds two things: a **catalogue** in which the game declares every audio cue it can play ("enemy_footstep_near"), whether the cue is essential to play, and which **visual events** (a radar ping, a caption, a banner) are its alternative; and the **events** of the session: when each cue was played and when each visual event happened. The **Audio Cues module** (`audio_cues`) reads such logs from the input of a run and reports, per essential cue, where a player who cannot hear it (a deaf player, a player with the sound off, a loud room) would have missed it: no declared alternative at all, never an alternative, an alternative only some of the time, or an alternative that does not say where the sound came from.

It is candidate 2 of `docs/modules.md` ("Auditor for Essential Audio Cues Without Visual Alternatives"). It answers "an enemy walks up behind a deaf player and nothing on screen says so", from data that any engine can export with a small hook on its sound and UI functions (8.7 gives guidance). The log is the **data of a play session**, not a build: the module needs no engine knowledge and works on every engine and on `generic` (`DECISIONS.md` #10). There is no engine adapter, no capability, and the module never opens an audio file (AC-13).

**What it does not do.**

- It does not execute, load or modify anything of the input, does not run the game and does not replay a session (`DECISIONS.md` #49). It reads numbers and identifiers.
- It does not listen. It does not read the game's audio files, does not detect sounds, does not decide whether a sound is loud, distinctive or understandable, and does not check that a visual is legible, on screen, large enough or in a good colour. It reports whether **the log says** that a declared visual event happened near the cue.
- It does not guess what is essential. **Essential is declared by the game**, cue by cue (3.1). There is no list of "important sounds", no word matching on cue names and no model deciding it (AC-2). A cue that the game declares `flavor` is never judged.
- It does not authenticate a log. A producer that declares everything `flavor`, or writes visual events that never reach the screen, passes the module. Findings say "the log shows"; the module is a tool for the developer who wants to find the gaps, not a certificate (as `docs/performance-budget.md` 1 says of captures).
- It does not compare logs with each other and keeps no history. Two sessions are two logs in one run.
- It does not need AI. Every finding, severity and number is a rule. "Not enough data" is a statistic, never a finding.

### 1.1 Where the logs are

A log is a file **inside the input** (the folder, or the zip) whose **last path segment ends with `.audio-cues.json`** and has a non-empty stem (`session1.audio-cues.json`; `.audio-cues.json` alone is not a candidate). The match is case-sensitive. A path with a segment `__MACOSX`, or whose last segment starts with `._`, is not a candidate. A log may be at **any depth**; no wrapper-folder rule applies.

**Discovery (rule AC1)** is exactly rule PB1 of `docs/performance-budget.md` 1.1 (which is rule IS1 of `docs/input-sequence.md` 2) with the suffix changed: the candidates are the entries of `InputFiles.entries()` and of `InputFiles.skippedEntries()` that match the name rule (a skipped entry's name is normalised as `docs/manifest.md` 2 does, a name that could not be a `location.path` matches nothing, two spellings of one path count once), the scan is linear in the number of entries, and:

| Candidates | Result |
| --- | --- |
| none | The module does not apply (1.2). The row is `skipped`, nothing is emitted, there is no result document. |
| one to six | Each is read and judged (sections 2 to 4), in the ordinal order of the path. |
| more than six | The first six are judged; one finding `audio_cues.logs_not_analyzed` (`medium`) says how many there were (`maxLogs` 6, `logsTotal`). |
| a candidate that is only a skipped entry | `audio_cues.log_invalid` with `logProblem` `unreadable` and `logPointer` `""` (state `invalid`). It counts among the six. |
| an inventory candidate whose **read fails** | The same finding (`unreadable`): an `IOException`, a size that differs from the inventory's, or any exception except the cancellation of the run. Only that log is lost; the others are judged and the result document is written. |

Six logs per run keep the result document inside the 64 KiB of the result channel (5.2) and the work inside the module's time budget. A long session that does not fit one log (2.8) is written as several logs, one per stretch of play.

**Relation to other modules.** None (`docs/module-interface.md`, M6): `build_integrity` sees a log as an ordinary file (an `unexpected_file` when the manifest asks for unexpected files and does not list it), and a log is never a manifest candidate. A log, a capture of `performance_budget` and a recording of `input_sequence` may be in the same input; each module finds its own files.

### 1.2 When the module runs

`appliesTo` is true when the input is a `folder` or a `zip` and **at least one candidate exists**. Otherwise the row is `skipped` and nothing is emitted: a run on a build with no audio cue log gets no Audio Cues finding at all. The optional `moduleIds` member of the run request (`docs/api.md`, `POST /projects/{projectId}/runs`, REST 0.4.0) already lets a user run `["audio_cues"]` alone. **No change to that member or to any existing contract is needed** (section 10, AC-10). A module that is named and finds no log keeps its `skipped` row, as IS-2 settled.

`selfCheck` (start-up) parses a constant two-event log with `SafeJson`, runs the sector distance (4.2) and the window rule on constants, and compares the results with constants; a failure makes the module `unavailable`, explained in the local log. It reads nothing outside the program.

## 2. The log format

### 2.1 The JSON profile

A log is one JSON document, [RFC 8259](https://www.rfc-editor.org/rfc/rfc8259), read with **the strict profile of `docs/manifest.md` 3.1, unchanged**, and with the reader that `docs/performance-budget.md` 2.1 and `docs/input-sequence.md` 3.1 and 3.8 use (`SafeJson` of `io.shipcheck.backend.module.parse`): UTF-8 decoded by a decoder that reports what it cannot decode (one leading byte order mark skipped; UTF-16/UTF-32 marks, NUL bytes, invalid sequences and escaped lone surrogates are `encoding`), exactly JSON syntax (`syntax`, with `location.line`; an empty document is `syntax` on line 1; a top-level value that is not an object is `wrong_type`), 1-based line numbers, duplicate member names refused at every level (`duplicate_key`), strings counted in code points (more than 1024 is `too_long`; a control character is `invalid_value`) and numbers delivered as **text**, never converted before they are checked. No second parser exists.

**Every number of a log is an integer**, with the grammar of `docs/performance-budget.md` 2.1 (checked on the text, then converted exactly):

| Where | Grammar (anything else is `invalid_value`, a non-number is `wrong_type`) |
| --- | --- |
| every number | A non-negative integer written as digits: no sign, fraction, exponent or leading zero, at most 16 characters, at most 2^53 - 1. A negative number, `1.0` and `1e3` are `invalid_value`. |
| inside an `x-` member | Skipped unread (up to 1000 characters; longer is `too_long`). |

A boolean is the literal `true` or `false`; any other value where a boolean is expected is `wrong_type`.

### 2.2 Top level

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `format` | string | yes | Exactly `shipcheck.audio-cues`. Else `invalid_value` (missing: `missing_member`). |
| `formatVersion` | integer | yes | Exactly `1`. Another non-negative integer is `unsupported_version`; a non-integer is `wrong_type`; missing is `missing_member`. |
| `log` | object | no | Labels, 2.3. |
| `cues` | array of objects | yes | The cue catalogue, 3.1. 1 to 64 (`invalid_value` if empty, `too_many_items` over 64). |
| `visuals` | array of strings | yes | The visual event ids, 3.2. 0 to 64 (`too_many_items` over 64). |
| `audioEvents` | array of rows | yes | The occurrences of audio cues, 2.5. May be empty. |
| `visualEvents` | array of rows | yes | The visual events, 2.6. May be empty. |
| `x-...` | any | no | Ignored at every level of an object, for a producer's own notes. It still counts for the limits and for the duplicate-name rule. |

Any other member is `unknown_member`. **`format` and `formatVersion` are checked first**, as in the other modules: a wrong or missing one is that one finding and the read ends. The catalogue and the event arrays are all required, so that a producer states "no visuals" and "no events" instead of leaving a member out by mistake.

### 2.3 `log` (all members optional)

| Member | Type | Rule |
| --- | --- | --- |
| `name` | string | 1 to 120 code points. A label for the UI ("Tutorial, first try"). |
| `engine` | string | 1 to 120 code points. Free text (`godot 4.4`, `unity 6`). No rule uses it. |
| `build` | string | 1 to 120 code points. Free text (the build or commit that was played). No rule uses it; the UI shows it. |

All three are plain, untrusted text. A string outside the length is `invalid_value`; any other member is `unknown_member`.

### 2.4 Identifiers

A **cue id** and a **visual id** are strings matching `^[a-z][a-z0-9_]{0,39}$`; cue ids are unique in `cues` and visual ids are unique in `visuals` (`duplicate_name`, pointer of the second one; any other string is `invalid_value`). A cue and a visual may share a spelling: they are two namespaces. The **index** of a cue is its position in `cues` and the index of a visual its position in `visuals`, from 0; the event rows use the index. The producer maps its own names (`sfx/enemy/step_near.wav`, `ui/RadarPing`) to such ids; the module never guesses and never uses an id as a path.

### 2.5 Audio events (`audioEvents`)

One row per time a cue was played, as an array of three numbers `[t, c, d]`:

| Item | Meaning | Range |
| --- | --- | --- |
| `t` | The time the sound started, in **microseconds**, on any monotonic clock (the producer's session clock: the module only uses differences). | 0 to 2^53 - 1 |
| `c` | The index of the cue in `cues`. | out of range is `invalid_reference` (pointer: the item) |
| `d` | The **direction** of the sound, 2.7. | 0 to 8 |

A row of another length is `invalid_value` (pointer: the row); a row that is not an array is `wrong_type`; an item that is not a number is `wrong_type` (pointer: the item). **Direction and the catalogue agree:** a cue declared `directional` (3.1) has `d` from 1 to 8, and any other cue has `d` exactly 0 (else `invalid_value`, pointer `/audioEvents/0/2`), so a producer cannot log a direction that the catalogue does not claim, and the matching never reads a direction that was not meant.

**Order.** `t` is **non-decreasing** along `audioEvents`: a row whose `t` is smaller than the row before it is `time_order` (pointer `/audioEvents/12/0`). **Equal times are legal** (two sounds in one frame), and an event keeps its position in the array, which is the **occurrence index** that a finding names ("occurrence 12") and that a developer finds in their own export.

### 2.6 Visual events (`visualEvents`)

One row per visual event that the game showed, `[t, v, d]`:

| Item | Meaning | Range |
| --- | --- | --- |
| `t` | The time the visual event started, in microseconds, on **the same clock as `audioEvents`**. | 0 to 2^53 - 1 |
| `v` | The index of the visual in `visuals`. | out of range is `invalid_reference` |
| `d` | The direction the visual **conveys** (the side of the screen an indicator points at, the side a caption names), 2.7. 0 means the visual says nothing about direction. | 0 to 8 |

Rows, order and errors are those of 2.5 (the array is `/visualEvents`). A visual event of any id is allowed; whether it is an alternative of a cue is the catalogue's business (3.1).

### 2.7 Direction

A sound that comes from somewhere and a visual that says where use one scale of **eight sectors**, numbered clockwise from the direction the player faces, as the producer measures it when the event happens (the module does not know the camera):

| `d` | 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Meaning | none | front | front right | right | back right | back | back left | left | front left |

The **sector distance** of two directions `a` and `b` (both 1 to 8) is `min((a - b) mod 8, (b - a) mod 8)`: 0 to 4, so front and front left are 1 apart, left and right are 4 apart. It is computed on integers (4.2).

### 2.8 Normalisation and limits

Done once, when the document is read; the rules see integers only (D5):

| What | Rule |
| --- | --- |
| Time | The **origin** is the smaller of the first audio event's `t` and the first visual event's `t` (the first audio event's, when there is no visual event); every time in a finding or in the result is relative to it, in whole milliseconds, rounded half up (`(x + 500) / 1000`). A log whose clock starts at 5000000 is the same as one that starts at 0. A window comparison uses microseconds, never the rounded value. |
| Windows | A window in milliseconds is multiplied by 1000 once. A comparison never divides. |
| Cues | By index inside the file, by id outside it. The order of a list in the result is the order of `cues`, except where 5.2 says that cues with findings come first. |

Constants of the module version for the parser (never dependent on memory, disk or time). A violation is `log_invalid` with the `logProblem` shown; a limit is a refusal, not a truncation.

| Limit | Value | `logProblem` |
| --- | --- | --- |
| File size | **8 MiB** (8388608 bytes), as the manifest, the recordings and the captures. Checked from the inventory's `sizeBytes` before reading and again on the bytes read. | `too_large` |
| Nesting depth | 6 (the top-level object is 1, a cue object and an event row are 3, an `alternatives` list is 4) | `too_deep` |
| Cues, visuals, `alternatives` of one cue | 64, 64, 16 | `too_many_items` |
| Audio events | **100000** per log | `too_many_items` |
| Visual events | **150000** per log | `too_many_items` |
| Any string, any member name | 1024 code points | `too_long` |
| Reported content-level violations | 20, then one more finding `more_problems` (pointer `""`) and the read ends | `more_problems` |

**The row caps are reachable.** A row takes 8 bytes at the least (`[0,0,0],`) and about 25 at the widest (`[9007199254740991,63,8],` and a line feed), so 250000 rows (the two caps together) take between 2.0 and 6.25 MB: a compact log reaches the **row caps** before the 8 MiB, and a log with indentation or CRLF reaches the 8 MiB first (`too_large`). 100000 sounds in one log is a session of several hours of a busy game; a longer session is written as several logs (up to 6 per run). A log over a cap is `too_many_items`, not silently cut.

**Memory.** As `docs/performance-budget.md` 2.8, measured against what `SafeJson` does: the peak is about 5N bytes for the largest file (40 MiB); the events are held as primitives (an 8-byte time, a 1-byte index and a 1-byte direction per row: 1.0 MB for the audio events and 1.5 MB for the visual events at the caps, plus two 4-byte positions per visual event for the two lists of the index of 4.2, 1.2 MB); no tree is ever built, the decoded text of a reading is released before the next reading starts (the structure and the events are two readings), and a file is read, judged and released before the next one is opened. The memory test of the implementing task is sized from this arithmetic (a child JVM with a capped heap and a control run with a smaller one that must fail). **Time:** linear apart from the lookups of 4.2 (`O(log n)` each): one decode, one pass over the events per reading, one lookup per sector per alternative per audio event (4.9); the module checks cancellation before each file and every 8192 tokens, and never reads a clock.

### 2.9 How a document is read, and how it fails

Steps 1 to 7 of `docs/input-sequence.md` 3.8, as `docs/performance-budget.md` 2.9 applies them, with these changes only: the file is read with `InputFiles.readUpTo(entry, 8 MiB + 1)`; a failed read is `unreadable` with pointer `""`; token-level errors end the read at the first one; `format` and `formatVersion` are checked before the content (a version 2 log with 100001 audio events is one `unsupported_version`, never `too_many_items`); content-level errors (`unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `time_order`, `too_many_items`) are collected in two readings, the **structure** first in document order (`log`, `cues`, `visuals`), then the **events** (`audioEvents`, then `visualEvents`; a row can only be checked once the catalogue is known, whatever order the members have in the file), up to 20 and then `more_problems`; the pointer is an RFC 6901 pointer cut at 128 characters; with any finding the log is **not used** (state `invalid`, no rule runs, because a partly wrong log would give confident but wrong results); the stored order of the findings of one file is by `location.line`, then by their params as sorted JSON.

## 3. The catalogue: what is essential, and what counts as a visual alternative

The catalogue is the game's own statement of what its sounds mean. It is in the log, so a log is one self-contained file: the numbers and the declarations they are judged against travel together, a generated sample needs one file, and the module needs no second discovery rule, no setting, no database column and no change of the REST contract (AC-1). The exporter of a project reads its own sound table and writes the same catalogue into every log.

### 3.1 `cues`

Each element is an object:

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `id` | string | yes | The cue id, 2.4. |
| `role` | string | yes | `gameplay` or `flavor` (else `invalid_value`). **There is no default**, so the producer states it for every cue and the module never guesses (AC-2). |
| `alternatives` | array of strings | yes | The ids of the visual events that are an alternative to this cue. 0 to 16 (`too_many_items` over 16); each must be declared in `visuals` (`invalid_reference`, pointer `/cues/0/alternatives/1`); a repeat is `duplicate_name`. **An empty list is a statement**: "this cue has no visual alternative". |
| `directional` | boolean | no | `true` when the sound tells the player where something is, so a visual alternative must say where too (4.4). Default `false`. |
| `windowMs` | integer | no | 1 to 10000. The window of 4.2 for this cue, in milliseconds, instead of the default of 3.3. |

Any other member is `unknown_member`.

**What "essential" means.** A cue with `role` `gameplay` carries information that the player needs to play: an enemy is near, an objective is done, a door opened, the timer ran out. A cue with `role` `flavor` is atmosphere or feedback that is not needed to play (wind, a footstep of the player, a menu click that the menu already shows). **The module judges `gameplay` cues and counts `flavor` cues** (their occurrences are a statistic, 5.2): it is the developer who decides, in the exporter's table, and the decision is visible in the log and in the result. A flavor cue may list alternatives and may be `directional`; nothing uses them. The module never reclassifies a cue, and neither does the AI (section 6).

### 3.2 `visuals`

An array of visual ids (2.4): every kind of event that the game may show and that any cue names as an alternative. The module does not distinguish **kinds** of visual: a HUD icon, a screen-edge indicator, a flash, a banner, a particle effect, an animation and a **subtitle or caption** are all "a visual event of this id at this time". A game that shows a caption for a sound declares the caption as a visual (`caption_enemy_near`), lists it in the cue's `alternatives` and logs it when it is shown, exactly as any other (AC-8). That the caption is legible, long enough on screen or at a readable size is for a human; the module says so in 4.10.

### 3.3 Defaults

Two backend properties (`shipcheck.audio-cues.*`, read like `shipcheck.input-sequence.*`: a system property or `application.properties`, not an environment variable; tests set them). They are the **quality bars** of `docs/module-interface.md` D7 (0.1.6: a threshold may be a backend property when the format document names it, gives its range and says that the value in force is in the finding and in the result document); the two values in force are in the result document's `thresholds`.

| Property | Default | Range | Meaning |
| --- | --- | --- | --- |
| `window-ms` | 200 | 1 to 10000 | The window of 4.2 for a cue that has no `windowMs`. 200 ms is the figure of `docs/modules.md` ("within +-200 ms"). |
| `max-uncovered-permille` | 0 | 0 to 999 | The share of the occurrences of a cue, in permille, that may be missed (4.5) or lose their direction (4.6) before it is a finding. 0 means any one of them, once the evidence of 4.8 is there. |

A value outside its range stops the start with an error that names the property. The **amounts of evidence** and the **definitions** of the rules are constants of the module version (4.8).

## 4. The rules

The module reads names, sizes and logs. It runs on the `analyze` of `docs/module-interface.md`: deterministic, no randomness, no environment, no network, no AI, no clock. The same input bytes, module version and configuration give the same findings in the same canonical order (D1). All arithmetic is on integers (D5), in 64 bits. Text is compared as code points (D4).

### 4.1 Steps

| Rule | Step | Emits |
| --- | --- | --- |
| AC1 | Find the candidates (1.1) and keep the first six. | `logs_not_analyzed` |
| AC2 | Read and validate each (section 2). A log with a problem ends here. | `log_invalid` |
| AC3 | Normalise (2.8), build the index of 4.2, note a log with no audio event. | `log_empty` |
| AC4 | A `gameplay` cue with no alternative (4.3). | `cue_without_alternative` |
| AC5 | Classify every occurrence of the other `gameplay` cues (4.2); a cue whose every occurrence is missed, and one that is missed some of the time (4.5). | `cue_never_covered`, `cue_sometimes_missed` |
| AC6 | Directional cues whose visual does not say where (4.6). | `cue_direction_lost` |
| AC7 | A `gameplay` cue with alternatives that never occurs (4.7). | `cue_not_exercised` |
| AC8 | Write the result document (5.2). | |

AC4 to AC7 run once per log that is `ok`, on its own events. A log with no audio event is `empty` and gets AC3's finding only.

### 4.2 Definitions that the rules share

- **Occurrence.** A row of `audioEvents`. Its **index** is its position in the array.
- **Window.** The window in force of a cue is its `windowMs` if it has one, else the property `window-ms`. For an occurrence at time `ta` (microseconds) a visual event at time `tv` is **in time** when `|tv - ta| <= window * 1000`: the window is **symmetric** (a visual shortly before the sound, such as a telegraph, counts as well as one after it) and **inclusive** (a visual exactly at the edge counts).
- **Alternative event.** A visual event whose id is in the `alternatives` of the cue.
- **Conveys the direction.** For an occurrence with direction `da` (1 to 8) of a cue declared `directional`, a visual event with direction `dv` conveys it when `dv` is 1 to 8 and the sector distance of `da` and `dv` (2.7) is **at most 1** (the same sector or the next one). A visual with `dv` 0 is in time and does not convey it. A cue that is not `directional` has no direction rule.
- **Class of an occurrence** (a `gameplay` cue with at least one alternative; exactly one of three):
  - **covered**: some alternative event is in time and, for a directional cue, one of those conveys the direction;
  - **direction lost**: some alternative event is in time, the cue is directional, and none of those conveys the direction;
  - **missed**: no alternative event is in time.

  An occurrence of a `gameplay` cue with **no** alternative is **missed**; that cue has its own finding (4.3).
- **One visual event may cover any number of occurrences.** Events are never "used up": an alert that flashes once covers every sound inside its window, whatever their cues (AC-4). No matching order exists, so no result depends on the order of events.
- **The index.** The lookup is by binary search over time. The module builds, per visual id, the positions of its events in time order, and, per visual id and per direction 1 to 8, the same for the events with that direction. An occurrence of a non-directional cue asks, per alternative, whether the list of the id holds a time in `[ta - w, ta + w]`; an occurrence of a directional cue asks the same of the three direction lists around `da` (itself and the two neighbours, circularly) to decide covered, and of the list of the id to decide direction lost. Every question is `O(log n)` and **never scans the events of a window**, so a log with 150000 visual events of one id inside one window costs no more than a sparse one (4.9).

### 4.3 A gameplay cue with no alternative (AC4)

**`audio_cues.cue_without_alternative`** (`high`), one per cue and log: a `gameplay` cue whose `alternatives` is empty. It does not depend on occurrences: the game states that the cue has no visual alternative, and a player who cannot hear it can never know it happened. The finding reports how many times the cue occurred in the log (`occurrences`, possibly 0), so the developer sees how often it is lost. A game that does not want it flagged declares the cue `flavor`, a visible decision.

### 4.4 Directional cues

Declared by the game (`directional`), because the module cannot tell from an id whether a sound is positional. A cue that says where something is (an enemy behind you, the exit's direction) is judged on direction as well as on time; "a door opened" is not directional unless the game says so. The tolerance (the same or the next sector, 45 degrees) is a constant of the module version (4.8).

### 4.5 Never covered, and sometimes missed (AC5)

For each `gameplay` cue with at least one alternative and `n` occurrences (`n >= 1`), with `missed` occurrences classed missed:

- **`audio_cues.cue_never_covered`** (`high`), one per cue and log, when `missed = n`: **every** occurrence had no alternative in time. The visual alternative is declared and never happens near the sound, so it is probably not wired. One occurrence is enough: the log shows the only time the sound played with no alternative.
- **`audio_cues.cue_sometimes_missed`**, one per cue and log, when `n >= 3` (evidence), `1 <= missed < n` and `missed * 1000 > maxUncoveredPermille * n` (exact, no division): `medium`, and `high` when `missed * 2 > n` (more than half). The alternative works some of the time: a condition, a race or a cooldown in the game code. `maxUncoveredPermille` is the value in force and is a param, so the finding explains itself.

Both report the **first missed occurrence** (`firstOccurrenceIndex`, `firstOccurrenceMs`, 5.1). A cue that was missed 1 time in 2 is a statistic, not a finding (evidence); a cue that was missed 1 time in 1 is `cue_never_covered`.

### 4.6 Direction lost (AC6)

For each `gameplay` cue that is `directional`, has at least one alternative and has `n >= 3` occurrences (evidence), with `directionLost` occurrences classed direction lost: **`audio_cues.cue_direction_lost`**, one per cue and log, when `directionLost >= 1` and `directionLost * 1000 > maxUncoveredPermille * n`: `medium`, and `high` when `directionLost * 2 > n`. The sound says where; the visual was there on time and did not (a generic "danger" icon, a banner for the wrong side). It reports the **first occurrence that lost its direction**. A cue can have both `cue_sometimes_missed` and `cue_direction_lost`: they answer different questions.

### 4.7 A cue that never happened (AC7)

**`audio_cues.cue_not_exercised`** (`low`), one per cue and log: a `gameplay` cue with at least one alternative and **no occurrence** in the log. The session never played it, so its alternative was not checked, and the finding says so instead of letting an unplayed cue look like a passed one (`cueId` only). A cue with no alternative and no occurrence has `cue_without_alternative` only (4.3).

### 4.8 Constants and evidence

A **constant** is how much evidence is enough or how a quantity is measured; it is part of the module version, and a change of it is a change of the rules and bumps the module's minor version (D7).

| Constant | Value |
| --- | --- |
| Window | symmetric, inclusive, in microseconds (`window * 1000`) |
| Direction | eight sectors; conveyed when the sector distance is at most 1; a visual with direction 0 does not convey it |
| Evidence | `cue_never_covered` from 1 occurrence; `cue_sometimes_missed` and `cue_direction_lost` from 3 occurrences |
| Severe levels | `high` for `cue_sometimes_missed` when `missed * 2 > n`, for `cue_direction_lost` when `directionLost * 2 > n` |
| Logs judged per run, cues described per log | 6, 12 |
| Timeline slots, uncovered times listed per cue | 16, 8 |

### 4.9 Bounded work, and properties

- One pass per reading; the index of 4.2 is built in one pass; each audio event costs at most 16 alternatives times 4 lists (the three sector lists and the list of the id), each a binary search over at most 150000 positions (18 steps): **at most about 115 million steps for a log at the caps** (100000 x 16 x 4 x 18), whatever the events are, so a hostile log cannot be quadratic. Total work is `O(events log events)` for a log, 600000 events in a run.
- An **aggregate limit** that stopped the ingestion marks the input incomplete and the core skips every module but `core` (`core.files_limit_exceeded`, `core.bytes_limit_exceeded`). A per-entry skip is `unreadable` (1.1). A zip's wrapper folder changes only the prefix of paths.
- The module calls `cancellation().throwIfCancelled()` before each file and at least every 10000 audio events. Nothing depends on the clock; the 300 second budget of the module is a backstop that a legal input does not reach.
- **Determinism (D1).** The same log bytes, module version and the two properties give the same findings and result document, byte for byte, whatever the locale, time zone or thread count. The catalogue is part of the input bytes, so it never makes a result machine-dependent.

### 4.10 Known limits

Known and **not** fixed in 0.1.0; a finding never claims more than the log shows.

- **The log is the game's claim.** The module cannot know that a visual event reached the screen, that a caption was readable, that an indicator was not covered by another element, or that a cue declared `flavor` is in fact needed. A game that declares everything `flavor` has no findings. Review the catalogue, not only the findings.
- **Time proximity is not causation.** A visual that happens to appear within the window for another reason covers the sound. The window is short and the alternative is named per cue, which limits it; a developer who needs a stricter check shortens `windowMs` for that cue.
- **One window.** A visual that comes later than the window (a caption that appears half a second after the sound) is a miss, with the cue's own `windowMs` as the remedy; the module does not rate how late a covering visual was (the offset is a candidate statistic for a later version).
- **One visual may cover many sounds.** Three different sounds in one window and one generic flash count as covered three times, though the player cannot tell what happened (AC-4).
- **Direction is 45 degrees.** The tolerance is the same or the next of eight sectors; a visual that is 90 degrees off is lost, one that is 45 degrees off is not. Directions are measured by the producer: a wrong camera in the hook makes a wrong log.
- **Occurrences near the end of the log.** A sound in the last window of a log has no later events to be covered by if the producer stopped writing at once; a producer should end the log after the last window (the module neither pads nor excuses it).
- **Only sounds the game logs.** A sound that the game plays without calling the hook is invisible. The exporter should wrap the game's one sound function.

## 5. What the module outputs

### 5.1 Findings

The catalogue (severities, params, locations) will be the section "`FindingCode` catalogue (module `audio_cues`)" of `docs/api.md`, merged by the first implementing task as REST 0.6.0 (section 11). `location.path` is the log's inventory path (with the wrapper folder of a zip), `location.line` is `null` except for `log_invalid` with `syntax`, the excerpt is always `null`.

| Code | Severity | Params | Rule |
| --- | --- | --- | --- |
| `audio_cues.log_invalid` | `high` | `logProblem`, `logPointer` | AC2 |
| `audio_cues.log_empty` | `medium` | none | AC3 |
| `audio_cues.logs_not_analyzed` | `medium` | `maxLogs`, `logsTotal` (`location.path` `null`) | AC1 |
| `audio_cues.cue_without_alternative` | `high` | `cueId`, `occurrences` | AC4 |
| `audio_cues.cue_never_covered` | `high` | `cueId`, `windowMs`, `occurrences`, `firstOccurrenceIndex`, `firstOccurrenceMs` | AC5 |
| `audio_cues.cue_sometimes_missed` | `medium`, `high` | `cueId`, `windowMs`, `occurrences`, `missed`, `maxUncoveredPermille`, `firstOccurrenceIndex`, `firstOccurrenceMs` | AC5 |
| `audio_cues.cue_direction_lost` | `medium`, `high` | `cueId`, `windowMs`, `occurrences`, `directionLost`, `maxUncoveredPermille`, `firstOccurrenceIndex`, `firstOccurrenceMs` | AC6 |
| `audio_cues.cue_not_exercised` | `low` | `cueId` | AC7 |

**Param typing and naming** (`docs/api.md`, "Param naming rules"; `docs/module-interface.md` R5, R6). No param ends in `Count`; a unit is in the name (`...Ms`, `...Permille`); a limit in force is always a param beside the value it limits; no param is an array, a float or a sentence. None of these names exists yet, so none reuses a name with another meaning. Types: `cueId` string `^[a-z][a-z0-9_]{0,39}$` (data, shown as it is); `logProblem` an enum of the **same 17 values** as `captureProblem` and `sequenceProblem` (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `time_order`, `unsupported_version`, `unreadable`, `more_problems`), declared as its own param because a param name has one meaning and one set of values (R6), so it needs its own `values.log_problem.<value>` texts; `logPointer` string, at most 128 characters; every other param an integer: `windowMs` 1 to 10000, `maxUncoveredPermille` 0 to 999, `maxLogs` 1 or more, `logsTotal` 7 or more, `missed` and `directionLost` 1 or more, the rest 0 or more (`occurrences` is 1 or more in the three codes that need an occurrence, 0 or more in `cue_without_alternative`). **Two params have one meaning in every code that uses them:** `firstOccurrenceIndex` is the 0-based index in `audioEvents` of the first occurrence the finding is about (the first missed occurrence for `cue_never_covered` and `cue_sometimes_missed`, the first occurrence that lost its direction for `cue_direction_lost`), and `firstOccurrenceMs` is that occurrence's time from the log's origin (2.8). `occurrences` is how many times the cue occurs in the log.

No finding carries a sentence; cue ids are data bounded by the format, never text.

### 5.2 The result document (`audio_cues.summary/1`)

Findings say what is wrong and nothing about what was fine, and the UI needs numbers to draw. The module writes one small document through the result sink (`docs/module-interface.md` 0.1.4) for every run in which it runs and ends `completed`, also when every log is invalid. It is the `document` member of `GET /runs/{runId}/modules/{moduleId}/result`; the schema name is not a member of it. The complete document of the broken sample is in 8.4; shortened, with one log and one cue:

```json
{
  "logsTotal": 1,
  "logsAnalyzed": 1,
  "thresholds": { "windowMs": 200, "maxUncoveredPermille": 0 },
  "logs": [ {
    "path": "session.audio-cues.json", "state": "ok",
    "log": { "name": "Dungeon run", "engine": null, "build": null },
    "declaredCues": 7, "declaredVisuals": 6, "audioEvents": 20, "visualEvents": 11,
    "flavorOccurrences": 4, "durationMs": 58000,
    "timeline": { "audio": [ 1, "...16 items" ], "uncovered": [ 0, "...16 items" ] },
    "cues": [ {
      "id": "enemy_footstep_near", "directional": true, "windowMs": 200, "alternatives": 1,
      "occurrences": 6, "covered": 3, "directionLost": 2, "missed": 1,
      "uncoveredMs": [ 20000, 30000, 40000 ]
    } ],
    "cuesOmitted": 0
  } ]
}
```

| Member | Meaning |
| --- | --- |
| `logsTotal`, `logsAnalyzed` | The logs found, and how many were judged (`min(total, 6)`). |
| `thresholds` | The two properties of 3.3 in force for this run. |
| `logs` | One entry per judged candidate, in the ordinal order of the path. |
| `path`, `state` | The inventory path (untrusted text, shown as plain text in a bidi isolate); `ok` (read, valid, at least one audio event), `empty` (valid, no audio event), `invalid` (a finding of AC2, or a skipped file). |
| `log` | `{ name, engine, build }`, each a string or `null`; `null` for an `invalid` log. Untrusted text, at most 120 code points each. |
| `declaredCues`, `declaredVisuals`, `audioEvents`, `visualEvents` | The sizes of the catalogue and of the event arrays. |
| `flavorOccurrences` | How many audio events are of cues declared `flavor`: they are counted and never judged. |
| `durationMs` | The span from the origin to the last event of either array, in milliseconds (0 for `empty` and `invalid`). |
| `timeline` | The shape of the session for the chart: the audio events **in order**, `x` being the event's time in whole milliseconds from the origin, divided into 16 slots (`slot = min(15, x * 16 / durationMs)` with integer floor division, slot 0 when `durationMs` is 0); `audio` holds the number of audio events of every cue in each slot, `uncovered` the number of occurrences of `gameplay` cues that are missed or lost their direction (including those of a cue with no alternative). Both lists have exactly 16 integers; `null` for `empty` and `invalid`. |
| `cues` | The **`gameplay` cues**, at most 12: first those that have a finding in this log, then the others, each group in the order of `cues` in the log; the rest are counted in `cuesOmitted`. `[]` for `empty` and `invalid`. Flavor cues are not described, only counted in `flavorOccurrences`. |
| cue `id`, `directional`, `windowMs`, `alternatives` | The id, the declaration, the window **in force** and the number of declared alternatives. |
| cue `occurrences`, `covered`, `directionLost`, `missed` | The occurrences and their classes (4.2); they add up to `occurrences`. `directionLost` is 0 for a cue that is not directional; `missed` equals `occurrences` for a cue with no alternative. |
| cue `uncoveredMs` | The times (whole milliseconds from the origin) of **the first 8 uncovered occurrences**, missed or direction lost, in time order: the highlighted gaps of the timeline. At most 8 even when there are more (the counts say how many). |

**What each implementing task writes.** Everything above is computable from the log alone and the whole document is written by the implementing tasks of section 11 (the format-and-parse task writes the members that are counts computable from the log alone (`declaredCues`, `declaredVisuals`, `audioEvents`, `visualEvents`, `flavorOccurrences`, `durationMs` and, per described cue, `id`, `directional`, `alternatives` and `occurrences`) and `logs`, with the members of the rules (`windowMs`, `covered`, `directionLost`, `missed`, `uncoveredMs` of each cue) and `timeline` `null`, and `thresholds` `null`, the rules task fills them, exactly as B14 and B15 did for `performance_budget`): from the rules task on a member is `null` only where 4 says "without evidence" or the log is `empty` or `invalid`, and `thresholds` always holds the two values. For an `invalid` log the entry is `{ path, state: "invalid", log: null, declaredCues: 0, declaredVisuals: 0, audioEvents: 0, visualEvents: 0, flavorOccurrences: 0, durationMs: 0, timeline: null, cues: [], cuesOmitted: 0 }`.

**Size.** The sink accepts at most 64 KiB of canonical JSON, 10000 values and 8 levels (`docs/module-interface.md` M19). The bounded parts are: at most 6 logs; each with a path (4096 bytes at the worst: 1024 four-byte characters), three labels of at most 120 code points (480 bytes each), two lists of 16 integers and at most 12 cues of 8 times. **Computed worst case** (a scratch script outside the repository, canonical JSON as the sink measures it: sorted member names, no white space, UTF-8; every path and label of four-byte characters, a 40-character cue id, every number at its widest (6-digit counts, 13-digit times, `windowMs` 10000), `state` `ok` (the only state that has cues; an `invalid` entry is smaller), 12 cues with 8 times each, `cuesOmitted` 64, six identical entries): **58498 bytes (57.1 KiB), 1602 values, 6 levels**, so a margin of 7038 bytes (10.7 percent) under 64 KiB, with the six paths and the 18 labels (24576 + 8640 = 33216 bytes) the largest part. For comparison, 12 cues with 4 times each come to 54466 bytes and 8 cues with 8 times to 51082; the caps chosen leave the margin above 10 percent. **Nesting is exactly 6 levels at the deepest** (document 1, `logs` 2, a log 3, `cues` 4, a cue 5, `uncoveredMs` 6; `timeline` is 4 and its lists 5), so two levels of the sink's 8 are free; no member may be added below `uncoveredMs`. **The test computes the worst case and does not hard-code it, as `PerformanceBudgetResultSizeTest` does**: it builds the largest log that the reader accepts (longest labels and paths, 64 cues, 100000 audio events), runs it through the production path that makes the entry, repeats the entry six times and **asserts that it is below 64 KiB, 10000 values and 8 levels**, so a later change of a cap or a member fails the test and not a run. The caps (6 logs, 12 cues, 8 times, 16 slots) are constants of the module version.

**What the document does not carry** is the series of events. The UI draws the timeline from `timeline` and `uncoveredMs`; a chart of every event would need a paged endpoint and a table of up to 250000 rows per log, a possible later additive change (AC-9), not part of 0.6.0.

## 6. The AI summary

The module's results are complete without AI. The summary is an **explanation**, written when the user asks for it, **exactly as the Performance Budget summary** (`docs/performance-budget.md` 6) and the Input Sequence summary are: on demand, previewed (system message, instruction, facts), asynchronous, queued one at a time, plain text of at most 4000 characters, never changing a severity, with a deterministic result that is identical with AI off, unconfigured, slow or failing.

**What the AI may do: describe.** It receives findings and counts and writes, in the user's language, what pattern they show (a cue that is missed only in the second half, a direction that is always lost on one side), why it matters to a player who cannot hear, and what kind of visual alternative would fit (an icon, a screen-edge indicator, a caption, a flash). **What it may not do:** change a finding, a severity, a count or a class; decide that a cue is or is not essential (`role` is the game's declaration, 3.1), or suggest that the developer reclassify one; name a cue, a time or a number that is not in the facts; give a command or code. The result a user acts on is the deterministic one (AC-7).

**It reuses the three operations that exist** (`GET .../ai-report/preview`, `POST .../ai-report`, `GET .../ai-report`, generic over the module id); the module becomes eligible when its bean implements `ReportEnricher` (`GET /modules` then says `aiReport` `true`). **What changes in the contract: only the instruction id** (`audio_cues.report/1`, a string already open in the schemas) and the module's row in `GET /modules`.

- **What is sent: findings and counts, never files.** One `AiPrompt`: an instruction that is a constant of the module, and facts, which are data, within the caps of B5 (`max-facts` 50, `max-value-chars` 500, `max-data-chars` 12000), without raising them, in this order, so that when the renderer drops facts it drops the last:

  | Order | Fact label | Value (each at most 360 characters, cut by the module) |
  | --- | --- | --- |
  | 1 | `input` | `logs=<analyzed>/<total>`, how many are `invalid` and `empty`, the totals of audio events, visual events and `flavorOccurrences`, the largest `durationMs`, the `engine` and `build` labels of the first log that has at least one of them non-null (each cut at 60 code points, last in the line), as one line of `key=value` pairs |
  | 2 | `thresholds` | the two values of `thresholds`, as one line |
  | 3 | `omitted` | `findings=N cues=M`: how many findings and described cues are **not** among the facts below |
  | 4 | `shape` | the `timeline` of the log with the most uncovered occurrences (ties: the first in path order): `audio=` and `uncovered=`, each the 16 slot counts comma separated |
  | 5 | `cue1` ... `cue10` | one fact per described cue, across logs, the cue with the most uncovered occurrences (directions lost plus missed) first; on a tie a cue that has a finding in its log comes before one that has none, then the order of the document, as `key=value` pairs in this order: `cue` (the id), `directional`, `window`, `alts`, `occ`, `covered`, `lost`, `missed`, `uncoveredMs` (the listed times, comma separated, `-` when none) and, **last**, `file` |
  | 6 | `finding1` ... `finding16` | one finding each, as `key=value` pairs: `severity`, `code`, the params in the alphabetical order of their names and, **last**, `path`; the first 16 by severity, then code, then path |

  **Cut order of a fact:** a value longer than 360 characters is cut at the end, at a code point boundary, so the last field (`file`, `path`) is the one that loses characters; every other field is bounded, so a long path never pushes a param out of its fact. **The bound holds at the widest values** (counted for this draft with a scratch script: a cue fact up to and including `file=` is at most 264 characters with a 40-character id, 6-digit counts and eight 13-digit times; a finding fact up to and including `path=` is at most 242 characters, the longest being `cue_direction_lost` (237 for `cue_sometimes_missed`); `shape` is at most 239 with sixteen 6-digit counts in each list), so at least 96 characters of a path always remain, and a test builds those values and asserts that no param is cut. At most 30 facts of at most 360 characters, about 10800 characters of JSON for ordinary text; **the renderer of B5 is the guarantee** (it drops the last facts that do not fit and says `truncated` in the preview and in the report), and a test builds the worst case. Paths, labels and cue ids are file-derived and travel only as fact values, which the renderer cleans, cuts and quotes as data between random delimiters (`SECURITY.md`: prompt injection); they are never part of the instruction.
- **The instruction** (constant `audio_cues.report/1`, English; the model is asked to answer in the user's UI language by the system message of B5):

  > You are helping a game developer read the result of an accessibility check of audio cues. The data block holds the facts of one check of a play session log: for each cue that the game declared essential, how often it played and how often the game showed a visual alternative within a time window (covered), showed one that did not say which direction the sound came from (lost), or showed none (missed); the times, in milliseconds, of the first uncovered occurrences; the shape of the session in 16 slots; and up to 16 findings, each with a severity, a code and a path. Write a short report in plain text, at most 250 words. First, one sentence on whether the essential cues reach a player who cannot hear them. Then, for each cue with findings, describe in a line what the facts show (never covered, missed at times, missed from some point on, direction lost) and why it matters to a deaf player or a player with the sound off, and say what kind of visual alternative would suit (an icon, a screen-edge indicator, a caption, a flash). Mark any guess about the cause as a hypothesis to check in the game, not as a fact. You must not decide which cues are essential, suggest changing what the game declared, or give a command or code. Use only the facts given. If they are not enough to judge something, say so. Do not invent cue names.

  250 words and 800 tokens: as in `docs/manifest.md` 6, so a `ready` report is not cut in the middle of a sentence.
- **Not in 0.1.0:** a per-finding opinion, a comparison of two logs in words, an automatic summary, a suggestion to reclassify a cue (AC-6).

## 7. Security

The requirements of `SECURITY.md` "Analyzed inputs" and "AI" that this module meets, and the test that proves each:

| Requirement | How |
| --- | --- |
| Never execute, load or modify the input | The module reads through `InputFiles` only; the sandbox test forbids processes, reflection, class loading, the file system, the network and the parsers of the JDK and Jackson databind. A log is data: a JSON document of integers and identifiers has nothing to evaluate, and the module never opens an audio file. |
| A hostile log ends in findings, not a crash or a read outside the input | Section 2 is a list of refusals with hard limits (size, depth, cues, visuals, alternatives, events, string length, duplicate names, encodings, the integer grammar). An index in a row is checked against the catalogue of the same file; a visual id in `alternatives` against the declared ids; they are only ever compared and printed, and nothing in a log is used as a path. Hostile fixtures: an 8 MiB + 1 file, an 8 MiB file of compact valid rows (the peak of the memory test), 100000-deep nesting, a billion-element array header, 100001 audio events, 150001 visual events, 65 cues, 65 visuals, 17 alternatives, a cue id that occurs twice, a lone surrogate, UTF-16, an integer of 5000 digits, a cue index of 2^53 - 1, a `t` of 2^53 - 1 at both ends of a window (the sum `window * 1000` and the differences stay in range), a direction of 9 and of 2^53 - 1, 25 problems (20 and a marker), **the quadratic trap: 100000 audio events of one directional cue and 150000 visual events of one alternative with direction 0, all inside one window** (the index of 4.2 keeps it linear), 100000 identical audio events, a symbolic link called `x.audio-cues.json` (skipped by the core as `symlink`, a finding here), seven candidates (six judged and a marker), and the worst-case result document (5.2). |
| Bounded work and memory | 2.8 and 4.9; a child JVM with a capped heap runs the hostile fixtures as `BuildIntegrityMemoryTest` and the Input Sequence and Performance Budget memory tests do; a 250000-event file under a generous time bound catches a quadratic implementation. |
| Untrusted text | Paths, labels and cue ids enter findings and the result as data that the sink validates and sanitises; no sentence comes from a file; the UI shows them as plain text in a bidi isolate (`docs/api.md`, "Untrusted text"). |
| Not authenticated | The documents say it (1): findings say "the log shows". |
| AI | Section 6: on demand, previewed, facts as data with random delimiters, plain-text output, no execution, no secret, off by default (`DECISIONS.md` #9), deterministic result unaffected, no authority over the declared roles. |

## 8. Examples

### 8.1 What a log looks like

The smallest useful log: two cues (one essential and directional, one flavor), one visual, three sounds, one visual event (the file ends with one LF).

```json
{ "format": "shipcheck.audio-cues", "formatVersion": 1,
  "log": { "name": "Tutorial, first try", "engine": "godot 4.4", "build": "0.2.1" },
  "cues": [ { "id": "enemy_footstep_near", "role": "gameplay", "alternatives": ["radar_ping"], "directional": true },
            { "id": "ambient_wind", "role": "flavor", "alternatives": [] } ],
  "visuals": ["radar_ping"],
  "audioEvents": [ [1000000, 0, 3], [1500000, 1, 0], [3000000, 0, 7] ],
  "visualEvents": [ [1050000, 0, 3] ] }
```

It is `ok` (3 audio events, 1 visual event, `durationMs` 2000, one flavor occurrence) and has **no finding**: the first footstep (right, 3) has a radar ping 50 ms later pointing right (covered); the second (left, 7) has no radar ping within 200 ms (missed, at 2000 ms), but with `n` = 2 the evidence of 4.8 (3) is not there and `missed` 1 of 2 is not "never", so the miss is a statistic of the result (`uncoveredMs` `[2000]`), not a finding.

### 8.2 The generated sessions

The generator is exact; all numbers are integers. Two **profiles** share one script, with the clock at `T0 = 5000000` microseconds (an event at "relative X ms" has `t = 5000000 + X * 1000`):

| Profile | `log.name` | Differences |
| --- | --- | --- |
| `complete` | `Dungeon run` | every essential cue has its alternative, on time and, where directional, on the right side |
| `broken` | `Dungeon run` | the faults below, two more cues and one more visual |

```text
CUES (index: id, role, alternatives, extras)
  0 enemy_footstep_near  gameplay  [radar_ping]                          directional
  1 objective_complete   gameplay  [objective_banner, caption_objective]
  2 door_open            gameplay  [door_anim]                            windowMs 500
  3 timer_expired        gameplay  [timer_flash]
  4 ambient_wind         flavor    []
  5 low_health_beep      gameplay  []                                      (broken only)
  6 boss_roar            gameplay  [boss_banner]                           (broken only)
VISUALS  0 radar_ping, 1 objective_banner, 2 caption_objective, 3 door_anim, 4 timer_flash, 5 boss_banner (broken only)

AUDIO EVENTS (relative ms, cue index, direction)
  complete: (0,4,0) (17500,4,0) (32000,4,0) (50000,4,0)
            (10000,0,3) (20000,0,7) (30000,0,1) (40000,0,5)
            (15000,1,0) (45000,1,0) (25000,2,0) (35000,2,0) (55000,3,0)                              13 events
  broken:   (0,4,0) (17500,4,0) (32000,4,0) (50000,4,0)
            (10000,0,3) (20000,0,7) (30000,0,1) (40000,0,5) (48000,0,6) (52000,0,2)
            (15000,1,0) (45000,1,0) (58000,1,0) (25000,2,0) (35000,2,0) (55000,3,0)
            (12000,5,0) (22000,5,0) (33000,5,0) (43000,5,0)                                          20 events

VISUAL EVENTS (relative ms, visual index, direction)
  complete: (10050,0,3) (12000,0,2) (20050,0,7) (30050,0,1) (40050,0,5)
            (15100,1,0) (15120,2,0) (45180,2,0) (24700,3,0) (35500,3,0) (55000,4,0)                  11 events
  broken:   (10050,0,3) (12000,0,2) (20050,0,1) (30050,0,0) (40300,0,5) (48100,0,5) (51850,0,1)
            (15100,1,0) (45300,2,0) (24700,3,0) (35500,3,0)                                          11 events

ORDER     : each array sorted by t, ties by index, then direction
```

Each file is `{`, then the lines `"format": "shipcheck.audio-cues",`, `"formatVersion": 1,`, `"log": {"name": "Dungeon run"},` (only the name), `"cues": [`, one cue object per line with `,` after every cue but the last, `],`, `"visuals": ["radar_ping", ...],` (ids separated by `", "`), `"audioEvents": [`, one row `[t,c,d]` per line (no spaces) with `,` after every row but the last, `],`, `"visualEvents": [`, the rows in the same way, `]`, `}` and one LF. A cue object is written with the members in the order `id`, `role`, `alternatives`, then `directional` (only when `true`: `, "directional": true`), then `windowMs` (only when set), with the separators `", "` and `": "`, for example `{"id": "enemy_footstep_near", "role": "gameplay", "alternatives": ["radar_ping"], "directional": true}`. **Size and SHA-256** (computed by a scratch script that follows this layout; the sample test of the implementing task pins them, so a change of the generator fails a test, and patches this paragraph if the implementation differs): `complete` **1061 bytes**, `574fdcbfd5a174714d4aa51cfd593458f451393bf13da8fcd09ff0d8f557d7b7`; `broken` **1329 bytes**, `9e7859076e01bb629fc49cb972e981f4dfa956c35b984b28b910ebb95026c01a`. The samples are marked `-text` in `.gitattributes`, or stored only as the generated output of the script, so line-ending normalisation never changes a byte. The folder of a sample holds one file, `session.audio-cues.json`.

### 8.3 The complete sample (`audio-complete`)

Result: **no finding of `audio_cues`** and none of `core`. The module ran: `logsTotal` 1, `logsAnalyzed` 1. Worked by hand (window 200 ms unless said, `maxUncoveredPermille` 0):

- `enemy_footstep_near` (directional), 4 occurrences, each followed 50 ms later by a radar ping with the same direction (3 and 3, 7 and 7, 1 and 1, 5 and 5, sector distance 0): 4 covered. The extra ping at 12000 ms (direction 2) is near no footstep and covers nothing.
- `objective_complete`, 2 occurrences: at 15000 the banner (+100) and the caption (+120) both cover; at 45000 only the caption, +180 ms (inside 200): 2 covered.
- `door_open` has its own window of 500 ms: the animation at 24700 is 300 ms **before** the sound at 25000 (the window is symmetric) and the animation at 35500 is **exactly** 500 ms after the sound at 35000 (inclusive): 2 covered. With the default 200 ms both would be missed, which is why the cue declares its own.
- `timer_expired`, 1 occurrence, the flash at the same time (offset 0): covered.
- `ambient_wind` is `flavor`: 4 occurrences, counted in `flavorOccurrences`, never judged.

The result document has `durationMs` 55000, `audioEvents` 13, `visualEvents` 11, `declaredCues` 5, `declaredVisuals` 5, `flavorOccurrences` 4, `timeline.audio` `[1,0,1,0,1,2,0,1,1,1,1,1,0,1,1,1]` (13 in all), `timeline.uncovered` sixteen zeros, `cuesOmitted` 0 and four cues (no finding, so in the order of the log): `enemy_footstep_near` (`directional` true, `windowMs` 200, `alternatives` 1, `occurrences` 4, `covered` 4, `directionLost` 0, `missed` 0, `uncoveredMs` `[]`), `objective_complete` (`alternatives` 2, `occurrences` 2, `covered` 2), `door_open` (`windowMs` 500, `occurrences` 2, `covered` 2) and `timer_expired` (`occurrences` 1, `covered` 1). The complete document is a golden file of A2.

### 8.4 The broken sample (`audio-broken`)

Findings of `audio_cues`, in the canonical order of the core (path, line, code, params with sorted names), ids omitted, `line` and `excerpt` `null`, `location.path` `session.audio-cues.json`:

```json
[
  { "code": "audio_cues.cue_direction_lost", "severity": "medium",
    "params": { "cueId": "enemy_footstep_near", "directionLost": 2, "firstOccurrenceIndex": 5, "firstOccurrenceMs": 20000,
                "maxUncoveredPermille": 0, "occurrences": 6, "windowMs": 200 } },
  { "code": "audio_cues.cue_never_covered", "severity": "high",
    "params": { "cueId": "timer_expired", "firstOccurrenceIndex": 18, "firstOccurrenceMs": 55000, "occurrences": 1, "windowMs": 200 } },
  { "code": "audio_cues.cue_not_exercised", "severity": "low",
    "params": { "cueId": "boss_roar" } },
  { "code": "audio_cues.cue_sometimes_missed", "severity": "medium",
    "params": { "cueId": "enemy_footstep_near", "firstOccurrenceIndex": 12, "firstOccurrenceMs": 40000, "maxUncoveredPermille": 0,
                "missed": 1, "occurrences": 6, "windowMs": 200 } },
  { "code": "audio_cues.cue_sometimes_missed", "severity": "high",
    "params": { "cueId": "objective_complete", "firstOccurrenceIndex": 14, "firstOccurrenceMs": 45000, "maxUncoveredPermille": 0,
                "missed": 2, "occurrences": 3, "windowMs": 200 } },
  { "code": "audio_cues.cue_without_alternative", "severity": "high",
    "params": { "cueId": "low_health_beep", "occurrences": 4 } }
]
```

The two `cue_sometimes_missed` findings have the same code and are stored by their params as canonical JSON (`"cueId":"enemy_...` before `"cueId":"objective_...`). The occurrence indexes are positions in the sorted `audioEvents` (the 20 events by time: 0 ambient at 0; 1 footstep 10000; 2 low health 12000; 3 objective 15000; 4 ambient 17500; 5 footstep 20000; 6 low health 22000; 7 door 25000; 8 footstep 30000; 9 ambient 32000; 10 low health 33000; 11 door 35000; 12 footstep 40000; 13 low health 43000; 14 objective 45000; 15 footstep 48000; 16 ambient 50000; 17 footstep 52000; 18 timer 55000; 19 objective 58000). Why each (worked by hand; the reference implementation confirms):

- **`cue_direction_lost` and `cue_sometimes_missed` for `enemy_footstep_near`** (6 occurrences, directional). 10000 (right, 3): ping +50 ms, direction 3, distance 0, **covered**. 20000 (left, 7): ping +50 ms with direction 1 (front): distance `min((7-1) mod 8, (1-7) mod 8) = min(6, 2) = 2`, over 1, **direction lost** (index 5, 20000 ms). 30000 (front, 1): ping +50 ms with direction 0, which conveys nothing, **direction lost**. 40000 (back, 5): the only ping near is at 40300, 300 ms away, **missed** (index 12, 40000 ms). 48000 (back left, 6): ping +100 ms with direction 5, distance 1, **covered**. 52000 (front right, 2): ping 150 ms **before**, direction 1, distance 1, **covered**. So `covered` 3, `directionLost` 2, `missed` 1. `missed * 1000 = 1000 > 0 * 6` and `1 * 2 = 2` is not over 6: `medium`; `directionLost * 1000 = 2000 > 0` and `2 * 2 = 4` is not over 6: `medium`.
- **`cue_sometimes_missed` for `objective_complete`** (3 occurrences, the evidence). 15000: the banner at +100, **covered**. 45000: the caption comes at 45300, +300 ms, outside 200, **missed** (index 14). 58000: nothing, **missed**. `missed` 2 of 3: `2000 > 0`, and `2 * 2 = 4` is over 3: `high`.
- **`cue_never_covered` for `timer_expired`**: one occurrence at 55000 (index 18), no timer flash at all: `missed = n = 1`, `high`. It is not also `cue_sometimes_missed` (`missed < n` fails).
- **`cue_without_alternative` for `low_health_beep`**: a `gameplay` cue with `alternatives` empty, 4 occurrences (12000, 22000, 33000, 43000). `high`. The stray ping at 12000 is not its alternative.
- **`cue_not_exercised` for `boss_roar`**: a `gameplay` cue with an alternative (`boss_banner`) and no occurrence. `low`.
- `door_open` is clean (24700 and 35500 inside 500 ms, as in the complete sample) and `ambient_wind` is flavor (4 occurrences).

**The result document** has `logsTotal` 1, `declaredCues` 7, `declaredVisuals` 6, `audioEvents` 20, `visualEvents` 11, `flavorOccurrences` 4, `durationMs` 58000 (the last event is the objective at 58000), `cuesOmitted` 0, and, as one line of canonical JSON for the log entry:

```json
{"audioEvents":20,"cues":[{"alternatives":1,"covered":3,"directionLost":2,"directional":true,"id":"enemy_footstep_near","missed":1,"occurrences":6,"uncoveredMs":[20000,30000,40000],"windowMs":200},{"alternatives":2,"covered":1,"directionLost":0,"directional":false,"id":"objective_complete","missed":2,"occurrences":3,"uncoveredMs":[45000,58000],"windowMs":200},{"alternatives":1,"covered":0,"directionLost":0,"directional":false,"id":"timer_expired","missed":1,"occurrences":1,"uncoveredMs":[55000],"windowMs":200},{"alternatives":0,"covered":0,"directionLost":0,"directional":false,"id":"low_health_beep","missed":4,"occurrences":4,"uncoveredMs":[12000,22000,33000,43000],"windowMs":200},{"alternatives":1,"covered":0,"directionLost":0,"directional":false,"id":"boss_roar","missed":0,"occurrences":0,"uncoveredMs":[],"windowMs":200},{"alternatives":1,"covered":2,"directionLost":0,"directional":false,"id":"door_open","missed":0,"occurrences":2,"uncoveredMs":[],"windowMs":500}],"cuesOmitted":0,"declaredCues":7,"declaredVisuals":6,"durationMs":58000,"flavorOccurrences":4,"log":{"build":null,"engine":null,"name":"Dungeon run"},"path":"session.audio-cues.json","state":"ok","timeline":{"audio":[1,0,1,1,2,1,2,0,2,2,0,2,1,2,1,2],"uncovered":[0,0,0,1,0,1,1,0,1,1,0,2,1,0,0,2]},"visualEvents":11}
```

The cues are the five with a finding, in the order of the log (0, 1, 3, 5, 6), then `door_open` (no finding). The timeline: 58000 / 16 = 3625 ms per slot; the 20 sounds fall in slots `[1,0,1,1,2,1,2,0,2,2,0,2,1,2,1,2]` (for example 55000 ms is slot `55000 * 16 / 58000 = 15` and 58000 is `min(15, 16)` = 15), and the 10 uncovered occurrences (3 + 2 + 1 + 4) in `[0,0,0,1,0,1,1,0,1,1,0,2,1,0,0,2]`. The complete document is a golden file of A2.

### 8.5 The same folder in a zip with a wrapper folder

`audio-wrapped.zip` is the broken folder packed as `Dungeon-0.3/session.audio-cues.json`. The findings are those of 8.4 with the wrapper on `location.path` and on the result's `path`. An entry `__MACOSX/._session.audio-cues.json` is not a candidate and is never read.

### 8.6 Logs that are not valid

`H` stands for `"format":"shipcheck.audio-cues","formatVersion":1`, `C` for `"cues":[{"id":"a","role":"gameplay","alternatives":["v"]}]`, `V` for `"visuals":["v"]` and `E` for `"audioEvents":[],"visualEvents":[]`. Each document is one line and one LF. Every finding is `log_invalid` (`high`) with `location.path` the file; the table gives `logProblem` and `logPointer` (and `location.line` for `syntax`). The state is `invalid` and no rule runs.

| Document (shortened) | `logProblem` | `logPointer` |
| --- | --- | --- |
| `{ "format": ` (cut off) / an empty file | `syntax` (`location.line` 1) | `""` |
| `[]` | `wrong_type` | `""` |
| `{"format":"other","formatVersion":1}` | `invalid_value` | `/format` |
| `{H` with `formatVersion` 2 and `"audioEvents":[[true]]}` (the only finding) | `unsupported_version` | `/formatVersion` |
| `{H}` (four findings, stored sorted by their params as JSON) | `missing_member` x 4 | `/audioEvents`, `/cues`, `/visualEvents`, `/visuals` |
| `{H,"cues":[],V,E}` | `invalid_value` | `/cues` |
| `{H,"cues":[{"id":"A","role":"gameplay","alternatives":[]}],V,E}` | `invalid_value` | `/cues/0/id` |
| two cues with `"id":"a"` | `duplicate_name` | `/cues/1/id` |
| `{H,"cues":[{"id":"a","alternatives":[]}],V,E}` (no `role`) | `missing_member` | `/cues/0/role` |
| `{H,"cues":[{"id":"a","role":"critical","alternatives":[]}],V,E}` | `invalid_value` | `/cues/0/role` |
| `{H,"cues":[{"id":"a","role":"gameplay"}],V,E}` (no `alternatives`: say `[]` for none) | `missing_member` | `/cues/0/alternatives` |
| `{H,"cues":[{"id":"a","role":"gameplay","alternatives":["zz"]}],V,E}` (`zz` is not declared) | `invalid_reference` | `/cues/0/alternatives/0` |
| `alternatives":["v","v"]` | `duplicate_name` | `/cues/0/alternatives/1` |
| `"directional":"yes"` | `wrong_type` | `/cues/0/directional` |
| `"windowMs":0` (and `10001`) | `invalid_value` | `/cues/0/windowMs` |
| `"colour":1` in a cue | `unknown_member` | `/cues/0/colour` |
| `{H,C,"visuals":["v","v"],E}` | `duplicate_name` | `/visuals/1` |
| `{H,C,V,"audioEvents":[[0,1,0]],"visualEvents":[]}` (cue 1 does not exist) | `invalid_reference` | `/audioEvents/0/1` |
| `{H,C,V,"audioEvents":[[5,0,0],[4,0,0]],"visualEvents":[]}` | `time_order` | `/audioEvents/1/0` |
| a directional cue and `"audioEvents":[[1,0,0]]` (a directional sound needs 1 to 8) | `invalid_value` | `/audioEvents/0/2` |
| `{H,C,V,"audioEvents":[[1,0,3]],"visualEvents":[]}` (the cue is not directional: direction 0) | `invalid_value` | `/audioEvents/0/2` |
| `{H,C,V,"audioEvents":[[1,0,9]],"visualEvents":[]}` | `invalid_value` | `/audioEvents/0/2` |
| `{H,C,V,"audioEvents":[[1,0]],"visualEvents":[]}` (a short row) | `invalid_value` | `/audioEvents/0` |
| `{H,C,V,"audioEvents":[[1.5,0,0],[2,-1,0],[3,"x",0]],"visualEvents":[]}` (three findings) | `invalid_value`, `invalid_value`, `wrong_type` | `/audioEvents/0/0`, `/audioEvents/1/1`, `/audioEvents/2/1` |
| `{H,C,V,"audioEvents":[],"visualEvents":[[1,1,0]]}` (visual 1 does not exist) | `invalid_reference` | `/visualEvents/0/1` |
| `{H,C,V,"audioEvents":[],"visualEvents":[[1,0,9]]}` | `invalid_value` | `/visualEvents/0/2` |
| `{H,C,V,"audioEvents":[],"audioEvents":[],"visualEvents":[]}` | `duplicate_key` | `/audioEvents` |
| `{H,C,V,E,"log":{"name":""}}` | `invalid_value` | `/log/name` |
| `{H,C,V,E,"log":{"mood":"x"}}` | `unknown_member` | `/log/mood` |
| `{H,C,V,E,"x-a":[[[[[[1]]]]]]}` (seven levels) | `too_deep` | `""` |
| 25 audio rows `["a",0,0]` | 20 x `wrong_type`, then 1 x `more_problems`; the findings are stored in the canonical order of the core (path, line, code, params as canonical JSON by code point), not in the order of the read: `more_problems` (pointer `""`) first, then `/audioEvents/0/0`, `/audioEvents/1/0`, `/audioEvents/10/0` ... `/audioEvents/19/0`, `/audioEvents/2/0` ... `/audioEvents/9/0` | `""` and `/audioEvents/0/0` ... `/audioEvents/19/0` |
| 100001 audio events `[n,0,0]` (about 1.4 MB) | `too_many_items` | `/audioEvents` |
| 150001 visual events | `too_many_items` | `/visualEvents` |
| a version 2 file with 100001 audio events (the version is checked first) | `unsupported_version` | `/formatVersion` |
| 8 MiB + 1 bytes | `too_large` | `""` |
| a candidate whose read fails (the file grew or vanished, an unexpected exception); the others are judged | `unreadable` | `""` |

**A valid log with nothing in it:** `{H,C,V,E}` is `ok` as a document but has no audio event: state `empty`, and one `audio_cues.log_empty` (`medium`). **Equal times are valid:** `[[5,0,0],[5,0,0]]` is not `time_order`. **A log with audio events and only flavor cues** is `ok` and has no finding. **Files that are not candidates:** `Session.Audio-Cues.JSON`, `.audio-cues.json`, `a.audio-cues.json.txt`, `shipcheck.manifest.json`, `__MACOSX/a.audio-cues.json`, `Saved/._a.audio-cues.json`. An input with only these has the module `skipped`. Seven valid logs: the first six are judged and one `audio_cues.logs_not_analyzed` (`medium`, `location.path` `null`) has `maxLogs` 6 and `logsTotal` 7.

### 8.7 Producing a log (guidance, not a rule)

A producer needs one function that every sound goes through and one place where every essential visual is shown, and a way to write one JSON file at the end of the session. Nothing below is engine API; the engine's own names are the producer's to find.

1. **At start** write the catalogue: one entry per sound id from the game's sound table, with `role` chosen by a person (a `gameplay` flag in the table is the simplest place), the ids of the visuals that are meant to replace it, `directional` for sounds that say where, and a `windowMs` where a visual is slower by design.
2. **At each sound** append `[t, cueIndex, direction]` with the engine's monotonic clock in microseconds, and the direction sector of the sound relative to the camera (0 for a cue that is not directional).
3. **At each visual** (an icon shown, a caption started, a banner, a flash, an indicator) append `[t, visualIndex, direction]`; the direction is the sector the indicator points at, 0 when it says nothing about direction. A caption system logs each caption it displays.
4. **At the end** write the document, or, for a long session, a new file every N minutes. A harness that plays a scripted scene gets the same data without a person.

## 9. Tests the tasks bring

Beyond the table of "Tests every module brings" in `docs/module-interface.md`:

| Test | Layer | Task | What it proves |
| --- | --- | --- | --- |
| Golden, sample inputs | unit | A1, A2 | The complete (8.3), the broken (8.4) and the wrapped zip (8.5), the empty log and the invalid logs of 8.6 give exactly the findings and the result document written above, as JSON files in the test resources; one fixture per code at least. The sample logs are built in memory by the generator of 8.2 (`SampleAudioLogs`), and their size and hash are asserted. |
| Log parser | unit | A1 | Every row of sections 2.1 to 2.8: each `logProblem` has a fixture (the table of 8.6 included), limits at their edge and one over, the 20-violation cap and its marker, a BOM, UTF-16, a lone surrogate, duplicate names at every level and inside `x-` members, the integer grammar (a sign, a fraction, an exponent, 17 digits, `0`, a leading zero), the boolean, row length, the direction and the catalogue agreeing, equal times legal, format checked before the rest, structure before events, pointer length 128, line numbers with LF, CRLF and CR. |
| Hostile logs | security | A1 | The fixtures of section 7 end in findings in bounded time and memory: a child JVM with a capped heap sized from 2.8 and the control run that must fail; the quadratic trap (100000 directional occurrences and 150000 visual events of one id inside one window) under a generous time bound; a log whose read fails (a fake `InputFiles` that throws `IOException`, a `RuntimeException`, a size that differs) is `unreadable` while the next log is judged and the result is written. |
| Discovery, applicability, `selfCheck` | unit | A1 | The name rule (suffix, stem, case, depth, `skippedEntries()` with backslashes and `./`), six judged and a marker for the seventh, two spellings counted once, a skipped candidate, the module `skipped` with no candidate and with `moduleIds`, `selfCheck` failing makes it `unavailable`. |
| Window and classes | unit | A2 | The window of 4.2 at its edges (exactly `window * 1000` is covered, one microsecond more is missed; before and after the sound), a per-cue `windowMs` over the property, one visual covering two cues, several alternatives (any one covers), the three classes of an occurrence, a cue with no alternative whose occurrences are all missed. |
| Direction | unit | A2 | The sector distance for all 64 pairs against a table, circular (1 and 8 are next to each other), distance 1 conveys and 2 does not, a visual with direction 0 does not, a non-directional cue ignores direction, the indexes of 4.2 against a brute-force scan on random logs with a fixed seed (a test, not the module). |
| Rules | unit | A2 | One test per rule and code at the edge of its threshold and one over: `cue_never_covered` at 1 occurrence, `cue_sometimes_missed` at 2 and 3 occurrences (evidence), `missed * 1000` equal to and over `maxUncoveredPermille * n`, severity at `missed * 2` equal to and over `n`, both directional findings on one cue, `cue_not_exercised` against `cue_without_alternative` for a cue with no alternative and no occurrence, flavor cues never judged, the same result with the events in a different locale, time zone and thread count. |
| Property resolution | unit | A2 | Cue `windowMs` over the property over none; each of the two properties takes effect, is in the finding and in `thresholds`, and a value out of range stops the start naming the property (`AudioCuesPropertiesIT`). |
| Result document | unit, functional | A1, A2 | 5.2 for each state, the file-level members with the statistics and `thresholds` `null` in A1, cues with findings first (at most 12 described), the `timeline` of every duration around 16 slots (and 0), `uncoveredMs` capped at 8, the depth of 6 levels, the worst case of 5.2 (`AudioCuesResultSizeTest` computes it and asserts the three limits of the channel), stored only when the module `completed`, the `GET` of `docs/api.md`. |
| AI summary | unit, functional | A3 | With a fake AI client: the facts, the system message and the instruction of section 6 exactly (a golden prompt), `preview.instruction` equals the string given to the `AiPrompt`, the preview facts equal the facts of the captured request, the worst-case facts fit or `truncated`, `GET /modules` says `aiReport` true, no change of any finding with AI off or failing, and the instruction never carries a file-derived string. |
| Acceptance | acceptance | each | The acceptance test of each of A1 to A3 (named after its task id, as `docs/testing.md` requires): given the sample inputs, when a run is created through the API (with and without `moduleIds`), then the findings and the result document are those of this document. |

The samples of section 8 become fixtures for the integrated smoke and the end-to-end UI test of the infra lane, from a script that follows 8.2, as the Input Sequence recordings and the performance captures did; the unit tests use the same bytes from a map of path to bytes.

## 10. Decisions for the owner

Choices the documents did not fix. The recommended answer is what this draft says; each is easy to change before approval.

| # | Question | Recommended answer | Alternatives |
| --- | --- | --- | --- |
| AC-1 | The log is **one strict JSON document** per file (`*.audio-cues.json`, 8 MiB), read with the existing `SafeJson` and the manifest's parse profile, with **integers only** (microseconds, indexes), rows as compact arrays `[t, index, direction]`, and the **catalogue inside the log** (cues, visuals, the mapping), written by the game's exporter. | Yes. No new parser or dependency; every defence of the manifest, recordings and captures is reused and tested; one self-contained file; no REST or database change; the same shape as the two modules before it. | A catalogue in a separate `*.audio-catalogue.json` shared by several logs (a second discovery and merge rule); CSV or JSON Lines (a second hand-written parser, which the module interface forbids); the engine's own sound table (an import per engine). |
| AC-2 | **"Essential" is declared by the game, cue by cue**, as the required member `role`, `gameplay` or `flavor`; there is no default, no name matching and no AI classification. Only `gameplay` cues are judged; `flavor` cues are counted. | Yes. It keeps the module deterministic and honest about its main risk ("defining essential clearly enough to avoid noise", `docs/modules.md`): the noise is bounded by the developer's own declaration, and the declaration is visible in the log and in the result. **This departs from `docs/modules.md` candidate 2, which has the AI classify criticality** ("gameplay-critical" vs "flavor"): here the game declares it and the AI never does (`AGENTS.md`: deterministic rules first, AI only for natural language). On approval the coordinator reconciles `docs/modules.md` (a root-level document the backend lane does not edit). | A default role (hides a missing declaration as a pass or as noise); a wordlist of cue names (a guess per language and per studio); a third role `critical` with a higher severity (more states to explain, not needed in 0.1). |
| AC-3 | **The window is symmetric and inclusive**, 200 ms by default (backend property `window-ms`, 1 to 10000), **overridable per cue** by `windowMs`; the value in force is in the finding and in `thresholds`. | Yes: a telegraph before the sound and a UI reaction after it both count, one window is easy to explain, and a per-cue value covers the slow or early exceptions. | Separate `beforeMs` and `afterMs` (two numbers per cue for little gain); a fixed window with no override (false findings for slow-by-design visuals); a window in frames (the log would need the frame rate). |
| AC-4 | **The mapping is explicit and many-to-many, and a visual event is never used up.** Each cue lists its alternatives (an empty list says "none"); a visual may cover any number of cues and occurrences. | Yes. No matching order, no result that depends on event order; the cost is that one generic flash covers several different sounds (stated in 4.10). | One-to-one matching (order-dependent, hard to explain, needs a tie rule); a similarity of ids (a guess). |
| AC-5 | **Direction** is a declared property of a cue (`directional`), measured by the producer on eight sectors, and a visual conveys it when it is in time and at most one sector away; a visual without direction does not. | Yes: positional sounds are where deaf players lose most, and the producer, who knows the camera, is the only one who can measure it. 45 degrees is generous enough to avoid false findings. | No direction rule in 0.1 (the module then passes a generic "danger" icon for an enemy behind the player); sixteen sectors or degrees (precision a game rarely has); the visual must have the same sector. |
| AC-6 | **Thresholds and evidence.** `max-uncovered-permille` (property, default 0): any miss is a finding once there are 3 occurrences; one occurrence that is never covered is a finding; below 3 it is a statistic. **The AI never decides a role, never suggests a reclassification and never changes a finding.** | Yes. A sound that a deaf player misses once in twenty is still missed, and the property lets a team relax it; the evidence minimum of 3 follows the rule of Input Sequence and Performance Budget that a ratio needs a stated amount of data (the figure itself is this module's). | Default 100 permille (hides rare misses); evidence 1 for everything (one miss in two occurrences becomes a finding); an advisory AI line that questions a `flavor` declaration (useful, but it puts the AI near the classification the owner wants to keep deterministic, and the result document would have to carry the flavor cue ids). |
| AC-7 | **Severities:** `high` for an unreadable or invalid log, a gameplay cue with no alternative and a cue that is never covered; `medium` or `high` (more than half) for a cue missed some of the time and for lost direction; `medium` for an empty log and for more logs than are judged; `low` for a cue the session never played. | Yes. The constants are part of the module version, so tuning one is a minor of the module. | All `medium`; `critical` for a cue with no alternative (nothing in the module blocks a release). |
| AC-8 | **Captions and subtitles are visual events like any other**: the game declares and logs them; the module does not know kinds of visual and cannot judge legibility. | Yes: the simplest model that covers the use case; a `kind` could be added later as an additive optional member. | A `kind` per visual now (`caption`, `ui`, `world`) used only for statistics; a special rule that a cue needs a caption. |
| AC-9 | **The result document is a summary** (6 logs, 12 gameplay cues per log, a 16-slot timeline, 8 uncovered times per cue; nesting of 6 levels; the worst case, computed by the test, is 58498 bytes of the 64 KiB, with 1602 values), which the UI draws as a timeline with highlighted gaps. A raw event series endpoint and a lateness statistic are out of 0.1. | Yes: the 64 KiB channel cannot hold events; the UI task needs only the shape and the first gaps. | A paged series endpoint now (a second copy of up to 250000 rows per log); the offset of the nearest alternative per cue (more numbers to work out and size). |
| AC-10 | **No approved contract is changed incompatibly; REST 0.6.0 is an additive minor of the backend's own contract.** The module is a new module id (`audio_cues`) that reuses `moduleIds` (REST 0.4.0), the result endpoint, the AI report operations and the properties clause of `docs/module-interface.md` 0.1.6 as they are. What is **added** is REST 0.6.0 (a minor): eight finding codes and the twelve `Finding.params` they use (`logProblem`, `logPointer`, `maxLogs`, `logsTotal`, `cueId`, `windowMs`, `occurrences`, `missed`, `directionLost`, `maxUncoveredPermille`, `firstOccurrenceIndex`, `firstOccurrenceMs`) in `FindingCode` and `Finding.params`, the schemas `AudioCuesSummary` and its parts, `AudioCuesState` and `AudioCuesResult` in the `ModuleResult` `oneOf`, the instruction id; and, for consumers, texts in the frontend locale files (`findings.audio_cues.<code>.title/description/remediation` and `values.log_problem.<value>` in every shipped locale: `en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`, `docs/i18n.md`). | Yes. | Folding the module into another (a different meaning of "log", a larger result document). |
| AC-11 | **Names and units:** the module id `audio_cues`; the file suffix `.audio-cues.json`; the format name `shipcheck.audio-cues`; times in microseconds, params in whole milliseconds and permille, directions as eight sectors numbered clockwise from the front. | Yes. | A different suffix (`.audio.json`); milliseconds with decimals (rounding and a float risk, D5); degrees for direction. |
| AC-12 | **A declared gameplay cue that never plays is a finding** (`cue_not_exercised`, `low`), because a check that was not made must not look like one that passed. | Yes. | Statistics only (a clean report on a session that never reached the interesting cue). |
| AC-13 | **No audio analysis, no replay and no execution.** The module never opens an audio file, never plays a sound, never decides whether a sound was audible and never runs the game (`DECISIONS.md` #49); the log is the game's claim and is not authenticated. | Yes. | Reading the game's audio folder to cross-check the catalogue (a binary parser of untrusted files; a different product); a harness that plays the build to produce the log (any such feature needs its own decision first). |
| AC-14 | **The AI summary** reuses the three operations of REST 0.3.0 by module id and changes no endpoint (only the instruction id and `aiReport`); it describes, marks guesses as hypotheses, never gives a command or code, and the preview shows all of it before anything is sent. | Yes, as for Performance Budget and Input Sequence. | A separate endpoint; an automatic summary at the end of a run (a surprise upload and cost). |
| AC-15 | **Caps of the format:** 100000 audio events, 150000 visual events and 6 logs per run (2.8, 1.1); a log over a cap is `too_many_items`, never cut. | Yes: reachable by a compact multi-hour log, and they keep the memory peak (about 5N) and the 115 million lookup steps of 4.9 bounded. | Larger caps (a larger heap in the memory test); a producer-side downsample defined in the format. |
| AC-16 | **A direction that the catalogue does not claim is refused:** a non-zero `d` on an audio event of a cue that is not `directional` (and a zero on a directional one) is `invalid_value` (2.5). | Yes: a producer bug (wrong cue flagged, or a missing `directional`) surfaces as an invalid log instead of a silently ignored or wrongly judged direction. | Ignore a direction on a non-directional cue (lenient, hides catalogue mistakes); treat a non-zero direction as implying `directional`. |
| AC-17 | **`cue_without_alternative` fires with 0 occurrences** (4.3): it judges the declaration, not the session. | Yes: a gameplay cue declared with no alternative is a design gap whether or not the session played it; the finding reports `occurrences` so the developer sees how often it was lost. A cue the developer accepts as alternative-free is declared `flavor`. | Only when the cue occurred (a catalogue exported from the whole sound table would then stay quiet on unplayed cues); a lower severity at 0 occurrences. |
| AC-18 | **Result caps:** 12 described gameplay cues per log, 8 uncovered times per cue and 16 timeline slots (5.2), chosen so the worst case stays at 58498 bytes with a margin above 10 percent. | Yes. | 8 cues (51082 bytes) or 4 times (54466 bytes) for more margin; more slots or cues with fewer logs. |

## 11. Delivery

A proposal for the coordinator, split the way B14 and B15 split Performance Budget (the format and the structure first, the rules and the AI next, then the interface and the samples); the task IDs are the coordinator's to assign, so A1 to A5 below are placeholders (B19 is this documentation task only). Nothing is started before the owner approves this document.

| Task | Lane | Delivers | Does not |
| --- | --- | --- | --- |
| **A1, format and parse** | backend | This format, approved first; REST 0.6.0 merged into `docs/api.md` and `docs/api.openapi.yaml` behind pending sets (all eight codes, the param schemas and the result schema published whole, as 0.4.0 and 0.5.0 were), its entry in `ModuleResult`; the module bean with its descriptor, discovery AC1, `appliesTo`, `selfCheck`, the parse and validation AC2 on `SafeJson`, the model AC3 (catalogue, index), the codes `log_invalid`, `log_empty`, `logs_not_analyzed`; the file-level result document with every statistic `null` and `thresholds` `null`; the golden, parser, hostile, memory, discovery and result-size tests; its acceptance test. | The rules AC4 to AC7, the two properties, the AI summary. |
| **A2, rules** | backend | AC4 to AC7, the five rule codes and their severities, the two properties and their validation, the statistics, `timeline` and `thresholds` of the result document, the sample logs as golden files with their sizes and hashes confirmed or patched into 8.2 and the hand-worked numbers of 8.3 and 8.4 confirmed; the window, direction, rules and property tests; its acceptance test. | New file formats. |
| **A3, AI summary** (small, may be folded into A2) | backend | `ReportEnricher` of the module, the facts, the instruction `audio_cues.report/1`, the golden prompt, the worst-case test; `GET /modules` says `aiReport` true. | A new endpoint. |
| **A4, UI** (frontend lane, after the REST client is regenerated) | frontend | The Audio Cues results screen: per-cue cards with the counts, a timeline from `timeline` with the highlighted gaps from `uncoveredMs`, the window and the direction setting beside each cue, the findings list with the first occurrence and time, the AI summary with its preview; the texts of the new codes in every shipped locale (`docs/i18n.md`: the namespace `audio_cues`, `audio_cues.pointer_root`, `audio_cues.state.*` with an `enumLabels` entry, `values.log_problem.*`, and `modules.name.audio_cues`, a translated description as 0.5.1 says: proposals `Audio cues`, `Sinais sonoros`, `Señales de audio`, `音の合図`, `오디오 신호`, `音频提示`, `音訊提示`, for the F10-style review); a clarification patch of `docs/i18n.md` is the frontend lane's. | A raw-series view; audio playback. |
| **A5, samples and end-to-end** (infra lane) | infra | `make samples` also writes `audio-complete`, `audio-broken` and the wrapped zip, by script from 8.2 (and the invalid documents of 8.6); the sample expectations; the smoke of the full flow; the end-to-end UI test (run on each sample with each module, the findings against the expected codes, screenshots) and the plan for the test-only MCP tester. | Product code. |

Order and dependencies: the format is approved first; A1, then the infra samples script of A5 (it needs only this document), can run in parallel with the frontend's generated client after REST 0.6.0 is merged; A2 comes before the UI of A4 is wired to real numbers; A3 and the UI's AI panel come last. The coordinator adds the CHANGELOG, ROADMAP and `SECURITY.md` lines with each task and the contract bump (`docs/api.md` 0.6.0, the text rows "Texts the frontend must provide") with A1.
