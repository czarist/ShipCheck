"""The scenario of task X9 (`infra/e2e/scenarios/full-flow.md`): the steps an AI tester follows through the Playwright MCP to drive the
real screens as a user would, with the expected values GENERATED from `samples.e2e_plan()` (the plan that `make e2e` of X8 asserts)
and the visible labels read from the English locale file of the frontend, so the scenario, the X8 test and the UI share their sources.

    scenario.py                                 print the scenario to standard output, texts from the snapshot labels.json
    scenario.py --check FILE                    exit 0 only when FILE is exactly what the line above prints (the infra tests do it)
    scenario.py --source DIR [--emit-labels]    texts from the locale folder of the frontend (frontend/src/locales); with --emit-labels
                                                print the snapshot labels.json (the keys used and their text) instead of the scenario

`make e2e-scenario` writes both files from the real locale files; `make e2e-scenario-check` compares both with what the frontend says now.
Standard library only; nothing here touches Docker, the network or the stack.
"""
import argparse
import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import samples  # noqa: E402

LABELS = Path(__file__).resolve().parents[1] / "e2e" / "scenarios" / "labels.json"
PROJECT = "e2e-mcp-flow"
SAMPLES_ROOT = "/samples"
MODULES = ("audio_cues", "build_integrity", "input_sequence", "layout_stress", "performance_budget", "session_stability", "ui_contrast")  # the order of the form: by id
SEVERITIES = ("critical", "high", "medium", "low", "info")
STATUS_ORDER = ("ok", "missing", "optional_missing", "size_mismatch", "hash_mismatch", "case_mismatch", "skipped", "unverified")
# The samples of the scenario, and which runs of the plan are walked: the folder form of each, the runs that choose the modules, and
# the run of the zip form with every module (none ticked), so a zip, each module alone and all of them are all seen once.
REPRESENTATIVE = ("starfall-complete", "starfall-broken", "racer-complete", "racer-broken", "racer-structure", "perf-complete", "perf-broken", "perf-structure",
                  "audio-complete", "audio-broken", "audio-structure", "ui-complete", "ui-broken", "ui-structure", "layout-complete", "layout-broken", "layout-structure",
                  "session-complete", "session-broken", "session-structure")
AI_RUNS = (("starfall-broken", "folder", ("build_integrity",), "build_integrity"), ("racer-broken", "folder", ("input_sequence",), "input_sequence"),
           ("perf-broken", "folder", ("performance_budget",), "performance_budget"), ("audio-broken", "folder", ("audio_cues",), "audio_cues"),
           ("ui-broken", "folder", ("ui_contrast",), "ui_contrast"), ("layout-broken", "folder", ("layout_stress",), "layout_stress"),
           ("session-broken", "folder", ("session_stability",), "session_stability"))


class Locale:
    """The texts of the screens: from the locale files of the frontend (and then every key read is recorded, for `--emit-labels`), or from
    the snapshot `labels.json` of the keys the scenario uses, so the scenario can be checked where the frontend folder is not mounted."""

    def __init__(self, source):
        source = Path(source)
        self.used = {"en": {}, "pt-BR": {}}
        if source.is_dir():
            self.tables = {tag: json.loads((source / f"{tag}.json").read_text(encoding="utf-8")) for tag in self.used}
            self.flat = None
        else:
            self.tables = None
            self.flat = json.loads(source.read_text(encoding="utf-8"))

    def get(self, key, tag="en"):
        if self.flat is not None:
            return self.flat[tag][key]
        value = self.tables[tag]
        for part in key.split("."):
            value = value[part]
        if not isinstance(value, str):
            raise KeyError(key)
        self.used[tag][key] = value
        return value


def selected_runs():
    runs = []
    for run in samples.e2e_plan():
        if run["sample"] in REPRESENTATIVE and (run["kind"] == "folder" or not run["modules"]):
            runs.append(run)
    return runs


def location(run):
    sample = next(entry for entry in samples.build_samples() if entry.name == run["sample"])
    return f"{SAMPLES_ROOT}/folders/{sample.name}" if run["kind"] == "folder" else f"{SAMPLES_ROOT}/zips/{sample.name}.zip"


def slug(*parts):
    return "-".join("".join(c if c.isalnum() else "-" for c in str(p).lower()).strip("-") for p in parts)


class Writer:
    def __init__(self, locale):
        self.locale = locale
        self.lines = []
        self.step = 0
        self.indent = ""

    def label(self, key):
        return f"**{self.locale.get(key)}**"

    def add(self, text=""):
        self.lines.append(self.indent + text if text else text)

    def heading(self, text):
        self.add()
        self.add(f"## {text}")
        self.add()

    def begin(self, title, shot):
        self.step += 1
        self.add(f"### Step {self.step}. {title}")
        self.add()
        self.shot = f"{self.step:02d}-{shot}"

    def screenshot(self):
        self.add(f"- Screenshot: `browser_take_screenshot` with filename `{self.shot}.png`.")
        self.add()


def findings_lines(w, run):
    L = w.locale
    found = {}
    for item in run["findings"]:
        key = (item["code"], item["severity"], item["path"])
        found[key] = found.get(key, 0) + 1
    if not found:
        w.add(f"- The findings list shows the title \"{L.get('results.findings.empty_title')}\" and no finding.")
    else:
        w.add(f"- The {w.label('results.findings.heading')} list has exactly {len(run['findings'])} finding(s), as `code | severity | path` (a count in brackets means that line appears that many times):")
        for (code, severity, path), count in sorted(found.items(), key=lambda item: (item[0][0], item[0][1], item[0][2] or "")):
            times = f" [x{count}]" if count > 1 else ""
            where = path if path is not None else L.get('results.finding.location_run')
            w.add(f"  - `{code}` | {L.get('results.severity.' + severity)} | `{where}`{times}")
    counts = [sum(1 for item in run["findings"] if item["severity"] == severity) for severity in SEVERITIES]
    shown = ", ".join(f"{L.get('results.severity.' + severity)} {count}" for severity, count in zip(SEVERITIES, counts))
    w.add(f"- The bar of findings by severity reads: {shown}.")


def modules_lines(w, run):
    L = w.locale
    rows = [("core", "completed")] + list(run["moduleStatus"].items())
    w.add(f"- The table {w.label('runs.modules.heading')} has {len(rows)} rows ({w.label('runs.modules.module')} / {w.label('runs.modules.status')}):")
    for module, status in rows:
        w.add(f"  - {L.get('modules.name.' + module)}: {L.get('modules.status.' + status)}")


def integrity_lines(w, run):
    L = w.locale
    bi = run["bi"]
    if bi is None:
        w.add(f"- There is no {L.get('integrity.heading')} panel on the page.")
        return
    w.add(f"- The {w.label('integrity.heading')} panel shows {w.label('integrity.state_label')}: \"{L.get('integrity.manifest_state.' + bi['state'])}\".")
    if bi["state"] != "ok":
        w.add("- It shows a note saying nothing was compared, and no totals or groups.")
        return
    w.add(f"- {w.label('integrity.totals.heading')}: {L.get('integrity.totals.expected')} {bi['expected']}; {L.get('integrity.totals.unexpected')} {bi['unexpected']}; "
          f"{L.get('integrity.totals.broken_references')} {bi['broken']}; {L.get('integrity.totals.hashed_bytes')} {bi['hashedBytes']} bytes.")
    statuses = ", ".join(f"{L.get('integrity.status.' + status)} {bi['statuses'][status]}" for status in STATUS_ORDER)
    w.add(f"- {w.label('integrity.status.heading')} (every status is listed, with its count): {statuses}.")
    w.add(f"- {w.label('integrity.groups.heading')}: {len(bi['groups'])} groups. A group lists only the statuses it has:")
    for group, counts in sorted(bi["groups"].items()):
        have = ", ".join(f"{L.get('integrity.status.' + status)} {counts[status]}" for status in STATUS_ORDER if counts[status])
        w.add(f"  - `{group}`: {have}")


def sequence_lines(w, run):
    L = w.locale
    result = run["is"]
    if result is None:
        w.add(f"- There is no {L.get('input_sequence.heading')} panel on the page.")
        return
    w.add(f"- The {w.label('input_sequence.heading')} panel shows {L.get('input_sequence.totals.found')} {result['found']} and {L.get('input_sequence.totals.analyzed')} {result['analyzed']}"
          f"{' (and a note that only some of them were analyzed)' if result['found'] > result['analyzed'] else ''}.")
    w.add(f"- It lists {len(result['recordings'])} recording(s) under {w.label('input_sequence.recordings.heading')}:")
    for recording in result["recordings"]:
        state = L.get("input_sequence.state." + recording["state"])
        if recording["state"] != "ok":
            w.add(f"  - `{recording['path']}`: {L.get('input_sequence.recording.state')} \"{state}\"; no chart and no curve.")
            continue
        w.add(f"  - `{recording['path']}`: \"{state}\"; {L.get('input_sequence.recording.name')} \"{recording['name']}\", {L.get('input_sequence.recording.profile')} \"{recording['profile']}\", "
              f"{L.get('input_sequence.recording.events')} {recording['events']}, {L.get('input_sequence.recording.applied')} {recording['applied']}; "
              f"the {L.get('input_sequence.timeline.title')} chart and {recording['curves']} transfer curves.")


def performance_lines(w, run):
    L = w.locale
    result = run.get("pb")
    if result is None:
        w.add(f"- There is no {L.get('performance_budget.heading')} panel on the page.")
        return
    w.add(f"- The {w.label('performance_budget.heading')} panel shows {L.get('performance_budget.totals.found')} {result['capturesTotal']} and "
          f"{L.get('performance_budget.totals.analyzed')} {result['capturesAnalyzed']}"
          f"{' (and a note that only some of them were analyzed)' if result['capturesTotal'] > result['capturesAnalyzed'] else ''}, "
          f"and {w.label('performance_budget.thresholds.heading')} with four values (the first, {L.get('performance_budget.thresholds.min_fps')}, is 30).")
    w.add(f"- It lists {len(result['captures'])} capture(s) under {w.label('performance_budget.captures.heading')}:")
    for capture in result["captures"]:
        state = L.get("performance_budget.state." + capture["state"])
        if capture["state"] != "ok":
            w.add(f"  - `{capture['path']}`: {L.get('performance_budget.capture.state')} \"{state}\"; no scene and no chart.")
            continue
        scenes = ", ".join(f"`{scene}`" for scene in capture["scenes"])
        charts = (f"; each scene card has a table of ten rows, the {L.get('performance_budget.timeline.title')} chart and, where the findings name a stretch "
                  f"under the budget, the {L.get('performance_budget.heatmap.title')} chart") if capture["charts"] else "; each scene card has a table of ten rows"
        w.add(f"  - `{capture['path']}`: \"{state}\"; {L.get('performance_budget.capture.name')} \"{capture['name']}\", {L.get('performance_budget.capture.frames')} "
              f"{capture['frames']:,}, {L.get('performance_budget.capture.markers')} {capture['markers']}; {len(capture['scenes'])} scene card(s), in this order: {scenes}{charts}.")


def audio_lines(w, run):
    L = w.locale
    result = run.get("ac")
    if result is None:
        w.add(f"- There is no {L.get('audio_cues.heading')} panel on the page.")
        return
    w.add(f"- The {w.label('audio_cues.heading')} panel shows {L.get('audio_cues.totals.found')} {result['logsTotal']} and "
          f"{L.get('audio_cues.totals.analyzed')} {result['logsAnalyzed']}"
          f"{' (and a note that only some of them were analyzed)' if result['logsTotal'] > result['logsAnalyzed'] else ''}, "
          f"and {w.label('audio_cues.thresholds.heading')} with two values (the first, {L.get('audio_cues.thresholds.window')}, is 200 ms).")
    w.add(f"- It lists {len(result['logs'])} log(s) under {w.label('audio_cues.logs.heading')}:")
    for log in result["logs"]:
        state = L.get("audio_cues.state." + log["state"])
        if log["state"] != "ok":
            w.add(f"  - `{log['path']}`: {L.get('audio_cues.log.state')} \"{state}\"; no timeline and no cue card.")
            continue
        w.add(f"  - `{log['path']}`: \"{state}\"; {L.get('audio_cues.log.name')} \"{log['name']}\", {L.get('audio_cues.log.declared_cues')} {log['declaredCues']}, "
              f"{L.get('audio_cues.log.audio_events')} {log['audioEvents']}, {L.get('audio_cues.log.visual_events')} {log['visualEvents']}; "
              f"the {L.get('audio_cues.timeline.title')} chart with {log['marks']} tick(s) of uncovered times; {len(log['cues'])} cue card(s) under {w.label('audio_cues.cues.heading')}:")
        for cue in log["cues"]:
            lost = f", {L.get('audio_cues.cue.direction_lost')} {cue['directionLost']}" if cue["directional"] else ""
            times = ", ".join(f"{time:,} ms" for time in cue["uncoveredMs"]) or L.get("audio_cues.cue.times_none")
            w.add(f"    - `{cue['id']}`: {L.get('audio_cues.cue.occurrences')} {cue['occurrences']}, {L.get('audio_cues.cue.covered')} {cue['covered']}{lost}, "
                  f"{L.get('audio_cues.cue.missed')} {cue['missed']}; {L.get('audio_cues.cue.uncovered_times')}: {times}.")


def ratio(hundredths):
    """A ratio as the page writes it (ICU number, at most three decimals): 407 reads 4.07, 450 reads 4.5, 2100 reads 21."""
    return f"{hundredths / 100:.2f}".rstrip("0").rstrip(".")


def contrast_lines(w, run):
    L = w.locale
    result = run.get("uc")
    if result is None:
        w.add(f"- There is no {L.get('ui_contrast.heading')} panel on the page.")
        return
    limits = result["thresholds"]
    w.add(f"- The {w.label('ui_contrast.heading')} panel shows {L.get('ui_contrast.totals.found')} {result['exportsTotal']} and "
          f"{L.get('ui_contrast.totals.analyzed')} {result['exportsAnalyzed']}"
          f"{' (and a note that only some of them were analyzed)' if result['exportsTotal'] > result['exportsAnalyzed'] else ''}, "
          f"and {w.label('ui_contrast.thresholds.heading')} with four values: {L.get('ui_contrast.thresholds.level')} {limits['level']}, {L.get('ui_contrast.thresholds.text')} "
          f"{ratio(limits['textHundredths'])}:1, {L.get('ui_contrast.thresholds.large_text')} {ratio(limits['largeTextHundredths'])}:1, "
          f"{L.get('ui_contrast.thresholds.component')} {ratio(limits['componentHundredths'])}:1.")
    w.add(f"- It lists {len(result['exports'])} export(s) under {w.label('ui_contrast.exports.heading')}:")
    for entry in result["exports"]:
        state = L.get("ui_contrast.state." + entry["state"])
        if entry["state"] == "invalid":
            w.add(f"  - `{entry['path']}`: {L.get('ui_contrast.export.state')} \"{state}\"; no screen table and no element card.")
            continue
        label = entry["export"] or {}
        modes = "; ".join(f"{L.get('ui_contrast.export.collapsing').replace('{mode}', L.get('values.vision_mode.' + mode))} {entry['collapsing'][mode]}"
                          for mode in samples.UC_MODES)
        worst = f"{ratio(entry['worstRatioHundredths'])}:1" if entry["worstRatioHundredths"] is not None else L.get("ui_contrast.export.worst_none")
        w.add(f"  - `{entry['path']}`: \"{state}\"; {L.get('ui_contrast.export.name')} \"{label.get('name') or L.get('ui_contrast.export.not_given')}\", "
              f"{L.get('ui_contrast.export.screens')} {entry['screens']}, {L.get('ui_contrast.export.text_elements')} {entry['textElements']}, "
              f"{L.get('ui_contrast.export.component_elements')} {entry['componentElements']}, {L.get('ui_contrast.export.failing_text')} {entry['failingText']}, "
              f"{L.get('ui_contrast.export.failing_component')} {entry['failingComponent']}; {modes}; "
              f"{L.get('ui_contrast.export.worst')} {worst}.")
        if entry["state"] == "empty":
            w.add("    - No screen table and no element card (nothing to judge).")
            continue
        screens = "; ".join(f"`{s['id']}` {s['judged']} judged, {s['failing']} failing, {s['collapsing']} collapsing" for s in entry["screenList"])
        w.add(f"    - {w.label('ui_contrast.screens.heading')} table, one row per screen, in this order: {screens}"
              f"{'; and a note that ' + str(entry['screensOmitted']) + ' more are not listed' if entry['screensOmitted'] else ''}.")
        w.add(f"    - {len(entry['items'])} element card(s) under {w.label('ui_contrast.items.heading')}"
              f"{', and a note that ' + format(entry['itemsOmitted'], ',') + ' more are not listed' if entry['itemsOmitted'] else ''}, in this order:")
        for item in entry["items"]:
            collapse = [L.get("values.vision_mode." + mode) for mode in samples.UC_MODES if item["simulated"][mode]["collapses"]]
            ends = f"; \"{L.get('ui_contrast.item.collapses')}\" under {', '.join(collapse)}" if collapse else f"; \"{L.get('ui_contrast.item.holds')}\" under all three simulated modes"
            verdict = L.get("ui_contrast.item.pass" if item["passes"] else "ui_contrast.item.fail")
            w.add(f"      - `{item['id']}` on screen `{item['screenId']}`: {L.get('ui_contrast.item.ratio')} {ratio(item['ratioHundredths'])}:1, "
                  f"{L.get('ui_contrast.item.required')} {ratio(item['requiredHundredths'])}:1, \"{verdict}\"{ends}; four colour pairs (normal vision and the three modes) with a swatch each.")


def number(value):
    """A whole number as the English page writes it: 3440 reads 3,440."""
    return f"{value:,}"


def layout_lines(w, run):
    L = w.locale
    result = run.get("ls")
    if result is None:
        w.add(f"- There is no {L.get('layout_stress.heading')} panel on the page.")
        return
    limits = result["thresholds"]
    w.add(f"- The {w.label('layout_stress.heading')} panel shows {L.get('layout_stress.totals.found')} {result['exportsTotal']} and "
          f"{L.get('layout_stress.totals.analyzed')} {result['exportsAnalyzed']}"
          f"{' (and a note that only some of them were analyzed)' if result['exportsTotal'] > result['exportsAnalyzed'] else ''}, "
          f"and {w.label('layout_stress.thresholds.heading')} with three values: {L.get('layout_stress.thresholds.level')} {limits['level']}, "
          f"{L.get('layout_stress.thresholds.min_target')} {number(limits['minTargetPx'])} px, {L.get('layout_stress.thresholds.overlap_min')} "
          f"{number(limits['overlapMinPercent'])}%.")
    w.add(f"- It lists {len(result['exports'])} export(s) under {w.label('layout_stress.exports.heading')}:")
    for entry in result["exports"]:
        state = L.get("layout_stress.state." + entry["state"])
        if entry["state"] == "invalid":
            w.add(f"  - `{entry['path']}`: {L.get('layout_stress.export.state')} \"{state}\"; the note \"{L.get('layout_stress.export.invalid_note')}\" and no layout card.")
            continue
        label = entry["export"] or {}
        rules = "; ".join(f"{L.get('layout_stress.export.rule').replace('{rule}', L.get('layout_stress.issue.' + rule))} {entry['byRule'][key]}"
                          for rule, key in samples.LS_RULE_KEYS)
        w.add(f"  - `{entry['path']}`: \"{state}\"; {L.get('layout_stress.export.name')} \"{label.get('name') or L.get('layout_stress.export.not_given')}\", "
              f"{L.get('layout_stress.export.layouts')} {number(entry['layoutsTotal'])}, {L.get('layout_stress.export.elements')} {number(entry['elementsTotal'])}, "
              f"{L.get('layout_stress.export.judged')} {number(entry['judgedElements'])}, {L.get('layout_stress.export.interactive')} {number(entry['interactiveElements'])}, "
              f"{L.get('layout_stress.export.decor')} {number(entry['decorElements'])}, {L.get('layout_stress.export.failing')} {number(entry['failingElements'])}; {rules}.")
        if entry["state"] == "empty":
            w.add("    - The note \"" + L.get("layout_stress.export.empty_note") + "\" and no layout card (nothing to judge).")
            continue
        w.add(f"    - {len(entry['layouts'])} layout card(s) under {w.label('layout_stress.layouts.heading')}"
              f"{', and a note that ' + number(entry['layoutsOmitted']) + ' more are not listed' if entry['layoutsOmitted'] else ''}, in this order:")
        for layout in entry["layouts"]:
            safe = layout["safeArea"]
            where = (f"{L.get('layout_stress.layout.safe_area')} x {number(safe['x'])}, y {number(safe['y'])}, {number(safe['w'])} by {number(safe['h'])}"
                     if safe else f"{L.get('layout_stress.layout.safe_area')} \"{L.get('layout_stress.layout.safe_area_none')}\"")
            w.add(f"      - `{layout['screenId']}` at {number(layout['width'])} by {number(layout['height'])}: {L.get('layout_stress.layout.judged')} {number(layout['judged'])}, "
                  f"{L.get('layout_stress.layout.failing')} {number(layout['failing'])}; {where}"
                  f"{'; and a note that ' + number(layout['itemsOmitted']) + ' more elements are not listed' if layout['itemsOmitted'] else ''}.")
            if not layout["items"]:
                w.add(f"        - No figure and no table: \"{L.get('layout_stress.items.none')}\".")
                continue
            w.add(f"        - A figure with {len(layout['items'])} numbered box(es) and a table, one row per failing element, in this order:")
            for position, item in enumerate(layout["items"], 1):
                problems = ", ".join(f"\"{L.get('layout_stress.issue.' + rule)}\"" for bit, rule, _ in samples.LS_RULE_BITS if item["issueBits"] & bit)
                kind = L.get("layout_stress.kind." + item["kind"]) + (f" ({L.get('layout_stress.items.interactive')})" if item["interactive"] else "")
                w.add(f"          - {position}. `{item['id']}`: {kind}, box {number(item['x'])}, {number(item['y'])}, {number(item['w'])}, {number(item['h'])}; {problems}.")


def js_round(value):
    """`Math.round` of the page: halves go up."""
    return math.floor(value + 0.5)


def decimal(value):
    """A number with at most three decimals, grouped, as the English page writes it (`{value, number}`): 31.6, 60, 1,498."""
    return f"{value:,.3f}".rstrip("0").rstrip(".")


def minutes(ms):
    """A time of the session as the page writes it: minutes with one decimal ("31.6 min")."""
    return f"{decimal(js_round(ms / 6000) / 10)} min"


def seconds(ms):
    return f"{decimal(js_round(ms / 100) / 10)} s"


def size(value):
    """A size as the page writes it (1 KB = 1024 bytes, one decimal from KB up): 5242880 reads 5 MB, 1558183936 reads 1.5 GB."""
    units = ("byte", "KB", "MB", "GB", "TB")
    amount, unit = float(value), 0
    while amount >= 1024 and unit < len(units) - 1:
        amount /= 1024
        unit += 1
    if unit == 0:
        return f"{value:,} {'byte' if value == 1 else 'bytes'}"
    return f"{math.floor(amount * 10 + 0.5) / 10:,.1f}".rstrip("0").rstrip(".") + f" {units[unit]}"


def level(resource, value):
    return ("-" if value < 0 else "") + (size(abs(value)) if resource["unit"] == "bytes" else f"{abs(value):,}")


def step_slot(entry, resource):
    """The slot (1 to 32) whose time of docs/session-stability.md 5.2 is the `stepMs` of the resource."""
    for k in range(32):
        if entry["warmupMs"] + ((2 * k + 1) * resource["analyzedMs"]) // 64 == resource["stepMs"]:
            return k + 1
    raise ValueError(f"{resource['id']}: stepMs is not the time of a slot")


def session_lines(w, run):
    L = w.locale
    result = run.get("ss")
    if result is None:
        w.add(f"- There is no {L.get('session_stability.heading')} panel on the page.")
        return
    limits = result["thresholds"]
    w.add(f"- The {w.label('session_stability.heading')} panel shows {L.get('session_stability.totals.found')} {result['logsTotal']} and "
          f"{L.get('session_stability.totals.analyzed')} {result['logsAnalyzed']}"
          f"{' (and a note that only some of them were analyzed)' if result['logsTotal'] > result['logsAnalyzed'] else ''}, "
          f"and {w.label('session_stability.thresholds.heading')} with two values: {L.get('session_stability.thresholds.bytes')} {size(limits['maxGrowthBytesPerMinute'])} per minute, "
          f"{L.get('session_stability.thresholds.items')} {limits['maxGrowthItemsPerMinute']} per minute.")
    w.add(f"- It lists {len(result['logs'])} log(s) under {w.label('session_stability.logs.heading')}:")
    for entry in result["logs"]:
        state = L.get("session_stability.state." + entry["state"])
        if entry["state"] == "invalid":
            w.add(f"  - `{entry['path']}`: {L.get('session_stability.log.state')} \"{state}\"; the note \"{L.get('session_stability.log.invalid_note')}\" and no resource card.")
            continue
        label = entry["session"] or {}
        w.add(f"  - `{entry['path']}`: \"{state}\"; {L.get('session_stability.log.name')} \"{label.get('name') or L.get('session_stability.log.not_given')}\", "
              f"{L.get('session_stability.log.resources')} {entry['declaredResources']}, {L.get('session_stability.log.samples')} {entry['samples']:,}, "
              f"{L.get('session_stability.log.duration')} {minutes(entry['durationMs'])}, {L.get('session_stability.log.warmup')} {minutes(entry['warmupMs'])}.")
        if entry["state"] == "empty":
            w.add("    - The note \"" + L.get("session_stability.log.empty_note") + "\" and no resource card (nothing to judge).")
            continue
        w.add(f"    - {len(entry['resources'])} resource card(s) under {w.label('session_stability.resources.heading')}"
              f"{', and a note that ' + str(entry['resourcesOmitted']) + ' more are not listed' if entry['resourcesOmitted'] else ''}, in this order:")
        for resource in entry["resources"]:
            none = L.get("session_stability.not_judged")
            rate = lambda value: f"{level(resource, value)} per minute" if value is not None else none  # noqa: E731
            lvl = lambda value: level(resource, value) if value is not None else none  # noqa: E731
            step = (f"{level(resource, resource['stepSize'])} about {decimal(js_round(resource['stepMs'] / 6000) / 10)} min into the session"
                    if resource["stepSize"] is not None else L.get("session_stability.resource.no_step"))
            w.add(f"      - `{resource['id']}`: \"{L.get('session_stability.trend.' + resource['trend'])}\"; {L.get('session_stability.resource.kind')} "
                  f"{L.get('values.resource_kind.' + resource['kind'])}; {L.get('session_stability.resource.rate')} {rate(resource['ratePerMinute'])} beside "
                  f"{L.get('session_stability.resource.limit')} {rate(resource['maxGrowthPerMinute'])}; {L.get('session_stability.resource.tail_rate')} {rate(resource['tailRatePerMinute'])}; "
                  f"{L.get('session_stability.resource.start')} {lvl(resource['startLevel'])}, {L.get('session_stability.resource.end')} {lvl(resource['endLevel'])}, "
                  f"{L.get('session_stability.resource.peak')} {lvl(resource['peakLevel'])}; {L.get('session_stability.resource.step')} {step}; "
                  f"{L.get('session_stability.resource.window')} {minutes(resource['analyzedMs'])}, {L.get('session_stability.resource.window_samples')} {resource['windowSamples']:,}, "
                  f"{L.get('session_stability.resource.bins')} {resource['binsFilled']} of 32, {L.get('session_stability.resource.gaps')} {resource['gaps']}, "
                  f"{L.get('session_stability.resource.longest_gap')} {seconds(resource['longestGapMs'])}.")
            if resource["series"] is None:
                w.add(f"        - No chart; the note \"{L.get('session_stability.resource.too_little_note')}\"")
                continue
            holes = sum(1 for value in resource["series"] if value is None)
            crosses = f" and {holes} cross(es) on the baseline for slots without samples" if holes else ""
            marker = f"; a dashed vertical line with a triangle (the step) at slot {step_slot(entry, resource)}" if resource["stepMs"] is not None else ""
            w.add(f"        - A trend chart of {32 - holes} point(s) joined by a line{crosses}{marker}; {w.label('session_stability.trend_chart.show_values')} opens a table of 32 slots.")


def run_step(w, run, ai):
    L = w.locale
    ticked = [L.get("modules.name." + module) for module in run["modules"]]
    ticks = ", ".join(ticked) if ticked else "none (leave every box unticked: " + L.get("runs.start.modules.hint") + ")"
    kind = L.get("runs.input_kind." + run["kind"])
    tag = ",".join(run["modules"]) or "all"
    w.begin(f"Run `{run['sample']}` as a {kind.lower()} (modules: {', '.join(ticked) or 'all'})", slug(run["sample"], run["kind"], tag.replace("_", "-")))
    w.add(f"1. Open the project \"{PROJECT}\" (click it in the list of {w.label('nav.projects')}). In {w.label('runs.start.heading')}:")
    w.add(f"   - {w.label('runs.start.kind_label')}: choose \"{kind}\".")
    w.add(f"   - {w.label('runs.start.modules.legend')}: tick exactly: {ticks}.")
    w.add(f"   - {w.label('runs.start.path_label')}: type `{location(run)}`.")
    w.add(f"2. Click {w.label('runs.start.submit')}. A new line appears at the top of {w.label('runs.list.heading')} with that path.")
    w.add(f"3. Click {w.label('runs.item.open')} on that line. Wait until the status of the run reads \"{L.get('runs.status.completed')}\" (a run takes a few seconds; never \"{L.get('runs.status.failed')}\").")
    w.add("4. The page must show:")
    w.indent = "   "
    modules_lines(w, run)
    findings_lines(w, run)
    integrity_lines(w, run)
    sequence_lines(w, run)
    performance_lines(w, run)
    audio_lines(w, run)
    contrast_lines(w, run)
    layout_lines(w, run)
    session_lines(w, run)
    w.indent = ""
    if ai is not None:
        w.add(f"5. Scroll to {w.label('ai_report.heading').replace('{module}', L.get('modules.name.' + ai))} and click {w.label('ai_report.preview.button')}:")
        w.add(f"   - The heading \"{L.get('ai_report.preview.heading')}\" appears with an {L.get('ai_report.preview.instruction')} that is not empty. (screenshot `{w.shot}-ai-preview.png`)")
        w.add(f"   - Click {w.label('ai_report.confirm')}: the page says \"{L.get('ai_report.not_available')}\" (AI is off; nothing is sent). (screenshot `{w.shot}-ai-refused.png`)")
    w.screenshot()


def render(source=LABELS):
    L = Locale(source)
    w = Writer(L)
    plan = selected_runs()
    w.add("<!-- Generated by infra/scripts/scenario.py from samples.e2e_plan() and the English locale file of the frontend (make e2e-scenario). Do not edit: a test fails when this file is stale. -->")
    w.add("# ShipCheck, full flow through the screens (task X9)")
    w.add()
    w.add("A scenario for a tester who works as a user: it looks at the screen (screenshots and the accessibility snapshot of the Playwright MCP), clicks")
    w.add("visible labels, types into the form fields and reads the results. It never calls the API, never runs script in the page and never opens an")
    w.add("address of its own: the app is already open at `app://shipcheck`. Labels are the English texts of the screen, written in **bold**.")
    w.add()
    w.add("Before the first step: the stack is up with `make up FRONTEND=0 EXTERNAL=1 E2E_DB=1`, the samples exist (`make samples`) and the app is started")
    w.add("(`make e2e-mcp FRONTEND=0 EXTERNAL=1 E2E_DB=1`). Language: English. AI: off. The database is throwaway.")
    w.add()
    w.add("Report one line per step, `PASS` or `FAIL`, with the screenshot file name and, for a FAIL, what the screen showed and what it should have shown.")
    w.add("Screenshots are written under `infra/reports/e2e-mcp/`.")

    w.heading("A. The projects page and a new project")
    w.begin("The projects page", "projects-start")
    w.add(f"- The heading reads \"{L.get('projects.title')}\"; the status line in the header reads \"{L.get('app.health.up')}\" (wait for it, up to a minute).")
    w.add(f"- The language selector {w.label('app.language.label')} shows English.")
    w.screenshot()
    w.begin("Create a project", "project-created")
    w.add(f"- In {w.label('projects.create.heading')}, type `{PROJECT}` into {w.label('projects.create.name_label')} and click {w.label('projects.create.submit')}.")
    w.add(f"- The project page opens; its heading contains `{PROJECT}`; the form {w.label('runs.start.heading')} is there.")
    w.add(f"- Under {w.label('runs.start.modules.legend')} there are exactly {len(MODULES)} choices: {', '.join(L.get('modules.name.' + module) for module in MODULES)}.")
    w.screenshot()

    w.heading("B. Runs with each module on representative samples")
    for run in plan:
        ai = next((module for sample, kind, modules, module in AI_RUNS if (sample, kind, tuple(run['modules'])) == (run["sample"], run["kind"], modules)), None)
        run_step(w, run, ai)

    w.heading("C. Settings, language, cleanup")
    w.begin("Settings with AI off", "settings-ai-off")
    w.add(f"- Click {w.label('nav.settings')} in the header. The heading reads \"{L.get('settings.title')}\".")
    w.add(f"- The box {w.label('settings.ai.enabled')} is NOT ticked.")
    w.add(f"- Under {w.label('settings.modules.heading')} {len(MODULES) + 1} modules are listed: {', '.join(L.get('modules.name.' + module) for module in ('core',) + MODULES)}.")
    w.screenshot()
    w.begin("Language switch to Brazilian Portuguese and back", "language")
    w.add(f"- Click {w.label('nav.projects')}. In the selector {w.label('app.language.label')} choose \"Português (Brasil)\".")
    w.add(f"- The heading now reads \"{L.get('projects.title', 'pt-BR')}\" and the two links of the header read \"{L.get('nav.projects', 'pt-BR')}\" and \"{L.get('nav.settings', 'pt-BR')}\". (screenshot `{w.shot}-projects-pt-br.png`)")
    w.add(f"- Click \"{L.get('nav.settings', 'pt-BR')}\": the heading reads \"{L.get('settings.title', 'pt-BR')}\". (screenshot `{w.shot}-settings-pt-br.png`)")
    w.add(f"- On that page, in the language selector choose \"English\": the heading reads \"{L.get('settings.title')}\" again.")
    w.screenshot()
    w.begin("Delete the project", "project-deleted")
    w.add(f"- Click {w.label('nav.projects')}. On the card of `{PROJECT}` click the button \"{L.get('projects.item.delete_label').replace('{name}', PROJECT)}\".")
    w.add(f"- A dialog titled \"{L.get('projects.delete.title')}\" opens. (screenshot `{w.shot}-confirm.png`) Click {w.label('common.delete')} in it.")
    w.add(f"- `{PROJECT}` is gone from the list of projects.")
    w.screenshot()
    w.add("End of the scenario. Close nothing: leave the app as it is.")
    w.add()
    return "\n".join(w.lines), L


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--source", default=str(LABELS), help="the locale folder of the frontend, or the labels.json snapshot (default)")
    parser.add_argument("--emit-labels", action="store_true", help="print the snapshot of the keys the scenario reads (needs the locale folder)")
    parser.add_argument("--check", metavar="FILE", help="exit 0 only when FILE is what is printed")
    args = parser.parse_args(argv)
    text, locale = render(args.source)
    if args.emit_labels:
        out = json.dumps({tag: dict(sorted(table.items())) for tag, table in locale.used.items()}, indent=2, ensure_ascii=False) + "\n"
    else:
        out = text
    if args.check:
        return 0 if Path(args.check).read_bytes() == out.encode("utf-8") else 1
    sys.stdout.buffer.write(out.encode("utf-8"))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
