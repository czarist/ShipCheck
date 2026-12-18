"""Tests of infra/scripts/smoke_pb.py (task X14 stage 2): the Performance Budget flow of `make smoke`.

The flow is only worth something if it can fail. It runs here against an in-process fake of the backend contract (docs/api.md 0.5.0:
projects, runs limited by `moduleIds`, findings, the module result, the AI report operations) whose answers for each sample come from
the index that `samples.py` writes (the plan of the UI test and the `expected` of each sample) and from the numbers of
docs/performance-budget.md 8.3 and 8.4, once without faults (everything passes) and once per injected fault (the matching check fails,
the exit status is 1, the token is never printed). Nothing needs Docker; loopback only. Run with `make test-infra`.
"""
import io
import json
import re
import sys
import tempfile
import unittest
import urllib.parse
from http.server import BaseHTTPRequestHandler
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import samples  # noqa: E402
import smoke  # noqa: E402
import smoke_pb  # noqa: E402
from test_smoke import Server, TOKEN, failed_names  # noqa: E402

API = "/api/v1"
INDEX = json.loads(json.dumps(samples.index_of(samples.build_samples(), {})))
PB_SAMPLES = [e for e in INDEX["samples"] if e["module"] == "performance_budget"]
BY_PATH = {}
for entry in PB_SAMPLES:
    for kind in ("folder", "zip"):
        if entry[kind]:
            BY_PATH[f"/samples/{entry[kind]}"] = (entry, kind)
PLANS = smoke_pb.plan_runs(INDEX)
RUN_ID_PATTERN = re.compile(r"^/api/v1/runs/(r[0-9]+)(/.*)?$")


def items_of(entry, run_id, faults):
    plan, name = PLANS.get(entry["name"]), entry["name"]
    out = []
    if plan is not None:
        for f in plan["findings"]:
            params = dict(f["params"])
            if "wrong_param" in faults and name == "perf-broken" and f["code"].endswith("frame_spikes"):
                params["worstFrameMs"] = 151
            out.append({"moduleId": "performance_budget", "code": f["code"], "severity": f["severity"], "params": params,
                        "location": {"path": f["path"], "line": None}})
        lines = entry["expected"].get("lines")
        if lines:
            for item, line in zip(out, lines):
                item["location"]["line"] = None if "no_line" in faults else line
        if "missing_finding" in faults and name == "perf-broken":
            out = out[1:]
        if "bi_finding" in faults and name == "perf-complete":
            out.append({"moduleId": "build_integrity", "code": "build_integrity.manifest_missing", "severity": "high", "params": {},
                        "location": {"path": None, "line": None}})
    else:  # a hostile sample: only the codes, the problem and the pointer
        expected = entry["expected"]
        for n, code in enumerate(expected["codes"]):
            out.append({"moduleId": "performance_budget", "code": code, "severity": "high",
                        "params": {"captureProblem": expected["problems"][n], "capturePointer": expected["pointers"][n]},
                        "location": {"path": "x.perf-capture.json", "line": None}})
    return [{"id": f"f{n}", "runId": run_id, **item, "evidence": {"excerpt": None}} for n, item in enumerate(out)]


def scene_of(session, scene_id, faults):
    want = smoke_pb.SCENES[session][scene_id]
    scene = {"id": scene_id, "visits": 1, "frames": want["frames"], "durationMs": want.get("durationMs", 0),
             "frameTimeUs": want.get("frameTimeUs"), "spikes": want["spikes"], "gaps": want["gaps"], "drawCalls": want.get("drawCalls"),
             "memory": want.get("memory"), "strip": {"avgUs": [20000] * 16, "maxUs": [20000] * 16}, "lowFps": None}
    if want["lowFps"] is not None:
        scene["lowFps"] = {**want["lowFps"], "spans": [[53340, 6320]]}
    if "wrong_number" in faults and scene_id == "boss_arena" and session == "broken":
        scene["lowFps"]["longestMs"] = 6000
    if "no_strip" in faults:
        scene["strip"] = None
    return scene


def document_of(entry, faults):
    plan = PLANS[entry["name"]]
    want = plan["pb"]
    session = smoke_pb.SESSION_OF.get(entry["name"])
    captures = []
    for capture in want["captures"]:
        scenes = [scene_of(session, s, faults) for s in capture["scenes"]] if session else [{"id": s} for s in capture["scenes"]]
        captures.append({"path": capture["path"], "state": capture["state"], "capture": {"name": capture["name"]} if capture["name"] else None,
                         "metrics": [], "frames": capture["frames"], "markers": capture["markers"], "unscopedFrames": 0,
                         "durationMs": capture["durationMs"] + (1 if "wrong_duration" in faults and entry["name"] == "perf-broken" else 0),
                         "scenes": scenes, "scenesOmitted": 0})
    thresholds = {**smoke_pb.THRESHOLDS, "minFps": 25} if "wrong_threshold" in faults else dict(smoke_pb.THRESHOLDS)
    return {"capturesTotal": want["capturesTotal"], "capturesAnalyzed": want["capturesAnalyzed"], "thresholds": thresholds, "captures": captures}


def fake_backend(faults=frozenset(), calls=None, bodies=None):
    runs, deleted_runs = {}, set()
    calls = calls if calls is not None else []
    bodies = bodies if bodies is not None else []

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
                codes = [f"performance_budget.c{n}" for n in range(11 if "few_codes" not in faults else 10)]
                return self.send(200, {"items": [{"id": "performance_budget", "version": "0.1.0", "state": "available",
                                                  "aiReport": "no_ai_report" not in faults, "findingCodes": codes}]})
            if (method, path) == ("POST", f"{API}/projects"):
                return self.send(201, {"id": "p1", "name": (body or {}).get("name")})
            if (method, path) == ("DELETE", f"{API}/projects/p1"):
                return self.error(500, "internal.error") if "project_not_deleted" in faults else self.send(204)
            if (method, path) == ("POST", f"{API}/projects/p1/runs"):
                bodies.append(body)
                found = BY_PATH.get(((body or {}).get("input") or {}).get("path"))
                if not found or found[1] != body["input"].get("kind"):
                    return self.error(422, "input.not_found")
                run_id = f"r{len(runs) + 1}"
                runs[run_id] = found[0]
                return self.send(202, {"id": run_id, "status": "queued"})
            match = RUN_ID_PATTERN.match(path)
            if not match or match.group(1) not in runs:
                return self.error(404, "resource.not_found")
            run_id, rest, entry = match.group(1), match.group(2) or "", runs[match.group(1)]
            if method == "DELETE" and rest == "":
                deleted_runs.add(run_id)
                return self.send(204)
            skipped = entry["expected"].get("moduleStatus") == "skipped"
            if method == "GET" and rest == "":
                if "run_failed" in faults:
                    return self.send(200, {"id": run_id, "status": "failed", "modules": []})
                status = "skipped" if skipped else "completed"
                rows = [{"moduleId": "core", "status": "completed", "findings": 0, "hasResult": False},
                        {"moduleId": "performance_budget", "status": status, "findings": 0, "hasResult": status == "completed"},
                        {"moduleId": "build_integrity", "status": "completed" if "others_run" in faults else "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "input_sequence", "status": "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "audio_cues", "status": "completed" if "audio_runs" in faults else "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "ui_contrast", "status": "completed" if "ui_runs" in faults else "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "layout_stress", "status": "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "session_stability", "status": "skipped", "findings": 0, "hasResult": False}]
                return self.send(200, {"id": run_id, "status": "completed", "modules": rows, "summary": {"findings": len(items_of(entry, run_id, faults))}})
            if method == "GET" and rest == "/findings":
                items = items_of(entry, run_id, faults)
                return self.send(200, {"items": items, "total": len(items), "limit": 200, "offset": 0})
            if method == "GET" and rest == "/modules/performance_budget/result":
                if skipped:
                    return self.error(404, "module_run.not_found")
                if entry["name"] not in PLANS:
                    return self.send(200, {"runId": run_id, "moduleId": "performance_budget", "schema": smoke_pb.SCHEMA, "document": {}})
                return self.send(200, {"runId": run_id, "moduleId": "performance_budget", "moduleVersion": "0.1.0",
                                       "schema": "performance_budget.summary/2" if "wrong_schema" in faults else smoke_pb.SCHEMA,
                                       "document": document_of(entry, faults)})
            base = "/modules/performance_budget/ai-report"
            if method == "GET" and rest == f"{base}/preview":
                return self.send(200, {"runId": run_id, "moduleId": "performance_budget", "instructionId": "i", "instruction": "x",
                                       "systemMessage": "y", "language": "en", "facts": [], "truncated": False})
            if method == "POST" and rest == base:
                if "ai_call_made" in faults:
                    runs[run_id] = {**entry, "report": True}
                    return self.send(202, {"status": "pending"})
                return self.error(409, "ai.not_available")
            if method == "GET" and rest == base:
                return self.send(200, {"status": "pending"}) if runs[run_id].get("report") else self.error(404, "ai_report.not_found")
            return self.error(404, "resource.not_found")

        def do_GET(self):
            self.route("GET")

        def do_POST(self):
            self.route("POST")

        def do_DELETE(self):
            self.route("DELETE")

    return Handler


def run_flow(faults=frozenset(), index=INDEX, calls=None, bodies=None, env_extra=None):
    with tempfile.TemporaryDirectory() as folder, Server(fake_backend(faults, calls, bodies)) as server:
        if index is not None:
            (Path(folder) / "samples.json").write_text(json.dumps(index), encoding="utf-8")
        env = {"SHIPCHECK_SESSION_TOKEN": TOKEN, "SMOKE_BACKEND_URL": server.url, "SMOKE_SAMPLES_DIR": folder,
               "SMOKE_RUN_TIMEOUT_S": "30", "SMOKE_START_TIMEOUT_S": "0", **(env_extra or {})}
        out, err = io.StringIO(), io.StringIO()
        code = smoke.main(["performance-budget"], env, io.StringIO(), out, err, sleep=lambda s: None)
        return code, out.getvalue(), err.getvalue()


class Flow(unittest.TestCase):
    def assert_fails(self, faults, check, **kwargs):
        code, out, err = run_flow(frozenset(faults), **kwargs)
        self.assertEqual(code, 1, out)
        self.assertTrue(any(name.startswith(check) for name in failed_names(out)), f"{check} not in {failed_names(out)}\n{out}")
        self.assertNotIn(TOKEN, out + err)
        return out

    def test_the_whole_flow_passes_against_a_fake_that_follows_the_contract(self):
        bodies = []
        code, out, err = run_flow(bodies=bodies)
        self.assertEqual((code, err), (0, ""), out)
        self.assertEqual(failed_names(out), [])
        forms = sum(1 for e in PB_SAMPLES for kind in ("folder", "zip") if e[kind])
        self.assertEqual(len(re.findall(r"(?m)^ok   pb\.run\[", out)), forms)
        for name in ("pb.samples", "pb.module", "pb.project", "pb.ai_off", "pb.ai_preview", "pb.ai_report_none", "pb.ai_report_refused", "pb.ai_no_call",
                     "pb.cleanup", "pb.no_store"):
            self.assertRegex(out, rf"(?m)^ok   {re.escape(name)}:")
        self.assertIn("pb.run[perf-wrapped/zip]", out)
        self.assertNotIn("pb.run[perf-wrapped/folder]", out)
        self.assertNotIn(TOKEN, out)
        self.assertTrue(all(b["moduleIds"] == ["performance_budget"] for b in bodies), bodies)  # every run is limited to the module

    def test_every_sample_of_the_module_is_run_including_the_hostile_ones(self):
        self.assertEqual(sorted(e["name"] for e in PB_SAMPLES), sorted(["perf-complete", "perf-broken", "perf-wrapped", "perf-structure", "perf-many",
                                                                       "perf-not-candidates", "hostile-perf-too-large", "hostile-perf-too-many-frames"]))
        code, out, _ = run_flow()
        self.assertEqual(code, 0, out)
        self.assertIn("pb.run[hostile-perf-too-large/zip]", out)
        self.assertIn("pb.run[perf-not-candidates/folder]", out)

    def test_the_project_is_deleted_at_the_end_even_when_a_run_failed(self):
        calls = []
        run_flow({"run_failed"}, calls=calls)
        self.assertEqual(calls[-1], f"DELETE {API}/projects/p1")

    def test_a_finding_with_one_wrong_param_fails_the_run_of_the_sample(self):
        out = self.assert_fails({"wrong_param"}, "pb.run[perf-broken/folder]")
        self.assertIn("frame_spikes", out)

    def test_a_missing_finding_a_finding_of_another_module_and_a_missing_line_fail(self):
        self.assert_fails({"missing_finding"}, "pb.run[perf-broken/folder]")
        self.assert_fails({"bi_finding"}, "pb.run[perf-complete/folder]")
        out = self.assert_fails({"no_line"}, "pb.run[perf-structure/folder]")
        self.assertIn("location.line", out)

    def test_a_number_of_the_result_a_threshold_a_duration_or_a_strip_that_is_wrong_fails(self):
        self.assert_fails({"wrong_number"}, "pb.run[perf-broken/folder]")
        self.assert_fails({"wrong_threshold"}, "pb.run[perf-complete/folder]")
        self.assert_fails({"wrong_duration"}, "pb.run[perf-broken/zip]")
        self.assert_fails({"no_strip"}, "pb.run[perf-complete/folder]")
        self.assert_fails({"wrong_schema"}, "pb.run[perf-complete/folder]")

    def test_a_module_that_runs_without_being_asked_for_fails(self):
        self.assert_fails({"others_run"}, "pb.run[perf-complete/folder]")
        self.assert_fails({"audio_runs"}, "pb.run[perf-complete/folder]")
        self.assert_fails({"ui_runs"}, "pb.run[perf-complete/folder]")

    def test_the_module_listing_needs_eleven_codes_and_the_ai_report(self):
        self.assert_fails({"few_codes"}, "pb.module")
        self.assert_fails({"no_ai_report"}, "pb.module")

    def test_the_ai_is_never_called_and_a_report_after_the_refusal_fails(self):
        self.assert_fails({"ai_call_made"}, "pb.ai_no_call")
        self.assert_fails({"ai_on"}, "pb.ai_off")

    def test_no_store_and_the_cleanup_are_checked(self):
        self.assert_fails({"cache"}, "pb.no_store")
        self.assert_fails({"project_not_deleted"}, "pb.cleanup")

    def test_without_the_samples_the_flow_says_so_and_stops_before_a_project_exists(self):
        calls = []
        out = self.assert_fails(set(), "pb.samples", index=None, calls=calls)
        self.assertNotIn(f"POST {API}/projects", calls)
        self.assertIn("make samples", out)
        index = {**INDEX, "samples": [s for s in INDEX["samples"] if s["module"] != "performance_budget"]}
        self.assert_fails(set(), "pb.samples", index=index)

    def test_a_usage_error_names_the_command(self):
        out, err = io.StringIO(), io.StringIO()
        self.assertEqual(smoke.main(["performance-budget", "--x"], {"SHIPCHECK_SESSION_TOKEN": TOKEN}, io.StringIO(), out, err), 2)
        self.assertIn("performance-budget", err.getvalue())


if __name__ == "__main__":
    unittest.main()
