"""Tests of the Layout Stress samples of infra/scripts/samples.py (task X17): `make samples`.

The exports are generated, never committed, so the tests prove that the bytes the script builds are the exports of
docs/layout-stress.md 8.2 (size and SHA-256 read from the document itself, the layout paragraph, the code blocks), that the numbers of
8.3 and 8.4 follow from them (the integer geometry worked again here, on the generated elements, by a few lines of independent code),
that the output is deterministic, and that the expectations written next to the samples are the findings of the document. Stage 2 (X17):
`samples.LS_WIRED` is on, so the smoke, the e2e test and the MCP scenario ask for these runs; the result documents of the plan (`ls`) are
worked again here from the generated exports by a judge written from sections 3 and 4 of the document (not from the plan), and compared with
the canonical JSON printed in 8.3 and 8.4. Everything runs in a temporary folder; nothing needs Docker. Run with `make test-infra`.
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
DOC = (ROOT / "docs" / "layout-stress.md").read_text(encoding="utf-8")
LS_NAMES = ["layout-complete", "layout-broken", "layout-wrapped", "layout-structure", "layout-many", "layout-failing-5000", "layout-not-candidates",
            "hostile-layout-too-large", "hostile-layout-too-many-layouts", "hostile-layout-too-many-elements", "hostile-layout-25-problems"]
HOSTILE_ZIP_ONLY = ["hostile-layout-too-large", "hostile-layout-too-many-layouts", "hostile-layout-too-many-elements"]


def section(start, end):
    return DOC.split(start, 1)[1].split(end, 1)[0]


def parse(profile):
    data = samples.ls_export(profile)[0]
    return data, json.loads(data)


def layouts(profile):
    """(screen, width, height) -> the layout object, of a generated export."""
    return {(lay["screen"], lay["viewport"]["width"], lay["viewport"]["height"]): lay for lay in parse(profile)[1]["layouts"]}


def box(e):
    return (e["x"], e["y"], e["x"] + e["w"], e["y"] + e["h"])


def meet(a, b):
    """The intersection of two half-open rectangles (x0, y0, x1, y1), `None` when they share no pixel."""
    r = (max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3]))
    return r if r[0] < r[2] and r[1] < r[3] else None


def area(r):
    return 0 if r is None else (r[2] - r[0]) * (r[3] - r[1])


def permille(whole, inside):
    """floorDiv(1000 * (A - inside), A): the part outside, rounded down (3.2)."""
    return (1000 * (whole - inside)) // whole


class Section82(unittest.TestCase):
    def test_the_sizes_and_hashes_are_the_ones_of_the_paragraph_of_8_2(self):
        text = section("### 8.2", "The inventory is one panel")
        found = {m[0]: (int(m[1]), m[2]) for m in re.findall(r"`(complete|broken)` \*\*(\d+) bytes\*\*, `([0-9a-f]{64})`", text)}
        self.assertEqual(set(found), {"complete", "broken"})
        for profile, (size, digest, *_rest) in samples.LS_DOC_FILES.items():
            self.assertEqual((size, digest), found[profile], profile)
            data = samples.ls_exports()[profile]
            self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (size, digest), profile)

    def test_the_complete_export_is_the_code_block_of_the_document_byte_for_byte(self):
        block = section("### 8.2", "### 8.3").split("`complete`:\n", 1)[1].split("```json\n", 1)[1].split("```", 1)[0]
        self.assertEqual(samples.ls_export("complete")[0].decode(), block)

    def test_every_line_of_the_broken_block_is_a_line_of_the_generated_export(self):
        block = section("### 8.2", "### 8.3").split("The lines that differ from `complete` or are new:", 1)[1].split("```json\n", 1)[1].split("```", 1)[0]
        lines = [x.rstrip(",") for x in samples.ls_export("broken")[0].decode().split("\n")]
        shown = [line.rstrip(",") for line in block.split("\n") if line and not line.startswith("...")]
        self.assertEqual(len(shown), 17)
        for line in shown:
            self.assertIn(line, lines, line)
        self.assertIn("(The `...` stands for the lines of that layout that are the same as in `complete`", DOC)

    def test_the_file_layout_is_the_paragraph_of_the_document(self):
        data, doc = parse("complete")
        lines = data.decode().split("\n")
        self.assertEqual(lines[:6], ["{", '"format": "shipcheck.layout-stress",', '"formatVersion": 1,', '"export": {"name": "Inventory and HUD"},',
                                     '"layouts": [',
                                     '{"screen": "inventory", "viewport": {"width": 1920, "height": 1080}, "elements": ['])
        self.assertEqual(lines[-5:], ['{"id": "quest_9", "kind": "text", "interactive": false, "x": 64, "y": 400, "w": 320, "h": 32, "parent": "quest_list"}',
                                      "]}", "]", "}", ""])
        self.assertTrue(data.endswith(b"}\n") and not data.endswith(b"\n\n"))
        self.assertEqual(list(doc), ["format", "formatVersion", "export", "layouts"])
        self.assertEqual(doc["export"], {"name": "Inventory and HUD"})
        self.assertEqual(parse("broken")[1]["export"], {"name": "Inventory and HUD, stressed"})
        for text in ("`{`, then the lines", "one element per line", "`id`, `kind`, `interactive`, `x`, `y`, `w`, `h`, then `z`, `parent`, `clip`, `scrolls` "
                     "and `textOverflow` **only when set**", "one LF"):
            self.assertIn(text, section("### 8.2", "### 8.3"))
        self.assertIn("The folder of a sample holds one file, `layouts.layout-stress.json`", DOC)
        for profile in ("complete", "broken"):  # every member in the order of the document
            for lay in parse(profile)[1]["layouts"]:
                self.assertEqual(list(lay)[:2], ["screen", "viewport"])
                self.assertEqual(list(lay)[-1], "elements")
                self.assertTrue(set(lay) <= {"screen", "viewport", "safeArea", "elements"})
                for e in lay["elements"]:
                    self.assertEqual(list(e), [k for k in samples.LS_ORDER if k in e])
                    self.assertTrue(all(type(e[k]) is int for k in ("x", "y", "w", "h", "z") if k in e))
                    self.assertIs(type(e["interactive"]), bool)

    def test_the_counts_the_document_states(self):
        self.assertEqual(samples.ls_export("complete")[1:], (3, 19))
        self.assertEqual(samples.ls_export("broken")[1:], (4, 21))
        self.assertIn("`layoutsTotal` 3, `elementsTotal` 19 (6 + 6 + 7), `judgedElements` 14 (4 + 4 + 6), `interactiveElements` 5, `decorElements` 2", DOC)
        self.assertIn("(`layoutsTotal` 4, `elementsTotal` 21 (6 + 6 + 7 + 2), `judgedElements` 16 (4 + 4 + 7 + 1), `interactiveElements` 11, `decorElements` 2", DOC)
        self.assertIn("all of it, 21 elements in 3021 bytes", DOC)
        for profile, per_layout, interactive, decor in (("complete", [6, 6, 7], 5, 2), ("broken", [6, 6, 7, 2], 11, 2)):
            lays = parse(profile)[1]["layouts"]
            self.assertEqual([len(lay["elements"]) for lay in lays], per_layout, profile)
            every = [e for lay in lays for e in lay["elements"]]
            self.assertEqual((sum(e["interactive"] for e in every), sum(e["kind"] == "decor" for e in every)), (interactive, decor), profile)

    def test_the_resolutions_of_the_layouts(self):
        self.assertEqual(list(layouts("complete")), [("inventory", 1920, 1080), ("inventory", 3440, 1440), ("hud", 1280, 720)])
        self.assertEqual(list(layouts("broken")), [("inventory", 1920, 1080), ("inventory", 3440, 1440), ("hud", 1280, 720), ("inventory", 1280, 720)])
        # `broken` is the 1920 layout of `complete`, unchanged
        self.assertEqual(layouts("broken")[("inventory", 1920, 1080)], layouts("complete")[("inventory", 1920, 1080)])
        self.assertEqual(layouts("complete")[("inventory", 3440, 1440)]["safeArea"], {"x": 120, "y": 0, "w": 3200, "h": 1440})
        self.assertEqual(layouts("complete")[("hud", 1280, 720)]["safeArea"], {"x": 64, "y": 36, "w": 1152, "h": 648})
        self.assertNotIn("safeArea", layouts("broken")[("inventory", 1280, 720)])

    def test_the_version_of_the_document_is_the_one_the_index_names(self):
        self.assertIn(f"| Version | **{samples.LS_DOC_VERSION}** (format version **1**) |", DOC)
        index = samples.index_of(samples.build_samples(), {})
        self.assertEqual(index["layoutStressDocument"], f"docs/layout-stress.md {samples.LS_DOC_VERSION}")

    def test_a_change_of_the_generator_fails_instead_of_writing_other_bytes(self):
        with mock.patch.dict(samples.LS_DOC_FILES, {"broken": (3021, "0" * 64, 4, 21)}):
            with self.assertRaises(AssertionError):
                samples.ls_exports()
        with mock.patch.dict(samples.LS_DOC_FILES, {"complete": (2815, samples.LS_DOC_FILES["complete"][1], 3, 18)}):
            with self.assertRaises(AssertionError):
                samples.ls_exports()


class TheNumbersOf83And84AreWorkedAgain(unittest.TestCase):
    """The integer geometry of 3 and 4 on the generated elements, written here independently of the findings that the samples carry."""

    @staticmethod
    def element(profile, screen, width, height, ident):
        lay = layouts(profile)[(screen, width, height)]
        return lay, next(e for e in lay["elements"] if e["id"] == ident)

    @staticmethod
    def clip_of(lay, e):
        """The inherited clip (2.7): the intersection of the clips of the ancestors, `None` for no parent."""
        by = {x["id"]: x for x in lay["elements"]}
        clip, parent = None, e.get("parent")
        while parent:
            p = by[parent]
            c = (p["clip"]["x"], p["clip"]["y"], p["clip"]["x"] + p["clip"]["w"], p["clip"]["y"] + p["clip"]["h"]) if "clip" in p else None
            clip = c if clip is None else (clip if c is None else meet(clip, c))
            parent = p.get("parent")
        return clip

    def test_the_complete_export_is_inside_everything_it_is_judged_against(self):
        for (screen, width, height), lay in layouts("complete").items():
            viewport = (0, 0, width, height)
            safe = lay.get("safeArea")
            for e in lay["elements"]:
                if e["kind"] in ("decor", "container") and not e["interactive"]:
                    continue
                under_scroll = e.get("parent") == "quest_list"
                if under_scroll and e["id"] == "quest_9":  # 8.3: wholly below the clip of a list that scrolls, so not judged for position
                    self.assertEqual(meet(box(e), self.clip_of(lay, e)), None)
                    continue
                self.assertEqual(area(meet(box(e), viewport)), e["w"] * e["h"], (screen, e["id"]))
                if safe:
                    self.assertEqual(area(meet(box(e), (safe["x"], safe["y"], safe["x"] + safe["w"], safe["y"] + safe["h"]))), e["w"] * e["h"], e["id"])
                clip = self.clip_of(lay, e)
                if clip:
                    self.assertEqual(area(meet(box(e), clip)), e["w"] * e["h"], e["id"])
                if e["interactive"]:
                    self.assertGreaterEqual(min(e["w"], e["h"]), 24, e["id"])
        self.assertEqual(box(self.element("complete", "inventory", 1920, 1080, "close_button")[1]), (1500, 150, 1548, 198))
        quest = self.element("complete", "hud", 1280, 720, "quest_9")
        self.assertEqual((self.clip_of(*quest), box(quest[1])), ((64, 120, 384, 360), (64, 400, 384, 432)))
        self.assertTrue(self.element("complete", "hud", 1280, 720, "quest_list")[1]["scrolls"])

    def test_use_button_of_the_wide_layout_is_outside_the_viewport_and_clipped(self):
        lay, e = self.element("broken", "inventory", 3440, 1440, "use_button")
        a = e["w"] * e["h"]
        self.assertEqual((box(e), a), ((3400, 1040, 3580, 1096), 10080))
        self.assertEqual(permille(a, area(meet(box(e), (0, 0, 3440, 1440)))), 777)
        self.assertEqual(self.clip_of(lay, e), (1120, 320, 2320, 1120))
        self.assertEqual(permille(a, area(meet(box(e), self.clip_of(lay, e)))), 1000)

    def test_item_icon_is_a_little_outside_and_the_title_overflows(self):
        _, e = self.element("broken", "inventory", 3440, 1440, "item_icon")
        self.assertEqual((box(e), "parent" in e), ((-20, 400, 76, 496), False))
        self.assertEqual(permille(9216, area(meet(box(e), (0, 0, 3440, 1440)))), 208)
        self.assertIs(self.element("broken", "inventory", 3440, 1440, "title")[1]["textOverflow"], True)
        self.assertNotIn("textOverflow", self.element("broken", "inventory", 1920, 1080, "title")[1])

    def test_health_text_is_partly_outside_the_safe_area(self):
        lay, e = self.element("broken", "hud", 1280, 720, "health_text")
        safe = lay["safeArea"]
        self.assertEqual(meet(box(e), (0, 0, 1280, 720)), box(e))
        self.assertEqual(permille(6400, area(meet(box(e), (safe["x"], safe["y"], safe["x"] + safe["w"], safe["y"] + safe["h"])))), 120)

    def test_the_small_layout_has_a_button_with_no_pixel_on_screen(self):
        _, e = self.element("broken", "inventory", 1280, 720, "use_button")
        self.assertEqual((box(e), area(meet(box(e), (0, 0, 1280, 720)))), ((1300, 600, 1420, 656), 0))

    def test_the_overlap_and_the_covering_of_the_hud(self):
        heal, buff = self.element("broken", "hud", 1280, 720, "heal_button")[1], self.element("broken", "hud", 1280, 720, "buff_button")[1]
        i = area(meet(box(heal), box(buff)))
        self.assertEqual((i, 10 * i >= 4800, (1000 * i) // 4800), (1920, True, 400))
        shop, popup = self.element("broken", "hud", 1280, 720, "shop_button")[1], self.element("broken", "hud", 1280, 720, "shop_popup_button")[1]
        self.assertEqual((area(meet(box(shop), box(popup))), shop["w"] * shop["h"], shop["z"] < popup["z"]), (1600, 1600, True))  # covered: I = area
        self.assertNotEqual(i, 4800)  # the overlap pair is not a covering
        menu, mute = self.element("broken", "hud", 1280, 720, "menu_button")[1], self.element("broken", "hud", 1280, 720, "mute_button")[1]
        self.assertIsNone(meet(box(menu), box(mute)))
        self.assertEqual((min(menu["w"], menu["h"]), 2 * min(menu["w"], menu["h"]) >= 24), (20, True))  # medium
        self.assertEqual((min(mute["w"], mute["h"]), 2 * min(mute["w"], mute["h"]) >= 24), (10, False))  # high
        self.assertEqual(sum(1 for e in layouts("broken")[("hud", 1280, 720)]["elements"] if min(e["w"], e["h"]) < 24), 2)

    def test_the_findings_of_the_samples_are_the_json_block_of_8_4(self):
        block = json.loads(section("### 8.4", "The two `element_outside_viewport`").split("```json\n", 1)[1].split("```", 1)[0])
        found = samples.ls_broken_findings()
        self.assertEqual([{"code": b["code"], "severity": b["severity"], "params": b["params"]} for b in block],
                         [{"code": f["code"], "severity": f["severity"], "params": f["params"]} for f in found])
        self.assertEqual(len(found), 10)
        self.assertTrue(all(f["path"] == "layouts.layout-stress.json" for f in found))

    def test_the_findings_are_in_the_canonical_order_of_the_core(self):
        found = samples.ls_broken_findings()
        key = lambda f: (f["code"], json.dumps(f["params"], sort_keys=True, separators=(",", ":")))  # noqa: E731
        self.assertEqual(found, sorted(found, key=key))
        self.assertEqual([f["params"]["elementId"] for f in found if f["code"].endswith("element_outside_viewport")], ["item_icon", "use_button"])
        self.assertEqual([f["params"]["elementId"] for f in found if f["code"].endswith("target_too_small")], ["menu_button", "mute_button"])

    def test_every_param_agrees_with_the_generated_export(self):
        for f in samples.ls_broken_findings():
            p = f["params"]
            lay, e = self.element("broken", p["screenId"], p["viewportWidthPx"], p["viewportHeightPx"], p["elementId"])
            if f["code"].endswith("target_too_small"):
                self.assertEqual((p["widthPx"], p["heightPx"]), (e["w"], e["h"]), f)
            if "otherElementId" in p:
                self.assertIn(p["otherElementId"], [x["id"] for x in lay["elements"]], f)
            if "coveringElementId" in p:
                self.assertIn(p["coveringElementId"], [x["id"] for x in lay["elements"]], f)
        severities = [(f["params"]["elementId"], f["code"].split(".")[1], f["severity"]) for f in samples.ls_broken_findings()]
        self.assertIn(("use_button", "element_outside_viewport", "high"), severities)  # interactive and 777 >= 500
        self.assertIn(("item_icon", "element_outside_viewport", "medium"), severities)  # not interactive

    def test_the_wrapped_findings_differ_only_by_the_path(self):
        plain, wrapped = samples.ls_broken_findings(), samples.ls_broken_findings("Menu-0.4/")
        self.assertEqual([{**f, "path": None} for f in plain], [{**f, "path": None} for f in wrapped])
        self.assertTrue(all(f["path"] == "Menu-0.4/layouts.layout-stress.json" for f in wrapped))


class GeneratedFiles(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}

    def test_the_names_and_forms(self):
        self.assertEqual([n for n in self.by if n in LS_NAMES], LS_NAMES)
        for name in LS_NAMES:
            self.assertEqual(self.by[name].module, "layout_stress", name)
            self.assertEqual(self.by[name].hostile, name.startswith("hostile-"), name)
        self.assertEqual([n for n in LS_NAMES if not self.by[n].folder], ["layout-wrapped"] + HOSTILE_ZIP_ONLY)
        self.assertTrue(all(self.by[n].zip for n in LS_NAMES))
        self.assertEqual({n for n in LS_NAMES if self.by[n].deflate}, set(HOSTILE_ZIP_ONLY))

    def test_the_complete_and_broken_folders_hold_the_one_file(self):
        self.assertEqual(self.by["layout-complete"].tree, {samples.LS_FILE: samples.ls_exports()["complete"]})
        self.assertEqual(self.by["layout-broken"].tree, {samples.LS_FILE: samples.ls_exports()["broken"]})

    def test_generating_twice_gives_identical_bytes(self):
        self.assertEqual(samples.ls_exports(), samples.ls_exports())
        again = {s.name: s.tree for s in samples.build_samples() if s.name in LS_NAMES}
        self.assertEqual(again, {n: self.by[n].tree for n in LS_NAMES})
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            for root in (a, b):
                for name in ("layout-broken", "layout-wrapped"):
                    samples.write_zip(Path(root) / f"{name}.zip", self.by[name].tree, self.by[name].deflate)
            for name in ("layout-broken", "layout-wrapped"):
                self.assertEqual((Path(a) / f"{name}.zip").read_bytes(), (Path(b) / f"{name}.zip").read_bytes())

    def test_the_wrapped_zip_is_the_broken_folder_in_a_wrapper_with_the_macos_entry_beside_it(self):
        self.assertEqual(sorted(self.by["layout-wrapped"].tree), ["Menu-0.4/layouts.layout-stress.json", "__MACOSX/._layouts.layout-stress.json"])
        self.assertEqual(self.by["layout-wrapped"].tree["Menu-0.4/layouts.layout-stress.json"], self.by["layout-broken"].tree[samples.LS_FILE])
        text = section("### 8.5", "### 8.6")
        self.assertIn("`Menu-0.4/layouts.layout-stress.json`", text)
        self.assertIn("`__MACOSX/._layouts.layout-stress.json`", text)

    def test_the_invalid_documents_are_the_ones_of_8_6(self):
        text = section("### 8.6", "### 8.7")
        self.assertIn('`H` stands for `"format":"shipcheck.layout-stress","formatVersion":1`', text)
        self.assertIn('`V` for `"viewport":{"width":1280,"height":720}`', text)
        self.assertIn('`B` for `{"id":"a","kind":"button","interactive":true,"x":0,"y":0,"w":100,"h":50}`', text)
        self.assertIn('`S` for `"layouts":[{"screen":"s",V,"elements":[B]}]`', text)
        self.assertIn("| `[]` | `wrong_type` | `\"\"` |", text)
        self.assertIn("| `{ \"format\": ` (cut off) / an empty file | `syntax` (`location.line` 1) |", text)
        self.assertIn("| `{H}` with `formatVersion` 2 and `\"layouts\":[[true]]` (the only finding) | `unsupported_version` | `/formatVersion` |", text)
        self.assertIn("`{H,\"layouts\":[{\"screen\":\"s\",V,\"elements\":[]}]}` is `ok` as a document but has no judged element: state `empty`, "
                      "and one `layout_stress.export_empty` (`medium`)", text)
        self.assertEqual(json.loads("{" + samples.LS_H + "," + samples.LS_S + "}"),
                         json.loads('{"format":"shipcheck.layout-stress","formatVersion":1,"layouts":[{"screen":"s","viewport":{"width":1280,"height":720},'
                                    '"elements":[{"id":"a","kind":"button","interactive":true,"x":0,"y":0,"w":100,"h":50}]}]}'))
        with self.assertRaises(ValueError):
            json.loads(samples.LS_CUT)
        self.assertEqual(json.loads(samples.LS_WRONG_TYPE), [])
        version2 = json.loads(samples.LS_VERSION_2)
        self.assertEqual((version2["formatVersion"], version2["layouts"], version2["format"]), (2, [[True]], "shipcheck.layout-stress"))
        empty = json.loads(samples.LS_EMPTY)
        self.assertEqual((empty["format"], empty["formatVersion"], empty["layouts"]),
                         ("shipcheck.layout-stress", 1, [{"screen": "s", "viewport": {"width": 1280, "height": 720}, "elements": []}]))
        structure = self.by["layout-structure"].tree
        self.assertEqual(sorted(structure), ["cut.layout-stress.json", "empty.layout-stress.json", "version2.layout-stress.json", "wrongtype.layout-stress.json"])
        for data in structure.values():
            self.assertTrue(data.endswith(b"\n") and data.count(b"\n") == 1)  # one line and one LF

    def test_the_valid_exports_and_the_names_that_are_not_candidates(self):
        many = self.by["layout-many"].tree
        self.assertEqual(sorted(many), [f"export-{n}.layout-stress.json" for n in range(1, 6)])
        self.assertEqual({v for v in many.values()}, {(samples.LS_PASSING + "\n").encode()})
        passing = json.loads(samples.LS_PASSING)["layouts"][0]
        play = passing["elements"][0]
        self.assertEqual((passing["viewport"], area(meet(box(play), (0, 0, 1280, 720))), min(play["w"], play["h"])),
                         ({"width": 1280, "height": 720}, 160 * 48, 48))  # nothing to report
        block = section("### 8.1", "It is `ok`").split("```json\n", 1)[1].split("```", 1)[0]
        self.assertEqual(samples.LS_SMALLEST + "\n", block)
        text = section("**Files that are not candidates:**", "An input with only these")
        names = sorted(self.by["layout-not-candidates"].tree)
        for name in names:
            if name != samples.MANIFEST_NAME:
                self.assertIn(f"`{name}`", text)
        self.assertIn("`shipcheck.manifest.json`", text)
        self.assertEqual(len(names), 6)
        self.assertIn("Five valid exports: the first four are judged and one `layout_stress.exports_not_analyzed` (`medium`, `location.path` `null`) "
                      "has `maxExports` 4 and `exportsTotal` 5", DOC)

    def test_the_limits_are_one_over(self):
        big = self.by["hostile-layout-too-large"].tree["big.layout-stress.json"]
        self.assertEqual(len(big), 8 * 1024 * 1024 + 1)
        self.assertTrue(big.endswith(b"\n"))
        self.assertEqual(json.loads(big)["layouts"][0]["elements"][0]["id"], "a")  # a valid document, only too big
        self.assertIn("| 8 MiB + 1 bytes | `too_large` |", DOC)
        many = json.loads(self.by["hostile-layout-too-many-layouts"].tree["many-layouts.layout-stress.json"])
        self.assertEqual((len(many["layouts"]), len({lay["screen"] for lay in many["layouts"]})), (121, 121))
        self.assertIn("| 121 layouts | `too_many_items` | `/layouts` |", DOC)
        data = self.by["hostile-layout-too-many-elements"].tree["many-elements.layout-stress.json"]
        document = json.loads(data)
        elements = document["layouts"][0]["elements"]
        self.assertEqual((len(document["layouts"]), len(elements), len({e["id"] for e in elements})), (1, 1001, 1001))
        self.assertEqual(sum(e["interactive"] for e in elements), 0)  # the 256 interactive limit is not the one tested
        self.assertEqual(data.count(b"\n"), 1)
        self.assertLess(len(data), 8 * 1024 * 1024)  # judged by the count, not the size
        self.assertIn("| 1001 elements in one layout | `too_many_items` | `/layouts/0/elements` |", DOC)
        self.assertEqual((samples.LS_MAX_LAYOUTS, samples.LS_MAX_ELEMENTS, samples.LS_MAX_EXPORTS), (120, 1000, 4))
        self.assertTrue(all(len(self.by[n].tree) == 1 for n in LS_NAMES if n.startswith("hostile-")))

    def test_the_25_problems_are_the_row_of_8_6(self):
        data = self.by["hostile-layout-25-problems"].tree["problems.layout-stress.json"]
        elements = json.loads(data)["layouts"][0]["elements"]
        self.assertEqual((len(elements), {e["kind"] for e in elements}, len({e["id"] for e in elements})), (25, {"label"}, 25))
        self.assertIn("| 25 elements with `\"kind\":\"label\"` | 20 x `invalid_value`, then 1 x `more_problems`", DOC)
        expected = self.by["hostile-layout-25-problems"].expected
        # The core stores findings that tie on path, line and code sorted by their params as canonical JSON (RunFindingSink.CANONICAL_ORDER).
        keys = [json.dumps({"layoutPointer": q, "layoutProblem": p}, separators=(",", ":")) for p, q in zip(expected["problems"], expected["pointers"])]
        self.assertEqual(keys, sorted(keys))
        self.assertEqual(len(expected["codes"]), 21)
        self.assertEqual((expected["problems"][0], expected["pointers"][0]), ("more_problems", ""))
        self.assertEqual(expected["pointers"][1:5], ["/layouts/0/elements/0/kind", "/layouts/0/elements/1/kind", "/layouts/0/elements/10/kind",
                                                     "/layouts/0/elements/11/kind"])
        self.assertEqual(expected["pointers"][-1], "/layouts/0/elements/9/kind")
        self.assertEqual(sorted(expected["pointers"][1:]), sorted(f"/layouts/0/elements/{n}/kind" for n in range(20)))
        self.assertEqual(expected["problems"].count("invalid_value"), 20)

    def test_every_generated_zip_is_written_and_read_back_by_the_verify_of_the_script(self):
        with tempfile.TemporaryDirectory() as folder:
            out = io.StringIO()
            self.assertEqual(samples.main(["generate", folder], out, sys.stderr), 0, out.getvalue())
            names = zipfile.ZipFile(Path(folder) / "zips" / "layout-wrapped.zip").namelist()
            self.assertEqual(names, ["Menu-0.4/layouts.layout-stress.json", "__MACOSX/._layouts.layout-stress.json"])
            self.assertFalse((Path(folder) / "folders" / "layout-wrapped").exists())
            self.assertFalse((Path(folder) / "folders" / "hostile-layout-too-large").exists())
            for name in HOSTILE_ZIP_ONLY:
                self.assertEqual(zipfile.ZipFile(Path(folder) / "zips" / f"{name}.zip").infolist()[0].compress_type, zipfile.ZIP_DEFLATED, name)
            index = json.loads((Path(folder) / "samples.json").read_text(encoding="utf-8"))
            self.assertEqual(index["layoutStress"]["wired"], True)
            self.assertEqual(index["layoutStress"]["plan"], json.loads(json.dumps(samples.ls_plan())))
            self.assertEqual([r for r in index["e2e"] if r["sample"].startswith("layout-")],
                             json.loads(json.dumps([{**run, "bi": None, "is": None, "pb": None, "ac": None, "uc": None, "moduleStatus": {**run["moduleStatus"], "session_stability": "skipped"}} for run in samples.ls_plan()])))
            by = {s["name"]: s for s in index["samples"]}
            for name in LS_NAMES:
                self.assertEqual(by[name]["module"], "layout_stress", name)
                self.assertEqual(by[name]["expected"], self.by[name].expected, name)


class TheExpectations(unittest.TestCase):
    PARAMS = {  # 5.1: the params of each code, exactly
        "export_invalid": ["layoutProblem", "layoutPointer"], "export_empty": [], "exports_not_analyzed": ["maxExports", "exportsTotal"],
        "element_offscreen": ["screenId", "viewportWidthPx", "viewportHeightPx", "elementId"],
        "element_outside_viewport": ["screenId", "viewportWidthPx", "viewportHeightPx", "elementId", "outsideViewportPermille"],
        "element_outside_safe_area": ["screenId", "viewportWidthPx", "viewportHeightPx", "elementId", "outsideSafeAreaPermille"],
        "element_clipped": ["screenId", "viewportWidthPx", "viewportHeightPx", "elementId", "clippedPermille"],
        "interactive_overlap": ["screenId", "viewportWidthPx", "viewportHeightPx", "elementId", "otherElementId", "overlapPermille"],
        "interactive_covered": ["screenId", "viewportWidthPx", "viewportHeightPx", "elementId", "coveringElementId"],
        "target_too_small": ["screenId", "viewportWidthPx", "viewportHeightPx", "elementId", "widthPx", "heightPx", "requiredPx"],
        "text_overflow": ["screenId", "viewportWidthPx", "viewportHeightPx", "elementId"],
        "findings_truncated": ["maxFindings", "findingsTotal"],
    }

    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}
        cls.plan = samples.ls_plan()
        rows = re.findall(r"(?m)^\| `(layout_stress\.[a-z_]+)` \| ([^|]+) \| ([^|]+) \|", section("### 5.1 Findings", "**Param typing"))
        cls.catalogue = {code: re.findall(r"`(\w+)`", severity) for code, severity, _ in rows}
        cls.rows = {code: params for code, _, params in rows}

    def test_the_catalogue_of_the_document_was_read(self):
        self.assertEqual(len(self.catalogue), 12, self.catalogue)
        self.assertEqual({c.split(".")[1] for c in self.catalogue}, set(self.PARAMS))
        for code, params in self.rows.items():  # the names the table spells out are among the ones this file expects
            for name in re.findall(r"`(\w+)`", params):
                if name not in ("none", "null", "path") and not name.startswith("element_"):
                    self.assertIn(name, self.PARAMS[code.split(".")[1]], (code, name))

    def test_every_finding_is_a_code_of_the_catalogue_with_its_severity_and_exactly_its_params(self):
        seen = set()
        for finding in [f for run in self.plan for f in run["findings"]] + samples.ls_broken_findings():
            self.assertIn(finding["severity"], self.catalogue[finding["code"]], finding)
            self.assertEqual(sorted(finding["params"]), sorted(self.PARAMS[finding["code"].split(".")[1]]), finding)
            self.assertTrue(all(type(v) is int or isinstance(v, str) for v in finding["params"].values()))
            self.assertTrue(finding["path"] is None or finding["path"].endswith(samples.LS_SUFFIX), finding)
            seen.add(finding["code"])
        self.assertEqual(seen, {"layout_stress." + n for n in self.PARAMS})  # every code of the catalogue has a sample

    def test_the_problems_and_pointers_of_the_structure_sample_are_the_table_of_8_6(self):
        expected = self.by["layout-structure"].expected
        found = [f for run in self.plan if run["sample"] == "layout-structure" for f in run["findings"]]
        self.assertEqual([f["code"] for f in found], expected["codes"])
        self.assertEqual([f["params"].get("layoutProblem") for f in found], expected["problems"])
        self.assertEqual([f["params"].get("layoutPointer") for f in found], expected["pointers"])
        self.assertEqual([f["path"] for f in found], sorted(f["path"] for f in found))  # the ordinal order of the paths
        self.assertEqual(expected["lines"], [1, None, None, None])
        self.assertEqual([i for i, p in enumerate(expected["problems"]) if p == "syntax"], [i for i, n in enumerate(expected["lines"]) if n is not None])

    def test_a_plan_run_names_a_sample_and_a_form_it_has_and_shows_the_codes_the_sample_is_meant_to_give(self):
        for run in self.plan:
            sample = self.by[run["sample"]]
            self.assertTrue(sample.folder if run["kind"] == "folder" else sample.zip, run)
            self.assertFalse(sample.hostile)
            self.assertEqual(run["modules"], ["layout_stress"])
            self.assertEqual([f["code"] for f in run["findings"]], sample.expected["codes"], run)
            self.assertEqual(run["ls"] is None, run["sample"] == "layout-not-candidates")  # a skipped module has no result

    def test_the_folder_and_the_zip_of_a_sample_show_the_same_findings(self):
        seen = {}
        for run in self.plan:
            seen.setdefault(run["sample"], set()).add(json.dumps(run["findings"], sort_keys=True))
        self.assertTrue(all(len(v) == 1 for v in seen.values()), seen)
        self.assertEqual(set(seen), {n for n in LS_NAMES if not n.startswith("hostile-")})
        for run in self.plan:  # and the same result document
            twin = next(r for r in self.plan if r["sample"] == run["sample"])
            self.assertEqual(json.dumps(run["ls"]).replace("Menu-0.4/", ""), json.dumps(twin["ls"]).replace("Menu-0.4/", ""))

    def test_the_hostile_samples_have_expectations_of_their_own(self):
        for name in LS_NAMES:
            if name.startswith("hostile-"):
                expected = self.by[name].expected
                self.assertEqual(len(expected["codes"]), len(expected["problems"]), name)
                self.assertTrue(all(c == "layout_stress.export_invalid" for c in expected["codes"]), name)

    def test_the_module_rows_of_a_run_are_the_six_the_page_will_show_and_only_the_layout_one_runs(self):
        every = ["audio_cues", "build_integrity", "input_sequence", "layout_stress", "performance_budget", "ui_contrast"]
        for run in self.plan:
            self.assertEqual(sorted(run["moduleStatus"]), every, run)
            self.assertEqual({k: v for k, v in run["moduleStatus"].items() if k != "layout_stress"}, {k: "skipped" for k in every if k != "layout_stress"})
        skipped = next(r for r in self.plan if r["sample"] == "layout-not-candidates")
        self.assertEqual((skipped["findings"], skipped["moduleStatus"]["layout_stress"]), ([], "skipped"))

    def test_the_many_sample_reports_five_exports_and_a_limit_of_four(self):
        found = next(r for r in self.plan if r["sample"] == "layout-many")["findings"]
        self.assertEqual([(f["code"], f["severity"], f["path"], f["params"]) for f in found],
                         [("layout_stress.exports_not_analyzed", "medium", None, {"exportsTotal": 5, "maxExports": 4})])
        self.assertEqual(len(self.by["layout-many"].tree), 5)

    def test_the_switch_is_on_so_the_ui_plan_the_smoke_and_the_scenario_ask_for_these_runs(self):
        self.assertIs(samples.LS_WIRED, True)
        plan = samples.e2e_plan()
        added = [r for r in plan if r["sample"].startswith("layout-")]
        self.assertEqual(len(added), len(self.plan))
        self.assertTrue(all("layout_stress" in r["moduleStatus"] for r in plan))

    def test_the_plan_ends_with_the_layout_runs_and_every_older_run_has_a_skipped_module_row(self):
        plan = [r for r in samples.e2e_plan() if not r["sample"].startswith("session-")]  # the session runs of X18 come after these
        added = [r for r in plan if r["sample"].startswith("layout-")]
        self.assertEqual(plan[len(plan) - len(added):], added)
        for run in plan[:len(plan) - len(added)]:
            self.assertEqual(run["moduleStatus"]["layout_stress"], "skipped", run)
        self.assertTrue(all(r["bi"] is None and r["is"] is None and r["pb"] is None and r["ac"] is None and r["uc"] is None for r in added))
        with mock.patch.object(samples, "LS_WIRED", False), mock.patch.object(samples, "SS_WIRED", False):
            off = samples.e2e_plan()
        self.assertEqual([r for r in off if r["sample"].startswith("layout-")], [])
        self.assertEqual(len(off), len(plan) - len(added))


# ---- the result documents, worked again ---------------------------------------------------------------------------------------------
# A judge written from sections 3 and 4 of the document, on the generated bytes. It knows nothing of the plan or of the findings the samples carry.

RULE_BITS = {"offscreen": 1, "outsideViewport": 2, "outsideSafeArea": 4, "clipped": 8, "overlap": 16, "covered": 32, "tooSmall": 64, "textOverflow": 128}


def rect(e):
    return (e["x"], e["y"], e["x"] + e["w"], e["y"] + e["h"])


def judged_kind(e):
    return e["kind"] in ("button", "text", "image") or (e["kind"] == "container" and e["interactive"])


def ancestors(lay, e):
    by = {x["id"]: x for x in lay["elements"]}
    chain, parent = [], e.get("parent")
    while parent:
        chain.append(by[parent])
        parent = by[parent].get("parent")
    return chain


def judge(lay, minimum=24):
    """(issueBits per element id, findings per rule) of one layout, by 3 and 4: positions, clips, safe area, targets, text, pairs."""
    width, height = lay["viewport"]["width"], lay["viewport"]["height"]
    view = (0, 0, width, height)
    safe = lay.get("safeArea")
    bits = {}
    rules = dict.fromkeys(RULE_BITS, 0)
    candidates = []
    for e in lay["elements"]:
        if not judged_kind(e):
            continue
        chain = ancestors(lay, e)
        clip = None
        for a in chain:
            if "clip" in a:
                c = (a["clip"]["x"], a["clip"]["y"], a["clip"]["x"] + a["clip"]["w"], a["clip"]["y"] + a["clip"]["h"])
                clip = c if clip is None else meet(clip, c)
                if clip is None:
                    clip = (0, 0, 0, 0)
        scrolled = any(a.get("scrolls") for a in chain)
        b = rect(e)
        whole = e["w"] * e["h"]
        mask = 0
        if not scrolled:
            inside = area(meet(b, view))
            if inside == 0:
                mask |= 1
            elif inside < whole:
                mask |= 2
            elif safe and area(meet(b, (safe["x"], safe["y"], safe["x"] + safe["w"], safe["y"] + safe["h"]))) < whole:
                mask |= 4
            if clip is not None and area(meet(b, clip)) < whole:
                mask |= 8
        if e["interactive"] and min(e["w"], e["h"]) < minimum:
            mask |= 64
        if e.get("textOverflow") is True:
            mask |= 128
        bits[e["id"]] = mask
        if e["interactive"]:
            vis = meet(b, view)
            vis = vis if vis is None or clip is None else meet(vis, clip)
            if vis is not None:
                candidates.append((e, vis, {a["id"] for a in chain}))
    for i, (a, va, up_a) in enumerate(candidates):
        for b, vb, up_b in candidates[i + 1:]:
            if a["id"] in up_b or b["id"] in up_a:
                continue
            shared = area(meet(va, vb))
            smaller = min(area(va), area(vb))
            if shared == 0 or 10 * shared < smaller:
                continue
            lower, lower_vis = (a, va) if (a.get("z", 0), 0) <= (b.get("z", 0), 1) else (b, vb)
            if shared == area(lower_vis):
                bits[a["id"]] |= 32
                bits[b["id"]] |= 32
                rules["covered"] += 1
            else:
                bits[a["id"]] |= 16
                bits[b["id"]] |= 16
                rules["overlap"] += 1
    for mask in bits.values():
        for rule, bit in RULE_BITS.items():
            if rule not in ("overlap", "covered") and mask & bit:
                rules[rule] += 1
    return bits, rules


def work_out(export, path):
    """The entry of `exports` of the result document (5.2) for one valid export document, from the judge."""
    lays = export["layouts"]
    every = [e for lay in lays for e in lay["elements"]]
    described, failing_total, rules = [], 0, dict.fromkeys(RULE_BITS, 0)
    for lay in lays:
        bits, found = judge(lay)
        failing = [e for e in lay["elements"] if bits.get(e["id"])]
        items = [{"id": e["id"], "kind": e["kind"], "interactive": e["interactive"], "x": e["x"], "y": e["y"], "w": e["w"], "h": e["h"],
                  "issueBits": bits[e["id"]]} for e in failing]
        described.append({"screenId": lay["screen"], "width": lay["viewport"]["width"], "height": lay["viewport"]["height"],
                          "safeArea": lay.get("safeArea"), "judged": sum(judged_kind(e) for e in lay["elements"]), "failing": len(failing),
                          "items": items[:4], "itemsOmitted": max(0, len(items) - 4)})
        failing_total += len(failing)
        rules = {k: rules[k] + found[k] for k in rules}
    ordered = [d for d in described if d["failing"]] + [d for d in described if not d["failing"]]
    name = (export.get("export") or {}).get("name")
    return {"path": path, "state": "ok", "export": {"name": name, "engine": None, "build": None},
            "layoutsTotal": len(lays), "elementsTotal": len(every), "judgedElements": sum(judged_kind(e) for e in every),
            "interactiveElements": sum(e["interactive"] for e in every), "decorElements": sum(e["kind"] == "decor" for e in every),
            "failingElements": failing_total, "byRule": rules, "layouts": ordered[:8], "layoutsOmitted": max(0, len(ordered) - 8)}


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


class TheResultDocumentsAreWorkedAgain(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.by = {s.name: s for s in samples.build_samples()}
        cls.plan = {(r["sample"], r["kind"]): r for r in samples.ls_plan()}

    def document(self, name, kind="folder"):
        return self.plan[(name, kind)]["ls"]

    def test_the_complete_document_is_what_the_judge_finds_in_the_generated_bytes(self):
        entry = work_out(json.loads(self.by["layout-complete"].tree[samples.LS_FILE]), samples.LS_FILE)
        self.assertEqual(self.document("layout-complete")["exports"], [entry])
        self.assertEqual((entry["failingElements"], entry["byRule"], [lay["items"] for lay in entry["layouts"]]), (0, dict.fromkeys(RULE_BITS, 0), [[], [], []]))

    def test_the_broken_document_is_what_the_judge_finds_in_the_generated_bytes(self):
        entry = work_out(json.loads(self.by["layout-broken"].tree[samples.LS_FILE]), samples.LS_FILE)
        self.assertEqual(self.document("layout-broken")["exports"], [entry])
        self.assertEqual((entry["failingElements"], entry["layoutsOmitted"]), (11, 0))
        self.assertEqual([(lay["screenId"], lay["width"], lay["failing"]) for lay in entry["layouts"]],
                         [("inventory", 3440, 3), ("hud", 1280, 7), ("inventory", 1280, 1), ("inventory", 1920, 0)])
        hud = entry["layouts"][1]
        self.assertEqual(([i["id"] for i in hud["items"]], [i["issueBits"] for i in hud["items"]], hud["itemsOmitted"]),
                         (["health_text", "heal_button", "buff_button", "shop_button"], [4, 16, 16, 32], 3))
        self.assertEqual([i["issueBits"] for i in entry["layouts"][0]["items"]], [128, 2, 10])  # 10 = outside the viewport (2) and clipped (8)

    def test_the_findings_per_rule_are_the_findings_of_the_samples(self):
        found = {}
        for f in samples.ls_broken_findings():
            found[f["code"]] = found.get(f["code"], 0) + 1
        by_rule = self.document("layout-broken")["exports"][0]["byRule"]
        for rule, code in (("offscreen", "element_offscreen"), ("outsideViewport", "element_outside_viewport"), ("outsideSafeArea", "element_outside_safe_area"),
                           ("clipped", "element_clipped"), ("overlap", "interactive_overlap"), ("covered", "interactive_covered"),
                           ("tooSmall", "target_too_small"), ("textOverflow", "text_overflow")):
            self.assertEqual(by_rule[rule], found["layout_stress." + code], rule)

    def test_the_documents_are_the_canonical_json_printed_in_8_3_and_8_4(self):
        for name, heading, end, size in (("layout-complete", "### 8.3", "At level `AAA`", 921), ("layout-broken", "### 8.4", "(1731 bytes", 1850)):
            block = section(heading, end).split("```json\n")[-1].split("\n```", 1)[0]
            document = self.document(name)
            self.assertEqual(canonical(document), block, name)
            self.assertEqual(len(canonical(document).encode()), size, name)
        wrapped = self.document("layout-wrapped", "zip")
        self.assertEqual(wrapped["exports"][0]["path"], "Menu-0.4/layouts.layout-stress.json")
        self.assertEqual({**wrapped["exports"][0], "path": samples.LS_FILE}, self.document("layout-broken")["exports"][0])

    def test_the_documents_stay_under_the_limits_of_the_sink(self):
        for run in samples.ls_plan():
            if run["ls"] is not None:
                self.assertLess(len(canonical(run["ls"]).encode()), 64 * 1024, run["sample"])

    def test_the_failing_document_is_what_the_judge_finds_and_has_the_numbers_of_8_6(self):
        export = json.loads(self.by["layout-failing-5000"].tree[samples.LS_FAILING_FILE])
        self.assertEqual((len(export["layouts"]), {len(lay["elements"]) for lay in export["layouts"]}), (20, {250}))
        every = [e for lay in export["layouts"] for e in lay["elements"]]
        self.assertEqual((len(every), all(e["interactive"] and (e["w"], e["h"]) == (16, 16) for e in every)), (5000, True))
        entry = work_out(export, samples.LS_FAILING_FILE)
        self.assertEqual(self.document("layout-failing-5000")["exports"], [entry])
        self.assertEqual((entry["failingElements"], entry["byRule"]["tooSmall"], len(entry["layouts"]), entry["layoutsOmitted"]), (5000, 5000, 8, 12))
        self.assertEqual({(len(lay["items"]), lay["itemsOmitted"], lay["failing"]) for lay in entry["layouts"]}, {(4, 246, 250)})
        self.assertEqual(sum(v for k, v in entry["byRule"].items() if k != "tooSmall"), 0)  # a grid with gaps: no pair overlaps, nothing is outside
        self.assertEqual(2 * 16 >= 24, True)  # medium, not high

    def test_the_failing_findings_are_the_first_200_of_the_document_and_the_marker(self):
        export = json.loads(self.by["layout-failing-5000"].tree[samples.LS_FAILING_FILE])
        first = [(lay["screen"], e["id"]) for lay in export["layouts"] for e in lay["elements"]][:200]
        found = samples.ls_failing_findings()
        self.assertEqual([(f["params"]["screenId"], f["params"]["elementId"]) for f in found[:200]], first)
        self.assertEqual({f["severity"] for f in found}, {"medium"})
        self.assertEqual(found[200], {"code": "layout_stress.findings_truncated", "severity": "medium", "path": samples.LS_FAILING_FILE,
                                      "params": {"maxFindings": 200, "findingsTotal": 5000}})
        self.assertEqual(len(found), 201)
        self.assertEqual(self.by["layout-failing-5000"].expected["codes"], [f["code"] for f in found])
        self.assertEqual(len(self.by["layout-failing-5000"].tree[samples.LS_FAILING_FILE]) < 8 * 1024 * 1024, True)

    def test_the_failing_grid_has_no_two_boxes_that_share_a_pixel(self):
        lay = json.loads(self.by["layout-failing-5000"].tree[samples.LS_FAILING_FILE])["layouts"][0]
        boxes = [rect(e) for e in lay["elements"]]
        self.assertTrue(all(area(meet(a, b)) == 0 for i, a in enumerate(boxes) for b in boxes[i + 1:]))
        self.assertTrue(all(b[2] <= 1280 and b[3] <= 720 for b in boxes))

    def test_the_structure_and_many_documents(self):
        structure = self.document("layout-structure")
        self.assertEqual((structure["exportsTotal"], structure["exportsAnalyzed"]), (4, 4))
        by_path = {e["path"]: e for e in structure["exports"]}
        self.assertEqual(list(by_path), sorted(by_path))
        for name in ("cut", "version2", "wrongtype"):
            entry = by_path[f"{name}.layout-stress.json"]
            self.assertEqual((entry["state"], entry["export"], entry["layouts"], entry["layoutsTotal"], entry["failingElements"]), ("invalid", None, [], 0, 0))
            self.assertEqual(entry["byRule"], dict.fromkeys(RULE_BITS, 0))
        empty = by_path["empty.layout-stress.json"]
        self.assertEqual((empty["state"], empty["layoutsTotal"], empty["elementsTotal"], empty["judgedElements"], empty["layouts"]), ("empty", 1, 0, 0, []))
        many = self.document("layout-many")
        self.assertEqual((many["exportsTotal"], many["exportsAnalyzed"], [e["path"] for e in many["exports"]]),
                         (5, 4, [f"export-{n}.layout-stress.json" for n in range(1, 5)]))
        one = work_out(json.loads(samples.LS_PASSING), "export-1.layout-stress.json")
        self.assertEqual(many["exports"][0], one)
        self.assertEqual((one["judgedElements"], one["failingElements"], one["layouts"][0]["items"]), (1, 0, []))

    def test_the_thresholds_are_the_level_aa_of_3_3_and_the_overlap_constant_of_4_8(self):
        for run in samples.ls_plan():
            if run["ls"] is not None:
                self.assertEqual(run["ls"]["thresholds"], {"level": "AA", "minTargetPx": 24, "overlapMinPercent": 10})
        self.assertIn("| `AA` (default) | 24 |", DOC)
        self.assertIn("| Overlap | at least 10 percent of the smaller visible region (`overlapMinPercent` 10) |", DOC)

    def test_the_bits_and_the_order_of_the_rules_are_the_table_of_5_2(self):
        self.assertIn("the sum of **1** `offscreen`, **2** `outsideViewport`, **4** `outsideSafeArea`, **8** `clipped`, **16** `overlap`, **32** `covered`, "
                      "**64** `tooSmall`, **128** `textOverflow`", DOC)
        self.assertEqual([(b, r) for b, r, _ in samples.LS_RULE_BITS], [(1, "offscreen"), (2, "outside_viewport"), (4, "outside_safe_area"), (8, "clipped"),
                                                                       (16, "overlap"), (32, "covered"), (64, "too_small"), (128, "text_overflow")])
        self.assertEqual({k: b for b, _, k in samples.LS_RULE_BITS}, RULE_BITS)


if __name__ == "__main__":
    unittest.main()
