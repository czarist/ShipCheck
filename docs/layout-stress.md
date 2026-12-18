# Layout export format and the Layout Stress module

| | |
| --- | --- |
| Version | **0.1.1** (format version **1**) |
| Status | **approved** by the owner with every recommended answer (LS-1 to LS-15, `DECISIONS.md`, Approvals); REST 0.8.0. B27 implements L1 (format and parse), B28 the rules and the AI summary. |
| Owner | backend lane (B23) |
| Consumers | backend (the implementing tasks of section 11), the sample exports of the infra lane, the Layout Stress screen of the frontend lane (the layouts drawn at their own resolutions), the AI summary |
| Module | id `layout_stress`, version `0.1.0`, `moduleApi` `0.1` (`docs/module-interface.md` 0.1.7) |
| Related | `docs/audio-cues.md`, `docs/performance-budget.md` and `docs/ui-contrast.md` (the models of this document; their strict reader, discovery, result channel and AI summary are reused, not redefined), `docs/module-interface.md`, `docs/api.md` ("Findings", "Param naming rules", the module result endpoint, the AI report operations), `docs/i18n.md`, `docs/modules.md` (candidate 7), `docs/manifest.md` (3.1, the parse profile), `SECURITY.md` ("Analyzed inputs", "AI"), `DECISIONS.md` #9, #10, #36, #41, #42, #49 |

"Must", "never" and "may" are normative. Only the backend lane edits this file. A change after approval bumps the version, and the coordinator opens follow-up tasks for the consumers.

## Changelog

| Version | Date | Change |
| --- | --- | --- |
| 0.1.0 | 2026-12-18 | First draft: the layout export format (exported element boxes per resolution, not screenshots, no running game) and its discovery, the integer geometry, the eight rules and the twelve finding codes, the result document, the AI summary, the generated sample pair, the decisions for the owner and the proposed delivery. |
| 0.1.1 | 2026-12-18 | Approved. B27 clarification of 2.6, no change of format: `textOverflow` and `scrolls` accept `false` on any element; only the value `true` is `invalid_value` (`textOverflow` on a kind other than `text`, `scrolls` without a `clip`). The module interface reference is 0.1.7. |

## 1. What this is, and where the exports are

A **layout export** is a file written by a game (or by a test harness that opens its screens at several resolutions) that lists, per **layout** (one screen state at one resolution and aspect ratio), the **viewport**, an optional **safe area**, and the **boxes of the UI elements** with their kind (`button`, `text`, `image`, `container`, `decor`), whether the player can interact with them, their parent, the rectangle in which they clip their children, their draw order and, for text, whether the engine itself reports that the text did not fit. The **Layout Stress module** (`layout_stress`) reads such exports from the input of a run and reports, per element and per layout, where the UI breaks: an element **outside the viewport** or the safe area, **clipped by its parent**, an interactive element **covered by or overlapping another** one, a **hit target too small**, and **text that overflows** its box.

It is candidate 7 of `docs/modules.md` ("UI Layout Stress Tester for Extreme Resolutions and Aspect Ratios"): "an inventory layout that places the Use button outside the clickable area at 21:9". The data is what any engine can export from its UI tree after it lays the UI out at a chosen resolution (8.7 gives guidance), so the module needs no engine knowledge and works on every engine and on `generic` (`DECISIONS.md` #10). There is no engine adapter and no capability.

**Why exported boxes and not screenshots, and not a running game** (decision LS-1, which the owner may overturn). Rendering a layout at 21:9 means running the game, which the rules forbid (`DECISIONS.md` #49: analyzing a build never executes its binaries); deciding from a picture where a button is would need segmentation and a new decoder for untrusted bytes, as `docs/ui-contrast.md` 1 explains. The boxes are what the layout engine computed: exact, deterministic integers, with the same kind of input as the four modules before (a strict JSON document of identifiers, integers, booleans and short strings), so every defence of `SafeJson` is reused. The producer (a script that starts the game headless at each resolution, or an editor tool) is the one that runs the game; the module only reads its output.

**What it does not do.**

- It does not execute, load or modify anything of the input, does not run the game, does not lay anything out and does not take screenshots (`DECISIONS.md` #49). It reads strings, integers and booleans.
- It does not decode any image, measure fonts or shape text. Whether text fits is **what the engine reports** (`textOverflow`, 2.6); the module has no font, no language and no locale to judge it by (LS-6).
- It does not guess what is interactive, what is decoration or what scrolls. **The game declares it**, element by element (2.6): `interactive` has no default, `decor` is a declared kind, `scrolls` is a declared property of a clipping container. There is no name matching and no model deciding it (LS-3).
- It does not authenticate an export. A producer that marks everything `decor`, or exports boxes the engine did not draw, passes the module. Findings say "the export shows"; the module is a tool for the developer who wants to find gaps, not a certificate (as `docs/ui-contrast.md` 1 says).
- It does not compose transforms. Boxes are **absolute rectangles in the viewport's pixel space**, already resolved by the producer (position, anchors, scale, rotation reduced to the axis-aligned bounding box); the module never multiplies a matrix (LS-2).
- It does not compare layouts with each other or keep a history. Two builds are two runs.
- It does not need AI. Every finding, severity and number is a rule.

### 1.1 Where the exports are

An export is a file **inside the input** (the folder, or the zip) whose **last path segment ends with `.layout-stress.json`** and has a non-empty stem (`inventory.layout-stress.json`; `.layout-stress.json` alone is not a candidate). The match is case-sensitive. A path with a segment `__MACOSX`, or whose last segment starts with `._`, is not a candidate. An export may be at **any depth**; no wrapper-folder rule applies.

**Discovery (rule LS1)** is exactly rule UC1 of `docs/ui-contrast.md` 1.1 (which is AC1 of `docs/audio-cues.md` 1.1 and PB1 of `docs/performance-budget.md` 1.1) with the suffix changed and the limit kept at **four**: the candidates are the entries of `InputFiles.entries()` and of `InputFiles.skippedEntries()` that match the name rule (a skipped entry's name is normalised as `docs/manifest.md` 2 does, a name that could not be a `location.path` matches nothing, two spellings of one path count once), the scan is linear in the number of entries, and:

| Candidates | Result |
| --- | --- |
| none | The module does not apply (1.2). The row is `skipped`, nothing is emitted, there is no result document. |
| one to four | Each is read and judged (sections 2 to 4), in the ordinal order of the path. |
| more than four | The first four are judged; one finding `layout_stress.exports_not_analyzed` (`medium`) says how many there were (`maxExports` 4, `exportsTotal`). |
| a candidate that is only a skipped entry | `layout_stress.export_invalid` with `layoutProblem` `unreadable` and `layoutPointer` `""` (state `invalid`). It counts among the four. |
| an inventory candidate whose **read fails** | The same finding (`unreadable`): an `IOException`, a size that differs from the inventory's, or any exception except the cancellation of the run. Only that export is lost; the others are judged and the result document is written. |

Four exports per run (one per screen group, theme or build configuration) keep the result document inside the 64 KiB of the result channel (5.2) and the work inside the module's time budget. One export holds up to 120 layouts, so the usual case (a handful of screens at a handful of resolutions) is **one** file.

**Relation to other modules.** None (`docs/module-interface.md`, M6): `build_integrity` sees an export as an ordinary file, and an export is never a manifest candidate. An export, a UI export of `ui_contrast`, a log of `audio_cues`, a capture of `performance_budget` and a recording of `input_sequence` may be in the same input; each module finds its own files.

### 1.2 When the module runs

`appliesTo` is true when the input is a `folder` or a `zip` and **at least one candidate exists**. Otherwise the row is `skipped` and nothing is emitted: a run on a build with no layout export gets no Layout Stress finding at all. The optional `moduleIds` member of the run request (REST 0.4.0) already lets a user run `["layout_stress"]` alone. **No change to that member or to any existing contract is needed** (section 10, LS-13). A module that is named and finds no export keeps its `skipped` row, as IS-2 settled.

`selfCheck` (start-up) parses a constant two-layout export with `SafeJson`, runs the rules of section 4 on it and compares the findings with constants (one element outside the viewport, one clipped, one pair overlapping); a failure makes the module `unavailable`, explained in the local log. It reads nothing outside the program.

## 2. The export format

### 2.1 The JSON profile

An export is one JSON document, [RFC 8259](https://www.rfc-editor.org/rfc/rfc8259), read with **the strict profile of `docs/manifest.md` 3.1, unchanged**, and with the reader that the other four formats use (`SafeJson` of `io.shipcheck.backend.module.parse`): UTF-8 decoded by a decoder that reports what it cannot decode (one leading byte order mark skipped; UTF-16/UTF-32 marks, NUL bytes, invalid sequences and escaped lone surrogates are `encoding`), exactly JSON syntax (`syntax`, with `location.line`; an empty document is `syntax` on line 1; a top-level value that is not an object is `wrong_type`), 1-based line numbers, duplicate member names refused at every level (`duplicate_key`), strings counted in code points (more than 1024 is `too_long`; a control character is `invalid_value`) and numbers delivered as **text**, never converted before they are checked. No second parser exists, and **no number of the format has a fraction**.

**Integers.** Every number of an export is an integer, written as digits with an optional leading minus **on the members that allow a negative value** (`x`, `y`, `z`, the same two of a `clip`): no fraction, exponent, plus sign, leading zero or `-0`, at most 16 characters (checked on the text, then converted exactly). A plus sign (`+1`) is not valid JSON and is `syntax`, as for every number of the reader; a number the reader delivers but that breaks the grammar (`1.0`, `1e3`, `007`, `-0`, a minus where none is allowed) is `invalid_value`; a value inside the grammar but outside the range of its member is `invalid_value`; a non-number where a number is expected is `wrong_type`. Inside an `x-` member a number is skipped unread (up to 1000 characters; longer is `too_long`).

**Booleans.** `interactive`, `scrolls` and `textOverflow` are the JSON literals `true` and `false` (the reader already tokenizes them); anything else is `wrong_type`.

### 2.2 Top level

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `format` | string | yes | Exactly `shipcheck.layout-stress`. Else `invalid_value` (missing: `missing_member`). |
| `formatVersion` | integer | yes | Exactly `1`. Another non-negative integer is `unsupported_version`; a non-integer is `wrong_type`; missing is `missing_member`. |
| `export` | object | no | Labels, 2.3. |
| `layouts` | array of objects | yes | The layouts, 2.5. 1 to 120 (`invalid_value` if empty, `too_many_items` over 120). |
| `x-...` | any | no | Accepted and ignored, for a producer's own notes, **only in the top-level object, in a layout object and in an element object**; in `export`, `viewport`, `safeArea` and `clip` it is `unknown_member` like any other unknown name. It still counts for the limits and for the duplicate-name rule. |

Any other member is `unknown_member` (the same rule holds in every object of this format, with the `x-` exception stated for the three objects above). **`format` and `formatVersion` are checked first**, as in the other modules: a wrong or missing one is that one finding and the read ends.

### 2.3 `export` (all members optional)

| Member | Type | Rule |
| --- | --- | --- |
| `name` | string | 1 to 120 code points. A label for the UI ("Inventory and HUD"). |
| `engine` | string | 1 to 120 code points. Free text. No rule uses it. |
| `build` | string | 1 to 120 code points. Free text. No rule uses it; the UI shows it. |

All three are plain, untrusted text. A string outside the length is `invalid_value`; any other member is `unknown_member`.

### 2.4 Identifiers

A **screen id** and an **element id** are strings matching `^[A-Za-z0-9][A-Za-z0-9_./:-]{0,63}$` (up to 64 ASCII characters: a scene path such as `Inventory/Panel/UseButton` fits). The ids are only compared and shown: nothing in an export is used as a path. Element ids are unique **inside their layout** (`duplicate_name`, pointer of the second one; any other string is `invalid_value`).

### 2.5 Layouts

A **layout** is one screen state laid out at one resolution. Each element of `layouts` is an object:

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `screen` | string | yes | The screen id, 2.4. The same screen appears once per resolution. |
| `viewport` | object | yes | `{ "width": W, "height": H }`, both integers **1 to 32768** (`invalid_value` outside; a missing one is `missing_member` with the pointer of that member; any other member `unknown_member`). The visible area is the rectangle `[0, W) x [0, H)` in pixels, origin at the top-left, y growing downward. |
| `safeArea` | object | no | `{ "x", "y", "w", "h" }`, integers with `w` and `h` of 1 or more, **inside the viewport** (`x >= 0`, `y >= 0`, `x + w <= W`, `y + h <= H`; else `invalid_value`, the pointer of the member that breaks it, as for `viewport`: `x` or `y` when negative, `w` when under 1 or when `x + w > W`, `h` likewise with `y + h > H`). The region in which the game promises that important UI stays (a TV's title-safe area, the area clear of a notch). Absent means there is none and the rule of 4.4 does not run. |
| `elements` | array of objects | yes | The elements, 2.6. May be empty. At most **1000** per layout and **10000** in the whole export (`too_many_items`, pointer of the `elements` array of the layout in which a total passes its cap), and at most **256 interactive elements** per layout (`too_many_items`, same pointer): the overlap rule of 4.6 compares pairs, and 256 bounds it. |

Any other member is `unknown_member`. **The layout is identified by its `screen`, `width` and `height`**: two layouts of the same screen with the same viewport are `duplicate_name` (pointer `/layouts/i/screen` of the second one). The module attaches no meaning to the id or to the ratio: 16:9, 21:9, 4:3, 9:16 and 800x600 are all layouts. A state that changes boxes (a dialog open, a language with longer strings) is exported as another screen id.

### 2.6 Elements

| Member | Type | Required | Rule |
| --- | --- | --- | --- |
| `id` | string | yes | The element id, 2.4. |
| `kind` | string | yes | `button`, `text`, `image`, `container` or `decor` (else `invalid_value`). **There is no default** (LS-3). `decor` is background, parallax art, a vignette or a frame: counted, **never judged**, and it may not be interactive. |
| `interactive` | boolean | yes | Whether the player can click, tap or select the element. **There is no default**, so a producer cannot forget it and have its buttons silently not judged. Any kind but `decor` may be interactive (a clickable panel is an interactive `container`; a link is an interactive `text`); `true` on a `decor` is `invalid_value`. |
| `x`, `y` | integer | yes | The top-left corner of the element's box in viewport pixels, **-1000000 to 1000000** (negative is legal: that is how an element is off the left or the top). |
| `w`, `h` | integer | yes | The size of the box, **1 to 1000000**. The box is the half-open rectangle `[x, x + w) x [y, y + h)`: it covers `w * h` pixels, and two boxes that only touch share no pixel. |
| `z` | integer | no | The draw order, **-1000000 to 1000000**, default 0. A higher value is drawn above a lower one; equal values are drawn in the order of the document, the later one above (the order of an engine's sibling list). |
| `parent` | string | no | The id of the element that contains this one, which must be an **earlier** element **of the same layout** (`invalid_reference` otherwise, also for itself and for an id that does not exist; pointer of the member). An element has at most **16 ancestors** (the chain of its parents, not counting itself; `too_deep`, pointer of the `parent` member of the element that would have a 17th). No parent: the element hangs from the screen. |
| `clip` | object | no | `{ "x", "y", "w", "h" }`: the rectangle (absolute, viewport pixels) to which this element **clips its descendants**; `x` and `y` as above, `w` and `h` **0 to 1000000** (a zero size clips everything, which is a real producer bug and is judged). Any kind may declare it. It never changes the element's own box: a box is judged against the clips of its **ancestors**, not its own. |
| `scrolls` | boolean | no | Default `false`. `true` declares that the content under this clip moves (a scroll list, a carousel): the descendants of a scrolling clip are **expected** to be partly or wholly outside it, and are not judged for position (4.3). Only `true` needs a `clip` (`invalid_value` without); `false` is accepted without one. |
| `textOverflow` | boolean | no | Default `false`. `true` is the engine's own report that the text did not fit its box (truncated, ellipsized, wrapped past the box or shrunk by auto-fit). Only `true` is limited to `kind` `text` (`invalid_value` on any other); `false` is accepted on any kind. |

Any other member is `unknown_member`. A missing required member is `missing_member`, so a producer cannot forget a box and be judged on a default.

**Why `textOverflow` is a flag from the engine and not a measurement** (LS-6). The module cannot lay text out: it has no font, no shaping, no hyphenation and no language, and the same string needs a different width in `pt-BR` and `ja`. Only the engine that drew the text knows whether it fit, and every engine can say so cheaply (Unity `TMP_Text.isTextOverflowing`, Godot `Label.get_total_character_count` against `get_visible_characters`, an HTML `scrollWidth > clientWidth`; engine names are examples, not an API of this format). An absent flag is `false`, so a producer that does not report overflow gets no overflow findings and nothing else changes; a rule that **invents** a number of characters would produce false findings in every language but the producer's.

**Hierarchy** exists for three things only: clips (4.3), the exemption of a scroll list (2.6, 4.3) and the pairs the overlap rule ignores (an element and its own ancestors, 4.6). Positions are **never** relative to a parent: `x` and `y` are always viewport pixels (LS-2).

### 2.7 Normalisation and limits

Done once, when the document is read; the rules see integers only (D5). For each element the reader computes, in one pass, because a parent always comes first:

| What | Rule |
| --- | --- |
| Box | `B = (x, y, w, h)`; area `A = w * h` (at most 10^12, in 64 bits). |
| Inherited clip `C` | `none` for an element without a parent. Otherwise `C(e) = C(p)` when the parent `p` has no `clip`, and `C(p)` intersected with the `clip` of `p` when it has one (the intersection of rectangles, empty when they share no pixel). |
| `underScroll` | `true` when any ancestor has a `clip` and `scrolls` (computed as `underScroll(p)` or `p.scrolls`). |
| Judged | `kind` is `button`, `text` or `image`, or it is a `container` with `interactive` `true`. A `container` that is not interactive is structure (a panel, a list): never judged, but it clips. `decor` is never judged. |

Constants of the module version for the parser (never dependent on memory, disk or time). A violation is `export_invalid` with the `layoutProblem` shown; a limit is a refusal, not a truncation.

| Limit | Value | `layoutProblem` |
| --- | --- | --- |
| File size | **8 MiB** (8388608 bytes), as the other formats. Checked from the inventory's `sizeBytes` before reading and again on the bytes read. | `too_large` |
| Nesting depth | 6 (the top-level object is 1, `layouts` 2, a layout object 3, `elements` 4, an element object 5, a `clip` object or an `x-` value inside an element 6) | `too_deep` |
| Layouts per export, elements per layout, elements per export, interactive elements per layout | 120, 1000, 10000, 256 | `too_many_items` |
| Ancestors of an element | 16 | `too_deep` |
| Any string, any member name | 1024 code points (an id is at most 64, a label 120) | `too_long` |
| Reported content-level violations | 20, then one more finding `more_problems` (pointer `""`) and the read ends | `more_problems` |

**The element cap is reachable and the file cap is the fallback.** An element takes about 100 bytes (`{"id": "e1234", "kind": "button", "interactive": true, "x": 100, "y": 100, "w": 80, "h": 40},`), so 10000 elements are about 1 MB: a compact export reaches the **element cap** long before the 8 MiB, and an export padded with `x-` notes reaches the 8 MiB first (`too_large`).

**Memory.** As `docs/ui-contrast.md` 2.8, measured against what `SafeJson` does: the peak is about 5N bytes for the largest file (40 MiB); an element is held as primitives (the box, `z`, the clip and the inherited clip as 12 ints, the parent as an index, three flags, a kind) and its id, at most 10000 of them, **about 3 MB**; no tree is ever built, the decoded text is released before the next file is opened, and a file is read, judged and released before the next one is opened. The memory test of the implementing task is sized from this arithmetic (a child JVM with a capped heap and a control run with a smaller one that must fail). **Time:** linear in the elements plus the pair tests of 4.6, which are bounded (4.9); the module checks cancellation before each file, every layout and every 8192 tokens, and never reads a clock.

### 2.8 How a document is read, and how it fails

Steps 1 to 7 of `docs/input-sequence.md` 3.8, as `docs/audio-cues.md` 2.9 and `docs/ui-contrast.md` 2.9 apply them, with these changes only: the file is read with `InputFiles.readUpTo(entry, 8 MiB + 1)`; a failed read is `unreadable` with pointer `""`; token-level errors end the read at the first one; `format` and `formatVersion` are checked before the content (a version 2 export with 10001 elements is one `unsupported_version`, never `too_many_items`); content-level errors (`unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `too_many_items`, `too_deep` of a parent chain) are collected in one reading in document order, up to 20 and then `more_problems`; the pointer is an RFC 6901 pointer cut at 128 characters; with any finding the export is **not used** (state `invalid`, no rule runs, because a partly wrong export would give confident but wrong results); the stored order of the findings of one file is by `location.line`, then by their params as sorted JSON. A reference needs no second pass: a `parent` must name an earlier element, so it is resolved against the ids already read.

## 3. The arithmetic

Everything of this section is **integer arithmetic in 64 bits**, so that the same bytes give the same numbers on every machine (D1, D5). No `double` takes part in a decision, and there is no square root, no trigonometry and no table.

### 3.1 Rectangles

A rectangle `R = (x, y, w, h)` is the half-open set `[x, x + w) x [y, y + h)`; its **area** is `w * h` (0 when `w` or `h` is 0). The **intersection** of two rectangles has `x' = max(x1, x2)`, `y' = max(y1, y2)`, `x'' = min(x1 + w1, x2 + w2)`, `y'' = min(y1 + h1, y2 + h2)` and is the rectangle `(x', y', x'' - x', y'' - y')` when `x'' > x'` and `y'' > y'`, and **empty** (area 0) otherwise. Every coordinate is within +-2,000,000 and every area within 10^12, so every product of the rules below (an area times 1000) is at most 10^15, far inside 64 bits.

### 3.2 Permille, rounded down and never up

A part `p` of a whole `A` (`1 <= p <= A`, `A > 0`) is reported in **permille** as `floorDiv(1000 * p, A)`, then **limited to the range the code states** (`1 to 999` for a part that is partial, `1 to 1000` where the whole is also possible). The floor and the limit mean that a 0.04 percent sliver is reported as 1, not 0, and a 99.99 percent overhang as 999, not 1000: **a figure never says "none" or "all" when it is not**. Every comparison of a part with a threshold is done on the integers (`2 * min < M`, `10 * I >= m`), never on a rounded figure.

### 3.3 The level and the properties

| Level in force | Minimum hit target (`minTargetPx`) |
| --- | --- |
| `AA` (default) | 24 |
| `AAA` | 44 |

The two values are the target sizes of WCAG 2.2: success criterion 2.5.8 "Target Size (Minimum)", level AA, **24 by 24 CSS pixels**, and 2.5.5 "Target Size (Enhanced)", level AAA, **44 by 44** (LS-4). One backend property (`shipcheck.layout-stress.level`, read like `shipcheck.ui-contrast.level`: a system property or `application.properties`, not an environment variable; tests set them) selects the row: `AA` or `AAA`, default `AA`; any other value stops the start with an error that names the property. It is a **quality bar** of `docs/module-interface.md` D7 (0.1.6): the value in force is in every `target_too_small` finding (`requiredPx`) and in the result document's `thresholds`. The **definitions** of the rules and the constants of 4.8 are not properties.

**The unit is the producer's pixel at that layout.** A target of 24 px is 24 pixels of the layout's own viewport; the module does not convert by density or by the physical size of a screen (LS-4, 4.10). A producer that wants the minimum judged in a physical measure exports its boxes at the resolution that a real device has.

## 4. The rules

The module reads names, boxes and flags. It runs on the `analyze` of `docs/module-interface.md`: deterministic, no randomness, no environment, no network, no AI, no clock. The same input bytes, module version and configuration give the same findings in the same canonical order (D1). Text is compared as code points (D4).

### 4.1 Steps

| Rule | Step | Emits |
| --- | --- | --- |
| LS1 | Find the candidates (1.1) and keep the first four. | `exports_not_analyzed` |
| LS2 | Read and validate each (section 2). An export with a problem ends here. | `export_invalid` |
| LS3 | Normalise (2.7), classify the elements, note an export with no judged element. | `export_empty` |
| LS4 | Position of each judged element: the viewport, the safe area and the clips of its ancestors (4.3, 4.4). | `element_offscreen`, `element_outside_viewport`, `element_outside_safe_area`, `element_clipped` |
| LS5 | Hit target size and text overflow of each judged element (4.5, 4.7). | `target_too_small`, `text_overflow` |
| LS6 | Pairs of interactive elements: overlap and covering (4.6). | `interactive_overlap`, `interactive_covered` |
| LS7 | Keep at most 200 element findings per export (4.9). | `findings_truncated` |
| LS8 | Write the result document (5.2). | |

LS4 to LS6 run once per layout of an export that is `ok`, on its own elements. An export with no judged element is `empty` and gets LS3's finding only.

### 4.2 Severities

Three codes (`element_offscreen`, `element_outside_viewport`, `element_clipped`) share one severity rule, which is the module's idea of what hurts a player:

- **`high`** when the element is **interactive** and at least **half of it** is lost (`permille >= 500`; an element wholly outside counts as 1000). A button that a player cannot press is a defect that blocks play.
- **`medium`** otherwise: text, an image or a button that is only slightly off.

`text_overflow` has no permille and its own rule: `high` if and only if the element is interactive, `medium` otherwise (a label that cannot be read in a button is a button the player cannot understand). `element_outside_safe_area`, `interactive_overlap` and `target_too_small` (partly) have their own rule below. The constants (500, the half) are part of the module version (4.8). **The AI never decides a severity** (LS-7).

### 4.3 Position: the viewport and the clips (LS4)

For each **judged** element that is **not `underScroll`** (an element under a scrolling clip is **expected** to leave it: the scroll container, which is judged like any element, is where position is checked, and the content is exempt, LS-5). With the box `B` and its area `A`, `V = (0, 0, W, H)` the viewport and `inV = area(B ∩ V)`:

| Condition | Finding |
| --- | --- |
| `inV = 0` | **`layout_stress.element_offscreen`**: the box has no pixel in the viewport. Params `screenId`, `viewportWidthPx`, `viewportHeightPx`, `elementId`. Severity by 4.2 with permille 1000. |
| `0 < inV < A` | **`layout_stress.element_outside_viewport`**: part of the box is outside. `outsideViewportPermille = clamp(floorDiv(1000 * (A - inV), A), 1, 999)`. Severity by 4.2. |
| `inV = A`, and the layout has a `safeArea S` with `inS = area(B ∩ S) < A` | **`layout_stress.element_outside_safe_area`** (4.4). |

**The clip rule.** When the element has an inherited clip `C` (an ancestor clips), `inC = area(B ∩ C)`; when `inC < A`, **`layout_stress.element_clipped`**: `clippedPermille = clamp(floorDiv(1000 * (A - inC), A), 1, 1000)` (1000 when none of the box is inside the clip, as when a button sits outside the panel that holds it). Severity by 4.2. This is independent of the first three rules: a button that is outside the viewport **and** outside its panel has both findings, which name different causes (the screen does not hold it, the parent does not show it). An element with no ancestor clip is never `element_clipped`.

The three viewport rows are **exclusive** (an element wholly outside is not also partly outside, and one that is partly outside is not also judged against the safe area, because the first finding already says it is not where it should be). A `decor` element and a non-interactive container are never judged: **a background that bleeds past the screen edge on purpose is `decor`** (8.2).

### 4.4 The safe area (LS4)

When the layout declares a safe area `S` and a judged, non-`underScroll` element is entirely inside the viewport but not entirely inside `S`, **`layout_stress.element_outside_safe_area`** (`medium`, always: the element is on screen, only where the producer promised it would not be): `outsideSafeAreaPermille = clamp(floorDiv(1000 * (A - inS), A), 1, 1000)`. Its params are `screenId`, `viewportWidthPx`, `viewportHeightPx`, `elementId` and `outsideSafeAreaPermille`. A layout with no `safeArea` has no such finding.

### 4.5 Hit targets (LS5)

For each **judged interactive** element (also under a scroll: its size is its own), with `m = min(w, h)` and `M` the minimum of the level in force (3.3): when `m < M`, **`layout_stress.target_too_small`**, params `screenId`, `viewportWidthPx`, `viewportHeightPx`, `elementId`, `widthPx`, `heightPx`, `requiredPx`. Severity **`high`** when `2 * m < M` (under half the minimum), `medium` otherwise. The module judges the **declared box** `w` and `h`, not the visible part: the part that is lost is the business of 4.3 (a button that is half outside has `element_outside_viewport`, and is not also "too small" because of it).

### 4.6 Overlap and covering (LS6)

The question is whether a player can reach each interactive element. For each layout, take the **candidates**: judged interactive elements whose **visible region** `Vis(e) = B ∩ V ∩ C` (the box clipped to the viewport and to the inherited clip, `C` ignored when none) **is not empty**. (An element with no visible pixel is already `element_offscreen` or `element_clipped`: it is not compared.) Each element of the document is a candidate at most once, so there are at most **256** of them (2.5).

For every pair `(i, j)` of candidates in document order (`i` before `j`), **skipping a pair in which one element is an ancestor of the other** (a button inside a clickable panel is not a conflict; an element has at most 16 ancestors, 2.6), let `I = area(Vis(i) ∩ Vis(j))` and `m = min(area(Vis(i)), area(Vis(j)))`. The pair is a **conflict** when `I > 0` and `10 * I >= m` (the overlap is at least **10 percent of the smaller visible region**: a hairline of a few pixels from padding is not reported, which is the constant `overlapMinPercent` of 4.8). A conflict is one of:

- **`layout_stress.interactive_covered`** (`high`) when the lower of the two (by `z`, then by the document order, 2.6) has **its whole visible region inside the other's** (`I = area(Vis(lower))`): the lower element is unreachable if the upper one takes the click. Params `screenId`, `viewportWidthPx`, `viewportHeightPx`, `elementId` (the lower), `coveringElementId` (the upper).
- **`layout_stress.interactive_overlap`** (`medium`) otherwise: `elementId` is the earlier element of the document and `otherElementId` the later, with `overlapPermille = floorDiv(1000 * I, m)` (100 to 1000), and the same layout params.

One finding per pair; no pair is reported by both codes. **The module does not know whether the upper element is opaque, transparent to the pointer or consumes the click** (a transparent hit-box over a button would be a false `covered`); that is the producer's to state by what it exports (an element that does not take clicks is `interactive` `false`) and a known limit (4.10).

### 4.7 Text overflow (LS5)

For each judged element with `textOverflow` `true` (which only a `text` can have): **`layout_stress.text_overflow`**, params `screenId`, `viewportWidthPx`, `viewportHeightPx`, `elementId`; severity by 4.2 (`high` if the text is interactive). The layout is the one at which the engine reported it, so `en` at 1920x1080 and `de` at 1280x720 are two layouts with their own screen ids (2.5).

### 4.8 Constants

A **constant** is how a quantity is measured or how much is enough; it is part of the module version, and a change of it is a change of the rules and bumps the module's minor version (D7).

| Constant | Value |
| --- | --- |
| Geometry | 3.1 and 3.2: half-open rectangles, permille floored and limited |
| Judged | `button`, `text`, `image`, and interactive `container`; not `decor`, not a non-interactive `container` |
| High severity | interactive and permille >= 500 (4.2); `covered` always `high`; `target_too_small` `high` under half the minimum |
| Requirements | 3.3 (the level is a property; the minimum of a level is a constant): 24 and 44 |
| Overlap | at least 10 percent of the smaller visible region (`overlapMinPercent` 10) |
| Exports judged, findings per export | 4, 200 |
| Described layouts and elements per layout in the result | 8, 4 |
| Limits of the format | 120 layouts, 1000 elements per layout, 10000 per export, 256 interactive per layout, 16 ancestors per element |

### 4.9 Bounded findings (LS7), bounded work, and properties

**Findings.** An export can have thousands of failing elements and tens of thousands of overlapping pairs, and the results screen and the database are not made for that. At most **200 element findings per export** are emitted: when there are more, they are chosen by severity (`high` first), then by code (in the order `element_offscreen`, `element_outside_viewport`, `element_clipped`, `element_outside_safe_area`, `interactive_covered`, `interactive_overlap`, `target_too_small`, `text_overflow`), then by the order of the document (layout, then element, a pair at its first element), and **one finding `layout_stress.findings_truncated`** (`medium`, `location.path` the export) says `maxFindings` 200 and `findingsTotal` (how many there would have been). The counts of the result document (5.2) are complete either way.

**Work.** One pass over the elements of each layout (a few integer operations each), plus the **pair tests of LS6**: at most 256 candidates per layout, so at most `256 * 255 / 2` = **32640 pairs** per layout, and since an export has at most 10000 elements, at most 39 layouts can be full (39 * 256 = 9984 elements), so **at most 1273080 pair tests** per export (39 * 32640 = 1272960, plus 120 for the 16 interactive elements left over in a 40th layout), each an intersection (about 20 operations) and, only for a pair that conflicts, a walk up at most 16 ancestors. **At most about 50 million integer operations per export**, whatever the boxes are, so a hostile export cannot be quadratic over the whole file (the quadratic part is bounded by 256 per layout). There is no sort of the input, no lookup but the id-to-index map of one layout, and no regular expression over file text (the identifier grammar is matched by a hand-written scanner, on strings of at most 64 characters).

- An **aggregate limit** that stopped the ingestion marks the input incomplete and the core skips every module but `core` (`core.files_limit_exceeded`, `core.bytes_limit_exceeded`). A per-entry skip is `unreadable` (1.1). A zip's wrapper folder changes only the prefix of paths.
- The module calls `cancellation().throwIfCancelled()` before each file, before each layout and at least every 1000 pair tests. Nothing depends on the clock; the 300 second budget of the module is a backstop that a legal input does not reach.
- **Determinism (D1).** The same export bytes, module version and `level` give the same findings and result document, byte for byte, whatever the locale, time zone or thread count. No `double` takes part in a decision.

### 4.10 Known limits

Known and **not** fixed in 0.1.0; a finding never claims more than the export shows.

- **The export is the game's claim.** The module cannot know that the boxes are the ones on screen, that an element is visible, that a transform, an animation, a shader or a camera moves it, or that an element declared `decor` or `scrolls` does not need to be reachable. A game that declares everything `decor` has no findings. Review the declarations, not only the findings.
- **One resolution is one layout.** The module judges the layouts it is given; it does not generate resolutions and does not know which ones a player has. A game that exports 16:9 only has no 21:9 findings: the **matrix of resolutions** (8.7) is the producer's, and a missing resolution is invisible to the module.
- **Axis-aligned boxes in pixels.** A rotated or skewed element is its bounding box (the producer reduces it); an element that is a circle or an irregular hit shape is judged as its box. A clip is a rectangle (no rounded or masked clip).
- **Scroll content is not judged for position** (4.3): a scrolling list that cannot reach its last item, or that is wider than its container with no way to move, is invisible to the module (LS-5).
- **A hit target is its declared box.** The module does not know that the real hit area is larger or smaller than the drawn box, and it does not apply the spacing exception of WCAG 2.5.8 (a small target with enough room around it): the finding says the box is small, and the developer decides. The minimum is in the layout's own pixels (3.3), so the same 24 px is a different physical size on a phone and on a 4K television.
- **Covering is geometry and `z`.** The module does not know opacity, pointer transparency, modal blocking or which element consumes a click (4.6).
- **Text overflow is the engine's report** (2.6, LS-6): no flag means no finding, and the module cannot say whether a string would fit in another language.
- **Safe area is a rectangle** the producer chose; the module does not know the platform's real safe area.
- **No fix is computed.** The module does not say where to move an element or what size to give it (a candidate addition: a deterministic suggestion of the nearest position that fits, LS-14).
- **Screenshots.** Not read (LS-1).

## 5. What the module outputs

### 5.1 Findings

The catalogue (severities, params, locations) will be the section "`FindingCode` catalogue (module `layout_stress`)" of `docs/api.md`, merged by the first implementing task as the next minor of the REST contract. **The number is proposed and the coordinator assigns it** (`docs/ui-contrast.md` proposes 0.7.0 for its own; the module that merges second takes the next one, section 11). `location.path` is the export's inventory path (with the wrapper folder of a zip), `location.line` is `null` except for `export_invalid` with `syntax`, the excerpt is always `null`.

| Code | Severity | Params | Rule |
| --- | --- | --- | --- |
| `layout_stress.export_invalid` | `high` | `layoutProblem`, `layoutPointer` | LS2 |
| `layout_stress.export_empty` | `medium` | none | LS3 |
| `layout_stress.exports_not_analyzed` | `medium` | `maxExports`, `exportsTotal` (`location.path` `null`) | LS1 |
| `layout_stress.element_offscreen` | `medium`, `high` | `screenId`, `viewportWidthPx`, `viewportHeightPx`, `elementId` | LS4 |
| `layout_stress.element_outside_viewport` | `medium`, `high` | the four above, `outsideViewportPermille` | LS4 |
| `layout_stress.element_outside_safe_area` | `medium` | the four above, `outsideSafeAreaPermille` | LS4 |
| `layout_stress.element_clipped` | `medium`, `high` | the four above, `clippedPermille` | LS4 |
| `layout_stress.interactive_overlap` | `medium` | `screenId`, `viewportWidthPx`, `viewportHeightPx`, `elementId`, `otherElementId`, `overlapPermille` | LS6 |
| `layout_stress.interactive_covered` | `high` | `screenId`, `viewportWidthPx`, `viewportHeightPx`, `elementId`, `coveringElementId` | LS6 |
| `layout_stress.target_too_small` | `medium`, `high` | the four of `element_offscreen`, `widthPx`, `heightPx`, `requiredPx` | LS5 |
| `layout_stress.text_overflow` | `medium`, `high` | the four of `element_offscreen` | LS5 |
| `layout_stress.findings_truncated` | `medium` | `maxFindings`, `findingsTotal` | LS7 |

**Param typing and naming** (`docs/api.md`, "Param naming rules"; `docs/module-interface.md` R5, R6). No param ends in `Count`; a unit is in the name (`...Px`: pixels; `...Permille`: a part times 1000, an integer); a limit in force is always a param beside the value it limits (`requiredPx` beside `widthPx` and `heightPx`, `maxExports` beside `exportsTotal`, `maxFindings` beside `findingsTotal`); no param is an array, a float or a sentence. None of the **new** names exists yet in `docs/api.openapi.yaml`. **Six params are shared with `docs/ui-contrast.md` 5.1 with the same type and meaning** (R6): `screenId` and `elementId` (strings matching 2.4), `maxExports` (1 or more), `exportsTotal` (5 or more), `maxFindings` (1 or more) and `findingsTotal` (201 or more); whichever module merges first declares them, the second reuses them. **New, 13:** `layoutProblem` (an enum of **16 values**: `syntax`, `encoding`, `too_large`, `too_deep`, `too_many_items`, `too_long`, `duplicate_key`, `unknown_member`, `missing_member`, `wrong_type`, `invalid_value`, `duplicate_name`, `invalid_reference`, `unsupported_version`, `unreadable`, `more_problems`: the values of `docs/ui-contrast.md`'s `exportProblem` plus `invalid_reference`; **it is its own param because R6 gives one name one set of values**, and `exportProblem` has 15, so `values.layout_problem.<value>` needs its own texts), `layoutPointer` (string, at most 128 characters), `viewportWidthPx` and `viewportHeightPx` (integers 1 to 32768), `otherElementId` and `coveringElementId` (strings matching 2.4), `outsideViewportPermille` (1 to 999), `outsideSafeAreaPermille` (1 to 1000), `clippedPermille` (1 to 1000), `overlapPermille` (100 to 1000), `widthPx` and `heightPx` (1 to 1000000), `requiredPx` (24 or 44). (The "ten percent" of 4.6 makes 100 the floor of `overlapPermille`: `10 * I >= m` is `floorDiv(1000 * I, m) >= 100`.) **Two params have one meaning in every code that uses them:** `elementId` is the element the finding is about (for `interactive_overlap` the earlier of the pair, for `interactive_covered` the covered one), and `screenId` with the two viewport params names the layout.

No finding carries a sentence; ids are data bounded by the format, never text.

### 5.2 The result document (`layout_stress.summary/1`)

Findings say what is wrong and nothing about what was fine, and the UI needs the boxes to draw the layout at each resolution. The module writes one small document through the result sink (`docs/module-interface.md` 0.1.4) for every run in which it runs and ends `completed`, also when every export is invalid. It is the `document` member of `GET /runs/{runId}/modules/{moduleId}/result`; the schema name is not a member of it. The **complete documents of the two samples are in 8.3 and 8.4**; shortened, one export with one described layout and one described element:

```json
{
  "exportsTotal": 1,
  "exportsAnalyzed": 1,
  "thresholds": { "level": "AA", "minTargetPx": 24, "overlapMinPercent": 10 },
  "exports": [ {
    "path": "layouts.layout-stress.json", "state": "ok",
    "export": { "name": "Inventory and HUD, stressed", "engine": null, "build": null },
    "layoutsTotal": 4, "elementsTotal": 21, "judgedElements": 16, "interactiveElements": 11,
    "decorElements": 2, "failingElements": 11,
    "byRule": { "offscreen": 1, "outsideViewport": 2, "outsideSafeArea": 1, "clipped": 1,
                "overlap": 1, "covered": 1, "tooSmall": 2, "textOverflow": 1 },
    "layouts": [ {
      "screenId": "inventory", "width": 3440, "height": 1440,
      "safeArea": { "x": 120, "y": 0, "w": 3200, "h": 1440 },
      "judged": 4, "failing": 3, "itemsOmitted": 0,
      "items": [ { "id": "use_button", "kind": "button", "interactive": true,
                   "x": 3400, "y": 1040, "w": 180, "h": 56, "issueBits": 10 } ]
    } ], "layoutsOmitted": 0
  } ]
}
```

| Member | Meaning |
| --- | --- |
| `exportsTotal`, `exportsAnalyzed` | The exports found, and how many were judged (`min(total, 4)`). |
| `thresholds` | The level in force and what it gives (3.3) and the overlap constant (4.6), as integers (`level` is the one string). |
| `exports` | One entry per judged candidate, in the ordinal order of the path. |
| `path`, `state` | The inventory path (untrusted text, shown as plain text in a bidi isolate); `ok` (read, valid, at least one judged element), `empty` (valid, no judged element), `invalid` (a finding of LS2, or a skipped file). |
| `export` | `{ name, engine, build }`, each a string or `null`; `null` for an `invalid` export. Untrusted text, at most 120 code points each. |
| `layoutsTotal`, `elementsTotal`, `judgedElements`, `interactiveElements`, `decorElements` | The sizes of the export. |
| `failingElements` | How many judged elements are **named by a finding** as `elementId`, `otherElementId` or `coveringElementId` (so both elements of an overlapping or covering pair count), also when LS7 dropped the finding. |
| `byRule` | How many **findings** each rule has, complete also when LS7 dropped some: `offscreen`, `outsideViewport`, `outsideSafeArea`, `clipped`, `overlap` and `covered` (the last two count **pairs**), `tooSmall`, `textOverflow`. |
| `layouts` | At most **8** layouts: first those with a failing element, then the others, each group in the order of the export; `layoutsOmitted` counts the rest. `[]` for `empty` and `invalid`. |
| layout `screenId`, `width`, `height`, `safeArea` | The layout and its viewport; `safeArea` is `{ x, y, w, h }` or `null`. |
| layout `judged`, `failing` | Judged elements, and judged elements named by a finding (as for `failingElements`). |
| layout `items`, `itemsOmitted` | At most **4** failing elements, in the order of the document, each `{ id, kind, interactive, x, y, w, h, issueBits }`; `itemsOmitted` counts the rest. `[]` for a layout with none. Elements without a finding are counted, not described (the UI draws the failing ones over an outline of the viewport and the safe area). |
| item `issueBits` | An integer: the sum of **1** `offscreen`, **2** `outsideViewport`, **4** `outsideSafeArea`, **8** `clipped`, **16** `overlap`, **32** `covered`, **64** `tooSmall`, **128** `textOverflow` (a bit is set when the element has that finding, and for `overlap` and `covered` on **both** elements of the pair). 1 to 255. The table is a constant of the module version. |

**What each implementing task writes.** Everything above is computable from the export alone. The format-and-parse task writes the members that are counts computable from the file alone (`layoutsTotal`, `elementsTotal`, `judgedElements`, `interactiveElements`, `decorElements`), the labels and `path` and `state`, with every member of the rules (`failingElements`, `byRule`, `layouts`, `layoutsOmitted`) and `thresholds` `null`, exactly as B14, B20 and the UI Contrast task do; the rules task fills them. For an `invalid` export the entry is `{ path, state: "invalid", export: null, layoutsTotal: 0, elementsTotal: 0, judgedElements: 0, interactiveElements: 0, decorElements: 0, failingElements: 0, byRule: { all eight 0 }, layouts: [], layoutsOmitted: 0 }`.

**Size.** The sink accepts at most 64 KiB of canonical JSON, 10000 values and 8 levels (`docs/module-interface.md` M19). The bounded parts are: at most 4 exports; each with a path (4096 bytes at the worst: 1024 four-byte characters), three labels of at most 120 code points (480 bytes each), at most 8 layouts and 4 items per layout, with ids of at most 64 characters. **Computed worst case** (a scratch script outside the repository, canonical JSON as the sink measures it: sorted member names, no white space, UTF-8; every path and label of four-byte characters, every id of 64 characters, every box member at -1000000 or 1000000, `kind` `container`, `issueBits` 255, `level` `AAA`, `layoutsTotal` 120, `elementsTotal`, `judgedElements`, `interactiveElements`, `decorElements` and `failingElements` 10000, `byRule.overlap` and `byRule.covered` 1273080 (the pair bound of 4.9) and the other six 10000, per layout `judged` and `failing` 1000, `itemsOmitted` `1000 - items`, `width` and `height` 32768 and every `safeArea` member 16384, `layoutsOmitted` `120 - layouts`, four identical entries): **53715 bytes (52.5 KiB), 1671 values, 7 levels**, so a margin of 11821 bytes (18.0 percent) under 64 KiB; the four paths and twelve labels (16384 + 5760 = 22144 bytes) and the 128 item objects are the largest parts. For comparison, 12 layouts of 6 items (the first draft of this section) came to 85715 bytes under the same assumptions, over the limit, which is why the caps are 8 and 4. **Nesting is exactly 7 levels at the deepest** (document 1, `exports` 2, an entry 3, `layouts` 4, a layout 5, `items` 6, an item 7), so one level of the sink's 8 is free; no member may be added below an item. **The test computes the worst case and does not hard-code it**, as `AudioCuesResultSizeTest` does: it builds the largest export that the reader accepts (longest labels and paths, many failing layouts and elements), runs it through the production path that makes the entry, repeats the entry four times and **asserts that it is below 64 KiB, 10000 values and 8 levels**, so a later change of a cap or a member fails the test and not a run. The caps (4 exports, 8 layouts, 4 items) are constants of the module version.

**What the document does not carry** is every element and every box. The UI draws the layouts from `layouts` and `items`; the full boxes of a layout with 1000 elements would need a paged endpoint, a possible later additive change (LS-10), not part of this version.

## 6. The AI summary

The module's results are complete without AI. The summary is an **explanation**, written when the user asks for it, **exactly as the Audio Cues, Performance Budget, Input Sequence and UI Contrast summaries are**: on demand, previewed (system message, instruction, facts), asynchronous, queued one at a time, plain text of at most 4000 characters, never changing a severity, with a deterministic result that is identical with AI off, unconfigured, slow or failing.

**What the AI may do: describe and orient.** It receives findings and counts and writes, in the user's language, what pattern they show (the failures appear only at the widest ratio, the buttons that are lost are all anchored to the right edge, the overlaps are all in one toolbar), why it matters to a player (a button that cannot be pressed, text that cannot be read, a control under the notch), and **what kind** of change would help (anchor to the nearest edge instead of a fixed offset, let the panel scale with the viewport, give the container a minimum size, enlarge a target, make a list scroll). **What it may not do:** change a finding, a severity, a number or a box; decide that an element is or is not `decor`, interactive or scrolling, or suggest the developer reclassify one (what a producer declares is the game's, 2.6); **propose coordinates, sizes or pixel values** (a number the model invents can fail the same rule and carries false authority; LS-11); name an element, a screen or a number that is not in the facts; give a command or code. The result a user acts on is the deterministic one (LS-7).

**It reuses the three operations that exist** (`GET .../ai-report/preview`, `POST .../ai-report`, `GET .../ai-report`, generic over the module id); the module becomes eligible when its bean implements `ReportEnricher` (`GET /modules` then says `aiReport` `true`). **What changes in the contract: only the instruction id** (`layout_stress.report/1`, a string already open in the schemas) and the module's row in `GET /modules`.

- **What is sent: findings and counts, never files.** One `AiPrompt`: an instruction that is a constant of the module, and facts, which are data, within the caps of B5 (`max-facts` 50, `max-value-chars` 500, `max-data-chars` 12000), without raising them, in this order, so that when the renderer drops facts it drops the last:

  | Order | Fact label | Value (each at most 360 characters, cut by the module) |
  | --- | --- | --- |
  | 1 | `input` | `exports=<analyzed>/<total>`, how many are `invalid` and `empty`, the totals of layouts, elements, judged elements, interactive elements and failing elements, the `level`, `minTargetPx`, the `engine` and `build` labels of the first export that has at least one of them non-null (each cut at 60 code points, last in the line), as one line of `key=value` pairs |
  | 2 | `files` | the paths of the analyzed exports, numbered in the order of the exports (`1=<path>\|2=<path>`), each cut at 80 code points |
  | 3 | `thresholds` | the minimum target size and the overlap constant, as one line |
  | 4 | `omitted` | `findings=N items=M`: how many findings and described elements are **not** among the facts below |
  | 5 | `item1` ... `item10` | one fact per described element that is named by a finding, across exports, the element named by a `high` finding first, then in the order of the document, as `key=value` pairs in this order: `export` (the number of the export in `files`), `layout` (`<screenId>@<width>x<height>`), `id`, `kind`, `interactive` (`yes` or `no`), `box` (`x,y,w,h`) and `issues` (the names of the set bits of `issueBits` in the order of the bit table, joined by `+`: `offscreen+clipped`) |
  | 6 | `finding1` ... `finding16` | one finding each, as `key=value` pairs: `severity`, `code`, `export` (the number in `files`), then the params in the alphabetical order of their names; the first 16 by severity, then code, then document order |

  **No field is ever cut:** every value of a fact is bounded (an id is at most 64 characters, a number has a fixed range), and the one long and file-derived string, the path, is **only in the `files` fact**, where each is cut at 80 code points, so a long path never pushes a param out of a fact. **The bound holds at the widest values** (counted for this draft with a scratch script: an item fact is at most 324 characters with two 64-character names, `kind` `container`, the widest box and all eight issue names; a finding fact at most 358, the longest being `interactive_overlap` (`target_too_small` 301, `element_outside_safe_area` 292); `input` at most 261 with 5-digit counts and two 60-character labels; `files` at most 331), so every fact fits 360, and a test builds those values and asserts that no param is cut. At most 30 facts of at most 360 characters, about 10800 characters of fact values at the worst plus their labels; **the renderer of B5 is the guarantee** (it drops the last facts that do not fit and says `truncated` in the preview and in the report), and a test builds the worst case. Ids, paths and labels are file-derived and travel only as fact values, which the renderer cleans, cuts and quotes as data between random delimiters (`SECURITY.md`: prompt injection); they are never part of the instruction.
- **The instruction** (constant `layout_stress.report/1`, English; the model is asked to answer in the user's UI language by the system message of B5):

  > You are helping a game developer read the result of a layout check of user interface boxes at several screen resolutions and aspect ratios. The data block holds the facts of one check of exported layout data: the minimum target size, the exported files, for each element that has a finding the screen and resolution (`layout`, as screen at width x height in pixels), the element id and kind, whether the player can interact with it, its box (x, y, width, height in pixels), and the problems found (offscreen, outsideViewport, outsideSafeArea, clipped, overlap, covered, tooSmall, textOverflow), the counts of the check, and up to 16 findings, each with a severity, a code and its numbers (a permille is a part of a thousand: 777 means 77.7 percent). Offscreen means the element is wholly outside the screen, clipped means a parent container hides it, covered means another interactive element lies over it, tooSmall means the target is smaller than the minimum, and textOverflow means the game itself reported that the text did not fit. Write a short report in plain text, at most 250 words. First, one sentence on whether the interface holds at the resolutions given. Then describe the pattern the facts show (which resolutions, which screens, which kind of element) and why it matters to players, and say what kind of change would help (anchoring to the nearest screen edge, letting a container scale or grow, giving a minimum size, a scrolling list, a larger target). Mark any guess about the cause as a hypothesis to check in the game, not as a fact. You must not propose specific coordinates, sizes or pixel values, decide which elements are decoration or interactive, suggest changing what the game declared, or give a command or code. Use only the facts given. If they are not enough to judge something, say so. Do not invent element or screen names.

  250 words and 800 tokens: as in `docs/manifest.md` 6, so a `ready` report is not cut in the middle of a sentence.
- **Not in 0.1.0:** a per-finding opinion, a comparison of two resolutions in words, an automatic summary, a suggested layout (LS-11, LS-14).

## 7. Security

The requirements of `SECURITY.md` "Analyzed inputs" and "AI" that this module meets, and the test that proves each:

| Requirement | How |
| --- | --- |
| Never execute, load or modify the input | The module reads through `InputFiles` only; the sandbox test forbids processes, reflection, class loading, the file system, the network, the parsers of the JDK and Jackson databind and every image API (`javax.imageio`, `java.awt.image`, `javax.swing`). An export is data: a JSON document of identifiers, integers, booleans and short strings has nothing to evaluate, and **the module never lays out, renders or runs anything**: the producer runs the game, not ShipCheck (`DECISIONS.md` #49). |
| A hostile export ends in findings, not a crash or a read outside the input | Section 2 is a list of refusals with hard limits (size, depth, layouts, elements, interactive elements, parent chain, string length, duplicate names, encodings, the integer grammar, ranges). An id is only compared and printed; nothing in an export is used as a path; a reference is an index into the elements already read. Hostile fixtures: an 8 MiB + 1 file, an 8 MiB file of compact valid elements (the peak of the memory test), 100000-deep nesting, a billion-element array header, 121 layouts, 1001 elements in a layout, 10001 in an export, 257 interactive elements in a layout, **39 layouts of 256 interactive elements that all overlap** (the pair-test bound of 4.9, run under a generous time bound), an element with 17 ancestors and one with 16, a parent that is later, itself or missing, 5000 failing elements (the cap of 4.9), an id of 65 characters and `../../etc/passwd`, a coordinate of 2^53 - 1 and of 1000001, `-0`, `1e3`, a width of 5000 digits, a lone surrogate, UTF-16, 25 problems (20 and a marker), 100000 identical elements in an `x-` member, a symbolic link called `x.layout-stress.json` (skipped by the core as `symlink`, a finding here), five candidates (four judged and a marker), and the worst-case result document (5.2). |
| Bounded work and memory | 2.7 and 4.9; a child JVM with a capped heap runs the hostile fixtures as the memory tests of the other modules do; the all-overlapping fixture under a generous time bound catches a pair test that is not bounded. |
| Untrusted text | Paths, labels and ids enter findings and the result as data that the sink validates and sanitises; no sentence comes from a file; the UI shows them as plain text in a bidi isolate (`docs/api.md`, "Untrusted text"). Boxes reach the UI only as integers produced by the module. |
| Not authenticated | The documents say it (1): findings say "the export shows". |
| AI | Section 6: on demand, previewed, facts as data with random delimiters, plain-text output, no execution, no secret, off by default (`DECISIONS.md` #9), deterministic result unaffected, no authority over the declared kinds, no invented numbers. |

## 8. Examples

### 8.1 What an export looks like

The smallest useful export: one screen at one resolution, two buttons (the file ends with one LF).

```json
{ "format": "shipcheck.layout-stress", "formatVersion": 1,
  "export": { "name": "Menu", "engine": "godot 4.4", "build": "0.2.1" },
  "layouts": [ { "screen": "menu", "viewport": { "width": 1280, "height": 720 }, "elements": [
    { "id": "play", "kind": "button", "interactive": true, "x": 560, "y": 300, "w": 160, "h": 48 },
    { "id": "quit", "kind": "button", "interactive": true, "x": 1200, "y": 300, "w": 160, "h": 48 } ] } ] }
```

It is `ok` (two judged elements) and has **one finding**. `play` is inside the viewport and no other rule applies. `quit` has `A = 160 * 48 = 7680`; its box `[1200, 1360)` against the viewport `[0, 1280)` leaves `[1200, 1280)`, 80 px, so `inV = 80 * 48 = 3840`; `0 < 3840 < 7680`: one `element_outside_viewport`, `outsideViewportPermille = floorDiv(1000 * (7680 - 3840), 7680) = floorDiv(3840000, 7680) = 500`. It is interactive and 500 is at least 500, so the severity is **`high`**: a button that is exactly half off the screen is a button a player can still reach only by luck. At 499 it would be `medium`.

### 8.2 The generated exports

The generator is exact; all numbers are integers. Two files share one script: `complete` has the name `Inventory and HUD` and three layouts; `broken` has the name `Inventory and HUD, stressed` and four. Each is `{`, then the lines `"format": "shipcheck.layout-stress",`, `"formatVersion": 1,`, `"export": {"name": "..."},`, `"layouts": [`, then per layout the line `{"screen": "...", "viewport": {"width": W, "height": H}` followed by `, "safeArea": {"x": .., "y": .., "w": .., "h": ..}` when it has one and `, "elements": [`, one element per line with `,` after every element but the last, `]}` (with `,` after every layout but the last), `]`, `}` and one LF. An element is written with the members in the order `id`, `kind`, `interactive`, `x`, `y`, `w`, `h`, then `z`, `parent`, `clip`, `scrolls` and `textOverflow` **only when set**, with the separators `", "` and `": "`. The folder of a sample holds one file, `layouts.layout-stress.json`. **Size and SHA-256** (computed by a scratch script that follows this layout; the sample test of the implementing task pins them, so a change of the generator fails a test, and patches this paragraph if the implementation differs): `complete` **2815 bytes**, `2ef36a783c6d1428229aab7fca80394304cb19a591e4901b365a2ff61bfc0d04`; `broken` **3021 bytes**, `de80183e8422ef53941f675f35f157b5f7159b0a0921ccab05dd3f5b12ef9198`. The samples are marked `-text` in `.gitattributes`, or stored only as the generated output of the script, so line-ending normalisation never changes a byte.

The inventory is one panel of 1200 by 800 pixels (a `container` that clips its children to its own box) holding a title, an item icon, a close button and the "Use" button, drawn over a `decor` backdrop that bleeds 40 pixels past every edge on purpose. `complete` shows it **centred** at 1920x1080 (panel at 360,140) and at 3440x1440 (panel at 1120,320, with a safe area `{120, 0, 3200, 1440}`), and a HUD at 1280x720 with a safe area `{64, 36, 1152, 648}` and a scrolling quest list.

`complete`:

```json
{
"format": "shipcheck.layout-stress",
"formatVersion": 1,
"export": {"name": "Inventory and HUD"},
"layouts": [
{"screen": "inventory", "viewport": {"width": 1920, "height": 1080}, "elements": [
{"id": "backdrop", "kind": "decor", "interactive": false, "x": -40, "y": -40, "w": 2000, "h": 1160},
{"id": "panel", "kind": "container", "interactive": false, "x": 360, "y": 140, "w": 1200, "h": 800, "clip": {"x": 360, "y": 140, "w": 1200, "h": 800}},
{"id": "title", "kind": "text", "interactive": false, "x": 380, "y": 150, "w": 400, "h": 48, "parent": "panel"},
{"id": "item_icon", "kind": "image", "interactive": false, "x": 400, "y": 220, "w": 96, "h": 96, "parent": "panel"},
{"id": "close_button", "kind": "button", "interactive": true, "x": 1500, "y": 150, "w": 48, "h": 48, "z": 1, "parent": "panel"},
{"id": "use_button", "kind": "button", "interactive": true, "x": 1360, "y": 860, "w": 180, "h": 56, "z": 1, "parent": "panel"}
]},
{"screen": "inventory", "viewport": {"width": 3440, "height": 1440}, "safeArea": {"x": 120, "y": 0, "w": 3200, "h": 1440}, "elements": [
{"id": "backdrop", "kind": "decor", "interactive": false, "x": -40, "y": -40, "w": 3520, "h": 1520},
{"id": "panel", "kind": "container", "interactive": false, "x": 1120, "y": 320, "w": 1200, "h": 800, "clip": {"x": 1120, "y": 320, "w": 1200, "h": 800}},
{"id": "title", "kind": "text", "interactive": false, "x": 1140, "y": 330, "w": 400, "h": 48, "parent": "panel"},
{"id": "item_icon", "kind": "image", "interactive": false, "x": 1160, "y": 400, "w": 96, "h": 96, "parent": "panel"},
{"id": "close_button", "kind": "button", "interactive": true, "x": 2260, "y": 330, "w": 48, "h": 48, "z": 1, "parent": "panel"},
{"id": "use_button", "kind": "button", "interactive": true, "x": 2120, "y": 1040, "w": 180, "h": 56, "z": 1, "parent": "panel"}
]},
{"screen": "hud", "viewport": {"width": 1280, "height": 720}, "safeArea": {"x": 64, "y": 36, "w": 1152, "h": 648}, "elements": [
{"id": "health_text", "kind": "text", "interactive": false, "x": 64, "y": 36, "w": 200, "h": 32, "textOverflow": false},
{"id": "minimap", "kind": "image", "interactive": false, "x": 1000, "y": 36, "w": 216, "h": 216},
{"id": "pause_button", "kind": "button", "interactive": true, "x": 1128, "y": 600, "w": 80, "h": 48, "z": 1},
{"id": "quest_list", "kind": "container", "interactive": false, "x": 64, "y": 120, "w": 320, "h": 240, "clip": {"x": 64, "y": 120, "w": 320, "h": 240}, "scrolls": true},
{"id": "quest_1", "kind": "text", "interactive": false, "x": 64, "y": 120, "w": 320, "h": 32, "parent": "quest_list"},
{"id": "quest_2", "kind": "text", "interactive": false, "x": 64, "y": 160, "w": 320, "h": 32, "parent": "quest_list"},
{"id": "quest_9", "kind": "text", "interactive": false, "x": 64, "y": 400, "w": 320, "h": 32, "parent": "quest_list"}
]}
]
}
```

`broken` is the same inventory and HUD with the faults a real game has at other resolutions: at 21:9 the "Use" button was anchored to a 16:9-centred offset and sits at x = 3400, the icon is 20 px off the left edge and the title overflows; the HUD at 1280x720 has a text off its safe area, two buttons that overlap, a button hidden under a pop-up, two buttons that are too small; and at 1280x720 the "Use" button is outside the screen. Its four layouts are, in the order of the file: `inventory` 1920x1080 (as in `complete`, no change), `inventory` 3440x1440, `hud` 1280x720, `inventory` 1280x720. The lines that differ from `complete` or are new:

```json
{"screen": "inventory", "viewport": {"width": 3440, "height": 1440}, "safeArea": {"x": 120, "y": 0, "w": 3200, "h": 1440}, "elements": [
{"id": "title", "kind": "text", "interactive": false, "x": 1140, "y": 330, "w": 400, "h": 48, "parent": "panel", "textOverflow": true},
{"id": "item_icon", "kind": "image", "interactive": false, "x": -20, "y": 400, "w": 96, "h": 96},
{"id": "use_button", "kind": "button", "interactive": true, "x": 3400, "y": 1040, "w": 180, "h": 56, "z": 1, "parent": "panel"}
...]},
{"screen": "hud", "viewport": {"width": 1280, "height": 720}, "safeArea": {"x": 64, "y": 36, "w": 1152, "h": 648}, "elements": [
{"id": "health_text", "kind": "text", "interactive": false, "x": 40, "y": 36, "w": 200, "h": 32},
{"id": "heal_button", "kind": "button", "interactive": true, "x": 500, "y": 600, "w": 100, "h": 48, "z": 1},
{"id": "buff_button", "kind": "button", "interactive": true, "x": 560, "y": 600, "w": 100, "h": 48, "z": 1},
{"id": "shop_button", "kind": "button", "interactive": true, "x": 700, "y": 500, "w": 40, "h": 40, "z": 1},
{"id": "shop_popup_button", "kind": "button", "interactive": true, "x": 690, "y": 490, "w": 100, "h": 100, "z": 2},
{"id": "menu_button", "kind": "button", "interactive": true, "x": 900, "y": 600, "w": 80, "h": 20, "z": 1},
{"id": "mute_button", "kind": "button", "interactive": true, "x": 1000, "y": 600, "w": 10, "h": 10, "z": 1}
]},
{"screen": "inventory", "viewport": {"width": 1280, "height": 720}, "elements": [
{"id": "panel", "kind": "container", "interactive": false, "x": 40, "y": 60, "w": 1200, "h": 600},
{"id": "use_button", "kind": "button", "interactive": true, "x": 1300, "y": 600, "w": 120, "h": 56, "z": 1}
]}
```

(The `...` stands for the lines of that layout that are the same as in `complete`: the backdrop, the panel with its clip and the close button. The file has no `...`: all of it, 21 elements in 3021 bytes, is the output of the script, in the layout stated at the top of this section.)

### 8.3 The complete sample (`layout-complete`)

Result: **no finding of `layout_stress`** and none of `core`. The module ran: `exportsTotal` 1, `exportsAnalyzed` 1, level `AA`. Worked by hand with 3.1 and 4.3 to 4.6:

- **Layout 1** (1920x1080, no safe area). The panel's clip is `(360, 140, 1200, 800)` = `[360, 1560) x [140, 940)`. `title` `[380, 780) x [150, 198)` is inside it and inside `[0, 1920) x [0, 1080)`; `item_icon` `[400, 496) x [220, 316)` too. `close_button` `[1500, 1548) x [150, 198)` has `1548 <= 1560`, inside. `use_button` `[1360, 1540) x [860, 916)` has `1540 <= 1560` and `916 <= 940`, inside. Sizes: `min(48, 48) = 48 >= 24`, `min(180, 56) = 56 >= 24`. The two buttons share no pixel (`[1500, 1548)` against `[1360, 1540)` overlaps in x by `1540 - 1500 = 40`, but in y `[150, 198)` against `[860, 916)` does not), so `I = 0`. The `backdrop` is `decor`: counted, never judged, although it reaches -40.
- **Layout 2** (3440x1440, safe area `[120, 3320) x [0, 1440)`): the same inventory with the panel at `(1120, 320)`; every box is inside the panel's clip `[1120, 2320) x [320, 1120)` (the `use_button` is `[2120, 2300) x [1040, 1096)`), inside the viewport and inside the safe area.
- **Layout 3** (HUD, 1280x720, safe area `[64, 1216) x [36, 684)`). `health_text` `[64, 264) x [36, 68)` touches the safe area's left and top edges and is inside (the area is half-open, `x >= 64`); `minimap` `[1000, 1216) x [36, 252)` ends at 1216 = the safe area's right edge, inside; `pause_button` `[1128, 1208) x [600, 648)` is inside. **The scrolling list**: `quest_list` clips to `[64, 384) x [120, 360)` and `scrolls`; `quest_1` and `quest_2` are inside it, and `quest_9` `[64, 384) x [400, 432)` is wholly **below** the clip (400 >= 360), which would be `element_clipped` 1000 if the list did not scroll: because `underScroll` is true, **it is not judged for position**, and there is no finding. `health_text` has `textOverflow` `false`.

The result document has `layoutsTotal` 3, `elementsTotal` 19 (6 + 6 + 7), `judgedElements` 14 (4 + 4 + 6), `interactiveElements` 5, `decorElements` 2, `failingElements` 0, `byRule` all 0, three layouts with `failing` 0 and no item; the whole document is 921 bytes of canonical JSON (the export entry alone is 802; a golden file of the rules task):

```json
{"exports":[{"byRule":{"clipped":0,"covered":0,"offscreen":0,"outsideSafeArea":0,"outsideViewport":0,"overlap":0,"textOverflow":0,"tooSmall":0},"decorElements":2,"elementsTotal":19,"export":{"build":null,"engine":null,"name":"Inventory and HUD"},"failingElements":0,"interactiveElements":5,"judgedElements":14,"layouts":[{"failing":0,"height":1080,"items":[],"itemsOmitted":0,"judged":4,"safeArea":null,"screenId":"inventory","width":1920},{"failing":0,"height":1440,"items":[],"itemsOmitted":0,"judged":4,"safeArea":{"h":1440,"w":3200,"x":120,"y":0},"screenId":"inventory","width":3440},{"failing":0,"height":720,"items":[],"itemsOmitted":0,"judged":6,"safeArea":{"h":648,"w":1152,"x":64,"y":36},"screenId":"hud","width":1280}],"layoutsOmitted":0,"layoutsTotal":3,"path":"layouts.layout-stress.json","state":"ok"}],"exportsAnalyzed":1,"exportsTotal":1,"thresholds":{"level":"AA","minTargetPx":24,"overlapMinPercent":10}}
```

At level `AAA` (44) the sample still has **no finding**: the smallest target is the 48 px of `close_button` and `pause_button`.

### 8.4 The broken sample (`layout-broken`)

Ten findings of `layout_stress`, in the canonical order of the core (path, line, code, params with sorted names), `line` and `excerpt` `null`, `location.path` `layouts.layout-stress.json`:

```json
[
  { "code": "layout_stress.element_clipped", "severity": "high",
    "params": { "clippedPermille": 1000, "elementId": "use_button", "screenId": "inventory", "viewportHeightPx": 1440, "viewportWidthPx": 3440 } },
  { "code": "layout_stress.element_offscreen", "severity": "high",
    "params": { "elementId": "use_button", "screenId": "inventory", "viewportHeightPx": 720, "viewportWidthPx": 1280 } },
  { "code": "layout_stress.element_outside_safe_area", "severity": "medium",
    "params": { "elementId": "health_text", "outsideSafeAreaPermille": 120, "screenId": "hud", "viewportHeightPx": 720, "viewportWidthPx": 1280 } },
  { "code": "layout_stress.element_outside_viewport", "severity": "medium",
    "params": { "elementId": "item_icon", "outsideViewportPermille": 208, "screenId": "inventory", "viewportHeightPx": 1440, "viewportWidthPx": 3440 } },
  { "code": "layout_stress.element_outside_viewport", "severity": "high",
    "params": { "elementId": "use_button", "outsideViewportPermille": 777, "screenId": "inventory", "viewportHeightPx": 1440, "viewportWidthPx": 3440 } },
  { "code": "layout_stress.interactive_covered", "severity": "high",
    "params": { "coveringElementId": "shop_popup_button", "elementId": "shop_button", "screenId": "hud", "viewportHeightPx": 720, "viewportWidthPx": 1280 } },
  { "code": "layout_stress.interactive_overlap", "severity": "medium",
    "params": { "elementId": "heal_button", "otherElementId": "buff_button", "overlapPermille": 400, "screenId": "hud", "viewportHeightPx": 720, "viewportWidthPx": 1280 } },
  { "code": "layout_stress.target_too_small", "severity": "medium",
    "params": { "elementId": "menu_button", "heightPx": 20, "requiredPx": 24, "screenId": "hud", "viewportHeightPx": 720, "viewportWidthPx": 1280, "widthPx": 80 } },
  { "code": "layout_stress.target_too_small", "severity": "high",
    "params": { "elementId": "mute_button", "heightPx": 10, "requiredPx": 24, "screenId": "hud", "viewportHeightPx": 720, "viewportWidthPx": 1280, "widthPx": 10 } },
  { "code": "layout_stress.text_overflow", "severity": "medium",
    "params": { "elementId": "title", "screenId": "inventory", "viewportHeightPx": 1440, "viewportWidthPx": 3440 } }
]
```

The two `element_outside_viewport` and the two `target_too_small` have the same code and are stored by their params as canonical JSON (`"elementId":"item_icon"` before `"use_button"`; `"menu_button"` before `"mute_button"`). Why each (worked by hand; the reference implementation confirms):

| Element and layout | Box and area `A` | Rule | Arithmetic | Result |
| --- | --- | --- | --- | --- |
| `use_button`, `inventory` 3440x1440 | `[3400, 3580) x [1040, 1096)`, `A = 180 * 56 = 10080` | 4.3 viewport | `B` against `[0, 3440)`: `[3400, 3440)`, 40 px; `inV = 40 * 56 = 2240`; `0 < 2240 < 10080`; `floorDiv(1000 * (10080 - 2240), 10080) = floorDiv(7840000, 10080) = 777` | `element_outside_viewport` 777, interactive and 777 >= 500: `high` |
| the same | the same, inherited clip `[1120, 2320) x [320, 1120)` | 4.3 clip | `B` and `C` share no x (3400 >= 2320): `inC = 0`; `floorDiv(1000 * 10080, 10080) = 1000` | `element_clipped` 1000, `high`. The safe-area rule is not evaluated: the first row already says it is not on screen. |
| `item_icon`, `inventory` 3440x1440 | `[-20, 76) x [400, 496)`, `A = 96 * 96 = 9216` | 4.3 viewport | `[0, 76)`, 76 px: `inV = 76 * 96 = 7296`; `floorDiv(1000 * (9216 - 7296), 9216) = floorDiv(1920000, 9216) = 208` (208.33) | `element_outside_viewport` 208, not interactive: `medium` (no parent: no clip rule) |
| `title`, `inventory` 3440x1440 | `textOverflow` `true` | 4.7 | not interactive | `text_overflow`, `medium` |
| `health_text`, `hud` | `[40, 240) x [36, 68)`, `A = 200 * 32 = 6400` | 4.4 safe area | entirely in the viewport; against `[64, 1216) x [36, 684)`: `[64, 240)`, 176 px; `inS = 176 * 32 = 5632 < 6400`; `floorDiv(1000 * 768, 6400) = 120` | `element_outside_safe_area` 120, `medium` |
| `heal_button` and `buff_button`, `hud` | `[500, 600) x [600, 648)` and `[560, 660) x [600, 648)`, each `100 * 48 = 4800` | 4.6 | no parent, no clip, so `Vis` = the box; the intersection is `[560, 600) x [600, 648)`: `I = 40 * 48 = 1920`; `m = 4800`; `10 * 1920 = 19200 >= 4800`: a conflict; the lower is `heal_button` (equal `z` 1, earlier in the file) with `area(Vis) = 4800 != I`, not covered; `floorDiv(1000 * 1920, 4800) = 400` | `interactive_overlap` 400, `medium`, `elementId` `heal_button` (earlier), `otherElementId` `buff_button` |
| `shop_button` and `shop_popup_button`, `hud` | `[700, 740) x [500, 540)`, `A = 1600`, `z` 1; and `[690, 790) x [490, 590)`, `A = 10000`, `z` 2 | 4.6 | `I = 40 * 40 = 1600`; `m = 1600`; `16000 >= 1600`: a conflict; the lower is `shop_button` (`z` 1 < 2), and `I = 1600 = area(Vis(shop_button))`: covered | `interactive_covered`, `high`, `elementId` `shop_button`, `coveringElementId` `shop_popup_button` (no `interactive_overlap` for the same pair) |
| `menu_button`, `hud` | `80 x 20` | 4.5 | `m = 20 < 24`; `2 * 20 = 40 >= 24`: not under half | `target_too_small` `medium`, `widthPx` 80, `heightPx` 20, `requiredPx` 24 |
| `mute_button`, `hud` | `10 x 10` | 4.5 | `m = 10 < 24`; `2 * 10 = 20 < 24`: under half | `target_too_small` `high` |
| `use_button`, `inventory` 1280x720 | `[1300, 1420) x [600, 656)`, `A = 120 * 56 = 6720` | 4.3 viewport | `[1300, 1420)` against `[0, 1280)`: `1300 >= 1280`, empty; `inV = 0` | `element_offscreen`, interactive and 1000: `high` |

Elements that pass: in the 1920x1080 layout everything (the same boxes as in `complete`); in the 3440x1440 layout `close_button` (`[2260, 2308) x [330, 378)`, inside the panel's clip `[1120, 2320) x [320, 1120)`, 48 px); the panels are non-interactive containers, never judged. `mute_button` and `menu_button` do not overlap anything (`[1000, 1010) x [600, 610)` against `[900, 980) x [600, 620)`: no shared x). `shop_popup_button` is 100 by 100 and has no finding of its own; it appears in the covered finding as `coveringElementId`. `backdrop` is `decor`.

**Level `AAA`** (44) on `broken` gives the same findings plus one more `target_too_small` for `shop_button` (`m = 40 < 44`, `2 * 40 = 80 >= 44`: `medium`, `requiredPx` 44), and `menu_button` becomes `high` (`2 * 20 = 40 < 44`), `requiredPx` 44 on all three, and `thresholds.minTargetPx` 44.

**The result document** has `exportsTotal` 1, `exportsAnalyzed` 1, `thresholds` level `AA` (24, 10) and, as one line of canonical JSON, the whole of it (`layoutsTotal` 4, `elementsTotal` 21 (6 + 6 + 7 + 2), `judgedElements` 16 (4 + 4 + 7 + 1), `interactiveElements` 11, `decorElements` 2, `failingElements` 11; layouts ordered with the failing ones first: the 3440x1440 inventory (3 failing, `issueBits` 128 `title`, 2 `item_icon`, 10 = 2 + 8 `use_button`), the HUD (7 failing, of which the first four are described and `itemsOmitted` is 3: `health_text` 4, `heal_button` and `buff_button` 16, `shop_button` 32; the elements not described are `shop_popup_button` 32, `menu_button` 64 and `mute_button` 64), the 1280x720 inventory (1 failing, `use_button` 1) and the 1920x1080 inventory with no failing element):

```json
{"exports":[{"byRule":{"clipped":1,"covered":1,"offscreen":1,"outsideSafeArea":1,"outsideViewport":2,"overlap":1,"textOverflow":1,"tooSmall":2},"decorElements":2,"elementsTotal":21,"export":{"build":null,"engine":null,"name":"Inventory and HUD, stressed"},"failingElements":11,"interactiveElements":11,"judgedElements":16,"layouts":[{"failing":3,"height":1440,"items":[{"h":48,"id":"title","interactive":false,"issueBits":128,"kind":"text","w":400,"x":1140,"y":330},{"h":96,"id":"item_icon","interactive":false,"issueBits":2,"kind":"image","w":96,"x":-20,"y":400},{"h":56,"id":"use_button","interactive":true,"issueBits":10,"kind":"button","w":180,"x":3400,"y":1040}],"itemsOmitted":0,"judged":4,"safeArea":{"h":1440,"w":3200,"x":120,"y":0},"screenId":"inventory","width":3440},{"failing":7,"height":720,"items":[{"h":32,"id":"health_text","interactive":false,"issueBits":4,"kind":"text","w":200,"x":40,"y":36},{"h":48,"id":"heal_button","interactive":true,"issueBits":16,"kind":"button","w":100,"x":500,"y":600},{"h":48,"id":"buff_button","interactive":true,"issueBits":16,"kind":"button","w":100,"x":560,"y":600},{"h":40,"id":"shop_button","interactive":true,"issueBits":32,"kind":"button","w":40,"x":700,"y":500}],"itemsOmitted":3,"judged":7,"safeArea":{"h":648,"w":1152,"x":64,"y":36},"screenId":"hud","width":1280},{"failing":1,"height":720,"items":[{"h":56,"id":"use_button","interactive":true,"issueBits":1,"kind":"button","w":120,"x":1300,"y":600}],"itemsOmitted":0,"judged":1,"safeArea":null,"screenId":"inventory","width":1280},{"failing":0,"height":1080,"items":[],"itemsOmitted":0,"judged":4,"safeArea":null,"screenId":"inventory","width":1920}],"layoutsOmitted":0,"layoutsTotal":4,"path":"layouts.layout-stress.json","state":"ok"}],"exportsAnalyzed":1,"exportsTotal":1,"thresholds":{"level":"AA","minTargetPx":24,"overlapMinPercent":10}}
```

(1731 bytes of canonical JSON for the export entry and 1850 for the whole document; a golden file of the rules task.)

### 8.5 The same folder in a zip with a wrapper folder

`layout-wrapped.zip` is the broken folder packed as `Menu-0.4/layouts.layout-stress.json`. The findings are those of 8.4 with the wrapper on `location.path` and on the result's `path`. An entry `__MACOSX/._layouts.layout-stress.json` is not a candidate and is never read.

### 8.6 Exports that are not valid

`H` stands for `"format":"shipcheck.layout-stress","formatVersion":1`, `V` for `"viewport":{"width":1280,"height":720}`, `B` for `{"id":"a","kind":"button","interactive":true,"x":0,"y":0,"w":100,"h":50}` and `S` for `"layouts":[{"screen":"s",V,"elements":[B]}]`; `P` is the pointer `/layouts/0/elements/0`. Each document is one line and one LF. Every finding is `export_invalid` (`high`) with `location.path` the file; the table gives `layoutProblem` and `layoutPointer` (and `location.line` for `syntax`). The state is `invalid` and no rule runs.

| Document (shortened) | `layoutProblem` | `layoutPointer` |
| --- | --- | --- |
| `{ "format": ` (cut off) / an empty file | `syntax` (`location.line` 1) | `""` |
| `[]` | `wrong_type` | `""` |
| `{"format":"other","formatVersion":1}` | `invalid_value` | `/format` |
| `{H}` with `formatVersion` 2 and `"layouts":[[true]]` (the only finding) | `unsupported_version` | `/formatVersion` |
| `{H}` | `missing_member` | `/layouts` |
| `{H,"layouts":[]}` | `invalid_value` | `/layouts` |
| a layout without `screen` / without `viewport` / without `elements` | `missing_member` | `/layouts/0/screen` / `.../viewport` / `.../elements` |
| a `viewport` `{"width":0,"height":720}` (and 32769, `-1`, `1.5`) | `invalid_value` | `/layouts/0/viewport/width` |
| a `viewport` `{"width":1280}` | `missing_member` | `/layouts/0/viewport/height` |
| a `safeArea` `{"x":0,"y":0,"w":1281,"h":720}` (outside the viewport) / `{"x":-1,...}` / `"w":0` | `invalid_value` | `/layouts/0/safeArea/w` / `/layouts/0/safeArea/x` / `/layouts/0/safeArea/w` |
| two layouts with the same `screen`, `width` and `height` (two resolutions of one screen are fine) | `duplicate_name` | `/layouts/1/screen` |
| a `screen` of `"a b"` or `"../x"` / of 65 characters | `invalid_value` | `/layouts/0/screen` |
| `B` without `kind` / with `"kind":"label"` | `missing_member` / `invalid_value` | `P/kind` |
| `B` without `interactive` | `missing_member` | `P/interactive` |
| `"interactive":"yes"` or `1` | `wrong_type` | `P/interactive` |
| a `decor` with `"interactive":true` | `invalid_value` | `P/interactive` |
| `B` without `x`, `y`, `w` and `h` (four findings, stored sorted by their params as JSON) | `missing_member` x 4 | `P/h`, `P/w`, `P/x`, `P/y` |
| `"x":1.5` / `"x":1e3` / `"x":-0` / `"x":1000001` / `"x":-1000001` | `invalid_value` | `P/x` |
| `"w":0` / `"h":-5` / `"w":1000001` | `invalid_value` | `P/w` (`P/h`) |
| `"x":"10"` | `wrong_type` | `P/x` |
| `"z":2000000` | `invalid_value` | `P/z` |
| `"parent":"missing"` / `"parent":"a"` in the element `a` itself / a parent that comes later in the file | `invalid_reference` | `P/parent` |
| an element with 17 ancestors (16 is valid) | `too_deep` | `.../parent` of the 17th |
| `"clip":{"x":0,"y":0,"w":-1,"h":10}` / a `clip` with a fifth member | `invalid_value` / `unknown_member` | `P/clip/w` / `P/clip/zz` |
| `"clip":{"x":0,"y":0,"w":0,"h":0}` (valid: it clips everything) | none | |
| `"scrolls":true` without `clip` | `invalid_value` | `P/scrolls` |
| `"textOverflow":true` on a `button` | `invalid_value` | `P/textOverflow` |
| two elements with `"id":"a"` in one layout (two layouts may repeat an id) | `duplicate_name` | `/layouts/0/elements/1/id` |
| `"opacity":1` in an element | `unknown_member` | `P/opacity` |
| `{H,S,"layouts":[]}` | `duplicate_key` | `/layouts` |
| `{H,S,"export":{"name":""}}` | `invalid_value` | `/export/name` |
| `{H,S,"export":{"mood":"x"}}` | `unknown_member` | `/export/mood` |
| `{H,S,"x-a":[[[[[[1]]]]]]}` (seven levels) | `too_deep` | `""` |
| 25 elements with `"kind":"label"` | 20 x `invalid_value`, then 1 x `more_problems`; stored in the canonical order of the core (path, line, code, params as canonical JSON by code point): `more_problems` (pointer `""`) first, then the pointers `/layouts/0/elements/0/kind`, `.../1/kind`, `.../10/kind` ... `.../19/kind`, `.../2/kind` ... `.../9/kind` | `""` and `P/kind` ... `/layouts/0/elements/19/kind` |
| 121 layouts | `too_many_items` | `/layouts` |
| 1001 elements in one layout | `too_many_items` | `/layouts/0/elements` |
| 257 interactive elements in one layout (256 is valid) | `too_many_items` | `/layouts/0/elements` |
| 10001 elements in one export (ten layouts of 1000 elements and an eleventh with one) | `too_many_items` | the `elements` of the layout in which the total passes 10000 |
| a version 2 file with 10001 elements (the version is checked first) | `unsupported_version` | `/formatVersion` |
| 8 MiB + 1 bytes | `too_large` | `""` |
| a candidate whose read fails (the file grew or vanished, an unexpected exception); the others are judged | `unreadable` | `""` |

**A valid export with nothing to judge:** `{H,"layouts":[{"screen":"s",V,"elements":[]}]}` is `ok` as a document but has no judged element: state `empty`, and one `layout_stress.export_empty` (`medium`); so is an export of `decor` and non-interactive `container` elements only. **Valid and bounded:** an export of **5000** interactive buttons of 16 by 16 pixels, on a grid with gaps so that none overlaps, in 20 layouts of 250 (`target_too_small`, `medium`: `2 * 16 = 32 >= 24`) is `ok` and gets **200** `target_too_small` findings (the first 200 in the order of the document, since they are equal in severity and code) and one `layout_stress.findings_truncated` (`medium`) with `maxFindings` 200 and `findingsTotal` 5000; the result has `byRule.tooSmall` 5000, `failingElements` 5000 and 8 layouts of 4 items, `layoutsOmitted` 12. **Valid and the heaviest legal input:** 39 layouts of 256 interactive 50 by 50 elements at the same position (every pair a conflict, 32640 pairs a layout): `ok`, the pair tests finish in bounded time (4.9), 200 findings and the marker. **Files that are not candidates:** `Menus.Layout-Stress.JSON`, `.layout-stress.json`, `a.layout-stress.json.txt`, `shipcheck.manifest.json`, `__MACOSX/a.layout-stress.json`, `Saved/._a.layout-stress.json`. An input with only these has the module `skipped`. Five valid exports: the first four are judged and one `layout_stress.exports_not_analyzed` (`medium`, `location.path` `null`) has `maxExports` 4 and `exportsTotal` 5.

### 8.7 Producing an export (guidance, not a rule)

A producer needs a way to start the game at a chosen resolution (a headless mode, an editor tool or a scripted scene), let the UI lay out, walk the UI tree and write one JSON file. Nothing below is engine API; the engine's own names are the producer's to find.

1. **Choose the matrix of resolutions.** The module only judges what it is given, so the matrix is the test: a usual set is 16:9 (1920x1080, 1280x720), 21:9 (3440x1440), 16:10 (1920x1200), 4:3 (1024x768), 32:9 (5120x1440), a small window (800x600 or 640x360) and, for a handheld, 9:16 (1080x1920). One layout per screen state and resolution.
2. **Per layout, walk the visible UI.** Write one element per control, text and image the player sees, with `kind` chosen by a person (a flag in the UI table is the simplest place), `interactive` `true` for what takes a click or a tap, and `decor` for backgrounds and frames. **Leave out** what is inactive or fully transparent.
3. **Resolve the box** into viewport pixels after the layout pass (anchors, margins, scale and rotation already applied; rotation as the bounding box), `x` and `y` of the top-left corner, `w` and `h` as the size, rounded outward to whole pixels. Give `z` as the engine's sorting order, `parent` as the containing control, and `clip` for every container that clips (a mask, `overflow: hidden`, a scroll view's viewport), with `scrolls` `true` for a scroll view.
4. **Report overflow** if the engine can (`textOverflow` `true` when the text was truncated, wrapped past the box or auto-shrunk). Text in each language that the game ships is a layout of its own.
5. **Write the safe area** the game promises (its title-safe margin, the notch inset) when it has one.
6. A harness that drives a scripted scene over the whole matrix gets the same data without a person, and the same script can run in the game's own CI.

## 9. Tests the tasks bring

Beyond the table of "Tests every module brings" in `docs/module-interface.md`:

| Test | Layer | Task | What it proves |
| --- | --- | --- | --- |
| Golden, sample inputs | unit | L1, L2 | The complete (8.3), the broken (8.4) and the wrapped zip (8.5), the empty export and the invalid exports of 8.6 give exactly the findings and the result document written above, as JSON files in the test resources; one fixture per code at least. The sample exports are built in memory by the generator of 8.2 (`SampleLayoutExports`), and their size and hash are asserted. |
| Export parser | unit | L1 | Every row of sections 2.1 to 2.7: each `layoutProblem` has a fixture (the table of 8.6 included), limits at their edge and one over, the 20-violation cap and its marker, a BOM, UTF-16, a lone surrogate, duplicate names at every level and inside `x-` members, the integer grammar with and without a sign, ranges at their edge and one over, the boolean literals, kind and members agreeing, `parent` resolution (earlier, later, itself, missing, 16 and 17 levels), the inherited clip and `underScroll` computed along a chain, format checked before the rest, pointer length 128, line numbers with LF, CRLF and CR. |
| Hostile exports | security | L1 | The fixtures of section 7 end in findings in bounded time and memory: a child JVM with a capped heap sized from 2.7 and the control run that must fail; the 39 x 256 all-overlapping export under a generous time bound; an export whose read fails (a fake `InputFiles` that throws `IOException`, a `RuntimeException`, a size that differs) is `unreadable` while the next export is judged and the result is written; the sandbox test forbids the image APIs. |
| Discovery, applicability, `selfCheck` | unit | L1 | The name rule (suffix, stem, case, depth, `skippedEntries()` with backslashes and `./`), four judged and a marker for the fifth, two spellings counted once, a skipped candidate, the module `skipped` with no candidate and with `moduleIds`, `selfCheck` failing makes it `unavailable`. |
| Geometry | unit | L2 | Intersection and area on rectangles that are empty, touching (no shared pixel), nested, equal and partly overlapping, in all four directions and at the ends of the ranges (-1000000 and 1000000, 10^12 areas); permille at 1, 999 and 1000 with the limits; every comparison against a brute-force count of pixels on small rectangles (a property test over random rectangles up to 20 by 20) and against a `BigInteger` computation for the largest. |
| Rules | unit | L2 | One test per rule and code at the edge of its threshold and one over: `element_offscreen` with a box that touches the viewport edge (`x = W`: offscreen) and one that has a single pixel inside; `element_outside_viewport` at 499 and 500 permille for an interactive element (`medium`, `high`) and for a non-interactive one (always `medium`); the safe-area rule exclusive with the viewport rules and absent without a `safeArea`; `element_clipped` with a clip chain of three, a zero-size clip, an empty intersection of two clips, and `underScroll` exempting the content and not the container; `target_too_small` at 24 (none), 23, 12 (`medium`) and 11 (`high`), level `AAA` changing the minimum (44: 43 and 22 `medium`, 21 `high`) and the result's `thresholds`; overlap at 9, 10 and 11 percent (`10 * I >= m`), `interactive_covered` against `interactive_overlap` for equal `z`, a higher `z` before and after in the file, and the upper element smaller than the lower; an ancestor and its descendant not a conflict; `decor` and non-interactive containers never judged; `textOverflow` on a `text`; the 200-finding cap and its marker with the order of 4.9; the counts of the result complete when findings are dropped. |
| Property resolution | unit | L2 | `level` takes effect, is in the findings and in `thresholds`, and a value out of the set stops the start naming the property (`LayoutStressPropertiesIT`). |
| Result document | unit, functional | L1, L2 | 5.2 for each state, the file-level members with the rule members `null` in L1, layouts with findings first (at most 8) and items (at most 4), `issueBits` for each combination of rules, the depth of 7 levels, the worst case of 5.2 (`LayoutStressResultSizeTest` computes it and asserts the three limits of the channel), stored only when the module `completed`, the `GET` of `docs/api.md`. |
| AI summary | unit, functional | L3 | With a fake AI client: the facts, the system message and the instruction of section 6 exactly (a golden prompt), `preview.instruction` equals the string given to the `AiPrompt`, the preview facts equal the facts of the captured request, the worst-case facts all fit 360 characters with no param cut or the renderer says `truncated`, `GET /modules` says `aiReport` true, no change of any finding with AI off or failing, and the instruction never carries a file-derived string or a number of pixels. |
| Acceptance | acceptance | each | The acceptance test of each of L1 to L3 (named after its task id, as `docs/testing.md` requires): given the sample inputs, when a run is created through the API (with and without `moduleIds`), then the findings and the result document are those of this document. |

The samples of section 8 become fixtures for the integrated smoke and the end-to-end UI test of the infra lane, from a script that follows 8.2, as the Audio Cues logs, the performance captures and the UI exports did; the unit tests use the same bytes from a map of path to bytes.

## 10. Decisions for the owner

Choices the documents did not fix. The recommended answer is what this draft says; each is easy to change before approval.

| # | Question | Recommended answer | Alternatives |
| --- | --- | --- | --- |
| LS-1 | **Input: exported element boxes, not screenshots and not a run of the game.** One strict JSON document per file (`*.layout-stress.json`, 8 MiB) read with the existing `SafeJson` and the manifest's parse profile, integers, booleans and short strings only, the game (or its test harness) declaring the layouts it produced at each resolution. | Yes. Rendering a layout at 21:9 needs the game to run, which the rules forbid (`DECISIONS.md` #49); a screenshot needs segmentation to know where a button is and a decoder for untrusted bytes (`docs/ui-contrast.md` 1). The boxes are what the layout engine computed: exact, deterministic, engine-neutral, with every defence of the four modules before it reused. **This matches the MVP line of `docs/modules.md` candidate 7** ("simulated bounding box data or an export from a minigame") and its stated risk ("obtaining actual bounding boxes may require some instrumentation"), which 8.7 answers with a recipe. | Screenshots as well (a second format, an image decoder with its own limits, a segmentation rule); the module launching the game headless to produce the boxes (executes the build: forbidden, #49). |
| LS-2 | **Boxes are absolute, axis-aligned, integer rectangles in viewport pixels** (`x`, `y`, `w`, `h`, half-open, -1000000 to 1000000), already resolved by the producer; the module never composes a transform, an anchor or a relative coordinate. | Yes: the one shape every engine can write after layout, no matrix arithmetic, no float, and a rule that is a few comparisons of integers. A rotated element is its bounding box (4.10). | Boxes relative to the parent with the module resolving them (a transform stack, rounding rules, a second source of disagreement with the engine); floats (a fraction in the format, the module's decisions would need a tolerance); four edges (`left`, `top`, `right`, `bottom`) instead of a size (the same information; `w`, `h` makes a zero or negative size a plain range check). |
| LS-3 | **The game declares what an element is and whether it is interactive**: `kind` (`button`, `text`, `image`, `container`, `decor`) and `interactive` have **no default**, no name matching and no AI classification; `decor` and non-interactive containers are counted, never judged. | Yes, as AC-2 of Audio Cues and UC-3 of UI Contrast: the noise is bounded by the developer's own declaration, visible in the export and in the result. A forgotten `interactive` is a `missing_member`, not a silently unjudged button. Only the game knows that a full-bleed background is meant to leave the screen. | A default of `interactive` `false` (hides a missing declaration); deriving interactivity from `kind` `button` (a clickable panel, a text link and a disabled button would all be wrong); a fourth state `disabled` (more to explain, not needed in 0.1). |
| LS-4 | **The minimum hit target is the WCAG 2.2 pair, in the layout's own pixels**: 24 px at level `AA` (2.5.8, the default) and 44 px at `AAA` (2.5.5), on the shorter side of the declared box, selected by the property `shipcheck.layout-stress.level`; no conversion by density or physical size; no spacing exception. | Yes: published, citable numbers a team already knows, and the unit is exactly what the producer exports. A team that wants a physical minimum (a finger on a phone) exports at the device's resolution. | A larger default (44, or Apple's 44 pt and Android's 48 dp, which are not pixels); a per-platform table in the module (a density the export would have to carry); a property with any number (a free quality bar with no source; a next minor can add it). |
| LS-5 | **Scroll content is exempt from the position rules** when a clipping ancestor is declared `scrolls`; the container itself is judged. The overlap rule still uses the visible region, so a scrolled-out button is not compared. | Yes: a scroll list is clipped by design, and without the declaration every long list would be a wall of `element_clipped`. The declaration is explicit and visible, and a game that wrongly declares `scrolls` loses only the position check of that content (4.10). | No exemption (false positives on every list); the module guessing that a container scrolls (a guess per engine); judging the content against the scroll extent (a second rectangle the format would have to carry). |
| LS-6 | **Text overflow is a flag the engine reports (`textOverflow`), not a measurement.** Optional, only on `text`, default `false`; the module has no font, no shaping and no language. | Yes: only the engine that drew the text knows whether it fit, and the same string needs a different width in every language, so a module that guessed would be wrong in all but one. A game that does not report it gets no overflow findings, and every other rule works. Each shipped language is a layout of its own (4.7, 8.7). | A character-count or width estimate per `kind` (false findings in every language but one, and a heuristic the owner would have to tune); no overflow rule in 0.1 (the demo of candidate 7 mentions "clipped text"); a required flag (blocks producers that cannot report it). |
| LS-7 | **Severities:** `high` for an invalid export, a covered interactive element, an interactive element at least half lost (outside the viewport, clipped, offscreen) or with an overflowing label, and a target under half the minimum; `medium` for the rest. **The AI never decides a kind, a flag or a severity.** | Yes. The constants (the half, 500 permille; the 10 percent) are part of the module version, so tuning one is a minor of the module. | All `medium`; `critical` for an offscreen interactive element (nothing in the module blocks a release); the severity of a position finding by how far it is, not by whether it is interactive. |
| LS-8 | **One layout is a screen at one resolution; one export holds up to 120 layouts, 1000 elements each, 10000 in all, at most 256 interactive per layout, 16 ancestors per element, four exports per run** (2.5, 2.6, 2.7, 4.9). | Yes: reachable by a real game (about 8 screens at 15 resolutions), and they bound the pair tests at about 1.27 million per export and the file at about 1 MB of compact elements. | Larger caps (more result and more work); no cap on interactive elements with a sweep-line overlap (a more complex rule for the hostile case that 256 already covers); one layout per file (more files for the same data). |
| LS-9 | **Overlap is a conflict at 10 percent of the smaller visible region**, between interactive elements that are not ancestor and descendant, with `interactive_covered` (`high`) when the lower one is wholly under the upper by `z` and then by document order, and `interactive_overlap` (`medium`) otherwise. | Yes: it separates "unreachable" (always a defect) from "touching" (maybe intended), and ignores the hairline overlaps of padding. Equal `z` follows the order of an engine's sibling list. | Any overlap of one pixel (noise); a different threshold (5, 25 percent); judging non-interactive overlap too (decorative overlap is normal); a rule on the centre point of each element (misses an edge-on-edge overlap). |
| LS-10 | **The result document is a summary** (4 exports, 8 described layouts and 4 described failing elements per layout; nesting of 7 levels; the worst case, computed by the test, is 53715 bytes of the 64 KiB, with 1671 values), which the UI draws as the layouts at their own proportions with the failing boxes marked; `issueBits` is a fixed bit table. A paged endpoint with every box is out of 0.1. | Yes: the 64 KiB channel cannot hold 10000 boxes; the UI task needs the failing boxes, the viewport and the safe area the module already has. The first draft with 12 layouts of 6 items was 85715 bytes and could not fit. | 6 layouts of 4 items (46259 bytes); a smaller `items` and more layouts; a flat `issues` array of names instead of the bits (a level more: eight, the limit of the sink); a paged endpoint now. |
| LS-11 | **The AI summary** reuses the three operations of REST 0.3.0 by module id and changes no endpoint (only the instruction id and `aiReport`); it describes the pattern and the kind of change that would help (anchoring, scaling, minimum size, scrolling), marks guesses as hypotheses, **never proposes coordinates, sizes or pixel values**, never decides a kind, never gives a command or code, and the preview shows all of it before anything is sent. **This departs from `docs/modules.md` candidate 7, which has the AI "suggest layout adjustments"** in the sense of concrete ones. | Yes. A number the model invents can fail the same rule and carries false authority; a deterministic fix is a computed position (LS-14), not a model's guess. | The AI proposes sizes and offsets with a warning that they are unchecked; a separate endpoint; an automatic summary at the end of a run (a surprise upload and cost). |
| LS-12 | **Names and units:** the module id `layout_stress`; the file suffix `.layout-stress.json`; the format name `shipcheck.layout-stress`; the params `...Px` for pixels and `...Permille` for parts; `layoutProblem` and `layoutPointer` as **their own params** (16 values) beside `exportProblem` of UI Contrast (15), because R6 gives one name one set of values. | Yes. | Reusing `exportProblem` and adding `invalid_reference` to the set of UI Contrast (one param and one set of texts for both modules, but the two documents then have to be approved and merged together); a different suffix (`.layout.json`). |
| LS-13 | **No approved contract is changed incompatibly; the next REST minor (the coordinator assigns the number; this draft assumes it follows the proposal of `docs/ui-contrast.md`) is an additive minor of the backend's own contract.** The module is a new module id that reuses `moduleIds` (REST 0.4.0), the result endpoint, the AI report operations and the properties clause of `docs/module-interface.md` 0.1.6 as they are. What is **added** is the REST minor: twelve finding codes and the nineteen `Finding.params` they use (six shared with UI Contrast, thirteen new), the schemas `LayoutStressSummary` and its parts, `LayoutStressState` and `LayoutStressResult` in the `ModuleResult` `oneOf`, the instruction id; and, for consumers, texts in the frontend locale files (`findings.layout_stress.<code>.title/description/remediation`, `values.layout_problem.*`, `layout_stress.state.*`, `layout_stress.issue.*` for the eight bits, `modules.name.layout_stress` in every shipped locale: `en`, `es`, `ja`, `ko`, `pt-BR`, `zh-CN`, `zh-TW`, `docs/i18n.md`). | Yes. | Folding the module into another (a different meaning of "export", a larger result document). |
| LS-14 | **No position or size is suggested in 0.1** (neither by the rules nor by the AI). A later version may add a deterministic suggestion (the nearest position that puts the box inside the viewport, the safe area and its clip, or the smallest size that meets the minimum, as numbers the module computed and checked). | Yes: the module stays a checker; a computed fix is a candidate addition once the owner wants it. | A suggested box in each finding now (a new param and a search to define and bound); none ever. |
| LS-15 | **No image decoding, no replay, no layout and no execution.** The module never opens a picture, never runs the game, never lays anything out and never takes a screenshot (`DECISIONS.md` #49); the export is the game's claim and is not authenticated. | Yes. | A harness shipped with ShipCheck that runs the build at each resolution to produce the export (executes the build; any such feature needs its own decision first). |

## 11. Delivery

A proposal for the coordinator, split the way B20 and B21 split Audio Cues (the format and the structure first, the rules and the AI next, then the interface and the samples); the task IDs are the coordinator's to assign, so L1 to L5 below are placeholders (B23 is this documentation task only). Nothing is started before the owner approves this document.

| Task | Lane | Delivers | Does not |
| --- | --- | --- | --- |
| **L1, format and parse** | backend | This format, approved first; the REST minor merged into `docs/api.md` and `docs/api.openapi.yaml` behind pending sets (all twelve codes, the param schemas and the result schema published whole, as 0.5.0 and 0.6.0 were), its entry in `ModuleResult`; the module bean `io.shipcheck.backend.modules.layout_stress` with its descriptor, discovery LS1, `appliesTo`, `selfCheck`, the parse and validation LS2 on `SafeJson` (the signed integer grammar and booleans), the model LS3 (boxes, the inherited clip and `underScroll` as integers), the codes `export_invalid`, `export_empty` and `exports_not_analyzed`; the file-level result document with every member of the rules `null` and `thresholds` `null`; the golden, parser, hostile, memory, discovery and result-size tests; its acceptance test. | The rules LS4 to LS7, the property, the AI summary. |
| **L2, rules** | backend | LS4 to LS7, the eight rule codes and `findings_truncated`, the property `shipcheck.layout-stress.level` and its validation, the geometry, the statistics, `byRule`, `layouts`, `items`, `issueBits` and `thresholds` of the result document, the sample exports as golden files with their sizes and hashes confirmed or patched into 8.2 and the hand-worked numbers of 8.3 and 8.4 confirmed; the geometry, rules and property tests; its acceptance test. | New file formats. |
| **L3, AI summary** (small, may be folded into L2) | backend | `ReportEnricher` of the module, the facts, the instruction `layout_stress.report/1`, the golden prompt, the worst-case test; `GET /modules` says `aiReport` true. | A new endpoint. |
| **L4, UI** (frontend lane, after the REST client is regenerated) | frontend | The Layout Stress results screen: for each described layout the viewport and the safe area drawn at their own proportions with the failing boxes marked by the bits of `issueBits`, the list of layouts with their counts, the findings list, the AI summary with its preview; the texts of the new codes in every shipped locale (`docs/i18n.md`: the namespace `layout_stress`, `layout_stress.pointer_root`, `layout_stress.state.*` with an `enumLabels` entry, `layout_stress.issue.*`, `values.layout_problem.*`, and `modules.name.layout_stress`, a translated description as 0.5.1 says: proposals `Layout stress`, `Estresse de layout`, `Estrés del diseño`, `レイアウトストレス`, `레이아웃 스트레스`, `布局压力测试`, `版面壓力測試`, for the F10-style review); a clarification patch of `docs/i18n.md` is the frontend lane's. | Layout computation in the browser; a layout editor. |
| **L5, samples and end-to-end** (infra lane) | infra | `make samples` also writes `layout-complete`, `layout-broken` and the wrapped zip, by script from 8.2 (and the invalid documents of 8.6); the sample expectations; the smoke of the full flow; the end-to-end UI test (run on each sample with each module, the findings against the expected codes, screenshots) and the plan for the test-only MCP tester. | Product code. |

Order and dependencies: the format is approved first; L1, then the infra samples script of L5 (it needs only this document), can run in parallel with the frontend's generated client after the REST minor is merged; L2 comes before the UI of L4 is wired to real numbers; L3 and the UI's AI panel come last. The REST minor is merged by whichever of `docs/ui-contrast.md` and this document is implemented first, and the other takes the next one: the six shared params (5.1) are declared by the first and reused by the second. The coordinator adds the CHANGELOG, ROADMAP and `SECURITY.md` lines with each task and the contract bump (`docs/api.md`, the text rows "Texts the frontend must provide") with L1, and reconciles `docs/modules.md` candidate 7 on approval (LS-1, LS-11).
