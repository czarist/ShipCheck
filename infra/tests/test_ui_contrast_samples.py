"""Tests of the UI Contrast samples of infra/scripts/samples.py (task X16): `make samples`.

The exports are generated, never committed, so the tests prove that the bytes the script builds are the exports of
docs/ui-contrast.md 8.2 (size and SHA-256 read from the document itself, the layout paragraph, the element tables), that the ratios of
8.3 and 8.4 follow from them (WCAG 2.x worked again here, on the generated elements, by a few lines of independent code), that the output
is deterministic, and that the expectations written next to the samples are the findings and the result documents of section 8. Stage 2
(`samples.UC_WIRED` is on): the plan is appended to `e2e_plan()` and read by the smoke, the e2e test and the MCP scenario. Everything runs in a temporary folder; nothing needs Docker. Run with `make test-infra`.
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
UC_NAMES = ["ui-complete", "ui-broken", "ui-wrapped", "ui-structure", "ui-many", "ui-failing-5000", "ui-not-candidates",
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
            self.assertEqual(index["uiContrast"], {"wired": True})  # the plan is the `e2e` member only, not a second copy
            self.assertEqual([r for r in index["e2e"] if r["sample"].startswith("ui-")],
                             json.loads(json.dumps([{**run, "bi": None, "is": None, "pb": None, "ac": None, "moduleStatus": {**run["moduleStatus"], "layout_stress": "skipped", "session_stability": "skipped"}} for run in samples.uc_plan()])))
            by = {s["name"]: s for s in index["samples"]}
            for name in UC_NAMES:
                self.assertEqual(by[name]["module"], "ui_contrast", name)
                self.assertEqual(by[name]["expected"], self.by[name].expected, name)


# The matrices of 4.5 in millionths, as printed in the document (and in the paper, Table 1, severity 1.0).
MATRICES = {
    "protanopia": [[152286, 1052583, -204868], [114503, 786281, 99216], [-3882, -48116, 1051998]],
    "deuteranopia": [[367322, 860646, -227968], [280085, 672501, 47413], [-11820, 42940, 968881]],
    "tritanopia": [[1255528, -76749, -178779], [-78411, 930809, 147602], [4733, 691367, 303900]],
}


def simulate(rgb, mode):
    """4.5, written again here: the simulated linear channels (10^-10 units) and the swatch colour (the nearest table entry, ties to the smaller index)."""
    v = [lin(c) for c in rgb]
    s = [min(max((sum(MATRICES[mode][i][j] * v[j] for j in range(3)) + 500000) // 1000000, 0), 10**10) for i in range(3)]
    nearest = [min(range(256), key=lambda c: (abs(lin(c) - x), c)) for x in s]
    return s, "#%02x%02x%02x" % tuple(nearest)


def simulated_pair(fg, bg, mode):
    """(simulated fg as #rrggbb, simulated bg, simulated ratio) of a pair, the foreground composited over the background first (4.2)."""
    (sf, hf), (sb, hb) = simulate(composite(fg, bg), mode), simulate(rgb_of(bg), mode)
    high, low = max(2126 * sf[0] + 7152 * sf[1] + 722 * sf[2], 2126 * sb[0] + 7152 * sb[1] + 722 * sb[2]), \
        min(2126 * sf[0] + 7152 * sf[1] + 722 * sf[2], 2126 * sb[0] + 7152 * sb[1] + 722 * sb[2])
    return hf, hb, (100 * (high + 5 * 10**12)) // (low + 5 * 10**12)


class TheSimulationIsWorkedAgain(unittest.TestCase):
    """4.5 on the generated elements by independent code: every pair of colours, ratio and verdict that the result documents of the plan carry."""

    def check_entry(self, entry, elements):
        """`elements`: (screen id, element id) -> the element of the generated export."""
        for item in entry["items"]:
            e = elements[(item["screenId"], item["id"])]
            self.assertEqual(item["bg"], e["bg"], item)
            self.assertEqual(item["fg"], "#%02x%02x%02x" % composite(e["fg"], e["bg"]), item)  # the composited foreground (4.2)
            self.assertEqual(item["ratioHundredths"], ratio(e["fg"], e["bg"]), item)
            for mode, pair in item["simulated"].items():
                fg, bg, simulated = simulated_pair(e["fg"], e["bg"], mode)
                self.assertEqual((pair["fg"], pair["bg"], pair["ratioHundredths"]), (fg, bg, simulated), (item["id"], mode))
                # The collapse rule (UC-6): only a pair that passed is judged, and it collapses when the simulated ratio is 0.02 or more under R.
                self.assertEqual(pair["collapses"], item["passes"] and simulated + 2 <= item["requiredHundredths"], (item["id"], mode))

    @staticmethod
    def elements_of(document):
        return {(s["id"], e["id"]): e for s in document["screens"] for e in s["elements"] if e["kind"] != "exempt"}

    def test_the_two_generated_sessions_follow_the_matrices_of_the_paper(self):
        for profile, result in (("complete", samples.uc_complete_result()), ("broken", samples.uc_broken_result())):
            self.check_entry(result["exports"][0], self.elements_of(parse(profile)[1]))

    def test_the_valid_exports_of_the_many_and_the_5000_samples_follow_them_too(self):
        by = {s.name: s for s in samples.build_samples()}
        for name in ("ui-many", "ui-failing-5000"):
            plan = next(r for r in samples.uc_plan() if r["sample"] == name)
            for entry in plan["uc"]["exports"]:
                self.assertEqual(entry["state"], "ok")
                document = json.loads(by[name].tree[entry["path"]])
                self.check_entry(entry, self.elements_of(document))
        # White on black keeps its colours under every mode but loses 1e-6 of white under the deuteranopia matrix (rows summing to 0.999999 to 1.000001).
        self.assertEqual({m: simulated_pair("#ffffff", "#000000", m)[2] for m in MATRICES}, {"protanopia": 2100, "deuteranopia": 2099, "tritanopia": 2100})

    def test_the_numbers_of_8_4_for_the_two_coloured_elements_are_the_hand_worked_ones(self):
        self.assertEqual({m: simulated_pair("#ff0000", "#000000", m)[2] for m in MATRICES}, {"protanopia": 328, "deuteranopia": 656, "tritanopia": 525})
        self.assertEqual({m: simulated_pair("#ff0000", "#004000", m)[2] for m in MATRICES}, {"protanopia": 181, "deuteranopia": 390, "tritanopia": 303})
        self.assertEqual(simulate(rgb_of("#ff0000"), "protanopia")[0], [1522860000, 1145030000, 0])  # 8.4: s_R, s_G and the clamped s_B

    def test_the_rows_of_the_matrices_are_the_ones_of_the_table_of_the_document(self):
        text = section("### 4.5", "**The computation**")
        for mode, rows in MATRICES.items():
            for row in rows:
                self.assertIn(", ".join(f"{n / 10**6:.6f}" for n in row), text, (mode, row))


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
                                                              "export_empty", "exports_not_analyzed", "findings_truncated")})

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
            self.assertEqual(run["uc"] is None, run["sample"] == "ui-not-candidates")  # the `document` of the result; none when the module is skipped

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

    def test_the_switch_is_on_so_the_plan_ends_with_the_ui_runs_and_every_older_run_has_the_fifth_module_row(self):
        self.assertIs(samples.UC_WIRED, True)
        plan = samples.e2e_plan()
        added = [r for r in plan if r["sample"].startswith("ui-")]
        self.assertEqual(len(added), len(self.plan))
        first = plan.index(added[0])
        self.assertEqual(plan[first:first + len(added)], added)  # appended, in the order of uc_plan() (the Layout Stress runs of X17 come after them)
        self.assertTrue(all(r["bi"] is None and r["is"] is None and r["pb"] is None and r["ac"] is None for r in added))
        for run in plan:
            self.assertIn("ui_contrast", run["moduleStatus"], run)
            if not run["sample"].startswith("ui-"):
                self.assertEqual(run["moduleStatus"]["ui_contrast"], "skipped", run)
        self.assertEqual(samples.UC_DOC_VERSION, "0.1.2")

    def test_the_failing_5000_sample_is_the_valid_and_bounded_export_of_8_6(self):
        self.assertIn("an export of **5000** failing text elements (`\"fg\":\"#777777\"` on white, 16 px) is `ok` and gets **200** `text_contrast_low` findings "
                      "(`medium`, the first 200 of the file, since they are equal in severity and code) and one `ui_contrast.findings_truncated` (`medium`) "
                      "with `maxFindings` 200 and `findingsTotal` 5000; the result has `failingText` 5000 and 12 `items`", DOC)
        data = self.by["ui-failing-5000"].tree[samples.UC_FAILING_FILE]
        document = json.loads(data)
        elements = document["screens"][0]["elements"]
        self.assertEqual((len(document["screens"]), len(elements), len({e["id"] for e in elements})), (1, 5000, 5000))
        self.assertTrue(all((e["fg"], e["bg"], e["sizePx"], e["kind"]) == ("#777777", "#ffffff", 16, "text") for e in elements))
        self.assertEqual(ratio("#777777", "#ffffff"), 447)
        self.assertTrue(data.endswith(b"}\n") and data.count(b"\n") == 1 and len(data) < 8 * 1024 * 1024)
        run = next(r for r in self.plan if r["sample"] == "ui-failing-5000")
        found = run["findings"]
        self.assertEqual([f["code"] for f in found], self.by["ui-failing-5000"].expected["codes"])
        self.assertEqual(len(found), 201)
        low = [f for f in found if f["code"] == "ui_contrast.text_contrast_low"]
        self.assertEqual([f["params"]["elementId"] for f in low], [e["id"] for e in elements[:200]])  # the first 200 of the file
        self.assertTrue(all((f["severity"], f["path"]) == ("medium", samples.UC_FAILING_FILE) for f in found))
        self.assertEqual(found[-1], {"code": "ui_contrast.findings_truncated", "severity": "medium", "path": samples.UC_FAILING_FILE,
                                     "params": {"maxFindings": 200, "findingsTotal": 5000}})
        entry = run["uc"]["exports"][0]
        self.assertEqual((entry["failingText"], len(entry["items"]), entry["itemsOmitted"], entry["worstRatioHundredths"]), (5000, 12, 4988, 447))
        self.assertEqual((entry["textElements"], entry["screenList"]), (5000, [{"id": "a", "judged": 5000, "failing": 5000, "collapsing": 0}]))
        self.assertEqual([i["id"] for i in entry["items"]], [e["id"] for e in elements[:12]])  # the elements with a finding come first, in file order

    def test_the_result_of_the_broken_sample_is_the_document_of_8_4_as_printed(self):
        block = section("### 8.4", "(4644 bytes.)").split("```json\n")[-1].split("```", 1)[0]
        self.assertEqual(json.loads(block), samples.uc_broken_result())
        wrapped = samples.uc_broken_result("Menu-0.4/")
        self.assertEqual(wrapped["exports"][0]["path"], "Menu-0.4/screens.ui-contrast.json")
        self.assertEqual({**wrapped, "exports": [{**wrapped["exports"][0], "path": "screens.ui-contrast.json"}]}, samples.uc_broken_result())

    def test_the_result_of_the_complete_sample_follows_from_8_3(self):
        entry = samples.uc_complete_result()["exports"][0]
        statistics = {k: entry[k] for k in ("screens", "textElements", "componentElements", "exemptElements", "failingText", "failingComponent",
                                              "worstRatioHundredths", "screensOmitted", "itemsOmitted")}
        self.assertEqual(statistics, {"screens": 2, "textElements": 6, "componentElements": 2, "exemptElements": 1, "failingText": 0,
                                      "failingComponent": 0, "worstRatioHundredths": 303, "screensOmitted": 0, "itemsOmitted": 0})
        self.assertEqual(entry["collapsing"], {"protanopia": 0, "deuteranopia": 0, "tritanopia": 0})
        self.assertEqual(entry["screenList"], [{"id": "main_menu", "judged": 4, "failing": 0, "collapsing": 0}, {"id": "hud", "judged": 4, "failing": 0, "collapsing": 0}])
        self.assertIn("`screens` 2, `textElements` 6, `componentElements` 2, `exemptElements` 1, `failingText` 0, `failingComponent` 0, `collapsing` all 0, "
                      "`worstRatioHundredths` 303 (`score_text`), `screenList` `main_menu` (judged 4) and `hud` (judged 4)", DOC)
        # The eight elements, in the order of the file, with the ratio and requirement the generated export gives by the independent arithmetic.
        got = judged("complete")
        self.assertEqual([(i["screenId"], i["id"]) for i in entry["items"]], list(got))
        for item in entry["items"]:
            self.assertEqual((item["ratioHundredths"], item["requiredHundredths"]), got[(item["screenId"], item["id"])], item)
            self.assertTrue(item["passes"])
            self.assertTrue(all(not pair["collapses"] for pair in item["simulated"].values()), item)
        # `ammo_text` is the composited colour of 8.3 (#ffffffcc over #202020), and `health_text` has the three pairs the document prints.
        by_id = {i["id"]: i for i in entry["items"]}
        self.assertEqual(by_id["ammo_text"]["fg"], "#d2d2d2")
        self.assertIn("`health_text` has `simulated` protanopia `#ffe500` on `#000000` 1649, deuteranopia `#efd63a` 1434 and tritanopia `#00f7d9` 1531", DOC)
        self.assertEqual({m: (p["fg"], p["bg"], p["ratioHundredths"]) for m, p in by_id["health_text"]["simulated"].items()},
                         {"protanopia": ("#ffe500", "#000000", 1649), "deuteranopia": ("#efd63a", "#000000", 1434), "tritanopia": ("#00f7d9", "#000000", 1531)})
        self.assertEqual({m: p["ratioHundredths"] for m, p in by_id["health_icon"]["simulated"].items()}, {"protanopia": 328, "deuteranopia": 656, "tritanopia": 525})
        self.assertEqual(entry["export"], {"name": "Menu and HUD", "engine": None, "build": None})

    def test_every_result_has_the_level_aa_and_the_totals_the_findings_say(self):
        limits = {"level": "AA", "textHundredths": 450, "largeTextHundredths": 300, "componentHundredths": 300}
        for run in self.plan:
            if run["uc"] is None:
                continue
            self.assertEqual(run["uc"]["thresholds"], limits, run["sample"])
            self.assertEqual(run["uc"]["exportsAnalyzed"], len(run["uc"]["exports"]), run["sample"])
        many = next(r for r in self.plan if r["sample"] == "ui-many")["uc"]
        self.assertEqual((many["exportsTotal"], many["exportsAnalyzed"]), (5, 4))
        self.assertEqual([e["path"] for e in many["exports"]], [f"export-{n}.ui-contrast.json" for n in range(1, 5)])
        structure = next(r for r in self.plan if r["sample"] == "ui-structure")["uc"]
        self.assertEqual([(e["path"], e["state"]) for e in structure["exports"]],
                         [("cut.ui-contrast.json", "invalid"), ("empty.ui-contrast.json", "empty"), ("version2.ui-contrast.json", "invalid"),
                          ("wrongtype.ui-contrast.json", "invalid")])  # the ordinal order of the paths
        self.assertTrue(all(e["export"] is None for e in structure["exports"] if e["state"] == "invalid"))
        self.assertEqual(structure["exports"][1]["screens"], 1)  # valid, one screen without an element


if __name__ == "__main__":
    unittest.main()
