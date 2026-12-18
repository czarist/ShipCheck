"""Smoke of the Session Stability flow (task X18 stage 2): `make smoke-session-stability`, also part of `make smoke`.

Called by `smoke.py session-stability`, with the client, the report and the configuration of that script; standard library only.
It runs the session log samples of `make samples` (X18 stage 1, the Docker volume `samples`, mounted read-only at /samples in the
backend and in the smoke container) through the real backend, each sample once as a folder and once as a zip, limited to the module
(`moduleIds`), and checks what `docs/session-stability.md` sections 5 and 8 and `docs/api.md` 0.9.0 pin:

  - one project is created, and deleted at the end with everything it owns;
  - each run is accepted (202), reaches `completed`, has `core` completed and `session_stability` as the sample says (`skipped` for the
    names that are not candidates), the six other modules `skipped`;
  - the findings are exactly the plan of the sample (code, severity, path and every param for the complete, broken, wrapped,
    structure, wrong-type, many-logs and many-resources samples; code, problem and pointer for the hostile ones), and the `syntax`
    finding of a cut-off log sits on line 1;
  - `GET .../modules/session_stability/result` is `session_stability.summary/1` and its `document` is the one of the plan, member by
    member (the totals, the two limits in force, every log with its counts, every described resource with its limit, trend, levels,
    rates, step and the 32 slots of `series`: 8.3 and 8.4 as printed; for `session-many-resources` 12 of 16 resources described, the
    one with a finding first, and `resourcesOmitted` 4);
  - the AI is off, the preview of the report answers without a server, `POST .../ai-report` is 409 `ai.not_available` and no report
    exists afterwards (so no call was made).

The two properties of the limits (`docs/session-stability.md` 3.3) and the other limits of the module are properties of the backend that this
smoke cannot set without restarting it, so they stay with the backend tests; here `thresholds` are the defaults (5 MiB and 10 units per minute).

The paths given to the backend are the ones of its own mount (`/samples/folders/<name>`, `/samples/zips/<name>.zip`); the index
`samples.json` (the samples and `e2e`, the plan the UI test compares the page with) is read from this container's mount of the same
volume. A run that does not complete in `SMOKE_RUN_TIMEOUT_S` is a failed check, never a hang.
"""
import json
import os
import time

import smoke_bi
from smoke_bi import API, ODD_ANSWER, Flow, cleanup, finding_key, short

MODULE = "session_stability"
PREFIX = "session_stability."
SCHEMA = "session_stability.summary/1"
OTHERS = ("build_integrity", "input_sequence", "performance_budget", "audio_cues", "ui_contrast", "layout_stress")
# docs/session-stability.md 3.3: the two limits in force when nothing sets them, per minute (5 MiB of bytes, 10 units).
THRESHOLDS = {"maxGrowthBytesPerMinute": 5242880, "maxGrowthItemsPerMinute": 10}
PAGE = 200  # the largest page of the findings list


def plan_runs(index):
    """sample name -> the plan run of its folder form (the folder and the zip of a sample show the same: the plan says so)."""
    found = {}
    for run in index.get("e2e") or []:
        if run.get("modules") == [MODULE]:
            found.setdefault(run["sample"], run)
    return found


def keys_of(findings):
    return sorted(finding_key(f["code"], f["severity"], f["path"], f.get("params") or {}) for f in findings)


def all_findings(flow, run_id):
    """Every finding of a run, page by page (a run has at most a few dozen findings of the module; the loop stays right for more)."""
    items, problems, offset = [], [], 0
    while True:
        response = flow.call("GET", f"{API}/runs/{run_id}/findings?limit={PAGE}&offset={offset}")
        body = response.json() or {}
        page = body.get("items")
        if response.status != 200 or not isinstance(page, list):
            return None, [f"findings: HTTP {response.status} {response.code()}"]
        items += page
        offset += PAGE
        if not page or offset >= (body.get("total") or 0):
            break
    if body.get("total") != len(items):
        problems.append(f"findings: {len(items)} read of {body.get('total')}")
    return items, problems


def check_findings(sample, plan, items):
    """What the findings of one run must be, as a list of problems (empty when right)."""
    expected = sample.get("expected") or {}
    mine = [i for i in items if i.get("moduleId") == MODULE]
    problems = []
    others = sorted({str(i.get("moduleId")) for i in items if i.get("moduleId") not in (MODULE, "core")})
    if others:
        problems.append(f"findings of an unexpected module: {short(others)}")
    core = [i for i in items if i.get("moduleId") == "core"]
    if core:
        problems.append(f"core findings {short(sorted(str(i.get('code')) for i in core))} instead of none")
    got_codes = sorted(i.get("code") for i in mine)
    want_codes = sorted(expected.get("codes", []))
    if got_codes != want_codes:
        problems.append(f"session_stability codes {short(got_codes)} instead of {short(want_codes)}")
    if plan is not None:  # the complete findings, params and all: the plan is what the UI test compares the page with
        got = sorted(finding_key(i.get("code"), i.get("severity"), (i.get("location") or {}).get("path"), i.get("params") or {}) for i in mine)
        want = keys_of(plan["findings"])
        if got != want:
            problems.append(f"findings differ from the plan (docs/session-stability.md 8.4, 8.6): missing {short([k for k in want if k not in got])}; "
                            f"unexpected {short([k for k in got if k not in want])}")
    if "problems" in expected:
        invalid = [i for i in mine if i.get("code") == PREFIX + "log_invalid"]
        found = sorted((i.get("params") or {}).get("sessionProblem") for i in invalid)
        want = sorted(p for p in expected["problems"] if p is not None)
        if found != want:
            problems.append(f"sessionProblem {short(found)} instead of {short(want)}")
        pointers = sorted((i.get("params") or {}).get("sessionPointer") for i in invalid)
        if pointers != sorted(p for p in expected["pointers"] if p is not None):
            problems.append(f"sessionPointer {short(pointers)} instead of {short(sorted(p for p in expected['pointers'] if p is not None))}")
    if "lines" in expected and plan is not None:  # `location.line` of each finding, in the order of the plan's own findings (by path)
        by_path = {f["path"]: line for f, line in zip(plan["findings"], expected["lines"])}
        got = {(i.get("location") or {}).get("path"): (i.get("location") or {}).get("line") for i in mine}
        if got != by_path:
            problems.append(f"location.line by path {got} instead of {by_path}")
    return problems


def diff(label, got, want, problems, depth=0):
    """Compare two JSON values member by member and add the first differences, with their path, to `problems`."""
    if isinstance(want, dict) and isinstance(got, dict):
        for key in sorted(set(want) | set(got)):
            if key not in got:
                problems.append(f"{label}.{key} is missing")
            elif key not in want:
                problems.append(f"{label}.{key} is not expected")
            else:
                diff(f"{label}.{key}", got[key], want[key], problems, depth + 1)
    elif isinstance(want, list) and isinstance(got, list):
        if len(got) != len(want):
            problems.append(f"{label}: {len(got)} entries instead of {len(want)}")
        for position, (a, b) in enumerate(zip(got, want)):
            diff(f"{label}[{position}]", a, b, problems, depth + 1)
    elif got != want or type(got) is not type(want):
        problems.append(f"{label} {got!r} instead of {want!r}")


def check_result(plan, result):
    """The `session_stability.summary/1` document of one run against the plan, as a list of problems (the first 8 differences)."""
    if result.status != 200:
        return [f"result: HTTP {result.status} {result.code()}"]
    body = result.json() or {}
    problems = []
    if body.get("schema") != SCHEMA or body.get("moduleId") != MODULE:
        problems.append(f"result schema {body.get('schema')!r} for module {body.get('moduleId')!r}, not {SCHEMA}")
    document = body.get("document")
    if not isinstance(document, dict):
        return problems + ["result has no document object"]
    if plan is None or plan.get("ss") is None:
        return problems + ["the sample has no result in the plan"]
    if document.get("thresholds") != THRESHOLDS:
        problems.append(f"thresholds {document.get('thresholds')!r} instead of {THRESHOLDS!r}")
    differences = []
    diff("document", document, plan["ss"], differences)
    return problems + differences[:8] + ([f"... {len(differences) - 8} more differences"] if len(differences) > 8 else [])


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
    items, more = all_findings(flow, run_id)
    problems += more
    if items is not None:
        problems += check_findings(sample, plan, items)
        total = (run.get("summary") or {}).get("findings")
        if total != len(items):
            problems.append(f"summary.findings {total!r} but {len(items)} findings")
    result = flow.call("GET", f"{API}/runs/{run_id}/modules/{MODULE}/result")
    if module_status == "completed":
        if plan is not None:  # a hostile sample has no result in the plan: its result is only asked for
            problems += check_result(plan, result)
        elif result.status != 200:
            problems.append(f"result: HTTP {result.status} {result.code()}")
    elif result.status != 404 or result.code() != "module_run.not_found":
        problems.append(f"result of a {module_status} module: HTTP {result.status} {result.code()}, not 404 module_run.not_found")
    return run_id, problems


def session_stability_checks(config, report, client, host, sleep=time.sleep, clock=time.monotonic):
    flow = Flow(config, report, client, host, sleep, clock)
    index_path = os.path.join(config.samples_dir, "samples.json")
    try:
        with open(index_path, encoding="utf-8") as handle:
            index = json.load(handle)
        samples = [s for s in index["samples"] if s.get("module") == MODULE]
        if index.get("format") != "shipcheck.samples" or not samples:
            raise ValueError("not a sample index with Session Stability samples")
        plans = plan_runs(index)
    except (OSError, ValueError, KeyError, TypeError) as error:
        report.check("ss.samples: the session log samples are in /samples (run `make samples` first)", False, f"{index_path}: {type(error).__name__}: {error}")
        return
    report.check(f"ss.samples: {len(samples)} session log samples in the index of /samples", True)

    modules = flow.call("GET", f"{API}/modules")
    items = (modules.json() or {}).get("items") or []
    row = next((m for m in items if isinstance(m, dict) and m.get("id") == MODULE), {})
    codes = row.get("findingCodes") or []
    report.check(
        "ss.module: GET /api/v1/modules lists session_stability with its nine finding codes and aiReport true",
        modules.status == 200 and len(codes) == 9 and all(str(c).startswith(PREFIX) for c in codes) and row.get("aiReport") is True,
        f"HTTP {modules.status}, codes {codes}, aiReport {row.get('aiReport')!r}",
    )

    created = flow.call("POST", f"{API}/projects", {"name": "shipcheck-smoke-session-stability"})
    project_id = (created.json() or {}).get("id")
    if not report.check("ss.project: POST /api/v1/projects is 201 with an id", created.status == 201 and isinstance(project_id, str),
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
                report.check(f"ss.run[{sample['name']}/{kind}]: completed with the findings and the result of the sample", not problems, short(problems, 8))
                if sample["name"] == "session-broken" and kind == "folder" and not problems:
                    broken_run = run_id
        if flow.unfinished:
            report.check("ss.aborted: the samples after the run that did not finish were not run", False, f"{len(flow.unfinished)} run(s) unfinished")
        elif broken_run:
            smoke_bi.ai_checks(flow, broken_run, MODULE, "ss")
        else:
            report.check("ss.ai_preview: the AI report operations need a completed session-broken run", False, "that run did not pass")
    finally:
        cleanup(flow, project_id, "ss")
