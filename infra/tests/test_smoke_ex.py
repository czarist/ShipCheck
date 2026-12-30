"""Tests of infra/scripts/smoke_ex.py (task X20): the round trip of the Godot exporter fixture, `make smoke-exporters`.

Two layers, neither needs Docker (loopback only):

  - the comparison itself (findings as a multiset with the params the expectations list, the result document in the words of the
    expectations, the facts of a file), by direct calls: every way the comparison can say "different" is tried;
  - the whole flow against an in-process fake of the backend contract whose answers come from a small fixture of the same shape as
    `exporters/godot/fixture-project/expectations.json`, once without faults (everything passes) and once per injected fault (the
    matching check fails, the exit status is 1, the token is never printed, every mismatch has a line of its own).

The real fixture is proved against the real backend by `make smoke-exporters`; these tests prove the smoke can fail.
"""
import copy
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

import exporter_fixture  # noqa: E402
import smoke  # noqa: E402
import smoke_ex  # noqa: E402
from test_smoke import Server, TOKEN, failed_names  # noqa: E402

API = "/api/v1"


def finding(code, severity, path, **params):
    return {"code": code, "severity": severity, "path": path, "params": params}


MINI = {
    "format": exporter_fixture.FORMAT, "version": 1, "fixture": "mini",
    "modules": {
        "build_integrity": {
            "folder": "build_integrity", "basis": "document", "files": ["shipcheck.manifest.json"],
            "clean": {"findings": [], "result": {"manifestState": "ok", "expected": 2, "statuses": {"ok": 2, "missing": 0}, "hashedBytes": 10}},
            "tampered": {"steps": [{"op": "delete", "path": "a.txt"}, {"op": "write", "path": "d/b.txt", "text": "x\n"}],
                         "findings": [finding("build_integrity.file_missing", "high", "a.txt", fileGroup="data")],
                         "result": {"manifestState": "ok", "statuses": {"ok": 1, "missing": 1}}}},
        "performance_budget": {
            "folder": "performance_budget", "basis": "document", "files": ["s.perf-capture.json"],
            "findings": [finding("performance_budget.frame_spikes", "medium", "s.perf-capture.json", sceneId="forest", spikeFrames=2),
                         finding("performance_budget.frame_spikes", "medium", "s.perf-capture.json", sceneId="boss", spikeFrames=1)],
            "result": {"capturesTotal": 1, "captures": [{"path": "s.perf-capture.json", "state": "ok", "name": "Playtest", "frames": 30, "markers": 3}]}},
        "session_stability": {
            "folder": "session_stability", "basis": "document", "files": ["s.session-stability.json"],
            "findings": [finding("session_stability.series_gap", "low", "s.session-stability.json", resourceId="open_handles")],
            "result": {"logsTotal": 1, "logs": [{"path": "s.session-stability.json", "name": "Soak", "declaredResources": 2,
                                                  "trends": {"process_memory": "growing", "open_handles": "plateau"}}]}},
        "input_sequence": {
            "folder": "input_sequence", "basis": "document", "files": ["a.input-sequence.json"],
            "findings": [finding("input_sequence.dead_zone_small", "medium", "a.input-sequence.json"),
                         finding("input_sequence.dead_zone_small", "medium", "a.input-sequence.json")],
            "result": {"found": 1, "analyzed": 1, "recordings": [{"path": "a.input-sequence.json", "name": "Calibration", "profile": "zero", "events": 5}]}},
        "audio_cues": {
            "folder": "audio_cues", "basis": "document", "files": ["s.audio-cues.json"],
            "findings": [finding("audio_cues.cue_never_covered", "high", "s.audio-cues.json", cueId="timer")],
            "result": {"logsTotal": 1, "logs": [{"path": "s.audio-cues.json", "name": "Run", "cues": [{"id": "timer", "occurrences": 1, "covered": 0}]}]}},
        "ui_contrast": {
            "folder": "ui_contrast", "basis": "document", "files": ["f.ui-contrast.json"],
            "findings": [finding("ui_contrast.text_contrast_low", "medium", "f.ui-contrast.json", elementId="label", ratioHundredths=407)],
            "file": {"screens": 4, "elements": 11, "exempt": 2}},
        "layout_stress": {
            "folder": "layout_stress", "basis": "derived", "files": ["f.layout-stress.json"],
            "findings": [finding("layout_stress.element_offscreen", "high", "f.layout-stress.json", elementId="use")],
            "file": {"layouts": 8, "elements": 30}, "rules": {"offscreen": 1, "clipped": 0}},
    },
}
PLAN = exporter_fixture.plan_runs(MINI)
BY_FOLDER = {r["folder"]: r for r in PLAN}


def api_findings(run):
    """The findings of the API for a plan run (the shape of docs/api.md: params and `location`)."""
    return [{"moduleId": run["module"], "code": f["code"], "severity": f["severity"], "params": dict(f.get("params") or {}),
             "location": {"path": f["path"], "line": None}, "evidence": {"excerpt": None}} for f in run["findings"]]


def api_document(run):
    """The result document of the module as the backend writes it: more members than the expectations list, labels inside objects."""
    module = run["module"]
    if module == "build_integrity":
        want = run["result"]
        return {"manifestState": "ok", "expected": 2, "statuses": {**want["statuses"], "skipped": 0}, "hashedBytes": 10, "groups": [], "unexpected": 0}
    if module == "performance_budget":
        return {"capturesTotal": 1, "capturesAnalyzed": 1, "thresholds": {}, "captures": [
            {"path": "s.perf-capture.json", "state": "ok", "frames": 30, "markers": 3, "durationMs": 1, "scenes": [], "capture": {"name": "Playtest", "engine": None}}]}
    if module == "session_stability":
        return {"logsTotal": 1, "logsAnalyzed": 1, "logs": [{"path": "s.session-stability.json", "state": "ok", "session": {"name": "Soak"}, "declaredResources": 2,
                                                             "resources": [{"id": "process_memory", "trend": "growing"}, {"id": "open_handles", "trend": "plateau"}]}]}
    if module == "input_sequence":
        return {"sequencesTotal": 1, "sequencesAnalyzed": 1, "sequences": [
            {"path": "a.input-sequence.json", "state": "ok", "events": 5, "recording": {"name": "Calibration", "profile": "zero"}, "controls": []}]}
    if module == "audio_cues":
        return {"logsTotal": 1, "logsAnalyzed": 1, "logs": [{"path": "s.audio-cues.json", "state": "ok", "log": {"name": "Run"}, "declaredCues": 7,
                                                             "cues": [{"id": "timer", "occurrences": 1, "covered": 0, "missed": 1}, {"id": "other", "occurrences": 0}]}]}
    if module == "ui_contrast":
        return {"exportsTotal": 1, "exports": [{"path": "f.ui-contrast.json", "state": "ok", "screens": 4, "textElements": 6, "componentElements": 3, "exemptElements": 2}]}
    return {"exportsTotal": 1, "exports": [{"path": "f.layout-stress.json", "state": "ok", "layoutsTotal": 8, "elementsTotal": 30,
                                            "byRule": {"offscreen": 1, "clipped": 0, "covered": 0}}]}


class Comparison(unittest.TestCase):
    def test_the_same_findings_in_another_order_match(self):
        a = [{"code": "x.a", "severity": "low", "params": {"n": 1}, "location": {"path": "p"}},
             {"code": "x.b", "severity": "high", "params": {}, "location": {"path": "q"}}]
        want = [finding("x.b", "high", "q"), finding("x.a", "low", "p", n=1)]
        self.assertEqual(smoke_ex.match_findings(want, a), ([], []))

    def test_a_missing_and_an_unexpected_finding_are_each_named(self):
        got = [{"code": "x.a", "severity": "low", "params": {"n": 2}, "location": {"path": "p"}}]
        lines = smoke_ex.finding_problems([finding("x.a", "low", "p", n=1)], got)
        self.assertEqual(lines, ['missing: x.a [low] p {"n":1}', 'unexpected: x.a [low] p {"n":2}'])

    def test_each_member_of_a_finding_counts_code_severity_path_and_the_listed_params(self):
        base = {"code": "x.a", "severity": "low", "params": {"n": 1, "other": 9}, "location": {"path": "p"}}
        want = finding("x.a", "low", "p", n=1)
        self.assertTrue(smoke_ex.finding_matches(want, base))  # an unlisted param is not checked
        for change in ({"code": "x.b"}, {"severity": "high"}, {"location": {"path": "q"}}, {"location": None}, {"params": {"other": 9}}, {"params": {"n": "1"}},
                       {"params": {"n": True}}):
            with self.subTest(change=change):
                self.assertFalse(smoke_ex.finding_matches(want, {**base, **change}))

    def test_a_count_is_part_of_the_multiset(self):
        one = [{"code": "x.a", "severity": "low", "params": {}, "location": {"path": "p"}}]
        self.assertEqual(len(smoke_ex.match_findings([finding("x.a", "low", "p")] * 2, one)[0]), 1)
        self.assertEqual(len(smoke_ex.match_findings([finding("x.a", "low", "p")], one * 2)[1]), 1)

    def test_an_expectation_with_few_params_never_takes_the_finding_another_one_needs(self):
        a = {"code": "x.a", "severity": "low", "params": {"n": 1}, "location": {"path": "p"}}
        b = {"code": "x.a", "severity": "low", "params": {"n": 2}, "location": {"path": "p"}}
        loose, exact = finding("x.a", "low", "p"), finding("x.a", "low", "p", n=1)
        self.assertEqual(smoke_ex.match_findings([loose, exact], [a, b]), ([], []))
        self.assertEqual(smoke_ex.match_findings([exact, loose], [a, b]), ([], []))

    def test_the_result_is_read_in_the_words_of_the_expectations(self):
        for run in PLAN:
            with self.subTest(run=run["name"]):
                self.assertEqual(smoke_ex.result_problems(run, run["module"], api_document(run)), [])

    def test_a_value_a_member_a_type_and_an_entry_of_the_result_that_differ_are_reported(self):
        run = BY_FOLDER["performance_budget"]
        for label, mutate, text in (
            ("value", lambda d: d["captures"][0].__setitem__("frames", 31), "frames is 31 instead of 30"),
            ("member", lambda d: d["captures"][0].pop("markers"), "markers is missing"),
            ("type", lambda d: d["captures"][0].__setitem__("frames", True), "frames is true instead of 30"),
            ("label", lambda d: d["captures"][0]["capture"].__setitem__("name", "Other"), "name is \"Other\""),
            ("entry", lambda d: d["captures"][0].__setitem__("path", "t.json"), "no entry with path 's.perf-capture.json'"),
            ("total", lambda d: d.__setitem__("capturesTotal", 2), "capturesTotal is 2"),
        ):
            with self.subTest(label=label):
                document = copy.deepcopy(api_document(run))
                mutate(document)
                problems = smoke_ex.result_problems(run, "performance_budget", document)
                self.assertTrue(any(text in p for p in problems), problems)

    def test_the_trend_of_each_resource_the_renamed_members_and_the_cue_by_id_are_compared(self):
        run = BY_FOLDER["session_stability"]
        document = api_document(run)
        document["logs"][0]["resources"][1]["trend"] = "growing"
        self.assertEqual(smoke_ex.result_problems(run, "session_stability", document), ['result.logs[path=s.session-stability.json].trends.open_handles is "growing" instead of "plateau"'])
        run = BY_FOLDER["input_sequence"]
        document = api_document(run)
        document["sequencesAnalyzed"] = 0
        self.assertEqual(smoke_ex.result_problems(run, "input_sequence", document), ["result.analyzed is 0 instead of 1"])
        run = BY_FOLDER["audio_cues"]
        document = api_document(run)
        document["logs"][0]["cues"].reverse()  # the order of the cues is the backend's, an id finds its entry
        self.assertEqual(smoke_ex.result_problems(run, "audio_cues", document), [])
        document["logs"][0]["cues"][1]["covered"] = 1
        self.assertEqual(len(smoke_ex.result_problems(run, "audio_cues", document)), 1)

    def test_the_facts_of_a_file_are_the_counts_of_its_export_entry(self):
        run = BY_FOLDER["ui_contrast"]
        document = api_document(run)
        self.assertEqual(smoke_ex.file_facts("ui_contrast", document), {"file": {"screens": 4, "elements": 11, "exempt": 2}})
        document["exports"][0]["exemptElements"] = 3
        self.assertEqual(len(smoke_ex.result_problems(run, "ui_contrast", document)), 2)  # exempt and elements both move
        run = BY_FOLDER["layout_stress"]
        document = api_document(run)
        document["exports"][0]["byRule"]["offscreen"] = 2
        self.assertEqual(smoke_ex.result_problems(run, "layout_stress", document), ["rules.offscreen is 2 instead of 1"])
        document["exports"] = []
        self.assertEqual(len(smoke_ex.result_problems(run, "layout_stress", document)), 2)  # file and rules have nowhere to be read from
        document["exports"] = [{"layoutsTotal": 1}, {"layoutsTotal": 2}]
        self.assertEqual(len(smoke_ex.result_problems(run, "layout_stress", document)), 2)

    def test_a_list_that_is_shorter_or_not_a_list_is_reported_and_a_scalar_list_is_equal_or_not(self):
        problems = []
        smoke_ex.subset_problems([{"a": 1}], [{"a": 1}, {"a": 2}], "x", problems)
        self.assertEqual(problems, ["x[1] is missing"])
        problems = []
        smoke_ex.subset_problems({"a": 1}, [1], "x", problems)
        smoke_ex.subset_problems([1, 2], [1, 3], "y", problems)
        smoke_ex.subset_problems(3, {"a": 1}, "z", problems)
        self.assertEqual(len(problems), 3, problems)


def fake_backend(faults=frozenset(), calls=None, folder_name="exporters"):
    runs = {}
    calls = calls if calls is not None else []

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"

        def log_message(self, *args):
            pass

        def send(self, status, body=None):
            payload = b"" if body is None else json.dumps(body).encode()
            self.send_response(status)
            self.send_header("Cache-Control", "no-cache" if "cache" in faults and self.path.endswith("/result") else "no-store")
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def error(self, status, code):
            return self.send(status, {"code": code, "params": {}})

        def route(self, method):
            split = urllib.parse.urlsplit(self.path)
            path = split.path
            calls.append(f"{method} {path}")
            if self.headers.get("Authorization") != f"Bearer {TOKEN}":
                return self.error(401, "auth.token_missing")
            size = int(self.headers.get("Content-Length") or 0)
            body = json.loads(self.rfile.read(size)) if size else None
            if (method, path) == ("GET", f"{API}/health"):
                return self.send(200, {"status": "up"})
            if (method, path) == ("POST", f"{API}/projects"):
                return self.send(201, {"id": "p1"})
            if (method, path) == ("DELETE", f"{API}/projects/p1"):
                return self.error(500, "internal.error") if "project_not_deleted" in faults else self.send(204)
            if (method, path) == ("POST", f"{API}/projects/p1/runs"):
                folder = body["input"]["path"].rsplit("/", 1)[-1]
                if body["input"]["path"] != f"/samples/{folder_name}/{folder}" or folder not in BY_FOLDER or body["input"]["kind"] != "folder":
                    return self.error(422, "input.not_found")
                if body["moduleIds"] != [BY_FOLDER[folder]["module"]]:
                    return self.error(422, "run.module_unknown")
                run_id = f"r{len(runs) + 1}"
                runs[run_id] = BY_FOLDER[folder]
                return self.send(202, {"id": run_id, "status": "queued"})
            match = re.match(r"^/api/v1/runs/(r[0-9]+)(/.*)?$", path)
            if not match or match.group(1) not in runs:
                return self.error(404, "resource.not_found")
            run_id, rest, run = match.group(1), match.group(2) or "", runs[match.group(1)]
            module = run["module"]
            if method == "DELETE" and rest == "":
                return self.send(204)
            if method == "GET" and rest == "":
                if "run_failed" in faults:
                    return self.send(200, {"id": run_id, "status": "failed", "modules": []})
                rows = [{"moduleId": "core", "status": "completed", "findings": 0, "hasResult": False}]
                for other in exporter_fixture.MODULES:
                    status = "completed" if other == module else "skipped"
                    if "other_runs" in faults and other == "audio_cues" and module != other:
                        status = "completed"
                    if "module_skipped" in faults and other == module:
                        status = "skipped"
                    rows.append({"moduleId": other, "status": status, "findings": 0, "hasResult": status == "completed" and "no_result" not in faults})
                return self.send(200, {"id": run_id, "status": "completed", "modules": rows})
            if method == "GET" and rest == "/findings":
                items = api_findings(run)
                if "missing_finding" in faults and module == "performance_budget":
                    items = items[1:]
                if "wrong_param" in faults and module == "performance_budget":
                    items[0]["params"]["spikeFrames"] = 3
                if "extra_finding" in faults and module == "audio_cues":
                    items.append({**items[0], "code": "audio_cues.cue_not_exercised"})
                if "invalid_finding" in faults and module == "audio_cues":
                    items.append({**items[0], "code": "audio_cues.log_invalid"})
                if "core_finding" in faults and module == "ui_contrast":
                    items.append({**items[0], "moduleId": "core", "code": "core.entry_skipped"})
                if "wrong_path" in faults and module == "session_stability":
                    items[0]["location"]["path"] = "other.json"
                items = [{"id": f"f{n}", "runId": run_id, **item} for n, item in enumerate(items)]
                return self.send(200, {"items": items, "total": len(items), "limit": 200, "offset": 0})
            if method == "GET" and rest == f"/modules/{module}/result":
                document = api_document(run)
                if "wrong_result" in faults and module == "layout_stress":
                    document["exports"][0]["byRule"]["offscreen"] = 2
                if "wrong_build_result" in faults and run["name"] == "build_integrity/tampered":
                    document["statuses"]["missing"] = 0
                return self.send(200, {"runId": run_id, "moduleId": module, "schema": f"{module}.summary/{2 if 'wrong_schema' in faults else 1}", "document": document})
            return self.error(404, "resource.not_found")

        def do_GET(self):
            self.route("GET")

        def do_POST(self):
            self.route("POST")

        def do_DELETE(self):
            self.route("DELETE")

    return Handler


def run_flow(faults=frozenset(), expectations=MINI, calls=None, make_folders=True, tree="godot"):
    folder_name = smoke_ex.TREES[tree][0]
    command = {"godot": "exporters", "godot3": "exporters-godot3", "unreal": "exporters-unreal", "renpy": "exporters-renpy", "monogame": "exporters-monogame", "fna": "exporters-fna"}[tree]
    with tempfile.TemporaryDirectory() as folder, Server(fake_backend(faults, calls, folder_name)) as server:
        root = Path(folder) / folder_name
        root.mkdir()
        if expectations is not None:
            (root / "expectations.json").write_text(json.dumps(expectations), encoding="utf-8")
            if make_folders:
                for run in exporter_fixture.plan_runs(MINI):
                    (root / run["folder"]).mkdir()
        env = {"SHIPCHECK_SESSION_TOKEN": TOKEN, "SMOKE_BACKEND_URL": server.url, "SMOKE_SAMPLES_DIR": folder,
               "SMOKE_RUN_TIMEOUT_S": "30", "SMOKE_START_TIMEOUT_S": "0"}
        out, err = io.StringIO(), io.StringIO()
        code = smoke.main([command], env, io.StringIO(), out, err, sleep=lambda s: None)
        return code, out.getvalue(), err.getvalue()


class Flow(unittest.TestCase):
    def assert_fails(self, faults, check, **kwargs):
        code, out, err = run_flow(frozenset(faults), **kwargs)
        self.assertEqual(code, 1, out)
        self.assertTrue(any(name.startswith(check) for name in failed_names(out)), f"{check} not in {failed_names(out)}\n{out}")
        self.assertNotIn(TOKEN, out + err)
        return out

    def test_the_whole_round_trip_passes_against_a_fake_that_follows_the_contract(self):
        calls = []
        code, out, err = run_flow(calls=calls)
        self.assertEqual((code, err), (0, ""), out)
        self.assertEqual(failed_names(out), [])
        self.assertEqual(len(re.findall(r"(?m)^ok   ex\.run\[", out)), 8)
        for name in ("ex.fixture", "ex.project", "ex.cleanup", "ex.no_store", "ex.run[build_integrity/clean]", "ex.run[build_integrity/tampered]",
                     "ex.run[layout_stress]"):
            self.assertRegex(out, rf"(?m)^ok   {re.escape(name)}")
        self.assertIn("basis derived, not yet backend-confirmed", out)
        self.assertEqual(calls[-1], f"DELETE {API}/projects/p1")
        self.assertNotIn(TOKEN, out)

    def test_the_godot3_tree_runs_the_same_round_trip_from_its_own_folder_with_its_own_check_names_and_project(self):
        # X26: /samples/exporters-godot3, smoke.py exporters-godot3, ex3.* checks, never the ex.* ones
        calls = []
        code, out, err = run_flow(calls=calls, tree="godot3")
        self.assertEqual((code, err), (0, ""), out)
        self.assertEqual(len(re.findall(r"(?m)^ok   ex3\.run\[", out)), 8)
        for name in ("ex3.fixture", "ex3.project", "ex3.cleanup", "ex3.no_store", "ex3.run[build_integrity/tampered]", "ex3.run[layout_stress]"):
            self.assertRegex(out, rf"(?m)^ok   {re.escape(name)}")
        self.assertNotRegex(out, r"(?m)^ok   ex\.")
        self.assertIn("/samples/exporters-godot3", out)
        self.assertEqual(calls[-1], f"DELETE {API}/projects/p1")

    def test_the_unreal_tree_runs_the_scripted_round_trip_from_its_own_folder_and_says_scripted(self):
        # X27: /samples/exporters-unreal, smoke.py exporters-unreal, exu.* checks, never the ex.* or ex3.* ones
        calls = []
        code, out, err = run_flow(calls=calls, tree="unreal")
        self.assertEqual((code, err), (0, ""), out)
        self.assertEqual(len(re.findall(r"(?m)^ok   exu\.run\[", out)), 8)
        for name in ("exu.fixture", "exu.project", "exu.cleanup", "exu.no_store", "exu.run[build_integrity/tampered]", "exu.run[layout_stress]"):
            self.assertRegex(out, rf"(?m)^ok   {re.escape(name)}")
        self.assertNotRegex(out, r"(?m)^ok   ex3?\.")
        self.assertIn("/samples/exporters-unreal", out)
        self.assertEqual(len(re.findall(r"(?m)^ok   exu\.run\[.*: the findings and the result of the scripted fixture", out)), 8)
        self.assertIn("the scripted fixture of /samples/exporters-unreal", out)
        self.assertEqual(calls[-1], f"DELETE {API}/projects/p1")

    def test_the_unreal_tree_fails_on_a_wrong_finding_and_on_a_missing_fixture_and_never_reads_the_other_trees(self):
        out = self.assert_fails({"missing_finding"}, "exu.run[performance_budget]", tree="unreal")
        self.assertIn("missing:", out)
        calls = []
        out = self.assert_fails(set(), "exu.fixture", expectations=None, calls=calls, tree="unreal")
        self.assertNotIn(f"POST {API}/projects", calls)
        self.assertIn("/samples/exporters-unreal", out)
        with tempfile.TemporaryDirectory() as folder:  # a volume that holds the two other trees only
            for other in ("exporters", "exporters-godot3"):
                root = Path(folder) / other
                root.mkdir()
                (root / "expectations.json").write_text(json.dumps(MINI), encoding="utf-8")
                for run in exporter_fixture.plan_runs(MINI):
                    (root / run["folder"]).mkdir()
            with Server(fake_backend()) as server:
                env = {"SHIPCHECK_SESSION_TOKEN": TOKEN, "SMOKE_BACKEND_URL": server.url, "SMOKE_SAMPLES_DIR": folder,
                       "SMOKE_RUN_TIMEOUT_S": "30", "SMOKE_START_TIMEOUT_S": "0"}
                out = io.StringIO()
                self.assertEqual(smoke.main(["exporters-unreal"], env, io.StringIO(), out, io.StringIO(), sleep=lambda s: None), 1)
                self.assertTrue(failed_names(out.getvalue())[0].startswith("exu.fixture"))

    @staticmethod
    def five_modules():
        """X28: the shape of the Ren'Py fixture, five fed modules and `notFed` for the other two (EX-43)."""
        data = copy.deepcopy(MINI)
        for left in ("performance_budget", "input_sequence"):
            data["modules"].pop(left)
        data["notFed"] = {"performance_budget": "no frame cost (EX-43)", "input_sequence": "no gamepad axes (EX-43)"}
        return data

    def test_the_renpy_tree_runs_six_runs_from_its_own_folder_with_exr_checks_and_says_its_name(self):
        # X28: /samples/exporters-renpy, smoke.py exporters-renpy, exr.* checks; five modules fed, so 6 runs and not 8
        calls = []
        code, out, err = run_flow(calls=calls, expectations=self.five_modules(), tree="renpy")
        self.assertEqual((code, err), (0, ""), out)
        self.assertEqual(len(re.findall(r"(?m)^ok   exr\.run\[", out)), 6)
        for name in ("exr.fixture", "exr.project", "exr.cleanup", "exr.no_store", "exr.run[build_integrity/clean]", "exr.run[build_integrity/tampered]", "exr.run[layout_stress]"):
            self.assertRegex(out, rf"(?m)^ok   {re.escape(name)}")
        self.assertNotRegex(out, r"(?m)^ok   ex[0-9u]?\.")
        self.assertNotIn("exr.run[performance_budget]", out)
        self.assertNotIn("exr.run[input_sequence]", out)
        self.assertIn("6 runs in the Ren'Py fixture of /samples/exporters-renpy, 5 modules", out)
        self.assertEqual(calls.count(f"POST {API}/projects/p1/runs"), 6)
        self.assertEqual(calls[-1], f"DELETE {API}/projects/p1")

    def test_the_renpy_tree_fails_on_a_wrong_finding_a_wrong_plan_and_a_missing_fixture(self):
        out = self.assert_fails({"extra_finding"}, "exr.run[audio_cues]", expectations=self.five_modules(), tree="renpy")
        self.assertIn("unexpected:", out)
        calls = []
        out = self.assert_fails(set(), "exr.fixture", expectations=None, calls=calls, tree="renpy")
        self.assertNotIn(f"POST {API}/projects", calls)
        self.assertIn("/samples/exporters-renpy", out)
        # the seven modules with no notFed are not a Ren'Py fixture shape that shrank by accident: a missing module is refused
        short = self.five_modules()
        del short["notFed"]
        out = self.assert_fails(set(), "exr.fixture", expectations=short, tree="renpy")
        self.assertIn("may leave out exactly", out)
        # X28 review: the smoke enforces the tree's own policy as well, so a Godot fixture with notFed fails exr.fixture's twin ex.fixture
        out = self.assert_fails(set(), "ex.fixture", expectations=self.five_modules(), tree="godot")
        self.assertIn("may leave out exactly []", out)
        out = self.assert_fails(set(), "exr.fixture", expectations=dict(self.five_modules(), notFed={"audio_cues": "x", "input_sequence": "y"}), tree="renpy")
        self.assertIn("may leave out exactly", out)

    def test_the_monogame_tree_runs_six_runs_from_its_own_folder_with_exm_checks(self):
        # X29: /samples/exporters-monogame, smoke.py exporters-monogame, exm.* checks; the two UI formats are in notFed
        data = copy.deepcopy(MINI)
        for left in ("ui_contrast", "layout_stress"):
            data["modules"].pop(left)
        data["notFed"] = {"ui_contrast": "no marks API yet (E53)", "layout_stress": "no marks API yet (E53)"}
        calls = []
        code, out, err = run_flow(calls=calls, expectations=data, tree="monogame")
        self.assertEqual((code, err), (0, ""), out)
        self.assertEqual(len(re.findall(r"(?m)^ok   exm\.run\[", out)), 6)
        self.assertNotRegex(out, r"(?m)^ok   ex[0-9ur]?\.")
        self.assertIn("6 runs in the MonoGame fixture of /samples/exporters-monogame, 5 modules", out)
        self.assertEqual(calls.count(f"POST {API}/projects/p1/runs"), 6)
        out = self.assert_fails({"extra_finding"}, "exm.run[audio_cues]", expectations=data, tree="monogame")
        self.assertIn("unexpected:", out)
        out = self.assert_fails(set(), "exm.fixture", expectations=MINI, tree="monogame")
        self.assertIn("may leave out exactly ['layout_stress', 'ui_contrast']", out)

    def test_the_fna_tree_runs_six_runs_from_its_own_folder_with_exf_checks(self):
        # X30: /samples/exporters-fna, smoke.py exporters-fna, exf.* checks
        data = copy.deepcopy(MINI)
        for left in ("ui_contrast", "layout_stress"):
            data["modules"].pop(left)
        data["notFed"] = {"ui_contrast": "no marks API yet (E53)", "layout_stress": "no marks API yet (E53)"}
        code, out, err = run_flow(expectations=data, tree="fna")
        self.assertEqual((code, err), (0, ""), out)
        self.assertEqual(len(re.findall(r"(?m)^ok   exf\.run\[", out)), 6)
        self.assertIn("6 runs in the FNA fixture of /samples/exporters-fna, 5 modules", out)
        out = self.assert_fails({"extra_finding"}, "exf.run[audio_cues]", expectations=data, tree="fna")
        self.assertIn("unexpected:", out)
        out = self.assert_fails(set(), "exf.fixture", expectations=MINI, tree="fna")
        self.assertIn("may leave out exactly ['layout_stress', 'ui_contrast']", out)

    def test_the_godot3_tree_fails_like_the_first_one_on_a_wrong_finding_and_on_a_missing_fixture(self):
        out = self.assert_fails({"missing_finding"}, "ex3.run[performance_budget]", tree="godot3")
        self.assertIn("missing:", out)
        calls = []
        out = self.assert_fails(set(), "ex3.fixture", expectations=None, calls=calls, tree="godot3")
        self.assertNotIn(f"POST {API}/projects", calls)
        self.assertIn("/samples/exporters-godot3", out)

    def test_the_godot3_check_never_reads_the_folder_of_the_first_tree(self):
        # a volume that holds only the Godot 4 import: the Godot 3 check fails instead of running on it
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder) / "exporters"
            root.mkdir()
            (root / "expectations.json").write_text(json.dumps(MINI), encoding="utf-8")
            for run in exporter_fixture.plan_runs(MINI):
                (root / run["folder"]).mkdir()
            with Server(fake_backend()) as server:
                env = {"SHIPCHECK_SESSION_TOKEN": TOKEN, "SMOKE_BACKEND_URL": server.url, "SMOKE_SAMPLES_DIR": folder,
                       "SMOKE_RUN_TIMEOUT_S": "30", "SMOKE_START_TIMEOUT_S": "0"}
                out = io.StringIO()
                self.assertEqual(smoke.main(["exporters-godot3"], env, io.StringIO(), out, io.StringIO(), sleep=lambda s: None), 1)
                self.assertTrue(failed_names(out.getvalue())[0].startswith("ex3.fixture"))

    def test_a_finding_that_is_missing_has_a_wrong_param_a_wrong_path_or_is_not_expected_fails_with_its_own_line(self):
        out = self.assert_fails({"missing_finding"}, "ex.run[performance_budget]")
        self.assertIn("       - missing: performance_budget.frame_spikes [medium] s.perf-capture.json", out)
        out = self.assert_fails({"wrong_param"}, "ex.run[performance_budget]")
        self.assertRegex(out, r"missing: performance_budget\.frame_spikes .*\n.*unexpected: performance_budget\.frame_spikes")
        self.assert_fails({"wrong_path"}, "ex.run[session_stability]")
        out = self.assert_fails({"extra_finding"}, "ex.run[audio_cues]")
        self.assertIn("unexpected: audio_cues.cue_not_exercised", out)

    def test_an_invalid_finding_or_a_core_finding_is_named_as_such(self):
        out = self.assert_fails({"invalid_finding"}, "ex.run[audio_cues]")
        self.assertIn("core, invalid or not analyzed findings: audio_cues:audio_cues.log_invalid", out)
        out = self.assert_fails({"core_finding"}, "ex.run[ui_contrast]")
        self.assertIn("core:core.entry_skipped", out)

    def test_a_wrong_result_or_schema_or_rows_fail_and_every_mismatch_is_listed(self):
        out = self.assert_fails({"wrong_result"}, "ex.run[layout_stress]")
        self.assertIn("rules.offscreen is 2 instead of 1", out)
        self.assertIn("(basis derived, not yet backend-confirmed)", out)
        self.assert_fails({"wrong_build_result"}, "ex.run[build_integrity/tampered]")
        self.assert_fails({"wrong_schema"}, "ex.run[build_integrity/clean]")
        out = self.assert_fails({"module_skipped"}, "ex.run[audio_cues]")
        self.assertIn("module audio_cues is 'skipped', not completed", out)
        self.assert_fails({"no_result"}, "ex.run[audio_cues]")
        out = self.assert_fails({"other_runs"}, "ex.run[ui_contrast]")
        self.assertIn("module audio_cues is 'completed', not skipped", out)

    def test_a_failed_run_fails_its_check_and_the_project_is_still_deleted(self):
        calls = []
        self.assert_fails({"run_failed"}, "ex.run[build_integrity/clean]", calls=calls)
        self.assertEqual(calls[-1], f"DELETE {API}/projects/p1")

    def test_no_store_and_the_cleanup_are_checked(self):
        self.assert_fails({"cache"}, "ex.no_store")
        self.assert_fails({"project_not_deleted"}, "ex.cleanup")

    def test_without_the_fixture_the_flow_says_so_and_stops_before_a_project_exists(self):
        calls = []
        out = self.assert_fails(set(), "ex.fixture", expectations=None, calls=calls)
        self.assertNotIn(f"POST {API}/projects", calls)
        self.assertIn("make smoke-exporters", out)
        out = self.assert_fails(set(), "ex.fixture", make_folders=False)
        self.assertIn("no folder for", out)

    def test_every_run_is_limited_to_its_module_and_the_build_runs_twice(self):
        calls = []
        run_flow(calls=calls)
        self.assertEqual(len([c for c in calls if c == f"POST {API}/projects/p1/runs"]), 8)

    def test_a_usage_error_names_the_command(self):
        out, err = io.StringIO(), io.StringIO()
        self.assertEqual(smoke.main(["exporters", "--x"], {"SHIPCHECK_SESSION_TOKEN": TOKEN}, io.StringIO(), out, err), 2)
        self.assertIn("exporters", err.getvalue())

    def test_expectations_without_what_a_module_must_state_fail_instead_of_passing_for_nothing(self):
        for module, key in (("performance_budget", "result"), ("session_stability", "result"), ("input_sequence", "result"), ("audio_cues", "result"),
                            ("ui_contrast", "file"), ("layout_stress", "file"), ("layout_stress", "rules")):
            with self.subTest(module=module, key=key):
                run = dict(BY_FOLDER[module])
                run[key] = None
                problems = smoke_ex.result_problems(run, module, api_document(run))
                self.assertIn(f"the expectations have no {key} for {module}", problems)
        run = dict(BY_FOLDER["build_integrity"], result=None)
        self.assertEqual(smoke_ex.result_problems(run, "build_integrity", api_document(BY_FOLDER["build_integrity"])), ["the expectations have no result for build_integrity"])

    def test_a_finding_expectation_without_code_severity_or_path_is_a_mismatch_not_a_crash(self):
        got = [{"code": "x.a", "severity": "low", "params": {}, "location": {"path": "p"}}]
        for member in ("code", "severity", "path"):
            with self.subTest(member=member):
                broken = finding("x.a", "low", "p")
                del broken[member]
                missing, unexpected = smoke_ex.match_findings([broken], got)
                self.assertEqual((len(missing), len(unexpected)), (1, 1) if member != "path" else (1, 1))
                self.assertEqual(len(smoke_ex.finding_problems([broken], got)), 2)

    def test_a_plan_that_is_not_eight_runs_stops_the_flow_before_a_project_exists(self):
        smaller = json.loads(json.dumps(MINI))
        del smaller["modules"]["layout_stress"]
        calls = []
        out = self.assert_fails(set(), "ex.fixture", expectations=smaller, calls=calls)
        self.assertNotIn(f"POST {API}/projects", calls)
        self.assertIn("not exactly", out)

    def test_the_comparison_never_changes_an_expectation(self):
        before = json.dumps(MINI, sort_keys=True)
        run_flow({"wrong_result"})
        self.assertEqual(json.dumps(MINI, sort_keys=True), before)


ROOT = Path(__file__).resolve().parents[2]


class Wiring(unittest.TestCase):
    """The make targets, the container the import runs in and the workflow that runs them (the logic itself is tested above)."""

    def test_the_root_makefile_includes_the_targets_and_keeps_them_out_of_the_default_smoke(self):
        make = (ROOT / "Makefile").read_text(encoding="utf-8")
        self.assertIn("include infra/exporters.mk\n", make)
        smoke = re.search(r"(?m)^smoke: up\n\t@\$\(MAKE\) -k --no-print-directory (.*)$", make).group(1)
        self.assertNotIn("exporters", smoke, "the default smoke needs no Godot image")
        self.assertIn('if command in ("exporters", "exporters-godot3", "exporters-unreal", "exporters-renpy", "exporters-monogame", "exporters-fna") and not flags:', (ROOT / "infra" / "scripts" / "smoke.py").read_text(encoding="utf-8"))

    def test_the_targets_run_the_fixture_then_the_import_then_the_check_and_start_the_stack_first(self):
        text = (ROOT / "infra" / "exporters.mk").read_text(encoding="utf-8")
        self.assertRegex(text, r"(?m)^smoke-exporters: up\n\t@status=0; checks=\"\"; \\\n\tfor tree in \"\" -godot3 -unreal -renpy -monogame -fna; do \\\n"
                               r"\t\tif \$\(MAKE\) --no-print-directory exporters-fixture\$\$tree && \$\(MAKE\) --no-print-directory exporters-import\$\$tree; then checks=\"\$\$checks exporters-check\$\$tree\"; else status=1; fi; \\\n"
                               r"\tdone; \\\n\tfor check in \$\$checks; do \$\(MAKE\) --no-print-directory \$\$check \|\| status=1; done; \\\n\texit \$\$status$")
        self.assertNotRegex(text, r"(?m)^\t@\$\(MAKE\) --no-print-directory exporters-(fixture|import)\S*$")  # a bare step would end the smoke before the other trees are checked
        self.assertIn("-C exporters fixture", text)
        self.assertRegex(text, r"(?m)^exporters-check:\n\t@\$\(SMOKE\) exporters$")
        self.assertIn("--entrypoint python infra-samples -I -B /repo/infra/scripts/exporter_fixture.py", text)  # isolated, no bytecode
        self.assertIn("exporter_fixture.py import /samples/exporters", text)
        self.assertIn(".PHONY: exporters-fixture exporters-import exporters-check exporters-fixture-godot3 exporters-import-godot3 exporters-check-godot3 exporters-fixture-unreal exporters-import-unreal exporters-check-unreal exporters-fixture-renpy exporters-import-renpy exporters-check-renpy exporters-fixture-monogame exporters-import-monogame exporters-check-monogame exporters-fixture-fna exporters-import-fna exporters-check-fna smoke-exporters", text)
        # X26: the second tree has the same three steps, its own folder in the volume and its own smoke command
        self.assertIn("-C exporters fixture-godot3", text)
        self.assertRegex(text, r"(?m)^exporters-check-godot3:\n\t@\$\(SMOKE\) exporters-godot3$")
        self.assertIn("exporter_fixture.py import /samples/exporters-godot3", text)
        # X27: the third tree, the scripted Unreal fixture
        self.assertIn("-C exporters fixture-unreal", text)
        self.assertRegex(text, r"(?m)^exporters-check-unreal:\n\t@\$\(SMOKE\) exporters-unreal$")
        self.assertIn("exporter_fixture.py import /samples/exporters-unreal", text)
        self.assertIn("SCRIPTED", text)
        # X28: the fourth tree, the Ren'Py fixture written in the real engine
        self.assertIn("-C exporters fixture-renpy", text)
        self.assertRegex(text, r"(?m)^exporters-check-renpy:\n\t@\$\(SMOKE\) exporters-renpy$")
        self.assertIn("exporter_fixture.py import /samples/exporters-renpy", text)
        # X29: the fifth tree, the MonoGame fixture written inside a real MonoGame game
        self.assertIn("-C exporters fixture-monogame", text)
        self.assertRegex(text, r"(?m)^exporters-check-monogame:\n\t@\$\(SMOKE\) exporters-monogame$")
        self.assertIn("exporter_fixture.py import /samples/exporters-monogame", text)
        # X30: the sixth tree, the FNA fixture written inside a real FNA game
        self.assertIn("-C exporters fixture-fna", text)
        self.assertRegex(text, r"(?m)^exporters-check-fna:\n\t@\$\(SMOKE\) exporters-fna$")
        self.assertIn("exporter_fixture.py import /samples/exporters-fna", text)
        self.assertNotRegex(text, r"docker (system|volume) prune|rm -rf|--remove-orphans| -v ")

    def test_a_failed_host_tar_cannot_pass_the_import(self):
        text = (ROOT / "infra" / "exporters.mk").read_text(encoding="utf-8")
        self.assertIn("{ tar cf - -C $(EXPORTERS_FIXTURE_GODOT3) . || { echo \"exporters-import-godot3: tar failed\" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE)", text)
        self.assertIn("{ tar cf - -C $(EXPORTERS_FIXTURE_RENPY) . || { echo \"exporters-import-renpy: tar failed\" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE)", text)
        self.assertIn("{ tar cf - -C $(EXPORTERS_FIXTURE_MONOGAME) . || { echo \"exporters-import-monogame: tar failed\" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE)", text)
        self.assertIn("{ tar cf - -C $(EXPORTERS_FIXTURE_FNA) . || { echo \"exporters-import-fna: tar failed\" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE)", text)
        self.assertIn("{ tar cf - -C $(EXPORTERS_FIXTURE_UNREAL) . || { echo \"exporters-import-unreal: tar failed\" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE)", text)
        self.assertIn("{ tar cf - -C $(EXPORTERS_FIXTURE) . || { echo \"exporters-import: tar failed\" >&2; printf 'TAR-FAILED'; }; } | $(COMPOSE)", text)
        self.assertIn('"TAR-FAILED"'.strip('"'), text)

    def test_the_import_runs_in_the_samples_container_which_has_no_network_and_a_read_only_root(self):
        compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        block = compose.split("  infra-samples:\n")[1].split("\n  # ")[0]
        for needle in ("network_mode: none", "read_only: true", 'user: "65534:65534"', "cap_drop: [ALL]"):
            self.assertIn(needle, block)
        self.assertIn("source: ./infra", block)
        self.assertNotIn("exporters", block, "the fixture reaches the container as a stream, not as a mount of the exporters lane")

    def test_the_smoke_container_reads_the_volume_read_only_and_the_samples_script_leaves_the_folder_alone(self):
        compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        smoke_block = compose.split("  infra-smoke:\n")[1].split("\nvolumes:")[0]
        self.assertRegex(smoke_block, r"source: samples\n\s+target: /samples\n\s+read_only: true")
        import samples  # the folder is not one of what `make samples` replaces or verifies
        self.assertNotIn("exporters", samples.OWN)

    def test_the_stack_workflow_runs_it_between_the_smoke_and_the_electron_run_and_starts_on_the_exporters(self):
        text = (ROOT / ".github" / "workflows" / "stack.yml").read_text(encoding="utf-8")
        self.assertIn("run: make -k up smoke smoke-exporters smoke-external EXTERNAL=1\n", text)
        self.assertEqual(text.count("      - 'exporters/**'\n"), 2)


if __name__ == "__main__":
    unittest.main()
