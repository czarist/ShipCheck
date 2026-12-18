"""Tests of the UI Contrast samples of infra/scripts/samples.py (task X16): `make samples`.

The exports are generated, never committed, so the tests prove that the bytes the script builds are the exports of
docs/ui-contrast.md 8.2 (size and SHA-256 read from the document itself, the layout paragraph, the element tables), that the ratios of
8.3 and 8.4 follow from them (WCAG 2.x worked again here, on the generated elements, by a few lines of independent code), that the output
is deterministic, and that the expectations written next to the samples are the findings of the document. Stage 1 only: the smoke, the
e2e test and the MCP scenario do not ask for these runs until `samples.UC_WIRED` is switched on in stage 2; this file pins that it is
off and that the plan is ready. Everything runs in a temporary folder; nothing needs Docker. Run with `make test-infra`.
"""
import hashlib
import io
import json
import re
import sys
import tempfile
import unittest
import zipfile
from decimal import Decimal, getcontext
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import samples  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
DOC = (ROOT / "docs" / "ui-contrast.md").read_text(encoding="utf-8")
UC_NAMES = ["ui-complete", "ui-broken", "ui-wrapped", "ui-structure", "ui-many", "ui-not-candidates",
            "hostile-ui-too-large", "hostile-ui-too-many-screens", "hostile-ui-too-many-elements", "hostile-ui-25-problems"]
getcontext().prec = 60


def section(start, end):
    return DOC.split(start, 1)[1].split(end, 1)[0]


def parse(profile):
    data = samples.uc_export(profile)[0]
    return data, json.loads(data)


def lin(channel):
    """LIN of 3.1 in 10^-10 units, from the definition (the pinned table of the module is the nearest integer of this)."""
    c = Decimal(channel) / 255
    value = c / Decimal("12.92") if c <= Decimal("0.04045") else ((c + Decimal("0.055")) / Decimal("1.055")) ** Decimal("2.4")
    return int((value * 10**10).to_integral_value())


def luminance(rgb):
    r, g, b = (lin(v) for v in rgb)
    return 2126 * r + 7152 * g + 722 * b  # in 10^-14 units: 2126 + 7152 + 722 = 10000


def rgb_of(text):
    return tuple(int(text[i:i + 2], 16) for i in (1, 3, 5))


def composite(fg, bg):
    """4.2: a translucent text over its opaque background, in encoded values."""
    alpha = int(fg[7:9], 16) if len(fg) == 9 else 255
    return tuple((alpha * f + (255 - alpha) * b + 127) // 255 for f, b in zip(rgb_of(fg), rgb_of(bg)))


def ratio(fg, bg):
    a, b = luminance(composite(fg, bg)), luminance(rgb_of(bg))
    high, low = max(a, b), min(a, b)
    return (100 * (high + 5 * 10**12)) // (low + 5 * 10**12)


def large(size, weight):
    return size >= 24 or (weight >= 700 and size >= 19)


def judged(profile):
    """screen id, element id -> (ratio in hundredths, requirement), for the text and component elements of a generated export."""
    out = {}
    for screen in parse(profile)[1]["screens"]:
        for e in screen["elements"]:
            if e["kind"] == "exempt":
                continue
            need = 300 if e["kind"] == "component" or large(e.get("sizePx", 0), e.get("weight", 400)) else 450
            out[(screen["id"], e["id"])] = (ratio(e["fg"], e["bg"]), need)
    return out


class Section82(unittest.TestCase):
    def test_the_sizes_and_hashes_are_the_ones_of_the_table_of_8_2(self):
        text = section("### 8.2", "`complete`:")
        found = {m[0]: (int(m[1]), m[2]) for m in re.findall(r"`(complete|broken)` \*\*(\d+) bytes\*\*, `([0-9a-f]{64})`", text)}
        self.assertEqual(set(found), {"complete", "broken"})
        for profile, (size, digest, *_rest) in samples.UC_DOC_FILES.items():
            self.assertEqual((size, digest), found[profile], profile)
            data = samples.uc_exports()[profile]
            self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (size, digest), profile)

    def test_the_two_exports_are_the_code_blocks_of_the_document_byte_for_byte(self):
        for profile, marker, end in (("complete", "`complete`:\n", "`broken`:"), ("broken", "`broken`:\n", "### 8.3")):
            block = section("### 8.2", "### 8.3").split(marker, 1)[1].split("```json\n", 1)[1].split("```", 1)[0]
            self.assertEqual(samples.uc_export(profile)[0].decode(), block, profile)

    def test_the_file_layout_is_the_paragraph_of_the_document(self):
        data, doc = parse("complete")
        lines = data.decode().split("\n")
        self.assertEqual(lines[:6], ["{", '"format": "shipcheck.ui-contrast",', '"formatVersion": 1,', '"export": {"name": "Menu and HUD"},', '"screens": [',
                                     '{"id": "main_menu", "elements": ['])
        self.assertEqual(lines[6], '{"id": "title", "kind": "text", "fg": "#ffffff", "bg": "#202020", "sizePx": 32, "weight": 700},')
        self.assertEqual(lines[10], '{"id": "version_label", "kind": "exempt"}')
        self.assertEqual(lines[11:13], ["]},", '{"id": "hud", "elements": ['])
        self.assertEqual(lines[-5:], ['{"id": "health_icon", "kind": "component", "fg": "#ff0000", "bg": "#000000"}', "]}", "]", "}", ""])
        self.assertTrue(data.endswith(b"}\n") and not data.endswith(b"\n\n"))
        self.assertEqual(list(doc), ["format", "formatVersion", "export", "screens"])
        self.assertEqual(doc["export"], {"name": "Menu and HUD"})
        self.assertEqual(parse("broken")[1]["export"], {"name": "Menu, HUD and settings"})
        for text in ("`{`, then the lines", "one element per line", "`id`, `kind`, then `fg` and `bg`", "one LF"):
            self.assertIn(text, section("### 8.2", "### 8.3"))
        self.assertIn("The folder of a sample holds one file, `screens.ui-contrast.json`", DOC)
        for profile in ("complete", "broken"):  # every member in the order of the document: id, kind, fg, bg, sizePx, weight
            order = ["id", "kind", "fg", "bg", "sizePx", "weight"]
            for screen in parse(profile)[1]["screens"]:
                for e in screen["elements"]:
                    self.assertEqual(list(e), [k for k in order if k in e])
                    self.assertTrue(all(type(e[k]) is int for k in ("sizePx", "weight") if k in e))

    def test_the_counts_the_document_states(self):
        self.assertEqual(samples.uc_export("complete")[1:], (2, 9))
        self.assertEqual(samples.uc_export("broken")[1:], (3, 10))
        self.assertIn("`screens` 2, `textElements` 6, `componentElements` 2, `exemptElements` 1", DOC)
        self.assertIn("(`screens` 3, `textElements` 6, `componentElements` 3, `exemptElements` 1", DOC)
        for profile, (text, component, exempt) in (("complete", (6, 2, 1)), ("broken", (6, 3, 1))):
            kinds = [e["kind"] for s in parse(profile)[1]["screens"] for e in s["elements"]]
            self.assertEqual((kinds.count("text"), kinds.count("component"), kinds.count("exempt")), (text, component, exempt), profile)

    def test_the_version_of_the_document_is_the_one_the_index_names(self):
        self.assertIn(f"| Version | **{samples.UC_DOC_VERSION}** (format version **1**) |", DOC)
        index = samples.index_of(samples.build_samples(), {})
        self.assertEqual(index["uiContrastDocument"], f"docs/ui-contrast.md {samples.UC_DOC_VERSION}")

    def test_a_change_of_the_generator_fails_instead_of_writing_other_bytes(self):
        with mock.patch.dict(samples.UC_DOC_FILES, {"broken": (1020, "0" * 64, 3, 10)}):
            with self.assertRaises(AssertionError):
                samples.uc_exports()
        with mock.patch.dict(samples.UC_DOC_FILES, {"complete": (917, samples.UC_DOC_FILES["complete"][1], 2, 8)}):
            with self.assertRaises(AssertionError):
                samples.uc_exports()


class TheNumbersOf83And84AreWorkedAgain(unittest.TestCase):
    """WCAG 2.x on the generated elements, written here independently of the findings that the samples carry."""

    def test_the_complete_export_passes_with_the_ratios_of_the_table_of_8_3(self):
        got = judged("complete")
        self.assertEqual({k[1]: v[0] for k, v in got.items()},
                         {"title": 1629, "subtitle": 1234, "play_label": 1234, "play_border": 1234, "health_text": 1530, "ammo_text": 1077,
                          "score_text": 303, "health_icon": 525})
        self.assertTrue(all(r >= need for r, need in got.values()), got)
        self.assertEqual(composite("#ffffffcc", "#202020"), (0xd2, 0xd2, 0xd2))
        self.assertEqual(lin(32), 144438436)
        self.assertEqual(lin(148), 2961382708)
        self.assertEqual(lin(210), 6444796820)
        # `score_text` passes only because it is large (24 px); `play_label` at 18 px bold is not large.
        self.assertEqual((large(24, 400), large(18, 700), large(19, 700), large(23, 400)), (True, False, True, False))

    def test_the_broken_export_has_the_failing_elements_of_8_4(self):
        got = judged("broken")
        failing = {k[1]: v for k, v in got.items() if v[0] < v[1]}
        self.assertEqual(failing, {"error_text": (407, 450), "divider": (157, 300), "label_hint": (447, 450), "caption_large": (299, 300)})
        self.assertEqual((got[("settings", "label_ok")], got[("hud", "danger_label")], got[("hud", "health_icon")]), ((454, 450), (525, 450), (302, 300)))
        self.assertEqual(ratio("#ff0000", "#ffffff"), 399)  # 8.1: red on white is 399, not 400

    def test_the_findings_of_the_samples_are_the_json_block_of_8_4(self):
        block = json.loads(section("### 8.4", "The three `text_contrast_low`").split("```json\n", 1)[1].split("```", 1)[0])
        found = samples.uc_broken_findings()
        self.assertEqual([{"code": b["code"], "severity": b["severity"], "params": b["params"]} for b in block],
                         [{"code": f["code"], "severity": f["severity"], "params": f["params"]} for f in found])
        self.assertTrue(all(f["path"] == "screens.ui-contrast.json" for f in found))
        self.assertEqual([f["code"] for f in found], sorted(f["code"] for f in found))  # the canonical order: code (one path, no line)

    def test_every_finding_agrees_with_the_ratios_of_the_export(self):
        got = judged("broken")
        for f in samples.uc_broken_findings():
            p = f["params"]
            self.assertEqual(got[(p["screenId"], p["elementId"])][0], p["ratioHundredths"], f)
            self.assertEqual(got[(p["screenId"], p["elementId"])][1], p["requiredHundredths"], f)
            if f["code"].endswith("cvd_collapse"):
                self.assertGreaterEqual(p["ratioHundredths"], p["requiredHundredths"], f)  # only a passing pair is evaluated for collapse
                self.assertLessEqual(p["simulatedRatioHundredths"] + 2, p["requiredHundredths"], f)  # UC-6
            else:
                self.assertLess(p["ratioHundredths"], p["requiredHundredths"], f)
        severities = {f["params"]["elementId"]: f["severity"] for f in samples.uc_broken_findings()}
        self.assertEqual(severities, {"divider": "high", "danger_label": "medium", "health_icon": "high", "caption_large": "high",
                                      "error_text": "medium", "label_hint": "medium"})  # UC-7: high under 3:1 and for a collapse under 2:1

    def test_the_wrapped_findings_differ_only_by_the_path(self):
        plain, wrapped = samples.uc_broken_findings(), samples.uc_broken_findings("Menu-0.4/")
        self.assertEqual([{**f, "path": None} for f in plain], [{**f, "path": None} for f in wrapped])
        self.assertTrue(all(f["path"] == "Menu-0.4/screens.ui-contrast.json" for f in wrapped))


class GeneratedFiles(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}

    def test_the_names_and_forms(self):
        self.assertEqual([n for n in self.by if n in UC_NAMES], UC_NAMES)
        for name in UC_NAMES:
            self.assertEqual(self.by[name].module, "ui_contrast", name)
            self.assertEqual(self.by[name].hostile, name.startswith("hostile-"), name)
        self.assertEqual([n for n in UC_NAMES if not self.by[n].folder],
                         ["ui-wrapped", "hostile-ui-too-large", "hostile-ui-too-many-screens", "hostile-ui-too-many-elements"])
        self.assertTrue(all(self.by[n].zip for n in UC_NAMES))
        self.assertEqual({n for n in UC_NAMES if self.by[n].deflate}, {"hostile-ui-too-large", "hostile-ui-too-many-screens", "hostile-ui-too-many-elements"})

    def test_the_complete_and_broken_folders_hold_the_one_file(self):
        self.assertEqual(self.by["ui-complete"].tree, {samples.UC_FILE: samples.uc_exports()["complete"]})
        self.assertEqual(self.by["ui-broken"].tree, {samples.UC_FILE: samples.uc_exports()["broken"]})

    def test_generating_twice_gives_identical_bytes(self):
        self.assertEqual(samples.uc_exports(), samples.uc_exports())
        again = {s.name: s.tree for s in samples.build_samples() if s.name in UC_NAMES}
        self.assertEqual(again, {n: self.by[n].tree for n in UC_NAMES})
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            for root in (a, b):
                for name in ("ui-broken", "ui-wrapped"):
                    samples.write_zip(Path(root) / f"{name}.zip", self.by[name].tree, self.by[name].deflate)
            for name in ("ui-broken", "ui-wrapped"):
                self.assertEqual((Path(a) / f"{name}.zip").read_bytes(), (Path(b) / f"{name}.zip").read_bytes())

    def test_the_wrapped_zip_is_the_broken_folder_in_a_wrapper_with_the_macos_entry_beside_it(self):
        self.assertEqual(sorted(self.by["ui-wrapped"].tree), ["Menu-0.4/screens.ui-contrast.json", "__MACOSX/._screens.ui-contrast.json"])
        self.assertEqual(self.by["ui-wrapped"].tree["Menu-0.4/screens.ui-contrast.json"], self.by["ui-broken"].tree[samples.UC_FILE])
        text = section("### 8.5", "### 8.6")
        self.assertIn("`Menu-0.4/screens.ui-contrast.json`", text)
        self.assertIn("`__MACOSX/._screens.ui-contrast.json`", text)

    def test_the_invalid_documents_are_the_ones_of_8_6(self):
        text = section("### 8.6", "### 8.7")
        self.assertIn('`H` stands for `"format":"shipcheck.ui-contrast","formatVersion":1`', text)
        self.assertIn('`T` for `{"id":"t","kind":"text","fg":"#000000","bg":"#ffffff","sizePx":16}`', text)
        self.assertIn('`S` for `"screens":[{"id":"a","elements":[T]}]`', text)
        self.assertIn("| `[]` | `wrong_type` | `\"\"` |", text)
        self.assertIn("| `{ \"format\": ` (cut off) / an empty file | `syntax` (`location.line` 1) |", text)
        self.assertIn("| `{H}` with `formatVersion` 2 and `\"screens\":[[true]]` (the only finding) | `unsupported_version` | `/formatVersion` |", text)
        self.assertIn("`{H,\"screens\":[{\"id\":\"a\",\"elements\":[]}]}` is `ok` as a document but has no judged element: state `empty`, "
                      "and one `ui_contrast.export_empty` (`medium`)", text)
        with self.assertRaises(ValueError):
            json.loads(samples.UC_CUT)
        self.assertEqual(json.loads(samples.UC_WRONG_TYPE), [])
        version2 = json.loads(samples.UC_VERSION_2)
        self.assertEqual((version2["formatVersion"], version2["screens"], version2["format"]), (2, [[True]], "shipcheck.ui-contrast"))
        empty = json.loads(samples.UC_EMPTY)
        self.assertEqual((empty["format"], empty["formatVersion"], empty["screens"]), ("shipcheck.ui-contrast", 1, [{"id": "a", "elements": []}]))
        structure = self.by["ui-structure"].tree
        self.assertEqual(sorted(structure), ["cut.ui-contrast.json", "empty.ui-contrast.json", "version2.ui-contrast.json", "wrongtype.ui-contrast.json"])
        for data in structure.values():
            self.assertTrue(data.endswith(b"\n") and data.count(b"\n") == 1)  # one line and one LF

    def test_the_valid_exports_and_the_names_that_are_not_candidates(self):
        many = self.by["ui-many"].tree
        self.assertEqual(sorted(many), [f"export-{n}.ui-contrast.json" for n in range(1, 6)])
        self.assertEqual({v for v in many.values()}, {(samples.UC_PASSING + "\n").encode()})
        passing = json.loads(samples.UC_PASSING)
        self.assertEqual(ratio(passing["screens"][0]["elements"][0]["fg"], passing["screens"][0]["elements"][0]["bg"]), 2100)
        block = section("### 8.1", "It is `ok`").split("```json\n", 1)[1].split("```", 1)[0]
        self.assertEqual(samples.UC_SMALLEST + "\n", block)
        text = section("**Files that are not candidates:**", "An input with only these")
        names = sorted(self.by["ui-not-candidates"].tree)
        for name in names:
            if name != samples.MANIFEST_NAME:
                self.assertIn(f"`{name}`", text)
        self.assertIn("`shipcheck.manifest.json`", text)
        self.assertEqual(len(names), 6)
        self.assertIn("Five valid exports: the first four are judged and one `ui_contrast.exports_not_analyzed` (`medium`, `location.path` `null`) "
                      "has `maxExports` 4 and `exportsTotal` 5", DOC)

    def test_the_limits_are_one_over(self):
        big = self.by["hostile-ui-too-large"].tree["big.ui-contrast.json"]
        self.assertEqual(len(big), 8 * 1024 * 1024 + 1)
        self.assertTrue(big.endswith(b"\n"))
        self.assertEqual(json.loads(big)["screens"][0]["elements"][0]["id"], "t")  # a valid document, only too big
        self.assertIn("| 8 MiB + 1 bytes | `too_large` |", DOC)
        screens = json.loads(self.by["hostile-ui-too-many-screens"].tree["many-screens.ui-contrast.json"])
        self.assertEqual((len(screens["screens"]), len({s["id"] for s in screens["screens"]})), (101, 101))
        self.assertIn("| 101 screens | `too_many_items` | `/screens` |", DOC)
        data = self.by["hostile-ui-too-many-elements"].tree["many-elements.ui-contrast.json"]
        document = json.loads(data)
        self.assertEqual((len(document["screens"]), len(document["screens"][0]["elements"])), (1, 5001))
        self.assertEqual(len({e["id"] for e in document["screens"][0]["elements"]}), 5001)
        self.assertEqual(data.count(b"\n"), 1)
        self.assertLess(len(data), 8 * 1024 * 1024)  # judged by the count, not the size
        self.assertIn("| 5001 elements in one screen (about 0.35 MB) | `too_many_items` | `/screens/0/elements` |", DOC)
        self.assertEqual((samples.UC_MAX_SCREENS, samples.UC_MAX_ELEMENTS, samples.UC_MAX_EXPORTS), (100, 5000, 4))
        self.assertTrue(all(len(self.by[n].tree) == 1 for n in UC_NAMES if n.startswith("hostile-")))

    def test_the_25_problems_are_the_row_of_8_6(self):
        data = self.by["hostile-ui-25-problems"].tree["problems.ui-contrast.json"]
        elements = json.loads(data)["screens"][0]["elements"]
        self.assertEqual((len(elements), {e["kind"] for e in elements}, len({e["id"] for e in elements})), (25, {"label"}, 25))
        self.assertIn("| 25 elements with `\"kind\":\"label\"` | 20 x `invalid_value`, then 1 x `more_problems`", DOC)
        expected = self.by["hostile-ui-25-problems"].expected
        # The core stores findings that tie on path, line and code sorted by their params as canonical JSON (RunFindingSink.CANONICAL_ORDER).
        keys = [json.dumps({"exportPointer": q, "exportProblem": p}, separators=(",", ":")) for p, q in zip(expected["problems"], expected["pointers"])]
        self.assertEqual(keys, sorted(keys))
        self.assertEqual(len(expected["codes"]), 21)
        self.assertEqual((expected["problems"][0], expected["pointers"][0]), ("more_problems", ""))
        self.assertEqual(expected["pointers"][1:5], ["/screens/0/elements/0/kind", "/screens/0/elements/1/kind", "/screens/0/elements/10/kind",
                                                     "/screens/0/elements/11/kind"])
        self.assertEqual(expected["pointers"][-1], "/screens/0/elements/9/kind")
        self.assertEqual(sorted(expected["pointers"][1:]), sorted(f"/screens/0/elements/{n}/kind" for n in range(20)))
        self.assertEqual(expected["problems"].count("invalid_value"), 20)

    def test_every_generated_zip_is_written_and_read_back_by_the_verify_of_the_script(self):
        with tempfile.TemporaryDirectory() as folder:
            out = io.StringIO()
            self.assertEqual(samples.main(["generate", folder], out, sys.stderr), 0, out.getvalue())
            names = zipfile.ZipFile(Path(folder) / "zips" / "ui-wrapped.zip").namelist()
            self.assertEqual(names, ["Menu-0.4/screens.ui-contrast.json", "__MACOSX/._screens.ui-contrast.json"])
            self.assertFalse((Path(folder) / "folders" / "ui-wrapped").exists())
            self.assertFalse((Path(folder) / "folders" / "hostile-ui-too-large").exists())
            for name in ("hostile-ui-too-large", "hostile-ui-too-many-screens", "hostile-ui-too-many-elements"):
                self.assertEqual(zipfile.ZipFile(Path(folder) / "zips" / f"{name}.zip").infolist()[0].compress_type, zipfile.ZIP_DEFLATED, name)
            index = json.loads((Path(folder) / "samples.json").read_text(encoding="utf-8"))
            self.assertEqual(index["uiContrast"]["wired"], False)
            self.assertEqual(index["uiContrast"]["plan"], json.loads(json.dumps(samples.uc_plan())))
            self.assertEqual([r for r in index["e2e"] if r["sample"].startswith("ui-")], [])  # not demanded yet
            by = {s["name"]: s for s in index["samples"]}
            for name in UC_NAMES:
                self.assertEqual(by[name]["module"], "ui_contrast", name)
                self.assertEqual(by[name]["expected"], self.by[name].expected, name)


class TheExpectations(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}
        cls.plan = samples.uc_plan()
        rows = re.findall(r"(?m)^\| `(ui_contrast\.[a-z_]+)` \| ([^|]+) \| ([^|]+) \|", section("### 5.1 Findings", "**Param typing"))
        cls.catalogue = {code: (re.findall(r"`(\w+)`", severity), [p for p in re.findall(r"`(\w+)`", params) if p != "null"]) for code, severity, params in rows}

    def test_the_catalogue_of_the_document_was_read(self):
        self.assertEqual(len(self.catalogue), 7, self.catalogue)

    def test_every_finding_is_a_code_of_the_catalogue_with_its_severity_and_exactly_its_params(self):
        seen = set()
        for run in self.plan:
            for f in run["findings"]:
                severities, params = self.catalogue[f["code"]]
                self.assertIn(f["severity"], severities, f)
                self.assertEqual(sorted(f["params"]), sorted(params), f)
                self.assertTrue(all(type(v) is int or isinstance(v, str) for v in f["params"].values()))
                self.assertTrue(f["path"] is None or f["path"].endswith(samples.UC_SUFFIX), f)
                seen.add(f["code"])
        self.assertEqual(seen, {"ui_contrast." + n for n in ("component_contrast_low", "cvd_collapse", "text_contrast_low", "export_invalid",
                                                              "export_empty", "exports_not_analyzed")})  # findings_truncated has no sample yet

    def test_the_problems_and_pointers_of_the_structure_sample_are_the_table_of_8_6(self):
        expected = self.by["ui-structure"].expected
        found = [f for run in self.plan if run["sample"] == "ui-structure" for f in run["findings"]]
        self.assertEqual([f["code"] for f in found], expected["codes"])
        self.assertEqual([f["params"].get("exportProblem") for f in found], expected["problems"])
        self.assertEqual([f["params"].get("exportPointer") for f in found], expected["pointers"])
        self.assertEqual([f["path"] for f in found], sorted(f["path"] for f in found))  # the ordinal order of the paths
        self.assertEqual(expected["lines"], [1, None, None, None])
        self.assertEqual([i for i, p in enumerate(expected["problems"]) if p == "syntax"], [i for i, n in enumerate(expected["lines"]) if n is not None])

    def test_a_plan_run_names_a_sample_and_a_form_it_has_and_shows_the_codes_the_sample_is_meant_to_give(self):
        for run in self.plan:
            sample = self.by[run["sample"]]
            self.assertTrue(sample.folder if run["kind"] == "folder" else sample.zip, run)
            self.assertFalse(sample.hostile)
            self.assertEqual(run["modules"], ["ui_contrast"])
            self.assertEqual([f["code"] for f in run["findings"]], sample.expected["codes"], run)
            self.assertIsNone(run["uc"])  # the panel is pinned in stage 2, once the UI exists

    def test_the_folder_and_the_zip_of_a_sample_show_the_same_findings(self):
        seen = {}
        for run in self.plan:
            seen.setdefault(run["sample"], set()).add(json.dumps(run["findings"], sort_keys=True))
        self.assertTrue(all(len(v) == 1 for v in seen.values()), seen)
        self.assertEqual(set(seen), {n for n in UC_NAMES if not n.startswith("hostile-")})

    def test_the_hostile_samples_have_expectations_of_their_own(self):
        for name in UC_NAMES:
            if name.startswith("hostile-"):
                expected = self.by[name].expected
                self.assertEqual(len(expected["codes"]), len(expected["problems"]), name)
                self.assertTrue(all(c == "ui_contrast.export_invalid" for c in expected["codes"]), name)

    def test_the_module_rows_of_a_run_are_the_five_the_page_will_show_and_only_the_ui_one_runs(self):
        for run in self.plan:
            self.assertEqual(sorted(run["moduleStatus"]), ["audio_cues", "build_integrity", "input_sequence", "performance_budget", "ui_contrast"], run)
            self.assertEqual({k: v for k, v in run["moduleStatus"].items() if k != "ui_contrast"},
                             {"audio_cues": "skipped", "build_integrity": "skipped", "input_sequence": "skipped", "performance_budget": "skipped"})
        skipped = next(r for r in self.plan if r["sample"] == "ui-not-candidates")
        self.assertEqual((skipped["findings"], skipped["moduleStatus"]["ui_contrast"]), ([], "skipped"))

    def test_the_many_sample_reports_five_exports_and_a_limit_of_four(self):
        found = next(r for r in self.plan if r["sample"] == "ui-many")["findings"]
        self.assertEqual([(f["code"], f["severity"], f["path"], f["params"]) for f in found],
                         [("ui_contrast.exports_not_analyzed", "medium", None, {"exportsTotal": 5, "maxExports": 4})])
        self.assertEqual(len(self.by["ui-many"].tree), 5)

    def test_the_switch_is_off_so_the_ui_plan_the_smoke_and_the_scenario_do_not_ask_for_these_runs(self):
        self.assertIs(samples.UC_WIRED, False)
        plan = samples.e2e_plan()
        self.assertEqual([r for r in plan if r["sample"].startswith("ui-")], [])
        self.assertTrue(all("ui_contrast" not in r["moduleStatus"] for r in plan))

    def test_turned_on_the_plan_ends_with_the_ui_runs_and_every_older_run_gains_a_fifth_module_row(self):
        before = samples.e2e_plan()
        with mock.patch.object(samples, "UC_WIRED", True):
            plan = samples.e2e_plan()
        added = [r for r in plan if r["sample"].startswith("ui-")]
        self.assertEqual(len(added), len(self.plan))
        self.assertEqual(plan[len(plan) - len(added):], added)
        self.assertEqual(len(plan) - len(added), len(before))
        for run in plan[:len(before)]:
            self.assertEqual(run["moduleStatus"]["ui_contrast"], "skipped", run)
        self.assertTrue(all(r["bi"] is None and r["is"] is None and r["pb"] is None and r["ac"] is None for r in added))


if __name__ == "__main__":
    unittest.main()
