"""Smoke of the Audio Cues flow (task X15 stage 2): `make smoke-audio-cues`, also part of `make smoke`.

Called by `smoke.py audio-cues`, with the client, the report and the configuration of that script; standard library only.
It runs the log samples of `make samples` (X15 stage 1, the Docker volume `samples`, mounted read-only at /samples in the
backend and in the smoke container) through the real backend, each sample once as a folder and once as a zip, limited to the module
(`moduleIds`), and checks what `docs/audio-cues.md` section 8 and `docs/api.md` 0.6.0 pin:

  - one project is created, and deleted at the end with everything it owns;
  - each run is accepted (202), reaches `completed`, has `core` completed and `audio_cues` as the sample says (`skipped` for the
    names that are not candidates), the three other modules `skipped`;
  - the findings are exactly the plan of the sample (code, severity, path and every param for the complete, broken, wrapped,
    structure and many-logs samples; code, problem and pointer for the hostile ones), and the `syntax` finding of a cut-off log
    sits on line 1;
  - `GET .../modules/audio_cues/result` is `audio_cues.summary/1` with the totals, the two properties in force, each log (state,
    name, the counts, the duration, the 16-slot timeline) and each essential cue in the order of the document with its window, its
    classes (covered, direction lost, missed) and its first uncovered times; for the two generated sessions the timeline is the
    one of 8.3 and 8.4, and in every log the timeline adds up to the events and to the uncovered occurrences of its cues;
  - the AI is off, the preview of the report answers without a server, `POST .../ai-report` is 409 `ai.not_available` and no report
    exists afterwards (so no call was made).

The paths given to the backend are the ones of its own mount (`/samples/folders/<name>`, `/samples/zips/<name>.zip`); the index
`samples.json` (the samples and `e2e`, the plan the UI test compares the page with) is read from this container's mount of the same
volume. A run that does not complete in `SMOKE_RUN_TIMEOUT_S` is a failed check, never a hang.
"""
import json
import os
import time

import smoke_bi
from smoke_bi import API, ODD_ANSWER, Flow, cleanup, finding_key, short

MODULE = "audio_cues"
PREFIX = "audio_cues."
SCHEMA = "audio_cues.summary/1"
OTHERS = ("build_integrity", "input_sequence", "performance_budget", "ui_contrast", "layout_stress", "session_stability")
# docs/audio-cues.md 3.3: the two properties in force when nothing sets them.
THRESHOLDS = {"windowMs": 200, "maxUncoveredPermille": 0}
# 8.3 and 8.4: the timeline of the two generated sessions (16 slices: the sounds, and the uncovered occurrences).
TIMELINES = {
    "complete": {"audio": [1, 0, 1, 0, 1, 2, 0, 1, 1, 1, 1, 1, 0, 1, 1, 1], "uncovered": [0] * 16},
    "broken": {"audio": [1, 0, 1, 1, 2, 1, 2, 0, 2, 2, 0, 2, 1, 2, 1, 2], "uncovered": [0, 0, 0, 1, 0, 1, 1, 0, 1, 1, 0, 2, 1, 0, 0, 2]},
}
SESSION_OF = {"audio-complete": "complete", "audio-broken": "broken", "audio-wrapped": "broken"}
CUE_MEMBERS = ("id", "directional", "windowMs", "alternatives", "occurrences", "covered", "directionLost", "missed", "uncoveredMs")
LOG_MEMBERS = (("declaredCues", "declaredCues"), ("declaredVisuals", "declaredVisuals"), ("audioEvents", "audioEvents"),
               ("visualEvents", "visualEvents"), ("flavorOccurrences", "flavorOccurrences"), ("durationMs", "durationMs"))


def plan_runs(index):
    """sample name -> the plan run of its folder form (the folder and the zip of a sample show the same: the plan says so)."""
    found = {}
    for run in index.get("e2e") or []:
        if run.get("modules") == [MODULE]:
            found.setdefault(run["sample"], run)
    return found


def keys_of(findings):
    return sorted(finding_key(f["code"], f["severity"], f["path"], f.get("params") or {}) for f in findings)


def check_findings(sample, plan, items):
    """What the findings of one run must be, as a list of problems (empty when right)."""
    expected = sample.get("expected") or {}
    ac = [i for i in items if i.get("moduleId") == MODULE]
    problems = []
    others = sorted({str(i.get("moduleId")) for i in items if i.get("moduleId") not in (MODULE, "core")})
    if others:
        problems.append(f"findings of an unexpected module: {short(others)}")
    core = [i for i in items if i.get("moduleId") == "core"]
    if core:
        problems.append(f"core findings {short(sorted(str(i.get('code')) for i in core))} instead of none")
    got_codes = sorted(i.get("code") for i in ac)
    want_codes = sorted(expected.get("codes", []))
    if got_codes != want_codes:
        problems.append(f"audio_cues codes {short(got_codes)} instead of {short(want_codes)}")
    if plan is not None:  # the complete findings, params and all: the plan is what the UI test compares the page with
        got = sorted(finding_key(i.get("code"), i.get("severity"), (i.get("location") or {}).get("path"), i.get("params") or {}) for i in ac)
        want = keys_of(plan["findings"])
        if got != want:
            problems.append(f"findings differ from the plan (docs/audio-cues.md 8.4, 8.6): missing {short([k for k in want if k not in got])}; "
                            f"unexpected {short([k for k in got if k not in want])}")
    if "problems" in expected:
        invalid = [i for i in ac if i.get("code") == PREFIX + "log_invalid"]
        found = sorted((i.get("params") or {}).get("logProblem") for i in invalid)
        want = sorted(p for p in expected["problems"] if p is not None)
        if found != want:
            problems.append(f"logProblem {short(found)} instead of {short(want)}")
        pointers = sorted((i.get("params") or {}).get("logPointer") for i in invalid)
        if pointers != sorted(p for p in expected["pointers"] if p is not None):
            problems.append(f"logPointer {short(pointers)} instead of {short(sorted(p for p in expected['pointers'] if p is not None))}")
    if "lines" in expected and plan is not None:  # `location.line` of each finding, in the order of the plan's own findings (by path)
        by_path = {f["path"]: line for f, line in zip(plan["findings"], expected["lines"])}
        got = {(i.get("location") or {}).get("path"): (i.get("location") or {}).get("line") for i in ac}
        if got != by_path:
            problems.append(f"location.line by path {got} instead of {by_path}")
    return problems


def check_log(label, got, want, session):
    """One entry of `logs` against the plan (and, for a generated session, against the timeline of 8.3 or 8.4), as problems."""
    problems = []
    for member in ("path", "state"):
        if got.get(member) != want[member]:
            problems.append(f"{label}.{member} {got.get(member)!r} instead of {want[member]!r}")
    for member, key in LOG_MEMBERS:
        if got.get(member) != want[key]:
            problems.append(f"{label}.{member} {got.get(member)!r} instead of {want[key]!r}")
    if got.get("cuesOmitted") != 0:
        problems.append(f"{label}.cuesOmitted {got.get('cuesOmitted')!r} instead of 0")
    cues = got.get("cues")
    if not isinstance(cues, list) or len(cues) != len(want["cues"]):
        return problems + [f"{label}.cues: {[c.get('id') for c in cues] if isinstance(cues, list) else cues!r} instead of {[c['id'] for c in want['cues']]!r}"]
    for position, (cue, expected) in enumerate(zip(cues, want["cues"])):
        for member in CUE_MEMBERS:
            if cue.get(member) != expected[member]:
                problems.append(f"{label}.cues[{position}] ({expected['id']}).{member} {cue.get(member)!r} instead of {expected[member]!r}")
    timeline = got.get("timeline")
    if want["state"] != "ok":
        if timeline is not None or (want["state"] == "invalid" and got.get("log") is not None):
            problems.append(f"{label}: a {want['state']} log has timeline {timeline!r} and log {got.get('log')!r}")
        return problems
    if (got.get("log") or {}).get("name") != want["name"]:
        problems.append(f"{label}.log.name {(got.get('log') or {}).get('name')!r} instead of {want['name']!r}")
    if not isinstance(timeline, dict) or any(not isinstance(timeline.get(k), list) or len(timeline[k]) != 16 for k in ("audio", "uncovered")):
        return problems + [f"{label}.timeline {timeline!r} has not two lists of 16"]
    if session is not None and timeline != TIMELINES[session]:
        problems.append(f"{label}.timeline {timeline!r} instead of {TIMELINES[session]!r}")
    if sum(timeline["audio"]) != want["audioEvents"]:
        problems.append(f"{label}.timeline.audio adds up to {sum(timeline['audio'])}, not {want['audioEvents']} events")
    uncovered = sum(c["missed"] + c["directionLost"] for c in want["cues"])
    if sum(timeline["uncovered"]) != uncovered:
        problems.append(f"{label}.timeline.uncovered adds up to {sum(timeline['uncovered'])}, not {uncovered} uncovered occurrences")
    return problems


def check_result(sample, plan, result):
    """The `audio_cues.summary/1` document of one run, as a list of problems."""
    if result.status != 200:
        return [f"result: HTTP {result.status} {result.code()}"]
    body = result.json() or {}
    problems = []
    if body.get("schema") != SCHEMA or body.get("moduleId") != MODULE:
        problems.append(f"result schema {body.get('schema')!r} for module {body.get('moduleId')!r}, not {SCHEMA}")
    document = body.get("document")
    if not isinstance(document, dict):
        return problems + ["result has no document object"]
    if plan is None or plan.get("ac") is None:
        return problems + ["the sample has no result in the plan"]
    want = plan["ac"]
    for member in ("logsTotal", "logsAnalyzed"):
        if document.get(member) != want[member]:
            problems.append(f"{member} {document.get(member)!r} instead of {want[member]!r}")
    if document.get("thresholds") != THRESHOLDS:
        problems.append(f"thresholds {document.get('thresholds')!r} instead of {THRESHOLDS!r}")
    logs = document.get("logs")
    if not isinstance(logs, list) or len(logs) != len(want["logs"]):
        return problems + [f"logs: {len(logs) if isinstance(logs, list) else logs!r} instead of {len(want['logs'])}"]
    session = SESSION_OF.get(sample["name"])
    for position, (got, expected) in enumerate(zip(logs, want["logs"])):
        problems += check_log(f"logs[{position}]", got, expected, session)
    return problems


def run_sample(flow, project_id, sample, plan, kind, path):
    """One run: create, wait, then rows, findings and result. Returns the run id (or None) and the problems."""
    created = flow.call("POST", f"{API}/projects/{project_id}/runs", {"input": {"kind": kind, "path": path}, "moduleIds": [MODULE]})
    body = created.json() or {}
    run_id = body.get("id")
    if created.status != 202 or not isinstance(run_id, str):
        return None, [f"POST run: HTTP {created.status} {created.code()} for {path}"]
    final = flow.wait_for(run_id)
    if final is None:
        return run_id, [f"the run did not finish within {flow.config.run_timeout:.0f} s"]
    run = final.json() or {}
    if run.get("status") != "completed":
        return run_id, [f"the run ended {run.get('status')!r}"]
    problems = []
    rows = {m.get("moduleId"): m for m in run.get("modules") or [] if isinstance(m, dict)}
    module_status = (sample.get("expected") or {}).get("moduleStatus", "completed")
    for module_id, want in (("core", "completed"), (MODULE, module_status), *[(other, "skipped") for other in OTHERS]):
        if (rows.get(module_id) or {}).get("status") != want:
            problems.append(f"module {module_id} is {(rows.get(module_id) or {}).get('status')!r}, not {want}")
    if (rows.get(MODULE) or {}).get("hasResult") is not (module_status == "completed"):
        problems.append(f"the row of {MODULE} has hasResult {(rows.get(MODULE) or {}).get('hasResult')!r}")
    items, more = flow.findings(run_id)
    problems += more
    if items is not None:
        problems += check_findings(sample, plan, items)
        total = (run.get("summary") or {}).get("findings")
        if total != len(items):
            problems.append(f"summary.findings {total!r} but {len(items)} findings")
    result = flow.call("GET", f"{API}/runs/{run_id}/modules/{MODULE}/result")
    if module_status == "completed":
        if plan is not None:  # a hostile sample has no result in the plan: its result is only asked for
            problems += check_result(sample, plan, result)
        elif result.status != 200:
            problems.append(f"result: HTTP {result.status} {result.code()}")
    elif result.status != 404 or result.code() != "module_run.not_found":
        problems.append(f"result of a {module_status} module: HTTP {result.status} {result.code()}, not 404 module_run.not_found")
    return run_id, problems


def audio_cues_checks(config, report, client, host, sleep=time.sleep, clock=time.monotonic):
    flow = Flow(config, report, client, host, sleep, clock)
    index_path = os.path.join(config.samples_dir, "samples.json")
    try:
        with open(index_path, encoding="utf-8") as handle:
            index = json.load(handle)
        samples = [s for s in index["samples"] if s.get("module") == MODULE]
        if index.get("format") != "shipcheck.samples" or not samples:
            raise ValueError("not a sample index with Audio Cues samples")
        plans = plan_runs(index)
    except (OSError, ValueError, KeyError, TypeError) as error:
        report.check("ac.samples: the log samples are in /samples (run `make samples` first)", False, f"{index_path}: {type(error).__name__}: {error}")
        return
    report.check(f"ac.samples: {len(samples)} log samples in the index of /samples", True)

    modules = flow.call("GET", f"{API}/modules")
    items = (modules.json() or {}).get("items") or []
    row = next((m for m in items if isinstance(m, dict) and m.get("id") == MODULE), {})
    codes = row.get("findingCodes") or []
    report.check(
        "ac.module: GET /api/v1/modules lists audio_cues with its eight finding codes and aiReport true",
        modules.status == 200 and len(codes) == 8 and all(str(c).startswith(PREFIX) for c in codes) and row.get("aiReport") is True,
        f"HTTP {modules.status}, codes {codes}, aiReport {row.get('aiReport')!r}",
    )

    created = flow.call("POST", f"{API}/projects", {"name": "shipcheck-smoke-audio-cues"})
    project_id = (created.json() or {}).get("id")
    if not report.check("ac.project: POST /api/v1/projects is 201 with an id", created.status == 201 and isinstance(project_id, str),
                        f"HTTP {created.status} {created.code()}"):
        return
    try:
        broken_run = None
        for sample in samples:
            for kind in ("folder", "zip"):
                relative = sample.get(kind)
                if not relative or flow.unfinished:  # a run that does not end stops the flow: the next ones would wait behind it
                    continue
                plan = plans.get(sample["name"])
                try:
                    run_id, problems = run_sample(flow, project_id, sample, plan, kind, f"{config.backend_samples}/{relative}")
                except ODD_ANSWER as error:
                    run_id, problems = None, [f"unexpected answer: {type(error).__name__}: {error}"]
                report.check(f"ac.run[{sample['name']}/{kind}]: completed with the findings and the result of the sample", not problems, short(problems))
                if sample["name"] == "audio-broken" and kind == "folder" and not problems:
                    broken_run = run_id
        if flow.unfinished:
            report.check("ac.aborted: the samples after the run that did not finish were not run", False, f"{len(flow.unfinished)} run(s) unfinished")
        elif broken_run:
            smoke_bi.ai_checks(flow, broken_run, MODULE, "ac")
        else:
            report.check("ac.ai_preview: the AI report operations need a completed audio-broken run", False, "that run did not pass")
    finally:
        cleanup(flow, project_id, "ac")
