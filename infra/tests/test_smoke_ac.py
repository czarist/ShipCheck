"""Tests of infra/scripts/smoke_ac.py (task X15 stage 2): the Audio Cues flow of `make smoke`.

The flow is only worth something if it can fail. It runs here against an in-process fake of the backend contract (docs/api.md 0.6.0:
projects, runs limited by `moduleIds`, findings, the module result, the AI report operations) whose answers for each sample come from
the index that `samples.py` writes (the plan of the UI test and the `expected` of each sample) and from the numbers of
docs/audio-cues.md 8.3 and 8.4, once without faults (everything passes) and once per injected fault (the matching check fails,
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
import smoke_ac  # noqa: E402
from test_smoke import Server, TOKEN, failed_names  # noqa: E402

API = "/api/v1"
INDEX = json.loads(json.dumps(samples.index_of(samples.build_samples(), {})))
AC_SAMPLES = [e for e in INDEX["samples"] if e["module"] == "audio_cues"]
BY_PATH = {}
for entry in AC_SAMPLES:
    for kind in ("folder", "zip"):
        if entry[kind]:
            BY_PATH[f"/samples/{entry[kind]}"] = (entry, kind)
PLANS = smoke_ac.plan_runs(INDEX)
RUN_ID_PATTERN = re.compile(r"^/api/v1/runs/(r[0-9]+)(/.*)?$")


def items_of(entry, run_id, faults):
    plan, name = PLANS.get(entry["name"]), entry["name"]
    out = []
    if plan is not None:
        for f in plan["findings"]:
            params = dict(f["params"])
            if "wrong_param" in faults and name == "audio-broken" and f["code"].endswith("cue_never_covered"):
                params["firstOccurrenceMs"] = 55001
            out.append({"moduleId": "audio_cues", "code": f["code"], "severity": f["severity"], "params": params,
                        "location": {"path": f["path"], "line": None}})
        lines = entry["expected"].get("lines")
        if lines:
            for item, line in zip(out, lines):
                item["location"]["line"] = None if "no_line" in faults else line
        if "missing_finding" in faults and name == "audio-broken":
            out = out[1:]
        if "bi_finding" in faults and name == "audio-complete":
            out.append({"moduleId": "build_integrity", "code": "build_integrity.manifest_missing", "severity": "high", "params": {},
                        "location": {"path": None, "line": None}})
    else:  # a hostile sample: only the codes, the problem and the pointer
        expected = entry["expected"]
        for n, code in enumerate(expected["codes"]):
            out.append({"moduleId": "audio_cues", "code": code, "severity": "high",
                        "params": {"logProblem": expected["problems"][n], "logPointer": expected["pointers"][n]},
                        "location": {"path": "x.audio-cues.json", "line": None}})
    return [{"id": f"f{n}", "runId": run_id, **item, "evidence": {"excerpt": None}} for n, item in enumerate(out)]


def log_of(entry, want, faults):
    """One entry of `logs` as the backend writes it (5.2), from the plan."""
    session = smoke_ac.SESSION_OF.get(entry["name"])
    if want["state"] == "invalid":
        return {"path": want["path"], "state": "invalid", "log": None, "declaredCues": 0, "declaredVisuals": 0, "audioEvents": 0, "visualEvents": 0,
                "flavorOccurrences": 0, "durationMs": 0, "timeline": None, "cues": [], "cuesOmitted": 0}
    if want["state"] == "empty":
        return {"path": want["path"], "state": "empty", "log": {"name": None, "engine": None, "build": None}, "declaredCues": want["declaredCues"],
                "declaredVisuals": want["declaredVisuals"], "audioEvents": 0, "visualEvents": 0, "flavorOccurrences": 0, "durationMs": 0, "timeline": None, "cues": [], "cuesOmitted": 0}
    if session is not None:
        timeline = json.loads(json.dumps(smoke_ac.TIMELINES[session]))
    else:  # the 16 slices of the small log of 8.1: sounds at 0, 500 and 2000 ms, the uncovered one at 2000 ms
        timeline = {"audio": [1, 0, 0, 0, 1] + [0] * 10 + [1], "uncovered": [0] * 15 + [1]}
    cues = [{k: cue[k] for k in smoke_ac.CUE_MEMBERS} for cue in want["cues"]]
    if "wrong_cue" in faults and entry["name"] == "audio-broken":
        cues[0]["directionLost"] = 1
    if "wrong_order" in faults and entry["name"] == "audio-complete":
        cues.reverse()
    if "wrong_timeline" in faults and entry["name"] == "audio-broken":
        timeline["uncovered"][15] = 1
    if "short_timeline" in faults:
        timeline["audio"] = timeline["audio"][:15]
    out = {"path": want["path"], "state": "ok", "log": {"name": want["name"], "engine": None, "build": None}, "declaredCues": want["declaredCues"],
           "declaredVisuals": want["declaredVisuals"], "audioEvents": want["audioEvents"], "visualEvents": want["visualEvents"],
           "flavorOccurrences": want["flavorOccurrences"], "durationMs": want["durationMs"] + (1 if "wrong_duration" in faults and entry["name"] == "audio-broken" else 0),
           "timeline": timeline, "cues": cues, "cuesOmitted": 0}
    return out


def document_of(entry, faults):
    want = PLANS[entry["name"]]["ac"]
    thresholds = {**smoke_ac.THRESHOLDS, "windowMs": 250} if "wrong_threshold" in faults else dict(smoke_ac.THRESHOLDS)
    return {"logsTotal": want["logsTotal"], "logsAnalyzed": want["logsAnalyzed"], "thresholds": thresholds,
            "logs": [log_of(entry, log, faults) for log in want["logs"]]}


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
                codes = [f"audio_cues.c{n}" for n in range(8 if "few_codes" not in faults else 7)]
                return self.send(200, {"items": [{"id": "audio_cues", "version": "0.1.0", "state": "available",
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
                        {"moduleId": "audio_cues", "status": status, "findings": 0, "hasResult": status == "completed"},
                        {"moduleId": "build_integrity", "status": "completed" if "others_run" in faults else "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "input_sequence", "status": "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "performance_budget", "status": "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "ui_contrast", "status": "completed" if "ui_runs" in faults else "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "layout_stress", "status": "skipped", "findings": 0, "hasResult": False},
                        {"moduleId": "session_stability", "status": "skipped", "findings": 0, "hasResult": False}]
                return self.send(200, {"id": run_id, "status": "completed", "modules": rows, "summary": {"findings": len(items_of(entry, run_id, faults))}})
            if method == "GET" and rest == "/findings":
                items = items_of(entry, run_id, faults)
                return self.send(200, {"items": items, "total": len(items), "limit": 200, "offset": 0})
            if method == "GET" and rest == "/modules/audio_cues/result":
                if skipped:
                    return self.error(404, "module_run.not_found")
                if entry["name"] not in PLANS:
                    return self.send(200, {"runId": run_id, "moduleId": "audio_cues", "schema": smoke_ac.SCHEMA, "document": {}})
                return self.send(200, {"runId": run_id, "moduleId": "audio_cues", "moduleVersion": "0.1.0",
                                       "schema": "audio_cues.summary/2" if "wrong_schema" in faults else smoke_ac.SCHEMA,
                                       "document": document_of(entry, faults)})
            base = "/modules/audio_cues/ai-report"
            if method == "GET" and rest == f"{base}/preview":
                return self.send(200, {"runId": run_id, "moduleId": "audio_cues", "instructionId": "i", "instruction": "x",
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
        code = smoke.main(["audio-cues"], env, io.StringIO(), out, err, sleep=lambda s: None)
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
        forms = sum(1 for e in AC_SAMPLES for kind in ("folder", "zip") if e[kind])
        self.assertEqual(len(re.findall(r"(?m)^ok   ac\.run\[", out)), forms)
        for name in ("ac.samples", "ac.module", "ac.project", "ac.ai_off", "ac.ai_preview", "ac.ai_report_none", "ac.ai_report_refused", "ac.ai_no_call",
                     "ac.cleanup", "ac.no_store"):
            self.assertRegex(out, rf"(?m)^ok   {re.escape(name)}:")
        self.assertIn("ac.run[audio-wrapped/zip]", out)
        self.assertNotIn("ac.run[audio-wrapped/folder]", out)
        self.assertNotIn(TOKEN, out)
        self.assertTrue(all(b["moduleIds"] == ["audio_cues"] for b in bodies), bodies)  # every run is limited to the module

    def test_every_sample_of_the_module_is_run_including_the_hostile_ones(self):
        self.assertEqual(sorted(e["name"] for e in AC_SAMPLES),
                         sorted(["audio-complete", "audio-broken", "audio-wrapped", "audio-structure", "audio-many", "audio-not-candidates",
                                 "hostile-audio-too-large", "hostile-audio-too-many-audio-events", "hostile-audio-too-many-visual-events",
                                 "hostile-audio-25-problems"]))
        code, out, _ = run_flow()
        self.assertEqual(code, 0, out)
        self.assertIn("ac.run[hostile-audio-too-large/zip]", out)
        self.assertIn("ac.run[hostile-audio-25-problems/folder]", out)
        self.assertIn("ac.run[audio-not-candidates/folder]", out)

    def test_the_project_is_deleted_at_the_end_even_when_a_run_failed(self):
        calls = []
        run_flow({"run_failed"}, calls=calls)
        self.assertEqual(calls[-1], f"DELETE {API}/projects/p1")

    def test_a_finding_with_one_wrong_param_fails_the_run_of_the_sample(self):
        out = self.assert_fails({"wrong_param"}, "ac.run[audio-broken/folder]")
        self.assertIn("cue_never_covered", out)

    def test_a_missing_finding_a_finding_of_another_module_and_a_missing_line_fail(self):
        self.assert_fails({"missing_finding"}, "ac.run[audio-broken/folder]")
        self.assert_fails({"bi_finding"}, "ac.run[audio-complete/folder]")
        out = self.assert_fails({"no_line"}, "ac.run[audio-structure/folder]")
        self.assertIn("location.line", out)

    def test_a_number_of_a_cue_the_order_of_the_cards_a_threshold_a_duration_or_a_timeline_that_is_wrong_fails(self):
        out = self.assert_fails({"wrong_cue"}, "ac.run[audio-broken/folder]")
        self.assertIn("enemy_footstep_near", out)
        self.assert_fails({"wrong_order"}, "ac.run[audio-complete/folder]")
        self.assert_fails({"wrong_threshold"}, "ac.run[audio-complete/folder]")
        self.assert_fails({"wrong_duration"}, "ac.run[audio-broken/zip]")
        self.assert_fails({"wrong_timeline"}, "ac.run[audio-broken/folder]")
        self.assert_fails({"short_timeline"}, "ac.run[audio-complete/folder]")
        self.assert_fails({"wrong_schema"}, "ac.run[audio-complete/folder]")

    def test_a_module_that_runs_without_being_asked_for_fails(self):
        self.assert_fails({"others_run"}, "ac.run[audio-complete/folder]")
        self.assert_fails({"ui_runs"}, "ac.run[audio-complete/folder]")

    def test_the_module_listing_needs_eight_codes_and_the_ai_report(self):
        self.assert_fails({"few_codes"}, "ac.module")
        self.assert_fails({"no_ai_report"}, "ac.module")

    def test_the_ai_is_never_called_and_a_report_after_the_refusal_fails(self):
        self.assert_fails({"ai_call_made"}, "ac.ai_no_call")
        self.assert_fails({"ai_on"}, "ac.ai_off")

    def test_no_store_and_the_cleanup_are_checked(self):
        self.assert_fails({"cache"}, "ac.no_store")
        self.assert_fails({"project_not_deleted"}, "ac.cleanup")

    def test_without_the_samples_the_flow_says_so_and_stops_before_a_project_exists(self):
        calls = []
        out = self.assert_fails(set(), "ac.samples", index=None, calls=calls)
        self.assertNotIn(f"POST {API}/projects", calls)
        self.assertIn("make samples", out)
        index = {**INDEX, "samples": [s for s in INDEX["samples"] if s["module"] != "audio_cues"]}
        self.assert_fails(set(), "ac.samples", index=index)

    def test_the_timelines_of_the_script_are_the_ones_of_the_document(self):
        doc = (Path(__file__).resolve().parents[2] / "docs" / "audio-cues.md").read_text(encoding="utf-8")
        for session, timeline in smoke_ac.TIMELINES.items():
            if session == "broken":
                self.assertIn('"timeline":{"audio":' + json.dumps(timeline["audio"], separators=(",", ":")) + ',"uncovered":' + json.dumps(timeline["uncovered"], separators=(",", ":")) + "}", doc)
            else:
                self.assertIn("`timeline.audio` `" + json.dumps(timeline["audio"], separators=(",", ":")) + "`", doc)
        self.assertEqual(smoke_ac.THRESHOLDS, {"windowMs": 200, "maxUncoveredPermille": 0})

    def test_a_usage_error_names_the_command(self):
        out, err = io.StringIO(), io.StringIO()
        self.assertEqual(smoke.main(["audio-cues", "--x"], {"SHIPCHECK_SESSION_TOKEN": TOKEN}, io.StringIO(), out, err), 2)
        self.assertIn("audio-cues", err.getvalue())


if __name__ == "__main__":
    unittest.main()
