# Build manifest format and the Build Integrity module

| | |
| --- | --- |
| Version | **0.1.5** (format version **1**) |
| Status | **approved** with B7 stage 1 (2026-12-15, `DECISIONS.md` #34 to #40). **B7 implements it** (manifest discovery and parse, BI1 to BI5, BI9, the result document, the nine B7 finding codes); **B8 implements** BI6 and BI7 (hashes, references, `file_hash_mismatch`, `hash_not_checked`, `broken_reference`, `hashing_limited`); **B9 implements** the AI report (section 6; the enrichment SPI, the preview, the queue and the three operations), with no change to the text of any rule. |
| Owner | backend lane (B7) |
| Consumers | backend (B7, B8, B9), the sample builds of X3, the Build Integrity UI of F3 (texts and the diff view), the AI report of B9 |
| Module | id `build_integrity`, version `0.1.0`, `moduleApi` `0.1` (`docs/module-interface.md` 0.1.4) |
| Related | `docs/api.md` (the REST additions and the finding catalogue of this module), `docs/module-interface.md`, `docs/api.md` ("Ingestion", "Findings", "Param naming rules"), `docs/i18n.md`, `SECURITY.md` ("Analyzed inputs", "AI"), `DECISIONS.md` #8, #9, #10 |

"Must", "never" and "may" are normative. Only the backend lane edits this file. A change after approval bumps the version, and the coordinator opens follow-up tasks for the consumers.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-15 | First draft: the manifest format, its discovery, the strict parse limits, the rules of the module, the finding codes and params, the result document, the AI report, the examples that X3 turns into sample builds. Revised after the review of the same day: every parse ambiguity decided (3.1, 3.8), the path and candidate bounds, the `ignore` list instead of globs, `unexpected.report` off by default, the hashing budget as a property with a time bound, the applicability rule (2.1), the trust statement (1), the skipped-ancestor rule, renamed params, the AI facts that fit the caps of B5. |
| 0.1.1 | 2026-12-15 | Found while implementing B7 and by its review; **the format of the manifest (format version 1) does not change**, two rules of the module do, and the owner is told so. **(1) Normative, rule BI1 and rule 5 of 4.2:** the names that `InputFiles.skippedEntries()` gives are spelt as the core found them in the archive (`Data\level0` in a zip made on Windows), so the module reads them as the inventory spells an accepted name before it compares: every `\` is a `/` and a segment `.` is dropped; two spellings of one path count as one entry, with the smallest reason. Before, such an entry could neither be the manifest nor explain a missing file. **(2) Normative, 2 ("`manifest_ambiguous` is bounded") and 5.1:** an item of `candidates` counts its text in UTF-8 as it will be written (control characters and lone surrogates replaced by U+FFFD, a quotation mark or a backslash escaped) plus 3 bytes, not its characters. **(3) Clarifications without a change of behaviour:** the cost of the `ignore` list is linear in the length of the path (a tree of the segments, section 7); a member name longer than the parser's own default is `too_long`, not `syntax`; the status line says what B7 delivers. |
| 0.1.2 | 2026-12-15 | Found while implementing B8; **the format of the manifest (format version 1) does not change**. **(1) Normative, 4.4:** the time bound is measured with the clock that the module is given (`context.clock()`), not with a monotonic clock: the sandbox forbids the module to read any other time source, and the wall clock of the application is what the real run is given, a fake one what the tests are given; the bound is checked before each file is started (never inside a file), and it is reached when the time since the start of the module is **greater than or equal to** the limit, so a limit of 0 reads nothing. The bytes are checked after the time. **(2) Normative, 4.4:** a file whose bytes at read time are not as many as the inventory says (it grew or shrank after the walk) is `hash_not_checked` and never compared; the module reads at most one byte more than the inventory says, to notice growth. **(3) Clarifications:** `hashedBytes` is the number of bytes the module read for hashing, counted also for a file that ended `hash_not_checked` after a complete read, and never more than the inventory's size for the file; `max-hashed-bytes` is at least 1 and `hash-time-limit` is not negative; the limit stops at the first file that does not fit, so the files after it are not tried even if a smaller one would fit (the result must not depend on sizes alone in a way the finding cannot explain); `brokenReferences` and `hashedBytes` are real from B8; the status line and 4.7 say what B8 delivers. |
| 0.1.3 | 2026-12-15 | Decided by the coordinator after B8; **the format of the manifest (format version 1) does not change**, one rule of the module does. **Normative, 4.5:** a reference whose target the ingestion skipped, or whose target lies under a folder that it skipped, is **not** a `broken_reference` (0.1.0 to 0.1.2 said it was): the target exists and was not read, so the module cannot say the referrer is wrong. A target that is only there in another letter case is still broken. `skip_list_truncated` is emitted only for a broken reference that was emitted, as before, so a reference into a skipped folder alone no longer causes it. |
| 0.1.4 | 2026-12-15 | Found by the review of B8; **the format of the manifest (format version 1) does not change**. **(1) Normative, 4.4 (corrects 0.1.2 (2)):** the reader of the core delivered at most the recorded size and ended there, so a file that had grown was hashed as its prefix and could be called good or wrong; with `docs/module-interface.md` 0.1.5 the stream now fails with an `IOException` when more is asked for and there is more, so a file that grew is `hash_not_checked`. The claim that the module itself detects growth by reading one byte more was true only of readers that do not cap; it is now true of the real reader, and `BuildIntegrityRealFilesTest` proves it on a real folder (grown, shrunk, same size with other content). **(2) Normative, 4.4:** a clock reading earlier than the one before it counts as the time limit reached. **(3) Normative, 4.4:** anything unchecked that the reader throws is `hash_not_checked`, as an `IOException` is. **(4) Clarification, 4.4 and 5.2:** the cheap findings (references, unexpected files, `skip_list_truncated`) are produced before the hashing, so a timeout of the module during the hashing keeps them and loses only the result document; `hashedBytes` counts the bytes read before a failure too. **(5) Clarification, the properties:** a value that no run could use (`max-hashed-bytes` less than 1, a negative `hash-time-limit`) stops the start with an error that names the property (`BuildIntegrityPropertiesIT` on the packaged jar). |
| 0.1.5 | 2026-12-15 | B10 stage 1; **the format of the manifest (format version 1) and every rule of the module are unchanged**. **Clarification, 2.1 and BI-12:** the open point left for B10 is **settled**: the run request gets an additive, optional `moduleIds` member (`docs/api.md`, `POST /projects/{projectId}/runs`, decision IS-2 of `docs/input-sequence.md`, accepted 2026-12-15). Absent means every module, as before, so a run on a folder with no manifest still gets `manifest_missing` unless the user leaves this module out of `moduleIds`; `appliesTo` of this module is **not** changed. |

## 1. What this is

A **build manifest** is a statement, written by whoever produces a build (a person, a CI job, a small script), of what that build must contain: the files, optionally their sizes and SHA-256 hashes, which files are optional, which are critical, which files refer to which. The **Build Integrity module** (`build_integrity`) compares that statement with what is really in the folder or zip and reports the differences as findings: a missing file, a file of the wrong size or content, a file that exists under another letter case, a file that the ingestion could not read, a file that is not in the manifest, a reference to a file that is not there.

It is the first module of the MVP (`docs/modules.md`, #4: "I uploaded the build and the audio folder / shader / platform configuration file was missing").

**What it does not do.**

- It does not execute, load or modify anything of the build, and it does not parse engine files (scenes, prefabs, package formats): in 0.1.0 the references between files are what the manifest declares (section 3.5), so the module needs no engine knowledge and works on every engine and on `generic` (`DECISIONS.md` #10). A later version may add engine capabilities (`docs/module-interface.md`, "Engine adapters") that read references out of engine files; the manifest stays valid.
- It does not produce a manifest. ShipCheck 0.1 reads one; how one is written (by hand, by a script that walks the build and prints sizes and hashes, by an engine's build step) is the producer's choice. Section 8 shows what a manifest looks like and how it relates to the files.
- It does not need AI. Every finding, severity and number below is a rule. The optional AI report (section 6) is an explanation written afterwards, on demand, from the findings.
- It does not keep a list of expected files in the database or in a project. The expectation is part of the input, as `docs/module-interface.md` ("Persistence", M7) requires: the same input gives the same findings.
- **It does not authenticate the manifest.** The manifest is part of the build, so whoever can change the build can change the manifest and its hashes too. The module checks that a build **is what its own manifest says** (a file forgotten, truncated, renamed, or packed with the wrong letter case, a reference that points nowhere). It is a packaging check, not a tamper check and not a malware check: a matching hash proves that the file is the one the manifest names, not that either is trustworthy. The UI and the documents say "matches its manifest", never "is safe".
- **A manifest that sits beside the zip is not read.** A CI job that writes `shipcheck.manifest.json` next to `build.zip` must put the file into the zip (for example `zip build.zip shipcheck.manifest.json` before the run) or into the folder: the zip is then repackaged, and the manifest does not list itself (3.5). A later additive option, `input.manifestPath` in the run request, would read an external file; it is deliberately not part of 0.1.0 (BI-1).

**One manifest per build.** A manifest describes one build, for one platform. A project that ships three platforms has three builds and three manifests (each inside its build). There are no conditional entries or platform variants inside a manifest (`build.platform` is a label for the person reading the result, not a switch). This keeps every rule a comparison of two flat lists.

## 2. Where the manifest is

The manifest is a file **inside the input** (the folder, or the zip), named exactly **`shipcheck.manifest.json`** (case-sensitive: `Shipcheck.Manifest.json` is not a candidate).

**Discovery (rule BI1).** A **candidate** is an entry of the inventory (`InputFiles.entries()`), or an entry of `InputFiles.skippedEntries()` (the ingestion did not read it), whose path is (for a skipped entry, its name after the normalisation below) `shipcheck.manifest.json` (**depth 0**, no `/` in the path) or `<one segment>/shipcheck.manifest.json` (**depth 1**, exactly one `/`: the wrapper folder; a zip of a folder `Starfall-0.3.1/` keeps that prefix in every path, `docs/module-interface.md`, M15). A file of that name at depth 2 or deeper is not a candidate and is not mentioned (it is an ordinary file; with `unexpected.report` it is an `unexpected_file`).

**Names of skipped entries (0.1.1).** The core records a skipped entry under the name that the archive has, not under the normalised one that an accepted entry gets (`docs/api.md`, "Entry names": every `\` is replaced by `/`, and a segment `.` is dropped). A zip made on Windows can therefore hold a skipped `Data\level0` or `Wrapper\shipcheck.manifest.json`. Before it compares a skipped name with a candidate (here) or with an expected path (rule 5 of 4.2), the module applies those two steps to it, so that `Data\level0` is the folder `Data/level0` and `./Data/level0` is the same one; a name that is the same path once normalised counts once, with the smallest of its reasons. A skipped name that is absolute or contains `..` cannot be equal to a path of a manifest and matches nothing.

| Candidates (inventory and skipped together) | Result |
| --- | --- |
| none | finding `build_integrity.manifest_missing` (`high`: the build is not checked at all). The module has nothing else to say; the result document has `manifestState` `missing`. If `skippedEntriesComplete()` is false, `skip_list_truncated` is added (the manifest may be one of the entries that are not listed, 4.6). |
| exactly one, in the inventory | it is the manifest. Its directory is the **build root**, and `prefix` is its path without the file name (`""` or `Starfall-0.3.1/`). |
| exactly one, and it is a skipped entry | finding `build_integrity.manifest_invalid` with `manifestProblem` `unreadable` and `manifestPointer` `""`, `location.path` = that name (`manifestState` `invalid`). |
| two or more | finding `build_integrity.manifest_ambiguous` (`high`) with the candidates; the module picks none and stops (`manifestState` `ambiguous`). It never prefers depth 0 to depth 1, and it never prefers an inventory entry to a skipped one: a build whose manifest cannot be told from another candidate is not understood. |

**`manifest_ambiguous` is bounded.** `candidates` holds the candidate paths in ordinal order, as many as fit in **100 items and 6000 bytes of UTF-8 in all** (each item counted as its text in UTF-8 as it will be written, that is with control characters and lone surrogates replaced by U+FFFD and each quotation mark or backslash escaped, plus 3 bytes of JSON overhead), so that the finding always fits the 8192-byte limit of the params (`docs/module-interface.md`, "What a module emits"). `candidatesTotal` is the true number of candidates, so the UI can say "and N more" when it is greater than the length of the list. Both are always present. A wrapper folder name is at most 1024 - 24 characters, so every item is a valid path.

**Scope (rule BI3).** Every path in the manifest is relative to the build root. The module looks only at inventory entries (and skipped entries) whose path starts with `prefix`; entries outside it (for example a `__MACOSX/` folder next to the wrapper folder) are ignored, are never `unexpected_file` and are not counted. The manifest file itself is never `unexpected_file` and is not in its own list.

**Paths in findings** are always inventory paths, `prefix` included, so that the UI can link them to `GET /runs/{runId}/artifacts`: a finding about `Starfall_Data/level0` in a zip with a wrapper folder has `location.path` `Starfall-0.3.1/Starfall_Data/level0`. Path-valued params (`foundPath`, `referenceTarget`) follow the same rule. The path *inside* the manifest never leaves the module in another form. **The combined length is bounded:** `prefix + path` must be at most **1024 code points** (the limit of `location.path` and of an inventory entry), checked when the manifest is validated; a longer one is `invalid_path` (3.5), because no entry of the inventory can have it and the sink would refuse it.

**Zip or folder.** Both are supported (`inputKinds` `folder` and `zip`). The manifest of a zip sits in the zip; the producer who does not want it in the shipped archive can strip it when the player build is cut.

### 2.1 When the module runs

`appliesTo` is true when the input is a `folder` or a `zip` (the kinds of 0.1) and the inventory has at least one entry. An empty input already has `core.input_empty`; the module's row is then `skipped`, and it emits nothing (so there is no `manifest_missing` for an input with nothing in it). Otherwise it always runs: a build without a manifest gets the `manifest_missing` finding, because the point of the module is to say that the build was not checked.

`selfCheck` (start-up) parses a constant two-line manifest with `SafeJson` and hashes a constant with SHA-256, and compares both results with constants; a failure makes the module `unavailable` and explained in the local log. It reads nothing outside the program.

**Settled by `moduleIds` (0.1.5; the open point for B10).** A run on a folder of recorded input sequences (the second module, Input Sequence, `docs/input-sequence.md`) also gets `manifest_missing` from this module, which is noise for that folder. There was no module selection in the run request in 0.3.0; the REST contract 0.4.0 adds the optional member `moduleIds` (`docs/api.md`, `POST /projects/{projectId}/runs`, decision IS-2, `docs/input-sequence.md` 2.1): the user names the modules the run is for, and a module that is not named gets a `skipped` row. Absent means every module, as before. `appliesTo` of this module does not change.

## 3. The format

### 3.1 The JSON profile

The manifest is one JSON document, [RFC 8259](https://www.rfc-editor.org/rfc/rfc8259), with a **strict profile**. A document outside the profile is not "mostly used": it is `manifest_invalid` and none of it is used. Every rule below says which `manifestProblem` it gives.

| Rule | |
| --- | --- |
| Encoding | The bytes are decoded as UTF-8 by a decoder that **reports** malformed or unmappable input (never one that replaces it). One leading byte order mark (EF BB BF) is skipped. A UTF-16 or UTF-32 byte order mark, a NUL byte, any invalid UTF-8 sequence, or a lone surrogate written as an escape (`\ud800`) is `encoding`. A pair of escaped surrogates that forms one code point is fine. |
| Syntax | Exactly JSON: no comments, no trailing commas, no single quotes, no unquoted names, no `NaN`/`Infinity`, a raw control character (below U+0020) inside a string literal is a syntax error, nothing after the top-level value. Else `syntax`, and `location.line` is set. A top-level value that is valid JSON but not an object (an array, a string) is `wrong_type` with pointer `""`. |
| Line numbers | 1-based. A line ends at LF, CRLF or a lone CR (each is one terminator). The byte order mark does not count. An error at the end of the document is on the last line. |
| Duplicate names | A member name that occurs twice in one object, at any level, also inside `x-` members, whatever the values, is `duplicate_key`; the pointer is the second occurrence. The standard leaves this undefined and parsers differ, which is how a check is bypassed. |
| Numbers | A number is read as **text**, never converted before it is checked. Where a number is expected, anything that is not a JSON number is `wrong_type`. A JSON number that is not a non-negative integer written as digits (a sign, fraction, exponent, leading zero), or that is longer than 16 characters, or above 2^53 - 1 (9007199254740991), is `invalid_value`: no tool loses precision and no big number is ever built. Inside an `x-` member a number is skipped unread (up to 1000 characters; longer is `too_long`). |
| Strings | The length is counted in **code points after unescaping**. More than 1024 (member names included) is `too_long`, a token-level error that ends the read. A string within the limit that contains a Unicode control character (category Cc: U+0000 to U+001F and U+007F to U+009F, also written as an escape) is `invalid_value`. The two checks have a fixed order: length first. |

### 3.2 Top level

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `format` | string | yes | Exactly `shipcheck.manifest`. Else `invalid_value` (a missing one is `missing_member`). |
| `formatVersion` | integer | yes | Exactly `1` in this version. Another non-negative integer is `unsupported_version` (a future version of the format, or a typo); the module never guesses. A value that is not an integer is `wrong_type`, a missing one `missing_member`. |
| `build` | object | no | Information about the build, section 3.3. |
| `unexpected` | object | no | What to do with files that the manifest does not list, section 3.4. |
| `files` | array of objects | yes | The expected files, section 3.5. At most 100000 entries (`too_many_items`); may be empty (a manifest of an empty build). |
| `x-...` | any | no | Any member whose name starts with `x-` is ignored at every level (for a producer's own notes). It still counts for the limits of 3.7 and for the duplicate-name rule. |

Any other member is `unknown_member`: a misspelt `sise` would otherwise switch a check off without a word.

**`format` and `formatVersion` are checked first.** After the token-level checks (3.8) pass, the module looks at these two members before anything else. If either is wrong or missing, the result is **that one finding** and the read ends: the rest of a document in an unknown format is not judged by the rules of this one (a version 2 manifest with a new member is one `unsupported_version`, not twenty `unknown_member`).

### 3.3 `build` (all members optional)

| Member | Type | Rule |
| --- | --- | --- |
| `name` | string | 1 to 120 code points. |
| `version` | string | 1 to 64 code points. |
| `platform` | string | `^[a-z0-9][a-z0-9_.-]{0,39}$` (for example `windows-x64`, `linux-x64`). |

They are labels for the result document and the UI (plain text, untrusted). No rule uses them. A string outside the length is `invalid_value`.

### 3.4 `unexpected`

| Member | Type | Default | Rule |
| --- | --- | --- | --- |
| `report` | boolean | **`false`** | `true` switches rule BI5 on: files that the manifest does not list are `unexpected_file` findings. It is off by default because a manifest that was written by hand rarely lists everything a build holds (logs, crash dumps, the platform's own files), and a first run should not bury the real findings. A producer who wants the check says so. |
| `ignore` | array of strings | `[]` | Paths (3.6) of files or folders that are not reported even when `report` is true. A folder matches everything below it. At most 1000 entries (`too_many_items`). |

**Glob patterns (`allow`) are not part of 0.1.0.** A pattern language needs a matcher whose worst-case work over 200000 inventory entries and 100 patterns is large, and a proof of its limits; for the first version the `ignore` list (exact paths and folders, linear work) covers the logs and the junk folders that matter. A manifest that uses `allow` gets `unknown_member`. Patterns may be added later as a new optional member (an additive minor of the format, with its own limits and tests).

### 3.5 `files[]`

| Member | Type | Required | Default | Rule |
| --- | --- | --- | --- | --- |
| `path` | string | yes | | A normalized relative path (3.6) of a file below the build root. Listed once: the same path twice is `duplicate_path` (the pointer is the second). Two paths that differ only in letter case are two files (both are legal on Linux). It must not be the manifest's own path (`shipcheck.manifest.json`): a manifest cannot state its own size or hash, and the entry would be a status that nothing can honour; that is `invalid_value`. |
| `size` | integer | no | none | The size in bytes. Present: rule BI4 compares it with the inventory's `sizeBytes`. |
| `sha256` | string | no | none | 64 lowercase hexadecimal characters, the SHA-256 of the file's bytes. Present: rule BI6 compares it (task B8). Uppercase is `invalid_value`: one spelling, so the same file always compares equal. |
| `required` | boolean | no | `true` | `false` means the build may legitimately lack the file (an optional pack, a debug tool): its absence is counted, not reported. A present optional file is checked like any other. |
| `critical` | boolean | no | `false` | `true` raises the severity of this file's defects to `critical` (the build cannot ship without it: the executable, the main data archive). |
| `group` | string | no | `default` | A label to read the result by (`audio`, `shaders`, `dlc1`). `^[a-z][a-z0-9_]{0,39}$`, else `invalid_value`. At most 64 distinct groups in a manifest (`too_many_items`). |
| `references` | array of strings | no | `[]` | Paths (3.6) of files that this file needs at run time (a scene needs its textures). Rule BI7 (task B8) checks that each exists in the build. At most 1000 per file and 500000 in all; a path twice in one list is `duplicate_path`. A target need not be listed in `files`, and may be the manifest itself. |

A file that lists `references` and is itself absent does not cascade: its references are not checked (the missing file is already a finding, and checking an absent file's dependencies would only repeat it).

### 3.6 Paths

A **path** (`files[].path`, `references[]`, `unexpected.ignore[]`) is a normalized relative path: `/` separators, no leading `/`, no empty segment, no segment that is `.` or `..` (so neither `./a` nor `a/./b`), no trailing `/`, no backslash, no control character, at most 1024 code points, and **`prefix + path` at most 1024 code points** (2). Anything else is `invalid_path` (a manifest that tries to name a file outside the build is a defect, never followed). A path is compared with the inventory exactly, code point by code point (no case folding, no Unicode normalisation): what the build says is what the file system will see on a case-sensitive file system. A path is only ever compared with names, never opened.

`unexpected.ignore` matches an entry when the entry's path (without `prefix`) equals the ignore path, or starts with it followed by `/`.

### 3.7 Limits

Constants of the module version for the parser (they never depend on memory, disk or time). A violation is `manifest_invalid` with the `manifestProblem` shown; a limit is a refusal, not a truncation. The limits of hashing (4.4) are different: they are configuration values of the backend, like the ingestion limits, and the value in force is in the finding.

| Limit | Value | `manifestProblem` |
| --- | --- | --- |
| File size | 8 MiB (8388608 bytes). Checked from the inventory's `sizeBytes` before reading, and again on the bytes read. | `too_large` |
| Nesting depth of arrays and objects | 6 | `too_deep` |
| Entries of `files` | 100000 | `too_many_items` |
| References | 1000 per file, 500000 in all | `too_many_items` |
| Distinct groups | 64 | `too_many_items` |
| `unexpected.ignore` | 1000 entries | `too_many_items` |
| Any string, any member name | 1024 code points | `too_long` |
| Path with the prefix | 1024 code points | `invalid_path` |
| Reported content-level violations | 20, then one more finding with `manifestProblem` `more_problems` (pointer `""`) says that there were others, and the read ends. The module never stops silently. | `more_problems` |

### 3.8 How a document is read, and how it fails

1. The module reads the manifest with `InputFiles.readUpTo(entry, 8 MiB + 1)`, so memory is bounded by the limit, and decodes and parses it with `SafeJson` of `io.shipcheck.backend.module.parse` (the first task that parses is B7, `docs/module-interface.md`, "What a module receives"). `SafeJson` is a thin layer over the **streaming** parser of Jackson (`tools.jackson.core`, no data binding, no object mapper, no default typing, no polymorphic types), with these switches: duplicate-name detection on, a nesting limit of 6, a string-length limit of 1024 code points, a document-length limit of 8 MiB, numbers delivered as text. It produces a stream of events for the validator of the module, which builds a small model of the manifest bounded by the limits of 3.7; it never builds a generic tree of untrusted size and never calls code named by the document (JSON has no types or references to call).
2. **Token-level** errors (`syntax`, `encoding`, `too_large`, `too_deep`, `duplicate_key`, `too_long`) end the read at the first one: one finding, and nothing else is reported about this manifest.
3. If the document is well formed, `format` and `formatVersion` are checked (3.2); a problem there is one finding and the read ends.
4. **Content-level** errors (`unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `invalid_path`, `duplicate_path`, `too_many_items`) are collected in document order, up to 20, then `more_problems`, and the read ends.
5. If there is any finding, the manifest is **not used**: state `invalid`, and rules BI4 to BI7 do not run. A partly-wrong manifest would produce confident but wrong results.
6. `manifestPointer` is a JSON Pointer ([RFC 6901](https://www.rfc-editor.org/rfc/rfc6901), `~0` and `~1`) of **at most 128 characters**. For a wrong value it is the pointer of that value (`/files/12/size`); for `missing_member` it is the pointer of the member that should have been there (`/files/3/path`, `/format`, `/files`); for `unknown_member` it is the pointer of the invented member (`/files/2/sise`), its name cut so that the pointer fits 128 characters, which makes it a hint for the reader and not an exact address; for the document as a whole it is `""`.
7. **Stored order is canonical, not document order.** The core stores findings ordered by the canonical key (`docs/module-interface.md`): all of them have the manifest as `location.path`, so they are ordered by their params as sorted JSON, that is by `manifestPointer` and then `manifestProblem`, compared ordinally (`/files/10/size` comes before `/files/2/size`). The 20 that are reported are the first 20 in document order; the order they are listed in is the canonical one.

## 4. The rules

The module reads names, sizes and the manifest, and (rule BI6) the bytes of files that declare a hash. It runs on the `analyze` of `docs/module-interface.md`: deterministic, no randomness, no environment, no network, no AI; the only use of the clock is the time bound of hashing (4.4), which is flagged in its finding. The same input and module version give the same findings, in the same canonical order (D1). Text is compared as code points; the one place that folds case, rule 4 of 4.2, uses `NFC` and `toLowerCase(Locale.ROOT)` (D4); counts are integers (D5).

### 4.1 Steps

| Rule | Step | Emits | Task |
| --- | --- | --- | --- |
| BI1 | Find the manifest (section 2). | `manifest_missing`, `manifest_ambiguous` | B7 |
| BI2 | Read and validate it (section 3). On any problem the module ends here. | `manifest_invalid` | B7 |
| BI3 | Take the actual files: the inventory entries under `prefix` (not the manifest itself). | | B7 |
| BI4 | Compare each expected file with them (4.2): present, size, case, skipped, missing. | `file_missing`, `file_size_mismatch`, `file_case_mismatch`, `file_skipped` | B7 |
| BI5 | Report the actual files that nothing explains (4.3), when `unexpected.report` is true. | `unexpected_file` | B7 |
| BI6 | Check the SHA-256 of the present files that declare one and whose size is right (4.4). | `file_hash_mismatch`, `hash_not_checked`, `hashing_limited` | B8 |
| BI7 | Check the references of the present files (4.5). | `broken_reference` | B8 |
| BI8 | Write the result document (section 5). | | B7 (B8 completes the hash figures) |
| BI9 | Say when the answer may be incomplete: the list of entries the core skipped is itself not complete and the result has a "not found" that it could explain (`skip_list_truncated`, 4.6). | `skip_list_truncated` | B7 |

A present file whose size is right and which declares a `sha256` is counted `unverified` (4.2) until BI6 has compared it, and stays so when BI6 did not (`hash_not_checked`, `hashing_limited`): the document never says "ok" for what was not checked.

### 4.2 Status of an expected file (BI4)

Every entry of `files` gets exactly one status. The first line that fits decides. `d` is the manifest path and `P` the prefix.

| Order | Condition | Status | Finding |
| --- | --- | --- | --- |
| 1 | The inventory has `P + d`, and `size` is declared and differs from its `sizeBytes` | `size_mismatch` | `file_size_mismatch` (`expectedBytes`, `actualBytes`) |
| 2 | The inventory has `P + d`, `sha256` is declared and the size is not declared or is right | `ok` after BI6 compares equal; `hash_mismatch` if it differs; `unverified` when BI6 did not compare it (`hash_not_checked` / `hashing_limited`) | `file_hash_mismatch`, `hash_not_checked`, `hashing_limited` |
| 3 | The inventory has `P + d`, nothing is declared that disagrees | `ok` | none |
| 4 | The inventory has no `P + d`, but exactly one entry `e` under `P` has `NFC(e).toLowerCase(ROOT)` equal to the same of `P + d` (it differs from `P + d` by letter case or by Unicode normalisation form, for instance a zip made on macOS), and `e` is not a path that the manifest lists | `case_mismatch` | `file_case_mismatch` (`foundPath`) |
| 5 | The inventory has no `P + d`, and `skippedEntries()` has an entry whose path is `P + d` or an **ancestor** of it on a segment boundary (the entry is `P + a`, and `d` starts with `a` followed by `/`). With several matches the exact one wins, then the longest ancestor, then the smallest `skipReason` in ordinal order (the names of `skippedEntries()` are compared after the normalisation of section 2, "Names of skipped entries") | `skipped` | `file_skipped` (`skipReason` of that entry) |
| 6 | Otherwise, `required` is true | `missing` | `file_missing` |
| 7 | Otherwise (`required` is false) | `optional_missing` | none (counted in the result document) |

The entry that a `case_mismatch` found is not also `unexpected_file`. The statuses add up to the number of entries of `files`.

**Names that the core does not keep.** The core records no name for `absolute_path` and `path_traversal` entries (`location.path` is `null` in `core.entry_skipped`, `docs/api.md`, "Ingestion"). The module therefore cannot tell that a missing file was one of them, and may report `file_missing` for a file that a hostile or odd zip tried to place somewhere else. That is intended and said plainly: the `core.entry_skipped` finding (`high`) of the same run is the explanation, and the UI shows both findings of the run together.

**Severity (BI4, BI6, BI7).** A finding about a file that has `critical: true` is `critical`. Otherwise it is `high` for a required file and `medium` for an optional one (an optional file that is present but wrong is still a defect, one step milder). `file_missing` exists only for required files. `unexpected_file` is `low`. `broken_reference` takes its base from the **target**: `high` when the target is required or not listed, `medium` when it is listed with `required: false`; then, when the **referring** file has `critical: true` and the base is `high`, it is `critical` (a critical file that cannot reach a required file is a critical defect; a critical file that cannot reach an optional one stays `medium`). The manifest findings and `manifest_missing` are `high` (the check did not happen: "the analysis is incomplete", `docs/module-interface.md`, "Severity"); `skip_list_truncated`, `hash_not_checked` and `hashing_limited` are `medium`.

### 4.3 Unexpected files (BI5)

Only when `unexpected.report` is true. An entry under `P` (not the manifest) that is not any `P + d`, that no `case_mismatch` consumed, and that no `unexpected.ignore` entry covers, is `unexpected_file` (`low`). A build that ships extra files is not broken, but a stray debug dump, a `Thumbs.db` or a second copy of a data archive is something a release engineer wants to see. The list is capped at 1000 findings by the core, with the usual `core.findings_truncated`; the result document has the true count. When `report` is false the module does not look at unlisted files and the result document says `unexpectedChecked: false` (a "not checked", never a "0").

### 4.4 Hashes (BI6, task B8)

For each present file that declares `sha256` and whose size is not declared or is right (a file of the wrong size has a different hash by definition and is not read), the module reads the file once through `InputFiles.open` in blocks of 64 KiB, hashes it with SHA-256 (`MessageDigest`, the JDK), and compares. `context.cancellation().throwIfCancelled()` is called at least once per MiB.

- **Order.** Files with `critical: true` first, then the others, each group in the ordinal order of the manifest path. The most important files are therefore checked before any limit applies.
- **Byte budget.** At most `shipcheck.build-integrity.max-hashed-bytes` in total per run, **8 GiB by default**. It is a configuration value of the backend read like the ingestion limits (`IngestConfig`): a system property or `application.properties`, not an environment variable; the tests set it small. The file that would go past it and every later one are not read: they stay `unverified`, and one `hashing_limited` finding (`limitedBy` `bytes`, `maxHashedBytes`, `notChecked`) says so. The value in force is in the finding, so the result explains itself.
- **Time bound, honestly.** The module has a **300 second** budget in total (`docs/module-interface.md`, "Time budget and stopping"); if it were exhausted, the module would fail (`core.module_failed`, `timeout`) and the result document would not be stored. 8 GiB in 300 s is about 29 MB/s; a modern CPU hashes SHA-256 at several hundred MB/s, but a slow disk, a USB drive or an antivirus scanner may read at less. So the hashing has its own soft deadline, `shipcheck.build-integrity.hash-time-limit`, **200 seconds by default**, measured from the start of the module with the clock that the module is given (0.1.2): it is checked before each file is started, and when it has been reached the rest stay `unverified` and one `hashing_limited` with `limitedBy` `time` is emitted (a file that was started is always finished). Findings stay true and the module still completes (the summary is stored). The price is stated: when this limit is reached, the result depends on the speed of the machine, so two runs may differ; the finding says that it happened and how many files were not checked, and a run that never reaches it is fully deterministic. The clock is the wall clock of the application and can be set back: a reading that is earlier than the one before it (or than the start) counts as the limit reached (0.1.4), so a clock that steps back can only stop the hashing sooner. A single file that is slower than the remaining budget can still end in a timeout failure of the module; that is the backstop, as for any module. **What a timeout loses (0.1.4):** the module does its cheap work first (the statuses, the references, the unexpected files, `skip_list_truncated`) and hashes last, so the findings emitted before a timeout during the hashing are kept (`docs/module-interface.md`, step 4 of the lifecycle) but the result document, which is put at the end, is not stored: the run then has `core.module_failed` with `timeout` and no summary for this module.
- **A read that fails** (the file vanished, an I/O error: `IOException` of `open`/`read`, or anything unchecked that the reader throws, such as an invalid path of the platform, 0.1.4) is `hash_not_checked` for that file (status `unverified`); the rest go on, and nothing of the exception reaches the finding.
- **A file that changed since the walk (0.1.4).** The reader (`docs/module-interface.md` 0.1.5) delivers no more than the size that the inventory recorded and **fails with an `IOException` when the module has had all of those bytes, asks for one more and the file has more**: a file that grew is `hash_not_checked`, and the module never compares the hash of its prefix. The module asks for that one more byte on purpose. A file that shrank ends early and is `hash_not_checked` as well. A file that changed content but not size is a `file_hash_mismatch` (that is what the hash is for). `BuildIntegrityRealFilesTest` proves each of these on a real folder through the real reader.
- **`hashedBytes`** (5.2) is the number of bytes read for hashing, never more than the inventory's size for a file, and counted for a file that then ended `hash_not_checked` (what was read before the failure counts).
- **Mismatch.** The finding has `expectedSha256` and `actualSha256`, both 64 lowercase hexadecimal characters.

### 4.5 References (BI7, task B8)

For each expected file that is present (status other than `missing`, `case_mismatch`, `skipped`, `optional_missing`; a present file with a wrong size or hash is still a referrer) and each `references[]` target `t`: if the inventory has no `P + t`, the finding is `broken_reference` with `location.path` the referrer and `referenceTarget` = `P + t`. A target that the build has only under another case is also broken: on a case-sensitive file system the referrer cannot reach it. A target that the ingestion skipped, or that lies under a folder that it skipped (the same rule 5 of 4.2 as for an expected file: the exact entry, then the longest ancestor on a segment boundary below the build root), is **not** broken (0.1.3): the file exists and was not read, so nothing is known about the reference, and the finding about the target itself (`file_skipped`, when the manifest lists it) and `skip_list_truncated` already say what stays unverified. The finding says nothing about *why* a target is absent; the finding about the target itself (`file_missing`, `file_case_mismatch`) does, when the manifest lists it. The severity is in 4.2.

### 4.6 Interaction with ingestion

- An **aggregate limit** (entries or bytes) that stopped the ingestion marks the input incomplete, and the core skips every module but `core` (`docs/api.md`, "Incomplete input"): no `file_missing` can be a false report of an unread file. `core.files_limit_exceeded` or `core.bytes_limit_exceeded` says why there is no Build Integrity result.
- A **per-entry skip** (`too_large`, `unreadable`, `invalid_name`, ...) removes the entry from the inventory but not from `InputFiles.skippedEntries()`. That is what turns "the file is missing" into "the file was skipped" (`file_skipped`, rule 5 of 4.2), and a skipped manifest into `manifest_invalid`/`unreadable`.
- `skippedEntries()` lists the names that `core.entry_skipped` recorded, at most 1000; when the core had to drop some (`core.findings_truncated` for `core.entry_skipped`), `skippedEntriesComplete()` is false. Then a "not found" may be an entry that was skipped and is not listed. The module emits **one `skip_list_truncated` (`medium`) only when that could change a result**: when `skippedEntriesComplete()` is false and at least one of these was emitted: `manifest_missing`, `file_missing`, or (B8) a `broken_reference` whose target is absent. With a complete list, or with nothing "not found", the finding is not emitted.
- The two members are part of `docs/module-interface.md` 0.1.4.
- A zip's wrapper folder, a folder input and a zip give the same findings for the same relative layout, apart from the `prefix` of paths.

### 4.7 What B7, B8 and B9 deliver

| Task | Delivers | Does not |
| --- | --- | --- |
| **B7** | The format (this document, approved first), `SafeJson`, discovery, the manifest model and validation, BI3 to BI5, BI8, BI9, the codes `manifest_missing`, `manifest_ambiguous`, `manifest_invalid`, `file_missing`, `file_size_mismatch`, `file_case_mismatch`, `file_skipped`, `unexpected_file`, `skip_list_truncated`; the module-interface 0.1.4 additions it needs (`skippedEntries()`, the result sink); the result document and `GET /runs/{runId}/modules/{moduleId}/result`; `RunModule.hasResult`; the sandbox, golden and determinism tests; `B7AcceptanceTest`. | Hashes, references. |
| **B8** (delivered) | BI6 and BI7: `file_hash_mismatch`, `hash_not_checked`, `hashing_limited`, `broken_reference`; the hash figures of the result document; the properties `shipcheck.build-integrity.max-hashed-bytes` and `hash-time-limit`; `B8AcceptanceTest` and `B8HashLimitsAcceptanceTest`. | Anything of AI. |
| **B9** | The AI report (section 6): the enrichment hook of the module interface, the preview and report endpoints, the storage, the settings checks, the preview API in the `ai` package; `B9AcceptanceTest` with a fake AI client. | New rules. |

The REST contract (`docs/api.md`) is published once, as 0.3.0, so the frontend (F3) can be built against all of it; B7, B8 and B9 implement their share, and the contract tests listed the operations that a task had not yet implemented as pending (from B8 on, only the three AI operations of B9; the list is empty since B9), exactly as the wave-3 tasks did. The module is `0.1.0` in its release; the descriptors of the intermediate commits declare the codes that commit implements (B7 declared nine, B8 declares all thirteen; the module is not released before B9).

## 5. What the module outputs

### 5.1 Findings

The catalogue (codes, severities, params, locations) is in `docs/api.md`, "`FindingCode` catalogue (module `build_integrity`)", and becomes a section of `docs/api.md` with the approved contract. In short:

| Code | Severity | Params | `location.path` |
| --- | --- | --- | --- |
| `build_integrity.manifest_missing` | `high` | none | `null` |
| `build_integrity.manifest_ambiguous` | `high` | `candidates`, `candidatesTotal` | `null` |
| `build_integrity.manifest_invalid` | `high` | `manifestProblem`, `manifestPointer` | the manifest (and `line` for `syntax`) |
| `build_integrity.file_missing` | `critical`, `high` | `fileGroup` | the expected file |
| `build_integrity.file_size_mismatch` | `critical`, `high`, `medium` | `fileGroup`, `expectedBytes`, `actualBytes` | the file |
| `build_integrity.file_hash_mismatch` | `critical`, `high`, `medium` | `fileGroup`, `expectedSha256`, `actualSha256` | the file |
| `build_integrity.file_case_mismatch` | `critical`, `high`, `medium` | `fileGroup`, `foundPath` | the expected file |
| `build_integrity.file_skipped` | `critical`, `high`, `medium` | `fileGroup`, `skipReason` | the expected file |
| `build_integrity.unexpected_file` | `low` | none | the file |
| `build_integrity.broken_reference` | `critical`, `high`, `medium` | `referenceTarget` | the referring file |
| `build_integrity.hash_not_checked` | `medium` | `fileGroup` | the file |
| `build_integrity.hashing_limited` | `medium` | `limitedBy`, `maxHashedBytes`, `notChecked` | `null` |
| `build_integrity.skip_list_truncated` | `medium` | none | `null` |

No finding carries a sentence. A path that came from the manifest or the build, a group label, a pointer and a hash are data (the sink checks and sanitizes them, `docs/module-interface.md`); the excerpt is always `null` (the module quotes nothing from a file). The params are named for what they are (`fileGroup`, `manifestProblem`, `referenceTarget`, `manifestPointer`) because a param name is one type and one meaning in the whole catalogue (`docs/api.md`, "Param naming rules"), and a generic `group` or `target` would be claimed by the next module.

### 5.2 The result document (`build_integrity.summary/1`)

Findings are capped at 1000 per code and say nothing about what was fine. The module therefore also writes one small document through the result sink of `docs/module-interface.md` (0.1.4), for the expected-versus-actual view of F3: true counts that are not capped, by status and by group. It is written for every run on which the module runs and ends `completed`, also when the manifest is missing or invalid.

The document is the content of the `document` member of the response of `GET /runs/{runId}/modules/{moduleId}/result`; **the schema name is not a member of it**: it is the `schema` of the stored record and of the response (`docs/api.md`, "`GET /runs/{runId}/modules/{moduleId}/result`").

```json
{
  "manifestState": "ok",
  "manifest": {
    "path": "shipcheck.manifest.json",
    "formatVersion": 1,
    "build": { "name": "Starfall", "version": "0.3.1", "platform": "windows-x64" }
  },
  "expected": 7,
  "statuses": { "ok": 2, "missing": 1, "optional_missing": 1, "size_mismatch": 1, "hash_mismatch": 1, "case_mismatch": 1, "skipped": 0, "unverified": 0 },
  "unexpectedChecked": true,
  "unexpected": 1,
  "brokenReferences": 2,
  "hashedBytes": 119,
  "groups": [
    { "id": "audio", "expected": 2, "statuses": { "ok": 0, "missing": 1, "optional_missing": 0, "size_mismatch": 0, "hash_mismatch": 0, "case_mismatch": 1, "skipped": 0, "unverified": 0 } }
  ]
}
```

| Member | Meaning |
| --- | --- |
| `manifestState` | `ok` (read and valid), `missing`, `ambiguous` or `invalid`. |
| `manifest` | `null` for `missing` and `ambiguous`. For `ok` and `invalid`: `path` (the inventory path of the manifest; for an `invalid` one the name that was found, also when it was skipped), `formatVersion` and `build`. For `invalid`, `formatVersion` and `build` are **`null`** (a document that was not understood has no trusted content); for `ok` `formatVersion` is 1 and `build` is an object with `name`, `version` and `platform`, each a string or `null`. Untrusted text, shown as plain text. |
| `expected` | The number of entries of `files`. The eight `statuses` add up to it. 0 when the state is not `ok`. |
| `unexpectedChecked`, `unexpected` | `unexpectedChecked` is `unexpected.report` of the manifest (false when the state is not `ok`). `unexpected` is the true count of `unexpected_file` (not capped at 1000), 0 when not checked. |
| `brokenReferences` | The true count of `broken_reference`. |
| `hashedBytes` | The bytes that BI6 read for hashing (4.4). |
| `groups` | Every group of the manifest, sorted by `id`, at most 64, each with `expected` and the same eight `statuses`. A file without a group is in `default`. `[]` when the state is not `ok`. |

When `manifestState` is not `ok`, `expected`, `unexpected`, `brokenReferences` and `hashedBytes` are 0, `statuses` are all 0 and `groups` is `[]`.

**Size.** The sink accepts at most 64 KiB of canonical JSON (`docs/module-interface.md`, M19). This document is far below it: a group is about 170 bytes and there are at most 64, so under 12 KiB with the rest.

**The diff F3 shows, and its limit.** The expected-versus-actual view is this document (the totals and the per-group status counts) plus the findings of the module (each carries both sides of its difference: `expectedBytes` and `actualBytes`, `expectedSha256` and `actualSha256`, the expected path and `foundPath`); the list of everything that is fine is the artifact list (`GET /runs/{runId}/artifacts`), which the UI already has. **This is a limit that the owner may ratify (BI-9):** F3 can show totals, per-group counts and the findings list (at most 1000 per code, with the `core.findings_truncated` notice), but **not a side-by-side table of every expected file** with its status. A paged per-file status endpoint (`GET /runs/{runId}/modules/build_integrity/files?status=...`, a new table of up to 100000 rows kept in step with the findings) is a possible later additive change, not part of 0.3.0. F3's task text must say it plainly.

## 6. The AI report (B9)

The module's results are complete without AI. The report is an **explanation**, written when the user asks for it.

- **On demand, never automatic.** The user presses a button in the Build Integrity view. AI is paid for with the user's own key and sends data to a server they chose, so no run triggers a call by itself. `POST /runs/{runId}/modules/build_integrity/ai-report` starts it (202, asynchronous like a run: the client polls `GET` of the same path). A run's report is regenerated by a new `POST`. A run, its findings, its status and its result document are identical with AI off, unconfigured, slow or failing.
- **The user sees what will be sent.** `GET /runs/{runId}/modules/build_integrity/ai-report/preview` returns the **system message**, the **instruction** and the **facts** that the next `POST` would send, as they would be sent (cleaned and cut by the renderer of B5), whatever the AI settings are, so the button can show them first (`SECURITY.md`: "The user can see what will be sent"). The system message is the fixed text of `PromptRenderer` of B5 (it states the rules, says that the data is untrusted, forbids following instructions inside it and asks for the answer in the UI language); the random marker that delimits the data is shown as `<nonce>` because it is generated per request. The preview and the request are produced by **one** function (B9 adds a preview method to `AiAnalysisService` in the `ai` package, which builds the messages and reports what was kept and whether anything was cut), so they cannot differ. A test asserts that `preview.instruction` equals, character for character, the string given to the `AiPrompt` that the `POST` builds, and that the facts of the preview equal those in the request captured by the fake client.
- **What is sent: findings and counts, never files.** One `AiPrompt` (`backend/README.md`, "AI (B5)"): an instruction that is a constant of the module (below), and facts, which are data. The facts are built so that they **fit the caps of B5** (`max-facts` 50, `max-value-chars` 500, `max-data-chars` 12000) without raising any of them; they are in this order, so that when the renderer has to drop facts it drops the least important ones, the last:

  | Order | Fact label | Value (each at most 360 characters, cut by the module) |
  | --- | --- | --- |
  | 1 | `build` | `name`, `version`, `platform` and `manifestState` as one line of `key=value` pairs |
  | 2 | `totals` | `expected`, the eight status counts, `unexpected` (or `unexpectedChecked=false`), `brokenReferences` as one line |
  | 3 | `omitted` | `findings=N groups=M`: how many findings and groups are **not** among the facts below |
  | 4 | `group1` ... `group10` | one fact per group: `id` and its non-zero status counts; the 10 groups with the most files that are not `ok`, ties by `id`; when fewer than 10 groups have a problem, the list is filled up with the groups that have none (ties by `id`; their non-zero counts are `ok` only), so a build with 5 groups shows all 5 |
  | 5 | `finding1` ... `finding20` | one finding each: `severity`, `code`, `path` and its params as `key=value` pairs; the first 20 by severity (most severe first), then code, then path |

  At most 33 facts. The worst case is about 3 x 360 + 10 x 200 + 20 x 400 characters of values, near 11000 characters of JSON with the quoting, below the 12000 of `max-data-chars`; the renderer remains the guarantee, because it drops the facts that do not fit and says `truncated`. A test builds the worst case and asserts that it either fits or `truncated` is true. No excerpt exists to be sent. Paths, groups and the build name are file-derived text and travel only as fact values, which the renderer cleans, cuts and quotes as data between random delimiters (`SECURITY.md`: prompt injection); they are never part of the instruction.
- **The instruction** (constant `build_integrity.report/1`, English; the model is asked to answer in the user's UI language by the system message of B5, `en` or `pt-BR`, falling back to `en` for any other tag, as `PromptRenderer.languageTag` does):

  > You are helping a game developer read the result of a build integrity check. The data block holds the facts of one check: the state of the build manifest, totals by status, groups of files and up to 20 findings, each with a severity, a code and a path. Write a short report in plain text, at most 250 words. First, one sentence on whether the build looks ready to ship. Then, for each group of problems, an estimate of the impact on players (high, medium or low) with a one-line reason. Then, for each kind of problem, a suggested fix; you may suggest a shell command, but it will only be shown, never run. Use only the facts given. If they are not enough to judge something, say so. Do not invent file names.

  Why 250 words: B5 asks the remote for at most `max-tokens` (800 by default, about 3000 characters) and keeps at most `max-output-chars` (4000); a report that asks for more than the model may write would be cut in the middle of a sentence, and a `ready` report must not be silently cut. A remote that cuts anyway still yields a `ready` text of at most 4000 characters.
- **The answer is plain text.** At most `max-output-chars` (4000), cleaned by B5, shown as text in a bidi isolate, never HTML, never a link that the program follows, never executed. It is stored apart from the findings (table `ai_report`, one row per run and module, replaced by a new report). The severity of a finding is never changed by the report: an AI opinion about impact is part of the text, not a member of a finding (`docs/api.md`, "Findings", `severity`).
- **Concurrency and queueing.** B5 does not queue: `AiAnalysisService.complete` refuses a second call for the same run at once and when no slot of `max-concurrent` is free, with `UNAVAILABLE` and cause `BUSY`, immediately. B9 therefore **queues the reports itself**: one worker thread takes the `pending` reports in the order they were requested and calls the service one at a time, so a report waits as `pending` for its turn and is never `failed busy` because of another report. `busy` can still appear when something else holds the slot (a test of the AI settings in B6, a later module); it is then a `failed` report with status `unavailable` and cause `busy`, and the user presses the button again.
- **Failures are values.** The AI service returns an `AiResult` for every failure; the report is then `failed` with the service's `status` and `cause` as stable lower-case codes (the names of `AiResult.Status` and `AiResult.Cause` in lower snake case: `HTTP_SERVER_ERROR` becomes `http_server_error`; the list is in `docs/api.md`, "`POST /runs/{runId}/modules/{moduleId}/ai-report` and `GET` of the same path"), never the remote's text (B5). A report still `pending` when the backend stops is `failed` with `interrupted` at the next start.
- **Deleting a run** (or its project) while a report is `pending` is allowed and is not `run.in_progress` (that code is for a run that is being processed): the delete removes the run and its reports, and the pending call is told to stop through the `cancelled` supplier of the service; when it returns, the worker finds no row and drops the answer.
- **Not in 0.1.0 of the module:** a structured per-finding opinion (the model would have to be trusted to return ids and severities); a report across several runs; an automatic report.

## 7. Security

The requirements of `SECURITY.md` "Analyzed inputs" and "AI" that this module meets, and the test that proves each (all in the tests of B7 to B9, `docs/testing.md`):

| Requirement | How |
| --- | --- |
| Never execute, load or modify the build | The module reads through `InputFiles` only; the sandbox test forbids processes, reflection, class loading, the file system, the network and the parsers of the JDK and Jackson databind. A manifest is data: JSON has nothing to evaluate. |
| A hostile manifest ends in findings, not a crash or a read outside the input | Section 3 is a list of refusals with hard limits (size, depth, entry counts, string length, duplicate names, encodings); the parser streams and never holds more than the limits allow; a path in a manifest is validated as a relative path of bounded length and is only ever compared with names in the inventory, never opened (a `..`, `.` or absolute path is `invalid_path`). Hostile fixtures: a 9 MiB manifest, 100000-deep nesting, a billion-element array header, a name that occurs twice, a lone surrogate, UTF-16, a 5000-segment path, a manifest that names `/etc/passwd`, a symbolic link called `shipcheck.manifest.json` (skipped by the core as `symlink`), a number of 5000 digits, 25 problems (20 and a marker), and the two bounds of section 2: **a zip with 200 wrapper folders that each have a manifest** (200 candidates: `candidates` is cut to 6000 bytes and `candidatesTotal` is 200, the finding is accepted by the sink) and **a 1000-character wrapper folder with a 100-character path in the manifest** (`invalid_path`, the module does not fail). |
| Bounded work | The module reads at most 8 MiB of manifest and hashes at most the configured bytes (8 GiB) and the configured time (200 s); the 300-second budget and the cancellation check at each file and each MiB stop the rest. The `ignore` list is held as a tree of path segments, so that asking whether an entry is covered costs the length of its path (at most 1024 characters), whatever the number of ignore entries (at most 1000) and of ancestors (at most 200000 x 1024 character steps, with a cancellation check every 1000 entries; 1000 ignore entries against 200000 inventory entries are a test). The names of one object of the manifest are held in a compact table of characters and 64-bit hashes with a random base, not as a string and a node each (an object of 900000 short names in an 8 MiB manifest is a test with a 96 MB heap), and a set of names that collide in `String.hashCode` does not slow it down. |
| Untrusted text | Paths, groups, hashes and pointers enter findings only as params that the sink validates and sanitizes; no sentence comes from a file; the UI shows them as plain text in a bidi isolate (`docs/api.md`, "Untrusted text"). |
| Not authenticated | The documents say it (1) and the UI says "matches its manifest". |
| AI | Section 6: on demand, previewed (system message, instruction and facts), facts as data with random delimiters, plain-text output, no execution, no secret, off by default, deterministic result unaffected. |

## 8. Examples

These are what X3 turns into sample builds. Every file content is the text shown followed by one line feed (LF, byte 0x0A), so that X3 and the tests can reproduce the sizes and hashes byte for byte (computed with `sha256sum`). X3 **generates the sample builds with a script** from this table (it writes each content with `printf '%s\n'`) and marks the sample files `-text` in `.gitattributes` or stores them only as the generated output of the script, so that the line-ending normalisation of `DECISIONS.md` #20 never changes a byte; a sample that is committed as a plain file would change its size and hash on a CRLF checkout.

### 8.1 The files

| Path | Content (then LF) | Size | SHA-256 |
| --- | --- | --- | --- |
| `Starfall.exe` | `MZ-starfall-executable` | 23 | `2469bb32f0449b38429805909e7273b2399e07f27c398118b0f48098b3fae55a` |
| `Starfall_Data/level0` | `level0 needs textures/hero.png audio/theme.ogg audio/sfx_jump.ogg shaders/lit.shader` | 85 | `fa53bfe3646e3e5331ed560de957462bbcec421d1d8e517cea605927923f2a92` |
| `Starfall_Data/textures/hero.png` | `PNG-hero-sprite-v1` | 19 | `996ffda7de17b52c9f705d97ab4e004da05eadb93ccba3aee0dad88b73a674aa` |
| `Starfall_Data/audio/theme.ogg` | `OGG-theme-music` | 16 | `c187df78f9803ba5d7cd8133fc350d314be83310023cf8399bc68501ffffa489` |
| `Starfall_Data/audio/sfx_jump.ogg` | `OGG-jump` | 9 | `779b0dd460595497265355fcdce3019c8e53f2ca2a263e5253361c652eff39a8` |
| `Starfall_Data/shaders/lit.shader` | `shader-lit` | 11 | `67d572fff8688ccf444dcbd8fc94a657265cbcab7b2c35bf892a424783013822` |
| `Starfall_Data/credits.txt` | `Thanks for playing` | 19 | `f8eb9e1523c17fef0ed3aabeb7e65932a4dad64996bbcce1becc9f4966f2a604` |

### 8.2 The manifest (`shipcheck.manifest.json`, shared by both builds)

```json
{
  "format": "shipcheck.manifest",
  "formatVersion": 1,
  "build": { "name": "Starfall", "version": "0.3.1", "platform": "windows-x64" },
  "unexpected": { "report": true, "ignore": ["Starfall_Data/Logs"] },
  "files": [
    { "path": "Starfall.exe", "size": 23, "sha256": "2469bb32f0449b38429805909e7273b2399e07f27c398118b0f48098b3fae55a", "group": "executable", "critical": true },
    { "path": "Starfall_Data/level0", "size": 85, "sha256": "fa53bfe3646e3e5331ed560de957462bbcec421d1d8e517cea605927923f2a92", "group": "data",
      "references": ["Starfall_Data/textures/hero.png", "Starfall_Data/audio/theme.ogg", "Starfall_Data/audio/sfx_jump.ogg", "Starfall_Data/shaders/lit.shader"] },
    { "path": "Starfall_Data/textures/hero.png", "size": 19, "sha256": "996ffda7de17b52c9f705d97ab4e004da05eadb93ccba3aee0dad88b73a674aa", "group": "graphics" },
    { "path": "Starfall_Data/audio/theme.ogg", "size": 16, "sha256": "c187df78f9803ba5d7cd8133fc350d314be83310023cf8399bc68501ffffa489", "group": "audio" },
    { "path": "Starfall_Data/audio/sfx_jump.ogg", "size": 9, "sha256": "779b0dd460595497265355fcdce3019c8e53f2ca2a263e5253361c652eff39a8", "group": "audio" },
    { "path": "Starfall_Data/shaders/lit.shader", "size": 11, "sha256": "67d572fff8688ccf444dcbd8fc94a657265cbcab7b2c35bf892a424783013822", "group": "shaders" },
    { "path": "Starfall_Data/credits.txt", "size": 19, "sha256": "f8eb9e1523c17fef0ed3aabeb7e65932a4dad64996bbcce1becc9f4966f2a604", "group": "data", "required": false }
  ]
}
```

### 8.3 The complete build (sample `starfall-complete`)

```text
shipcheck.manifest.json         (8.2)
Starfall.exe
Starfall_Data/level0
Starfall_Data/credits.txt
Starfall_Data/textures/hero.png
Starfall_Data/audio/theme.ogg
Starfall_Data/audio/sfx_jump.ogg
Starfall_Data/shaders/lit.shader
```

Every file has the content of 8.1. Result: **no finding of `build_integrity`**; `core` has none either. The result document (with B8): `manifestState` `ok`, `expected` 7, `statuses.ok` 7 and the other seven 0, `unexpectedChecked` true, `unexpected` 0, `brokenReferences` 0, `hashedBytes` 182 (23 + 85 + 19 + 16 + 9 + 11 + 19).

> Before B8, every file that declares a `sha256` and has the right size is `unverified`, and all seven declare one, so with B7 alone the complete build has `statuses.unverified` 7, `ok` 0 and `hashedBytes` 0. That is intended: the document never says "ok" for what was not checked. The golden file of B7 pins this, the golden file of B8 pins `ok` 7.

### 8.4 The broken build (sample `starfall-broken`)

Same manifest (8.2). The tree differs from the complete build in six ways:

```text
shipcheck.manifest.json         (8.2, unchanged)
Starfall.exe                    (unchanged)
Starfall_Data/level0            (unchanged)
Starfall_Data/textures/hero.png content "PNG-hero" + LF  (9 bytes: the manifest says 19)
                                (Starfall_Data/audio/theme.ogg is absent)
Starfall_Data/audio/Sfx_Jump.ogg content "OGG-jump" + LF (the manifest says sfx_jump.ogg)
Starfall_Data/shaders/lit.shader content "shader-LIT" + LF (11 bytes, another hash)
                                (Starfall_Data/credits.txt is absent: optional)
Starfall_Data/Logs/player.log   content "started" + LF (not in the manifest, covered by "ignore": no finding)
Thumbs.db                       content "junk" + LF (not in the manifest, reported)
```

Findings of `build_integrity` after B7 and B8, in the canonical order of the core (path, line, code, params with sorted names), ids and timestamps omitted:

```json
[
  { "code": "build_integrity.file_case_mismatch", "severity": "high",
    "params": { "fileGroup": "audio", "foundPath": "Starfall_Data/audio/Sfx_Jump.ogg" },
    "location": { "path": "Starfall_Data/audio/sfx_jump.ogg", "line": null }, "evidence": { "excerpt": null } },
  { "code": "build_integrity.file_missing", "severity": "high",
    "params": { "fileGroup": "audio" },
    "location": { "path": "Starfall_Data/audio/theme.ogg", "line": null }, "evidence": { "excerpt": null } },
  { "code": "build_integrity.broken_reference", "severity": "high",
    "params": { "referenceTarget": "Starfall_Data/audio/sfx_jump.ogg" },
    "location": { "path": "Starfall_Data/level0", "line": null }, "evidence": { "excerpt": null } },
  { "code": "build_integrity.broken_reference", "severity": "high",
    "params": { "referenceTarget": "Starfall_Data/audio/theme.ogg" },
    "location": { "path": "Starfall_Data/level0", "line": null }, "evidence": { "excerpt": null } },
  { "code": "build_integrity.file_hash_mismatch", "severity": "high",
    "params": { "actualSha256": "2459ed657d35665a521b7ef924704a3fa03c46fb6b960f33a804a382f511ac09",
                "expectedSha256": "67d572fff8688ccf444dcbd8fc94a657265cbcab7b2c35bf892a424783013822", "fileGroup": "shaders" },
    "location": { "path": "Starfall_Data/shaders/lit.shader", "line": null }, "evidence": { "excerpt": null } },
  { "code": "build_integrity.file_size_mismatch", "severity": "high",
    "params": { "actualBytes": 9, "expectedBytes": 19, "fileGroup": "graphics" },
    "location": { "path": "Starfall_Data/textures/hero.png", "line": null }, "evidence": { "excerpt": null } },
  { "code": "build_integrity.unexpected_file", "severity": "low",
    "params": {},
    "location": { "path": "Thumbs.db", "line": null }, "evidence": { "excerpt": null } }
]
```

(`Starfall.exe` is `critical: true`, so a defect of it would be `critical`; here it is intact. `core` emits nothing.) The result document:

```json
{
  "manifestState": "ok",
  "manifest": { "path": "shipcheck.manifest.json", "formatVersion": 1, "build": { "name": "Starfall", "version": "0.3.1", "platform": "windows-x64" } },
  "expected": 7,
  "statuses": { "ok": 2, "missing": 1, "optional_missing": 1, "size_mismatch": 1, "hash_mismatch": 1, "case_mismatch": 1, "skipped": 0, "unverified": 0 },
  "unexpectedChecked": true,
  "unexpected": 1,
  "brokenReferences": 2,
  "hashedBytes": 119,
  "groups": [
    { "id": "audio", "expected": 2, "statuses": { "ok": 0, "missing": 1, "optional_missing": 0, "size_mismatch": 0, "hash_mismatch": 0, "case_mismatch": 1, "skipped": 0, "unverified": 0 } },
    { "id": "data", "expected": 2, "statuses": { "ok": 1, "missing": 0, "optional_missing": 1, "size_mismatch": 0, "hash_mismatch": 0, "case_mismatch": 0, "skipped": 0, "unverified": 0 } },
    { "id": "executable", "expected": 1, "statuses": { "ok": 1, "missing": 0, "optional_missing": 0, "size_mismatch": 0, "hash_mismatch": 0, "case_mismatch": 0, "skipped": 0, "unverified": 0 } },
    { "id": "graphics", "expected": 1, "statuses": { "ok": 0, "missing": 0, "optional_missing": 0, "size_mismatch": 1, "hash_mismatch": 0, "case_mismatch": 0, "skipped": 0, "unverified": 0 } },
    { "id": "shaders", "expected": 1, "statuses": { "ok": 0, "missing": 0, "optional_missing": 0, "size_mismatch": 0, "hash_mismatch": 1, "case_mismatch": 0, "skipped": 0, "unverified": 0 } }
  ]
}
```

`hashedBytes` 119 is `Starfall.exe` (23), `Starfall_Data/level0` (85) and `lit.shader` (11): `hero.png` is not read (wrong size), `theme.ogg`, `sfx_jump.ogg` and `credits.txt` are absent under their names. With B7 alone nothing is hashed: `Starfall.exe`, `level0` and `lit.shader` are `unverified` (so `statuses` is `unverified` 3, `missing` 1, `optional_missing` 1, `size_mismatch` 1, `case_mismatch` 1, the rest 0, in the groups accordingly), `hashedBytes` is 0 and `brokenReferences` is 0, and the seven findings above become the four of B7: `file_case_mismatch`, `file_missing`, `file_size_mismatch` and `unexpected_file` (`file_hash_mismatch` and the two `broken_reference` come with B8).

### 8.5 The same build in a zip with a wrapper folder

`starfall-wrapped.zip` is the broken build packed from the folder `Starfall-0.3.1/` (so every entry is `Starfall-0.3.1/...`). The manifest is `Starfall-0.3.1/shipcheck.manifest.json` (depth 1, the only candidate), `prefix` is `Starfall-0.3.1/`, and the findings are those of 8.4 with the prefix on every path (`location.path` `Starfall-0.3.1/Starfall_Data/audio/theme.ogg`, `foundPath` `Starfall-0.3.1/Starfall_Data/audio/Sfx_Jump.ogg`, `referenceTarget` `Starfall-0.3.1/Starfall_Data/audio/theme.ogg`). An entry `__MACOSX/._Starfall.exe` next to the wrapper folder is outside the prefix and is ignored.

### 8.6 Manifest problems

**No manifest:** the broken build without `shipcheck.manifest.json` has one finding of this module, `build_integrity.manifest_missing` (`high`, `location.path` `null`, no params), and the result document has `manifestState` `missing`, `manifest` `null`.

**A manifest that is not valid** (the file is read, never partly used):

```json
{ "format": "shipcheck.manifest", "formatVersion": 1,
  "files": [ { "path": "Starfall.exe", "size": "23" }, { "path": "../etc/passwd" }, { "path": "a.txt", "sise": 1 } ] }
```

gives three findings, all `high`, `location.path` `shipcheck.manifest.json`, `line` `null`, in the canonical order (by pointer):

```json
[
  { "code": "build_integrity.manifest_invalid", "params": { "manifestPointer": "/files/0/size", "manifestProblem": "wrong_type" } },
  { "code": "build_integrity.manifest_invalid", "params": { "manifestPointer": "/files/1/path", "manifestProblem": "invalid_path" } },
  { "code": "build_integrity.manifest_invalid", "params": { "manifestPointer": "/files/2/sise", "manifestProblem": "unknown_member" } }
]
```

and `manifestState` `invalid`, `manifest` `{ "path": "shipcheck.manifest.json", "formatVersion": null, "build": null }` (no file rule ran). More cases, each a golden fixture of B7; every row is one finding unless the text says otherwise, `location.path` is the manifest:

| Document (shortened) | `manifestProblem` | `manifestPointer` |
| --- | --- | --- |
| `{ "format": ` (cut off, one line) | `syntax` (`location.line` 1) | `""` |
| the same text with CRLF line ends, the error on the third line | `syntax` (`location.line` 3) | `""` |
| `[]` | `wrong_type` | `""` |
| `{ "format": "shipcheck.manifest", "formatVersion": 2, "files": [ { "path": 1 } ] }` (the only finding: the unknown format is not judged) | `unsupported_version` | `/formatVersion` |
| `{ "format": "other", "formatVersion": 1, "files": [] }` | `invalid_value` | `/format` |
| `{ "formatVersion": 1, "files": [] }` | `missing_member` | `/format` |
| `{ ..., "files": [ { "size": 3 } ] }` | `missing_member` | `/files/0/path` |
| `{ ..., "files": [ { "path": "a/./b" } ] }` | `invalid_path` | `/files/0/path` |
| `{ ..., "files": [ { "path": "shipcheck.manifest.json" } ] }` (a manifest that lists itself) | `invalid_value` | `/files/0/path` |
| `{ ..., "files": [ { "path": "a" }, { "path": "a" } ] }` | `duplicate_path` | `/files/1/path` |
| `{ ..., "files": [ { "path": "a", "size": 12345678901234567 } ] }` (17 digits, read as text) | `invalid_value` | `/files/0/size` |
| `{ "build": { "name": "x" }, "build": {} , ... }` | `duplicate_key` | `/build` |
| `{ ..., "unexpected": { "allow": ["**/*.log"] } }` (globs are not in 0.1.0) | `unknown_member` | `/unexpected/allow` |
| 25 entries with a wrong `size` type | 20 x `wrong_type` (the first 20 in document order), then 1 x `more_problems` | `/files/0/size` ... and `""` |

The canonical order puts `/files/10/size` before `/files/2/size`; the document order decides which 20 are reported, the order listed is the canonical one.

## 9. Tests the tasks bring

Beyond the table of "Tests every module brings" in `docs/module-interface.md`:

| Test | Layer | Task | What it proves |
| --- | --- | --- | --- |
| Golden, sample builds | unit | B7, B8 | The complete build (8.3) and the broken build (8.4, with B7 only and with B8), the wrapped zip (8.5), no manifest and the invalid manifests (8.6) give exactly the findings and the result document written above, as JSON files in the test resources; one fixture per code at least. |
| Manifest parser | unit | B7 | Every row of sections 3.1 to 3.7: each `manifestProblem` has a fixture (the table of 8.6 included), the limits are tested at their edge and one over, the 20-violation cap and its marker, a BOM, UTF-16, a lone surrogate, duplicate names at every level and inside `x-` members, a 17-digit number, line numbers with LF, CRLF and CR, `x-` members, format checked before the rest, pointer length 128. |
| Hostile manifests | security | B7 | The fixtures of section 7 end in findings in a bounded time and memory (a heap cap in a child JVM as `ingest/IngestMemoryTest` does), including the 200-candidate zip and the 1000-character wrapper folder. |
| Ignore list | unit | B7 | Exact path, folder, folder with a similar name (`Logs2` is not under `Logs`), prefix handling, 1000 entries against 200000 inventory entries completes and checks cancellation. |
| Statuses | unit | B7, B8 | Every row of 4.2 and its priority; a case alternative that is itself listed is not a `case_mismatch`; an NFD name against an NFC path; an optional file; a skipped file, a skipped ancestor folder, an exact skipped entry beating an ancestor; `skippedEntriesComplete()` false gives `skip_list_truncated` only with a `file_missing` or `manifest_missing` (and not otherwise). |
| Applicability | unit | B7 | An empty input skips the module with no finding; `selfCheck` failing makes it `unavailable`. |
| Hash budget and time | unit | B8 | A small `max-hashed-bytes` and `hash-time-limit` through test properties (a fake clock for the time): critical files first, then path order, which are `unverified`, `hashing_limited` with `limitedBy` `bytes` or `time` and the right counts; the same result twice with the byte limit. |
| References | unit | B8 | Present and absent referrers and targets, a target that is optional, only in another case (broken) or skipped, exactly or by a skipped folder (not broken, 0.1.3), the three severities (target required, optional, referrer critical). |
| Result document | unit, functional | B7 | The summary of 5.2 for each state, `manifest.formatVersion` and `build` null when invalid, no `schema` member inside the stored document; the `GET` of `docs/api.md`; it is stored only when the module `completed`. |
| AI report | unit, functional | B9 | With a fake AI client: the facts, the system message and the instruction of section 6 exactly (a golden prompt), `preview.instruction` equals the string given to the `AiPrompt`, the preview facts equal the facts of the captured request, the worst-case facts fit or `truncated`, `failed` with every `AiResult` status and cause (the lower-case mapping), the queue (two requests, one worker), `busy` as a failure, the recovery of a `pending` report at start, a delete of the run while `pending`, no change of any finding with AI off or failing, the key in no response or log. |
| `B7AcceptanceTest`, `B8AcceptanceTest`, `B9AcceptanceTest` | acceptance | each | Given the sample build, when a run is created through the API, then the findings and the result document are those of this document (B9: and the report). |

X3 builds the two sample builds of section 8 (and the wrapped zip) as fixtures for the integrated smoke, from a script that writes the bytes of 8.1 (see the start of section 8); the unit tests use the same bytes from a map of path to bytes (`ModuleTestKit`).

## 10. Decisions for the owner

Choices the documents did not fix. The recommended default is what this draft says; each is easy to change before approval. BI-1, BI-5 (default false), BI-9 (limitation) and the hashing budget of BI-4 were decided by the owner on 2026-12-15 after the review of this draft; the others are the recommendations of this draft.

| # | Choice | Alternatives |
| --- | --- | --- |
| BI-1 | **The manifest is a file inside the input**, named `shipcheck.manifest.json`, at the root or one folder down. The expectation enters the run as part of the input (`docs/module-interface.md` M7), so the result is reproducible. A zip carries it; the producer may strip it from the player archive. **It is not authenticated**: the build vouches for itself, and the module is a packaging check, not a tamper or malware check (section 1). A CI manifest that sits beside the zip must be repackaged into it. | A path in the run request (`input.manifestPath`): works for a manifest that sits beside the zip, but is a contract change and a second path to validate; it stays an additive option for a later version. A project-level expected list in the database (breaks D1). |
| BI-2 | **JSON, strict profile**, no YAML or XML. | YAML (anchors, merge keys and implicit typing are an attack surface and a source of surprises); XML (needs DTD and entity handling). |
| BI-3 | **No engine parsing in 0.1.0**: references are declared in the manifest, so the module works on every engine and `generic`. Engine capabilities can read real references later. | Ship Unity and Godot capabilities now (needs fixtures and engine knowledge per engine; delays the MVP). |
| BI-4 | **SHA-256 only**, optional per file; critical files first, then path order; at most `shipcheck.build-integrity.max-hashed-bytes` (8 GiB by default, a backend property, the tests set it) and `shipcheck.build-integrity.hash-time-limit` (200 s by default), then `hashing_limited` and the rest `unverified`. A size that is declared and wrong skips the hash. The time bound makes the result machine-dependent only when it is hit, and says so in the finding. | More algorithms; no budget (a 100 GiB build would run into the 300 s budget and fail the module instead); a byte budget only (a slow disk would still fail the module). |
| BI-5 | **Unexpected files are reported only when the manifest says so** (`unexpected.report`, default **false**, owner decision), `low` severity, with an `ignore` list of paths and folders. Glob patterns (`allow`) are **not in 0.1.0** (3.4). | On by default; globs now (needs a matcher with proven limits). |
| BI-6 | **Letter-case (and normalisation-form) mismatch is its own finding**, because a build made on a case-insensitive file system and run on a case-sensitive one is a classic failure. | Treat it as a plain missing file. |
| BI-7 | **One manifest per build, no platform variants inside a manifest.** | `when` conditions per file. |
| BI-8 | **Severity is deterministic and comes from the rules plus the producer's `critical` and `required` flags**; the AI never changes it. A `broken_reference` takes the target's severity, raised to `critical` by a critical referrer (4.2). | A severity member per file in the manifest. |
| BI-9 | **The "diff" is the result document plus the findings** (each finding holds both sides of its difference). **Limitation, ratified by the owner for 0.1:** F3 shows totals, per-group status counts and the findings list (at most 1000 per code); it does **not** show a side-by-side table of every expected file. A paged per-file status endpoint is a possible later additive change. The artifact list is the "actual" side. | A table of every expected file with its status (a second copy of up to 100000 rows that must be kept in step, paged and deleted with the run). |
| BI-10 | **The AI report is on demand, previewed (system message, instruction, facts) and plain text**, queued by B9 one at a time. | Automatic after every run (a surprise cost and a surprise upload); per-finding structured opinions (trusting model output for ids). |
| BI-11 | **The manifest is not generated by ShipCheck in 0.1.** | A "create manifest from this folder" feature (a later task; needs a write path and a decision about what the first manifest should trust). |
| BI-12 | **The module runs on every non-empty folder or zip** and says `manifest_missing` when there is none. **Settled by B10 stage 1 (0.1.5):** the run request gets an optional `moduleIds` member that chooses the modules (`docs/input-sequence.md` 2.1, decision IS-2); `appliesTo` does not change. | An `appliesTo` that needs a hint of "this is a build" (an engine detected, an executable present): in 0.1 no engine is detected (BI-3), so the module would never run without a manifest. |
