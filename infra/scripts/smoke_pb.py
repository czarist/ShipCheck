"""Smoke of the Performance Budget flow (task X14 stage 2): `make smoke-performance-budget`, also part of `make smoke`.

Called by `smoke.py performance-budget`, with the client, the report and the configuration of that script; standard library only.
It runs the capture samples of `make samples` (X14 stage 1, the Docker volume `samples`, mounted read-only at /samples in the
backend and in the smoke container) through the real backend, each sample once as a folder and once as a zip, limited to the module
(`moduleIds`), and checks what `docs/performance-budget.md` section 8 and `docs/api.md` 0.5.0 pin:

  - one project is created, and deleted at the end with everything it owns;
  - each run is accepted (202), reaches `completed`, has `core` completed and `performance_budget` as the sample says (`skipped`
    for the names that are not candidates), the two other modules `skipped`;
  - the findings are exactly the plan of the sample (code, severity, path and every param for the complete, broken, wrapped,
    structure and many-captures samples; code, problem and pointer for the hostile ones), and the `syntax` finding of a cut-off
    capture sits on line 1;
  - `GET .../modules/performance_budget/result` is `performance_budget.summary/1` with the totals, the four thresholds in force,
    each capture (state, frames, markers, duration, scenes in the order of the document) and, for the two generated sessions, the
    numbers of 8.3 and 8.4 per scene (percentiles, stretch under the budget, spikes, draw calls, memory growth, gap);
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

MODULE = "performance_budget"
PREFIX = "performance_budget."
SCHEMA = "performance_budget.summary/1"
OTHERS = ("build_integrity", "input_sequence", "audio_cues", "ui_contrast", "layout_stress", "session_stability")
# docs/performance-budget.md 3.3: the budget of every scene that sets none of its own (the one of the generated sessions).
THRESHOLDS = {"minFps": 30, "sustainMs": 1000, "spikeMs": 100, "maxSpikes": 0}
# 8.3 and 8.4 (and 5.2): the numbers of the scenes of the two generated sessions that the page draws from, by scene id.
FT = {"p50": 20000, "p95": 20000, "p99": 20000, "max": 20000}
BOSS_BROKEN_FT = {"p50": 20000, "p95": 40000, "p99": 40000, "max": 40000}
SCENES = {
    "complete": {
        "menu": {"frames": 250, "frameTimeUs": FT, "lowFps": None, "spikes": {"frames": 0, "worstMs": None}, "gaps": None},
        "forest": {"frames": 2000, "frameTimeUs": FT, "lowFps": None, "spikes": {"frames": 0, "worstMs": None}, "gaps": None},
        "boss_arena": {"frames": 1000, "frameTimeUs": FT, "lowFps": None, "spikes": {"frames": 0, "worstMs": None}, "gaps": None,
                       "drawCalls": {"p50": 1800, "p95": 1800, "peak": 1800}},
    },
    "broken": {
        "menu": {"frames": 250, "frameTimeUs": FT, "lowFps": None, "spikes": {"frames": 0, "worstMs": None}, "gaps": None},
        "forest": {"frames": 2000, "spikes": {"frames": 2, "worstMs": 150}, "gaps": None, "lowFps": None,
                   "memory": {"peakBytes": 732954624, "startBytes": 633339904, "endBytes": 727711744, "growthBytesPerMinute": 157286400}},
        "boss_arena": {"frames": 1000, "frameTimeUs": BOSS_BROKEN_FT, "durationMs": 23000, "spikes": {"frames": 0, "worstMs": None},
                       "gaps": {"count": 1, "longestMs": 1000},
                       "lowFps": {"runs": 1, "longestMs": 6320, "lowestFps": 25, "firstFrameIndex": 2652, "startMs": 53340},
                       "drawCalls": {"p50": 1800, "p95": 3400, "peak": 3400}},
    },
}
SESSION_OF = {"perf-complete": "complete", "perf-broken": "broken", "perf-wrapped": "broken"}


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
    pb = [i for i in items if i.get("moduleId") == MODULE]
    problems = []
    others = sorted({str(i.get("moduleId")) for i in items if i.get("moduleId") not in (MODULE, "core")})
    if others:
        problems.append(f"findings of an unexpected module: {short(others)}")
    core = [i for i in items if i.get("moduleId") == "core"]
    if core:
        problems.append(f"core findings {short(sorted(str(i.get('code')) for i in core))} instead of none")
    got_codes = sorted(i.get("code") for i in pb)
    want_codes = sorted(expected.get("codes", []))
    if got_codes != want_codes:
        problems.append(f"performance_budget codes {short(got_codes)} instead of {short(want_codes)}")
    if plan is not None:  # the complete findings, params and all: the plan is what the UI test compares the page with
        got = sorted(finding_key(i.get("code"), i.get("severity"), (i.get("location") or {}).get("path"), i.get("params") or {}) for i in pb)
        want = keys_of(plan["findings"])
        if got != want:
            problems.append(f"findings differ from the plan (docs/performance-budget.md 8.4, 8.6): missing {short([k for k in want if k not in got])}; "
                            f"unexpected {short([k for k in got if k not in want])}")
    if "problems" in expected:
        invalid = [i for i in pb if i.get("code") == PREFIX + "capture_invalid"]
        found = sorted((i.get("params") or {}).get("captureProblem") for i in invalid)
        want = sorted(p for p in expected["problems"] if p is not None)
        if found != want:
            problems.append(f"captureProblem {short(found)} instead of {short(want)}")
        pointers = sorted((i.get("params") or {}).get("capturePointer") for i in invalid)
        if pointers != sorted(p for p in expected["pointers"] if p is not None):
            problems.append(f"capturePointer {short(pointers)} instead of {short(sorted(p for p in expected['pointers'] if p is not None))}")
    if "lines" in expected and plan is not None:  # `location.line` of each finding, in the order of the plan's own findings (by path)
        by_path = {f["path"]: line for f, line in zip(plan["findings"], expected["lines"])}
        got = {(i.get("location") or {}).get("path"): (i.get("location") or {}).get("line") for i in pb}
        if got != by_path:
            problems.append(f"location.line by path {got} instead of {by_path}")
    return problems


def check_scene(name, scene, want):
    """One scene of a generated session against 8.3 and 8.4, as problems."""
    problems = []
    if scene.get("frames") != want["frames"]:
        problems.append(f"{name}: frames {scene.get('frames')!r} instead of {want['frames']}")
    for member in ("frameTimeUs", "spikes", "gaps", "drawCalls", "durationMs"):
        if member in want and scene.get(member) != want[member]:
            problems.append(f"{name}: {member} {scene.get(member)!r} instead of {want[member]!r}")
    if "memory" in want:
        memory = scene.get("memory") or {}
        if {k: memory.get(k) for k in want["memory"]} != want["memory"]:
            problems.append(f"{name}: memory {memory!r} instead of {want['memory']!r}")
    low = scene.get("lowFps")
    if want["lowFps"] is None:
        if low is not None:
            problems.append(f"{name}: lowFps {low!r} instead of null")
    elif not isinstance(low, dict) or {k: low.get(k) for k in want["lowFps"]} != want["lowFps"] or not low.get("spans"):
        problems.append(f"{name}: lowFps {low!r} instead of {want['lowFps']!r} with spans")
    strip = scene.get("strip")
    if not isinstance(strip, dict) or len(strip.get("avgUs") or []) != 16 or len(strip.get("maxUs") or []) != 16:
        problems.append(f"{name}: strip has not two lists of 16")
    return problems


def check_result(sample, plan, result):
    """The `performance_budget.summary/1` document of one run, as a list of problems."""
    if result.status != 200:
        return [f"result: HTTP {result.status} {result.code()}"]
    body = result.json() or {}
    problems = []
    if body.get("schema") != SCHEMA or body.get("moduleId") != MODULE:
        problems.append(f"result schema {body.get('schema')!r} for module {body.get('moduleId')!r}, not {SCHEMA}")
    document = body.get("document")
    if not isinstance(document, dict):
        return problems + ["result has no document object"]
    if plan is None or plan.get("pb") is None:
        return problems + ["the sample has no result in the plan"]
    want = plan["pb"]
    for member, key in (("capturesTotal", "capturesTotal"), ("capturesAnalyzed", "capturesAnalyzed")):
        if document.get(member) != want[key]:
            problems.append(f"{member} {document.get(member)!r} instead of {want[key]!r}")
    if document.get("thresholds") != THRESHOLDS:
        problems.append(f"thresholds {document.get('thresholds')!r} instead of {THRESHOLDS!r}")
    captures = document.get("captures")
    if not isinstance(captures, list) or len(captures) != len(want["captures"]):
        return problems + [f"captures: {len(captures) if isinstance(captures, list) else captures!r} instead of {len(want['captures'])}"]
    session = SESSION_OF.get(sample["name"])
    for position, (got, expected) in enumerate(zip(captures, want["captures"])):
        label = f"captures[{position}]"
        for member, key in (("path", "path"), ("state", "state"), ("frames", "frames"), ("markers", "markers"), ("durationMs", "durationMs")):
            if got.get(member) != expected[key]:
                problems.append(f"{label}.{member} {got.get(member)!r} instead of {expected[key]!r}")
        if expected["state"] == "ok" and (got.get("capture") or {}).get("name") != expected["name"]:
            problems.append(f"{label}.capture.name {(got.get('capture') or {}).get('name')!r} instead of {expected['name']!r}")
        scenes = got.get("scenes")
        ids = [s.get("id") for s in scenes] if isinstance(scenes, list) else scenes
        if ids != expected["scenes"]:
            problems.append(f"{label}: scenes {ids!r} instead of {expected['scenes']!r}")
        elif session is not None and expected["scenes"]:
            for scene in scenes:
                problems += check_scene(f"{label}.{scene['id']}", scene, SCENES[session][scene["id"]])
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


def performance_budget_checks(config, report, client, host, sleep=time.sleep, clock=time.monotonic):
    flow = Flow(config, report, client, host, sleep, clock)
    index_path = os.path.join(config.samples_dir, "samples.json")
    try:
        with open(index_path, encoding="utf-8") as handle:
            index = json.load(handle)
        samples = [s for s in index["samples"] if s.get("module") == MODULE]
        if index.get("format") != "shipcheck.samples" or not samples:
            raise ValueError("not a sample index with Performance Budget samples")
        plans = plan_runs(index)
    except (OSError, ValueError, KeyError, TypeError) as error:
        report.check("pb.samples: the capture samples are in /samples (run `make samples` first)", False, f"{index_path}: {type(error).__name__}: {error}")
        return
    report.check(f"pb.samples: {len(samples)} capture samples in the index of /samples", True)

    modules = flow.call("GET", f"{API}/modules")
    items = (modules.json() or {}).get("items") or []
    row = next((m for m in items if isinstance(m, dict) and m.get("id") == MODULE), {})
    codes = row.get("findingCodes") or []
    report.check(
        "pb.module: GET /api/v1/modules lists performance_budget with its eleven finding codes and aiReport true",
        modules.status == 200 and len(codes) == 11 and all(str(c).startswith(PREFIX) for c in codes) and row.get("aiReport") is True,
        f"HTTP {modules.status}, codes {codes}, aiReport {row.get('aiReport')!r}",
    )

    created = flow.call("POST", f"{API}/projects", {"name": "shipcheck-smoke-performance-budget"})
    project_id = (created.json() or {}).get("id")
    if not report.check("pb.project: POST /api/v1/projects is 201 with an id", created.status == 201 and isinstance(project_id, str),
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
                report.check(f"pb.run[{sample['name']}/{kind}]: completed with the findings and the result of the sample", not problems, short(problems))
                if sample["name"] == "perf-broken" and kind == "folder" and not problems:
                    broken_run = run_id
        if flow.unfinished:
            report.check("pb.aborted: the samples after the run that did not finish were not run", False, f"{len(flow.unfinished)} run(s) unfinished")
        elif broken_run:
            smoke_bi.ai_checks(flow, broken_run, MODULE, "pb")
        else:
            report.check("pb.ai_preview: the AI report operations need a completed perf-broken run", False, "that run did not pass")
    finally:
        cleanup(flow, project_id, "pb")
