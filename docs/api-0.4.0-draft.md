# REST API 0.4.0 (DRAFT, B10 stage 1)

| Item | Value |
| --- | --- |
| Status | **DRAFT, awaiting the owner's approval** (B10 stage 1, 2026-12-15). It is not the contract: `docs/api.md` and `docs/api.openapi.yaml` stay at 0.3.0 until the owner approves this text. |
| Owner | backend lane |
| Consumers | frontend (F4: the texts, the charts and the choice of modules in the new-run form), desktop (none), infra (smoke of X3) |
| Companion drafts | `docs/input-sequence.md` 0.1.0 (the Input Sequence format and rules), `docs/module-interface.md` 0.1.6 (draft patch) |
| Validation | The YAML blocks below (those whose first line is `# merge:...`) were merged into a **scratch copy** of `docs/api.openapi.yaml` and linted with `redocly/cli` `2.92.0`, the tool of `docs/testing.md` "Tools" (result in the report of this stage). The scratch copy is not versioned. `OpenApiContractTest` has not run against them; the code stage merges them into the real pair (one version, identical) and that test validates them. |

## 1. Why a draft in a separate file

The same reason as `docs/api-0.3.0-draft.md` had (B7 stage 1): `OpenApiContractTest` and `RegisteredModulesContractTest` tie the live pair to the code (version equals `VersionResource.API_VERSION`, the operations equal the routes, the finding codes equal the module registry). Editing the live pair now would turn them red with no code to fix them. The text is shown first, and the merge happens with B10's code, in the same commit that bumps `VersionResource.API_VERSION`.

## 2. Version: 0.4.0

Everything below is additive under the evolution rules of `docs/api.md`: one new optional request member (`moduleIds`), ten new finding codes, twenty-five new `Finding.params` members, one new response-only document (`input_sequence.summary/1`, a new member of the `ModuleResult` `oneOf`) and one new value of a response-only enum (`ParamExpectedType`: `array`). **No new operation, no new error code, no new violation code.** No existing request, response member, enum value, status or code changes. By the patch/minor rule this is a **minor**, 0.4.0. (Decision A1.)

Changelog row for the merge:

| Version | Date | Change |
| --- | --- | --- |
| 0.4.0 | (date of approval) | Input Sequence: the optional request member `moduleIds` of `POST /projects/{projectId}/runs` (limits a run to the named modules; `core` always runs; absent means every module, as before); the result document `input_sequence.summary/1` behind `GET /runs/{runId}/modules/input_sequence/result` (the endpoint exists since 0.3.0); ten `input_sequence.*` finding codes and their params; `ParamExpectedType` gains `array`; `Module.aiReport` is true for `input_sequence` once B11 lands (the AI report operations of 0.3.0 are reused by module id). No existing operation, member or code changes. |

**Staging.** The contract is published whole and the tasks implement their share, exactly as for 0.3.0: **B10** the merge, `moduleIds` (if IS-2 is approved), the three codes `sequence_invalid`, `sequence_empty` and `sequences_not_analyzed`, and the result document with the file-level members and every B11 statistic `null`; **B11** the other seven codes, the statistics and `thresholds` of the result document, and `aiReport` `true`. B10's code stage adds the module's pending sets to the contract tests (the registry test asserts `declared ∪ pending = FindingCode enum` and `declared ∩ pending = ∅`, for the codes and for the params, as for `build_integrity`); B11 empties them. Until B11, `Module.aiReport` is `false` for `input_sequence` and the AI operations answer `module_run.not_found` for it, as 0.3.0 says for a module without an AI report.

## 3. What does not change

- **No new operation.** The result is read with `GET /runs/{runId}/modules/{moduleId}/result` and the summary with the three AI report operations, all generic over the module id since 0.3.0 (`docs/api.md`). `ModuleResult` gains one `oneOf` member and one `discriminator` mapping.
- **No new `input.*` code and no new `InputKind`** (decision IS-4): a recording is a file inside a folder or a zip, so it is never an error of the request. A run with no recording is simply not analysed by this module (it gets no row of findings; its `RunModule` row is `skipped`).
- **No new violation code.** `moduleIds` is validated with the existing `validation.*` codes (section 4).
- **No change to `GET /runs/{runId}/findings`, `GET /modules` (apart from its data) or the delete operations.** The existing filters (`moduleId`, `code`, `severity`, `path`) are enough.
- **`docs/desktop.md`:** nothing.

## 4. `moduleIds`, an optional member of `POST /projects/{projectId}/runs` (decision IS-2)

`docs/manifest.md` 2.1 (BI-12) left one problem open: Build Integrity applies to every non-empty input and says `manifest_missing` (`high`) when there is no manifest, so a folder of recordings alone gets a high finding that is not a defect of the folder. The cure that does not break the modules' independence (`docs/module-interface.md`, M6) is to let the **user** say which modules the run is for.

| Member | Type | Meaning |
| --- | --- | --- |
| `moduleIds` | array of module ids (optional), 1 to 32 items | The modules the run is for. **Absent: every module that applies runs, as in 0.3.0** (the run's stored value is `NULL`, which means "every module"; an empty list is never stored because it is not valid). Present: a module that is **not** in the list gets a row with status `skipped` and is not run (`docs/module-interface.md` 0.1.6, per-run step 3). `core` always runs and is never named. **A module that is named and does not apply is not silent:** it gets its row, `skipped`, with the existing meaning of `appliesTo` false (and `skipped` for a module that is `unavailable`, or whose `inputKinds` do not include the run's kind, as today); it has no finding and no result, and the run completes. So `["input_sequence"]` on a folder with no recording completes with `core` and one `skipped` row, and the client can tell the user why from the rows. |

Validation (all before any 404, 422 or 409, at the same step as the other fields; a violation names the field with an RFC 6901 pointer):

| Input | Answer |
| --- | --- |
| `moduleIds` is `null` or not an array | `400 validation.failed` with `validation.invalid_type` at `/moduleIds`, `expected` `array` (**`ParamExpectedType` gains `array`**) |
| `[]` | `validation.empty` at `/moduleIds` (an empty list would run nothing but `core`; leave the member out to run everything) |
| more than 32 items | `validation.too_long` at `/moduleIds` with `max` 32 (the description of `ParamMaxLength` says "characters, or items for an array") |
| an item that is not a string | `validation.invalid_type` at `/moduleIds/<i>`, `expected` `string` |
| an item that does not match `^[a-z][a-z0-9_]{0,39}$`, is `core`, or names a module that is not compiled into the backend | `validation.invalid_value` at `/moduleIds/<i>` |
| an item repeated | `validation.invalid_value` at the index of the **second** occurrence |

**What the run stores.** The list is part of the run's configuration so that the worker (which may start after a restart) applies it; it is kept in the run's own row (a column of B10's migration; an internal detail, not a contract). **`Run` does not echo it**: the run's `modules` rows already show which modules ran and which were `skipped`, which is what a client needs (decision A3). A list that names only modules that do not apply (for example `["input_sequence"]` on a folder with no recording) is valid and completes with every module row `skipped` but `core`.

**Who sends it.** The choice in the new-run form belongs to **F4** (decided by the coordinator, 2026-12-15; the form is F2's, and F4 is the first task that has a module to choose between). Until then every client keeps working, and a folder of recordings alone still gets `manifest_missing`, which the user can read as "no manifest was given". `docs/manifest.md` 0.1.5 records that its open point (BI-12) is settled by this member.

## 5. The result document `input_sequence.summary/1`

`ModuleResult` gains the member `InputSequenceResult` (`schema` `input_sequence.summary/1`, `document` `InputSequenceSummary`). The members, their meaning, the B10/B11 split (which are `null` until B11) and the worst-case size (57347 bytes, 2106 values, depth 6, below the 64 KiB, 10000 values and 8 levels of the channel) are in `docs/input-sequence.md` 5.2, and become a section of `docs/api.md` with the merge. The schema name is not inside `document`. A client that does not know the schema shows nothing for the result and keeps the findings.

New named schemas (all response-only): `InputSequenceState` (`ok`, `empty`, `invalid`), `InputSequenceDeviceKind` (`gamepad`, `keyboard`, `mouse`), `InputSequenceControlType` (`axis`, `trigger`, `button`), `InputSequenceThresholds`, `InputSequenceResponse`, `InputSequenceControl`, `InputSequenceDevice`, `InputSequenceEntry`, `InputSequenceSummary` and `InputSequenceResult`. Untrusted text (a path, a recording `name` or `profile`) is shown as plain text in a bidi isolate. A label that comes from a file (`name`, `profile`) has at most 120 code points; a device id and a control name match `^[a-z][a-z0-9_]{0,31}$` and are data, not text.

## 6. `FindingCode` catalogue (module `input_sequence`)

The `FindingCode` enum gains the ten codes below. The module declares exactly the codes that its commit implements (B10 three, B11 seven; the others are pending, section 2). The semantics, thresholds and severities are in `docs/input-sequence.md` (3, 4 and 5.1). Every param listed is always present for its code. `location.path` is an inventory path (with the wrapper prefix of a zip, if any), never `null` except where the table says; `location.line` is `null` except for `sequence_invalid` with `sequenceProblem` `syntax`. `excerpt` is always `null`.

| Code | Severity | Params | `location.path` | Task |
| --- | --- | --- | --- | --- |
| `input_sequence.sequence_invalid` | `high` | `sequenceProblem` (enum), `sequencePointer` | the recording (a skipped candidate: its normalised name) | B10 |
| `input_sequence.sequence_empty` | `medium` | none | the recording | B10 |
| `input_sequence.sequences_not_analyzed` | `medium` | `maxSequences`, `sequencesTotal` | `null` | B10 |
| `input_sequence.dead_zone_large` | `medium`, `high` above `severeDeadZonePermille` | `deviceId`, `controlName`, `deadZonePermille`, `maxDeadZonePermille` | the recording | B11 |
| `input_sequence.dead_zone_small` | `medium` | `deviceId`, `controlName`, `leakPermille`, `restNoisePermille` | the recording | B11 |
| `input_sequence.axes_dead_zone_mismatch` | `medium` | `deviceId`, `stickName`, `xDeadZonePermille`, `yDeadZonePermille`, `maxDeadZoneGapPermille` | the recording | B11 |
| `input_sequence.axis_asymmetric` | `low` | `deviceId`, `controlName`, `reachPositivePermille`, `reachNegativePermille`, `maxAsymmetryPermille` | the recording | B11 |
| `input_sequence.axes_range_mismatch` | `low` | `deviceId`, `stickName`, `xReachPermille`, `yReachPermille`, `maxAxisGapPermille` | the recording | B11 |
| `input_sequence.response_slow` | `medium`, `high` above twice `maxResponseMs` | `deviceId`, `controlName`, `responseP95Ms`, `maxResponseMs` | the recording | B11 |
| `input_sequence.input_ignored` | `high` | `deviceId`, `controlName`, `onsets`, `unansweredOnsets`, `maxUnansweredPermille` | the recording | B11 |

New `Finding.params` members, each declared once, each with its own named schema (naming rules 1 to 9 of `docs/api.md`; the unit is in the name, and no name ends in `Count`):

| Param | YAML schema | Type | Meaning |
| --- | --- | --- | --- |
| `sequenceProblem` | `FindingParamSequenceProblem` | enum, below | Why the recording is not valid. |
| `sequencePointer` | `FindingParamSequencePointer` | string, at most 128 characters | RFC 6901 pointer to the wrong member of the recording, or to the member that should exist (`""` for the whole document, and for `unreadable`); an invented member name is cut. |
| `maxSequences` | `FindingParamMaxSequences` | integer, minimum 1 | How many recordings a run judges (6). |
| `sequencesTotal` | `FindingParamSequencesTotal` | integer, minimum 7 | How many recordings the input has. Not named `...Count`. |
| `deviceId` | `FindingParamDeviceId` | string, `^[a-z][a-z0-9_]{0,31}$` | The id of the device in the recording. Shown as it is. |
| `controlName` | `FindingParamControlName` | string, `^[a-z][a-z0-9_]{0,31}$` | The name of the control. Shown as it is. |
| `stickName` | `FindingParamStickName` | string, `^[a-z][a-z0-9_]{0,31}$` | The name of the stick (the two axes that declare it). |
| `deadZonePermille` | `FindingParamDeadZonePermille` | integer, 0 to 1000, permille of full scale | The dead zone the recording proved (a lower bound, `docs/input-sequence.md` 4.4). |
| `maxDeadZonePermille` | `FindingParamMaxDeadZonePermille` | integer, 1 to 1000 | The dead zone limit in force. |
| `leakPermille` | `FindingParamLeakPermille` | integer, 0 to 1000 | The largest resting input that the game turned into movement. |
| `restNoisePermille` | `FindingParamRestNoisePermille` | integer, 1 to 1000 | The resting noise limit in force. |
| `reachPositivePermille`, `reachNegativePermille` | `FindingParamReachPositivePermille`, `FindingParamReachNegativePermille` | integer, 0 to 1000 | How far the control went in each direction. |
| `maxAsymmetryPermille` | `FindingParamMaxAsymmetryPermille` | integer, 1 to 1000 | The asymmetry limit in force. |
| `xReachPermille`, `yReachPermille` | `FindingParamXReachPermille`, `FindingParamYReachPermille` | integer, 0 to 1000 | How far the X and the Y axis of the stick went (the larger of the two directions). |
| `maxAxisGapPermille` | `FindingParamMaxAxisGapPermille` | integer, 1 to 1000 | The limit in force of the difference between the two axes' reach. |
| `xDeadZonePermille`, `yDeadZonePermille` | `FindingParamXDeadZonePermille`, `FindingParamYDeadZonePermille` | integer, 0 to 1000 | The dead zone of the X and the Y axis. |
| `maxDeadZoneGapPermille` | `FindingParamMaxDeadZoneGapPermille` | integer, 1 to 1000 | The limit in force of the difference between the two dead zones. |
| `responseP95Ms` | `FindingParamResponseP95Ms` | integer, 1 to 500, milliseconds | The 95th percentile of the game's response time (nearest rank, rounded). |
| `maxResponseMs` | `FindingParamMaxResponseMs` | integer, 1 to 500 | The response limit in force. |
| `onsets` | `FindingParamOnsets` | integer, minimum 5 | How many presses and steps were measured. |
| `unansweredOnsets` | `FindingParamUnansweredOnsets` | integer, minimum 1 | How many of them the game did not answer within 500 ms. |
| `maxUnansweredPermille` | `FindingParamMaxUnansweredPermille` | integer, 1 to 1000 | The share of unanswered presses (permille) from which the finding is raised. |

`sequenceProblem` enum (17 values, lower snake case): `syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `time_order`, `unsupported_version`, `unreadable`, `more_problems`. `unreadable` covers a candidate that the ingestion skipped **and an inventory candidate whose read fails** (an I/O error, a size that changed, any unexpected exception; `docs/input-sequence.md` 2 and 3.8): it is never the recording's fault, so its label says the file could not be read. The frontend labels it through `values.sequence_problem.*`, as a phrase that fits a sentence (a label, not a selector).

Rule notes for the review:

- **One name, one meaning** (rule 1 and 2): `deviceId`, `controlName` and `stickName` are not `device`, `name` or `stick`, which another module might want for another meaning; the `x`/`y` and `Positive`/`Negative` pairs are two params of one type each. `skipReason`, `manifestProblem` and the others of 0.3.0 are not reused: their value sets differ.
- **The limit in force is always a param** (`max...`), so a finding explains itself when a project moved a threshold (decision IS-9) and a fixture that moved one is not ambiguous. `severeDeadZonePermille` is not a param: the severity says it.
- **No array and no float param** (rule 3 and D5): every value is a string, an integer or an enum.
- Rule 6: `...Permille` and `...Ms` say the unit; `onsets` and `unansweredOnsets` are plain numbers of events and do not end in `Count`.

## 7. YAML for the merge

Each block starts with a `# merge:<name>` line that the scratch merge used (and the code stage may use); the line is removed on merge. Indentation is that of the destination in `docs/api.openapi.yaml`. Timestamps have milliseconds and ids are UUIDv7 in all examples.

```yaml
# merge:info (info: version, summary and the first lines of description; replaces the lines version, summary and the paragraph that starts "0.3.0 (B7 stage 2)")
  version: 0.4.0
  summary: REST contract of the ShipCheck backend, scope 0.4 (health, version, settings, projects, runs, artifacts, findings, modules, module results, AI reports, errors).
  description: |
    Machine-readable twin of `docs/api.md`; both files carry the same version and must agree.
    0.4.0 (B10 stage 2) adds the optional `moduleIds` member of the run request, the result document of the module
    `input_sequence` (`input_sequence.summary/1`, behind the operation that 0.3.0 added), ten `input_sequence.*` finding
    codes and `ParamExpectedType` `array`; nothing that exists changes. 0.3.0 (B7 stage 2) added the result document of a
    module (`GET /runs/{runId}/modules/{moduleId}/result`), the AI report operations, five error codes,
    `RunModule.hasResult`, `Module.aiReport` and the finding codes of the module `build_integrity`.
```

The rest of the `description` of `info` is unchanged (the paragraph "Status: approved 0.3.0 ..." gains "0.4.0 is a minor, additive release" at the merge, and its mention "approved 0.3.0" is the merge's to reword).

```yaml
# merge:startrun-example (startRun requestBody examples, after windowsZip)
              onlyInputSequence:
                summary: Analyze a folder of recordings and nothing else (no manifest is expected, so Build Integrity is left out).
                value:
                  input:
                    kind: folder
                    path: /home/dev/recordings/racer
                  moduleIds: [input_sequence]
```

```yaml
# merge:expected-type (ParamExpectedType: the enum and the sentence)
    ParamExpectedType:
      type: string
      enum: [string, boolean, object, integer, array]
      description: "Violation `params.expected` of `validation.invalid_type`: the JSON type the field must have, or `integer` for a query parameter that must be a whole number. Response-only enum; a new value is a minor change and clients tolerate unknown values."
```

```yaml
# merge:param-max-length (ParamMaxLength: the description)
    ParamMaxLength:
      type: integer
      minimum: 1
      description: "Violation `params.max`, the upper limit. For `validation.too_long` it is the limit of the field in characters (code points for the project name), or of the items of an array (`moduleIds`, 32); for `validation.out_of_range` it is the largest accepted value, inclusive."
      examples: [200]
```

```yaml
# merge:modules-summary (GET /modules, example builtIn: the summary line)
                  summary: The built-in module, Build Integrity and Input Sequence, the contract whole (the thirteen codes of Build Integrity and the ten of Input Sequence, and the AI report of both, which the running backend lists once B11 lands).
```

```yaml
# merge:startrun (StartRun.properties, after input)
        moduleIds:
          type: array
          minItems: 1
          maxItems: 32
          uniqueItems: true
          description: "Optional. The modules the run is for; absent means every module that applies, as in 0.3.0. A module that is not named gets a row `skipped`; a module that is named and does not apply gets a row `skipped` too. `core` always runs and is never named. `null` or a non-array is `validation.invalid_type` at `/moduleIds` with `expected` `array`; `[]` is `validation.empty`; more than 32 items is `validation.too_long` (`max` 32); an item that is not a string is `validation.invalid_type` at `/moduleIds/<i>`; a malformed id, `core`, a module that is not compiled in, or a repeated id (reported at the second occurrence) is `validation.invalid_value` at `/moduleIds/<i>`."
          items: { $ref: "#/components/schemas/ModuleId" }
          examples: [[input_sequence]]
```

```yaml
# merge:finding-codes (FindingCode.enum, after build_integrity.skip_list_truncated)
        - input_sequence.sequence_invalid
        - input_sequence.sequence_empty
        - input_sequence.sequences_not_analyzed
        - input_sequence.dead_zone_large
        - input_sequence.dead_zone_small
        - input_sequence.axes_dead_zone_mismatch
        - input_sequence.axis_asymmetric
        - input_sequence.axes_range_mismatch
        - input_sequence.response_slow
        - input_sequence.input_ignored
```

```yaml
# merge:finding-params (Finding.params.properties, after the last member of 0.3.0)
            sequenceProblem:
              $ref: "#/components/schemas/FindingParamSequenceProblem"
            sequencePointer:
              $ref: "#/components/schemas/FindingParamSequencePointer"
            maxSequences:
              $ref: "#/components/schemas/FindingParamMaxSequences"
            sequencesTotal:
              $ref: "#/components/schemas/FindingParamSequencesTotal"
            deviceId:
              $ref: "#/components/schemas/FindingParamDeviceId"
            controlName:
              $ref: "#/components/schemas/FindingParamControlName"
            stickName:
              $ref: "#/components/schemas/FindingParamStickName"
            deadZonePermille:
              $ref: "#/components/schemas/FindingParamDeadZonePermille"
            maxDeadZonePermille:
              $ref: "#/components/schemas/FindingParamMaxDeadZonePermille"
            leakPermille:
              $ref: "#/components/schemas/FindingParamLeakPermille"
            restNoisePermille:
              $ref: "#/components/schemas/FindingParamRestNoisePermille"
            reachPositivePermille:
              $ref: "#/components/schemas/FindingParamReachPositivePermille"
            reachNegativePermille:
              $ref: "#/components/schemas/FindingParamReachNegativePermille"
            maxAsymmetryPermille:
              $ref: "#/components/schemas/FindingParamMaxAsymmetryPermille"
            xReachPermille:
              $ref: "#/components/schemas/FindingParamXReachPermille"
            yReachPermille:
              $ref: "#/components/schemas/FindingParamYReachPermille"
            maxAxisGapPermille:
              $ref: "#/components/schemas/FindingParamMaxAxisGapPermille"
            xDeadZonePermille:
              $ref: "#/components/schemas/FindingParamXDeadZonePermille"
            yDeadZonePermille:
              $ref: "#/components/schemas/FindingParamYDeadZonePermille"
            maxDeadZoneGapPermille:
              $ref: "#/components/schemas/FindingParamMaxDeadZoneGapPermille"
            responseP95Ms:
              $ref: "#/components/schemas/FindingParamResponseP95Ms"
            maxResponseMs:
              $ref: "#/components/schemas/FindingParamMaxResponseMs"
            onsets:
              $ref: "#/components/schemas/FindingParamOnsets"
            unansweredOnsets:
              $ref: "#/components/schemas/FindingParamUnansweredOnsets"
            maxUnansweredPermille:
              $ref: "#/components/schemas/FindingParamMaxUnansweredPermille"
```

```yaml
# merge:modules-example (GET /modules, example builtIn: after the last code of the core item)
                      - id: input_sequence
                        version: "0.1.0"
                        state: ready
                        aiReport: true
                        findingCodes:
                          - input_sequence.axes_dead_zone_mismatch
                          - input_sequence.axes_range_mismatch
                          - input_sequence.axis_asymmetric
                          - input_sequence.dead_zone_large
                          - input_sequence.dead_zone_small
                          - input_sequence.input_ignored
                          - input_sequence.response_slow
                          - input_sequence.sequence_empty
                          - input_sequence.sequence_invalid
                          - input_sequence.sequences_not_analyzed
```

```yaml
# merge:result-example (getModuleResult 200 examples, after invalidManifest)
                recordedSession:
                  summary: One recording judged, with one declared control, so that `controls` and `controlsOmitted` agree with the device (B10 and B11; the complete documents of the samples are in `docs/input-sequence.md` 8.3 and 8.4).
                  value:
                    runId: 019b2a64-7c1e-7d3a-8f52-3c4b5a6d7e8f
                    moduleId: input_sequence
                    moduleVersion: "0.1.0"
                    schema: input_sequence.summary/1
                    document:
                      sequencesTotal: 1
                      sequencesAnalyzed: 1
                      thresholds: { maxDeadZonePermille: 150, severeDeadZonePermille: 250, restNoisePermille: 50, maxAsymmetryPermille: 100, maxAxisGapPermille: 150, maxDeadZoneGapPermille: 50, maxResponseMs: 100, maxUnansweredPermille: 200 }
                      sequences:
                        - path: session-a.input-sequence.json
                          state: ok
                          recording: { name: Racer calibration, profile: aggressive dead zone }
                          devices:
                            - { id: pad, kind: gamepad, controls: 1 }
                          events: 91
                          applied: 59
                          durationMs: 58132
                          activity: [1, 1, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2]
                          controls:
                            - device: pad
                              control: left_x
                              type: axis
                              samples: 91
                              appliedSamples: 59
                              reachPositivePermille: 1000
                              reachNegativePermille: 800
                              steadySamples: 130
                              deadZonePermille: 200
                              response: null
                              curve: [0, 0, 0, 15, 93, 171, 249, 327, 406, 484, 562, 640, 718, 796, 874, 968]
                          controlsOmitted: 0
```

```yaml
# merge:module-result (ModuleResult: oneOf and the discriminator mapping)
    ModuleResult:
      description: The result document of a module, with the schema that names it. One named schema per known document; a client that does not know a `schema` shows nothing for the result.
      oneOf:
        - $ref: "#/components/schemas/BuildIntegrityResult"
        - $ref: "#/components/schemas/InputSequenceResult"
      discriminator:
        propertyName: schema
        mapping:
          "build_integrity.summary/1": "#/components/schemas/BuildIntegrityResult"
          "input_sequence.summary/1": "#/components/schemas/InputSequenceResult"
```

```yaml
# merge:schemas (components.schemas, after BuildIntegrityResult)
    InputSequenceState:
      type: string
      enum: [ok, empty, invalid]
      description: "`state` of a recording in `InputSequenceSummary`: `ok` (read, valid, at least one row), `empty` (valid, no row), `invalid` (a finding explains it). Response-only enum, labelled by the frontend (`docs/i18n.md`, I18N-11)."
    InputSequenceDeviceKind:
      type: string
      enum: [gamepad, keyboard, mouse]
      description: "`kind` of a device of a recording. Response-only enum, labelled by the frontend."
    InputSequenceControlType:
      type: string
      enum: [axis, trigger, button]
      description: "`type` of a control. Response-only enum, labelled by the frontend."
    InputSequenceThresholds:
      type: object
      required: [maxDeadZonePermille, severeDeadZonePermille, restNoisePermille, maxAsymmetryPermille, maxAxisGapPermille, maxDeadZoneGapPermille, maxResponseMs, maxUnansweredPermille]
      description: "The eight `shipcheck.input-sequence.*` properties in force for the run (`docs/input-sequence.md` 4.7)."
      properties:
        maxDeadZonePermille: { type: integer, minimum: 1, maximum: 1000 }
        severeDeadZonePermille: { type: integer, minimum: 1, maximum: 1000 }
        restNoisePermille: { type: integer, minimum: 1, maximum: 1000 }
        maxAsymmetryPermille: { type: integer, minimum: 1, maximum: 1000 }
        maxAxisGapPermille: { type: integer, minimum: 1, maximum: 1000 }
        maxDeadZoneGapPermille: { type: integer, minimum: 1, maximum: 1000 }
        maxResponseMs: { type: integer, minimum: 1, maximum: 500 }
        maxUnansweredPermille: { type: integer, minimum: 1, maximum: 1000 }
    InputSequenceResponse:
      type: object
      required: [onsets, unanswered, p50Ms, p95Ms]
      description: "The response statistics of one control (`docs/input-sequence.md` 4.5). `p50Ms` and `p95Ms` are `null` under 5 answered onsets."
      properties:
        onsets: { type: integer, minimum: 1 }
        unanswered: { type: integer, minimum: 0 }
        p50Ms: { type: [integer, "null"], minimum: 0, maximum: 500 }
        p95Ms: { type: [integer, "null"], minimum: 0, maximum: 500 }
    InputSequenceControl:
      type: object
      required: [device, control, type, samples, appliedSamples, reachPositivePermille, reachNegativePermille, steadySamples, deadZonePermille, response, curve]
      description: "The summary of one control that has at least one row (`docs/input-sequence.md` 5.2). Statistics that were not computed are `null`, never 0. The module version 0.1.0 of B10 writes every `null`-able member except `samples` and `appliedSamples` as `null`."
      properties:
        device: { type: string, pattern: '^[a-z][a-z0-9_]{0,31}$' }
        control: { type: string, pattern: '^[a-z][a-z0-9_]{0,31}$' }
        type: { $ref: "#/components/schemas/InputSequenceControlType" }
        samples: { type: integer, minimum: 0, description: Rows of the control in `events`. }
        appliedSamples: { type: integer, minimum: 0, description: Rows of the control in `applied`. }
        reachPositivePermille: { type: [integer, "null"], minimum: 0, maximum: 1000 }
        reachNegativePermille: { type: [integer, "null"], minimum: 0, maximum: 1000 }
        steadySamples: { type: [integer, "null"], minimum: 0 }
        deadZonePermille: { type: [integer, "null"], minimum: 0, maximum: 1000 }
        response:
          oneOf:
            - $ref: "#/components/schemas/InputSequenceResponse"
            - type: "null"
        curve:
          type: [array, "null"]
          minItems: 16
          maxItems: 16
          description: "The transfer curve: 16 buckets over the raw magnitude, each the integer mean applied permille or `null` when no sample fell in it."
          items: { type: [integer, "null"], minimum: 0, maximum: 1000 }
    InputSequenceDevice:
      type: object
      required: [id, kind, controls]
      properties:
        id: { type: string, pattern: '^[a-z][a-z0-9_]{0,31}$' }
        kind: { $ref: "#/components/schemas/InputSequenceDeviceKind" }
        controls: { type: integer, minimum: 1, maximum: 64, description: The number of controls the recording declares for the device. }
    InputSequenceEntry:
      type: object
      required: [path, state, recording, devices, events, applied, durationMs, activity, controls, controlsOmitted]
      description: "One recording judged. For `empty` and `invalid` the lists are empty and the numbers 0 (`docs/input-sequence.md` 5.2). `path` and the labels are untrusted text."
      properties:
        path: { type: string, maxLength: 1024 }
        state: { $ref: "#/components/schemas/InputSequenceState" }
        recording:
          type: [object, "null"]
          required: [name, profile]
          description: "`null` for an `invalid` recording."
          properties:
            name: { type: [string, "null"], maxLength: 120 }
            profile: { type: [string, "null"], maxLength: 120 }
        devices:
          type: array
          maxItems: 8
          items: { $ref: "#/components/schemas/InputSequenceDevice" }
        events: { type: integer, minimum: 0, maximum: 500000 }
        applied: { type: integer, minimum: 0, maximum: 500000 }
        durationMs: { type: integer, minimum: 0 }
        activity:
          type: array
          maxItems: 48
          description: "48 counts of the rows of `events` per slot of the span, or `[]`."
          items: { type: integer, minimum: 0 }
        controls:
          type: array
          maxItems: 8
          items: { $ref: "#/components/schemas/InputSequenceControl" }
        controlsOmitted: { type: integer, minimum: 0 }
    InputSequenceSummary:
      type: object
      required: [sequencesTotal, sequencesAnalyzed, thresholds, sequences]
      description: "The document `input_sequence.summary/1` (the schema name is not a member). Semantics: `docs/input-sequence.md` 5.2. `thresholds` is `null` until B11."
      properties:
        sequencesTotal: { type: integer, minimum: 1 }
        sequencesAnalyzed: { type: integer, minimum: 1, maximum: 6 }
        thresholds:
          oneOf:
            - $ref: "#/components/schemas/InputSequenceThresholds"
            - type: "null"
        sequences:
          type: array
          minItems: 1
          maxItems: 6
          items: { $ref: "#/components/schemas/InputSequenceEntry" }
    InputSequenceResult:
      type: object
      required: [runId, moduleId, moduleVersion, schema, document]
      properties:
        runId: { $ref: "#/components/schemas/Id" }
        moduleId: { $ref: "#/components/schemas/ModuleId" }
        moduleVersion: { $ref: "#/components/schemas/SemVer" }
        schema: { type: string, const: "input_sequence.summary/1" }
        document: { $ref: "#/components/schemas/InputSequenceSummary" }
```

```yaml
# merge:finding-param-schemas (components.schemas, after FindingParamNotChecked and FindingParamLimitedBy)
    FindingParamSequenceProblem:
      type: string
      enum: [syntax, encoding, too_large, too_deep, too_many_items, too_long, duplicate_key, unknown_member, missing_member, wrong_type, invalid_value, duplicate_name, invalid_reference, time_order, unsupported_version, unreadable, more_problems]
      description: "`params.sequenceProblem` of `input_sequence.sequence_invalid`: why the recording is not valid (`docs/input-sequence.md`, 3.8). `more_problems` says that the recording has more problems than the 20 reported; `unreadable` says that the file was skipped by the ingestion or could not be read. Response-only enum."
    FindingParamSequencePointer:
      type: string
      maxLength: 128
      description: "`params.sequencePointer` of `input_sequence.sequence_invalid`: an RFC 6901 pointer to the wrong member of the recording, or to the member that should exist; `\"\"` for the whole document. An invented member name is cut."
      examples: ["/events/12"]
    FindingParamMaxSequences:
      type: integer
      minimum: 1
      description: "`params.maxSequences` of `input_sequence.sequences_not_analyzed`: how many recordings a run judges (6)."
      examples: [6]
    FindingParamSequencesTotal:
      type: integer
      minimum: 7
      description: "`params.sequencesTotal` of `input_sequence.sequences_not_analyzed`: how many recordings the input has, more than `maxSequences`."
      examples: [9]
    FindingParamDeviceId:
      type: string
      pattern: '^[a-z][a-z0-9_]{0,31}$'
      description: "`params.deviceId` of the rule findings of `input_sequence`: the id of the device in the recording. Data, shown as it is."
      examples: [pad]
    FindingParamControlName:
      type: string
      pattern: '^[a-z][a-z0-9_]{0,31}$'
      description: "`params.controlName` of the rule findings of `input_sequence`: the name of the control. Data, shown as it is."
      examples: [left_x]
    FindingParamStickName:
      type: string
      pattern: '^[a-z][a-z0-9_]{0,31}$'
      description: "`params.stickName` of `input_sequence.axes_dead_zone_mismatch` and `input_sequence.axes_range_mismatch`: the name of the stick that two axes declare. Data, shown as it is."
      examples: [left]
    FindingParamDeadZonePermille:
      type: integer
      minimum: 0
      maximum: 1000
      description: "`params.deadZonePermille` of `input_sequence.dead_zone_large`: the dead zone that the recording proved, in permille of full scale (a lower bound, `docs/input-sequence.md` 4.4)."
      examples: [200]
    FindingParamMaxDeadZonePermille:
      type: integer
      minimum: 1
      maximum: 1000
      description: "`params.maxDeadZonePermille` of `input_sequence.dead_zone_large`: the limit in force (`shipcheck.input-sequence.max-dead-zone-permille`, 150 by default)."
      examples: [150]
    FindingParamLeakPermille:
      type: integer
      minimum: 0
      maximum: 1000
      description: "`params.leakPermille` of `input_sequence.dead_zone_small`: the largest resting input, in permille, that the game turned into movement."
      examples: [40]
    FindingParamRestNoisePermille:
      type: integer
      minimum: 1
      maximum: 1000
      description: "`params.restNoisePermille` of `input_sequence.dead_zone_small`: the resting noise limit in force (50 by default)."
      examples: [50]
    FindingParamReachPositivePermille:
      type: integer
      minimum: 0
      maximum: 1000
      description: "`params.reachPositivePermille` of `input_sequence.axis_asymmetric`: how far the control went in the positive direction, in permille of full scale."
      examples: [1000]
    FindingParamReachNegativePermille:
      type: integer
      minimum: 0
      maximum: 1000
      description: "`params.reachNegativePermille` of `input_sequence.axis_asymmetric`: how far the control went in the negative direction, in permille of full scale."
      examples: [780]
    FindingParamMaxAsymmetryPermille:
      type: integer
      minimum: 1
      maximum: 1000
      description: "`params.maxAsymmetryPermille` of `input_sequence.axis_asymmetric`: the limit in force of the difference between the two reaches (100 by default)."
      examples: [100]
    FindingParamXReachPermille:
      type: integer
      minimum: 0
      maximum: 1000
      description: "`params.xReachPermille` of `input_sequence.axes_range_mismatch`: how far the X axis of the stick went (the larger of its two directions)."
      examples: [1000]
    FindingParamYReachPermille:
      type: integer
      minimum: 0
      maximum: 1000
      description: "`params.yReachPermille` of `input_sequence.axes_range_mismatch`: how far the Y axis of the stick went (the larger of its two directions)."
      examples: [800]
    FindingParamMaxAxisGapPermille:
      type: integer
      minimum: 1
      maximum: 1000
      description: "`params.maxAxisGapPermille` of `input_sequence.axes_range_mismatch`: the limit in force of the difference between the reach of the two axes (150 by default)."
      examples: [150]
    FindingParamXDeadZonePermille:
      type: integer
      minimum: 0
      maximum: 1000
      description: "`params.xDeadZonePermille` of `input_sequence.axes_dead_zone_mismatch`: the dead zone of the X axis, in permille."
      examples: [100]
    FindingParamYDeadZonePermille:
      type: integer
      minimum: 0
      maximum: 1000
      description: "`params.yDeadZonePermille` of `input_sequence.axes_dead_zone_mismatch`: the dead zone of the Y axis, in permille."
      examples: [200]
    FindingParamMaxDeadZoneGapPermille:
      type: integer
      minimum: 1
      maximum: 1000
      description: "`params.maxDeadZoneGapPermille` of `input_sequence.axes_dead_zone_mismatch`: the limit in force of the difference between the two dead zones (50 by default)."
      examples: [50]
    FindingParamResponseP95Ms:
      type: integer
      minimum: 1
      maximum: 500
      description: "`params.responseP95Ms` of `input_sequence.response_slow`: the 95th percentile (nearest rank) of the game's response time to a press or step, in milliseconds."
      examples: [140]
    FindingParamMaxResponseMs:
      type: integer
      minimum: 1
      maximum: 500
      description: "`params.maxResponseMs` of `input_sequence.response_slow`: the limit in force, in milliseconds (100 by default)."
      examples: [100]
    FindingParamOnsets:
      type: integer
      minimum: 5
      description: "`params.onsets` of `input_sequence.input_ignored`: how many presses or steps were measured."
      examples: [12]
    FindingParamUnansweredOnsets:
      type: integer
      minimum: 1
      description: "`params.unansweredOnsets` of `input_sequence.input_ignored`: how many of them the game did not answer within 500 ms."
      examples: [4]
    FindingParamMaxUnansweredPermille:
      type: integer
      minimum: 1
      maximum: 1000
      description: "`params.maxUnansweredPermille` of `input_sequence.input_ignored`: the share of unanswered presses, in permille, from which the finding is raised (200 by default)."
      examples: [200]
```

## 8. Texts for the merge into `docs/api.md`

- "Endpoints", `POST /projects/{projectId}/runs`: the optional member `moduleIds` and the validation table of section 4; the check order does not change (the member is validated with the body).
- **"Endpoints", `GET /modules` (line ~556 of `docs/api.md`, 0.3):** the sentence "There is no way to enable, disable or choose modules in 0.3: a run uses every module that is `ready`." becomes "Modules cannot be enabled or disabled, but since 0.4 a run may name the modules it is for (`moduleIds` of `POST /projects/{projectId}/runs`); absent, a run uses every module that is `ready`." The example above it gains the third item (`input_sequence`, `version` `0.1.0`, `state` `ready`, `aiReport` `true`, the ten codes in the order of the YAML example), and the sentence after it ("`build_integrity` declares all thirteen codes and `aiReport` is `true`") says that `input_sequence` declares ten and, until B11, `aiReport` is `false` for it.
- **"Decisions", row 38 (`docs/api.md`, "No enable, disable, per-run choice ... in 0.2")** gets "(0.4: a per-run list of modules, `moduleIds`, decision IS-2 of `docs/input-sequence.md`; still no enable or disable)", and the alternative "per-run module list" is removed from it.
- "Error format", the violation tables (the rows are listed in the table of `docs/api.md`: `ParamExpectedType` line 152 and `ParamMaxLength` line 153 and the codes): `validation.invalid_type` `expected` gains `array` (and the `ParamExpectedType` row says "`string`, `boolean`, `object`, `integer` or `array`"); `validation.empty` gains `moduleIds` empty; `validation.too_long` and the `ParamMaxLength` row say "characters, or items for an array" (`moduleIds` at most 32); `validation.invalid_value` gains the items of `moduleIds`.
- "Module results": the document `input_sequence.summary/1` of `docs/input-sequence.md` 5.2, one paragraph with the link to that document (as for Build Integrity).
- "Findings": the catalogue and the params of section 6; the table of "Param naming rules" examples is untouched.
- Changelog row of section 2; `VersionResource.API_VERSION` and the YAML `info.version` become `0.4.0`; the YAML `info.summary` and `info.description` gain "Input Sequence".

## 9. Texts the frontend must provide (F4, and F2 for the form)

| Namespace | Keys | Args |
| --- | --- | --- |
| `values` | `values.sequence_problem.syntax`, `.encoding`, `.too_large`, `.too_deep`, `.too_many_items`, `.too_long`, `.duplicate_key`, `.unknown_member`, `.missing_member`, `.wrong_type`, `.invalid_value`, `.duplicate_name`, `.invalid_reference`, `.time_order`, `.unsupported_version`, `.unreadable`, `.more_problems` | |
| `validation` | the label of `expected` `array` where F2 labels the other four values of `ParamExpectedType` | |
| `findings` | `findings.input_sequence.sequence_invalid.*` | `sequenceProblem` (the label), `sequencePointer` (as it is; **an empty pointer is replaced by a feature key**, `input_sequence.pointer_root`, "the whole recording", the way F3 has `pointer_root` for the manifest, because the API sends `""` for the document as a whole and for `unreadable`) |
| feature | `input_sequence.pointer_root` | none |
| `findings` | `findings.input_sequence.sequence_empty.*` | none |
| `findings` | `findings.input_sequence.sequences_not_analyzed.*` | `maxSequences`, `sequencesTotal` (`number`) |
| `findings` | `findings.input_sequence.dead_zone_large.*` | `deviceId`, `controlName`, `deadZonePermille`, `maxDeadZonePermille` (permille, shown as a percentage by the message) |
| `findings` | `findings.input_sequence.dead_zone_small.*` | `deviceId`, `controlName`, `leakPermille`, `restNoisePermille` |
| `findings` | `findings.input_sequence.axes_dead_zone_mismatch.*` | `deviceId`, `stickName`, `xDeadZonePermille`, `yDeadZonePermille`, `maxDeadZoneGapPermille` |
| `findings` | `findings.input_sequence.axis_asymmetric.*` | `deviceId`, `controlName`, `reachPositivePermille`, `reachNegativePermille`, `maxAsymmetryPermille` |
| `findings` | `findings.input_sequence.axes_range_mismatch.*` | `deviceId`, `stickName`, `xReachPermille`, `yReachPermille`, `maxAxisGapPermille` |
| `findings` | `findings.input_sequence.response_slow.*` | `deviceId`, `controlName`, `responseP95Ms`, `maxResponseMs` (the message says milliseconds) |
| `findings` | `findings.input_sequence.input_ignored.*` | `deviceId`, `controlName`, `onsets`, `unansweredOnsets`, `maxUnansweredPermille` |

`.*` is `.title`, `.description` and an optional `.remediation`. A permille is an integer and the API keeps it so (D5, no floats): a message states the number with its unit ("per thousand"), or F4 adds a formatting helper that shows a percentage; F4 decides.

**I18N-11 (`docs/i18n.md`, `enumLabels` / `enumExempt` of the i18n check configuration).** The new top-level enum schemas need an `enumLabels` entry each, with the prefix F4 chooses: `InputSequenceState` (`ok`, `empty`, `invalid`), `InputSequenceDeviceKind` (`gamepad`, `keyboard`, `mouse`) and `InputSequenceControlType` (`axis`, `trigger`, `button`). `FindingParamSequenceProblem` is a param enum, labelled through `values.sequence_problem.*` and covered by the existing rule. None needs `enumExempt`. The module name `input_sequence` is a feature key. Text from a file (a path, a recording name or profile, a device id, a control name) is shown in a bidi isolate. The AI summary `text`, the preview `instruction` and `systemMessage` and the fact values are data, not messages (as for Build Integrity).

## 10. Consequences and plan

- **B10:** `VersionResource.API_VERSION` becomes `0.4.0`; the registry and the pending set of the contract tests (the three codes declared, the seven pending, the params likewise); `ParamExpectedType` gains `array`; the start-run validation of `moduleIds` and a column of the run row for it (migration), applied by the core's per-run step 3 (`docs/module-interface.md` 0.1.6); the module and its result document. IS-2 is **accepted** (2026-12-15): `NULL` in the column means every module; a named module that does not apply keeps its `skipped` row (section 4). If the owner later withdraws it, section 4, the YAML blocks `startrun`, `startrun-example`, `expected-type` and `param-max-length` and item (2) of `docs/module-interface.md` 0.1.6 are dropped and nothing else changes.
- **B11:** the seven codes leave the pending set, `thresholds` and the statistics stop being `null`, `aiReport` is `true`.
- **The commit that publishes the merged contract is red on purpose** for the frontend checks, as at waves 3 and 4: the generated client check (`api-generate --check`, `API_CONTRACT_VERSION`) and the i18n check I18N-06 stay red until F4 regenerates the client and adds the texts of section 9.
- **`AGENTS.md` task rows** (for the coordinator, who edits that file): B10 also carries the `moduleIds` request member (core per-run step, REST, migration; accepted); **F4** (not F2) carries the choice of modules in the new-run form and the texts of section 9. No lane changes. `docs/manifest.md` 0.1.5 closes its open point (BI-12); the coordinator edits `DECISIONS.md` #40.

## 11. Decisions for the owner

The decisions about the format and the rules (IS-1 to IS-15) are in `docs/input-sequence.md` section 10. Those that belong to the REST contract:

| # | Decision | Alternative |
| --- | --- | --- |
| A1 | Version 0.4.0 (minor), published whole and implemented in two tasks (B10, B11) behind pending sets. | 0.3.1 per task; two small minors. |
| A2 | No new operation: the result and the AI summary reuse the generic operations of 0.3.0 by module id. | A module-specific endpoint (`/runs/{id}/input-sequence`); a paged series endpoint now (IS-11). |
| A3 | **Accepted 2026-12-15.** `moduleIds` is a positive list (the modules to run), validated with the existing violation codes, stored for the worker, **not echoed** in `Run` (the module rows show it). `ParamExpectedType` gains `array`. | A list of modules to leave out; an echo `moduleIds` in `Run`; a new violation code for an unknown module; `422 module.not_found`. |
| A4 | A malformed, `core`, unknown or repeated module id is `400 validation.invalid_value` at the item, as a malformed `moduleId` filter is today. | `404`; silently ignore an unknown id (a client written for a later version would work against an older backend, but a typo would pass). |
| A5 | Twenty-five new params, each with one meaning and the limit in force beside every measured value; no array and no float param. | Fewer params (a limit not in the finding); a `deviceName`/`name` generic param shared with other modules (breaks rule 1). |
| A6 | `deadZonePermille` and the other permille values are integers 0 to 1000; the frontend decides how to show a percentage. | Percent with one decimal (a float, D5); a `Percent` suffix with rounding (loses the exact comparison with the limit). |
