"""Tests of the Audio Cues samples of infra/scripts/samples.py (task X15): `make samples`.

The logs are generated, never committed, so the tests prove that the bytes the script builds are the sessions of
docs/audio-cues.md 8.2 (size and SHA-256 read from the document itself, the layout paragraph, the event tables), that the
numbers of 8.4 follow from them (the rules of section 4 are worked again here, on the generated rows, by a few lines of
independent code), that the output is deterministic, and that the expectations written next to the samples are the findings of the
document. Stage 2 (the smoke, the e2e test and the MCP scenario) is switched on by `samples.AC_WIRED`; this file pins that it is on
and what it adds to the plan; the off case is pinned by test_turned_off_the_plan_goes_back_to_the_three_older_modules. Everything runs in a temporary folder; nothing needs Docker. Run with `make test-infra`.
"""
import hashlib
import io
import json
import re
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import samples  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
DOC = (ROOT / "docs" / "audio-cues.md").read_text(encoding="utf-8")
AC_NAMES = ["audio-complete", "audio-broken", "audio-wrapped", "audio-structure", "audio-many", "audio-not-candidates",
            "hostile-audio-too-large", "hostile-audio-too-many-audio-events", "hostile-audio-too-many-visual-events", "hostile-audio-25-problems"]


def section(start, end):
    return DOC.split(start, 1)[1].split(end, 1)[0]


def parse(profile):
    data = samples.ac_session(profile)[0]
    return data, json.loads(data)


def worked(profile):
    """Section 4 on the generated rows: cue id -> (occurrences, covered, missed, directionLost), by independent code."""
    _, doc = parse(profile)
    cues, visuals = doc["cues"], doc["visuals"]
    out = {}
    for index, cue in enumerate(cues):
        if cue["role"] != "gameplay":
            continue
        window = cue.get("windowMs", 200) * 1000
        alternatives = {visuals.index(v) for v in cue["alternatives"]}
        counts = [0, 0, 0, 0]
        for t, c, d in doc["audioEvents"]:
            if c != index:
                continue
            counts[0] += 1
            near = [vd for vt, vi, vd in doc["visualEvents"] if vi in alternatives and abs(vt - t) <= window]
            conveys = lambda vd: vd != 0 and min((d - vd) % 8, (vd - d) % 8) <= 1  # noqa: E731
            if not near:
                counts[2] += 1
            elif cue.get("directional") and not any(conveys(vd) for vd in near):
                counts[3] += 1
            else:
                counts[1] += 1
        out[cue["id"]] = tuple(counts)
    return out


class Section82(unittest.TestCase):
    def test_the_sizes_and_hashes_are_the_ones_of_the_table_of_8_2(self):
        text = section("### 8.2", "### 8.3")
        found = {m[0]: (int(m[1]), m[2]) for m in re.findall(r"`(complete|broken)` \*\*(\d+) bytes\*\*, `([0-9a-f]{64})`", text)}
        self.assertEqual(set(found), {"complete", "broken"})
        for profile, (size, digest, *_rest) in samples.AC_DOC_FILES.items():
            self.assertEqual((size, digest), found[profile], profile)
            data = samples.ac_logs()[profile]
            self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (size, digest), profile)

    def test_the_cues_and_the_visuals_are_the_document_ones(self):
        block = section("CUES (index", "AUDIO EVENTS")
        for index, (name, role, alternatives, directional, window) in enumerate(samples.AC_CUES):
            line = next(line for line in block.splitlines() if re.match(rf"\s+{index} {name}\s", line))
            self.assertIn(role, line)
            self.assertIn("[" + ", ".join(alternatives) + "]", line)
            self.assertEqual("directional" in line, directional, line)
            self.assertEqual(f"windowMs {window}" in line, window is not None, line)
            self.assertEqual("(broken only)" in line, index >= 5, line)
        visuals = block.split("VISUALS", 1)[1]
        self.assertEqual(re.findall(r"\d (\w+)", visuals.split("(broken only)")[0] + "(broken only)"), list(samples.AC_VISUALS))
        self.assertEqual(samples.AC_COUNTS, {"complete": (5, 5), "broken": (7, 6)})
        self.assertIn("directional", block)

    def test_the_event_tables_are_the_document_ones(self):
        block = section("AUDIO EVENTS (relative ms", "ORDER")
        audio, visual = block.split("VISUAL EVENTS", 1)
        for text, tables in ((audio, samples.AC_AUDIO), (visual, samples.AC_VISUAL)):
            for profile in ("complete", "broken"):
                part = text.split(profile + ":", 1)[1]
                part = part.split("complete:" if profile == "broken" else "broken:", 1)[0] if profile == "complete" else part
                found = [tuple(map(int, m)) for m in re.findall(r"\((\d+),(\d+),(\d+)\)", part)]
                self.assertEqual(found, tables[profile], profile)
        self.assertEqual([len(samples.AC_AUDIO[p]) for p in ("complete", "broken")], [13, 20])
        self.assertEqual([len(samples.AC_VISUAL[p]) for p in ("complete", "broken")], [11, 11])

    def test_the_file_layout_is_the_paragraph_of_the_document(self):
        data, doc = parse("complete")
        lines = data.decode().split("\n")
        self.assertEqual(lines[:6], ["{", '"format": "shipcheck.audio-cues",', '"formatVersion": 1,', '"log": {"name": "Dungeon run"},', '"cues": [',
                                     '{"id": "enemy_footstep_near", "role": "gameplay", "alternatives": ["radar_ping"], "directional": true},'])
        self.assertEqual(lines[6:8], ['{"id": "objective_complete", "role": "gameplay", "alternatives": ["objective_banner", "caption_objective"]},',
                                      '{"id": "door_open", "role": "gameplay", "alternatives": ["door_anim"], "windowMs": 500},'])
        self.assertEqual(lines[9:12], ['{"id": "ambient_wind", "role": "flavor", "alternatives": []}', "],",
                                        '"visuals": ["radar_ping", "objective_banner", "caption_objective", "door_anim", "timer_flash"],'])
        self.assertEqual(lines[12], '"audioEvents": [')
        self.assertEqual(lines[-3:], ["]", "}", ""])
        self.assertTrue(data.endswith(b"}\n") and not data.endswith(b"\n\n"))
        self.assertEqual(lines[13], "[5000000,4,0],")
        self.assertEqual([k for k in doc], ["format", "formatVersion", "log", "cues", "visuals", "audioEvents", "visualEvents"])
        self.assertEqual(doc["log"], {"name": "Dungeon run"})
        for text in ("`{`, then the lines", "(only the name)", "one row `[t,c,d]` per line (no spaces)", "one LF"):
            self.assertIn(text, section("### 8.2", "### 8.3"))
        # a row has no space, a cue has the separators `", "` and `": "`
        self.assertTrue(all(re.fullmatch(r"\[\d+,\d+,\d+\],?", line) for line in lines[13:13 + 13]))

    def test_every_number_is_a_plain_integer_sorted_by_time_then_index_then_direction(self):
        for profile in ("complete", "broken"):
            _, doc = parse(profile)
            for rows in (doc["audioEvents"], doc["visualEvents"]):
                self.assertEqual(rows, sorted(rows), profile)
                self.assertTrue(all(type(v) is int and v >= 0 and len(row) == 3 for row in rows for v in row))
                self.assertTrue(all(row[0] >= samples.AC_T0 for row in rows))
        self.assertEqual(samples.AC_T0, 5000000)
        self.assertIn("`T0 = 5000000` microseconds", DOC)

    def test_the_durations_and_counts_the_document_states(self):
        self.assertEqual(samples.ac_session("complete")[1:], (13, 11, 55000))
        self.assertEqual(samples.ac_session("broken")[1:], (20, 11, 58000))
        self.assertIn("`durationMs` 55000, `audioEvents` 13, `visualEvents` 11", DOC)
        self.assertIn("`durationMs` 58000", DOC)
        self.assertIn("`audioEvents` 20, `visualEvents` 11", DOC)

    def test_the_version_of_the_document_is_the_one_the_index_names(self):
        self.assertIn(f"| Version | **{samples.AC_DOC_VERSION}** (format version **1**) |", DOC)
        self.assertEqual(samples.index_of(samples.build_samples(), {})["audioCuesDocument"], f"docs/audio-cues.md {samples.AC_DOC_VERSION}")

    def test_a_change_of_the_generator_fails_instead_of_writing_other_bytes(self):
        with mock.patch.dict(samples.AC_DOC_FILES, {"broken": (1329, "0" * 64, 20, 11, 58000)}):
            with self.assertRaises(AssertionError):
                samples.ac_logs()
        with mock.patch.dict(samples.AC_DOC_FILES, {"complete": (1061, samples.AC_DOC_FILES["complete"][1], 13, 11, 54999)}):
            with self.assertRaises(AssertionError):
                samples.ac_logs()


class TheNumbersOf84AreWorkedAgain(unittest.TestCase):
    """Section 4 on the generated rows, written here independently of the findings that the samples carry."""

    def test_the_complete_log_covers_every_gameplay_occurrence(self):
        self.assertEqual(worked("complete"), {"enemy_footstep_near": (4, 4, 0, 0), "objective_complete": (2, 2, 0, 0), "door_open": (2, 2, 0, 0),
                                             "timer_expired": (1, 1, 0, 0)})

    def test_the_broken_log_counts_are_the_cue_entries_of_the_result_document(self):
        entry = json.loads(re.search(r"^(\{\"audioEvents\":20.*)$", DOC, re.M).group(1))
        by_id = {c["id"]: (c["occurrences"], c["covered"], c["missed"], c["directionLost"]) for c in entry["cues"]}
        self.assertEqual(worked("broken"), by_id)
        self.assertEqual(by_id["boss_roar"], (0, 0, 0, 0))
        self.assertEqual(entry["audioEvents"], 20)
        self.assertEqual(entry["flavorOccurrences"], 4)
        self.assertEqual(sum(1 for t, c, d in parse("broken")[1]["audioEvents"] if c == 4), 4)

    def test_the_findings_of_the_samples_are_the_json_block_of_8_4(self):
        block = json.loads(section("### 8.4", "The two `cue_sometimes_missed`").split("```json\n", 1)[1].split("```", 1)[0])
        found = samples.ac_broken_findings()
        self.assertEqual([{"code": "audio_cues." + b["code"].split(".")[1], "severity": b["severity"], "params": b["params"]} for b in block],
                         [{"code": f["code"], "severity": f["severity"], "params": f["params"]} for f in found])
        self.assertTrue(all(f["path"] == "session.audio-cues.json" for f in found))
        self.assertEqual([f["code"] for f in found], sorted(f["code"] for f in found))  # the canonical order of 8.4: code (one path, no line)

    def test_the_occurrence_indexes_are_positions_in_the_sorted_audio_events(self):
        rows = parse("broken")[1]["audioEvents"]
        names = [c["id"] for c in parse("broken")[1]["cues"]]
        where = {(names[c], (t - samples.AC_T0) // 1000): i for i, (t, c, d) in enumerate(rows)}
        for f in samples.ac_broken_findings():
            p = f["params"]
            if "firstOccurrenceIndex" in p:
                self.assertEqual(where[(p["cueId"], p["firstOccurrenceMs"])], p["firstOccurrenceIndex"], f)

    def test_the_wrapped_findings_differ_only_by_the_path(self):
        plain, wrapped = samples.ac_broken_findings(), samples.ac_broken_findings("Dungeon-0.3/")
        self.assertEqual([{**f, "path": None} for f in plain], [{**f, "path": None} for f in wrapped])
        self.assertTrue(all(f["path"] == "Dungeon-0.3/session.audio-cues.json" for f in wrapped))


class GeneratedFiles(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}

    def test_the_names_and_forms(self):
        self.assertEqual([n for n in self.by if n in AC_NAMES], AC_NAMES)
        for name in AC_NAMES:
            self.assertEqual(self.by[name].module, "audio_cues", name)
            self.assertEqual(self.by[name].hostile, name.startswith("hostile-"), name)
        self.assertEqual([n for n in AC_NAMES if not self.by[n].folder],
                         ["audio-wrapped", "hostile-audio-too-large", "hostile-audio-too-many-audio-events", "hostile-audio-too-many-visual-events"])
        self.assertTrue(all(self.by[n].zip for n in AC_NAMES))

    def test_the_complete_and_broken_folders_hold_the_one_file(self):
        self.assertEqual(self.by["audio-complete"].tree, {samples.AC_FILE: samples.ac_logs()["complete"]})
        self.assertEqual(self.by["audio-broken"].tree, {samples.AC_FILE: samples.ac_logs()["broken"]})
        self.assertIn("The folder of a sample holds one file, `session.audio-cues.json`", DOC)

    def test_generating_twice_gives_identical_bytes(self):
        self.assertEqual(samples.ac_logs(), samples.ac_logs())
        again = {s.name: s.tree for s in samples.build_samples() if s.name in AC_NAMES}
        self.assertEqual(again, {n: self.by[n].tree for n in AC_NAMES})
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            for root in (a, b):
                for name in ("audio-broken", "audio-wrapped"):
                    samples.write_zip(Path(root) / f"{name}.zip", self.by[name].tree, self.by[name].deflate)
            for name in ("audio-broken", "audio-wrapped"):
                self.assertEqual((Path(a) / f"{name}.zip").read_bytes(), (Path(b) / f"{name}.zip").read_bytes())

    def test_the_wrapped_zip_is_the_broken_folder_in_a_wrapper_with_the_macos_entry_beside_it(self):
        self.assertEqual(sorted(self.by["audio-wrapped"].tree), ["Dungeon-0.3/session.audio-cues.json", "__MACOSX/._session.audio-cues.json"])
        self.assertEqual(self.by["audio-wrapped"].tree["Dungeon-0.3/session.audio-cues.json"], self.by["audio-broken"].tree[samples.AC_FILE])
        text = section("### 8.5", "### 8.6")
        self.assertIn("`Dungeon-0.3/session.audio-cues.json`", text)
        self.assertIn("`__MACOSX/._session.audio-cues.json`", text)

    def test_the_invalid_documents_are_the_ones_of_8_6(self):
        text = section("### 8.6", "### 8.7")
        self.assertIn('`H` stands for `"format":"shipcheck.audio-cues","formatVersion":1`', text)
        self.assertIn('`C` for `"cues":[{"id":"a","role":"gameplay","alternatives":["v"]}]`', text)
        self.assertIn('`V` for `"visuals":["v"]`', text)
        self.assertIn('`E` for `"audioEvents":[],"visualEvents":[]`', text)
        self.assertIn("| `[]` | `wrong_type` | `\"\"` |", text)
        self.assertIn("| `{ \"format\": ` (cut off) / an empty file | `syntax` (`location.line` 1) |", text)
        self.assertIn("| `{H` with `formatVersion` 2 and `\"audioEvents\":[[true]]}` (the only finding) | `unsupported_version` | `/formatVersion` |", text)
        self.assertIn("`{H,C,V,E}` is `ok` as a document but has no audio event: state `empty`, and one `audio_cues.log_empty` (`medium`)", text)
        with self.assertRaises(ValueError):
            json.loads(samples.AC_CUT)
        self.assertEqual(json.loads(samples.AC_WRONG_TYPE), [])
        version2 = json.loads(samples.AC_VERSION_2)
        self.assertEqual((version2["formatVersion"], version2["audioEvents"], version2["format"]), (2, [[True]], "shipcheck.audio-cues"))
        empty = json.loads(samples.AC_EMPTY)
        self.assertEqual((empty["format"], empty["formatVersion"], empty["visuals"], empty["audioEvents"], empty["visualEvents"], len(empty["cues"])),
                         ("shipcheck.audio-cues", 1, ["v"], [], [], 1))
        structure = self.by["audio-structure"].tree
        self.assertEqual(sorted(structure), ["cut.audio-cues.json", "empty.audio-cues.json", "version2.audio-cues.json", "wrongtype.audio-cues.json"])
        for data in structure.values():
            self.assertTrue(data.endswith(b"\n") and data.count(b"\n") == 1)  # one line and one LF

    def test_seven_valid_logs_and_the_names_that_are_not_candidates(self):
        many = self.by["audio-many"].tree
        self.assertEqual(len(many), 7)
        self.assertEqual({v for v in many.values()}, {(samples.AC_SMALLEST + "\n").encode()})
        block = section("### 8.1", "It is `ok`").split("```json\n", 1)[1].split("```", 1)[0]
        self.assertEqual(samples.AC_SMALLEST + "\n", block)
        text = section("**Files that are not candidates:**", "An input with only these")
        names = sorted(self.by["audio-not-candidates"].tree)
        for name in names:
            if name != samples.MANIFEST_NAME:
                self.assertIn(f"`{name}`", text)
        self.assertIn("`shipcheck.manifest.json`", text)
        self.assertEqual(len(names), 6)
        self.assertIn("Seven valid logs: the first six are judged and one `audio_cues.logs_not_analyzed` (`medium`, `location.path` `null`) has `maxLogs` 6 and `logsTotal` 7", DOC)

    def test_the_limits_are_one_over(self):
        big = self.by["hostile-audio-too-large"].tree["big.audio-cues.json"]
        self.assertEqual(len(big), 8 * 1024 * 1024 + 1)
        self.assertTrue(big.endswith(b"\n"))
        self.assertIn("| 8 MiB + 1 bytes | `too_large` |", DOC)
        audio = self.by["hostile-audio-too-many-audio-events"].tree["many-audio.audio-cues.json"]
        document = json.loads(audio)
        self.assertEqual((len(document["audioEvents"]), len(document["visualEvents"]), document["audioEvents"][-1]), (100001, 0, [100000, 0, 0]))
        self.assertEqual(audio.count(b"\n"), 1)
        self.assertLess(len(audio), 8 * 1024 * 1024)  # judged by the count, not the size
        self.assertIn("| 100001 audio events `[n,0,0]` (about 1.4 MB) | `too_many_items` | `/audioEvents` |", DOC)
        visual = json.loads(self.by["hostile-audio-too-many-visual-events"].tree["many-visual.audio-cues.json"])
        self.assertEqual((len(visual["visualEvents"]), len(visual["audioEvents"])), (150001, 0))
        self.assertIn("| 150001 visual events | `too_many_items` | `/visualEvents` |", DOC)
        self.assertEqual((samples.AC_MAX_AUDIO, samples.AC_MAX_VISUAL), (100000, 150000))

    def test_the_25_problems_are_the_row_of_8_6(self):
        data = self.by["hostile-audio-25-problems"].tree["problems.audio-cues.json"]
        self.assertEqual(json.loads(data)["audioEvents"], [["a", 0, 0]] * 25)
        self.assertIn("| 25 audio rows `[\"a\",0,0]` | 20 x `wrong_type`, then 1 x `more_problems`", DOC)
        expected = self.by["hostile-audio-25-problems"].expected
        # The core stores findings that tie on path, line and code sorted by their params as canonical JSON (RunFindingSink.CANONICAL_ORDER).
        keys = [json.dumps({"logPointer": q, "logProblem": p}, separators=(",", ":")) for p, q in zip(expected["problems"], expected["pointers"])]
        self.assertEqual(keys, sorted(keys))
        self.assertEqual(len(expected["codes"]), 21)
        self.assertEqual((expected["problems"][0], expected["pointers"][0]), ("more_problems", ""))
        self.assertEqual(expected["pointers"][1:4], ["/audioEvents/0/0", "/audioEvents/1/0", "/audioEvents/10/0"])
        self.assertEqual(expected["pointers"][-1], "/audioEvents/9/0")
        self.assertEqual(sorted(expected["pointers"][1:]), sorted(f"/audioEvents/{n}/0" for n in range(20)))
        self.assertEqual(expected["problems"].count("wrong_type"), 20)

    def test_every_generated_zip_is_written_and_read_back_by_the_verify_of_the_script(self):
        with tempfile.TemporaryDirectory() as folder:
            out = io.StringIO()
            self.assertEqual(samples.main(["generate", folder], out, sys.stderr), 0, out.getvalue())
            names = zipfile.ZipFile(Path(folder) / "zips" / "audio-wrapped.zip").namelist()
            self.assertEqual(names, ["Dungeon-0.3/session.audio-cues.json", "__MACOSX/._session.audio-cues.json"])
            self.assertFalse((Path(folder) / "folders" / "audio-wrapped").exists())
            self.assertFalse((Path(folder) / "folders" / "hostile-audio-too-large").exists())
            for name in ("hostile-audio-too-large", "hostile-audio-too-many-audio-events", "hostile-audio-too-many-visual-events"):
                self.assertEqual(zipfile.ZipFile(Path(folder) / "zips" / f"{name}.zip").infolist()[0].compress_type, zipfile.ZIP_DEFLATED, name)
            index = json.loads((Path(folder) / "samples.json").read_text(encoding="utf-8"))
            self.assertEqual(index["audioCues"], {"wired": True})
            self.assertEqual([r for r in index["e2e"] if r["sample"].startswith("audio-")],
                             json.loads(json.dumps([r for r in samples.e2e_plan() if r["sample"].startswith("audio-")])))


class TheExpectations(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}
        cls.plan = samples.ac_plan()
        rows = re.findall(r"(?m)^\| `(audio_cues\.[a-z_]+)` \| ([^|]+) \| ([^|]+) \|", section("### 5.1 Findings", "### 5.2"))
        cls.catalogue = {code: (re.findall(r"`(\w+)`", severity), [p for p in re.findall(r"`(\w+)`", params) if p != "null"]) for code, severity, params in rows}

    def test_the_catalogue_of_the_document_was_read(self):
        self.assertEqual(len(self.catalogue), 8, self.catalogue)

    def test_every_finding_is_a_code_of_the_catalogue_with_its_severity_and_exactly_its_params(self):
        seen = set()
        for run in self.plan:
            for f in run["findings"]:
                severities, params = self.catalogue[f["code"]]
                self.assertIn(f["severity"], severities, f)
                self.assertEqual(sorted(f["params"]), sorted(params), f)
                self.assertTrue(all(type(v) is int or isinstance(v, str) for v in f["params"].values()))
                self.assertTrue(f["path"] is None or f["path"].endswith(samples.AC_SUFFIX), f)
                seen.add(f["code"])
        self.assertEqual(seen, {"audio_cues." + n for n in ("cue_direction_lost", "cue_never_covered", "cue_not_exercised", "cue_sometimes_missed",
                                                             "cue_without_alternative", "log_invalid", "log_empty", "logs_not_analyzed")})

    def test_the_problems_and_pointers_of_the_structure_sample_are_the_table_of_8_6(self):
        expected = self.by["audio-structure"].expected
        found = [f for run in self.plan if run["sample"] == "audio-structure" for f in run["findings"]]
        self.assertEqual([f["code"] for f in found], expected["codes"])
        self.assertEqual([f["params"].get("logProblem") for f in found], expected["problems"])
        self.assertEqual([f["params"].get("logPointer") for f in found], expected["pointers"])
        self.assertEqual([f["path"] for f in found], sorted(f["path"] for f in found))  # the ordinal order of the paths
        self.assertEqual(expected["lines"], [1, None, None, None])
        self.assertEqual([i for i, p in enumerate(expected["problems"]) if p == "syntax"], [i for i, n in enumerate(expected["lines"]) if n is not None])

    def test_a_plan_run_names_a_sample_and_a_form_it_has_and_shows_the_codes_the_sample_is_meant_to_give(self):
        for run in self.plan:
            sample = self.by[run["sample"]]
            self.assertTrue(sample.folder if run["kind"] == "folder" else sample.zip, run)
            self.assertFalse(sample.hostile)
            self.assertEqual(run["modules"], ["audio_cues"])
            self.assertEqual([f["code"] for f in run["findings"]], sample.expected["codes"], run)

    def test_the_folder_and_the_zip_of_a_sample_show_the_same_findings(self):
        seen = {}
        for run in self.plan:
            seen.setdefault(run["sample"], set()).add(json.dumps(run["findings"], sort_keys=True))
        self.assertTrue(all(len(v) == 1 for v in seen.values()), seen)
        self.assertEqual(set(seen), {n for n in AC_NAMES if not n.startswith("hostile-")})

    def test_the_hostile_samples_have_expectations_of_their_own(self):
        for name in AC_NAMES:
            if name.startswith("hostile-"):
                expected = self.by[name].expected
                self.assertEqual(len(expected["codes"]), len(expected["problems"]), name)
                self.assertTrue(all(c == "audio_cues.log_invalid" for c in expected["codes"]), name)

    def test_the_module_rows_of_a_run_are_the_four_the_page_will_show_and_only_the_audio_one_runs(self):
        for run in self.plan:
            self.assertEqual(sorted(run["moduleStatus"]), ["audio_cues", "build_integrity", "input_sequence", "performance_budget"], run)
            self.assertEqual({k: v for k, v in run["moduleStatus"].items() if k != "audio_cues"}, {"build_integrity": "skipped", "input_sequence": "skipped", "performance_budget": "skipped"})
        skipped = next(r for r in self.plan if r["sample"] == "audio-not-candidates")
        self.assertEqual((skipped["findings"], skipped["moduleStatus"]["audio_cues"]), ([], "skipped"))

    def test_the_switch_is_on_so_the_ui_plan_and_the_smoke_ask_for_these_runs(self):
        self.assertIs(samples.AC_WIRED, True)
        plan = samples.e2e_plan()
        added = [r for r in plan if r["sample"].startswith("audio-")]
        self.assertEqual(len(added), len(self.plan))
        first = plan.index(added[0])
        self.assertEqual(plan[first:first + len(added)], added)  # appended after the runs of the older modules (the UI Contrast runs of X16 come after them)
        for run in plan[:first]:
            self.assertEqual(run["moduleStatus"]["audio_cues"], "skipped", run)  # no log in those inputs, and the module is not ticked
        self.assertTrue(all(r["bi"] is None and r["is"] is None and r["pb"] is None for r in added))
        self.assertEqual([r["ac"] for r in added], [r["ac"] for r in self.plan])
        self.assertTrue(all("ac" not in r for r in plan[:first]))
        smoke = (ROOT / "infra" / "scripts" / "smoke_bi.py").read_text(encoding="utf-8")
        self.assertIn('if sample.get("module", MODULE) != MODULE:', smoke)

    def test_turned_off_the_plan_goes_back_to_the_three_older_modules(self):
        with mock.patch.object(samples, "AC_WIRED", False), mock.patch.object(samples, "UC_WIRED", False), mock.patch.object(samples, "LS_WIRED", False), mock.patch.object(samples, "SS_WIRED", False):  # the later modules name this one in their rows
            plan = samples.e2e_plan()
        self.assertEqual([r for r in plan if r["sample"].startswith("audio-")], [])
        self.assertTrue(all("audio_cues" not in r["moduleStatus"] for r in plan))

    def test_the_panel_of_the_complete_sample_is_8_3(self):
        panel = samples.ac_complete_result()
        self.assertEqual((panel["logsTotal"], panel["logsAnalyzed"]), (1, 1))
        log = panel["logs"][0]
        self.assertEqual((log["durationMs"], log["audioEvents"], log["visualEvents"], log["declaredCues"], log["declaredVisuals"], log["flavorOccurrences"]),
                         (55000, 13, 11, 5, 5, 4))
        self.assertEqual([c["id"] for c in log["cues"]], ["enemy_footstep_near", "objective_complete", "door_open", "timer_expired"])
        self.assertEqual([(c["occurrences"], c["covered"], c["directionLost"], c["missed"], c["windowMs"]) for c in log["cues"]],
                         [(4, 4, 0, 0, 200), (2, 2, 0, 0, 200), (2, 2, 0, 0, 500), (1, 1, 0, 0, 200)])
        self.assertEqual((log["marks"], log["gapSlots"]), (0, 0))  # `timeline.uncovered` is sixteen zeros

    def test_the_panel_of_the_broken_sample_is_8_4_and_agrees_with_its_findings(self):
        panel = samples.ac_broken_result()
        log = panel["logs"][0]
        self.assertEqual((log["durationMs"], log["audioEvents"], log["visualEvents"], log["declaredCues"], log["declaredVisuals"], log["flavorOccurrences"]),
                         (58000, 20, 11, 7, 6, 4))
        self.assertEqual([c["id"] for c in log["cues"]],
                         ["enemy_footstep_near", "objective_complete", "timer_expired", "low_health_beep", "boss_roar", "door_open"])
        for cue in log["cues"]:
            self.assertEqual(cue["covered"] + cue["directionLost"] + cue["missed"], cue["occurrences"], cue)
            self.assertLessEqual(len(cue["uncoveredMs"]), 8)
        by_id = {c["id"]: c for c in log["cues"]}
        for f in samples.ac_broken_findings():  # the counts of a card are the params of its finding
            cue = by_id[f["params"]["cueId"]]
            for param, member in (("occurrences", "occurrences"), ("directionLost", "directionLost"), ("missed", "missed"), ("windowMs", "windowMs")):
                if param in f["params"]:
                    self.assertEqual(f["params"][param], cue[member], f)
            if "firstOccurrenceMs" in f["params"]:
                self.assertIn(f["params"]["firstOccurrenceMs"], cue["uncoveredMs"], f)
        # 8.4: ten uncovered occurrences, at ten distinct times, in the eight slices where `timeline.uncovered` is not zero.
        self.assertEqual((log["marks"], log["gapSlots"]), (10, 8))
        self.assertEqual(sum(c["missed"] + c["directionLost"] for c in log["cues"]), 10)
        self.assertEqual(samples.ac_broken_result("Dungeon-0.3/")["logs"][0]["path"], "Dungeon-0.3/session.audio-cues.json")

    def test_the_panels_of_the_other_samples(self):
        by = {(r["sample"], r["kind"]): r for r in self.plan}
        structure = by[("audio-structure", "folder")]["ac"]
        self.assertEqual([(l["path"], l["state"]) for l in structure["logs"]],
                         [("cut.audio-cues.json", "invalid"), ("empty.audio-cues.json", "empty"), ("version2.audio-cues.json", "invalid"), ("wrongtype.audio-cues.json", "invalid")])
        self.assertTrue(all(l["cues"] == [] and l["timeline"] is False for l in structure["logs"]))
        self.assertEqual([(l["declaredCues"], l["declaredVisuals"]) for l in structure["logs"]], [(0, 0), (1, 1), (0, 0), (0, 0)])  # 8.6: the empty log declares `C` and `V`
        many = by[("audio-many", "folder")]["ac"]
        self.assertEqual((many["logsTotal"], many["logsAnalyzed"], len(many["logs"])), (7, 6, 6))
        self.assertEqual(many["logs"][0]["cues"][0]["uncoveredMs"], [2000])  # 8.1: the second footstep, at 2000 ms, is missed
        self.assertEqual((many["logs"][0]["durationMs"], many["logs"][0]["flavorOccurrences"]), (2000, 1))
        self.assertIsNone(by[("audio-not-candidates", "folder")]["ac"])
        self.assertEqual(by[("audio-broken", "zip")]["ac"], by[("audio-broken", "folder")]["ac"])


if __name__ == "__main__":
    unittest.main()
