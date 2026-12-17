"""Tests of infra/scripts/smoke_bi.py (task X3 stage 2): the Build Integrity flow of `make smoke`.

The flow is only worth something if it can fail. It runs here against an in-process fake of the backend contract
(docs/api.md 0.3.0: projects, runs, findings, the module result, the AI report operations), whose answers for each
sample come from the index that `samples.py` writes (the `expected` of each sample) and from the pinned documents of
docs/manifest.md 8.3 and 8.4, once without faults (everything passes) and once per injected fault (the matching check
fails, the exit status is 1, the token is never printed). Nothing needs Docker; loopback only. Run with `make test-infra`.
"""
import io
import json
import re
import sys
import tempfile
import unittest
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import samples  # noqa: E402
import smoke  # noqa: E402
import smoke_bi  # noqa: E402
from test_smoke import Server, TOKEN, failed_names  # noqa: E402

API = "/api/v1"
INDEX = samples.index_of(samples.build_samples(), {})
BY_PATH = {}
for entry in INDEX["samples"]:
    for kind in ("folder", "zip"):
        if entry[kind]:
            BY_PATH[f"/samples/{entry[kind]}"] = (entry, kind)
RUN_ID_PATTERN = re.compile(r"^/api/v1/runs/(r[0-9]+)(/.*)?$")


def state_of(entry):
    expected = entry["expected"]
    codes = expected["codes"]
    return expected.get("manifestState") or next((smoke_bi.STATE_OF[c[len(smoke_bi.PREFIX):]] for c in codes if c[len(smoke_bi.PREFIX):] in smoke_bi.STATE_OF), "ok")


def items_of(entry, run_id, faults):
    expected, name = entry["expected"], entry["name"]
    keys = []
    if name in ("starfall-broken", "starfall-wrapped"):
        keys = [(code, severity, path, json.loads(params)) for code, severity, path, params in smoke_bi.broken_findings(expected.get("prefix", ""))]
        if "missing_finding" in faults and name == "starfall-broken":
            keys = keys[1:]
        if "wrong_severity" in faults and name == "starfall-broken":
            keys[0] = (keys[0][0], "low", keys[0][2], keys[0][3])
        if "changed_hash" in faults and name == "starfall-wrapped":
            keys[4][3]["actualSha256"] = "0" * 64
    else:
        problems = list(expected.get("problems", []))
        pointers = list(expected.get("pointers", []))
        for code in expected["codes"]:
            params = {}
            if code.endswith("manifest_invalid"):
                params = {"manifestProblem": problems.pop(0) if problems else "syntax", "manifestPointer": pointers.pop(0) if pointers else ""}
            elif code.endswith("manifest_ambiguous"):
                params = {"candidates": ["wrapper-000/shipcheck.manifest.json"], "candidatesTotal": expected["candidatesTotal"]}
            path = None if code.endswith(("manifest_missing", "manifest_ambiguous")) else smoke_bi.MANIFEST_NAME
            keys.append((code, smoke_bi.SEVERITY[code[len(smoke_bi.PREFIX):]], path, params))
        if "wrong_problem" in faults and name == "starfall-invalid-manifest":
            keys[0][3]["manifestProblem"] = "syntax"
        if "wrong_pointer" in faults and name == "starfall-invalid-manifest":
            keys[1][3]["manifestPointer"] = "/files/9/path"
    items = [("build_integrity",) + key for key in keys]
    if "symlink_not_skipped" not in faults:
        items += [("core", c["code"], c["severity"], c["path"], c["params"]) for c in expected.get("core", [])]
    if name == "starfall-complete" and "extra_core_finding" in faults:
        items.append(("core", "core.input_empty", "medium", None, {}))
    return [{"id": f"f{n}", "runId": run_id, "moduleId": module, "code": code, "severity": severity, "params": params,
             "location": {"path": path, "line": expected.get("line") if module == "build_integrity" else None}, "evidence": {"excerpt": None}}
            for n, (module, code, severity, path, params) in enumerate(items)]


def document_of(entry, faults):
    name, state = entry["name"], state_of(entry)
    if state != "ok":
        manifest = None if state in ("missing", "ambiguous") else {"path": smoke_bi.MANIFEST_NAME, "formatVersion": None, "build": None}
        if manifest and "wrong_manifest_path" in faults:
            manifest["path"] = "other.json"
        return {"manifestState": state, "manifest": manifest, "expected": 0, "statuses": smoke_bi.zeros(), "unexpectedChecked": False,
                "unexpected": 0, "brokenReferences": 0, "hashedBytes": 0, "groups": []}
    manifest = {"path": entry["expected"].get("prefix", "") + smoke_bi.MANIFEST_NAME, "formatVersion": 1, "build": {"name": "Starfall", "version": "0.3.1", "platform": "windows-x64"}}
    if name == "starfall-complete":
        return {"manifestState": "ok", "manifest": manifest, "expected": 7, "statuses": dict(smoke_bi.COMPLETE_STATUSES), "unexpectedChecked": True,
                "unexpected": 0, "brokenReferences": 0, "hashedBytes": 0 if "unhashed" in faults else 182, "groups": []}
    return {"manifestState": "ok", "manifest": manifest, "expected": 7, "statuses": dict(smoke_bi.BROKEN_STATUSES), "unexpectedChecked": True,
            "unexpected": 1, "brokenReferences": 2, "hashedBytes": 119,
            "groups": [{"id": i, "expected": e, "statuses": dict(s)} for i, e, s in smoke_bi.BROKEN_GROUPS]}


def fake_backend(faults=frozenset(), calls=None):
    runs, projects, deleted_runs, busy_once = {}, set(), set(), [True]
    calls = calls if calls is not None else []

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"

        def log_message(self, *args):
            pass

        def send(self, status, body=None):
            payload = b"" if body is None else json.dumps(body).encode()
            self.send_response(status)
            self.send_header("Cache-Control", "no-cache" if "cache" in faults and self.path.endswith("/modules") else "no-store")
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def error(self, status, code):
            return self.send(status, {"code": code, "params": {}})

        def body(self):
            size = int(self.headers.get("Content-Length") or 0)
            raw = self.rfile.read(size) if size else b""
            return json.loads(raw) if raw else None

        def route(self, method):
            path = urllib.parse.urlsplit(self.path).path
            calls.append(f"{method} {path}")
            if self.headers.get("Authorization") != f"Bearer {TOKEN}":
                return self.error(401, "auth.token_missing")
            body = self.body()
            if (method, path) == ("GET", f"{API}/health"):
                return self.send(200, {"status": "up"})
            if (method, path) == ("GET", f"{API}/settings"):
                return self.send(200, {"language": "en", "ai": {"enabled": "ai_on" in faults, "baseUrl": None, "model": None, "apiKeyConfigured": False}})
            if (method, path) == ("GET", f"{API}/modules"):
                codes = [f"build_integrity.c{n}" for n in range(13 if "few_codes" not in faults else 12)]
                if "odd_modules" in faults:
                    return self.send(200, {"items": 5})
                return self.send(200, {"items": [{"id": "core", "version": "1", "state": "available", "aiReport": False, "findingCodes": []},
                                                 {"id": "build_integrity", "version": "0.1.0", "state": "available", "aiReport": True, "findingCodes": codes}]})
            if (method, path) == ("POST", f"{API}/projects"):
                projects.add("p1")
                return self.send(201, {"id": "p1", "name": (body or {}).get("name")})
            if (method, path) == ("DELETE", f"{API}/projects/p1"):
                if "project_not_deleted" in faults:
                    return self.error(500, "internal.error")
                if "delete_once_busy" in faults and busy_once.pop():  # the 409 of a project whose run is still `running`
                    busy_once.append(False)
                    return self.error(409, "run.in_progress")
                if "run_stuck" in faults or ("run_queued" in faults and set(runs) - deleted_runs):
                    return self.error(409, "run.in_progress")
                return self.send(204)
            if (method, path) == ("POST", f"{API}/projects/p1/runs"):
                if "run_refused" in faults:
                    return self.error(422, "input.not_found")
                found = BY_PATH.get(((body or {}).get("input") or {}).get("path"))
                if not found or found[1] != body["input"].get("kind"):
                    return self.error(422, "input.not_found")
                run_id = f"r{len(runs) + 1}"
                runs[run_id] = found[0]
                return self.send(202, {"id": run_id, "status": "queued"})
            if path.startswith(f"{API}/runs/0000"):
                return self.error(404, "run.not_found")
            match = RUN_ID_PATTERN.match(path)
            if not match or match.group(1) not in runs:
                return self.error(404, "resource.not_found")
            run_id, rest, entry = match.group(1), match.group(2) or "", runs[match.group(1)]
            if method == "DELETE" and rest == "":
                if "run_stuck" in faults:
                    return self.error(409, "run.in_progress")  # a running run is not cancelled, only a queued one
                deleted_runs.add(run_id)
                return self.send(204)
            if method == "GET" and rest == "":
                if "run_queued" in faults:
                    return self.send(200, {"id": run_id, "status": "queued", "modules": []})
                if "run_stuck" in faults:
                    return self.send(200, {"id": run_id, "status": "running", "modules": []})
                if "run_failed" in faults:
                    return self.send(200, {"id": run_id, "status": "failed", "modules": []})
                skipped = entry["expected"].get("moduleStatus") == "skipped" and "skipped_completed" not in faults
                rows = [{"moduleId": "core", "status": "completed", "findings": 0, "hasResult": False},
                        {"moduleId": "build_integrity", "status": "skipped" if skipped else "running" if "module_running" in faults else "completed", "findings": 0,
                         "hasResult": not skipped and "no_result_row" not in faults}]
                count = len(items_of(entry, run_id, faults)) + (1 if "wrong_summary" in faults else 0)
                return self.send(200, {"id": run_id, "status": "completed", "modules": rows, "summary": {"findings": count}})
            if method == "GET" and rest == "/findings":
                items = items_of(entry, run_id, faults)
                if "odd_findings" in faults:
                    items = [1, "x"]
                return self.send(200, {"items": items, "total": len(items) + (1 if "paged" in faults else 0), "limit": 200, "offset": 0})
            if method == "GET" and rest == "/modules/build_integrity/result":
                if entry["expected"].get("moduleStatus") == "skipped" and "skipped_completed" not in faults:
                    return self.error(404, "module_run.not_found")
                return self.send(200, {"runId": run_id, "moduleId": "build_integrity", "moduleVersion": "0.1.0",
                                       "schema": "build_integrity.summary/2" if "wrong_schema" in faults else smoke_bi.SCHEMA, "document": document_of(entry, faults)})
            base = "/modules/build_integrity/ai-report"
            if method == "GET" and rest == f"{base}/preview":
                members = {"runId": run_id, "moduleId": "build_integrity", "instructionId": "i", "instruction": "x", "systemMessage": "y",
                           "language": "en", "facts": [], "truncated": False}
                if "preview_incomplete" in faults:
                    del members["systemMessage"]
                return self.send(200, members)
            if method == "POST" and rest == base:
                if "ai_call_made" in faults:
                    runs[run_id] = {**entry, "report": True}
                    return self.send(202, {"status": "pending"})
                return self.error(409, "ai.not_available")
            if method == "GET" and rest == base:
                return self.send(200, {"status": "pending"}) if runs[run_id].get("report") or "report_exists" in faults else self.error(404, "ai_report.not_found")
            return self.error(404, "resource.not_found")

        def do_GET(self):
            self.route("GET")

        def do_POST(self):
            self.route("POST")

        def do_DELETE(self):
            self.route("DELETE")

    return Handler


def run_flow(faults=frozenset(), index=INDEX, env_extra=None, calls=None, timeout="30"):
    with tempfile.TemporaryDirectory() as folder, Server(fake_backend(faults, calls)) as server:
        if index is not None:
            (Path(folder) / "samples.json").write_text(json.dumps(index), encoding="utf-8")
        env = {
            "SHIPCHECK_SESSION_TOKEN": TOKEN, "SMOKE_BACKEND_URL": server.url, "SMOKE_SAMPLES_DIR": folder,
            "SMOKE_RUN_TIMEOUT_S": timeout, "SMOKE_START_TIMEOUT_S": "0", **(env_extra or {}),
        }
        out, err = io.StringIO(), io.StringIO()
        code = smoke.main(["build-integrity"], env, io.StringIO(), out, err, sleep=lambda s: None)
        return code, out.getvalue(), err.getvalue()


class Flow(unittest.TestCase):
    def assert_fails(self, faults, check, **kwargs):
        code, out, err = run_flow(frozenset(faults), **kwargs)
        self.assertEqual(code, 1, out)
        self.assertTrue(any(name.startswith(check) for name in failed_names(out)), f"{check} not in {failed_names(out)}\n{out}")
        self.assertNotIn(TOKEN, out + err)
        return out

    def test_the_whole_flow_passes_against_a_fake_that_follows_the_contract(self):
        calls = []
        code, out, err = run_flow(calls=calls)
        self.assertEqual((code, err), (0, ""), out)
        self.assertEqual(failed_names(out), [])
        self.assertEqual(len(re.findall(r"(?m)^ok   bi\.run\[", out)), 39)  # 19 folders and 20 zips
        for name in ("bi.samples", "bi.module", "bi.project", "bi.ai_off", "bi.ai_preview", "bi.ai_report_none", "bi.ai_report_refused", "bi.ai_no_call",
                     "bi.cleanup", "bi.no_store"):
            self.assertRegex(out, rf"(?m)^ok   {re.escape(name)}:")
        self.assertNotIn(TOKEN, out)
        # Folder and zip of the samples that have both, the zip-only one once, in the order of the index.
        self.assertIn("bi.run[hostile-manifest-long-wrapper/zip]", out)
        self.assertNotIn("bi.run[hostile-manifest-long-wrapper/folder]", out)

    def test_every_run_is_asked_for_with_the_path_of_the_backends_own_mount(self):
        self.assertEqual(sorted(p for p, (e, _) in BY_PATH.items() if e["module"] == "build_integrity")[0], "/samples/folders/hostile-manifest-200-candidates")
        self.assertIn("/samples/zips/starfall-broken.zip", BY_PATH)
        code, out, _ = run_flow(env_extra={"SMOKE_BACKEND_SAMPLES": "/elsewhere"})
        self.assertEqual(code, 1)
        self.assertEqual(len([n for n in failed_names(out) if n.startswith("bi.run[")]), 39)  # nothing found at the other root

    def test_the_project_is_deleted_at_the_end_even_when_a_run_failed(self):
        calls = []
        run_flow({"run_failed"}, calls=calls)
        self.assertEqual(calls[-1], f"DELETE {API}/projects/p1")

    def test_a_run_that_never_ends_stops_the_flow_and_is_cancelled_before_the_project_is_deleted(self):
        calls = []
        out = self.assert_fails({"run_queued"}, "bi.run[starfall-complete/folder]", timeout="0", calls=calls)
        self.assertEqual(failed_names(out), ["bi.run[starfall-complete/folder]", "bi.aborted"])  # nothing else was started
        self.assertEqual([c for c in calls if c.startswith("POST") and c.endswith("/runs")], [f"POST {API}/projects/p1/runs"])
        self.assertEqual(calls[-2:], [f"DELETE {API}/runs/r1", f"DELETE {API}/projects/p1"])
        self.assertRegex(out, r"(?m)^ok   bi\.cleanup:")

    def test_a_running_run_cannot_be_cancelled_so_the_project_stays_and_the_id_is_reported(self):
        calls = []
        out = self.assert_fails({"run_stuck"}, "bi.cleanup", timeout="0", calls=calls)
        self.assertIn("run.in_progress", out)
        self.assertIn("project p1 is left in the backend", out)
        self.assertIn(f"DELETE {API}/runs/r1", calls)

    def test_a_project_that_answers_409_while_a_run_ends_is_retried(self):
        calls = []
        code, out, _ = run_flow({"delete_once_busy"}, calls=calls)
        self.assertEqual(code, 0, out)
        self.assertEqual(calls.count(f"DELETE {API}/projects/p1"), 2)

    def test_an_answer_of_the_wrong_shape_is_a_failed_check_not_a_traceback(self):
        out = self.assert_fails({"odd_findings"}, "bi.run[starfall-complete/folder]")
        self.assertIn("unexpected answer", out)
        self.assertNotIn("Traceback", out)
        self.assertRegex(out, r"(?m)^ok   bi\.cleanup:")  # the project is still deleted
        calls = []
        out = self.assert_fails({"odd_modules"}, "bi", calls=calls)
        self.assertIn("unexpected answer: TypeError", out)
        self.assertNotIn(f"POST {API}/projects", calls)  # it stopped before a project existed, so none is left behind

    def test_the_manifest_path_and_the_pointers_of_the_invalid_manifests_are_pinned(self):
        self.assertIn("manifestPointer", self.assert_fails({"wrong_pointer"}, "bi.run[starfall-invalid-manifest/zip]"))
        self.assertIn("manifest.path", self.assert_fails({"wrong_manifest_path"}, "bi.run[starfall-syntax-error/folder]"))
        self.assertEqual([e["expected"]["pointers"] for e in INDEX["samples"] if e["name"] == "starfall-invalid-manifest"],
                         [["/files/0/size", "/files/1/path", "/files/2/sise"]])

    def test_a_missing_index_says_to_run_make_samples_and_runs_nothing(self):
        calls = []
        code, out, _ = run_flow(index=None, calls=calls)
        self.assertEqual(code, 1)
        self.assertEqual(failed_names(out), ["bi.samples"])
        self.assertIn("make samples", out)
        self.assertFalse([c for c in calls if "projects" in c or "runs" in c])

    def test_an_index_that_is_not_a_sample_index_is_a_failure_not_a_crash(self):
        for index in ({"format": "other", "samples": [1]}, {"format": "shipcheck.samples", "samples": []}, {"samples": []}, []):
            with self.subTest(index=index):
                code, out, _ = run_flow(index=index)
                self.assertEqual((code, failed_names(out)), (1, ["bi.samples"]))

    def test_a_run_that_does_not_finish_in_time_is_a_failed_check_not_a_hang(self):
        out = self.assert_fails({"run_stuck"}, "bi.run[starfall-complete/folder]", timeout="0")
        self.assertIn("did not finish", out)

    def test_a_failed_run_a_refused_path_and_a_running_module_are_failures(self):
        self.assertIn("ended 'failed'", self.assert_fails({"run_failed"}, "bi.run[starfall-complete/folder]"))
        self.assertIn("input.not_found", self.assert_fails({"run_refused"}, "bi.run[starfall-complete/folder]"))
        self.assertIn("not completed", self.assert_fails({"module_running"}, "bi.run[starfall-complete/folder]"))
        self.assertIn("hasResult", self.assert_fails({"no_result_row"}, "bi.run[starfall-complete/folder]"))
        self.assertIn("is 'completed', not skipped", self.assert_fails({"skipped_completed"}, "bi.run[hostile-manifest-long-wrapper/zip]"))

    def test_a_missing_or_wrong_finding_of_the_broken_build_is_a_failure(self):
        self.assertIn("file_case_mismatch", self.assert_fails({"missing_finding"}, "bi.run[starfall-broken/folder]"))
        self.assertIn("file_case_mismatch", self.assert_fails({"wrong_severity"}, "bi.run[starfall-broken/zip]"))

    def test_the_params_of_the_wrapped_build_are_pinned_too(self):
        self.assertIn("file_hash_mismatch", self.assert_fails({"changed_hash"}, "bi.run[starfall-wrapped/zip]"))

    def test_the_manifest_problem_of_an_invalid_manifest_is_pinned(self):
        self.assertIn("manifestProblem", self.assert_fails({"wrong_problem"}, "bi.run[starfall-invalid-manifest/folder]"))

    def test_the_symlink_must_be_skipped_by_the_core_and_nothing_else_may_be(self):
        self.assertIn("core findings", self.assert_fails({"symlink_not_skipped"}, "bi.run[hostile-manifest-symlink/zip]"))
        self.assertIn("core findings", self.assert_fails({"symlink_not_skipped"}, "bi.run[hostile-manifest-long-wrapper/zip]"))
        self.assertIn("core findings", self.assert_fails({"extra_core_finding"}, "bi.run[starfall-complete/folder]"))

    def test_the_result_document_is_pinned(self):
        self.assertIn("hashedBytes", self.assert_fails({"unhashed"}, "bi.run[starfall-complete/folder]"))
        self.assertIn("build_integrity.summary/1", self.assert_fails({"wrong_schema"}, "bi.run[starfall-complete/folder]"))

    def test_the_summary_and_the_page_must_agree_with_the_findings(self):
        self.assertIn("summary.findings", self.assert_fails({"wrong_summary"}, "bi.run[starfall-broken/folder]"))
        self.assertIn("more than one page", self.assert_fails({"paged"}, "bi.run[starfall-broken/folder]"))

    def test_the_module_must_declare_thirteen_codes(self):
        self.assert_fails({"few_codes"}, "bi.module")

    def test_a_project_that_cannot_be_deleted_is_reported(self):
        self.assert_fails({"project_not_deleted"}, "bi.cleanup")

    def test_a_response_without_no_store_is_reported(self):
        self.assert_fails({"cache"}, "bi.no_store")

    def test_the_ai_report_is_refused_while_the_ai_is_off_and_no_report_exists(self):
        calls = []
        code, out, _ = run_flow(calls=calls)
        self.assertEqual(code, 0, out)
        self.assertEqual([c for c in calls if c.startswith("POST") and "ai-report" in c], [f"POST {API}/runs/r3/modules/build_integrity/ai-report"])  # the folder run of starfall-broken
        self.assertIn("ai-report/preview", "\n".join(calls))

    def test_a_backend_that_accepts_the_ai_report_has_made_a_call_and_fails(self):
        self.assert_fails({"ai_call_made"}, "bi.ai_no_call")

    def test_a_report_that_exists_before_any_request_fails(self):
        self.assert_fails({"report_exists"}, "bi.ai_report_none")

    def test_when_the_ai_is_on_the_report_is_never_requested(self):
        calls = []
        out = self.assert_fails({"ai_on"}, "bi.ai_off", calls=calls)
        self.assertEqual([c for c in calls if c.startswith("POST") and "ai-report" in c], [])
        self.assertIn("bi.ai_report_refused", out)

    def test_an_incomplete_preview_fails(self):
        self.assertIn("systemMessage", self.assert_fails({"preview_incomplete"}, "bi.ai_preview"))

    def test_without_a_token_nothing_is_sent(self):
        calls = []
        code, out, err = run_flow(env_extra={"SHIPCHECK_SESSION_TOKEN": ""}, calls=calls)
        self.assertEqual((code, calls), (2, []))
        self.assertIn("SHIPCHECK_SESSION_TOKEN", err)

    def test_the_command_takes_no_argument(self):
        out, err = io.StringIO(), io.StringIO()
        self.assertEqual(smoke.main(["build-integrity", "--x"], {"SHIPCHECK_SESSION_TOKEN": TOKEN}, io.StringIO(), out, err), 2)
        self.assertIn("build-integrity", err.getvalue())

    def test_the_pinned_documents_are_the_ones_of_the_manifest_document(self):
        text = (Path(__file__).resolve().parents[2] / "docs" / "manifest.md").read_text(encoding="utf-8")
        eight_four = text.split("### 8.4", 1)[1].split("### 8.5", 1)[0]
        for code, severity, path, params in smoke_bi.broken_findings():
            self.assertIn(f'"code": "{code}", "severity": "{severity}"', eight_four)
            self.assertIn(f'"path": "{path}"', eight_four)
        for value in smoke_bi.SHADER_SHA:
            self.assertIn(value, eight_four)
        self.assertIn('"hashedBytes": 119', eight_four)
        self.assertIn("`hashedBytes` 182", text.split("### 8.3", 1)[1].split("### 8.4", 1)[0])


if __name__ == "__main__":
    unittest.main()
