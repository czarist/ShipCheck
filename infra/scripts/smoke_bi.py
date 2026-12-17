"""Smoke of the Build Integrity flow (task X3 stage 2): `make smoke-build-integrity`, also part of `make smoke`.

Called by `smoke.py build-integrity`, with the client, the report and the configuration of that script; standard
library only. It runs the sample builds of `make samples` (X3 stage 1, the Docker volume `samples`, mounted read-only
at /samples in the backend and in the smoke container) through the real backend, every sample once as a folder and
once as a zip, and checks what `docs/manifest.md` section 8 and `docs/api.md` 0.3.0 pin:

  - one project is created, and deleted at the end with everything it owns;
  - each run is accepted (202), reaches `completed`, has the `core` and `build_integrity` rows `completed`, and the
    findings of the run are exactly the ones the sample is meant to give (code, severity, path, params for the
    complete and the broken builds; code, severity and manifest problem for the hostile and the invalid manifests);
  - `GET .../modules/build_integrity/result` is `build_integrity.summary/1` with the state, the counts and the groups
    of section 8 (the complete build is all `ok` with 182 hashed bytes, the broken one is the 8.4 document);
  - the AI is off, the preview of the report answers without a server, `POST .../ai-report` is 409 `ai.not_available`
    and no report exists afterwards (so no call was made); the POST is never sent when the settings say AI is on.

The paths given to the backend are the ones of its own mount (`/samples/folders/<name>`, `/samples/zips/<name>.zip`);
the index `samples.json` is read from this container's mount of the same volume. A run that does not complete in
`SMOKE_RUN_TIMEOUT_S` is a failed check, never a hang.
"""
import json
import os
import time

API = "/api/v1"
SCHEMA = "build_integrity.summary/1"
MODULE = "build_integrity"
PREFIX = "build_integrity."
STATUSES = ("ok", "missing", "optional_missing", "size_mismatch", "hash_mismatch", "case_mismatch", "skipped", "unverified")
MANIFEST_NAME = "shipcheck.manifest.json"
POLL_INTERVAL_S = 0.5
# What an answer that is not the contract's shape can raise while it is read (the check then fails, it does not crash).
ODD_ANSWER = (TypeError, KeyError, ValueError, AttributeError, IndexError)
# docs/api.md "FindingCode" catalogue (build_integrity): the severity of each code for the samples (none of their
# files says `critical: true` and fails, so the flags give `high`; `unexpected_file` is always `low`).
SEVERITY = {
    "manifest_missing": "high", "manifest_ambiguous": "high", "manifest_invalid": "high", "file_missing": "high",
    "file_size_mismatch": "high", "file_hash_mismatch": "high", "file_case_mismatch": "high", "broken_reference": "high",
    "unexpected_file": "low",
}
# The state of the manifest that each family of codes means (docs/manifest.md 5.2).
STATE_OF = {"manifest_missing": "missing", "manifest_ambiguous": "ambiguous", "manifest_invalid": "invalid"}
# docs/manifest.md 8.4: the expected and the actual SHA-256 of lit.shader (the broken build).
SHADER_SHA = ("67d572fff8688ccf444dcbd8fc94a657265cbcab7b2c35bf892a424783013822",
                   "2459ed657d35665a521b7ef924704a3fa03c46fb6b960f33a804a382f511ac09")


def zeros(**counts):
    return {name: counts.get(name, 0) for name in STATUSES}


# docs/manifest.md 8.4, the result document of the broken build.
BROKEN_STATUSES = zeros(ok=2, missing=1, optional_missing=1, size_mismatch=1, hash_mismatch=1, case_mismatch=1)
BROKEN_GROUPS = [
    ("audio", 2, zeros(missing=1, case_mismatch=1)),
    ("data", 2, zeros(ok=1, optional_missing=1)),
    ("executable", 1, zeros(ok=1)),
    ("graphics", 1, zeros(size_mismatch=1)),
    ("shaders", 1, zeros(hash_mismatch=1)),
]
COMPLETE_STATUSES = zeros(ok=7)


def canonical(params):
    return json.dumps(params, sort_keys=True, separators=(",", ":"))


def finding_key(code, severity, path, params):
    return (code, severity, path or "", canonical(params))


def broken_findings(prefix=""):
    p = prefix
    return [
        finding_key("build_integrity.file_case_mismatch", "high", f"{p}Starfall_Data/audio/sfx_jump.ogg",
                    {"fileGroup": "audio", "foundPath": f"{p}Starfall_Data/audio/Sfx_Jump.ogg"}),
        finding_key("build_integrity.file_missing", "high", f"{p}Starfall_Data/audio/theme.ogg", {"fileGroup": "audio"}),
        finding_key("build_integrity.broken_reference", "high", f"{p}Starfall_Data/level0", {"referenceTarget": f"{p}Starfall_Data/audio/sfx_jump.ogg"}),
        finding_key("build_integrity.broken_reference", "high", f"{p}Starfall_Data/level0", {"referenceTarget": f"{p}Starfall_Data/audio/theme.ogg"}),
        finding_key("build_integrity.file_hash_mismatch", "high", f"{p}Starfall_Data/shaders/lit.shader",
                    {"actualSha256": SHADER_SHA[1], "expectedSha256": SHADER_SHA[0], "fileGroup": "shaders"}),
        finding_key("build_integrity.file_size_mismatch", "high", f"{p}Starfall_Data/textures/hero.png",
                    {"actualBytes": 9, "expectedBytes": 19, "fileGroup": "graphics"}),
        finding_key("build_integrity.unexpected_file", "low", f"{p}Thumbs.db", {}),
    ]


def short(items, limit=4):
    shown = [str(item) for item in items[:limit]]
    return "; ".join(shown) + (f"; ... {len(items) - limit} more" if len(items) > limit else "")


class Flow:
    def __init__(self, config, report, client, host, sleep, clock):
        self.config, self.report, self.client, self.host, self.sleep, self.clock = config, report, client, host, sleep, clock
        self.unfinished = []  # runs that did not end in time: cancelled or waited for before the project is deleted

    def call(self, method, path, body=None):
        headers = dict(self.config.bearer())
        data = None
        if body is not None:
            data = json.dumps(body).encode("utf-8")
            headers["Content-Type"] = "application/json"
        return self.client.request(method, path, host=self.host, headers=headers, body=data)

    def wait_for(self, run_id):
        """GET the run until it is `completed` or `failed`; the last answer, or None on the timeout."""
        deadline = self.clock() + self.config.run_timeout
        last = None
        while True:
            last = self.call("GET", f"{API}/runs/{run_id}")
            body = last.json() or {}
            if last.status == 200 and body.get("status") in ("completed", "failed"):
                return last
            if self.clock() >= deadline:
                self.unfinished.append(run_id)
                return None
            self.sleep(POLL_INTERVAL_S)

    def findings(self, run_id):
        response = self.call("GET", f"{API}/runs/{run_id}/findings?limit=200")
        body = response.json() or {}
        items = body.get("items")
        if response.status != 200 or not isinstance(items, list):
            return None, [f"findings: HTTP {response.status} {response.code()}"]
        problems = []
        if body.get("total") != len(items):
            problems.append(f"findings: {len(items)} on the page of {body.get('total')} (more than one page)")
        return items, problems


def finding_tuples(items, module_id):
    out = []
    for item in items:
        if item.get("moduleId") == module_id:
            out.append(finding_key(item.get("code"), item.get("severity"), (item.get("location") or {}).get("path"), item.get("params") or {}))
    return sorted(out)


def check_findings(sample, items):
    """What the findings of one run must be, as a list of problems (empty when right)."""
    expected = sample.get("expected") or {}
    name = sample["name"]
    problems = []
    bi = [i for i in items if i.get("moduleId") == MODULE]
    others = [i for i in items if i.get("moduleId") not in (MODULE, "core")]
    if others:
        problems.append(f"findings of an unexpected module: {short(sorted({str(i.get('moduleId')) for i in others}))}")
    # What the core says is in the index (a symlink is skipped, rule 7; a 1000-character folder cannot be written, rule 13), else nothing.
    core_expected = sorted(finding_key(c["code"], c["severity"], c["path"], c["params"]) for c in expected.get("core", []))
    core_found = finding_tuples(items, "core")
    if core_found != core_expected:
        problems.append(f"core findings {short(core_found)} instead of {short(core_expected)}")
    if name in ("starfall-broken", "starfall-wrapped"):
        want = sorted(broken_findings(expected.get("prefix", "")))
        got = finding_tuples(items, MODULE)
        if got != want:
            missing = [k for k in want if k not in got]
            extra = [k for k in got if k not in want]
            problems.append(f"build_integrity findings differ from docs/manifest.md 8.4: missing {short(missing)}; unexpected {short(extra)}")
        return problems
    codes = sorted(i.get("code") for i in bi)
    if codes != sorted(expected.get("codes", [])):
        problems.append(f"build_integrity codes {short(codes)} instead of {short(sorted(expected.get('codes', [])))}")
    wrong = [f"{i.get('code')} is {i.get('severity')}" for i in bi if SEVERITY.get((i.get("code") or "")[len(PREFIX):]) != i.get("severity")]
    if wrong:
        problems.append(f"severity: {short(wrong)}")
    if "pointers" in expected:
        pointers = sorted((i.get("params") or {}).get("manifestPointer") for i in bi if i.get("code") == PREFIX + "manifest_invalid")
        if pointers != sorted(expected["pointers"]):
            problems.append(f"manifestPointer {short(pointers)} instead of {short(sorted(expected['pointers']))}")
    if "problems" in expected:
        found = sorted((i.get("params") or {}).get("manifestProblem") for i in bi if i.get("code") == PREFIX + "manifest_invalid")
        if found != sorted(expected["problems"]):
            problems.append(f"manifestProblem {short(found)} instead of {short(sorted(expected['problems']))}")
    if "line" in expected:
        lines = [(i.get("location") or {}).get("line") for i in bi]
        if lines != [expected["line"]]:
            problems.append(f"location.line {lines} instead of [{expected['line']}]")
    if "candidatesTotal" in expected:
        params = (bi[0].get("params") or {}) if bi else {}
        candidates = params.get("candidates")
        if params.get("candidatesTotal") != expected["candidatesTotal"] or not isinstance(candidates, list) or not 0 < len(candidates) <= 100:
            problems.append("manifest_ambiguous does not carry candidatesTotal 200 and 1 to 100 candidates")
    return problems


def check_result(sample, result):
    """The `build_integrity.summary/1` document of one run, as a list of problems."""
    expected = sample.get("expected") or {}
    name = sample["name"]
    problems = []
    body = result.json() or {}
    if result.status != 200:
        return [f"result: HTTP {result.status} {result.code()}"]
    if body.get("schema") != SCHEMA or body.get("moduleId") != MODULE:
        problems.append(f"result schema {body.get('schema')!r} for module {body.get('moduleId')!r}, not {SCHEMA}")
    document = body.get("document")
    if not isinstance(document, dict):
        return problems + ["result has no document object"]
    codes = expected.get("codes", [])
    state = expected.get("manifestState") or next((STATE_OF[c[len(PREFIX):]] for c in codes if c[len(PREFIX):] in STATE_OF), "ok")
    if document.get("manifestState") != state:
        problems.append(f"manifestState {document.get('manifestState')!r} instead of {state!r}")
    statuses = document.get("statuses")
    if not isinstance(statuses, dict) or sorted(statuses) != sorted(STATUSES):
        return problems + [f"statuses has the members {short(sorted(statuses) if isinstance(statuses, dict) else [statuses])}"]
    manifest_path = (document.get("manifest") or {}).get("path") if isinstance(document.get("manifest"), dict) else None
    if state in ("ok", "invalid") and manifest_path != expected.get("prefix", "") + MANIFEST_NAME:
        problems.append(f"manifest.path {manifest_path!r} instead of {expected.get('prefix', '') + MANIFEST_NAME!r}")
    if state != "ok":
        manifest = document.get("manifest")
        if state == "invalid":
            if not isinstance(manifest, dict) or manifest.get("formatVersion") is not None or manifest.get("build") is not None:
                problems.append("an invalid manifest must have formatVersion and build null")
        elif manifest is not None:
            problems.append("manifest must be null")
        for member in ("expected", "unexpected", "brokenReferences", "hashedBytes"):
            if document.get(member) != 0:
                problems.append(f"{member} {document.get(member)!r} instead of 0")
        if statuses != zeros() or document.get("groups") != []:
            problems.append("statuses must all be 0 and groups [] when the manifest is not ok")
        return problems
    if name == "starfall-complete":
        for member, value in (("expected", 7), ("unexpected", 0), ("brokenReferences", 0), ("hashedBytes", 182), ("unexpectedChecked", True)):
            if document.get(member) != value:
                problems.append(f"{member} {document.get(member)!r} instead of {value!r}")
        if statuses != COMPLETE_STATUSES:
            problems.append(f"statuses {statuses} instead of seven ok")
    elif name in ("starfall-broken", "starfall-wrapped"):
        for member, value in (("expected", 7), ("unexpected", 1), ("brokenReferences", 2), ("hashedBytes", 119), ("unexpectedChecked", True)):
            if document.get(member) != value:
                problems.append(f"{member} {document.get(member)!r} instead of {value!r}")
        if statuses != BROKEN_STATUSES:
            problems.append(f"statuses {statuses} instead of the document of docs/manifest.md 8.4")
        groups = [(g.get("id"), g.get("expected"), g.get("statuses")) for g in document.get("groups") or [] if isinstance(g, dict)]
        if groups != BROKEN_GROUPS:
            problems.append("groups differ from docs/manifest.md 8.4")
        build = (document.get("manifest") or {}).get("build") or {}
        if build != {"name": "Starfall", "version": "0.3.1", "platform": "windows-x64"}:
            problems.append(f"manifest.build {build}")
    if sum(statuses.values()) != document.get("expected"):
        problems.append("the eight statuses do not add up to expected")
    return problems


def run_sample(flow, project_id, sample, kind, path):
    """One run: create, wait, then rows, findings and result. Returns the run id (or None) and the problems."""
    created = flow.call("POST", f"{API}/projects/{project_id}/runs", {"input": {"kind": kind, "path": path}})
    body = created.json() or {}
    run_id = body.get("id")
    if created.status != 202 or not isinstance(run_id, str):
        return None, [f"POST run: HTTP {created.status} {created.code()} for {path}"]
    final = flow.wait_for(run_id)
    if final is None:
        return run_id, [f"the run did not finish within {flow.config.run_timeout:.0f} s"]
    run = final.json() or {}
    problems = []
    if run.get("status") != "completed":
        return run_id, [f"the run ended {run.get('status')!r}"]
    rows = {m.get("moduleId"): m for m in run.get("modules") or [] if isinstance(m, dict)}
    # An input with nothing readable has core.input_empty and the module is skipped (docs/manifest.md 2.1): no result then.
    module_status = (sample.get("expected") or {}).get("moduleStatus", "completed")
    for module_id, want in (("core", "completed"), (MODULE, module_status)):
        if (rows.get(module_id) or {}).get("status") != want:
            problems.append(f"module {module_id} is {(rows.get(module_id) or {}).get('status')!r}, not {want}")
    if (rows.get(MODULE) or {}).get("hasResult") is not (module_status == "completed"):
        problems.append(f"the row of build_integrity has hasResult {(rows.get(MODULE) or {}).get('hasResult')!r}")
    items, more = flow.findings(run_id)
    problems += more
    if items is not None:
        problems += check_findings(sample, items)
        total = (run.get("summary") or {}).get("findings")
        if total != len(items):
            problems.append(f"summary.findings {total!r} but {len(items)} findings")
    result = flow.call("GET", f"{API}/runs/{run_id}/modules/{MODULE}/result")
    if module_status == "completed":
        problems += check_result(sample, result)
    elif result.status != 404 or result.code() != "module_run.not_found":
        problems.append(f"result of a {module_status} module: HTTP {result.status} {result.code()}, not 404 module_run.not_found")
    return run_id, problems


def ai_checks(flow, run_id, module=MODULE, tag="bi"):
    """AI off: the preview needs no server, the report cannot be requested and none exists afterwards."""
    report = flow.report
    settings = (flow.call("GET", f"{API}/settings").json() or {}).get("ai")
    off = isinstance(settings, dict) and settings.get("enabled") is False
    report.check(f"{tag}.ai_off: GET /api/v1/settings says ai.enabled false (the smoke never calls an AI server)", off, f"ai {settings!r}")
    base = f"{API}/runs/{run_id}/modules/{module}/ai-report"
    preview = flow.call("GET", f"{base}/preview")
    body = preview.json() or {}
    members = ("runId", "moduleId", "instructionId", "instruction", "systemMessage", "language", "facts", "truncated")
    wrong = [m for m in members if m not in body]
    if preview.status != 200:
        wrong.append(f"HTTP {preview.status} {preview.code()}")
    report.check(
        f"{tag}.ai_preview: GET .../ai-report/preview is 200 with the request it would send, whatever the AI settings (docs/api.md, no server is contacted)",
        not wrong, f"missing {wrong}",
    )
    before = flow.call("GET", base)
    report.check(f"{tag}.ai_report_none: GET .../ai-report before any request is 404 ai_report.not_found",
                 before.status == 404 and before.code() == "ai_report.not_found", f"HTTP {before.status} {before.code()}")
    if not off:
        report.check(f"{tag}.ai_report_refused: POST .../ai-report skipped because the AI is not off", False, "AI is enabled, no request is made")
        return
    refused = flow.call("POST", base)
    report.check(f"{tag}.ai_report_refused: POST .../ai-report is 409 ai.not_available while the AI is off",
                 refused.status == 409 and refused.code() == "ai.not_available", f"HTTP {refused.status} {refused.code()}")
    after = flow.call("GET", base)
    report.check(f"{tag}.ai_no_call: no report exists after the refused POST (404 ai_report.not_found), so no AI call was made",
                 after.status == 404 and after.code() == "ai_report.not_found", f"HTTP {after.status} {after.code()}")


def cleanup(flow, project_id, tag="bi"):
    """Delete the project with everything it owns. A run that did not end is cancelled first (a queued one is deleted
    without error); one that is running answers 409 run.in_progress, so the project's own 409 is retried until it ends,
    for at most the run timeout. A project that cannot be removed is said so, with its id."""
    for run_id in flow.unfinished:
        flow.call("DELETE", f"{API}/runs/{run_id}")
    deadline = flow.clock() + flow.config.run_timeout
    while True:
        deleted = flow.call("DELETE", f"{API}/projects/{project_id}")
        if deleted.status != 409 or deleted.code() != "run.in_progress" or flow.clock() >= deadline:
            break
        flow.sleep(POLL_INTERVAL_S)
        for run_id in flow.unfinished:
            flow.call("DELETE", f"{API}/runs/{run_id}")
    flow.report.check(f"{tag}.cleanup: DELETE of the smoke project is 204 (its runs and findings go with it)", deleted.status == 204,
                      f"HTTP {deleted.status} {deleted.code()}; the project {project_id} is left in the backend")


def build_integrity_checks(config, report, client, host, sleep=time.sleep, clock=time.monotonic):
    flow = Flow(config, report, client, host, sleep, clock)
    index_path = os.path.join(config.samples_dir, "samples.json")
    try:
        with open(index_path, encoding="utf-8") as handle:
            index = json.load(handle)
        samples = index["samples"]
        if index.get("format") != "shipcheck.samples" or not samples:
            raise ValueError("not a sample index")
    except (OSError, ValueError, KeyError, TypeError) as error:
        report.check("bi.samples: the sample builds are in /samples (run `make samples` first)", False, f"{index_path}: {type(error).__name__}: {error}")
        return
    report.check(f"bi.samples: {len(samples)} sample builds in the index of /samples", True)

    modules = flow.call("GET", f"{API}/modules")
    items = (modules.json() or {}).get("items") or []
    row = next((m for m in items if isinstance(m, dict) and m.get("id") == MODULE), {})
    codes = row.get("findingCodes") or []
    report.check(
        "bi.module: GET /api/v1/modules lists build_integrity with its thirteen finding codes",
        modules.status == 200 and len(codes) == 13 and all(str(c).startswith(PREFIX) for c in codes),
        f"HTTP {modules.status}, codes {codes}",
    )
    unknown = flow.call("GET", f"{API}/runs/00000000-0000-7000-8000-000000000000/modules/{MODULE}/result")
    report.check("bi.result_unknown_run: the result of an unknown run is 404 run.not_found",
                 unknown.status == 404 and unknown.code() == "run.not_found", f"HTTP {unknown.status} {unknown.code()}")

    created = flow.call("POST", f"{API}/projects", {"name": "shipcheck-smoke-build-integrity"})
    project_id = (created.json() or {}).get("id")
    if not report.check("bi.project: POST /api/v1/projects is 201 with an id", created.status == 201 and isinstance(project_id, str),
                        f"HTTP {created.status} {created.code()}"):
        return
    try:
        broken_run = None
        for sample in samples:
            if sample.get("module", MODULE) != MODULE:  # the recordings of Input Sequence (X8) belong to `make e2e`
                continue
            for kind in ("folder", "zip"):
                relative = sample.get(kind)
                if not relative or flow.unfinished:  # a run that does not end stops the flow: the next ones would wait behind it
                    continue
                try:
                    run_id, problems = run_sample(flow, project_id, sample, kind, f"{config.backend_samples}/{relative}")
                except ODD_ANSWER as error:
                    run_id, problems = None, [f"unexpected answer: {type(error).__name__}: {error}"]
                report.check(f"bi.run[{sample['name']}/{kind}]: completed with the findings and the result of the sample", not problems, short(problems))
                if sample["name"] == "starfall-broken" and kind == "folder" and not problems:
                    broken_run = run_id
        if flow.unfinished:
            report.check("bi.aborted: the samples after the run that did not finish were not run", False, f"{len(flow.unfinished)} run(s) unfinished")
        elif broken_run:
            ai_checks(flow, broken_run)
        else:
            report.check("bi.ai_preview: the AI report operations need a completed starfall-broken run", False, "that run did not pass")
    finally:
        cleanup(flow, project_id)
