"""Tests of the end-to-end run of task X8 (`make e2e`, `make samples-export`): the Input Sequence recordings of
infra/scripts/samples.py against docs/input-sequence.md section 8, the plan that the UI test compares the page with
(`samples.e2e_plan()`, written to samples.json) against the samples and the document, the preconditions of
infra/scripts/e2e.sh against a stand-in `docker`, and the files of the run (Compose service, image, entry script,
Makefile wiring). Nothing here needs Docker or a browser; the run itself is `make e2e`. Run with `make test-infra`.
"""
import collections
import hashlib
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import samples  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
DOC = (ROOT / "docs" / "input-sequence.md").read_text(encoding="utf-8")
E2E = ROOT / "infra" / "e2e"
SCRIPT = ROOT / "infra" / "scripts" / "e2e.sh"
SPEC = (E2E / "tests" / "e2e.spec.ts").read_text(encoding="utf-8")
SUPPORT = (E2E / "tests" / "support.ts").read_text(encoding="utf-8")


def section(start, end):
    return DOC.split(start, 1)[1].split(end, 1)[0]


class RecordingsOfTheDocument(unittest.TestCase):
    """docs/input-sequence.md 8.1 and 8.2: the generated sessions are the ones the document describes."""

    def test_the_table_of_files_is_the_one_of_the_script(self):
        rows = re.findall(r"(?m)^\| `([^`]+)` \(profile `([^`]+)`\) \| (\d+) \| `([0-9a-f]{64})` \| (\d+) / (\d+) \|$", section("### 8.2", "### 8.3"))
        self.assertEqual([(r[1]) for r in rows], ["complete", "a", "b"])
        for name, profile, size, digest, events, applied in rows:
            with self.subTest(profile=profile):
                spans = {"complete": 67732, "a": 58132, "b": 67830}
                self.assertEqual(samples.IS_DOC_FILES[profile], (int(size), digest, int(events), int(applied), spans[profile]))
                data = samples.is_session(profile)[0]
                self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (int(size), digest))
                self.assertIn(name.split("(")[0], name)

    def test_the_profiles_are_the_table_of_the_document(self):
        rows = re.findall(r"(?m)^\| `(complete|a|b)` \| `([^`]+)` \| (\d+) \| (\d+) \| (\d+) \| (\d+) \| (\d+) \| (\d+) \| (\d+) \| (\d+) \| ([^|]+) \|$",
                          section("A session is described by a **profile**", "```text"))
        self.assertEqual(len(rows), 3)
        for row in rows:
            label, numbers, unanswered = row[1], tuple(int(n) for n in row[2:10]), row[10].strip()
            want = () if unanswered == "none" else tuple(int(n) for n in re.findall(r"\d+", unanswered.replace("(0-based)", "")))
            self.assertEqual(samples.IS_PROFILES[row[0]], (label, *numbers, want), row[0])

    def test_the_first_and_last_rows_are_the_ones_the_document_quotes(self):
        text = samples.is_session("a")[0].decode()
        events = text.split('"events": [\n')[1].split("\n],")[0].split("\n")
        self.assertEqual(events[:6], ["[1000000,0,0,0],", "[1000000,0,1,0],", "[1000000,0,2,0],", "[1000000,0,3,0],", "[1300000,0,0,0.005],", "[1600000,0,0,0.01],"])
        self.assertEqual(events[-2:], ["[58900000,0,3,1],", "[59100000,0,3,0]"])
        applied = text.split('"applied": [\n')[1].split("\n]\n}")[0].split("\n")
        self.assertEqual(applied[-2:], ["[58932000,0,3,1],", "[59132000,0,3,0]"])
        self.assertTrue(text.endswith("}\n"))

    def test_the_smallest_recording_is_the_block_of_8_1(self):
        block = section("### 8.1", "It is `ok`").split("```json\n", 1)[1].split("```", 1)[0]
        self.assertEqual(samples.IS_SMALLEST + "\n", block)

    def test_the_invalid_documents_are_built_from_h_and_d_of_8_6(self):
        text = section("### 8.6", "| Document")
        self.assertIn('`H` stands for `' + samples.IS_H + '`', text)
        self.assertIn("`D` for `" + samples.IS_D + "`", text)
        self.assertEqual(json.loads(samples.IS_EMPTY)["events"], [])
        with self.assertRaises(ValueError):
            json.loads(samples.IS_CUT)

    def test_the_file_name_rule_is_the_one_of_section_2(self):
        self.assertIn("ends with `" + samples.IS_SUFFIX + "`", DOC)
        for sample in samples.build_samples():
            if sample.module == "input_sequence":
                names = [p.rsplit("/", 1)[-1] for p in sample.tree if not p.startswith("__MACOSX/")]
                self.assertTrue(all(n.endswith(samples.IS_SUFFIX) and len(n) > len(samples.IS_SUFFIX) for n in names), sample.name)

    def test_the_wrapped_sample_has_the_wrapper_and_the_entry_beside_it(self):
        sample = next(s for s in samples.build_samples() if s.name == "racer-wrapped")
        self.assertFalse(sample.folder)
        self.assertIn("__MACOSX/._session-a" + samples.IS_SUFFIX, sample.tree)
        self.assertTrue(all(p.startswith(("Racer-0.2/", "__MACOSX/")) for p in sample.tree))
        self.assertIn("`Racer-0.2/session-a.input-sequence.json`", DOC)

    def test_seven_valid_recordings_for_the_marker_and_two_defects_for_the_structure_codes(self):
        by = {s.name: s for s in samples.build_samples()}
        self.assertEqual(len(by["racer-many"].tree), 7)
        self.assertEqual(sorted(by["racer-structure"].tree), ["cut" + samples.IS_SUFFIX, "empty" + samples.IS_SUFFIX])


class ThePlanTheUiIsComparedWith(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.plan = samples.e2e_plan()
        cls.by = {s.name: s for s in samples.build_samples()}
        cls.catalogue = dict(re.findall(r"(?m)^\| `(input_sequence\.[a-z_]+)` \| `([a-z]+)`", section("### 5.1 Findings", "No finding carries")))

    def test_every_finding_code_of_input_sequence_the_ui_can_show_is_in_the_plan_at_least_once(self):
        shown = {f["code"] for run in self.plan for f in run["findings"] if f["code"].startswith("input_sequence.")}
        self.assertEqual(len(self.catalogue), 10)
        self.assertEqual(shown, set(self.catalogue))

    def test_the_severities_are_the_ones_of_the_catalogue(self):
        for run in self.plan:
            for f in run["findings"]:
                if f["code"] in self.catalogue:
                    self.assertEqual(f["severity"], self.catalogue[f["code"]], f["code"])

    def test_every_run_names_a_sample_and_a_form_it_has(self):
        for run in self.plan:
            sample = self.by[run["sample"]]
            self.assertTrue(sample.folder if run["kind"] == "folder" else sample.zip, run)
            self.assertFalse(sample.hostile)
            self.assertLessEqual(set(run["modules"]), {"audio_cues", "build_integrity", "input_sequence", "layout_stress", "performance_budget", "session_stability", "ui_contrast"})

    def test_a_run_of_the_module_of_its_sample_shows_the_codes_the_sample_is_meant_to_give(self):
        for run in self.plan:
            sample = self.by[run["sample"]]
            if run["modules"] in ([], [sample.module]):
                got = sorted(f["code"] for f in run["findings"] if f["code"].startswith(sample.module + "."))
                self.assertEqual(got, sorted(sample.expected["codes"]), run)

    def test_the_folder_and_the_zip_of_a_sample_show_the_same_findings(self):
        seen = collections.defaultdict(list)
        for run in self.plan:
            seen[(run["sample"], tuple(run["modules"]))].append(json.dumps([run["findings"], run["bi"], run["is"]], sort_keys=True))
        for key, values in seen.items():
            self.assertEqual(len(set(values)), 1, key)

    def test_the_module_choices_are_all_there_each_module_alone_and_none_ticked(self):
        self.assertEqual({tuple(run["modules"]) for run in self.plan}, {(), ("audio_cues",), ("build_integrity",), ("input_sequence",), ("layout_stress",), ("performance_budget",), ("session_stability",), ("ui_contrast",)})
        none = {"audio_cues": "skipped", "build_integrity": "skipped", "input_sequence": "skipped", "layout_stress": "skipped", "performance_budget": "skipped",
                "session_stability": "skipped", "ui_contrast": "skipped"}
        self.assertTrue(any(run["moduleStatus"] == none for run in self.plan))
        self.assertTrue(any(run["moduleStatus"] == {**none, "performance_budget": "completed"} for run in self.plan))
        self.assertTrue(any(run["moduleStatus"] == {**none, "audio_cues": "completed"} for run in self.plan))
        self.assertTrue(any(run["moduleStatus"] == {**none, "ui_contrast": "completed"} for run in self.plan))
        self.assertTrue(any(run["moduleStatus"] == {**none, "layout_stress": "completed"} for run in self.plan))
        self.assertTrue(any(run["moduleStatus"] == {**none, "session_stability": "completed"} for run in self.plan))

    def test_every_run_has_a_row_for_each_module_and_the_spec_lists_the_same_modules(self):
        self.assertEqual({tuple(sorted(run["moduleStatus"])) for run in self.plan}, {("audio_cues", "build_integrity", "input_sequence", "layout_stress", "performance_budget", "session_stability", "ui_contrast")})
        listed = re.search(r"export const MODULES = \[([^\]]*)\] as const;", SUPPORT).group(1)
        self.assertEqual(re.findall(r"'(\w+)'", listed), ["audio_cues", "build_integrity", "input_sequence", "layout_stress", "performance_budget", "session_stability", "ui_contrast"])
        self.assertIn("checkPerformance(run)", SPEC)
        self.assertIn("checkAudio(run)", SPEC)
        self.assertIn("checkUiContrast(run)", SPEC)
        self.assertIn("checkLayoutStress(run)", SPEC)
        self.assertIn("checkSessionStability(run)", SPEC)
        self.assertIn("MODULES.length + 1", SPEC)  # settings: core and every module, not a number written in the test

    def test_the_build_integrity_numbers_are_the_ones_of_the_documents(self):
        manifest = (ROOT / "docs" / "manifest.md").read_text(encoding="utf-8")
        broken = next(r for r in self.plan if r["sample"] == "starfall-broken")["bi"]
        self.assertEqual(sum(broken["statuses"].values()), broken["expected"])
        self.assertIn('"unexpected": 1', manifest.split("### 8.4", 1)[1])
        self.assertIn('"hashedBytes": 119', manifest.split("### 8.4", 1)[1])
        for group, counts in broken["groups"].items():
            self.assertIn(f'{{ "id": "{group}"', manifest.split("### 8.4", 1)[1])
            self.assertEqual(sum(counts.values()), json.loads(re.search(rf'"id": "{group}", "expected": (\d+)', manifest.split("### 8.4", 1)[1]).group(1)))

    def test_the_recordings_numbers_are_the_ones_of_the_document(self):
        for run in self.plan:
            for rec in (run["is"] or {}).get("recordings", []):
                if rec["state"] == "ok" and rec["curves"]:
                    self.assertIn(f"| {rec['events']} / {rec['applied']} |", DOC)

    def test_the_index_carries_the_plan_the_module_of_each_sample_and_verifies(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            self.assertEqual(samples.main(["generate", str(root)], io.StringIO(), sys.stderr), 0)
            index = json.loads((root / "samples.json").read_text(encoding="utf-8"))
            self.assertEqual(index["e2e"], json.loads(json.dumps(self.plan)))
            self.assertEqual({e["name"]: e["module"] for e in index["samples"]}["racer-broken"], "input_sequence")
            self.assertEqual({e["name"]: e["module"] for e in index["samples"]}["starfall-broken"], "build_integrity")
            self.assertEqual({e["name"]: e["module"] for e in index["samples"]}["perf-broken"], "performance_budget")
            self.assertEqual({e["name"]: e["module"] for e in index["samples"]}["audio-broken"], "audio_cues")
            self.assertEqual({e["name"]: e["module"] for e in index["samples"]}["ui-broken"], "ui_contrast")
            self.assertEqual({e["name"]: e["module"] for e in index["samples"]}["layout-broken"], "layout_stress")
            self.assertEqual(index["uiContrast"], {"wired": True})
            self.assertEqual(index["layoutStress"]["wired"], True)
            self.assertEqual({e["name"]: e["module"] for e in index["samples"]}["session-broken"], "session_stability")
            self.assertEqual(index["sessionStability"]["wired"], True)
            self.assertEqual(index["performanceBudget"], {"wired": True})
            self.assertEqual(index["audioCues"], {"wired": True})
            self.assertEqual(zipfile.ZipFile(root / "zips" / "racer-many.zip").namelist()[0], "session-1" + samples.IS_SUFFIX)

    def test_generating_twice_gives_the_same_recordings(self):
        self.assertEqual(samples.is_recordings(), samples.is_recordings())
        a, b = samples.build_samples(), samples.build_samples()
        self.assertEqual([s.tree for s in a], [s.tree for s in b])


# A `docker` shell function that answers the precondition questions of e2e.sh from FAKE_* variables (a function, not a program:
# the temporary folder of the tools container is mounted noexec) and logs every call; the script is sourced after it.
FAKE_DOCKER = r"""
docker() {
  echo "$@" >> "$FAKE_LOG"
  case "$1" in
    image) [ "$FAKE_IMAGE" = 1 ]; return $? ;;
    inspect) echo "$FAKE_STATE"; return 0 ;;
    compose) case " $* " in *" ps "*) echo "$FAKE_BACKEND"; return 0 ;; esac; return 0 ;;
  esac
  return 0
}
. "$SCRIPT"
"""



class Preconditions(unittest.TestCase):
    def run_script(self, build=True, **changes):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder) / "work"
            (work / "frontend" / "dist" / "shipcheck" / "browser").mkdir(parents=True)
            if build:
                (work / "frontend" / "dist" / "shipcheck" / "browser" / "index.html").write_text("x", encoding="utf-8")
            env = {
                "PATH": os.environ["PATH"], "TMPDIR": folder, "SCRIPT": str(SCRIPT), "FAKE_LOG": str(Path(folder) / "calls.log"),
                "FAKE_IMAGE": "1", "FAKE_STATE": "running healthy", "FAKE_BACKEND": "be0001",
                "E2E_STACK": "docker compose -p shipcheck --env-file .env.example", "E2E_PREFLIGHT": "true", "E2E_COMPOSE": "docker compose",
            }
            env.update({k: str(v) for k, v in changes.items() if v is not None})
            for name in [k for k, v in changes.items() if v is None]:
                env.pop(name, None)
            process = subprocess.run(["sh", "-c", FAKE_DOCKER], cwd=work, env=env, capture_output=True, text=True, timeout=60, check=False)
            calls = (Path(folder) / "calls.log").read_text(encoding="utf-8") if (Path(folder) / "calls.log").exists() else ""
            return process, calls

    def test_the_script_is_posix_sh_with_valid_syntax(self):
        self.assertEqual(subprocess.run(["sh", "-n", str(SCRIPT)], capture_output=True, check=False).returncode, 0)
        self.assertTrue(SCRIPT.read_text(encoding="utf-8").startswith("#!/bin/sh\n"))
        self.assertEqual(subprocess.run(["sh", "-n", str(E2E / "run.sh")], capture_output=True, check=False).returncode, 0)

    def test_it_must_be_run_through_make(self):
        process, _ = self.run_script(E2E_STACK=None, E2E_PREFLIGHT=None, E2E_COMPOSE=None)
        self.assertEqual(process.returncode, 64)
        self.assertIn("make e2e", process.stderr)

    def test_a_bad_environment_is_refused_with_the_fix(self):
        process, calls = self.run_script(E2E_PREFLIGHT="false")
        self.assertEqual(process.returncode, 3)
        self.assertIn("make env", process.stderr)
        self.assertNotIn("run ", calls)

    def test_a_missing_frontend_build_is_refused_with_the_fix(self):
        process, _ = self.run_script(build=False)
        self.assertEqual((process.returncode, "make frontend-build" in process.stderr), (3, True))

    def test_a_missing_desktop_image_is_refused_with_the_fix(self):
        process, _ = self.run_script(FAKE_IMAGE="0")
        self.assertEqual((process.returncode, "make desktop-image" in process.stderr), (3, True))

    def test_a_backend_that_is_not_running_or_not_healthy_is_refused_with_the_fix(self):
        process, _ = self.run_script(FAKE_BACKEND="")
        self.assertEqual((process.returncode, "make up EXTERNAL=1" in process.stderr), (3, True))
        process, _ = self.run_script(FAKE_STATE="running starting")
        self.assertEqual((process.returncode, "not 'running healthy'" in process.stderr), (3, True))

    def test_nothing_is_started_before_the_preconditions_pass(self):
        _, calls = self.run_script(FAKE_STATE="exited none")
        self.assertNotIn(" run ", " " + calls)
        self.assertNotIn(" up ", calls)
        self.assertNotIn(" rm ", calls)


class TheFilesOfTheRun(unittest.TestCase):
    compose = (E2E / "docker-compose.yml").read_text(encoding="utf-8")
    mk = (ROOT / "infra" / "e2e.mk").read_text(encoding="utf-8")
    root = (ROOT / "Makefile").read_text(encoding="utf-8")
    run_sh = (E2E / "run.sh").read_text(encoding="utf-8")
    script = SCRIPT.read_text(encoding="utf-8")

    def test_the_service_publishes_nothing_drops_every_capability_and_writes_only_to_memory_and_the_reports(self):
        for line in ("read_only: true", "cap_drop: [ALL]", 'security_opt: ["no-new-privileges:true"]', "init: true"):
            self.assertIn(line, self.compose)
        self.assertNotIn("ports:", self.compose)
        self.assertNotIn("network_mode", self.compose)
        self.assertNotIn("privileged", self.compose)
        self.assertIn('user: "${E2E_UID:-1000}:${E2E_GID:-1000}"', self.compose)
        sources = re.findall(r"(?s)- type: (bind|volume)\n\s+source: ([^\n]+)\n\s+target: ([^\n]+)\n((?:\s+[a-z_]+: [^\n]+\n)*)", self.compose)
        writable = [(s, t) for kind, s, t, rest in sources if "read_only: true" not in rest]
        self.assertEqual(writable, [("../reports/e2e", "/reports")])
        self.assertIn("name: ${SHIPCHECK_EXTERNAL_NETWORK:-shipcheck_default}\n    external: true", self.compose)
        self.assertIn("name: ${E2E_SAMPLES_VOLUME:-shipcheck_samples}\n    external: true", self.compose)

    def test_the_token_is_only_ever_passed_by_name(self):
        self.assertIn('SHIPCHECK_SESSION_TOKEN: "${SHIPCHECK_SESSION_TOKEN:-}"', self.compose)
        for text in (self.run_sh, self.script, self.mk):
            self.assertNotRegex(text, r"(echo|printf|cat)[^\n]*SESSION_TOKEN")
        self.assertEqual([name for name in ("e2e.spec.ts", "support.ts") if "SESSION_TOKEN" in (E2E / "tests" / name).read_text(encoding="utf-8")], ["support.ts"])
        self.assertNotRegex(SUPPORT, r"console\.|log\(")

    def test_the_image_is_the_desktop_image_plus_the_ffmpeg_of_playwright_only(self):
        dockerfile = (E2E / "Dockerfile").read_text(encoding="utf-8")
        self.assertIn("ARG BASE=shipcheck-desktop-test\nFROM ${BASE}", dockerfile)
        self.assertNotIn("apt-get", dockerfile)  # no distribution ffmpeg: it is a GPL build (AGENTS.md: no GPL)
        self.assertIn("playwright-core/cli.js install ffmpeg", dockerfile)
        self.assertIn("ENV PLAYWRIGHT_BROWSERS_PATH=/opt/ms-playwright", dockerfile)
        self.assertIn("--enable-gpl", dockerfile)  # the build refuses a GPL or nonfree ffmpeg
        self.assertIn("--enable-nonfree", dockerfile)
        self.assertTrue(dockerfile.rstrip().endswith("USER node"))
        self.assertIn("image: shipcheck-infra-e2e:playwright-1", self.compose)
        self.assertNotIn(":latest", self.compose)

    def test_the_video_is_the_recorder_of_playwright_and_the_pause_is_a_flag(self):
        self.assertIn("Xvfb", self.run_sh)
        self.assertIn("-screen 0 1280x800x24", self.run_sh)
        for gone in ("ffmpeg", "x11grab"):
            self.assertNotIn(gone, self.run_sh.replace("Playwright", ""))
        spec = (E2E / "tests" / "e2e.spec.ts").read_text(encoding="utf-8")
        self.assertIn("recordVideo: { dir: path.join(userData, 'video'), size: { width: 1280, height: 800 } }", spec)
        self.assertIn("process.env.E2E_VIDEO === '0'", spec)
        self.assertIn("saveAs(path.join(config.reports, 'e2e.webm'))", spec)
        self.assertIn("E2E_VIDEO: ${E2E_VIDEO:-1}", self.compose)
        self.assertIn("E2E_SLOWMO ?= 1000", self.mk)
        self.assertIn("E2E_SLOWMO: ${E2E_SLOWMO:-0}", self.compose)
        self.assertIn("config.slowMo > 0", SUPPORT)
        self.assertIn("E2E_SLOWMO: ${E2E_SLOWMO:-0}", self.compose)
        self.assertIn("config.slowMo > 0", SUPPORT)

    def test_the_makefile_wires_e2e_and_samples_export(self):
        self.assertIn("include infra/e2e.mk\n", self.root)
        self.assertRegex(self.mk, r"(?m)^e2e: e2e-image\n\t@E2E_STACK=")
        samples_mk = (ROOT / "infra" / "samples.mk").read_text(encoding="utf-8")
        self.assertIn("$(error samples-export: DEST is not set", samples_mk)
        self.assertIn("--exclude 'folders/hostile-*' --exclude 'zips/hostile-*'", samples_mk)
        self.assertNotIn("docker volume rm", samples_mk.split("samples-export:")[1])
        for target in ("e2e", "e2e-image", "samples-export"):
            self.assertRegex(self.root.split(".PHONY:", 1)[1].split("\n\n", 1)[0], rf"\b{target}\b")

    def test_the_script_touches_only_what_it_started(self):
        for forbidden in ("prune", "docker system", " down", "volume rm", "-v ", "--remove-orphans", "docker stop", "docker kill"):
            self.assertNotIn(forbidden, self.script)
        self.assertEqual(self.script.count("docker rm -f"), 1)
        self.assertIn('docker rm -f "$name"', self.script)

    def test_the_spec_compares_with_the_plan_and_checks_the_leaks(self):
        for needle in ("readIndex()", "consoleErrors", "requests to anything but app://shipcheck", "failedRequests", "ai_report.not_found",
                       "settings.json?.ai?.enabled", "pt-BR", "localeTags()", "ai-report", "[data-curve]", "svg[data-chart=\"timeline\"]"):
            self.assertIn(needle, SPEC, needle)
        # No literal text of the page: what is compared comes from the locale files or from the plan.
        self.assertNotRegex(SPEC, r"toHaveText\('[A-Z][a-z]+ [a-z]+")

    def test_the_language_switch_follows_the_build_not_a_list_in_the_spec(self):
        # Test 91 iterates the manifest of the build; no hard-coded language list may come back.
        block = SPEC.split("test('91 ", 1)[1].split("\ntest(", 1)[0]
        self.assertRegex(block, r"for\s*\(\s*const\s+\w+\s+of\s+localeTags\(\)\s*\)")
        tags = ("es", "ja", "ko", "zh-CN", "zh-TW", "pt-BR")
        quoted = r"""['"`](?:%s)['"`]""" % "|".join(re.escape(tag) for tag in tags)
        # An array literal or a union type holding two or more language tags.
        for source, name in ((SPEC, "e2e.spec.ts"), (SUPPORT, "support.ts")):
            for bracket in re.findall(r"\[[^\]]*\]", source):
                self.assertLess(len(re.findall(quoted, bracket)), 2, f"{name}: hard-coded language list {bracket}")
            for union in re.findall(r"(?:%s)(?:\s*\|\s*(?:%s))+" % (quoted, quoted), source):
                self.fail(f"{name}: hard-coded language union {union}")
        # t() takes any tag as a string, not a union of known tags.
        self.assertRegex(SUPPORT, r"export function t\(\s*tag:\s*string\s*,")


if __name__ == "__main__":
    unittest.main()


class TheOptInThrowawayDatabase(unittest.TestCase):
    override = (E2E / "docker-compose.db.yml").read_text(encoding="utf-8")
    root = (ROOT / "Makefile").read_text(encoding="utf-8")
    script = SCRIPT.read_text(encoding="utf-8")
    base = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")

    def test_the_database_is_in_memory_pinned_internal_and_the_same_image_as_postgres(self):
        self.assertNotIn("ports:", self.override)
        self.assertNotIn("expose:", self.override)
        self.assertIn("tmpfs:\n      - /var/lib/postgresql", self.override)
        self.assertNotIn("volumes:", self.override)
        image = re.search(r"postgres-e2e:\n\s+image: (\S+)", self.override).group(1)
        self.assertEqual(re.search(r"\n  postgres:\n\s+image: (\S+)", self.base).group(1), image)
        self.assertNotIn("latest", image)

    def test_the_backend_waits_for_it_and_no_longer_for_postgres(self):
        self.assertIn("depends_on: !override", self.override)
        self.assertIn("postgres-e2e:\n        condition: service_healthy", self.override)
        self.assertIn("jdbc:postgresql://postgres-e2e:5432/", self.override)
        self.assertNotRegex(self.override, r"\n\s+postgres:")

    def test_the_hook_is_off_by_default_and_swaps_only_the_database_service(self):
        self.assertIn("E2E_DB ?= 0", self.root)
        self.assertIn("STACK_EXTRA_FILES ?=", self.root)
        self.assertRegex(self.root, r"E2E_DB_ON := \$\(filter 1 yes true,\$\(strip \$\(E2E_DB\)\)\)")
        self.assertIn("$(if $(E2E_DB_ON),postgres-e2e,postgres)", self.root)
        self.assertRegex(self.root, r"DOWN_SERVICES := backend frontend-dev \$\(if \$\(E2E_DB_ON\),postgres-e2e,postgres\)")
        self.assertIn("-f infra/e2e/docker-compose.db.yml", self.root)
        for forbidden in ("down -v", "--volumes", "system prune", "volume prune"):
            self.assertNotIn(forbidden, self.root)

    def test_the_run_compares_the_stack_including_the_throwaway_service(self):
        self.assertIn("postgres-e2e", self.script)
