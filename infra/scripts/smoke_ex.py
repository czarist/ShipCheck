"""Round trip of the Godot exporter fixtures (tasks X20 and X26): `make smoke-exporters`.

Called by `smoke.py exporters`, with the client, the report and the configuration of that script; standard library only.
`make smoke-exporters` has written the fixture of `make -C exporters fixture` into the volume `samples` as /samples/exporters/
(`exporter_fixture.py import`: one folder per module id, `build_integrity-tampered/` and `expectations.json`). Here every run of
that plan goes through the real backend, as a folder, limited to the module (`moduleIds`), and is compared with the fixture's own
expectations (`exporters/README.md`, "How X20 consumes the fixture"; `docs/exporters.md` 6.1, "Round trip"):

  - the run is accepted (202), reaches `completed`, has `core` and the module `completed` (with a result) and the six other
    modules `skipped`; there is no core finding and no `*_invalid` or `*_not_analyzed` finding of the module;
  - the findings are the expected ones as a multiset of code, severity, path and the params the expectations list (a param that
    is not listed is not checked; an unlisted finding or a missing one is a mismatch, each reported on its own line);
  - the result document (`<module>.summary/1`) holds the values the expectations list: a member of the expectations is a member
    of the document, `name` and `profile` are looked up in the capture, session, log, recording or export object, `trends` is the
    trend of each resource by id, `found`, `analyzed` and `recordings` of the Input Sequence are `sequencesTotal`,
    `sequencesAnalyzed` and `sequences`; UI Contrast and Layout Stress give the facts of their file (`file`, and `rules` against
    `byRule`) instead of a result, worked out from the counts of the export entry.

X29: and on the MonoGame fixture, /samples/exporters-monogame/ (`smoke.py exporters-monogame`, checks `exm.*`, its own project): written inside a real
MonoGame 3.8.6.1 game from scripted sessions, it feeds five modules (`notFed` names UI Contrast and Layout Stress, which wait for the marks API of E53),
so its plan has 6 runs; its expectations are `confirmed` (this run matched every one) and a difference is reported exactly.

X28: and on the Ren'Py fixture, /samples/exporters-renpy/ (`smoke.py exporters-renpy`, checks `exr.*`, its own project): written by the plugin in the
real Ren'Py 8.6.2 engine, it feeds five modules (`notFed` names the other two, EX-43), so its plan has 6 runs; the contrast and layout expectations are
`derived` and this run confirms them against the backend or reports the exact difference.

X30: and on the FNA fixture, /samples/exporters-fna/ (`smoke.py exporters-fna`, checks `exf.*`, its own project): the MonoGame fixture game written
inside a real FNA 26.12 game. The same five modules and 6 runs; FNA counts no draw calls, so its performance expectations have no `draw_calls_over`.
Its expectations are `confirmed` (this run matched every one) and a difference is reported exactly.

X27: and on the SCRIPTED Unreal fixture, /samples/exporters-unreal/ (`smoke.py exporters-unreal`, checks `exu.*`, its own project): a scripted
session through the engine-free core, never Unreal itself; its contrast and layout expectations are hand-derived (`basis` `derived`).

X26: the same checks run on the fixture of the Godot 3.x exporter, which `make smoke-exporters` writes into /samples/exporters-godot3/
(`smoke.py exporters-godot3`, check names `ex3.*` instead of `ex.*`, its own project); a mismatch there is a difference between the
backend and the hand-derived expectations of `exporters/godot3/fixture-project/expectations.json`, reported with its exact lines.

Expectations with `basis` `derived` are the exporter lane's own working-out, not yet backend-confirmed: a mismatch there is reported
with the exact difference and the basis, and nothing here changes an expectation. The project the runs belong to is deleted at the
end. A run that does not complete in `SMOKE_RUN_TIMEOUT_S` is a failed check, never a hang. The AI is never touched.
"""
import json
import os
import time

import exporter_fixture
import smoke_bi
from smoke_bi import API, ODD_ANSWER, Flow, cleanup, short

MODULES = exporter_fixture.MODULES
# X26: the two fixtures, each in its own folder of the samples volume (see `exporter_fixture.DEST_NAMES`), with the prefix of its
# check names and the name of its project. The expectations and the comparison are the same for both.
# X27: the third tree is the SCRIPTED Unreal fixture (a scripted session through the engine-free core, not Unreal: `unreal 5.9 scripted`),
# so its check texts say "scripted" (the fourth member).
TREES = {"godot": ("exporters", "ex", "shipcheck-smoke-exporters", "the fixture"),
         "godot3": ("exporters-godot3", "ex3", "shipcheck-smoke-exporters-godot3", "the fixture"),
         "unreal": ("exporters-unreal", "exu", "shipcheck-smoke-exporters-unreal", "the scripted fixture"),
         "renpy": ("exporters-renpy", "exr", "shipcheck-smoke-exporters-renpy", "the Ren'Py fixture"),
         "monogame": ("exporters-monogame", "exm", "shipcheck-smoke-exporters-monogame", "the MonoGame fixture"),
         "fna": ("exporters-fna", "exf", "shipcheck-smoke-exporters-fna", "the FNA fixture")}
PAGE = 200
# The objects that carry the labels of an entry of the result (docs/*: `capture`, `session`, `log`, `recording`, `export`).
LABEL_OBJECTS = ("capture", "session", "log", "recording", "export")
# module id -> (the list of the document, the member of the expectations that holds it, the members renamed for the expectations)
RESULT_LIST = {
    "performance_budget": ("captures", "captures"), "session_stability": ("logs", "logs"), "input_sequence": ("sequences", "recordings"),
    "audio_cues": ("logs", "logs"), "ui_contrast": ("exports", None), "layout_stress": ("exports", None),
}
RENAMED = {"input_sequence": {"found": "sequencesTotal", "analyzed": "sequencesAnalyzed"}}
BAD_CODE_ENDINGS = ("_invalid", "_not_analyzed")


# --- the comparison (pure functions, tested without a backend) -------------------------------------------------------

def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"))


def same(got, want):
    """JSON equality that never calls 1 and True, or 1 and 1.0, the same."""
    if isinstance(want, (dict, list)):
        return canonical(got) == canonical(want)
    return type(got) is type(want) and got == want


def describe(code, severity, path, params):
    shown = canonical(params) if params else "{}"
    return f"{code} [{severity}] {path or '(no path)'} {shown}"


def finding_matches(expected, actual):
    """An expected finding (`code`, `severity`, `path`, optional `params`) against a finding of the API."""
    if expected.get("code") != actual.get("code") or expected.get("severity") != actual.get("severity"):
        return False
    if expected.get("path") != (actual.get("location") or {}).get("path"):
        return False
    params = actual.get("params") or {}
    return all(name in params and same(params[name], value) for name, value in (expected.get("params") or {}).items())


def match_findings(expected, actual):
    """The multiset comparison: (the expected findings no actual one answers, the actual findings no expected one claims).

    A maximum matching (augmenting paths), so an expectation that lists few params never takes the finding another one needs."""
    candidates = [[j for j, a in enumerate(actual) if finding_matches(e, a)] for e in expected]
    owner = {}  # actual index -> expected index

    def place(i, seen):
        for j in candidates[i]:
            if j in seen:
                continue
            seen.add(j)
            if j not in owner or place(owner[j], seen):
                owner[j] = i
                return True
        return False

    for i in range(len(expected)):
        place(i, set())
    claimed = set(owner.values())
    missing = [expected[i] for i in range(len(expected)) if i not in claimed]
    unexpected = [actual[j] for j in range(len(actual)) if j not in owner]
    return missing, unexpected


def finding_problems(expected, actual):
    missing, unexpected = match_findings(expected, actual)
    lines = [f"missing: {describe(e.get('code'), e.get('severity'), e.get('path'), e.get('params'))}" for e in missing]
    lines += [f"unexpected: {describe(a.get('code'), a.get('severity'), (a.get('location') or {}).get('path'), a.get('params'))}" for a in unexpected]
    return lines


def entry_view(item, module_id):
    """An entry of the document's list in the words of the expectations: the labels of its capture, session, log, recording or
    export object (`name`, `profile`) at its own level and, for Session Stability, `trends` by resource id."""
    view = dict(item)
    for label in LABEL_OBJECTS:
        if isinstance(item.get(label), dict):
            for key, value in item[label].items():
                view.setdefault(key, value)
    if module_id == "session_stability":
        view["trends"] = {r.get("id"): r.get("trend") for r in item.get("resources") or [] if isinstance(r, dict)}
    return view


def result_view(module_id, document):
    """The result document in the words of the expectations (see the module docstring)."""
    view = dict(document)
    for wanted, actual in RENAMED.get(module_id, {}).items():
        view[wanted] = document.get(actual)
    member = RESULT_LIST.get(module_id)
    if member:
        entries = [entry_view(i, module_id) for i in document.get(member[0]) or [] if isinstance(i, dict)]
        view[member[1] or member[0]] = entries
    return view


def file_facts(module_id, document):
    """The facts of the file an export entry states (`file`, and `rules` for Layout Stress), or None when the document has no entry."""
    entries = [e for e in document.get("exports") or [] if isinstance(e, dict)]
    if len(entries) != 1:
        return None
    e = entries[0]
    if module_id == "ui_contrast":
        parts = [e.get("textElements"), e.get("componentElements"), e.get("exemptElements")]
        return {"file": {"screens": e.get("screens"), "elements": sum(p for p in parts if isinstance(p, int)) if all(isinstance(p, int) for p in parts) else None,
                         "exempt": e.get("exemptElements")}}
    if module_id == "layout_stress":
        return {"file": {"layouts": e.get("layoutsTotal"), "elements": e.get("elementsTotal")}, "rules": e.get("byRule")}
    return None


def subset_problems(got, want, label, problems):
    """Every member the expectation names must be in the document with the same value; lists of objects are paired by `id`,
    else by `path`, else by position, and must have the same length."""
    if isinstance(want, dict):
        if not isinstance(got, dict):
            problems.append(f"{label} is {canonical(got)}, not an object")
            return
        for key, value in want.items():
            if key not in got:
                problems.append(f"{label}.{key} is missing (expected {canonical(value)})")
            else:
                subset_problems(got[key], value, f"{label}.{key}", problems)
    elif isinstance(want, list):
        if not isinstance(got, list):
            problems.append(f"{label} is {canonical(got)}, not a list")
            return
        if want and all(isinstance(w, dict) for w in want):
            for index, item in enumerate(want):
                for ident in ("id", "path"):
                    if ident in item:
                        found = [g for g in got if isinstance(g, dict) and g.get(ident) == item[ident]]
                        if not found:
                            problems.append(f"{label}: no entry with {ident} {item[ident]!r}")
                        else:
                            subset_problems(found[0], item, f"{label}[{ident}={item[ident]}]", problems)
                        break
                else:
                    if index >= len(got):
                        problems.append(f"{label}[{index}] is missing")
                    else:
                        subset_problems(got[index], item, f"{label}[{index}]", problems)
        elif not same(got, want):
            problems.append(f"{label} is {canonical(got)} instead of {canonical(want)}")
    elif not same(got, want):
        problems.append(f"{label} is {canonical(got)} instead of {canonical(want)}")


def result_problems(run, module_id, document):
    """The result document against what the plan run expects (`result`, `file`, `rules`), as a list of problems.
    A module whose expectations lack what it must state fails: nothing may pass for nothing."""
    problems = [f"the expectations have no {key} for {module_id}" for key in exporter_fixture.REQUIRED.get(module_id, ()) if run.get(key) is None]
    if module_id == "build_integrity" and run.get("result") is None:
        problems.append("the expectations have no result for build_integrity")
    view = result_view(module_id, document)
    if run.get("result") is not None:
        subset_problems(view, run["result"], "result", problems)
    facts = file_facts(module_id, document) if (run.get("file") is not None or run.get("rules") is not None) else None
    for member in ("file", "rules"):
        if run.get(member) is not None:
            if facts is None or facts.get(member) is None:
                problems.append(f"{member}: the document has no single export entry to read it from")
            else:
                subset_problems(facts[member], run[member], member, problems)
    return problems


# --- the flow ------------------------------------------------------------------------------------------------------------

def all_findings(flow, run_id):
    items, offset = [], 0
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
    return items, ([] if body.get("total") == len(items) else [f"findings: {len(items)} read of {body.get('total')}"])


def run_problems(flow, project_id, run, path):
    """One run of the plan: create, wait, then rows, findings and result. Returns the problems (empty when right)."""
    module_id = run["module"]
    created = flow.call("POST", f"{API}/projects/{project_id}/runs", {"input": {"kind": "folder", "path": path}, "moduleIds": [module_id]})
    body = created.json() or {}
    run_id = body.get("id")
    if created.status != 202 or not isinstance(run_id, str):
        return [f"POST run: HTTP {created.status} {created.code()} for {path}"]
    final = flow.wait_for(run_id)
    if final is None:
        return [f"the run did not finish within {flow.config.run_timeout:.0f} s"]
    state = final.json() or {}
    if state.get("status") != "completed":
        return [f"the run ended {state.get('status')!r}"]
    problems = []
    rows = {m.get("moduleId"): m for m in state.get("modules") or [] if isinstance(m, dict)}
    for wanted_id in ("core", *MODULES):
        want = "completed" if wanted_id in ("core", module_id) else "skipped"
        got = (rows.get(wanted_id) or {}).get("status")
        if got != want:
            problems.append(f"module {wanted_id} is {got!r}, not {want}")
    if (rows.get(module_id) or {}).get("hasResult") is not True:
        problems.append(f"the row of {module_id} has hasResult {(rows.get(module_id) or {}).get('hasResult')!r}")
    items, more = all_findings(flow, run_id)
    problems += more
    if items is not None:
        bad = [f"{i.get('moduleId')}:{i.get('code')}" for i in items
               if i.get("moduleId") == "core" or str(i.get("code", "")).endswith(BAD_CODE_ENDINGS)]
        if bad:
            problems.append(f"core, invalid or not analyzed findings: {short(sorted(bad), 6)}")
        mine = [i for i in items if i.get("moduleId") == module_id]
        problems += finding_problems(run["findings"], mine)
        stray = sorted({str(i.get("moduleId")) for i in items if i.get("moduleId") not in (module_id, "core")})
        if stray:
            problems.append(f"findings of another module: {short(stray)}")
    result = flow.call("GET", f"{API}/runs/{run_id}/modules/{module_id}/result")
    document = (result.json() or {}).get("document")
    if result.status != 200:
        problems.append(f"result: HTTP {result.status} {result.code()}")
    elif (result.json() or {}).get("schema") != f"{module_id}.summary/1":
        problems.append(f"result schema {(result.json() or {}).get('schema')!r}, not {module_id}.summary/1")
    elif not isinstance(document, dict):
        problems.append("result has no document object")
    else:
        problems += result_problems(run, module_id, document)
    return problems


def exporters_checks(config, report, client, host, sleep=time.sleep, clock=time.monotonic, tree="godot"):
    """`tree` is a key of TREES: the Godot 4 fixture (`/samples/exporters`, checks `ex.*`) the Godot 3 one (`/samples/exporters-godot3`, `ex3.*`) the scripted Unreal one (`/samples/exporters-unreal`, `exu.*`), the Ren'Py one (`/samples/exporters-renpy`, `exr.*`) the MonoGame one (`/samples/exporters-monogame`, `exm.*`) or the FNA one (`/samples/exporters-fna`, `exf.*`)."""
    name, prefix, project, what = TREES[tree]
    flow = Flow(config, report, client, host, sleep, clock)
    folder = os.path.join(config.samples_dir, name)
    try:
        expectations = exporter_fixture.load_expectations(os.path.join(folder, exporter_fixture.EXPECTATIONS), name)
        runs = exporter_fixture.plan_runs(expectations)
        missing = [r["folder"] for r in runs if not os.path.isdir(os.path.join(folder, r["folder"]))]
        if len(runs) != exporter_fixture.expected_runs(expectations):
            raise ValueError(f"{len(runs)} runs in the plan, not {exporter_fixture.expected_runs(expectations)}")
        if missing or not runs:
            raise ValueError(f"no folder for {missing}")
    except (exporter_fixture.Refused, OSError, ValueError, KeyError, TypeError) as error:
        report.check(f"{prefix}.fixture: the exporter {what.replace('the ', '')} is in /samples/{name} (run `make smoke-exporters`, which imports it)", False,
                     f"{folder}: {type(error).__name__}: {error}")
        return
    report.check(f"{prefix}.fixture: {len(runs)} runs in {what} of /samples/{name}, {len(expectations['modules'])} modules", True)
    created = flow.call("POST", f"{API}/projects", {"name": project})
    project_id = (created.json() or {}).get("id")
    if not report.check(f"{prefix}.project: POST /api/v1/projects is 201 with an id", created.status == 201 and isinstance(project_id, str),
                        f"HTTP {created.status} {created.code()}"):
        return
    try:
        for run in runs:
            if flow.unfinished:  # a run that does not end stops the flow: the next ones would wait behind it
                continue
            try:
                problems = run_problems(flow, project_id, run, f"{config.backend_samples}/{name}/{run['folder']}")
            except ODD_ANSWER as error:
                problems = [f"unexpected answer: {type(error).__name__}: {error}"]
            basis = f" (basis {run['basis']}" + (", not yet backend-confirmed" if run["basis"] == "derived" else "") + ")"
            report.check(f"{prefix}.run[{run['name']}]: the findings and the result of {what}{basis}", not problems,
                         f"{len(problems)} mismatch(es)")
            if problems:
                for line in problems:
                    report.note(f"       - {line}")
        if flow.unfinished:
            report.check(f"{prefix}.aborted: the runs after the one that did not finish were not made", False, f"{len(flow.unfinished)} run(s) unfinished")
    finally:
        cleanup(flow, project_id, prefix)
