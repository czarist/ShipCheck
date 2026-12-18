"""Tests of the Session Stability samples of infra/scripts/samples.py (task X18): `make samples`.

The files are generated, never committed, so the tests prove that the bytes the script builds are the sessions of
docs/session-stability.md 8.2 (size and SHA-256 read from the document itself, the layout paragraph, the code block of 8.1), that the
numbers of 8.3 and 8.4 follow from them (the estimator of 4.2 to 4.6 worked again here, on the generated samples, by a few lines of
independent code: binned lower medians, the lower-median Theil-Sen of exact fractions, the step removal, plateau and recovery, the gaps),
that the output is deterministic, and that the expectations written next to the samples are the findings of the document. Stage 1 only:
the smoke, the e2e test and the MCP scenario do not ask for these runs until `samples.SS_WIRED` is switched on in stage 2; this file pins
that it is off and that the plan is ready. Everything runs in a temporary folder; nothing needs Docker. Run with `make test-infra`.
"""
import hashlib
import io
import json
import re
import sys
import tempfile
import unittest
import zipfile
from fractions import Fraction
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import samples  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
DOC = (ROOT / "docs" / "session-stability.md").read_text(encoding="utf-8")
SS_NAMES = ["session-complete", "session-broken", "session-wrapped", "session-structure", "session-many", "session-not-candidates",
            "hostile-session-too-large", "hostile-session-too-many-samples", "hostile-session-too-many-file-samples", "hostile-session-25-problems"]
HOSTILE_ZIP_ONLY = ["hostile-session-too-large", "hostile-session-too-many-samples", "hostile-session-too-many-file-samples"]
MIB = 1048576


def section(start, end):
    return DOC.split(start, 1)[1].split(end, 1)[0]


def parse(profile):
    data = samples.ss_session(profile)[0]
    return data, json.loads(data)


def resources(profile):
    """id -> (kind, unit, [(t, v), ...]) of a generated file."""
    return {r["id"]: (r["kind"], r["unit"], [tuple(row) for row in r["samples"]]) for r in parse(profile)[1]["resources"]}


def lower_median(values):
    ordered = sorted(values)
    return ordered[(len(ordered) - 1) // 2]


def rate_per_minute(points):
    """4.3: the lower median of the exact pairwise slopes, floor(60000 * num / den)."""
    slopes = sorted(Fraction(points[j][1] - points[i][1], points[j][0] - points[i][0])
                    for i in range(len(points)) for j in range(i + 1, len(points)))
    s = slopes[(len(slopes) - 1) // 2]
    return (60000 * s.numerator) // s.denominator  # the denominator is positive: a floor toward minus infinity


def analyse(rows, origin, warmup=300000, limit=5242880):
    """4.2 to 4.6 on the rows [(t, v)] of one resource, written once more here, with integers and Fractions only."""
    window = [(t - origin, v) for t, v in rows if t - origin >= warmup]
    out = {"samples": len(rows), "windowSamples": len(window)}
    if not window:
        return out | {"analyzedMs": 0, "binsFilled": 0, "gaps": 0, "longestGapMs": 0, "firstGapMs": None, "notJudged": "too_short", "points": []}
    a, e = warmup, window[-1][0]
    length = e - a
    intervals = [(b[0] - p[0], b[0]) for p, b in zip(window, window[1:])]
    gaps = [(d, x) for d, x in intervals if d > 60000]
    bins = {}
    for x, v in window:
        bins.setdefault(0 if length == 0 else min(31, ((x - a) * 32) // length), []).append(v)
    points = [(a + ((2 * k + 1) * length) // 64, lower_median(bins[k])) for k in sorted(bins)]
    out |= {"analyzedMs": length, "binsFilled": len(points), "gaps": len(gaps), "longestGapMs": max([d for d, _ in intervals], default=0),
            "firstGapMs": gaps[0][1] if gaps else None, "points": points}
    if length < 900000:
        return out | {"notJudged": "too_short"}
    if len(window) < 64:
        return out | {"notJudged": "too_few_samples"}
    if len(points) < 24:
        return out | {"notJudged": "too_few_bins"}
    values = [v for _, v in points]
    increments = [values[j + 1] - values[j] for j in range(len(values) - 1)]
    typical = lower_median(increments)
    excess = [d - typical for d in increments]
    size = max(excess)
    j = excess.index(size)
    levels = lambda vs: (lower_median(vs[:4]), lower_median(vs[-4:]), max(vs))  # noqa: E731
    measured = levels(values)
    step = size >= 10 * limit and 2 * (measured[1] - values[j]) >= size
    judged = [v - size if step and k > j else v for k, v in enumerate(values)]
    series = [(c, v) for (c, _), v in zip(points, judged)]
    r, t = rate_per_minute(series), rate_per_minute(series[-8:])
    start, end, peak = levels(judged)
    growing = r > limit
    plateau, recovered = 4 * t <= limit, peak > start and 2 * (peak - end) >= peak - start
    leak = growing and not plateau and not recovered
    trend = "growing" if leak else "step" if step else "recovered" if growing and recovered else "plateau" if growing and plateau else "stable"
    return out | {"notJudged": None, "measured": measured, "rate": r, "tail": t, "step": (size, points[j + 1][0]) if step else None, "trend": trend,
                  "severity": None if not leak else "high" if r > 4 * limit else "medium", "values": values, "typical": typical,
                  "rawRate": rate_per_minute(points)}


def analyse_file(profile):
    files = resources(profile)
    origin = min(t for _, _, rows in files.values() for t, _ in rows)
    return origin, {ident: analyse(rows, origin, 300000, 5242880 if unit == "bytes" else 10) for ident, (_, unit, rows) in files.items()}


class Section82(unittest.TestCase):
    def test_the_sizes_and_hashes_are_the_ones_of_the_paragraph_of_8_2(self):
        text = section("### 8.2", "For both profiles")
        found = {m[0]: (int(m[1]), m[2]) for m in re.findall(r"`(complete|broken)` \*\*(\d+) bytes\*\*, `([0-9a-f]{64})`", text)}
        self.assertEqual(set(found), {"complete", "broken"})
        for profile, (size, digest, *_rest) in samples.SS_DOC_FILES.items():
            self.assertEqual((size, digest), found[profile], profile)
            data = samples.ss_sessions()[profile]
            self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (size, digest), profile)

    def test_the_file_layout_is_the_paragraph_of_the_document(self):
        data, doc = parse("complete")
        lines = data.decode().split("\n")
        self.assertEqual(lines[:6], ["{", '"format": "shipcheck.session-stability",', '"formatVersion": 1,',
                                     '"session": {"name": "Soak test, 60 minutes"},', '"resources": [',
                                     '{"id": "process_memory", "kind": "memory", "unit": "bytes", "samples": ['])
        self.assertEqual(lines[6], f"[7200000,{597 * MIB}],")  # (600 + 0) MiB + w(0), which is -3 MiB
        self.assertEqual(lines[-5:], ["[10800000,32]", "]}", "]", "}", ""])
        self.assertTrue(data.endswith(b"]}\n]\n}\n") and not data.endswith(b"\n\n"))
        self.assertIn(b'\n[10800000,32]\n]}\n]\n}\n', data)
        self.assertEqual(list(doc), ["format", "formatVersion", "session", "resources"])
        self.assertEqual(doc["session"], {"name": "Soak test, 60 minutes"})
        for text in ("`{`, then the lines", "`\"format\": \"shipcheck.session-stability\",`", "`\"formatVersion\": 1,`",
                     "`\"session\": {\"name\": \"Soak test, 60 minutes\"},`", "`\"resources\": [`",
                     "`{\"id\": \"process_memory\", \"kind\": \"memory\", \"unit\": \"bytes\", \"samples\": [`",
                     "members in the order `id`, `kind`, `unit`, `samples`", "one row `[t,v]` per line (no spaces)", "and one LF"):
            self.assertIn(text, section("### 8.2", "### 8.3"))
        self.assertIn("The folder of a sample holds one file, `soak.session-stability.json`", DOC)
        for profile in ("complete", "broken"):
            for r in parse(profile)[1]["resources"]:
                self.assertEqual(list(r), ["id", "kind", "unit", "samples"])
                self.assertTrue(all(len(row) == 2 and all(type(x) is int for x in row) for row in r["samples"]))

    def test_the_first_row_of_a_file_is_the_wobble_below_the_start_value(self):
        self.assertEqual(samples.ss_wobble(0), -3 * MIB)
        self.assertEqual(resources("complete")["process_memory"][2][0], (7200000, 597 * MIB))
        self.assertEqual(resources("broken")["process_memory"][2][0], (7200000, 797 * MIB))

    def test_the_counts_the_document_states(self):
        self.assertEqual(samples.ss_session("complete")[1:], (3, 1083))
        self.assertEqual(samples.ss_session("broken")[1:], (5, 1498))
        self.assertEqual({k: len(v[2]) for k, v in resources("complete").items()}, {"process_memory": 361, "open_handles": 361, "worker_threads": 361})
        self.assertEqual({k: len(v[2]) for k, v in resources("broken").items()},
                         {"process_memory": 361, "gpu_memory": 361, "open_handles": 342, "worker_threads": 361, "scene_objects": 73})
        for text in ("`declaredResources` 3, `samples` 1083, `durationMs` 3600000, `warmupMs` 300000", "`declaredResources` 5, `samples` 1498, `durationMs` 3600000"):
            self.assertIn(text, DOC)
        self.assertEqual([(k, v[0], v[1]) for k, v in resources("broken").items()],
                         [("process_memory", "memory", "bytes"), ("gpu_memory", "gpu_memory", "bytes"), ("open_handles", "handles", "count"),
                          ("worker_threads", "threads", "count"), ("scene_objects", "objects", "count")])

    def test_the_origin_the_step_of_the_clock_and_the_hole(self):
        for profile in ("complete", "broken"):
            for _, _, rows in resources(profile).values():
                self.assertTrue(all(t == 7200000 + 10000 * ((t - 7200000) // 10000) for t, _ in rows))
                self.assertEqual(rows[0][0], 7200000)
        handles = resources("broken")["open_handles"][2]
        index = {(t - 7200000) // 10000 for t, _ in handles}
        self.assertEqual(sorted(set(range(361)) - index), list(range(250, 269)))
        gaps = [(b[0] - a[0], (b[0] - 7200000)) for a, b in zip(handles, handles[1:]) if b[0] - a[0] > 10000]
        self.assertEqual(gaps, [(200000, 2690000)])
        self.assertEqual(resources("broken")["scene_objects"][2][-1], (7200000 + 720000, 4072))

    def test_the_version_of_the_document_is_the_one_the_index_names(self):
        self.assertIn(f"| Version | **{samples.SS_DOC_VERSION}** (format version **1**) |", DOC)
        index = samples.index_of(samples.build_samples(), {})
        self.assertEqual(index["sessionStabilityDocument"], f"docs/session-stability.md {samples.SS_DOC_VERSION}")

    def test_a_change_of_the_generator_fails_instead_of_writing_other_bytes(self):
        with mock.patch.dict(samples.SS_DOC_FILES, {"broken": (28186, "0" * 64, 5, 1498)}):
            with self.assertRaises(AssertionError):
                samples.ss_sessions()
        with mock.patch.dict(samples.SS_DOC_FILES, {"complete": (18648, samples.SS_DOC_FILES["complete"][1], 3, 1082)}):
            with self.assertRaises(AssertionError):
                samples.ss_sessions()


class TheNumbersOf83And84AreWorkedAgain(unittest.TestCase):
    """4.2 to 4.6 on the generated samples, written here independently of the findings that the samples carry."""

    @classmethod
    def setUpClass(cls):
        cls.origin_c, cls.complete = analyse_file("complete")
        cls.origin_b, cls.broken = analyse_file("broken")

    def test_the_origin_is_the_smallest_time_and_the_window_is_the_one_of_8_2(self):
        self.assertEqual((self.origin_c, self.origin_b), (7200000, 7200000))
        for found in (self.complete, self.broken):
            for ident in ("process_memory", "worker_threads"):
                r = found[ident]
                self.assertEqual((r["windowSamples"], r["analyzedMs"], r["binsFilled"], r["gaps"], r["longestGapMs"]), (331, 3300000, 32, 0, 10000), ident)
        self.assertEqual([c for c, _ in self.complete["process_memory"]["points"]][:2] + [self.complete["process_memory"]["points"][15][0],
                                                                                          self.complete["process_memory"]["points"][31][0]],
                         [351562, 454687, 1898437, 3548437])
        self.assertIn("`c_0 = 351562`, `c_1 = 454687`, `c_15 = 1898437` and `c_31 = 3548437`", DOC)

    def test_a_bin_holds_ten_or_eleven_samples(self):
        counts = {}
        for i in range(30, 361):
            k = min(31, ((i - 30) * 32) // 330)  # the last sample of the window is in bin 31
            counts[k] = counts.get(k, 0) + 1
        self.assertEqual(set(counts.values()), {10, 11})
        self.assertEqual(len(counts), 32)

    def test_the_complete_sample_is_stable_everywhere(self):
        mem = self.complete["process_memory"]
        medians = [v // MIB for _, v in mem["points"]]
        self.assertEqual([k for k, m in enumerate(medians) if m == 839], [1, 5, 7, 18, 20, 24, 26])
        self.assertEqual({m for m in medians if m != 839}, {840})
        self.assertEqual(mem["measured"], (840 * MIB, 840 * MIB, 840 * MIB))
        slopes = [(b[1] - a[1]) for i, a in enumerate(mem["points"]) for b in mem["points"][i + 1:]]
        self.assertEqual((len(slopes), sum(1 for s in slopes if s == 0)), (496, 321))  # 25 bins at 840 and 7 at 839: C(25,2) + C(7,2)
        self.assertEqual((mem["rate"], mem["tail"], mem["trend"], mem["step"], mem["severity"]), (0, 0, "stable", None, None))
        self.assertEqual(mem["typical"], 0)
        self.assertEqual(max(d - mem["typical"] for d in [b - a for a, b in zip(mem["values"], mem["values"][1:])]), MIB)  # under 10 * L
        handles = self.complete["open_handles"]
        self.assertEqual(({v for _, v in handles["points"]}, handles["measured"], handles["trend"]), ({401}, (401, 401, 401), "stable"))
        threads = self.complete["worker_threads"]
        self.assertEqual((threads["measured"], threads["rate"], threads["trend"]), ((32, 32, 32), 0, "stable"))
        self.assertTrue(all(r["notJudged"] is None and r["trend"] == "stable" and r["severity"] is None for r in self.complete.values()))

    def test_the_leak_of_the_broken_sample(self):
        mem = self.broken["process_memory"]
        medians = [Fraction(v, MIB) for _, v in mem["points"]]
        listed = [Fraction(x) for x in "800, 799, 800, 813, 839, 865, 891.5, 917.5, 943.5, 970, 996, 1022, 1048.5, 1074.5, 1100.5, 1119.5, 1153, 1172, "
                  "1198, 1224.5, 1250.5, 1276.5, 1303, 1329, 1355, 1381.5, 1407.5, 1433.5, 1460, 1486, 1512, 1538.5".split(", ")]
        self.assertEqual(medians, listed)
        self.assertIn("`800, 799, 800, 813, 839, 865, 891.5, 917.5, 943.5, 970, 996, 1022, 1048.5, 1074.5, 1100.5, 1119.5, 1153, 1172, 1198, 1224.5, "
                      "1250.5, 1276.5, 1303, 1329, 1355, 1381.5, 1407.5, 1433.5, 1460, 1486, 1512, 1538.5`", DOC)
        self.assertEqual(mem["measured"], (838860800, 1558183936, 1613234176))
        self.assertEqual((mem["typical"], mem["step"]), (27262976, None))
        increments = [b - a for a, b in zip(mem["values"], mem["values"][1:])]
        self.assertEqual(max(d - mem["typical"] for d in increments), 7864320)  # 7.5 MiB, under 10 * L = 52428800
        self.assertEqual((mem["rate"], mem["tail"]), (15733657, 15963775))
        self.assertEqual(mem["rate"] - 15 * MIB, 5017)  # the ramp is exactly 15 MiB per minute: within 0.04 percent
        self.assertEqual((4 * mem["tail"] <= 5242880, 2 * (1613234176 - 1558183936) >= 1613234176 - 838860800), (False, False))
        self.assertEqual((mem["trend"], mem["severity"]), ("growing", "medium"))
        self.assertFalse(mem["rate"] > 4 * 5242880)  # 20971520: not high
        # 406 of the 496 pairs lie in the ramp (the 29 bins 3 to 31)
        self.assertEqual(29 * 28 // 2, 406)
        self.assertEqual(mem["analyzedMs"], 3300000)

    def test_the_step_of_the_gpu_memory_and_what_theil_sen_alone_would_say(self):
        gpu = self.broken["gpu_memory"]
        self.assertEqual([v // MIB for _, v in gpu["points"]], [1024] * 15 + [1536] * 17)
        increments = [b - a for a, b in zip(gpu["values"], gpu["values"][1:])]
        self.assertEqual([k for k, d in enumerate(increments) if d], [14])
        self.assertEqual((gpu["typical"], gpu["step"]), (0, (536870912, 1898437)))
        self.assertEqual(2 * (1610612736 - 1073741824), 1073741824)
        self.assertGreaterEqual(536870912, 10 * 5242880)
        self.assertEqual((gpu["rate"], gpu["tail"], gpu["trend"], gpu["severity"]), (0, 0, "step", None))
        self.assertEqual((gpu["measured"], gpu["rawRate"]), ((1073741824, 1610612736, 1610612736), 11155759))
        self.assertGreater(gpu["rawRate"], 5242880)  # a step read as growth: the reason 4.5 removes it first

    def test_the_handles_grow_and_stop_so_they_are_a_plateau_with_a_hole_in_the_data(self):
        handles = self.broken["open_handles"]
        self.assertEqual((handles["samples"], handles["windowSamples"], handles["binsFilled"], handles["gaps"], handles["longestGapMs"],
                          handles["firstGapMs"]), (342, 312, 31, 1, 200000, 2690000))
        values = [v for _, v in handles["points"]]
        self.assertEqual(values, [480, 560, 640, 728, 808, 888, 976, 1056, 1136, 1224, 1304, 1384, 1472, 1552, 1632, 1712, 1800, 1880] + [1960] * 13)
        self.assertEqual(handles["points"][22][0], self.broken["process_memory"]["points"][23][0])  # bin 22 is the empty one: the points shift by one
        self.assertEqual((handles["typical"], max(d - handles["typical"] for d in [b - a for a, b in zip(values, values[1:])])), (80, 8))
        self.assertEqual((handles["rate"], handles["tail"], handles["measured"]), (32, 0, (560, 1960, 1960)))
        self.assertEqual((handles["trend"], handles["severity"], handles["step"]), ("plateau", None, None))
        self.assertEqual(31 * 30 // 2, 465)  # 465 pairs, the median at index 232
        self.assertTrue(handles["rate"] > 10 and 4 * handles["tail"] <= 10)

    def test_the_short_resource_is_not_judged_and_the_flat_one_is_stable(self):
        scene = self.broken["scene_objects"]
        self.assertEqual((scene["samples"], scene["windowSamples"], scene["analyzedMs"], scene["binsFilled"], scene["notJudged"]),
                         (73, 43, 420000, 32, "too_short"))
        self.assertEqual((scene["gaps"], scene["longestGapMs"]), (0, 10000))
        threads = self.broken["worker_threads"]
        self.assertEqual((threads["trend"], threads["rate"], threads["measured"]), ("stable", 0, (32, 32, 32)))

    def test_only_the_four_findings_of_the_document_come_out_and_in_the_order_of_the_resources(self):
        leaking = [k for k, r in self.broken.items() if r["notJudged"] is None and r["severity"]]
        stepped = [k for k, r in self.broken.items() if r["notJudged"] is None and r["step"]]
        gapped = [k for k, r in self.broken.items() if r["gaps"]]
        short = [k for k, r in self.broken.items() if r["notJudged"]]
        self.assertEqual((leaking, stepped, gapped, short), (["process_memory"], ["gpu_memory"], ["open_handles"], ["scene_objects"]))
        self.assertEqual([k for k, r in self.broken.items() if r["trend" if r["notJudged"] is None else "notJudged"] == "stable"], ["worker_threads"])

    def test_the_findings_of_the_samples_are_the_json_block_of_8_4(self):
        block = json.loads(section("### 8.4", "Why each").split("```json\n", 1)[1].split("```", 1)[0])
        found = samples.ss_broken_findings()
        self.assertEqual([{"code": b["code"], "severity": b["severity"], "params": b["params"]} for b in block],
                         [{"code": f["code"], "severity": f["severity"], "params": f["params"]} for f in found])
        self.assertEqual(len(found), 4)
        self.assertTrue(all(f["path"] == "soak.session-stability.json" for f in found))

    def test_every_param_agrees_with_the_independent_numbers(self):
        by = {f["code"].split(".")[1]: f["params"] for f in samples.ss_broken_findings()}
        mem, gpu, handles, scene = (self.broken[k] for k in ("process_memory", "gpu_memory", "open_handles", "scene_objects"))
        leak = by["bytes_leak_suspected"]
        self.assertEqual((leak["trendBytesPerMinute"], leak["startBytes"], leak["endBytes"], leak["analyzedMs"], leak["maxTrendBytesPerMinute"]),
                         (mem["rate"], mem["measured"][0], mem["measured"][1], mem["analyzedMs"], 5242880))
        step = by["bytes_step_up"]
        self.assertEqual((step["stepBytes"], step["stepMs"], step["minStepBytes"]), (gpu["step"][0], gpu["step"][1], 10 * 5242880))
        gap = by["series_gap"]
        self.assertEqual((gap["sampleGaps"], gap["longestSampleGapMs"], gap["firstGapMs"], gap["maxGapMs"]),
                         (handles["gaps"], handles["longestGapMs"], handles["firstGapMs"], 60000))
        nj = by["resource_not_judged"]
        self.assertEqual((nj["analyzedMs"], nj["windowSamples"], nj["binsFilled"], nj["notJudgedReason"], nj["minAnalyzedMs"], nj["minSamples"], nj["minBins"]),
                         (scene["analyzedMs"], scene["windowSamples"], scene["binsFilled"], scene["notJudged"], 900000, 64, 24))
        self.assertEqual([f["severity"] for f in samples.ss_broken_findings()], ["medium", "low", "low", "low"])

    def test_the_findings_are_in_the_canonical_order_of_the_core(self):
        found = samples.ss_broken_findings()
        key = lambda f: (f["code"], json.dumps(f["params"], sort_keys=True, separators=(",", ":")))  # noqa: E731
        self.assertEqual(found, sorted(found, key=key))

    def test_the_result_table_of_8_4_is_what_the_independent_code_computes(self):
        rows = re.findall(r"(?m)^\| `(\w+)` \| (\d+) \| (\d+) \| (\d+) \| (\d+) \| (\d+) \| (\d+) \| (\d+) \| `(\w+)` \| (\S+) \| (\S+) \| (\S+) \| (\S+) \| (\S+) "
                          r"\| (\S+) \| (\S+) \|$", section("### 8.4", "### 8.5"))
        self.assertEqual([r[0] for r in rows], ["process_memory", "gpu_memory", "open_handles", "scene_objects", "worker_threads"])
        num = lambda x: None if x == "`null`" else int(x)  # noqa: E731
        for ident, samples_n, window, analyzed, bins, gaps, longest, limit, trend, start, end, peak, rate, tail, size, step_ms in rows:
            r = self.broken[ident]
            self.assertEqual((r["samples"], r["windowSamples"], r["analyzedMs"], r["binsFilled"], r["gaps"], r["longestGapMs"]),
                             tuple(int(x) for x in (samples_n, window, analyzed, bins, gaps, longest)), ident)
            self.assertEqual(int(limit), 5242880 if ident in ("process_memory", "gpu_memory") else 10, ident)
            if trend == "not_judged":
                self.assertIsNotNone(r["notJudged"], ident)
                continue
            self.assertEqual((r["trend"], *r["measured"], r["rate"], r["tail"]), (trend, int(start), int(end), int(peak), int(rate), int(tail)), ident)
            self.assertEqual(r["step"], None if num(size) is None else (int(size), int(step_ms)), ident)


class GeneratedFiles(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}

    def test_the_names_and_forms(self):
        self.assertEqual([n for n in self.by if n in SS_NAMES], SS_NAMES)
        for name in SS_NAMES:
            self.assertEqual(self.by[name].module, "session_stability", name)
            self.assertEqual(self.by[name].hostile, name.startswith("hostile-"), name)
        self.assertEqual([n for n in SS_NAMES if not self.by[n].folder], ["session-wrapped"] + HOSTILE_ZIP_ONLY)
        self.assertTrue(all(self.by[n].zip for n in SS_NAMES))
        self.assertEqual({n for n in SS_NAMES if self.by[n].deflate}, set(HOSTILE_ZIP_ONLY))

    def test_the_complete_and_broken_folders_hold_the_one_file(self):
        self.assertEqual(self.by["session-complete"].tree, {samples.SS_FILE: samples.ss_sessions()["complete"]})
        self.assertEqual(self.by["session-broken"].tree, {samples.SS_FILE: samples.ss_sessions()["broken"]})

    def test_generating_twice_gives_identical_bytes(self):
        self.assertEqual(samples.ss_sessions(), samples.ss_sessions())
        again = {s.name: s.tree for s in samples.build_samples() if s.name in SS_NAMES}
        self.assertEqual(again, {n: self.by[n].tree for n in SS_NAMES})
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            for root in (a, b):
                for name in ("session-broken", "session-wrapped"):
                    samples.write_zip(Path(root) / f"{name}.zip", self.by[name].tree, self.by[name].deflate)
            for name in ("session-broken", "session-wrapped"):
                self.assertEqual((Path(a) / f"{name}.zip").read_bytes(), (Path(b) / f"{name}.zip").read_bytes())

    def test_the_wrapped_zip_is_the_broken_folder_in_a_wrapper_with_the_macos_entry_beside_it(self):
        self.assertEqual(sorted(self.by["session-wrapped"].tree), ["Soak-0.3/soak.session-stability.json", "__MACOSX/._soak.session-stability.json"])
        self.assertEqual(self.by["session-wrapped"].tree["Soak-0.3/soak.session-stability.json"], self.by["session-broken"].tree[samples.SS_FILE])
        text = section("### 8.5", "### 8.6")
        self.assertIn("`Soak-0.3/soak.session-stability.json`", text)
        self.assertIn("`__MACOSX/._soak.session-stability.json`", text)

    def test_the_invalid_documents_are_the_ones_of_8_6(self):
        text = section("### 8.6", "### 8.7")
        self.assertIn('`H` stands for `"format":"shipcheck.session-stability","formatVersion":1`', text)
        self.assertIn('`R` for `"resources":[{"id":"mem","kind":"memory","unit":"bytes","samples":[[0,1],[1000,2]]}]`', text)
        self.assertIn("| `[]` | `wrong_type` | `\"\"` |", text)
        self.assertIn("| `{ \"format\": ` (cut off) / an empty file | `syntax` (`location.line` 1) |", text)
        self.assertIn("| `{H` with `formatVersion` 2 and `\"resources\":[[true]]}` (the only finding) | `unsupported_version` | `/formatVersion` |", text)
        self.assertIn("`{H,\"resources\":[{\"id\":\"mem\",\"kind\":\"memory\",\"unit\":\"bytes\",\"samples\":[]}]}` is `ok` as a document but has no sample: "
                      "state `empty`, and one `session_stability.log_empty` (`medium`)", text)
        self.assertEqual(json.loads("{" + samples.SS_H + "," + samples.SS_R + "}"),
                         json.loads('{"format":"shipcheck.session-stability","formatVersion":1,"resources":[{"id":"mem","kind":"memory","unit":"bytes",'
                                    '"samples":[[0,1],[1000,2]]}]}'))
        with self.assertRaises(ValueError):
            json.loads(samples.SS_CUT)
        self.assertEqual(json.loads(samples.SS_WRONG_TYPE), [])
        version2 = json.loads(samples.SS_VERSION_2)
        self.assertEqual((version2["formatVersion"], version2["resources"], version2["format"]), (2, [[True]], "shipcheck.session-stability"))
        empty = json.loads(samples.SS_EMPTY)
        self.assertEqual((empty["format"], empty["formatVersion"], empty["resources"]),
                         ("shipcheck.session-stability", 1, [{"id": "mem", "kind": "memory", "unit": "bytes", "samples": []}]))
        structure = self.by["session-structure"].tree
        self.assertEqual(sorted(structure), ["cut.session-stability.json", "empty.session-stability.json", "version2.session-stability.json",
                                             "wrongtype.session-stability.json"])
        for data in structure.values():
            self.assertTrue(data.endswith(b"\n") and data.count(b"\n") == 1)  # one line and one LF

    def test_the_valid_files_and_the_names_that_are_not_candidates(self):
        many = self.by["session-many"].tree
        self.assertEqual(sorted(many), [f"log-{n}.session-stability.json" for n in range(1, 5)])
        self.assertEqual(set(many.values()), {samples.ss_passing()})
        origin, found = 0, analyse([tuple(row) for row in json.loads(samples.ss_passing())["resources"][0]["samples"]], 0, 0, 5242880)
        self.assertEqual((found["samples"], found["windowSamples"], found["analyzedMs"], found["binsFilled"], found["gaps"]), (76, 76, 900000, 32, 0))
        self.assertEqual((found["notJudged"], found["rate"], found["trend"], found["severity"]), (None, 0, "stable", None))  # nothing to report, at the edge
        self.assertEqual(json.loads(samples.ss_passing())["session"], {"warmupMs": 0})
        block = section("### 8.1", "It is `ok`").split("```json\n", 1)[1].split("```", 1)[0]
        self.assertEqual(samples.SS_SMALLEST + "\n", block)
        smallest = json.loads(block)["resources"][0]
        self.assertEqual((len(smallest["samples"]), analyse([tuple(r) for r in smallest["samples"]], 0, 0, 5242880)["notJudged"]), (3, "too_short"))
        text = section("**Files that are not candidates:**", "An input with only these")
        names = sorted(self.by["session-not-candidates"].tree)
        for name in names:
            if name != samples.MANIFEST_NAME:
                self.assertIn(f"`{name}`", text)
        self.assertIn("`shipcheck.manifest.json`", text)
        self.assertEqual(len(names), 6)
        self.assertIn("Four valid files: the first three are judged and one `session_stability.logs_not_analyzed` (`medium`, `location.path` `null`) "
                      "has `maxSessionLogs` 3 and `sessionLogsTotal` 4", DOC)

    def test_the_limits_are_one_over(self):
        big = self.by["hostile-session-too-large"].tree["big.session-stability.json"]
        self.assertEqual(len(big), 8 * 1024 * 1024 + 1)
        self.assertTrue(big.endswith(b"\n"))
        self.assertEqual(json.loads(big)["resources"][0]["id"], "mem")  # a valid document, only too big
        self.assertIn("| 8 MiB + 1 bytes | `too_large` |", DOC)
        one = json.loads(self.by["hostile-session-too-many-samples"].tree["many-samples.session-stability.json"])
        rows = one["resources"][0]["samples"]
        self.assertEqual((len(one["resources"]), len(rows), [r[0] for r in rows] == list(range(50001))), (1, 50001, True))  # strictly increasing
        self.assertIn("| 50001 samples in one resource (about 0.4 MB) | `too_many_items` | `/resources/0/samples` |", DOC)
        data = self.by["hostile-session-too-many-file-samples"].tree["many-file-samples.session-stability.json"]
        file = json.loads(data)
        self.assertEqual([len(r["samples"]) for r in file["resources"]], [50000] * 4 + [1])
        self.assertEqual((len({r["id"] for r in file["resources"]}), sum(len(r["samples"]) for r in file["resources"])), (5, 200001))
        self.assertEqual(data.count(b"\n"), 1)
        self.assertLess(len(data), 8 * 1024 * 1024)  # judged by the count, not the size
        self.assertTrue(all(re.fullmatch(r"[a-z][a-z0-9_]{0,39}", r["id"]) for r in file["resources"]))
        self.assertIn("| four resources of 50000 samples and a fifth of 1 (200001 in all) | `too_many_items` | `/resources` |", DOC)
        self.assertEqual((samples.SS_MAX_RESOURCE_SAMPLES, samples.SS_MAX_FILE_SAMPLES, samples.SS_MAX_LOGS), (50000, 200000, 3))
        self.assertTrue(all(len(self.by[n].tree) == 1 for n in SS_NAMES if n.startswith("hostile-")))

    def test_the_25_problems_are_the_row_of_8_6(self):
        data = self.by["hostile-session-25-problems"].tree["problems.session-stability.json"]
        rows = json.loads(data)["resources"][0]["samples"]
        self.assertEqual((len(rows), {tuple(r) for r in rows}), (25, {("a", 0)}))
        self.assertIn("| 25 rows `[\"a\",0]` in one resource | 20 x `wrong_type`, then 1 x `more_problems`", DOC)
        expected = self.by["hostile-session-25-problems"].expected
        # The core stores findings that tie on path, line and code sorted by their params as canonical JSON (RunFindingSink.CANONICAL_ORDER).
        keys = [json.dumps({"sessionPointer": q, "sessionProblem": p}, separators=(",", ":")) for p, q in zip(expected["problems"], expected["pointers"])]
        self.assertEqual(keys, sorted(keys))
        self.assertEqual(len(expected["codes"]), 21)
        self.assertEqual((expected["problems"][0], expected["pointers"][0]), ("more_problems", ""))
        self.assertEqual(expected["pointers"][1:5], ["/resources/0/samples/0/0", "/resources/0/samples/1/0", "/resources/0/samples/10/0",
                                                     "/resources/0/samples/11/0"])  # the order of the document: 0, 1, 10 ... 19, 2 ... 9
        self.assertEqual(expected["pointers"][-1], "/resources/0/samples/9/0")
        self.assertEqual(sorted(expected["pointers"][1:]), sorted(f"/resources/0/samples/{n}/0" for n in range(20)))
        self.assertEqual(expected["problems"].count("wrong_type"), 20)
        self.assertIn("`/resources/0/samples/0/0`, `/resources/0/samples/1/0`, `/resources/0/samples/10/0` ... `/resources/0/samples/19/0`, "
                      "`/resources/0/samples/2/0` ... `/resources/0/samples/9/0`", DOC)

    def test_every_generated_zip_is_written_and_read_back_by_the_verify_of_the_script(self):
        with tempfile.TemporaryDirectory() as folder:
            out = io.StringIO()
            self.assertEqual(samples.main(["generate", folder], out, sys.stderr), 0, out.getvalue())
            names = zipfile.ZipFile(Path(folder) / "zips" / "session-wrapped.zip").namelist()
            self.assertEqual(names, ["Soak-0.3/soak.session-stability.json", "__MACOSX/._soak.session-stability.json"])
            self.assertFalse((Path(folder) / "folders" / "session-wrapped").exists())
            self.assertFalse((Path(folder) / "folders" / "hostile-session-too-large").exists())
            for name in HOSTILE_ZIP_ONLY:
                self.assertEqual(zipfile.ZipFile(Path(folder) / "zips" / f"{name}.zip").infolist()[0].compress_type, zipfile.ZIP_DEFLATED, name)
            index = json.loads((Path(folder) / "samples.json").read_text(encoding="utf-8"))
            self.assertEqual(index["sessionStability"]["wired"], False)
            self.assertEqual(index["sessionStability"]["plan"], json.loads(json.dumps(samples.ss_plan())))
            self.assertEqual([r for r in index["e2e"] if r["sample"].startswith("session-")], [])  # not demanded yet
            by = {s["name"]: s for s in index["samples"]}
            for name in SS_NAMES:
                self.assertEqual(by[name]["module"], "session_stability", name)
                self.assertEqual(by[name]["expected"], self.by[name].expected, name)


class TheExpectations(unittest.TestCase):
    PARAMS = {  # 5.1: the params of each code, exactly
        "log_invalid": ["sessionProblem", "sessionPointer"], "log_empty": [], "logs_not_analyzed": ["maxSessionLogs", "sessionLogsTotal"],
        "resource_not_judged": ["resourceId", "notJudgedReason", "analyzedMs", "minAnalyzedMs", "windowSamples", "minSamples", "binsFilled", "minBins"],
        "series_gap": ["resourceId", "sampleGaps", "longestSampleGapMs", "firstGapMs", "maxGapMs"],
        "bytes_step_up": ["resourceId", "resourceKind", "stepBytes", "minStepBytes", "stepMs"],
        "items_step_up": ["resourceId", "resourceKind", "stepItems", "minStepItems", "stepMs"],
        "bytes_leak_suspected": ["resourceId", "resourceKind", "trendBytesPerMinute", "maxTrendBytesPerMinute", "startBytes", "endBytes", "analyzedMs"],
        "items_leak_suspected": ["resourceId", "resourceKind", "trendItemsPerMinute", "maxTrendItemsPerMinute", "startItems", "endItems", "analyzedMs"],
    }

    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}
        cls.plan = samples.ss_plan()
        rows = re.findall(r"(?m)^\| `(session_stability\.[a-z_]+)` \| ([^|]+) \| ([^|]+) \|", section("### 5.1 Findings", "**Param typing"))
        cls.catalogue = {code: re.findall(r"`(\w+)`", severity) for code, severity, _ in rows}
        cls.rows = {code: params for code, _, params in rows}

    def test_the_catalogue_of_the_document_was_read(self):
        self.assertEqual(len(self.catalogue), 9, self.catalogue)
        self.assertEqual({c.split(".")[1] for c in self.catalogue}, set(self.PARAMS))
        for code, params in self.rows.items():  # the names the table spells out are exactly the ones this file expects
            names = [n for n in re.findall(r"`(\w+)`", params) if n not in ("none", "null", "path")]
            self.assertEqual(sorted(names), sorted(self.PARAMS[code.split(".")[1]]), code)

    def test_every_finding_is_a_code_of_the_catalogue_with_its_severity_and_exactly_its_params(self):
        seen = set()
        for finding in [f for run in self.plan for f in run["findings"]] + samples.ss_broken_findings():
            self.assertIn(finding["severity"], self.catalogue[finding["code"]], finding)
            self.assertEqual(sorted(finding["params"]), sorted(self.PARAMS[finding["code"].split(".")[1]]), finding)
            self.assertTrue(all(type(v) is int or isinstance(v, str) for v in finding["params"].values()))
            self.assertTrue(finding["path"] is None or finding["path"].endswith(samples.SS_SUFFIX), finding)
            seen.add(finding["code"])
        # the two counting families have no sample in the document (every counted resource of 8.4 is cleared or not judged)
        self.assertEqual(seen, {"session_stability." + n for n in set(self.PARAMS) - {"items_step_up", "items_leak_suspected"}})

    def test_the_problems_and_pointers_of_the_structure_sample_are_the_table_of_8_6(self):
        expected = self.by["session-structure"].expected
        found = [f for run in self.plan if run["sample"] == "session-structure" for f in run["findings"]]
        self.assertEqual([f["code"] for f in found], expected["codes"])
        self.assertEqual([f["params"].get("sessionProblem") for f in found], expected["problems"])
        self.assertEqual([f["params"].get("sessionPointer") for f in found], expected["pointers"])
        self.assertEqual([f["path"] for f in found], sorted(f["path"] for f in found))  # the ordinal order of the paths
        self.assertEqual(expected["lines"], [1, None, None, None])
        self.assertEqual([i for i, p in enumerate(expected["problems"]) if p == "syntax"], [i for i, n in enumerate(expected["lines"]) if n is not None])
        self.assertEqual([f["severity"] for f in found], ["high", "medium", "high", "high"])

    def test_a_plan_run_names_a_sample_and_a_form_it_has_and_shows_the_codes_the_sample_is_meant_to_give(self):
        for run in self.plan:
            sample = self.by[run["sample"]]
            self.assertTrue(sample.folder if run["kind"] == "folder" else sample.zip, run)
            self.assertFalse(sample.hostile)
            self.assertEqual(run["modules"], ["session_stability"])
            self.assertEqual([f["code"] for f in run["findings"]], sample.expected["codes"], run)
            self.assertIsNone(run["ss"])  # the panel is pinned in stage 2, once the UI exists

    def test_the_folder_and_the_zip_of_a_sample_show_the_same_findings(self):
        seen = {}
        for run in self.plan:
            seen.setdefault(run["sample"], set()).add(json.dumps(run["findings"], sort_keys=True))
        self.assertTrue(all(len(v) == 1 for v in seen.values()), seen)
        self.assertEqual(set(seen), {n for n in SS_NAMES if not n.startswith("hostile-")})

    def test_the_hostile_samples_have_expectations_of_their_own(self):
        for name in SS_NAMES:
            if name.startswith("hostile-"):
                expected = self.by[name].expected
                self.assertEqual(len(expected["codes"]), len(expected["problems"]), name)
                self.assertTrue(all(c == "session_stability.log_invalid" for c in expected["codes"]), name)

    def test_the_module_rows_of_a_run_are_the_seven_the_page_will_show_and_only_the_session_one_runs(self):
        every = ["audio_cues", "build_integrity", "input_sequence", "layout_stress", "performance_budget", "session_stability", "ui_contrast"]
        for run in self.plan:
            self.assertEqual(sorted(run["moduleStatus"]), every, run)
            self.assertEqual({k: v for k, v in run["moduleStatus"].items() if k != "session_stability"},
                             {k: "skipped" for k in every if k != "session_stability"})
        skipped = next(r for r in self.plan if r["sample"] == "session-not-candidates")
        self.assertEqual((skipped["findings"], skipped["moduleStatus"]["session_stability"]), ([], "skipped"))

    def test_the_many_sample_reports_four_files_and_a_limit_of_three(self):
        found = next(r for r in self.plan if r["sample"] == "session-many")["findings"]
        self.assertEqual([(f["code"], f["severity"], f["path"], f["params"]) for f in found],
                         [("session_stability.logs_not_analyzed", "medium", None, {"sessionLogsTotal": 4, "maxSessionLogs": 3})])
        self.assertEqual(len(self.by["session-many"].tree), 4)

    def test_the_switch_is_off_so_the_ui_plan_the_smoke_and_the_scenario_do_not_ask_for_these_runs(self):
        self.assertIs(samples.SS_WIRED, False)
        plan = samples.e2e_plan()
        self.assertEqual([r for r in plan if r["sample"].startswith("session-")], [])
        self.assertTrue(all("session_stability" not in r["moduleStatus"] for r in plan))

    def test_turned_on_the_plan_ends_with_the_session_runs_and_every_older_run_gains_a_module_row(self):
        before = samples.e2e_plan()
        with mock.patch.object(samples, "SS_WIRED", True):
            plan = samples.e2e_plan()
        added = [r for r in plan if r["sample"].startswith("session-")]
        self.assertEqual(len(added), len(self.plan))
        self.assertEqual(plan[len(plan) - len(added):], added)
        self.assertEqual(len(plan) - len(added), len(before))
        for run in plan[:len(before)]:
            self.assertEqual(run["moduleStatus"]["session_stability"], "skipped", run)
        self.assertTrue(all(r["bi"] is None and r["is"] is None and r["pb"] is None and r["ac"] is None and r["uc"] is None and r["ls"] is None
                            for r in added))


if __name__ == "__main__":
    unittest.main()
