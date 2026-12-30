"""Tests of infra/scripts/exporter_fixture.py (task X20): the import of the exporter fixture into the samples volume.

The tar comes from the host and is untrusted: what it may hold, what is refused and that a refusal leaves nothing behind.
The tamper steps of the build manifest are applied to a copy and never to the exported folder. Nothing needs Docker.
"""
import io
import json
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import exporter_fixture as fixture  # noqa: E402
from test_smoke_ex import MINI  # noqa: E402


def make_tar(files, extra=()):
    """A tar stream of {name: bytes}; `extra` are ready TarInfo members (links, devices) with their data."""
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w") as archive:
        for name, data in files.items():
            info = tarfile.TarInfo(name)
            info.size = len(data)
            archive.addfile(info, io.BytesIO(data))
        for info, data in extra:
            archive.addfile(info, io.BytesIO(data) if data is not None else None)
    return io.BytesIO(buffer.getvalue())


def mini_files(expectations=MINI):
    files = {"./expectations.json": json.dumps(expectations).encode()}
    for entry in expectations["modules"].values():
        for name in entry["files"]:
            files[f"./{entry['folder']}/{name}"] = b"{}"
    files["./build_integrity/a.txt"] = b"a\n"
    files["./build_integrity/d/c.txt"] = b"c\n"
    return files


class Import(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.dest = Path(self.tmp.name) / "exporters"

    def test_the_fixture_lands_in_the_destination_and_the_build_is_tampered_on_a_copy(self):
        runs = fixture.import_fixture(make_tar(mini_files()), self.dest)
        self.assertEqual(runs, 8)
        self.assertEqual(json.loads((self.dest / "expectations.json").read_text(encoding="utf-8"))["fixture"], "mini")
        self.assertTrue((self.dest / "build_integrity" / "a.txt").is_file(), "the exported build is untouched")
        copy = self.dest / "build_integrity-tampered"
        self.assertFalse((copy / "a.txt").exists(), "delete")
        self.assertEqual((copy / "d" / "b.txt").read_bytes(), b"x\n", "write")
        self.assertEqual((copy / "d" / "c.txt").read_bytes(), b"c\n")
        self.assertTrue((copy / "shipcheck.manifest.json").is_file(), "the manifest stays as it was written")
        self.assertEqual((self.dest / "build_integrity" / "shipcheck.manifest.json").read_bytes(), (copy / "shipcheck.manifest.json").read_bytes())

    def test_an_old_import_is_replaced_not_merged(self):
        self.dest.mkdir()
        (self.dest / "stale.txt").write_text("old")
        fixture.import_fixture(make_tar(mini_files()), self.dest)
        self.assertFalse((self.dest / "stale.txt").exists())

    def test_files_are_world_readable_and_never_executable(self):
        fixture.import_fixture(make_tar(mini_files()), self.dest)
        for path in self.dest.rglob("*"):
            mode = path.stat().st_mode & 0o777
            if path.is_file():
                self.assertEqual(mode & 0o111, 0, path)
                self.assertTrue(mode & 0o044, path)

    def test_the_plan_is_one_run_per_module_and_two_for_the_build(self):
        plan = fixture.plan_runs(MINI)
        self.assertEqual([r["name"] for r in plan], ["build_integrity/clean", "build_integrity/tampered", "performance_budget", "session_stability",
                                                      "input_sequence", "audio_cues", "ui_contrast", "layout_stress"])
        self.assertEqual(plan[1]["folder"], "build_integrity-tampered")
        self.assertEqual(plan[1]["findings"][0]["code"], "build_integrity.file_missing")
        self.assertEqual(plan[-1]["rules"], {"offscreen": 1, "clipped": 0})
        self.assertIsNone(plan[2]["file"])

    def refused(self, stream, text):
        with self.assertRaises((fixture.Refused, tarfile.TarError)) as caught:
            fixture.import_fixture(stream, self.dest)
        self.assertIn(text, str(caught.exception))
        self.assertFalse(self.dest.exists(), "a refusal leaves nothing behind")

    def test_a_name_that_leaves_the_folder_is_refused(self):
        for name in ("../evil", "./a/../../evil", "/etc/passwd"):
            with self.subTest(name=name):
                files = mini_files()
                files[name] = b"x"
                self.refused(make_tar(files), "relative name" if name.startswith("/") or ".." in name else "leaves")

    def test_a_link_a_device_and_a_fifo_are_refused(self):
        for kind in (tarfile.SYMTYPE, tarfile.LNKTYPE, tarfile.CHRTYPE, tarfile.FIFOTYPE):
            with self.subTest(kind=kind):
                info = tarfile.TarInfo("./build_integrity/link")
                info.type = kind
                info.linkname = "/etc/passwd"
                self.refused(make_tar(mini_files(), extra=[(info, None)]), "not a regular file or a folder")

    def test_too_many_members_and_too_many_bytes_are_refused(self):
        old = fixture.MAX_MEMBERS, fixture.MAX_BYTES
        self.addCleanup(lambda: (setattr(fixture, "MAX_MEMBERS", old[0]), setattr(fixture, "MAX_BYTES", old[1])))
        fixture.MAX_MEMBERS = 3
        self.refused(make_tar(mini_files()), "more than 3 members")
        fixture.MAX_MEMBERS = old[0]
        fixture.MAX_BYTES = 10
        self.refused(make_tar(mini_files()), "more than 10 bytes")

    def test_a_fixture_that_does_not_match_its_expectations_is_refused(self):
        files = mini_files()
        del files["./performance_budget/s.perf-capture.json"]
        files["./performance_budget/other.json"] = b"{}"
        self.refused(make_tar(files), "listed file s.perf-capture.json")
        files = mini_files()
        del files["./expectations.json"]
        self.refused(make_tar(files), "expectations.json")
        bad = json.loads(json.dumps(MINI))
        bad["version"] = 2
        self.refused(make_tar(mini_files(bad)), "is not shipcheck.exporter-fixture-expectations version 1")
        bad = json.loads(json.dumps(MINI))
        bad["modules"]["unknown_module"] = {"folder": "unknown_module", "files": [], "findings": []}
        self.refused(make_tar(mini_files(bad)), "not exactly")
        bad = json.loads(json.dumps(MINI))
        del bad["modules"]["build_integrity"]["tampered"]
        self.refused(make_tar(mini_files(bad)), "build_integrity: no tampered block")

    def test_a_tamper_step_that_escapes_or_misses_the_build_is_refused(self):
        for step, text in (({"op": "delete", "path": "../x"}, "not a relative path"), ({"op": "write", "path": "/x", "text": "y"}, "not a relative path"),
                           ({"op": "delete", "path": "nope.txt"}, "is not a file of the build"), ({"op": "write", "path": "x"}, "has no text"),
                           ({"op": "rename", "path": "x"}, "unknown step"), ({"op": "delete"}, "not a relative path")):
            with self.subTest(step=step):
                bad = json.loads(json.dumps(MINI))
                bad["modules"]["build_integrity"]["tampered"]["steps"] = [step]
                self.refused(make_tar(mini_files(bad)), text)

    def test_the_godot3_destination_is_accepted_and_is_its_own_tree(self):
        # X26: /samples/exporters-godot3 next to /samples/exporters; importing one never touches the other
        other = Path(self.tmp.name) / "exporters-godot3"
        fixture.import_fixture(make_tar(mini_files()), self.dest)
        marker = self.dest / "marker.txt"
        marker.write_text("kept")
        self.assertEqual(fixture.import_fixture(make_tar(mini_files()), other), 8)
        self.assertTrue(marker.is_file())
        self.assertTrue((other / "build_integrity-tampered").is_dir())

    def test_the_unreal_destination_is_accepted_and_is_its_own_tree(self):
        # X27: /samples/exporters-unreal next to the other two; importing it never touches them
        other = Path(self.tmp.name) / "exporters-unreal"
        godot3 = Path(self.tmp.name) / "exporters-godot3"
        fixture.import_fixture(make_tar(mini_files()), self.dest)
        fixture.import_fixture(make_tar(mini_files()), godot3)
        marker = self.dest / "marker.txt"
        marker.write_text("kept")
        (godot3 / "marker.txt").write_text("kept")
        self.assertEqual(fixture.import_fixture(make_tar(mini_files()), other), 8)
        self.assertTrue(marker.is_file() and (godot3 / "marker.txt").is_file())
        self.assertTrue((other / "build_integrity-tampered").is_dir())

    def test_the_renpy_destination_is_accepted_and_is_its_own_tree(self):
        # X28: /samples/exporters-renpy next to the other three; importing it never touches them
        other = Path(self.tmp.name) / "exporters-renpy"
        unreal = Path(self.tmp.name) / "exporters-unreal"
        fixture.import_fixture(make_tar(mini_files()), unreal)
        (unreal / "marker.txt").write_text("kept")
        self.assertEqual(fixture.import_fixture(make_tar(mini_files(self.fed_five())), other), 6)
        self.assertTrue((unreal / "marker.txt").is_file())
        self.assertTrue((other / "build_integrity-tampered").is_dir())

    def fed_five(self, not_fed=None):
        """The Ren'Py shape (X28): five fed modules, performance_budget and input_sequence named in `notFed`, 6 runs."""
        data = json.loads(json.dumps(MINI))
        for left in ("performance_budget", "input_sequence"):
            data["modules"].pop(left)
        data["notFed"] = {"performance_budget": "no frame cost", "input_sequence": "no gamepad"} if not_fed is None else not_fed
        return data

    def test_a_fixture_that_names_the_modules_it_does_not_feed_is_accepted_with_six_runs(self):
        data = self.fed_five()
        runs = fixture.import_fixture(make_tar(mini_files(data)), Path(self.tmp.name) / "exporters-renpy")
        self.assertEqual(runs, 6)
        self.assertEqual(fixture.expected_runs(data), 6)
        self.assertEqual(len(fixture.plan_runs(data)), 6)

    def test_not_fed_must_complete_the_seven_exactly_with_no_overlap_and_a_reason(self):
        cases = {
            "a module missing from both": self.fed_five({"performance_budget": "no frame cost"}),
            "a module in both": dict(self.fed_five(), notFed={"performance_budget": "x", "input_sequence": "y", "audio_cues": "z"}),
            "an unknown module": self.fed_five({"performance_budget": "x", "input_sequence": "y", "nothing": "z"}),
            "the build manifest": self.fed_five({"performance_budget": "x", "input_sequence": "y", "build_integrity": "z"}),
            "an empty reason": self.fed_five({"performance_budget": "", "input_sequence": "y"}),
            "a reason that is not text": self.fed_five({"performance_budget": 5, "input_sequence": "y"}),
            "not an object": self.fed_five(["performance_budget", "input_sequence"]),
        }
        for name, data in cases.items():
            with self.subTest(name):
                with self.assertRaises(fixture.Refused):
                    fixture.validate_expectations(json.loads(json.dumps(data)), "exporters-renpy")
        # without notFed the seven are still required, as before
        data = self.fed_five()
        del data["notFed"]
        with self.assertRaises(fixture.Refused):
            fixture.validate_expectations(data, "exporters-renpy")

    def test_the_coverage_policy_is_the_trees_not_the_fixtures(self):
        # X28 review: a fixture cannot shrink its own coverage. Godot 4, Godot 3 and Unreal feed all seven (no notFed at all);
        # Ren'Py leaves out exactly performance_budget and input_sequence (EX-43), whatever reason a fixture gives.
        self.assertEqual(fixture.ALLOWED_NOT_FED, {"exporters": (), "exporters-godot3": (), "exporters-unreal": (),
                                                   "exporters-renpy": ("input_sequence", "performance_budget"),
                                                   "exporters-monogame": ("layout_stress", "ui_contrast"),
                                                   "exporters-fna": ("layout_stress", "ui_contrast")})
        for tree in ("exporters", "exporters-godot3", "exporters-unreal"):
            with self.subTest(tree=tree):
                with self.assertRaises(fixture.Refused) as caught:  # a five-module fixture dressed with notFed
                    fixture.import_fixture(make_tar(mini_files(self.fed_five())), Path(self.tmp.name) / tree)
                self.assertIn("may leave out exactly []", str(caught.exception))
                self.assertFalse((Path(self.tmp.name) / tree).exists(), "nothing is left behind")
                data = json.loads(json.dumps(MINI))  # seven modules with an empty notFed is the same as none
                data["notFed"] = {}
                fixture.validate_expectations(data, tree)
                data["notFed"] = {"audio_cues": "not wanted"}
                data["modules"].pop("audio_cues")
                with self.assertRaises(fixture.Refused):
                    fixture.validate_expectations(data, tree)
        renpy = "exporters-renpy"
        fixture.validate_expectations(self.fed_five(), renpy)  # the one accepted shape
        omits_other = self.fed_five()  # a different module left out
        omits_other["modules"]["performance_budget"] = json.loads(json.dumps(MINI["modules"]["performance_budget"]))
        omits_other["modules"].pop("audio_cues")
        omits_other["notFed"] = {"audio_cues": "x", "input_sequence": "y"}
        fewer = self.fed_five({"performance_budget": "x"})  # a different number
        fewer["modules"]["input_sequence"] = json.loads(json.dumps(MINI["modules"]["input_sequence"]))
        more = self.fed_five()
        more["modules"].pop("audio_cues")
        more["notFed"]["audio_cues"] = "z"
        for name, data in {"another module": omits_other, "fewer": fewer, "more": more}.items():
            with self.subTest(name):
                with self.assertRaises(fixture.Refused) as caught:
                    fixture.validate_expectations(json.loads(json.dumps(data)), renpy)
                self.assertIn("may leave out exactly ['input_sequence', 'performance_budget']", str(caught.exception))
        with self.assertRaises(fixture.Refused):  # and no seven-module fixture in the Ren'Py folder
            fixture.import_fixture(make_tar(mini_files()), Path(self.tmp.name) / renpy)
        with self.assertRaises(fixture.Refused):  # a name that is no tree
            fixture.validate_expectations(self.fed_five(), "exporters-other")

    def test_the_monogame_tree_leaves_out_exactly_the_two_ui_formats_and_has_six_runs(self):
        # X29: /samples/exporters-monogame; five fed modules until the marks API of E53
        data = json.loads(json.dumps(MINI))
        for left in ("ui_contrast", "layout_stress"):
            data["modules"].pop(left)
        data["notFed"] = {"ui_contrast": "no marks API yet (E53)", "layout_stress": "no marks API yet (E53)"}
        self.assertEqual(fixture.import_fixture(make_tar(mini_files(data)), Path(self.tmp.name) / "exporters-monogame"), 6)
        for name, other, tree in (("all seven", MINI, "exporters-monogame"), ("Ren'Py's two", self.fed_five(), "exporters-monogame"),
                                  ("MonoGame's two in Ren'Py's folder", data, "exporters-renpy")):
            with self.subTest(name):
                with self.assertRaises(fixture.Refused):
                    fixture.validate_expectations(json.loads(json.dumps(other)), tree)

    def test_the_fna_tree_has_the_coverage_policy_of_monogame(self):
        # X30: /samples/exporters-fna; the same five modules, and no seven-module fixture
        data = json.loads(json.dumps(MINI))
        for left in ("ui_contrast", "layout_stress"):
            data["modules"].pop(left)
        data["notFed"] = {"ui_contrast": "no marks API yet (E53)", "layout_stress": "no marks API yet (E53)"}
        self.assertEqual(fixture.import_fixture(make_tar(mini_files(data)), Path(self.tmp.name) / "exporters-fna"), 6)
        with self.assertRaises(fixture.Refused):
            fixture.validate_expectations(json.loads(json.dumps(MINI)), "exporters-fna")

    def test_the_destination_must_be_a_folder_named_exporters_and_never_the_root(self):
        for dest in (Path(self.tmp.name) / "other", Path(Path(self.tmp.name).anchor) / "exporters", Path(self.tmp.name) / "exporters-godot4",
                     *(Path(self.tmp.name) / name for name in ("exporters-unrealx", "Exporters-Unreal", "exporters-unreal.", "exporters-godot3x", "exporters-renpyx", "Exporters-Renpy", "exporters-renpy.", "exporters-monogamex", "Exporters-Monogame", "exporters-fnax", "Exporters-Fna"))):
            with self.subTest(dest=str(dest)):
                with self.assertRaises(fixture.Refused):
                    fixture.import_fixture(make_tar(mini_files()), dest)

    def mutated(self, change):
        bad = json.loads(json.dumps(MINI))
        change(bad["modules"])
        files = mini_files()  # the tar is the honest fixture; only the expectations lie
        files["./expectations.json"] = json.dumps(bad).encode()
        return make_tar(files)

    def test_a_folder_name_that_is_not_a_single_relative_name_is_refused_before_anything_is_copied(self):
        for folder in ("../x", "/abs", "a/b", "a\\b", "..", ".", "", None, 5, "expectations.json", "x\x00y"):
            with self.subTest(folder=folder):
                self.refused(self.mutated(lambda m: m["performance_budget"].__setitem__("folder", folder)), "single relative name")

    def test_two_modules_may_not_share_a_folder_or_take_the_name_of_the_tampered_copy(self):
        self.refused(self.mutated(lambda m: m["audio_cues"].__setitem__("folder", "performance_budget")), "used twice")
        self.refused(self.mutated(lambda m: m["audio_cues"].__setitem__("folder", "build_integrity-tampered")), "tampered copy")

    def test_a_file_name_that_is_not_a_single_relative_name_or_no_files_at_all_is_refused(self):
        for files in (["../x"], ["/etc/passwd"], ["a/b.json"], [5], []):
            with self.subTest(files=files):
                self.refused(self.mutated(lambda m: m["audio_cues"].__setitem__("files", files)), "")

    def test_the_modules_must_be_exactly_the_seven_and_the_plan_eight_runs(self):
        self.refused(self.mutated(lambda m: m.pop("layout_stress")), "not exactly")
        self.refused(self.mutated(lambda m: m.clear()), "not exactly")
        self.refused(self.mutated(lambda m: m.__setitem__("extra", dict(m["audio_cues"], folder="extra"))), "not exactly")
        self.assertEqual(len(fixture.plan_runs(MINI)), fixture.RUNS)
        self.assertEqual(sorted(MINI["modules"]), sorted(fixture.MODULES))

    def test_expectations_that_would_compare_nothing_are_refused(self):
        for module, key in (("performance_budget", "result"), ("session_stability", "result"), ("input_sequence", "result"), ("audio_cues", "result"),
                            ("ui_contrast", "file"), ("layout_stress", "file"), ("layout_stress", "rules")):
            with self.subTest(module=module, key=key):
                self.refused(self.mutated(lambda m: m[module].pop(key)), f"{module}: no {key}")
        self.refused(self.mutated(lambda m: m["build_integrity"]["clean"].pop("result")), "build_integrity.clean: no result")

    def test_a_finding_without_code_severity_or_path_is_refused_at_import(self):
        for member in ("code", "severity", "path"):
            with self.subTest(member=member):
                self.refused(self.mutated(lambda m: m["audio_cues"]["findings"][0].pop(member)), "finding 0 needs")
        self.refused(self.mutated(lambda m: m["audio_cues"]["findings"].append("x")), "finding 1 needs")
        self.refused(self.mutated(lambda m: m["audio_cues"].__setitem__("findings", None)), "findings is not a list")

    def test_a_tar_cut_off_by_a_failed_host_tar_is_refused(self):
        stream = make_tar(mini_files())
        data = stream.getvalue().rstrip(b"\0") + b"TAR-FAILED"
        self.refused(io.BytesIO(data), "")
        self.refused(io.BytesIO(data[:1000] + b"TAR-FAILED"), "")


class Main(unittest.TestCase):
    def test_exit_codes_and_messages(self):
        with tempfile.TemporaryDirectory() as folder:
            dest = str(Path(folder) / "exporters")
            out, err = io.StringIO(), io.StringIO()
            self.assertEqual(fixture.main(["import", dest], make_tar(mini_files()), out, err), 0, err.getvalue())
            self.assertIn("8 runs planned", out.getvalue())
            out, err = io.StringIO(), io.StringIO()
            self.assertEqual(fixture.main(["import", dest], io.BytesIO(b"not a tar"), out, err), 1)
            self.assertIn("exporter_fixture:", err.getvalue())
            self.assertFalse(Path(dest).exists())
            self.assertEqual(fixture.main(["import"], io.BytesIO(), io.StringIO(), err), 2)
            self.assertEqual(fixture.main(["export", dest], io.BytesIO(), io.StringIO(), err), 2)


if __name__ == "__main__":
    unittest.main()
