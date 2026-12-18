# UI export format and the UI Contrast module

| | |
| --- | --- |
| Version | **0.1.2** (format version **1**) |
| Status | **approved** (2026-12-18, `DECISIONS.md` Approvals: every decision UC-1 to UC-18 with its recommended answer). B25 (U1, format and parse) implemented sections 1, 2 and the file-level part of 5; B26 (U2 and U3) the arithmetic, the rules and the AI summary. |
| Owner | backend lane (B22) |
| Consumers | backend (the implementing tasks of section 11), the sample exports of the infra lane, the UI Contrast screen of the frontend lane (swatches side by side), the AI summary |
| Module | id `ui_contrast`, version `0.1.0`, `moduleApi` `0.1` (`docs/module-interface.md` 0.1.7) |
| Related | `docs/audio-cues.md` and `docs/performance-budget.md` (the models of this document; their strict reader, discovery, result channel and AI summary are reused, not redefined), `docs/module-interface.md`, `docs/api.md` ("Findings", "Param naming rules", the module result endpoint, the AI report operations), `docs/i18n.md`, `docs/modules.md` (candidate 6), `docs/manifest.md` (3.1, the parse profile), `SECURITY.md` ("Analyzed inputs", "AI"), `DECISIONS.md` #9, #10, #36, #41, #42, #49 |

"Must", "never" and "may" are normative. Only the backend lane edits this file. A change after approval bumps the version, and the coordinator opens follow-up tasks for the consumers.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-18 | First draft: the UI export format (exported UI data, not screenshots) and its discovery, the exact WCAG 2.x contrast arithmetic on integers, the colour-vision simulation (Machado et al. 2009, severity 1.0) and the rule that decides when a pair collapses, the seven finding codes, the result document with simulated colours, the AI summary, the generated sample pair, the decisions for the owner and the proposed delivery. |
| 0.1.1 | 2026-12-18 | Approved; B25 (U1) found and fixed four things, no rule changes. **(1)** 5.2 size: the worst case computed by `UiContrastResultSizeTest` is 54257 bytes (the draft's script took `exportsTotal` at 5000, the test at 2^31 - 1), 1504 values, 7 levels, margin 11279 bytes. **(2)** 5.2 "What each implementing task writes": an `empty` export has nothing to judge, so U1 writes its members of the rules as final values (counts 0, `collapsing` all 0, `worstRatioHundredths` `null`, `screenList` and `items` empty, the omitted counts 0), as for `invalid`; only an `ok` export has them `null` until U2. **(3)** 1.2 `selfCheck`: U1 checks the parse and the model (a constant export read by the reader, its packed colours and size classes); the table `LIN`, the contrast and the simulation are checked by U2 when it implements them. **(4)** Section 7 says that the sandbox test forbids every image API; the scanner did not, so B25 added the group `Images` (`javax.imageio.*`, `java.awt.image.*`, `javax.swing.*`) to `ModuleSandboxTest` and to the "Sandbox" table of `docs/module-interface.md` (0.1.7). |
| 0.1.2 | 2026-12-18 | B26 (U2 and U3) implemented the rules and the AI summary; no rule changes. Confirmed against the code: the `LIN` table and its SHA-256 (also recomputed with 60-digit decimals), the three matrices (the paper's numbers), the sizes and hashes of 8.2 (917 and 1020 bytes), the hand-worked numbers of 8.3 and 8.4 and both complete result documents (the document of 8.4 is the golden file as printed). Clarified: **(1)** 1.2 `selfCheck` now checks everything (the table hash, the ratios of 2100, 447 and 454, the compositing of 8.3 and the rule chain on a constant red text). **(2)** 5.2 size: the worst case that the production path makes (5000 failing components judged at `AAA`, 100 screens) is 53753 bytes and 1504 values, 7 levels, under the 54257 bytes of the widest synthetic document, which the test still checks. **(3)** 6, fact `input`: `collapsing` is the sum of the `collapsing` counts of the described screens (`screenList`), so it is the exact number of elements that collapse under at least one mode when the export has at most 8 screens; with the `-` for the lowest ratio when no export was judged; the fact `thresholds` is the line `text=450 largeText=300 component=300`; the facts `item1` to `item10` come from the described elements (at most 12 per export), so `omitted` counts the described elements with a finding that the ten facts do not carry. |

## 1. What this is, and where the exports are

A **UI export** is a file written by a game (or by a test harness that opens its screens) that lists, per screen, the text and the UI components that the player must read or find, with the colours they are drawn in and the colour behind them, the size and weight of the text, and a **kind** chosen by the game: `text` (read it), `component` (a button border, an icon, a toggle, a slider: find it) or `exempt` (a disabled control, a logo, decoration). The **UI Contrast module** (`ui_contrast`) reads such exports from the input of a run and reports, per element, where a player would not read or find it: a contrast ratio under the WCAG 2.x minimum, and a pair that passes in normal vision but **collapses** (falls under the minimum) when seen with protanopia, deuteranopia or tritanopia.

It is candidate 6 of `docs/modules.md` ("UI Contrast and Color Blindness Mode Checker"): "red text on a dark background disappears for color-blind players, and nobody tested it". The data is what any engine can export from its UI tree with a small hook (8.7 gives guidance), so the module needs no engine knowledge and works on every engine and on `generic` (`DECISIONS.md` #10). There is no engine adapter and no capability.

**Why exported UI data and not screenshots** (decision UC-1, which the owner may overturn). A screenshot is pixels, and a rule needs to know which pixels are text, which are a button border and what is the background of each: that is OCR and segmentation, which are heuristic, not deterministic across versions and engines, and a wrong guess is a false finding. Decoding the image also means a **new parser surface for untrusted bytes** (PNG and JPEG chunk and Huffman bombs, dimensions of 2^31, ICC profiles, a native codec or `ImageIO`, which the module sandbox of `docs/module-interface.md` is not built to allow), new memory bounds and possibly a dependency, for a result that is weaker than the one a UI tree gives: a UI tree states the element, its declared kind and the exact colours. Exported data is the same kind of input as the three modules before it (a strict JSON document of identifiers, integers and short strings), so every defence of `SafeJson` is reused. Screenshots stay possible as a later, separate decision (UC-1, 4.9): the best use is not to find elements but to **sample the real background colour** behind an element that the export names, which an owner can approve once there is a need.

**What it does not do.**

- It does not execute, load or modify anything of the input, does not run the game and does not take screenshots (`DECISIONS.md` #49). It reads strings and integers.
- It does not decode any image, run OCR, find text, measure fonts or check layout. It judges the numbers **the export says** for the elements **the export lists**.
- It does not guess what is text, what is a component or what is exempt. **The kind is declared by the game**, element by element (2.6). There is no list of "important" elements, no name matching and no model deciding it (UC-3). An `exempt` element is counted and never judged.
- It does not authenticate an export. A producer that declares everything `exempt`, or exports colours that are not the ones drawn, passes the module. Findings say "the export shows"; the module is a tool for the developer who wants to find gaps, not a certificate (as `docs/performance-budget.md` 1 says of captures).
- It does not judge colour **alone** as a carrier of meaning (WCAG 1.4.1: a red and a green bar that differ only in hue), because the module cannot know which elements carry meaning by colour. The collapse rule (4.5) is the part of that question that a number can answer.
- It does not compare exports with each other and keeps no history. Two themes are two exports in one run.
- It does not need AI. Every finding, severity and number is a rule.

### 1.1 Where the exports are

An export is a file **inside the input** (the folder, or the zip) whose **last path segment ends with `.ui-contrast.json`** and has a non-empty stem (`menus.ui-contrast.json`; `.ui-contrast.json` alone is not a candidate). The match is case-sensitive. A path with a segment `__MACOSX`, or whose last segment starts with `._`, is not a candidate. An export may be at **any depth**; no wrapper-folder rule applies.

**Discovery (rule UC1)** is exactly rule AC1 of `docs/audio-cues.md` 1.1 (which is rule PB1 of `docs/performance-budget.md` 1.1) with the suffix changed and the limit changed to **four**: the candidates are the entries of `InputFiles.entries()` and of `InputFiles.skippedEntries()` that match the name rule (a skipped entry's name is normalised as `docs/manifest.md` 2 does, a name that could not be a `location.path` matches nothing, two spellings of one path count once), the scan is linear in the number of entries, and:

| Candidates | Result |
| --- | --- |
| none | The module does not apply (1.2). The row is `skipped`, nothing is emitted, there is no result document. |
| one to four | Each is read and judged (sections 2 to 4), in the ordinal order of the path. |
| more than four | The first four are judged; one finding `ui_contrast.exports_not_analyzed` (`medium`) says how many there were (`maxExports` 4, `exportsTotal`). |
| a candidate that is only a skipped entry | `ui_contrast.export_invalid` with `exportProblem` `unreadable` and `exportPointer` `""` (state `invalid`). It counts among the four. |
| an inventory candidate whose **read fails** | The same finding (`unreadable`): an `IOException`, a size that differs from the inventory's, or any exception except the cancellation of the run. Only that export is lost; the others are judged and the result document is written. |

Four exports per run (one per theme or palette: default, high contrast, a colour-blind palette, a light mode) keep the result document inside the 64 KiB of the result channel (5.2) and the work inside the module's time budget.

**Relation to other modules.** None (`docs/module-interface.md`, M6): `build_integrity` sees an export as an ordinary file, and an export is never a manifest candidate. An export, a log of `audio_cues`, a capture of `performance_budget` and a recording of `input_sequence` may be in the same input; each module finds its own files.

### 1.2 When the module runs

`appliesTo` is true when the input is a `folder` or a `zip` and **at least one candidate exists**. Otherwise the row is `skipped` and nothing is emitted: a run on a build with no UI export gets no UI Contrast finding at all. The optional `moduleIds` member of the run request (REST 0.4.0) already lets a user run `["ui_contrast"]` alone. **No change to that member or to any existing contract is needed** (section 10, UC-13). A module that is named and finds no export keeps its `skipped` row, as IS-2 settled.

`selfCheck` (start-up) builds the 256-entry table of 3.1 and compares its hash with the constant of 3.1, parses a constant two-element export with `SafeJson`, computes the contrast of a black and white pair and of one simulated pair, and compares the results with constants; a failure makes the module `unavailable`, explained in the local log. It reads nothing outside the program. U1 (B25) checked the parse and the model (the constant export is read by the reader and its packed colours, counts and size classes are compared); U2 (B26) added the table hash, the contrast of three constant pairs, the compositing of 8.3 and the rule chain on a constant red text of 18 px (ratio 525, a protanopia collapse at 328 and nothing else).

## 2. The export format

### 2.1 The JSON profile

An export is one JSON document, [RFC 8259](https://www.rfc-editor.org/rfc/rfc8259), read with **the strict profile of `docs/manifest.md` 3.1, unchanged**, and with the reader that `docs/audio-cues.md` 2.1, `docs/performance-budget.md` 2.1 and `docs/input-sequence.md` 3.1 and 3.8 use (`SafeJson` of `io.shipcheck.backend.module.parse`): UTF-8 decoded by a decoder that reports what it cannot decode (one leading byte order mark skipped; UTF-16/UTF-32 marks, NUL bytes, invalid sequences and escaped lone surrogates are `encoding`), exactly JSON syntax (`syntax`, with `location.line`; an empty document is `syntax` on line 1; a top-level value that is not an object is `wrong_type`), 1-based line numbers, duplicate member names refused at every level (`duplicate_key`), strings counted in code points (more than 1024 is `too_long`; a control character is `invalid_value`) and numbers delivered as **text**, never converted before they are checked. No second parser exists, and **no number of the format has a fraction**.

**Every number of an export is an integer**, with the grammar of `docs/audio-cues.md` 2.1 (checked on the text, then converted exactly): a non-negative integer written as digits, no sign, fraction, exponent or leading zero, at most 16 characters, at most 2^53 - 1. A negative number, `1.0` and `1e3` are `invalid_value`; a non-number where a number is expected is `wrong_type`. Inside an `x-` member a number is skipped unread (up to 1000 characters; longer is `too_long`).

### 2.2 Top level

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `format` | string | yes | Exactly `shipcheck.ui-contrast`. Else `invalid_value` (missing: `missing_member`). |
| `formatVersion` | integer | yes | Exactly `1`. Another non-negative integer is `unsupported_version`; a non-integer is `wrong_type`; missing is `missing_member`. |
| `export` | object | no | Labels, 2.3. |
| `screens` | array of objects | yes | The screens, 2.5. 1 to 100 (`invalid_value` if empty, `too_many_items` over 100). |
| `x-...` | any | no | Ignored at every level of an object, for a producer's own notes. It still counts for the limits and for the duplicate-name rule. |

Any other member is `unknown_member`. **`format` and `formatVersion` are checked first**, as in the other modules: a wrong or missing one is that one finding and the read ends.

### 2.3 `export` (all members optional)

| Member | Type | Rule |
| --- | --- | --- |
| `name` | string | 1 to 120 code points. A label for the UI ("Dark theme"). |
| `engine` | string | 1 to 120 code points. Free text. No rule uses it. |
| `build` | string | 1 to 120 code points. Free text. No rule uses it; the UI shows it. |

All three are plain, untrusted text. A string outside the length is `invalid_value`; any other member is `unknown_member`.

### 2.4 Identifiers

A **screen id** and an **element id** are strings matching `^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$` (up to 64 ASCII characters: a scene path such as `Menu/Panel/PlayButton` fits). Screen ids are unique in `screens` and element ids are unique **inside their screen** (`duplicate_name`, pointer of the second one; any other string is `invalid_value`). The ids are only compared and shown: nothing in an export is used as a path.

### 2.5 Screens

Each element of `screens` is an object:

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `id` | string | yes | The screen id, 2.4. |
| `elements` | array of objects | yes | The elements, 2.6. May be empty. The **whole export has at most 5000 elements** (`too_many_items`, pointer of the `elements` array of the screen in which the total passes 5000). |

Any other member is `unknown_member`. A screen is one **state of the UI that the producer chose to export** (a menu, the HUD in combat, a dialog, a hover state): the module attaches no meaning to the id. A state that changes colours (hover, pressed, focus) is exported as another screen or as another element id.

### 2.6 Elements

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `id` | string | yes | The element id, 2.4. |
| `kind` | string | yes | `text`, `component` or `exempt` (else `invalid_value`). **There is no default**, so the producer states it for every element and the module never guesses (UC-3). |
| `fg` | string | yes for `text` and `component` | The colour the element is drawn in, 2.7. Optional for `exempt`. |
| `bg` | string | yes for `text` and `component` | The colour **immediately behind** the element, 2.7: for text the colour of what the glyphs sit on, for a component the colour adjacent to its boundary or icon. Optional for `exempt`. |
| `sizePx` | integer | yes for `text` | 1 to 1000. The size of the text as it is shown, in CSS pixels at 96 dpi at the **reference resolution the producer chose** (a font of 14 pt is 18.67 px, rounded by the producer to 19; one of 18 pt is 24). Allowed for `exempt`; for a `component` it is `invalid_value` (a size on a component would be read by nothing). |
| `weight` | integer | no | 1 to 1000, default 400. The font weight (CSS scale; 700 is bold). Same rule as `sizePx` for `component`. |

Any other member is `unknown_member`. **Kind and members agree:** a `text` element needs `fg`, `bg` and `sizePx`; a `component` element needs `fg` and `bg` and has neither `sizePx` nor `weight`; an `exempt` element may have any of them, validated by the same grammar when present and never judged. A missing required member is `missing_member`, so a producer cannot forget a colour and be judged on a default.

### 2.7 Colours

`fg` and `bg` are strings matching `^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$`: `#rrggbb` or `#rrggbbaa`, **sRGB**, 8 bits per channel, the alpha last. Upper and lower case are the same colour. Any other string (`#fff`, `red`, `rgb(255,0,0)`, `#ff00001`) is `invalid_value`; a non-string is `wrong_type`. The producer exports the **resolved** colour that reaches the screen (after the style, the theme and the element's own opacity), not a name or a reference.

- **`bg` must be opaque** (six digits, or alpha `ff`); any other alpha is `invalid_value` (pointer: the member). The module cannot know what lies beneath a translucent background, so the producer flattens it (UC-2).
- **`fg` may have alpha.** It is composited over `bg` before any rule (4.2), so a translucent text is judged on the colour it actually shows.
- **A background that is not one colour** (a gradient, an image, a 3D scene behind a HUD) is not described by this format: the producer exports **one element per sample** that matters (the lightest and the darkest background behind the text), with distinct ids, and each is judged (UC-16). A single `bg` is therefore always an exact statement, not an average.

### 2.8 Normalisation and limits

Done once, when the document is read; the rules see integers only (D5):

| What | Rule |
| --- | --- |
| Colour | Each of `fg` and `bg` becomes three integers 0 to 255 and, for `fg`, an alpha 0 to 255 (255 when it has six digits). Nothing is stored as text. |
| Size class | A `text` element is **large** when `sizePx >= 24`, or when `weight >= 700` and `sizePx >= 19`; otherwise **normal**. 24 px is 18 pt and 19 px is the smallest whole size that reaches 14 pt (18.67 px), the two definitions of WCAG 2.x "large scale" text (constants of the module version, 4.7). |
| Weight | `weight` absent is 400. |

Constants of the module version for the parser (never dependent on memory, disk or time). A violation is `export_invalid` with the `exportProblem` shown; a limit is a refusal, not a truncation.

| Limit | Value | `exportProblem` |
| --- | --- | --- |
| File size | **8 MiB** (8388608 bytes), as the manifest and the other formats. Checked from the inventory's `sizeBytes` before reading and again on the bytes read. | `too_large` |
| Nesting depth | 6 (the top-level object is 1, `screens` 2, a screen object 3, `elements` 4, an element object 5, an `x-` value inside an element 6) | `too_deep` |
| Screens, elements per export | 100, 5000 | `too_many_items` |
| Any string, any member name | 1024 code points (an id is at most 64, a label 120, a colour 9) | `too_long` |
| Reported content-level violations | 20, then one more finding `more_problems` (pointer `""`) and the read ends | `more_problems` |

**The element cap is reachable and the file cap is the fallback.** An element takes about 70 bytes (`{"id":"e1234","kind":"text","fg":"#777777","bg":"#ffffff","sizePx":16},`), so 5000 elements are about 0.35 MB: a compact export reaches the **element cap** long before the 8 MiB, and an export padded with `x-` notes reaches the 8 MiB first (`too_large`).

**Memory.** As `docs/audio-cues.md` 2.8, measured against what `SafeJson` does: the peak is about 5N bytes for the largest file (40 MiB); an element is held as primitives (two colours of 4 bytes, a size, a weight, a kind) and its two ids, at most 5000 of them, well under 1 MB; no tree is ever built, the decoded text is released before the next file is opened, and a file is read, judged and released before the next one is opened. The memory test of the implementing task is sized from this arithmetic (a child JVM with a capped heap and a control run with a smaller one that must fail). **Time:** linear; each element costs four luminance computations and three matrix products (4.5), a constant; the module checks cancellation before each file and every 8192 tokens, and never reads a clock.

### 2.9 How a document is read, and how it fails

Steps 1 to 7 of `docs/input-sequence.md` 3.8, as `docs/audio-cues.md` 2.9 applies them, with these changes only: the file is read with `InputFiles.readUpTo(entry, 8 MiB + 1)`; a failed read is `unreadable` with pointer `""`; token-level errors end the read at the first one; `format` and `formatVersion` are checked before the content (a version 2 export with 5001 elements is one `unsupported_version`, never `too_many_items`); content-level errors (`unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `too_many_items`) are collected in one reading in document order, up to 20 and then `more_problems`; the pointer is an RFC 6901 pointer cut at 128 characters; with any finding the export is **not used** (state `invalid`, no rule runs, because a partly wrong export would give confident but wrong results); the stored order of the findings of one file is by `location.line`, then by their params as sorted JSON. There are no cross-references in this format, so there is one reading and not two.

## 3. The arithmetic

Everything of this section is **integer arithmetic in 64 bits**, so that the same bytes give the same numbers on every machine (D1, D5). No `double` takes part in a decision.

### 3.1 From a colour to a luminance

WCAG 2.x defines the **relative luminance** of an sRGB colour (WCAG 2.2, "relative luminance"; the sRGB transfer function of IEC 61966-2-1):

```text
x   = channel / 255
lin = x / 12.92                        when x <= 0.04045
lin = ((x + 0.055) / 1.055) ^ 2.4      otherwise
L   = 0.2126 * lin(R) + 0.7152 * lin(G) + 0.0722 * lin(B)
```

WCAG 2.0 printed the threshold as 0.03928. For 8-bit channels the two thresholds give the **same** result: 10/255 = 0.039216 is under both and 11/255 = 0.043137 is over both, so no channel value lies between them.

**The table.** `lin` has only 256 inputs, so it is a **constant table of 256 integers**, in units of 10^-10, rounded half up: `LIN[c] = floor(10^10 * lin(c / 255) + 1/2)`. `LIN[0]` is 0 and `LIN[255]` is 10000000000. The implementation may embed the 256 constants or build them with `StrictMath.pow` (fdlibm, identical on every platform; a double has 16 digits and the table keeps 10, so the rounding is the same unless a value lies within 10^-16 of a half unit, which a test excludes); a test asserts that the table equals the pinned one: its listing is the 256 lines `c,LIN[c]` (decimal, one LF after each line, 3605 bytes) and its **SHA-256 is `10930e8533b73e150e35b956cc0909d66ef30b3b41a95a7abd67b80b830b99b2`** (computed for this draft with 60-digit decimal arithmetic and confirmed against the same formula in double precision, which agrees on all 256 values). The values that the examples of section 8 use:

| c | 0 | 32 | 64 | 118 | 119 | 148 | 149 | 210 | 224 | 255 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| hex | `00` | `20` | `40` | `76` | `77` | `94` | `95` | `d2` | `e0` | `ff` |
| `LIN[c]` | 0 | 144438436 | 512694584 | 1811642442 | 1844749945 | 2961382708 | 3005437944 | 6444796820 | 7454042095 | 10000000000 |

**Luminance.** The coefficients are the integers 2126, 7152 and 722 (they sum to 10000), so `L = 2126 * LIN[R] + 7152 * LIN[G] + 722 * LIN[B]` is an integer in units of 10^-14: white is 10^14 and black is 0. The largest intermediate value is about 10^14, far inside 64 bits.

### 3.2 From two luminances to a ratio

The WCAG contrast ratio of two colours is `(L1 + 0.05) / (L2 + 0.05)` with `L1` the lighter. In integers, with `0.05` being `5 * 10^12` units:

```text
N = Lmax + 5000000000000        D = Lmin + 5000000000000
ratioHundredths = floor(100 * N / D)          (Math.floorDiv; 100 * N is at most 1.05 * 10^16)
```

`ratioHundredths` is the ratio times 100, **rounded down and never up** (WCAG: 4.499 does not pass 4.5, so the figure is truncated, not rounded). It runs from 100 (equal luminances) to 2100 (black and white: `N = 105 * 10^12`, `D = 5 * 10^12`, `100 * N / D = 2100` exactly). **A requirement `R` (in hundredths) is met when `100 * N >= R * D`**, which is the same as `ratioHundredths >= R`: no comparison ever uses a float.

### 3.3 The requirements, and the property

| Level in force | Normal text | Large text | Non-text component |
| --- | --- | --- | --- |
| `AA` (default) | 450 (4.5:1) | 300 (3:1) | 300 (3:1) |
| `AAA` | 700 (7:1) | 450 (4.5:1) | 300 (3:1) |

The three columns are WCAG 2.x 1.4.3 (AA), 1.4.6 (AAA) and 1.4.11 (non-text contrast, AA only: WCAG has no AAA level for it, so a component keeps 3:1 in both rows). One backend property (`shipcheck.ui-contrast.level`, read like `shipcheck.audio-cues.*`: a system property or `application.properties`, not an environment variable; tests set them) selects the row: `AA` or `AAA`, default `AA`; any other value stops the start with an error that names the property. It is a **quality bar** of `docs/module-interface.md` D7 (0.1.6): the value in force is in every contrast finding (`requiredHundredths`) and in the result document's `thresholds`. The **definitions** of the rules and the constants of 4.7 are not properties.

## 4. The rules

The module reads names, sizes and exports. It runs on the `analyze` of `docs/module-interface.md`: deterministic, no randomness, no environment, no network, no AI, no clock. The same input bytes, module version and configuration give the same findings in the same canonical order (D1). Text is compared as code points (D4).

### 4.1 Steps

| Rule | Step | Emits |
| --- | --- | --- |
| UC1 | Find the candidates (1.1) and keep the first four. | `exports_not_analyzed` |
| UC2 | Read and validate each (section 2). An export with a problem ends here. | `export_invalid` |
| UC3 | Normalise (2.8), composite the translucent text colours (4.2), classify the elements, note an export with no judged element. | `export_empty` |
| UC4 | Contrast of every `text` and `component` element against its requirement (4.3, 4.4). | `text_contrast_low`, `component_contrast_low` |
| UC5 | Colour-vision collapse of the elements that passed UC4 (4.5). | `cvd_collapse` |
| UC6 | Keep at most 200 element findings per export (4.6). | `findings_truncated` |
| UC7 | Write the result document (5.2). | |

UC4 and UC5 run once per export that is `ok`, on its own elements. An export with no judged element is `empty` and gets UC3's finding only.

### 4.2 Translucent text

When `fg` has an alpha `a` below 255, each channel `f` of it is replaced by the channel of the colour that shows over the opaque background `b`, composited **in the encoded sRGB values**, as CSS and the WCAG checkers do:

```text
c = floor((a * f + (255 - a) * b + 127) / 255)
```

That is a round to the nearest integer; there is no tie, because 255 is odd. Everything after this works with the composited, opaque colour. Alpha 255 changes nothing. (Compositing in linear light would be physically more exact; the choice is the convention of the standard, 4.9.)

### 4.3 Text contrast (UC4)

For each `text` element: take the size class (2.8), the requirement `R` of the level in force (3.3), the composited `fg` and the `bg`, and compute `ratioHundredths` (3.2).

**`ui_contrast.text_contrast_low`**, one per element, when `100 * N < R * D`: `high` when `ratioHundredths < 300` (below 3:1, under even the lowest bar of any text), `medium` otherwise. It reports `screenId`, `elementId`, `ratioHundredths`, `requiredHundredths` and `sizeClass`. Large text that passes at 3:1 is **not** a finding at level `AA` even though the same colours would fail as normal text: the size class is what the game declared with its numbers.

### 4.4 Component contrast (UC4)

For each `component` element: the requirement is always 300 (3.3), the pair is the composited `fg` and the `bg`.

**`ui_contrast.component_contrast_low`** (`high`), one per element, when `100 * N < 300 * D`: it reports `screenId`, `elementId`, `ratioHundredths` and `requiredHundredths`. Every failure of a component is under 3:1 and is therefore always `high`. The module judges the boundary or glyph colour the game declares, not whether the component has a boundary at all (4.9).

### 4.5 Colour-vision collapse (UC5)

WCAG has no rule for colour vision. This rule asks a question that a number can answer: **a pair that is readable in normal vision, is it still readable with each kind of dichromacy?** A pair that already fails UC4 is not evaluated (it has its finding; a second finding would only repeat it).

**The model.** Machado, Oliveira and Fernandes, "A Physiologically-based Model for Simulation of Color Vision Deficiency", IEEE Transactions on Visualization and Computer Graphics 15(6), 2009, Table 1, **severity 1.0** (complete absence of the L cones, the M cones or the S cones), applied to **linear** RGB. The matrices, as printed in the paper, and as integers in millionths (the integer is the printed number times 10^6; the module uses the integers):

| Mode (`visionMode`) | Row 1 (R') | Row 2 (G') | Row 3 (B') | Row sums |
| --- | --- | --- | --- | --- |
| `protanopia` | 0.152286, 1.052583, -0.204868 | 0.114503, 0.786281, 0.099216 | -0.003882, -0.048116, 1.051998 | 1.000001, 1.000000, 1.000000 |
| `deuteranopia` | 0.367322, 0.860646, -0.227968 | 0.280085, 0.672501, 0.047413 | -0.011820, 0.042940, 0.968881 | 1.000000, 0.999999, 1.000001 |
| `tritanopia` | 1.255528, -0.076749, -0.178779 | -0.078411, 0.930809, 0.147602 | 0.004733, 0.691367, 0.303900 | 1.000000, 1.000000, 1.000000 |

(As integers, `protanopia` is `[152286, 1052583, -204868]`, `[114503, 786281, 99216]`, `[-3882, -48116, 1051998]`, and likewise the other two.) The implementing task checks every entry against the paper before the tests pin them; the owner can ask for another source (UC-5). Rows that sum to 1 leave greys grey; the paper's rounding leaves 1e-6 of drift, which the margin of the collapse rule below absorbs.

**The computation**, for a colour with linear channels `v` (the three `LIN` values, 10^-10 units):

```text
s_i = clamp( floorDiv( M[i][0]*v0 + M[i][1]*v1 + M[i][2]*v2 + 500000 , 1000000 ), 0, 10^10 )
```

The products are in units of 10^-16 and each is at most 1.26 * 10^16, so the sum of three is under 4 * 10^16; the division by 10^6 and the `500000` (round half up) bring it back to 10^-10 units; the clamp keeps a channel inside the gamut (the model can produce a value under 0 or over 1). The simulated luminance is `L` of 3.1 computed from `s`, and the **simulated ratio** `simulatedRatioHundredths` is 3.2 on the two simulated luminances, for the **composited** `fg` and for the `bg`. For the **swatches of the UI**, a simulated channel becomes an 8-bit value by taking the table entry **nearest** to `s_i` (ties to the smaller index); this affects the picture only, never a decision.

**Collapse.** An element that passed UC4, with requirement `R`, **collapses under a mode** when

```text
simulatedRatioHundredths + 2 <= R          (that is: the simulated ratio is more than 0.01 under R)
```

**`ui_contrast.cvd_collapse`**, one per element and mode, reports `screenId`, `elementId`, `visionMode`, `ratioHundredths` (normal vision), `simulatedRatioHundredths` and `requiredHundredths`. Severity: `high` when `simulatedRatioHundredths < 200` (under 2:1, the pair nearly disappears), `medium` otherwise. An element can collapse under two modes (protanopia and deuteranopia are close), which is two findings that name different modes.

The margin of 0.01 (the `+ 2`: the ratio is a floor to hundredths, so `<= R - 2` means the true ratio is under `R - 0.01`) exists so that the 1e-6 drift of the published matrices on a grey pair, which can lower a floor by one hundredth, never makes a finding by itself. It is a constant of the module version (4.7).

### 4.6 Bounded findings (UC6)

An export can have thousands of failing elements, and the results screen and the database are not made for that. At most **200 element findings per export** are emitted: when there are more, they are chosen by severity (`high` first), then by code (`text_contrast_low`, `component_contrast_low`, `cvd_collapse`), then by the order of the document (and `visionMode` in the order protanopia, deuteranopia, tritanopia), and **one finding `ui_contrast.findings_truncated`** (`medium`, `location.path` the export) says `maxFindings` 200 and `findingsTotal` (how many there would have been). The counts of the result document (5.2) are complete either way.

### 4.7 Constants

A **constant** is how a quantity is measured or how much is enough; it is part of the module version, and a change of it is a change of the rules and bumps the module's minor version (D7).

| Constant | Value |
| --- | --- |
| Arithmetic | 3.1 and 3.2: the table `LIN`, the coefficients 2126, 7152, 722, `0.05` as `5 * 10^12`, ratio floored to hundredths |
| Large text | `sizePx >= 24`, or `weight >= 700` and `sizePx >= 19` |
| Requirements | 3.3 (the level is a property; the requirements of a level are constants) |
| Compositing | 4.2, in encoded sRGB, round to nearest |
| Colour-vision model | Machado 2009 severity 1.0, the nine integers of each mode (4.5), applied to linear RGB, clamped |
| Collapse | `simulatedRatioHundredths + 2 <= R`; severity `high` under 200 |
| Failing severity | `text_contrast_low` `high` under 300, `component_contrast_low` always `high` |
| Exports judged, findings per export | 4, 200 |
| Described elements and screens per export in the result | 12, 8 |

### 4.8 Bounded work, and properties

- One pass over the elements; each costs four luminances and three simulations of two colours (a matrix product of nine integer multiplications each): a few hundred integer operations. **At most about 2.5 million operations per export at the cap of 5000 elements**, whatever the colours are, so a hostile export cannot be quadratic. There is no lookup, no sort of the input and no regular expression over file text (the identifier and the colour grammar are matched by a hand-written scanner or by a pattern with no nesting, on strings of at most 64 and 9 characters).
- An **aggregate limit** that stopped the ingestion marks the input incomplete and the core skips every module but `core` (`core.files_limit_exceeded`, `core.bytes_limit_exceeded`). A per-entry skip is `unreadable` (1.1). A zip's wrapper folder changes only the prefix of paths.
- The module calls `cancellation().throwIfCancelled()` before each file and at least every 1000 elements. Nothing depends on the clock; the 300 second budget of the module is a backstop that a legal input does not reach.
- **Determinism (D1).** The same export bytes, module version and `level` give the same findings and result document, byte for byte, whatever the locale, time zone or thread count. No `double` and no `Math.pow` takes part in a decision (the table is fixed, 3.1).

### 4.9 Known limits

Known and **not** fixed in 0.1.0; a finding never claims more than the export shows.

- **The export is the game's claim.** The module cannot know that the colours are the ones on screen, that the element is visible, that a post-process (tone mapping, bloom, a vignette, a colour grading LUT, the player's brightness setting) changes them, or that an element declared `exempt` is not needed. A game that declares everything `exempt` has no findings. Review the declarations, not only the findings.
- **One background colour per element** (2.7): text over a gradient, an image or a moving scene is judged only on the samples the producer exports.
- **sRGB, 8 bits.** Wide-gamut and HDR content is not described; the producer exports what an sRGB display shows.
- **Translucency is composited in encoded values** (4.2), the convention of CSS and of the WCAG checkers; compositing in linear light gives a slightly different colour.
- **Colour vision is a model.** Full dichromacy only (severity 1.0); a person with anomalous trichromacy sees something between normal vision and it, and no simulation is the experience of a person. The collapse rule asks whether the **luminance contrast** of the simulated pair, the WCAG measure, stays above the requirement; it does not measure whether two colours are still told apart by hue. WCAG itself has no colour-vision rule: this one is the module's, not a conformance claim.
- **Large text is a number.** The size class comes from the exported size and weight at the producer's reference resolution; UI scaling, the player's text-size setting and the font's own design (a light font at 24 px) are not judged.
- **Components.** The module judges the declared colour pair of a component; it does not know whether a component needs a boundary, whether a focus ring is present or whether the state change is visible (WCAG 1.4.11 asks for these; the producer exports each state as an element, and the module judges what it is given).
- **No fix is computed.** The module does not say which colour would pass. A later version can add, deterministically, the nearest passing lightness of the foreground (a candidate addition, UC-18), not a model's guess.
- **Screenshots.** Not read (UC-1). A later, separate decision could add the sampling of a real background colour behind an element the export names, with a bounded decoder, its own limits and a review.

## 5. What the module outputs

### 5.1 Findings

The catalogue (severities, params, locations) will be the section "`FindingCode` catalogue (module `ui_contrast`)" of `docs/api.md`, merged by the first implementing task as the next minor of the REST contract (proposed 0.7.0; the coordinator assigns the number if another module merges first, section 11). `location.path` is the export's inventory path (with the wrapper folder of a zip), `location.line` is `null` except for `export_invalid` with `syntax`, the excerpt is always `null`.

| Code | Severity | Params | Rule |
| --- | --- | --- | --- |
| `ui_contrast.export_invalid` | `high` | `exportProblem`, `exportPointer` | UC2 |
| `ui_contrast.export_empty` | `medium` | none | UC3 |
| `ui_contrast.exports_not_analyzed` | `medium` | `maxExports`, `exportsTotal` (`location.path` `null`) | UC1 |
| `ui_contrast.text_contrast_low` | `medium`, `high` | `screenId`, `elementId`, `ratioHundredths`, `requiredHundredths`, `sizeClass` | UC4 |
| `ui_contrast.component_contrast_low` | `high` | `screenId`, `elementId`, `ratioHundredths`, `requiredHundredths` | UC4 |
| `ui_contrast.cvd_collapse` | `medium`, `high` | `screenId`, `elementId`, `visionMode`, `ratioHundredths`, `simulatedRatioHundredths`, `requiredHundredths` | UC5 |
| `ui_contrast.findings_truncated` | `medium` | `maxFindings`, `findingsTotal` | UC6 |

**Param typing and naming** (`docs/api.md`, "Param naming rules"; `docs/module-interface.md` R5, R6). No param ends in `Count`; a unit is in the name (`...Hundredths`: a ratio times 100, an integer); a limit in force is always a param beside the value it limits; no param is an array, a float or a sentence. None of these names exists yet in `docs/api.openapi.yaml`, so none reuses a name with another meaning. Types: `screenId` and `elementId` strings matching 2.4 (data, shown as they are); `exportProblem` an enum of **15 values** (`syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `unsupported_version`, `unreadable`, `more_problems`: the values of `logProblem` without `invalid_reference` and `time_order`, which this format has no use for), declared as its own param because a param name has one meaning and one set of values (R6), so it needs its own `values.export_problem.<value>` texts; `exportPointer` string, at most 128 characters; `sizeClass` an enum `normal`, `large`; `visionMode` an enum `protanopia`, `deuteranopia`, `tritanopia` (`values.vision_mode.<value>`); `ratioHundredths` and `simulatedRatioHundredths` integers 100 to 2100; `requiredHundredths` an integer, one of 300, 450, 700; `maxExports` 1 or more, `exportsTotal` 5 or more, `maxFindings` 1 or more, `findingsTotal` 201 or more. **Two params have one meaning in every code that uses them:** `ratioHundredths` is the ratio in normal vision (the composited colours, floor, 3.2), and `requiredHundredths` is the requirement of the element at the level in force.

No finding carries a sentence; ids are data bounded by the format, never text.

### 5.2 The result document (`ui_contrast.summary/1`)

Findings say what is wrong and nothing about what was fine, and the UI needs numbers and colours to draw. The module writes one small document through the result sink (`docs/module-interface.md` 0.1.4) for every run in which it runs and ends `completed`, also when every export is invalid. It is the `document` member of `GET /runs/{runId}/modules/{moduleId}/result`; the schema name is not a member of it. The **complete document of the broken sample is in 8.4**; shortened, one export with one described element:

```json
{
  "exportsTotal": 1,
  "exportsAnalyzed": 1,
  "thresholds": { "level": "AA", "textHundredths": 450, "largeTextHundredths": 300, "componentHundredths": 300 },
  "exports": [ {
    "path": "screens.ui-contrast.json", "state": "ok",
    "export": { "name": "Menu, HUD and settings", "engine": null, "build": null },
    "screens": 3, "textElements": 6, "componentElements": 3, "exemptElements": 1,
    "failingText": 3, "failingComponent": 1,
    "collapsing": { "protanopia": 2, "deuteranopia": 0, "tritanopia": 0 },
    "worstRatioHundredths": 157,
    "screenList": [ { "id": "hud", "judged": 2, "failing": 0, "collapsing": 2 } ], "screensOmitted": 2,
    "items": [ {
      "screenId": "hud", "id": "danger_label", "kind": "text", "sizeClass": "normal",
      "fg": "#ff0000", "bg": "#000000", "ratioHundredths": 525, "requiredHundredths": 450, "passes": true,
      "simulated": { "protanopia": { "fg": "#6d5f00", "bg": "#000000", "ratioHundredths": 328, "collapses": true },
                     "deuteranopia": { "...": "..." }, "tritanopia": { "...": "..." } }
    } ], "itemsOmitted": 8
  } ]
}
```

| Member | Meaning |
| --- | --- |
| `exportsTotal`, `exportsAnalyzed` | The exports found, and how many were judged (`min(total, 4)`). |
| `thresholds` | The level in force and the three requirements it gives (3.3), as integers (`level` is the one string). |
| `exports` | One entry per judged candidate, in the ordinal order of the path. |
| `path`, `state` | The inventory path (untrusted text, shown as plain text in a bidi isolate); `ok` (read, valid, at least one judged element), `empty` (valid, no judged element), `invalid` (a finding of UC2, or a skipped file). |
| `export` | `{ name, engine, build }`, each a string or `null`; `null` for an `invalid` export. Untrusted text, at most 120 code points each. |
| `screens`, `textElements`, `componentElements`, `exemptElements` | The sizes of the export. |
| `failingText`, `failingComponent` | How many `text` and `component` elements are below their requirement (they have `text_contrast_low` and `component_contrast_low`, also when UC6 dropped the finding). |
| `collapsing` | How many elements collapse under each mode (also when UC6 dropped the finding). |
| `worstRatioHundredths` | The lowest `ratioHundredths` of the judged elements; `null` for `empty` and `invalid`. |
| `screenList` | At most 8 screens: first those with a failing or collapsing element, then the others, each group in the order of the export; each `{ id, judged, failing, collapsing }` (judged elements, failing elements, elements that collapse under at least one mode). `screensOmitted` counts the rest. `[]` for `empty` and `invalid`. |
| `items` | At most 12 **judged** elements: first those with a finding (in this export, also those UC6 dropped), then the others, each group in the order of the export; `itemsOmitted` counts the rest. `[]` for `empty` and `invalid`. Exempt elements are counted, not described. |
| item `screenId`, `id`, `kind`, `sizeClass` | The ids, `text` or `component`, and `normal`, `large` or `null` (a component). |
| item `fg`, `bg` | The **composited** foreground and the background, `#rrggbb`. |
| item `ratioHundredths`, `requiredHundredths`, `passes` | 3.2, 3.3, and whether the requirement is met. |
| item `simulated` | For each mode: the simulated `fg` and `bg` as `#rrggbb` (the nearest table entries of 4.5, for the UI to paint side by side), the simulated `ratioHundredths`, and `collapses` (the rule of 4.5, `false` for an element that did not pass). |

**What each implementing task writes.** Everything above is computable from the export alone. The format-and-parse task writes the members that are counts computable from the file alone (`screens`, `textElements`, `componentElements`, `exemptElements`), the labels and `path` and `state`, with every member of the rules (`failingText`, `failingComponent`, `collapsing`, `worstRatioHundredths`, `screenList`, `screensOmitted`, `items`, `itemsOmitted`) and `thresholds` `null`, exactly as B14 and B20 did; the rules task fills them. An `empty` export has nothing to judge, so its members of the rules are written as the final values of an `invalid` one (counts 0, `collapsing` all 0, `worstRatioHundredths` `null`, `screenList` and `items` empty, the omitted counts 0): only an `ok` export has them `null` until U2. For an `invalid` export the entry is `{ path, state: "invalid", export: null, screens: 0, textElements: 0, componentElements: 0, exemptElements: 0, failingText: 0, failingComponent: 0, collapsing: { protanopia: 0, deuteranopia: 0, tritanopia: 0 }, worstRatioHundredths: null, screenList: [], screensOmitted: 0, items: [], itemsOmitted: 0 }`.

**Size.** The sink accepts at most 64 KiB of canonical JSON, 10000 values and 8 levels (`docs/module-interface.md` M19). The bounded parts are: at most 4 exports; each with a path (4096 bytes at the worst: 1024 four-byte characters), three labels of at most 120 code points (480 bytes each), at most 8 screens and 12 items with two ids of at most 64 characters. **Production path (B26):** the worst export the reader accepts, judged by the rules and written by `Summary.of`, is 53753 bytes, 1504 values, 7 levels. **Computed worst case** (a scratch script outside the repository, canonical JSON as the sink measures it: sorted member names, no white space, UTF-8; every path and label of four-byte characters, every id of 64 characters, every count at 5000, every ratio 2100, `kind` `component`, `passes` `false`, `level` `AAA`, four identical entries): **54257 bytes (53.0 KiB), 1504 values, 7 levels** (values counted as the sink does: every member and every list item, not the root document; every count is taken at 5000 except `exportsTotal`, taken at 2^31 - 1, wider than any real total), so a margin of 11279 bytes (17.2 percent) under 64 KiB; the four paths and twelve labels (16384 + 5760 = 22144 bytes) are the largest part. For comparison, six exports of 6 items and 4 screens would come to 58400 bytes and four exports of 12 items and 4 screens to 52304. **Nesting is exactly 7 levels at the deepest** (document 1, `exports` 2, an entry 3, `items` 4, an item 5, `simulated` 6, a mode 7), so one level of the sink's 8 is free; no member may be added below a mode. **The test computes the worst case and does not hard-code it**, as `AudioCuesResultSizeTest` does: it builds the largest export that the reader accepts (longest labels and paths, 5000 failing elements), runs it through the production path that makes the entry, repeats the entry four times and **asserts that it is below 64 KiB, 10000 values and 8 levels**, so a later change of a cap or a member fails the test and not a run. The caps (4 exports, 12 items, 8 screens) are constants of the module version.

**What the document does not carry** is every element. The UI draws the cards from `items` and `screenList`; a table of up to 5000 elements per export would need a paged endpoint, a possible later additive change (UC-10), not part of this version.

## 6. The AI summary

The module's results are complete without AI. The summary is an **explanation**, written when the user asks for it, **exactly as the Audio Cues, Performance Budget and Input Sequence summaries are**: on demand, previewed (system message, instruction, facts), asynchronous, queued one at a time, plain text of at most 4000 characters, never changing a severity, with a deterministic result that is identical with AI off, unconfigured, slow or failing.

**What the AI may do: describe and orient.** It receives findings and counts and writes, in the user's language, what pattern they show (the failures cluster on one screen, the collapses are all red on dark), why it matters to a player with low vision, in a bright room or with a colour-vision deficiency, and **what kind** of change would help (a lighter or darker foreground, a stronger boundary, a second cue that is not colour: a shape, an icon, a label). **What it may not do:** change a finding, a severity, a ratio or a class; decide that an element is or is not exempt or suggest the developer reclassify one (`kind` is the game's declaration, 2.6); **propose concrete colours or hex codes** (a colour the model invents can fail the same rule, and a number in a model's mouth looks checked; UC-11); name an element, a screen or a number that is not in the facts; give a command or code. The result a user acts on is the deterministic one (UC-7).

**It reuses the three operations that exist** (`GET .../ai-report/preview`, `POST .../ai-report`, `GET .../ai-report`, generic over the module id); the module becomes eligible when its bean implements `ReportEnricher` (`GET /modules` then says `aiReport` `true`). **What changes in the contract: only the instruction id** (`ui_contrast.report/1`, a string already open in the schemas) and the module's row in `GET /modules`.

- **What is sent: findings and counts, never files.** One `AiPrompt`: an instruction that is a constant of the module, and facts, which are data, within the caps of B5 (`max-facts` 50, `max-value-chars` 500, `max-data-chars` 12000), without raising them, in this order, so that when the renderer drops facts it drops the last:

  | Order | Fact label | Value (each at most 360 characters, cut by the module) |
  | --- | --- | --- |
  | 1 | `input` | `exports=<analyzed>/<total>`, how many are `invalid` and `empty`, the totals of screens, text elements, component elements, exempt elements, failing elements (text plus component) and elements that collapse under at least one mode (summed over the described screens, see the limit below), the `level`, the lowest `worstRatioHundredths`, the `engine` and `build` labels of the first export that has at least one of them non-null (each cut at 60 code points, last in the line), as one line of `key=value` pairs |
  | 2 | `thresholds` | the three requirements of `thresholds`, as one line |
  | 3 | `omitted` | `findings=N items=M`: how many findings and described elements are **not** among the facts below |
  | 4 | `item1` ... `item10` | one fact per described element **that has a finding**, across exports, the element with the lowest relevant ratio first (its `ratioHundredths` if it fails, else its lowest simulated ratio among the modes that collapse; ties by the order of the document), as `key=value` pairs in this order: `screen`, `id`, `kind`, `size` (`normal`, `large` or `-`), `fg`, `bg`, `ratio`, `req`, `prot`, `deut`, `trit` (the three simulated ratios in hundredths) and, **last**, `file` |
  | 5 | `finding1` ... `finding16` | one finding each, as `key=value` pairs: `severity`, `code`, the params in the alphabetical order of their names and, **last**, `path`; the first 16 by severity, then code, then path |

  **Known limit of the fact `input`.** Its `collapsing` is the sum of the `collapsing` counts of `screenList`, which holds at most 8 screens per export, so it **understates** the number of elements that collapse under at least one mode for an export with more than 8 screens (the screens with a failing or collapsing element come first, so the count is exact unless more than 8 screens have one). The result document has no per-export total of such elements. `ReportFactsTest` pins this.

  **Cut order of a fact:** a value longer than 360 characters is cut at the end, at a code point boundary, so the last field (`file`, `path`) is the one that loses characters; every other field is bounded, so a long path never pushes a param out of its fact. **The bound holds at the widest values** (counted for this draft with a scratch script: an item fact up to and including `file=` is at most 243 characters with two 64-character ids; a finding fact up to and including `path=` is at most 298 characters, the longest being `cvd_collapse` (266 for `text_contrast_low`, 254 for `component_contrast_low`); `input` is at most 261 with 4-digit counts and two 60-character labels), so at least 62 characters of a path always remain, and a test builds those values and asserts that no param is cut. At most 29 facts of at most 360 characters, about 10400 characters of JSON at the worst; **the renderer of B5 is the guarantee** (it drops the last facts that do not fit and says `truncated` in the preview and in the report), and a test builds the worst case. Ids, paths and labels are file-derived and travel only as fact values, which the renderer cleans, cuts and quotes as data between random delimiters (`SECURITY.md`: prompt injection); they are never part of the instruction.
- **The instruction** (constant `ui_contrast.report/1`, English; the model is asked to answer in the user's UI language by the system message of B5):

  > You are helping a game developer read the result of an accessibility check of user interface colours. The data block holds the facts of one check of exported UI data: for each text or component element that has a finding, the screen and element ids, whether it is normal or large text, its foreground and background colours, its contrast ratio and the required ratio (both in hundredths: 447 means 4.47 to 1), and its ratio as simulated for protanopia, deuteranopia and tritanopia; the counts of the check; and up to 16 findings, each with a severity, a code and a path. A finding of low contrast means the pair is below the requirement; a finding of collapse means the pair passes in normal vision and falls below the requirement for someone with that colour-vision deficiency. Write a short report in plain text, at most 250 words. First, one sentence on whether the interface is readable for players with low vision or a colour-vision deficiency. Then describe the pattern the facts show (which screens, which colours, which kind of element) and why it matters to those players, and say what kind of change would help (a lighter or darker foreground, a stronger boundary, a second cue that is not colour, such as a shape, an icon or a label). Mark any guess about the cause as a hypothesis to check in the game, not as a fact. You must not propose specific colours or hex codes, decide which elements are exempt, suggest changing what the game declared, or give a command or code. Use only the facts given. If they are not enough to judge something, say so. Do not invent element or screen names.

  250 words and 800 tokens: as in `docs/manifest.md` 6, so a `ready` report is not cut in the middle of a sentence.
- **Not in 0.1.0:** a per-finding opinion, a comparison of two themes in words, an automatic summary, a suggested palette (UC-11, UC-18).

## 7. Security

The requirements of `SECURITY.md` "Analyzed inputs" and "AI" that this module meets, and the test that proves each:

| Requirement | How |
| --- | --- |
| Never execute, load or modify the input | The module reads through `InputFiles` only; the sandbox test forbids processes, reflection, class loading, the file system, the network, the parsers of the JDK and Jackson databind, **and every image API** (`javax.imageio`, `java.awt.image`, `javax.swing`): the module has no way to open a picture. An export is data: a JSON document of identifiers, integers and short colour strings has nothing to evaluate. |
| A hostile export ends in findings, not a crash or a read outside the input | Section 2 is a list of refusals with hard limits (size, depth, screens, elements, string length, duplicate names, encodings, the integer grammar, the colour grammar). An id is only compared and printed; nothing in an export is used as a path, and a colour is nine characters of hex digits matched by a scanner, never a CSS expression or a name. Hostile fixtures: an 8 MiB + 1 file, an 8 MiB file of compact valid elements (the peak of the memory test), 100000-deep nesting, a billion-element array header, 101 screens, 5001 elements, 5000 failing elements (the cap of 4.6), an id of 65 characters and `../../etc/passwd`, a colour of 10 and of 5000 characters and `url(javascript:x)`, a lone surrogate, UTF-16, an integer of 5000 digits, a `sizePx` of 2^53 - 1, 25 problems (20 and a marker), 100000 identical elements in an `x-` member, a symbolic link called `x.ui-contrast.json` (skipped by the core as `symlink`, a finding here), five candidates (four judged and a marker), and the worst-case result document (5.2). |
| Bounded work and memory | 2.8 and 4.8; a child JVM with a capped heap runs the hostile fixtures as the memory tests of the other modules do; a 5000-element export under a generous time bound catches a quadratic implementation. |
| Untrusted text | Paths, labels and ids enter findings and the result as data that the sink validates and sanitises; no sentence comes from a file; the UI shows them as plain text in a bidi isolate (`docs/api.md`, "Untrusted text"). Colours reach the UI only as `#rrggbb` produced by the module (the UI paints with them; it never receives an input string as a colour). |
| Not authenticated | The documents say it (1): findings say "the export shows". |
| AI | Section 6: on demand, previewed, facts as data with random delimiters, plain-text output, no execution, no secret, off by default (`DECISIONS.md` #9), deterministic result unaffected, no authority over the declared kinds, no invented colours. |

## 8. Examples

### 8.1 What an export looks like

The smallest useful export: one screen, two text elements (the file ends with one LF).

```json
{ "format": "shipcheck.ui-contrast", "formatVersion": 1,
  "export": { "name": "Dark theme", "engine": "godot 4.4", "build": "0.2.1" },
  "screens": [ { "id": "main_menu", "elements": [
    { "id": "title", "kind": "text", "fg": "#ffffff", "bg": "#000000", "sizePx": 16 },
    { "id": "warning", "kind": "text", "fg": "#ff0000", "bg": "#ffffff", "sizePx": 16 } ] } ] }
```

It is `ok` (two text elements) and has **one finding**. `title`: white on black, `N = 105000000000000`, `D = 5000000000000`, `100 * N / D = 2100`: passes. `warning`: red `#ff0000` has `LIN` (10000000000, 0, 0), so `L = 2126 * 10000000000 = 21260000000000`; white is `100000000000000`; `N = 105000000000000`, `D = 21260000000000 + 5000000000000 = 26260000000000`; `100 * N / D = 10500000000000000 / 26260000000000 = 399.85...`, floor **399**: below the 450 of normal text (size 16 is normal) and above 300. One `text_contrast_low` (`medium`): `screenId` `main_menu`, `elementId` `warning`, `ratioHundredths` 399, `requiredHundredths` 450, `sizeClass` `normal`. It is not rounded to 4.00: 3.9985 is 399, not 400.

### 8.2 The generated exports

The generator is exact; all numbers are integers. Two files share one script and one layout: `complete` has the name `Menu and HUD` and two screens; `broken` has the name `Menu, HUD and settings` and three. Each is `{`, then the lines `"format": "shipcheck.ui-contrast",`, `"formatVersion": 1,`, `"export": {"name": "..."},`, `"screens": [`, then per screen the line `{"id": "...", "elements": [`, one element per line with `,` after every element but the last, `]}` (with `,` after every screen but the last), `]`, `}` and one LF. An element is written with the members in the order `id`, `kind`, then `fg` and `bg` (when it has them), then `sizePx` (text), then `weight` (only when set), with the separators `", "` and `": "`. The folder of a sample holds one file, `screens.ui-contrast.json`. **Size and SHA-256** (computed by a scratch script that follows this layout; the sample test of the implementing task pins them, so a change of the generator fails a test, and patches this paragraph if the implementation differs): `complete` **917 bytes**, `8d262a2648c1984dae76686b9dfb72245d7b4d2bbedc3f8bbd0673a5797aedd8`; `broken` **1020 bytes**, `4882fd62f155ab0a90afa2a0355b6b76989b8d18c6ba410f45d15c7f182a7363`. The samples are marked `-text` in `.gitattributes`, or stored only as the generated output of the script, so line-ending normalisation never changes a byte.

`complete`:

```json
{
"format": "shipcheck.ui-contrast",
"formatVersion": 1,
"export": {"name": "Menu and HUD"},
"screens": [
{"id": "main_menu", "elements": [
{"id": "title", "kind": "text", "fg": "#ffffff", "bg": "#202020", "sizePx": 32, "weight": 700},
{"id": "subtitle", "kind": "text", "fg": "#e0e0e0", "bg": "#202020", "sizePx": 18},
{"id": "play_label", "kind": "text", "fg": "#202020", "bg": "#e0e0e0", "sizePx": 18, "weight": 700},
{"id": "play_border", "kind": "component", "fg": "#e0e0e0", "bg": "#202020"},
{"id": "version_label", "kind": "exempt"}
]},
{"id": "hud", "elements": [
{"id": "health_text", "kind": "text", "fg": "#00ff00", "bg": "#000000", "sizePx": 20},
{"id": "ammo_text", "kind": "text", "fg": "#ffffffcc", "bg": "#202020", "sizePx": 16},
{"id": "score_text", "kind": "text", "fg": "#949494", "bg": "#ffffff", "sizePx": 24},
{"id": "health_icon", "kind": "component", "fg": "#ff0000", "bg": "#000000"}
]}
]
}
```

`broken`:

```json
{
"format": "shipcheck.ui-contrast",
"formatVersion": 1,
"export": {"name": "Menu, HUD and settings"},
"screens": [
{"id": "main_menu", "elements": [
{"id": "title", "kind": "text", "fg": "#ffffff", "bg": "#202020", "sizePx": 32, "weight": 700},
{"id": "error_text", "kind": "text", "fg": "#ff0000", "bg": "#202020", "sizePx": 16},
{"id": "play_border", "kind": "component", "fg": "#e0e0e0", "bg": "#202020"},
{"id": "divider", "kind": "component", "fg": "#404040", "bg": "#202020"}
]},
{"id": "hud", "elements": [
{"id": "danger_label", "kind": "text", "fg": "#ff0000", "bg": "#000000", "sizePx": 18},
{"id": "health_icon", "kind": "component", "fg": "#ff0000", "bg": "#004000"}
]},
{"id": "settings", "elements": [
{"id": "label_hint", "kind": "text", "fg": "#777777", "bg": "#ffffff", "sizePx": 16},
{"id": "label_ok", "kind": "text", "fg": "#767676", "bg": "#ffffff", "sizePx": 16},
{"id": "caption_large", "kind": "text", "fg": "#959595", "bg": "#ffffff", "sizePx": 24},
{"id": "old_logo", "kind": "exempt"}
]}
]
}
```

### 8.3 The complete sample (`ui-complete`)

Result: **no finding of `ui_contrast`** and none of `core`. The module ran: `exportsTotal` 1, `exportsAnalyzed` 1, level `AA`. Worked by hand with 3.1 and 3.2 (`L` in units of 10^-14: a grey of channel `c` has `L = 10000 * LIN[c]`; `D = Lmin + 5000000000000`, `N = Lmax + 5000000000000`, the ratio is `floor(100 * N / D)`):

| Element | Class and `R` | `Lfg` | `Lbg` | `N` | `D` | `100N/D` | Ratio |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `title` `#ffffff`/`#202020`, 32 px bold | large, 300 | 100000000000000 | 1444384360000 | 105000000000000 | 6444384360000 | 1629.3... | **1629** |
| `subtitle` `#e0e0e0`/`#202020`, 18 px | normal, 450 | 74540420950000 | 1444384360000 | 79540420950000 | 6444384360000 | 1234.2... | **1234** |
| `play_label` `#202020`/`#e0e0e0`, 18 px bold | normal (18 is under 19), 450 | 1444384360000 | 74540420950000 | 79540420950000 | 6444384360000 | 1234.2... | **1234** |
| `play_border` `#e0e0e0`/`#202020` | component, 300 | 74540420950000 | 1444384360000 | 79540420950000 | 6444384360000 | 1234.2... | **1234** |
| `health_text` `#00ff00`/`#000000`, 20 px | normal, 450 | 71520000000000 | 0 | 76520000000000 | 5000000000000 | 1530.4 | **1530** |
| `ammo_text` `#ffffffcc` over `#202020` -> `#d2d2d2`, 16 px | normal, 450 | 64447968200000 | 1444384360000 | 69447968200000 | 6444384360000 | 1077.6... | **1077** |
| `score_text` `#949494`/`#ffffff`, 24 px | large, 300 | 29613827080000 | 100000000000000 | 105000000000000 | 34613827080000 | 303.3... | **303** |
| `health_icon` `#ff0000`/`#000000` | component, 300 | 21260000000000 | 0 | 26260000000000 | 5000000000000 | 525.2 | **525** |

The arithmetic behind the table: `LIN[32] = 144438436`, so `Lbg = 10000 * 144438436 = 1444384360000` and `D = 6444384360000`; `LIN[224] = 7454042095`; `LIN[148] = 2961382708`, so `Lfg` of `score_text` is `29613827080000`, `D = 34613827080000` and `303 * D = 10487989605240000 <= 100 * N = 10500000000000000 < 304 * D = 10522603432320000`; `ammo_text`: alpha `0xcc` is 204, so each channel is `floor((204 * 255 + 51 * 32 + 127) / 255) = floor(53779 / 255) = floor(210.898...) = 210 = 0xd2`, and `LIN[210] = 6444796820`. `play_label` is not large: bold needs `sizePx >= 19` and 18 px is 13.5 pt. `score_text` passes **only because it is large**: 3.03 is under the 4.5 of normal text.

Colour vision (4.5): every element passes, and no simulated ratio is more than 0.01 under its requirement: the closest are `score_text` (303 against 300 under every mode, so `303 + 2 <= 300` is false) and the red icon under protanopia (328 against 300), so **no `cvd_collapse`**. The greys keep their ratio under every mode (`#e0e0e0` on `#202020` is 1234 under all three). The result document has `screens` 2, `textElements` 6, `componentElements` 2, `exemptElements` 1, `failingText` 0, `failingComponent` 0, `collapsing` all 0, `worstRatioHundredths` 303 (`score_text`), `screenList` `main_menu` (judged 4) and `hud` (judged 4), `screensOmitted` 0, eight `items` in the order of the file (no finding, so no reordering) and `itemsOmitted` 0; for example `health_text` has `simulated` protanopia `#ffe500` on `#000000` 1649, deuteranopia `#efd63a` 1434 and tritanopia `#00f7d9` 1531, all `collapses` `false`. The complete document is a golden file of U2.

### 8.4 The broken sample (`ui-broken`)

Findings of `ui_contrast`, in the canonical order of the core (path, line, code, params with sorted names), ids omitted, `line` and `excerpt` `null`, `location.path` `screens.ui-contrast.json`:

```json
[
  { "code": "ui_contrast.component_contrast_low", "severity": "high",
    "params": { "elementId": "divider", "ratioHundredths": 157, "requiredHundredths": 300, "screenId": "main_menu" } },
  { "code": "ui_contrast.cvd_collapse", "severity": "medium",
    "params": { "elementId": "danger_label", "ratioHundredths": 525, "requiredHundredths": 450, "screenId": "hud",
                "simulatedRatioHundredths": 328, "visionMode": "protanopia" } },
  { "code": "ui_contrast.cvd_collapse", "severity": "high",
    "params": { "elementId": "health_icon", "ratioHundredths": 302, "requiredHundredths": 300, "screenId": "hud",
                "simulatedRatioHundredths": 181, "visionMode": "protanopia" } },
  { "code": "ui_contrast.text_contrast_low", "severity": "high",
    "params": { "elementId": "caption_large", "ratioHundredths": 299, "requiredHundredths": 300, "screenId": "settings", "sizeClass": "large" } },
  { "code": "ui_contrast.text_contrast_low", "severity": "medium",
    "params": { "elementId": "error_text", "ratioHundredths": 407, "requiredHundredths": 450, "screenId": "main_menu", "sizeClass": "normal" } },
  { "code": "ui_contrast.text_contrast_low", "severity": "medium",
    "params": { "elementId": "label_hint", "ratioHundredths": 447, "requiredHundredths": 450, "screenId": "settings", "sizeClass": "normal" } }
]
```

The three `text_contrast_low` and the two `cvd_collapse` findings have the same code and are stored by their params as canonical JSON (`"elementId":"caption_large"` before `"error_text"` before `"label_hint"`; `"danger_label"` before `"health_icon"`). Why each (worked by hand; the reference implementation confirms):

| Element | `Lfg` | `Lbg` | `N` | `D` | Check | Result |
| --- | --- | --- | --- | --- | --- | --- |
| `label_hint` `#777777`/`#ffffff`, 16 px | 18447499450000 | 100000000000000 | 105000000000000 | 23447499450000 | `447 * D = 10481032254150000 <= 100 * N = 10500000000000000 < 448 * D = 10504479753600000` | 447 under 450: `medium` |
| `label_ok` `#767676`/`#ffffff`, 16 px | 18116424420000 | 100000000000000 | 105000000000000 | 23116424420000 | `454 * D = 10494856686680000 <= 100 * N < 455 * D = 10517973111100000` | 454: passes |
| `caption_large` `#959595`/`#ffffff`, 24 px | 30054379440000 | 100000000000000 | 105000000000000 | 35054379440000 | `299 * D = 10481259452560000 <= 100 * N < 300 * D = 10516313832000000` | 299 under the 300 of large text; under 3:1, so `high` |
| `error_text` `#ff0000`/`#202020`, 16 px | 21260000000000 | 1444384360000 | 26260000000000 | 6444384360000 | `407 * D = 2622864434520000 <= 100 * N = 2626000000000000 < 408 * D = 2629308818880000` | 407 under 450: `medium` |
| `divider` `#404040`/`#202020` | 5126945840000 | 1444384360000 | 10126945840000 | 6444384360000 | `157 * D = 1011768344520000 <= 100 * N = 1012694584000000 < 158 * D = 1018212728880000` | 157 under 300: `high` (a component) |

`#777777` (channel 119) and `#767676` (channel 118) are neighbours: 4.478 fails and 4.542 passes, and the floor makes the first 447, never 4.50. `#959595` (149, 2.995) fails the large-text bar of 3 by 0.005 while `#949494` (148, 3.033, 303 as `score_text` above) passes it, which is why the two samples are in the pair.

**Colour vision for the two elements that pass in normal vision** (4.5; the matrices in millionths; `v` is `LIN` in 10^-10 units).

`danger_label`, `#ff0000` on `#000000`, normal text 18 px (requirement 450), ratio 525 (`N = 26260000000000`, `D = 5000000000000`, `525 * D = 2625000000000000 <= 2626000000000000 < 526 * D`). The foreground has `v = (10000000000, 0, 0)`; the background is black and stays black. **Protanopia:** `s_R = floorDiv(152286 * 10000000000 + 500000, 1000000) = 1522860000`; `s_G = 1145030000` (114503 * 10^10 / 10^6); `s_B = floorDiv(-3882 * 10000000000 + 500000, 1000000) = -38820000`, clamped to 0. `Lfg = 2126 * 1522860000 + 7152 * 1145030000 = 3237600360000 + 8189254560000 = 11426854920000`; `N = 16426854920000`, `D = 5000000000000`, `100 * N / D = 328.5...`: **328**. `328 + 2 = 330 <= 450`: collapses; `328 >= 200`: `medium`. **Deuteranopia:** the foreground becomes `(3673220000, 2800850000, 0)` (the third is `-118200000`, clamped), `Lfg = 27840944920000`, `N = 32840944920000`, ratio **656**: no collapse. **Tritanopia:** `(10000000000, 0, 47330000)` (the second is `-784110000`, clamped), `Lfg = 21294172260000`, `N = 26294172260000`, ratio **525**: no collapse. So one `cvd_collapse`, for protanopia.

`health_icon`, `#ff0000` on `#004000` (dark green), component (requirement 300). `LIN[64] = 512694584`, so the background has `v = (0, 512694584, 0)` and `Lbg = 7152 * 512694584 = 3666791664768`; `N = 26260000000000`, `D = 8666791664768`, `302 * D = 2617371082759936 <= 100 * N = 2626000000000000 < 303 * D = 2626037874424704`: ratio **302**, which passes 300 by a hair (3.03). **Protanopia:** the foreground is as above (`Lfg = 11426854920000`); the background becomes `s_R = floorDiv(1052583 * 512694584 + 500000, 1000000) = 539653603` (the product is 539653603310472), `s_G = floorDiv(786281 * 512694584 + 500000, 1000000) = 403122010` (403122010202104), `s_B` is `-24668812603744 / 10^6`, clamped to 0; `Lbg = 2126 * 539653603 + 7152 * 403122010 = 1147303559978 + 2883128615520 = 4030432175498`; `N = 11426854920000 + 5000000000000 = 16426854920000`, `D = 4030432175498 + 5000000000000 = 9030432175498`, `100 * N / D = 181.9...`: **181**. `181 + 2 <= 300`: collapses; `181 < 200`: `high`. **Deuteranopia:** `Lfg = 27840944920000`, `Lbg = 3419910366468`: ratio **390** (3.90), no collapse. **Tritanopia:** `Lfg = 21294172260000`, `Lbg = 3669002886168`: ratio **303**, and `303 + 2 <= 300` is false: no collapse (the margin of 4.5 matters here). Red on dark green is the classic pair that people with protanopia lose, and it is 3.03:1 in normal vision.

Elements that **fail** UC4 (`error_text`, `divider`, `label_hint`, `caption_large`) are not evaluated for collapse, and their `simulated` entries have `collapses` `false`. `title`, `play_border` and `label_ok` pass and keep their ratio under every mode. `old_logo` is `exempt`: counted, never judged.

**The result document** has `exportsTotal` 1, `exportsAnalyzed` 1, `thresholds` level `AA` (450, 300, 300), and, as one line of canonical JSON, the whole of it (`screens` 3, `textElements` 6, `componentElements` 3, `exemptElements` 1, `failingText` 3, `failingComponent` 1, `collapsing` protanopia 2, `worstRatioHundredths` 157; nine `items` in this order: the six with a finding in the order of the file (`error_text`, `divider`, `danger_label`, `health_icon`, `label_hint`, `caption_large`), then `title`, `play_border`, `label_ok`; three screens, each with a finding, in the order of the file):

```json
{"exports":[{"collapsing":{"deuteranopia":0,"protanopia":2,"tritanopia":0},"componentElements":3,"exemptElements":1,"export":{"build":null,"engine":null,"name":"Menu, HUD and settings"},"failingComponent":1,"failingText":3,"items":[{"bg":"#202020","fg":"#ff0000","id":"error_text","kind":"text","passes":false,"ratioHundredths":407,"requiredHundredths":450,"screenId":"main_menu","simulated":{"deuteranopia":{"bg":"#202020","collapses":false,"fg":"#a39000","ratioHundredths":509},"protanopia":{"bg":"#202020","collapses":false,"fg":"#6d5f00","ratioHundredths":254},"tritanopia":{"bg":"#202020","collapses":false,"fg":"#ff000f","ratioHundredths":408}},"sizeClass":"normal"},{"bg":"#202020","fg":"#404040","id":"divider","kind":"component","passes":false,"ratioHundredths":157,"requiredHundredths":300,"screenId":"main_menu","simulated":{"deuteranopia":{"bg":"#202020","collapses":false,"fg":"#404040","ratioHundredths":157},"protanopia":{"bg":"#202020","collapses":false,"fg":"#404040","ratioHundredths":157},"tritanopia":{"bg":"#202020","collapses":false,"fg":"#404040","ratioHundredths":157}},"sizeClass":null},{"bg":"#000000","fg":"#ff0000","id":"danger_label","kind":"text","passes":true,"ratioHundredths":525,"requiredHundredths":450,"screenId":"hud","simulated":{"deuteranopia":{"bg":"#000000","collapses":false,"fg":"#a39000","ratioHundredths":656},"protanopia":{"bg":"#000000","collapses":true,"fg":"#6d5f00","ratioHundredths":328},"tritanopia":{"bg":"#000000","collapses":false,"fg":"#ff000f","ratioHundredths":525}},"sizeClass":"normal"},{"bg":"#004000","fg":"#ff0000","id":"health_icon","kind":"component","passes":true,"ratioHundredths":302,"requiredHundredths":300,"screenId":"hud","simulated":{"deuteranopia":{"bg":"#3b3407","collapses":false,"fg":"#a39000","ratioHundredths":390},"protanopia":{"bg":"#423900","collapses":true,"fg":"#6d5f00","ratioHundredths":181},"tritanopia":{"bg":"#003e35","collapses":false,"fg":"#ff000f","ratioHundredths":303}},"sizeClass":null},{"bg":"#ffffff","fg":"#777777","id":"label_hint","kind":"text","passes":false,"ratioHundredths":447,"requiredHundredths":450,"screenId":"settings","simulated":{"deuteranopia":{"bg":"#ffffff","collapses":false,"fg":"#777777","ratioHundredths":447},"protanopia":{"bg":"#ffffff","collapses":false,"fg":"#777777","ratioHundredths":447},"tritanopia":{"bg":"#ffffff","collapses":false,"fg":"#777777","ratioHundredths":447}},"sizeClass":"normal"},{"bg":"#ffffff","fg":"#959595","id":"caption_large","kind":"text","passes":false,"ratioHundredths":299,"requiredHundredths":300,"screenId":"settings","simulated":{"deuteranopia":{"bg":"#ffffff","collapses":false,"fg":"#959595","ratioHundredths":299},"protanopia":{"bg":"#ffffff","collapses":false,"fg":"#959595","ratioHundredths":299},"tritanopia":{"bg":"#ffffff","collapses":false,"fg":"#959595","ratioHundredths":299}},"sizeClass":"large"},{"bg":"#202020","fg":"#ffffff","id":"title","kind":"text","passes":true,"ratioHundredths":1629,"requiredHundredths":300,"screenId":"main_menu","simulated":{"deuteranopia":{"bg":"#202020","collapses":false,"fg":"#ffffff","ratioHundredths":1629},"protanopia":{"bg":"#202020","collapses":false,"fg":"#ffffff","ratioHundredths":1629},"tritanopia":{"bg":"#202020","collapses":false,"fg":"#ffffff","ratioHundredths":1629}},"sizeClass":"large"},{"bg":"#202020","fg":"#e0e0e0","id":"play_border","kind":"component","passes":true,"ratioHundredths":1234,"requiredHundredths":300,"screenId":"main_menu","simulated":{"deuteranopia":{"bg":"#202020","collapses":false,"fg":"#e0e0e0","ratioHundredths":1234},"protanopia":{"bg":"#202020","collapses":false,"fg":"#e0e0e0","ratioHundredths":1234},"tritanopia":{"bg":"#202020","collapses":false,"fg":"#e0e0e0","ratioHundredths":1234}},"sizeClass":null},{"bg":"#ffffff","fg":"#767676","id":"label_ok","kind":"text","passes":true,"ratioHundredths":454,"requiredHundredths":450,"screenId":"settings","simulated":{"deuteranopia":{"bg":"#ffffff","collapses":false,"fg":"#767676","ratioHundredths":454},"protanopia":{"bg":"#ffffff","collapses":false,"fg":"#767676","ratioHundredths":454},"tritanopia":{"bg":"#ffffff","collapses":false,"fg":"#767676","ratioHundredths":454}},"sizeClass":"normal"}],"itemsOmitted":0,"path":"screens.ui-contrast.json","screenList":[{"collapsing":0,"failing":2,"id":"main_menu","judged":4},{"collapsing":2,"failing":0,"id":"hud","judged":2},{"collapsing":0,"failing":2,"id":"settings","judged":3}],"screens":3,"screensOmitted":0,"state":"ok","textElements":6,"worstRatioHundredths":157}],"exportsAnalyzed":1,"exportsTotal":1,"thresholds":{"componentHundredths":300,"largeTextHundredths":300,"level":"AA","textHundredths":450}}
```

(4644 bytes.) The complete document is a golden file of U2.
### 8.5 The same folder in a zip with a wrapper folder

`ui-wrapped.zip` is the broken folder packed as `Menu-0.4/screens.ui-contrast.json`. The findings are those of 8.4 with the wrapper on `location.path` and on the result's `path`. An entry `__MACOSX/._screens.ui-contrast.json` is not a candidate and is never read.

### 8.6 Exports that are not valid

`H` stands for `"format":"shipcheck.ui-contrast","formatVersion":1`, `T` for `{"id":"t","kind":"text","fg":"#000000","bg":"#ffffff","sizePx":16}` and `S` for `"screens":[{"id":"a","elements":[T]}]`; `P` is the pointer `/screens/0/elements/0`. Each document is one line and one LF. Every finding is `export_invalid` (`high`) with `location.path` the file; the table gives `exportProblem` and `exportPointer` (and `location.line` for `syntax`). The state is `invalid` and no rule runs.

| Document (shortened) | `exportProblem` | `exportPointer` |
| --- | --- | --- |
| `{ "format": ` (cut off) / an empty file | `syntax` (`location.line` 1) | `""` |
| `[]` | `wrong_type` | `""` |
| `{"format":"other","formatVersion":1}` | `invalid_value` | `/format` |
| `{H}` with `formatVersion` 2 and `"screens":[[true]]` (the only finding) | `unsupported_version` | `/formatVersion` |
| `{H}` | `missing_member` | `/screens` |
| `{H,"screens":[]}` | `invalid_value` | `/screens` |
| a screen `{"elements":[]}` / `{"id":"a"}` | `missing_member` | `/screens/0/id` / `/screens/0/elements` |
| a screen with `"id":"a b"` | `invalid_value` | `/screens/0/id` |
| two screens with `"id":"a"` | `duplicate_name` | `/screens/1/id` |
| `T` without `kind` / with `"kind":"label"` | `missing_member` / `invalid_value` | `P/kind` |
| `{"id":"t","kind":"text"}` (three findings, stored sorted by their params as JSON) | `missing_member` x 3 | `P/bg`, `P/fg`, `P/sizePx` |
| `{"id":"t","kind":"component","fg":"#000000"}` (no `bg`) | `missing_member` | `P/bg` |
| `fg` of `"#fff"`, `"red"`, `"#ff00001"`, `"rgb(0,0,0)"`, `"#GGGGGG"` | `invalid_value` | `P/fg` |
| `fg` of `12` | `wrong_type` | `P/fg` |
| `"bg":"#ffffff80"` (a translucent background; `"#ffffffff"` is valid) | `invalid_value` | `P/bg` |
| `"sizePx":0` (and `1001`, `-1`, `1.5`, `16.0`) | `invalid_value` | `P/sizePx` |
| `"sizePx":"16"` | `wrong_type` | `P/sizePx` |
| `"weight":0` (and `1001`) | `invalid_value` | `P/weight` |
| a `component` with `"sizePx":16` (or `"weight":400`) | `invalid_value` | `P/sizePx` (`P/weight`) |
| two elements with `"id":"t"` in one screen (two screens may repeat an id) | `duplicate_name` | `/screens/0/elements/1/id` |
| an element id `"../x"` / of 65 characters | `invalid_value` | `P/id` |
| `"opacity":1` in an element | `unknown_member` | `P/opacity` |
| `{H,S,"screens":[]}` | `duplicate_key` | `/screens` |
| `{H,S,"export":{"name":""}}` | `invalid_value` | `/export/name` |
| `{H,S,"export":{"mood":"x"}}` | `unknown_member` | `/export/mood` |
| `{H,S,"x-a":[[[[[[1]]]]]]}` (seven levels) | `too_deep` | `""` |
| 25 elements with `"kind":"label"` | 20 x `invalid_value`, then 1 x `more_problems`; stored in the canonical order of the core (path, line, code, params as canonical JSON by code point): `more_problems` (pointer `""`) first, then the pointers `/screens/0/elements/0/kind`, `.../1/kind`, `.../10/kind` ... `.../19/kind`, `.../2/kind` ... `.../9/kind` | `""` and `P/kind` ... `/screens/0/elements/19/kind` |
| 101 screens | `too_many_items` | `/screens` |
| 5001 elements in one screen (about 0.35 MB) | `too_many_items` | `/screens/0/elements` |
| a version 2 file with 5001 elements (the version is checked first) | `unsupported_version` | `/formatVersion` |
| 8 MiB + 1 bytes | `too_large` | `""` |
| a candidate whose read fails (the file grew or vanished, an unexpected exception); the others are judged | `unreadable` | `""` |

**A valid export with nothing to judge:** `{H,"screens":[{"id":"a","elements":[]}]}` is `ok` as a document but has no judged element: state `empty`, and one `ui_contrast.export_empty` (`medium`); so is an export of `exempt` elements only. **Valid and bounded:** an export of **5000** failing text elements (`"fg":"#777777"` on white, 16 px) is `ok` and gets **200** `text_contrast_low` findings (`medium`, the first 200 of the file, since they are equal in severity and code) and one `ui_contrast.findings_truncated` (`medium`) with `maxFindings` 200 and `findingsTotal` 5000; the result has `failingText` 5000 and 12 `items`. **Files that are not candidates:** `Menus.UI-Contrast.JSON`, `.ui-contrast.json`, `a.ui-contrast.json.txt`, `shipcheck.manifest.json`, `__MACOSX/a.ui-contrast.json`, `Saved/._a.ui-contrast.json`. An input with only these has the module `skipped`. Five valid exports: the first four are judged and one `ui_contrast.exports_not_analyzed` (`medium`, `location.path` `null`) has `maxExports` 4 and `exportsTotal` 5.

### 8.7 Producing an export (guidance, not a rule)

A producer needs a way to walk its UI tree, read the colour that each element is drawn in and the colour behind it, and write one JSON file. Nothing below is engine API; the engine's own names are the producer's to find.

1. **Per screen state** (a menu, the HUD in combat, a dialog, a hover state, each theme in its own file), walk the visible controls. Write one element per text and per component boundary or icon the player must read or find, with a `kind` chosen by a person (a flag in the UI table is the simplest place) and `exempt` for disabled controls and decoration.
2. **Resolve the colours**: the style colour with the element's opacity, then the colour of what is immediately behind it (the panel, the button face). Where the background varies, write one element per sample (the lightest and the darkest behind the text).
3. **Write the size** the player sees at a reference resolution, in CSS pixels (point size times 4/3), and the font weight.
4. A harness that opens each screen of a scripted scene gets the same data without a person.

## 9. Tests the tasks bring

Beyond the table of "Tests every module brings" in `docs/module-interface.md`:

| Test | Layer | Task | What it proves |
| --- | --- | --- | --- |
| Golden, sample inputs | unit | U1, U2 | The complete (8.3), the broken (8.4) and the wrapped zip (8.5), the empty export and the invalid exports of 8.6 give exactly the findings and the result document written above, as JSON files in the test resources; one fixture per code at least. The sample exports are built in memory by the generator of 8.2 (`SampleUiExports`), and their size and hash are asserted. |
| Export parser | unit | U1 | Every row of sections 2.1 to 2.8: each `exportProblem` has a fixture (the table of 8.6 included), limits at their edge and one over, the 20-violation cap and its marker, a BOM, UTF-16, a lone surrogate, duplicate names at every level and inside `x-` members, the integer grammar, the colour grammar (3, 4, 6, 7, 8 and 9 digits, case, a missing `#`), the opaque background, kind and members agreeing, format checked before the rest, pointer length 128, line numbers with LF, CRLF and CR. |
| Hostile exports | security | U1 | The fixtures of section 7 end in findings in bounded time and memory: a child JVM with a capped heap sized from 2.8 and the control run that must fail; 5000 elements under a generous time bound; an export whose read fails (a fake `InputFiles` that throws `IOException`, a `RuntimeException`, a size that differs) is `unreadable` while the next export is judged and the result is written; the sandbox test forbids the image APIs. |
| Discovery, applicability, `selfCheck` | unit | U1 | The name rule (suffix, stem, case, depth, `skippedEntries()` with backslashes and `./`), four judged and a marker for the fifth, two spellings counted once, a skipped candidate, the module `skipped` with no candidate and with `moduleIds`, `selfCheck` failing makes it `unavailable`. |
| The table and the arithmetic | unit | U2 | `LIN` against the pinned listing and its SHA-256 (3.1) for all 256 entries; `LIN` built with `StrictMath` equals the pinned one; luminance and ratio against hand-worked values: black and white 2100, `#777777` 447, `#767676` 454, `#949494` 303, `#959595` 299, the red of 8.1 399, equal colours 100; a pair constructed exactly on a requirement (a unit test that sets `LIN` entries through a seam) passes at equality and fails one unit of `N` under; the comparison never uses a float; every pair of channel values 0, 32, 64, 119, 255 against a brute-force `BigDecimal` computation of the same definition. |
| Compositing, size class | unit | U2 | The formula of 4.2 for alpha 0, 1, 127, 128, 204, 254, 255 against an independent computation; sizes 18, 19, 23, 24 with weights 400, 699, 700. |
| Colour-vision model | unit | U2 | The nine integers of each mode against the paper (a literal table in the test), rows summing within 1e-6, the clamp (a channel under 0 and over 1), the simulated greys keep their ratio within one hundredth, the nearest-entry hex for the values of 8.4, the margin of 4.5 at `simulatedRatioHundredths` equal to `R - 2` and `R - 1`, protanopia on the red icon of 8.4 (181), the same result with the events in a different locale, time zone and thread count. |
| Rules | unit | U2 | One test per rule and code at the edge of its threshold and one over: `text_contrast_low` at 449/450 and 450 for normal text, 299/300 for large, severity at 299 and 300; `component_contrast_low`; `cvd_collapse` for each mode, an element that fails UC4 not evaluated, severity at 199 and 200; level `AAA` changing the requirements (7, 4.5, component 3) and the result's `thresholds`; `exempt` never judged; the 200-finding cap and its marker with the order of 4.6; an element with two collapsing modes gives two findings. |
| Property resolution | unit | U2 | `level` takes effect, is in the findings and in `thresholds`, and a value out of the set stops the start naming the property (`UiContrastPropertiesIT`). |
| Result document | unit, functional | U1, U2 | 5.2 for each state, the file-level members with the rule members `null` in U1, items with findings first (at most 12), screens (at most 8), the depth of 7 levels, the worst case of 5.2 (`UiContrastResultSizeTest` computes it and asserts the three limits of the channel), stored only when the module `completed`, the `GET` of `docs/api.md`. |
| AI summary | unit, functional | U3 | With a fake AI client: the facts, the system message and the instruction of section 6 exactly (a golden prompt), `preview.instruction` equals the string given to the `AiPrompt`, the preview facts equal the facts of the captured request, the worst-case facts fit or `truncated`, `GET /modules` says `aiReport` true, no change of any finding with AI off or failing, and the instruction never carries a file-derived string or a colour. |
| Acceptance | acceptance | each | The acceptance test of each of U1 to U3 (named after its task id, as `docs/testing.md` requires): given the sample inputs, when a run is created through the API (with and without `moduleIds`), then the findings and the result document are those of this document. |

The samples of section 8 become fixtures for the integrated smoke and the end-to-end UI test of the infra lane, from a script that follows 8.2, as the Audio Cues logs and the performance captures did; the unit tests use the same bytes from a map of path to bytes.

## 10. Decisions for the owner

Choices the documents did not fix. The recommended answer is what this draft says; each is easy to change before approval.

| # | Question | Recommended answer | Alternatives |
| --- | --- | --- | --- |
| UC-1 | **Input: exported UI data, not screenshots.** One strict JSON document per file (`*.ui-contrast.json`, 8 MiB) read with the existing `SafeJson` and the manifest's parse profile, integers and short strings only, the game declaring the elements, their colours and their kinds. Screenshots are not read in 0.1. | Yes. A screenshot needs OCR and segmentation to know what is text and what is a component (heuristic, not deterministic across versions, a wrong guess is a false finding), plus a new decoder for untrusted bytes (PNG/JPEG bombs, huge dimensions, native codecs, memory bounds, maybe a dependency) that the sandbox forbids today. Exported data gives the exact element, kind and colours, deterministic and engine-neutral, with every defence of the three modules before it reused. **This departs from the MVP line of `docs/modules.md` candidate 6 ("works with screenshots or exported UI data")** only by deferring the screenshot half; on approval the coordinator reconciles `docs/modules.md` (a root-level document the backend lane does not edit). | Screenshots as well, in 0.1 (a second format, an image decoder with its own limits, a segmentation rule, a review of every dependency); a later phase that only **samples the real background colour** behind elements that the export names (a smaller decoder surface, still its own decision and review); screenshots only for the UI's side-by-side preview (the frontend already has the pixels). |
| UC-2 | **Colours are sRGB 8-bit hex strings (`#rrggbb` or `#rrggbbaa`), resolved by the producer.** `bg` must be opaque, `fg` may be translucent and is composited over `bg` in encoded values; no other colour space. | Yes: the shape every engine and every CSS-like tool already writes, one strict grammar, no number with a fraction. A translucent background is refused because the module cannot know what is beneath it. | Colours as three integers (`[r,g,b]`: shorter, less readable, no alpha); a list of backgrounds under translucent text; linear compositing (physically exact, not the convention of the checkers). |
| UC-3 | **The kind of each element is declared by the game** (`text`, `component`, `exempt`), no default, no name matching and no AI classification. Only `text` and `component` elements are judged; `exempt` ones are counted. | Yes, as AC-2 of Audio Cues: the noise is bounded by the developer's own declaration, visible in the export and in the result. WCAG exempts inactive components, logotypes and decoration, and only the game knows which they are. | A default kind (hides a missing declaration); guessing from the element id (a guess per studio); a fourth kind `large_graphic` or `disabled` (more states to explain, not needed in 0.1). |
| UC-4 | **WCAG 2.x exactly, on integers.** Relative luminance from the 256-entry table `LIN` (10^-10 units, pinned by SHA-256), coefficients 2126/7152/722, ratio `floor(100 N / D)` never rounded up, requirements 4.5/3 (AA text), 7/4.5 (AAA text), 3 (non-text 1.4.11, both levels). The level is the property `shipcheck.ui-contrast.level` (`AA` default). | Yes: no float in a decision, the same bytes give the same findings on every machine, an edge pair (4.478 against 4.5) is judged exactly and the figure in the finding is the figure the check used. | `double` arithmetic with `Math.pow` (platform-dependent last digits at an edge); rounding the ratio to two decimals as some tools do (4.499 would pass); the 0.03928 threshold (identical for 8 bits, 3.1); APCA (not a standard, no stable threshold set yet). |
| UC-5 | **Colour-vision model: Machado, Oliveira and Fernandes (2009), severity 1.0**, on linear RGB, for protanopia, deuteranopia and tritanopia, the nine published numbers of each as integers in millionths (4.5). | Yes: published, peer-reviewed, a single 3x3 matrix per deficiency (deterministic integer arithmetic), widely used by simulators and design tools, preserves greys. The implementing task checks the 27 numbers against the paper before they are pinned. | Viene, Brettel and Mollon (1999) / Brettel, Vienot and Mollon (1997) (older, protanopia and deuteranopia only in the simple form, two half-planes for the exact one); a lower severity or the three anomalous trichromacies as well (more modes, more findings, the paper gives them by interpolation); Judd/Vos. |
| UC-6 | **A pair "collapses" when it passes in normal vision and its WCAG ratio on the simulated colours is more than 0.01 under its requirement** (`simulatedRatioHundredths + 2 <= R`), per mode; a pair that already fails has only its contrast finding. | Yes: one definition that reuses the requirement of the element, so a collapse is exactly "this would fail the same check for this person"; the 0.01 absorbs the 1e-6 drift of the published matrices on greys. | A fixed floor such as 3:1 for every element (ignores the requirement); a hue-difference measure (CIEDE2000, a different standard with no WCAG threshold, heavier arithmetic); evaluating failing pairs too (duplicate findings). |
| UC-7 | **Severities:** `high` for an invalid export, a failing component, a text ratio under 3:1 and a collapse under 2:1; `medium` for a text ratio between 3:1 and its requirement, a collapse of 2:1 or more, an empty export, more exports than are judged and truncated findings. **The AI never decides a kind, a class or a severity.** | Yes. The constants are part of the module version, so tuning one is a minor of the module. | All `medium`; `critical` for a ratio under 2:1 (nothing in the module blocks a release). |
| UC-8 | **At most 200 element findings per export**, chosen by severity then code then document order, with one `findings_truncated` that carries the real total; the counts of the result are complete. | Yes: a 5000-element export cannot flood the findings list or the database; the developer sees the total and the worst first. | No cap (a screen of thousands of rows); a cap per screen (more bookkeeping); one aggregated finding per screen (loses the element). |
| UC-9 | **Text size is an integer in CSS pixels at the producer's reference resolution plus a weight**; large text is `sizePx >= 24`, or bold (`weight >= 700`) and `sizePx >= 19`. | Yes: the producer already has a pixel size; 24 px is exactly 18 pt and 19 px is the first whole size at or above 14 pt (18.67 px), so the only imprecision is the producer's own rounding, stated in 2.6. | Size in tenths of a pixel or points times ten (exact, awkward to write); a boolean `large` declared by the game (a second declaration to get wrong). |
| UC-10 | **The result document is a summary** (4 exports, 12 described elements and 8 screens per export, simulated swatches for the UI; nesting of 7 levels; the worst case, computed by the test, is 54257 bytes of the 64 KiB, with 1504 values), which the UI draws as cards with the original and simulated colours side by side; the UI never re-implements the simulation. A paged endpoint with every element is out of 0.1. | Yes: the 64 KiB channel cannot hold 5000 elements; the UI task needs the worst elements and the simulated colours the module already computed. | 6 exports with 6 items and 4 screens (58400 bytes); the UI simulating the colours itself (a second implementation of the matrices that can disagree with the findings); a paged endpoint now. |
| UC-11 | **The AI summary** reuses the three operations of REST 0.3.0 by module id and changes no endpoint (only the instruction id and `aiReport`); it describes the pattern and the kind of change that would help, marks guesses as hypotheses, **never proposes colours or hex codes**, never decides a kind, never gives a command or code, and the preview shows all of it before anything is sent. **This departs from `docs/modules.md` candidate 6, which has the AI "suggest alternative palettes":** a colour the model proposes can fail the same rule and carries false authority. | Yes. The deterministic fix is a computed colour (UC-18), not a model's guess. | The AI proposes palettes with a warning that they are unchecked; a separate endpoint; an automatic summary at the end of a run (a surprise upload and cost). |
| UC-12 | **Names and units:** the module id `ui_contrast`; the file suffix `.ui-contrast.json`; the format name `shipcheck.ui-contrast`; the params `...Hundredths` for ratios (times 100, floor); `visionMode` `protanopia`, `deuteranopia`, `tritanopia`. | Yes. | A different suffix (`.ui.json`); ratios as permille (finer than WCAG needs); a ratio with a decimal point (a float risk). |
| UC-13 | **No approved contract is changed incompatibly; the next REST minor (proposed 0.7.0) is an additive minor of the backend's own contract.** The module is a new module id that reuses `moduleIds` (REST 0.4.0), the result endpoint, the AI report operations and the properties clause of `docs/module-interface.md` 0.1.6 as they are. What is **added** is the REST minor: seven finding codes and the thirteen `Finding.params` they use (`exportProblem`, `exportPointer`, `maxExports`, `exportsTotal`, `screenId`, `elementId`, `ratioHundredths`, `requiredHundredths`, `simulatedRatioHundredths`, `visionMode`, `sizeClass`, `maxFindings`, `findingsTotal`) in `FindingCode` and `Finding.params`, the schemas `UiContrastSummary` and its parts, `UiContrastState` and `UiContrastResult` in the `ModuleResult` `oneOf`, the instruction id; and, for consumers, texts in the frontend locale files (`findings.ui_contrast.<code>.title/description/remediation`, `values.export_problem.*`, `values.vision_mode.*`, `values.size_class.*`, `ui_contrast.state.*`, `modules.name.ui_contrast` in every shipped locale: `en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`, `docs/i18n.md`). | Yes. | Folding the module into another (a different meaning of "export", a larger result document). |
| UC-14 | **No image decoding, no replay and no execution.** The module never opens a picture, never runs the game and never takes a screenshot (`DECISIONS.md` #49); the export is the game's claim and is not authenticated. | Yes. | A harness that runs the build to produce the export (any such feature needs its own decision first). |
| UC-15 | **Caps of the format:** 100 screens, 5000 elements, 4 exports per run (2.8, 1.1); an export over a cap is `too_many_items`, never cut. | Yes: reachable by a real game, and they keep the work at about 2.5 million operations per export and the result under the channel. | Larger caps (a larger result or a paged endpoint); a producer-side sampling defined in the format. |
| UC-16 | **A background that is not one colour is exported as several elements** (one per sample), not as a list or an average in one element. | Yes: each element is then an exact statement and the module has no rule for "the worst of several". | A `bg` array judged on its worst member (a second grammar and a bigger result); a `bgSamples` member; reading the background from a screenshot (UC-1). |
| UC-17 | **Findings are per element and, for collapse, per mode**, with the modes in the order protanopia, deuteranopia, tritanopia; no finding is emitted for a pair that has no problem. | Yes: a developer fixes elements, and the mode tells which player loses it. | One finding per element naming all modes (needs an array or a bitmask param); one finding per screen. |
| UC-18 | **No colour is suggested in 0.1** (neither by the rules nor by the AI). A later version may add a deterministic suggestion (the nearest foreground lightness that passes the element's requirement, as a number the module computed and checked). | Yes: the module stays a checker; a computed fix is a candidate addition once the owner wants it. | A suggested `fg` in each finding now (a new param, a search over the colour space to define and bound); none ever. |

## 11. Delivery

A proposal for the coordinator, split the way B20 and B21 split Audio Cues (the format and the structure first, the rules and the AI next, then the interface and the samples); the task IDs are the coordinator's to assign, so U1 to U5 below are placeholders (B22 is this documentation task only). Nothing is started before the owner approves this document.

| Task | Lane | Delivers | Does not |
| --- | --- | --- | --- |
| **U1, format and parse** | backend | This format, approved first; the REST minor (proposed 0.7.0) merged into `docs/api.md` and `docs/api.openapi.yaml` behind pending sets (all seven codes, the param schemas and the result schema published whole, as 0.5.0 and 0.6.0 were), its entry in `ModuleResult`; the module bean `io.shipcheck.backend.modules.ui_contrast` with its descriptor, discovery UC1, `appliesTo`, `selfCheck`, the parse and validation UC2 on `SafeJson`, the model UC3 (colours and classes as integers), the codes `export_invalid`, `export_empty` and `exports_not_analyzed`; the file-level result document with every member of the rules `null` and `thresholds` `null`; the golden, parser, hostile, memory, discovery and result-size tests; its acceptance test. | The rules UC4 to UC6, the property, the AI summary. |
| **U2, rules** | backend | UC4 to UC6, the four rule codes and their severities, the property `shipcheck.ui-contrast.level` and its validation, the table `LIN` pinned by hash, the colour-vision matrices checked against the paper, the statistics, `screenList`, `items` and `thresholds` of the result document, the sample exports as golden files with their sizes and hashes confirmed or patched into 8.2 and the hand-worked numbers of 8.3 and 8.4 confirmed; the arithmetic, compositing, model, rules and property tests; its acceptance test. | New file formats. |
| **U3, AI summary** (small, may be folded into U2) | backend | `ReportEnricher` of the module, the facts, the instruction `ui_contrast.report/1`, the golden prompt, the worst-case test; `GET /modules` says `aiReport` true. | A new endpoint. |
| **U4, UI** (frontend lane, after the REST client is regenerated) | frontend | The UI Contrast results screen: a card per described element with the counts and the original and the three simulated colour pairs painted side by side from `items[].simulated`, a per-screen list from `screenList`, the requirement beside each ratio, the findings list, the AI summary with its preview; the texts of the new codes in every shipped locale (`docs/i18n.md`: the namespace `ui_contrast`, `ui_contrast.pointer_root`, `ui_contrast.state.*` with an `enumLabels` entry, `values.export_problem.*`, `values.vision_mode.*`, `values.size_class.*`, and `modules.name.ui_contrast`, a translated description as 0.5.1 says: proposals `UI contrast`, `Contraste da interface`, `Contraste de la interfaz`, `UIのコントラスト`, `UI 대비`, `界面对比度`, `介面對比度`, for the F10-style review); a clarification patch of `docs/i18n.md` is the frontend lane's. | Colour simulation in the browser; a colour picker. |
| **U5, samples and end-to-end** (infra lane) | infra | `make samples` also writes `ui-complete`, `ui-broken` and the wrapped zip, by script from 8.2 (and the invalid documents of 8.6); the sample expectations; the smoke of the full flow; the end-to-end UI test (run on each sample with each module, the findings against the expected codes, screenshots) and the plan for the test-only MCP tester. | Product code. |

Order and dependencies: the format is approved first; U1, then the infra samples script of U5 (it needs only this document), can run in parallel with the frontend's generated client after the REST minor is merged; U2 comes before the UI of U4 is wired to real numbers; U3 and the UI's AI panel come last. The coordinator adds the CHANGELOG, ROADMAP and `SECURITY.md` lines with each task and the contract bump (`docs/api.md`, the text rows "Texts the frontend must provide") with U1, and reconciles `docs/modules.md` candidate 6 on approval (UC-1, UC-11).
