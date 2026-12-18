"""Tests of the Performance Budget samples of infra/scripts/samples.py (task X14, stage 1): `make samples`.

The captures are generated, never committed, so the tests prove that the bytes the script builds are the sessions of
docs/performance-budget.md 8.2 (frames, scenes, markers, budget, clock), that the numbers of 8.3 and 8.4 follow from them (the
rules of section 4 are worked again here, on the generated rows, by a few lines of independent code), that the output is
deterministic, and that the expectations written next to the samples are the findings of the document and parse. Stage 2
(the smoke, the e2e test and the MCP scenario) is switched on by `samples.PB_WIRED`; this file pins that it is on and what it adds to
the plan. Everything runs in a temporary folder; nothing needs Docker. Run with `make test-infra`.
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

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import samples  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
DOC = (ROOT / "docs" / "performance-budget.md").read_text(encoding="utf-8")
PB_NAMES = ["perf-complete", "perf-broken", "perf-wrapped", "perf-structure", "perf-many", "perf-not-candidates",
            "hostile-perf-too-large", "hostile-perf-too-many-frames"]


def section(start, end):
    return DOC.split(start, 1)[1].split(end, 1)[0]


def parse(profile):
    """The generated document, read as JSON, with its frame rows and the start of each frame relative to the origin."""
    data = samples.pb_session(profile)[0]
    doc = json.loads(data)
    return data, doc, doc["frames"]


def scene_of_frames():
    return [name for name, count in samples.PB_SCENES for _ in range(count)]


def windows(rows, scene, first):
    """4.2: (segment, window n, sumFt) of every frame of a scene, segments cut at a gap of more than 250000 microseconds."""
    out, segment, start = [], 0, None
    for i, (t, ft, *_rest) in enumerate(rows):
        if i > first and rows[i - 1][0] + rows[i - 1][1] + 250000 < t:
            segment += 1
            start = None
        if start is None:
            start = i
        n, total = 0, 0
        for j in range(i, start - 1, -1):
            n, total = n + 1, total + rows[j][1]
            if total >= 500000:
                break
        else:
            out.append((segment, None, None))
            continue
        out.append((segment, n, total))
    return out


class Section82(unittest.TestCase):
    def test_the_scenes_and_the_frame_counts_are_the_document_ones(self):
        self.assertIn("SCENES: menu 250 frames, forest 2000 frames, boss_arena 1000 frames          (3250 frames in all", DOC)
        self.assertEqual(samples.PB_SCENES, (("menu", 250), ("forest", 2000), ("boss_arena", 1000)))
        self.assertEqual(sum(n for _, n in samples.PB_SCENES), 3250)

    def test_the_budget_is_the_one_of_the_document(self):
        block = section("BUDGET    :", "```")
        self.assertIn("default { minFps 30, sustainMs 1000, spikeMs 100, maxSpikes 0, maxDrawCalls 2500, maxMemoryMiB 2048 }", block)
        self.assertEqual(samples.PB_BUDGET["default"], {"minFps": 30, "sustainMs": 1000, "spikeMs": 100, "maxSpikes": 0, "maxDrawCalls": 2500, "maxMemoryMiB": 2048})
        self.assertIn("boss_arena { minFps 45, sustainMs 2000, maxDrawCalls 3000 }", block)
        self.assertIn("forest { maxMemoryGrowthMiBPerMin 60 }", block)
        self.assertEqual({e["id"]: {k: v for k, v in e.items() if k != "id"} for e in samples.PB_BUDGET["scenes"]},
                         {"boss_arena": {"minFps": 45, "sustainMs": 2000, "maxDrawCalls": 3000}, "forest": {"maxMemoryGrowthMiBPerMin": 60}})

    def test_the_smallest_capture_is_the_block_of_8_1(self):
        block = section("### 8.1", "It is `ok`").split("```json\n", 1)[1].split("```", 1)[0]
        self.assertEqual(samples.PB_SMALLEST + "\n", block)

    def test_the_file_layout_is_one_row_per_line_and_one_lf(self):
        data, doc, rows = parse("complete")
        lines = data.decode().split("\n")
        self.assertEqual(lines[0], "{")
        self.assertEqual([line.split(":")[0] for line in lines[1:9]],
                         ['"format"', '"formatVersion"', '"capture"', '"scenes"', '"metrics"', '"budget"', '"markers"', '"frames"'])
        self.assertEqual(lines[8], '"frames": [')
        self.assertEqual(lines[-3:], ["]", "}", ""])
        self.assertTrue(data.endswith(b"}\n") and not data.endswith(b"\n\n"))
        self.assertEqual(len(lines[9:-3]), 3250)
        self.assertTrue(all(line.startswith("[") and line.endswith("],") for line in lines[9:-4]))
        self.assertTrue(lines[-4].endswith("]") and not lines[-4].endswith("],"))
        self.assertEqual(doc["scenes"], ["menu", "forest", "boss_arena"])
        self.assertEqual(doc["metrics"], ["drawCalls", "memoryBytes"])
        self.assertEqual(doc["capture"]["name"], "Racer playtest")
        self.assertEqual(doc["budget"], samples.PB_BUDGET)

    def test_every_number_is_a_plain_integer(self):
        for profile in ("complete", "broken"):
            data = samples.pb_session(profile)[0].decode()
            self.assertIsNone(re.search(r"\d\.\d|[eE][+-]?\d|-\d", data.split('"frames"')[1]), profile)
            for row in parse(profile)[2]:
                self.assertTrue(all(type(v) is int and v >= 0 for v in row) and len(row) == 4)

    def test_the_complete_profile_is_every_frame_20000_microseconds_and_constant(self):
        _, doc, rows = parse("complete")
        scenes = scene_of_frames()
        self.assertEqual({row[1] for row in rows}, {20000})
        self.assertEqual([row[0] for row in rows], [1000000 + 20000 * g for g in range(3250)])
        for row, name in zip(rows, scenes):
            self.assertEqual((row[2], row[3]), {"menu": (200, 300 << 20), "forest": (1200, 600 << 20), "boss_arena": (1800, 900 << 20)}[name])
        self.assertEqual(doc["markers"], [[1000000, 0], [1000000 + 250 * 20000, 1], [1000000 + 2250 * 20000, 2]])

    def test_the_broken_profile_has_the_five_faults_and_nothing_else(self):
        _, complete, base = parse("complete")
        _, doc, rows = parse("broken")
        extra_time = 0
        for g in range(3250):
            t, ft, dc, mem = rows[g]
            expected_ft = 150000 if g in (300, 2200) else 40000 if 2650 <= g <= 2799 else 20000
            expected_dc = 3400 if 2630 <= g <= 2829 else base[g][2]
            f = g - 250
            expected_mem = (600 + f // 20) << 20 if 0 <= f < 2000 else base[g][3]
            self.assertEqual((ft, dc, mem), (expected_ft, expected_dc, expected_mem), g)
            if g > 0:
                gap = 1000000 if g == 3051 else 0
                self.assertEqual(t, rows[g - 1][0] + rows[g - 1][1] + gap, g)
        self.assertEqual(rows[0][0], 1000000)
        self.assertEqual(doc["markers"][1], [rows[250][0], 1])
        self.assertEqual(doc["markers"][2], [rows[2250][0], 2])
        self.assertEqual(doc["markers"][0], [1000000, 0])
        self.assertEqual(complete["budget"], doc["budget"])

    def test_the_sizes_and_hashes_are_the_ones_of_the_table_of_8_2(self):
        text = section("### 8.2", "### 8.3")
        found = {m[0]: (int(m[1]), m[2]) for m in re.findall(r"`(complete|broken)` \*\*(\d+) bytes\*\*, `([0-9a-f]{64})`", text)}
        self.assertEqual(set(found), {"complete", "broken"})
        for profile, (size, digest, frames, duration) in samples.PB_DOC_FILES.items():
            self.assertEqual((size, digest), found[profile], profile)
            self.assertEqual(frames, 3250)
            self.assertIn(f"`durationMs` {duration}" if profile == "broken" else f"the complete sample has {duration}", DOC)

    def test_the_version_of_the_document_is_the_one_the_index_names(self):
        self.assertIn(f"| Version | **{samples.PB_DOC_VERSION}** (format version **1**) |", DOC)
        self.assertEqual(samples.index_of(samples.build_samples(), {})["performanceBudgetDocument"], f"docs/performance-budget.md {samples.PB_DOC_VERSION}")

    def test_the_durations_the_document_states(self):
        self.assertIn("`durationMs` 69260", DOC)
        self.assertIn("the complete sample has 65000", DOC)
        self.assertEqual(samples.pb_session("complete")[1:], (3250, 3, 65000))
        self.assertEqual(samples.pb_session("broken")[1:], (3250, 3, 69260))
        self.assertEqual(sum(row[1] for row in parse("broken")[2]) // 1000, 68260)  # "the 3250 frames sum to 68260 ms of ft"


class TheNumbersOf84AreWorkedAgain(unittest.TestCase):
    """Section 4 on the generated rows, written here independently of the findings that the samples carry."""

    @classmethod
    def setUpClass(cls):
        _, cls.doc, cls.rows = parse("broken")
        cls.scene = scene_of_frames()
        cls.origin = min(cls.rows[0][0], cls.doc["markers"][0][0])
        cls.expected = {f["code"].split(".")[1]: f["params"] for f in samples.pb_broken_findings()}

    def ms(self, g):
        return (self.rows[g][0] - self.origin + 500) // 1000

    def indexes(self, scene):
        return [g for g, name in enumerate(self.scene) if name == scene]

    def test_the_findings_of_the_samples_are_the_json_block_of_8_4(self):
        block = re.search(r"```json\n(.*?)\n```", section("### 8.4", "Why each"), re.S).group(1)
        document = json.loads(block)
        mine = [{"code": f["code"], "severity": f["severity"], "params": f["params"]} for f in samples.pb_broken_findings()]
        self.assertEqual(mine, document)
        self.assertIn("`location.path` `playtest.perf-capture.json`", DOC)
        self.assertEqual(samples.PB_FILE, "playtest.perf-capture.json")

    def test_frame_spikes(self):
        forest = self.indexes("forest")
        spikes = [g for g in forest if self.rows[g][1] > 100 * 1000]
        params = self.expected["frame_spikes"]
        self.assertEqual((len(spikes), spikes[0], self.ms(spikes[0]), max(self.rows[g][1] for g in forest) // 1000),
                         (params["spikeFrames"], params["firstFrameIndex"], params["startMs"], params["worstFrameMs"]))

    def test_draw_calls_over(self):
        boss = self.indexes("boss_arena")
        values = sorted(self.rows[g][2] for g in boss)
        over = [g for g in boss if self.rows[g][2] > 3000]
        params = self.expected["draw_calls_over"]
        self.assertEqual((values[(95 * len(values) + 99) // 100 - 1], values[-1], over[0], self.ms(over[0])),  # rank 950 of 1000
                         (params["drawCallsP95"], params["peakDrawCalls"], params["firstFrameIndex"], params["startMs"]))
        self.assertEqual(len(over), 200)
        self.assertFalse(6800 > 9000)
        self.assertEqual(self.indexes("menu") and max(self.rows[g][2] for g in self.indexes("menu")), 200)

    def test_low_fps_sustained(self):
        boss = self.indexes("boss_arena")
        rows = [self.rows[g] for g in boss]
        counted = windows(rows, "boss_arena", 0)
        slow = [(i, segment) for i, (segment, n, total) in enumerate(counted) if n is not None and n * 1000000 < 45 * total]
        runs, current = [], []
        for i, segment in slow:
            if current and (i != current[-1][0] + 1 or segment != current[-1][1]):
                runs.append(current)
                current = []
            current.append((i, segment))
        runs.append(current)
        self.assertEqual(len(runs), 1)
        first = boss[runs[0][0][0]]
        duration = sum(rows[i][1] for i, _ in runs[0])
        lowest = min(counted[i][1] * 1000000 // counted[i][2] for i, _ in runs[0])
        params = self.expected["low_fps_sustained"]
        self.assertEqual((first, self.ms(first), duration // 1000, lowest, len(runs)),
                         (params["firstFrameIndex"], params["startMs"], params["longestLowFpsMs"], params["lowestFps"], params["lowFpsRuns"]))
        self.assertGreater(duration, 2000 * 1000)
        self.assertFalse(2 * lowest < 45)  # 50 is not under 45: medium
        # frames 401 and 402 of the scene, as the document works them: 23 frames then 22 frames of 500000
        self.assertEqual(counted[401][1:], (23, 500000))
        self.assertEqual(counted[402][1:], (22, 500000))

    def test_the_forest_spikes_do_not_make_a_low_fps_stretch(self):
        forest = self.indexes("forest")
        counted = windows([self.rows[g] for g in forest], "forest", 0)
        self.assertEqual(counted[50][1:], (19, 510000))
        self.assertFalse(any(n is not None and n * 1000000 < 30 * total for _, n, total in counted))

    def test_the_boss_at_45_fps_is_met_by_the_complete_session(self):
        _, _, rows = parse("complete")
        counted = windows(rows, "boss_arena", 0)
        self.assertEqual(counted[100][1:], (25, 500000))  # 25 * 1000000 is not under 45 * 500000
        self.assertFalse(any(n is not None and n * 1000000 < 45 * total for _, n, total in counted))

    def test_memory_growth(self):
        forest = self.indexes("forest")
        n, h = len(forest), 200
        first = sorted(self.rows[g][3] for g in forest[:h])
        last = sorted(self.rows[g][3] for g in forest[-h:])
        start, end = first[(50 * h + 99) // 100 - 1], last[(50 * h + 99) // 100 - 1]
        middle = self.rows[forest[n - h // 2]][0] - self.rows[forest[h // 2]][0]
        rate = (end - start) * 60000000 // middle
        params = self.expected["memory_growth"]
        self.assertEqual((start, end, rate, forest[0], self.ms(forest[0])),
                         (params["memoryStartBytes"], params["memoryEndBytes"], params["growthBytesPerMinute"], params["firstFrameIndex"], params["startMs"]))
        self.assertEqual((start >> 20, end >> 20, middle), (604, 694, 36000000))
        self.assertEqual(rate, 150 << 20)
        self.assertEqual(params["maxGrowthBytesPerMinute"], 60 << 20)
        self.assertEqual(max(self.rows[g][3] for g in forest), 732954624)
        self.assertEqual(n, 2000)
        self.assertEqual((sum(self.rows[g][1] for g in forest) + 500) // 1000, 40260)

    def test_the_gap(self):
        boss = self.indexes("boss_arena")
        gaps = [g for g in range(1, 3250) if self.rows[g][0] - self.rows[g - 1][0] - self.rows[g - 1][1] > 250000]
        params = self.expected["capture_gap"]
        self.assertEqual(gaps, [params["firstFrameIndex"]])
        self.assertIn(gaps[0], boss)
        self.assertEqual((self.ms(gaps[0]), (self.rows[gaps[0]][0] - self.rows[gaps[0] - 1][0] - self.rows[gaps[0] - 1][1]) // 1000),
                         (params["startMs"], params["longestGapMs"]))
        self.assertEqual(sum(self.rows[g][1] for g in boss) // 1000, 23000)  # 850 fast and 150 slow frames, the boss entry of 5.2; the gap is not in it

    def test_the_wrapped_findings_differ_only_by_the_path(self):
        plain, wrapped = samples.pb_broken_findings(), samples.pb_broken_findings("Racer-0.2/")
        for a, b in zip(plain, wrapped):
            self.assertEqual(b["path"], "Racer-0.2/" + a["path"])
            self.assertEqual({k: v for k, v in a.items() if k != "path"}, {k: v for k, v in b.items() if k != "path"})


class GeneratedFiles(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}

    def test_the_names_and_forms(self):
        self.assertEqual([n for n in self.by if n in PB_NAMES], PB_NAMES)
        for name in PB_NAMES:
            self.assertEqual(self.by[name].module, "performance_budget", name)
            self.assertEqual(self.by[name].hostile, name.startswith("hostile-"), name)
        self.assertEqual([n for n in PB_NAMES if not self.by[n].folder], ["perf-wrapped", "hostile-perf-too-large", "hostile-perf-too-many-frames"])
        self.assertTrue(all(self.by[n].zip for n in PB_NAMES))

    def test_the_complete_and_broken_folders_hold_the_one_file(self):
        self.assertEqual(self.by["perf-complete"].tree, {samples.PB_FILE: samples.pb_captures()["complete"]})
        self.assertEqual(self.by["perf-broken"].tree, {samples.PB_FILE: samples.pb_captures()["broken"]})
        for profile, (size, digest, frames, duration) in samples.PB_DOC_FILES.items():
            data = samples.pb_captures()[profile]
            self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (size, digest))

    def test_generating_twice_gives_identical_bytes(self):
        first, second = samples.pb_captures(), samples.pb_captures()
        self.assertEqual(first, second)
        again = {s.name: s.tree for s in samples.build_samples() if s.name in PB_NAMES}
        self.assertEqual(again, {n: self.by[n].tree for n in PB_NAMES})
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            for root in (a, b):
                for name in ("perf-broken", "perf-wrapped"):
                    samples.write_zip(Path(root) / f"{name}.zip", self.by[name].tree, self.by[name].deflate)
            for name in ("perf-broken", "perf-wrapped"):
                self.assertEqual((Path(a) / f"{name}.zip").read_bytes(), (Path(b) / f"{name}.zip").read_bytes())

    def test_the_wrapped_zip_is_the_broken_folder_in_a_wrapper_with_the_macos_entry_beside_it(self):
        self.assertEqual(sorted(self.by["perf-wrapped"].tree), ["Racer-0.2/playtest.perf-capture.json", "__MACOSX/._playtest.perf-capture.json"])
        self.assertEqual(self.by["perf-wrapped"].tree["Racer-0.2/playtest.perf-capture.json"], self.by["perf-broken"].tree[samples.PB_FILE])
        text = section("### 8.5", "### 8.6")
        self.assertIn("`Racer-0.2/playtest.perf-capture.json`", text)
        self.assertIn("`__MACOSX/._playtest.perf-capture.json`", text)

    def test_the_invalid_documents_are_the_ones_of_8_6(self):
        text = section("### 8.6", "### 8.7")
        self.assertIn('`H` stands for `"format":"shipcheck.perf-capture","formatVersion":1`', text)
        self.assertIn('`S` for `"scenes":["a"]`', text)
        self.assertEqual(samples.PB_H, '"format":"shipcheck.perf-capture","formatVersion":1')
        self.assertIn("| `[]` | `wrong_type` | `\"\"` |", text)
        self.assertIn("| `{ \"format\": ` (cut off) / an empty file | `syntax` (`location.line` 1) |", text)
        self.assertIn("| `{H` with `formatVersion` 2 and `\"frames\":[[true]]}` (the only finding) | `unsupported_version` | `/formatVersion` |", text)
        self.assertIn("`{H,S,\"frames\":[]}` is `ok` as a document but has no frame: state `empty`, and one `performance_budget.capture_empty` (`medium`)", text)
        with self.assertRaises(ValueError):
            json.loads(samples.PB_CUT)
        self.assertEqual(json.loads(samples.PB_WRONG_TYPE), [])
        version2 = json.loads(samples.PB_VERSION_2)
        self.assertEqual((version2["formatVersion"], version2["frames"], version2["format"]), (2, [[True]], "shipcheck.perf-capture"))
        empty = json.loads(samples.PB_EMPTY)
        self.assertEqual((empty["format"], empty["formatVersion"], empty["scenes"], empty["frames"]), ("shipcheck.perf-capture", 1, ["a"], []))
        structure = self.by["perf-structure"].tree
        self.assertEqual(sorted(structure), ["cut.perf-capture.json", "empty.perf-capture.json", "version2.perf-capture.json", "wrongtype.perf-capture.json"])
        for data in structure.values():
            self.assertTrue(data.endswith(b"\n") and data.count(b"\n") == 1)  # one line and one LF

    def test_seven_valid_captures_and_the_names_that_are_not_candidates(self):
        many = self.by["perf-many"].tree
        self.assertEqual(len(many), 7)
        self.assertEqual({v for v in many.values()}, {(samples.PB_SMALLEST + "\n").encode()})
        text = section("**Files that are not candidates:**", "An input with only these")
        names = sorted(self.by["perf-not-candidates"].tree)
        for name in names:
            if name != samples.MANIFEST_NAME:
                self.assertIn(f"`{name}`", text)
        self.assertIn("`shipcheck.manifest.json`", text)
        self.assertEqual(len(names), 6)
        self.assertIn("Seven valid captures: the first six are judged and one `performance_budget.captures_not_analyzed`", text + DOC)

    def test_the_two_limits_are_one_byte_over(self):
        big = self.by["hostile-perf-too-large"].tree["big.perf-capture.json"]
        self.assertEqual(len(big), 8 * 1024 * 1024 + 1)
        self.assertTrue(big.endswith(b"\n"))
        self.assertIn("8 MiB + 1 bytes", DOC)
        many = self.by["hostile-perf-too-many-frames"].tree["many-frames.perf-capture.json"]
        document = json.loads(many)
        self.assertEqual(len(document["frames"]), 250001)
        self.assertEqual(document["frames"][-1], [250000, 1])
        self.assertEqual(many.count(b"\n"), 1)
        self.assertLess(len(many), 8 * 1024 * 1024)  # judged by the frame count, not the size
        self.assertIn("250001 frames `[n,1]`", DOC)

    def test_every_generated_zip_is_written_and_read_back_by_the_verify_of_the_script(self):
        with tempfile.TemporaryDirectory() as folder:
            out = io.StringIO()
            self.assertEqual(samples.main(["generate", folder], out, sys.stderr), 0, out.getvalue())
            names = zipfile.ZipFile(Path(folder) / "zips" / "perf-wrapped.zip").namelist()
            self.assertEqual(names, ["Racer-0.2/playtest.perf-capture.json", "__MACOSX/._playtest.perf-capture.json"])
            self.assertFalse((Path(folder) / "folders" / "perf-wrapped").exists())
            self.assertFalse((Path(folder) / "folders" / "hostile-perf-too-large").exists())
            index = json.loads((Path(folder) / "samples.json").read_text(encoding="utf-8"))
            self.assertEqual(index["performanceBudget"], {"wired": True})  # the plan is the `e2e` member only, not a second copy
            self.assertEqual([r for r in index["e2e"] if r["sample"].startswith("perf-")], json.loads(json.dumps([{**run, "bi": None, "is": None, "moduleStatus": {**run["moduleStatus"], "audio_cues": "skipped", "ui_contrast": "skipped", "layout_stress": "skipped", "session_stability": "skipped"}} for run in samples.pb_plan()])))


class TheExpectations(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}
        cls.plan = samples.pb_plan()
        rows = re.findall(r"(?m)^\| `(performance_budget\.[a-z_]+)` \| ([^|]+) \| ([^|]+) \| (PB\d) \|$", section("### 5.1 Findings", "**Param typing"))
        cls.catalogue = {code: (re.findall(r"`(\w+)`", severity), [p for p in re.findall(r"`(\w+)`", params) if p != "null"]) for code, severity, params, _ in rows}

    def test_the_catalogue_of_the_document_was_read(self):
        self.assertEqual(len(self.catalogue), 11)

    def test_every_finding_is_a_code_of_the_catalogue_with_its_severity_and_exactly_its_params(self):
        seen = set()
        for run in self.plan:
            for f in run["findings"]:
                severities, params = self.catalogue[f["code"]]
                self.assertIn(f["severity"], severities, f)
                self.assertEqual(sorted(f["params"]), sorted(params), f)
                self.assertTrue(all(type(v) is int or isinstance(v, str) for v in f["params"].values()))
                self.assertTrue(f["path"] is None or f["path"].endswith(samples.PB_SUFFIX), f)
                seen.add(f["code"])
        self.assertEqual(seen, {"performance_budget." + n for n in ("capture_gap", "draw_calls_over", "frame_spikes", "low_fps_sustained",
                                                                     "memory_growth", "capture_invalid", "capture_empty", "captures_not_analyzed")})

    def test_the_problems_and_pointers_of_the_structure_sample_are_the_table_of_8_6(self):
        expected = self.by["perf-structure"].expected
        found = [f for run in self.plan if run["sample"] == "perf-structure" for f in run["findings"]]
        self.assertEqual([f["code"] for f in found], expected["codes"])
        self.assertEqual([f["params"].get("captureProblem") for f in found], expected["problems"])
        self.assertEqual([f["params"].get("capturePointer") for f in found], expected["pointers"])
        self.assertEqual([f["path"] for f in found], sorted(f["path"] for f in found))  # the ordinal order of the paths

    def test_a_plan_run_names_a_sample_and_a_form_it_has_and_shows_the_codes_the_sample_is_meant_to_give(self):
        for run in self.plan:
            sample = self.by[run["sample"]]
            self.assertTrue(sample.folder if run["kind"] == "folder" else sample.zip, run)
            self.assertFalse(sample.hostile)
            self.assertEqual(run["modules"], ["performance_budget"])
            self.assertEqual([f["code"] for f in run["findings"]], sample.expected["codes"], run)

    def test_the_folder_and_the_zip_of_a_sample_show_the_same_findings(self):
        seen = {}
        for run in self.plan:
            seen.setdefault(run["sample"], set()).add(json.dumps([run["findings"], run["pb"]], sort_keys=True))
        self.assertTrue(all(len(v) == 1 for v in seen.values()), seen)
        self.assertEqual(set(seen), {n for n in PB_NAMES if not n.startswith("hostile-")})

    def test_the_result_numbers_are_the_ones_of_the_document(self):
        complete = next(r for r in self.plan if r["sample"] == "perf-complete")["pb"]["captures"][0]
        broken = next(r for r in self.plan if r["sample"] == "perf-broken")["pb"]["captures"][0]
        self.assertEqual((complete["frames"], complete["markers"], complete["durationMs"], complete["scenes"]), (3250, 3, 65000, ["menu", "forest", "boss_arena"]))
        self.assertEqual((broken["frames"], broken["markers"], broken["durationMs"], broken["scenes"]), (3250, 3, 69260, ["forest", "boss_arena", "menu"]))
        self.assertIn("`capturesTotal` 1, `capturesAnalyzed` 1", DOC)
        many = next(r for r in self.plan if r["sample"] == "perf-many")["pb"]
        self.assertEqual((many["capturesTotal"], many["capturesAnalyzed"], len(many["captures"])), (7, 6, 6))
        self.assertEqual({(c["frames"], c["markers"], c["durationMs"]) for c in many["captures"]}, {(4, 2, 80)})
        self.assertIn("(4 frames, `durationMs` 80)", DOC)
        skipped = next(r for r in self.plan if r["sample"] == "perf-not-candidates")
        self.assertEqual((skipped["findings"], skipped["pb"], skipped["moduleStatus"]), ([], None, {"build_integrity": "skipped", "input_sequence": "skipped", "performance_budget": "skipped"}))

    def test_the_switch_is_on_and_the_plan_of_the_ui_asks_for_these_runs_after_the_older_ones(self):
        self.assertIs(samples.PB_WIRED, True)
        plan = samples.e2e_plan()
        added = [r for r in plan if r["sample"].startswith("perf-")]
        self.assertEqual(len(added), len(self.plan))
        first = plan.index(added[0])
        self.assertEqual(plan[first:first + len(added)], added)  # appended, in the order of pb_plan() (the Audio Cues runs of X15 and the UI Contrast runs of X16 come after them)
        self.assertTrue(all(r["bi"] is None and r["is"] is None for r in added))
        self.assertEqual(json.loads(json.dumps(plan)), json.loads(json.dumps(samples.index_of(samples.build_samples(), {})["e2e"])))

    def test_every_run_of_the_plan_has_the_module_rows_the_page_shows(self):
        for run in samples.e2e_plan():
            self.assertEqual(sorted(run["moduleStatus"]), ["audio_cues", "build_integrity", "input_sequence", "layout_stress", "performance_budget", "session_stability", "ui_contrast"], run)
            if run["sample"].startswith("perf-"):
                self.assertEqual(run["moduleStatus"]["build_integrity"], "skipped")
                self.assertEqual(run["moduleStatus"]["input_sequence"], "skipped")
                self.assertEqual(run["moduleStatus"]["audio_cues"], "skipped")
                self.assertEqual(run["moduleStatus"]["ui_contrast"], "skipped")
            elif not run["sample"].startswith(("audio-", "ui-")):  # an input without captures: the module has nothing to read
                self.assertEqual(run["moduleStatus"]["performance_budget"], "skipped", run)

    def test_the_syntax_finding_carries_line_1_and_no_other_finding_of_the_sample_has_a_line(self):
        expected = self.by["perf-structure"].expected
        self.assertEqual(expected["lines"], [1, None, None, None])
        self.assertEqual(expected["problems"][0], "syntax")
        self.assertIn("`syntax` (`location.line` 1)", DOC)
        self.assertEqual([i for i, p in enumerate(expected["problems"]) if p == "syntax"], [i for i, n in enumerate(expected["lines"]) if n is not None])

    def test_the_smoke_of_build_integrity_and_the_old_plan_do_not_see_the_new_samples(self):
        index = samples.index_of(samples.build_samples(), {})
        modules = {e["name"]: e["module"] for e in index["samples"]}
        self.assertEqual({modules[n] for n in PB_NAMES}, {"performance_budget"})
        smoke = (ROOT / "infra" / "scripts" / "smoke_bi.py").read_text(encoding="utf-8")
        self.assertIn('if sample.get("module", MODULE) != MODULE:', smoke)


if __name__ == "__main__":
    unittest.main()
