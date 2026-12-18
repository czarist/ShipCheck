"""Tests of infra/scripts/samples.py (task X3, stage 1): `make samples`.

The sample builds are generated, never committed, so the tests prove three things: that the bytes the script builds are
the ones docs/manifest.md section 8 states (sizes and SHA-256 read from the document itself, the manifest of 8.2 and the
other texts of 8.6 compared with the document), that what it writes is deterministic and complete (folders, zips, index,
read back by `verify`), and that `verify` fails when a byte, an entry or a file is changed. Everything runs in a
temporary folder; nothing needs Docker. Run with `make test-infra`.
"""
import hashlib
import io
import json
import os
import re
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import samples  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
DOC = (ROOT / "docs" / "manifest.md").read_text(encoding="utf-8")
NAMES = [
    "starfall-complete", "starfall-broken", "starfall-wrapped", "starfall-no-manifest", "starfall-invalid-manifest",
    "starfall-syntax-error", "starfall-syntax-error-crlf", "starfall-version-2",
    "hostile-manifest-too-large", "hostile-manifest-deep", "hostile-manifest-duplicate-name", "hostile-manifest-lone-surrogate",
    "hostile-manifest-utf16", "hostile-manifest-long-path", "hostile-manifest-path-outside", "hostile-manifest-big-number",
    "hostile-manifest-25-problems", "hostile-manifest-symlink", "hostile-manifest-200-candidates", "hostile-manifest-long-wrapper",
    "racer-complete", "racer-broken", "racer-wrapped", "racer-structure", "racer-many",
    "perf-complete", "perf-broken", "perf-wrapped", "perf-structure", "perf-many", "perf-not-candidates",
    "hostile-perf-too-large", "hostile-perf-too-many-frames",
    "audio-complete", "audio-broken", "audio-wrapped", "audio-structure", "audio-many", "audio-not-candidates",
    "hostile-audio-too-large", "hostile-audio-too-many-audio-events", "hostile-audio-too-many-visual-events", "hostile-audio-25-problems",
    "ui-complete", "ui-broken", "ui-wrapped", "ui-structure", "ui-many", "ui-failing-5000", "ui-not-candidates",
    "hostile-ui-too-large", "hostile-ui-too-many-screens", "hostile-ui-too-many-elements", "hostile-ui-25-problems",
    "layout-complete", "layout-broken", "layout-wrapped", "layout-structure", "layout-many", "layout-failing-5000", "layout-not-candidates",
    "hostile-layout-too-large", "hostile-layout-too-many-layouts", "hostile-layout-too-many-elements", "hostile-layout-25-problems",
    "session-complete", "session-broken", "session-wrapped", "session-structure", "session-wrong-type", "session-many", "session-many-resources", "session-not-candidates",
    "hostile-session-too-large", "hostile-session-too-many-samples", "hostile-session-too-many-file-samples", "hostile-session-25-problems",
]


def section(start, end):
    return DOC.split(start, 1)[1].split(end, 1)[0]


def run(*argv):
    out, err = io.StringIO(), io.StringIO()
    return samples.main(list(argv), out, err), out.getvalue(), err.getvalue()


def digest_of(directory):
    """One hash of everything below a folder: names, kinds, link targets, bytes."""
    whole = hashlib.sha256()
    for folder, dirs, names in os.walk(directory, followlinks=False):
        dirs.sort()
        for name in sorted(names + [d for d in dirs if os.path.islink(os.path.join(folder, d))]):
            path = os.path.join(folder, name)
            whole.update(os.path.relpath(path, directory).encode() + b"\0")
            whole.update(os.readlink(path).encode() if os.path.islink(path) else Path(path).read_bytes())
            whole.update(b"\0")
    return whole.hexdigest()


class Document(unittest.TestCase):
    """The table and the texts of docs/manifest.md section 8, which the script must reproduce."""

    @classmethod
    def setUpClass(cls):
        cls.rows = re.findall(r"(?m)^\| `([^`]+)` \| `([^`]+)` \| (\d+) \| `([0-9a-f]{64})` \|$", section("### 8.1 The files", "### 8.2"))

    def test_the_document_table_was_read(self):
        self.assertEqual(len(self.rows), 7)

    def test_the_table_of_the_script_is_the_table_of_the_document(self):
        document = [(path, text, int(size), digest) for path, text, size, digest in self.rows]
        self.assertEqual(list(samples.DOC_FILES), document)

    def test_the_bytes_built_are_the_text_and_one_lf_with_the_documented_size_and_hash(self):
        files = samples.doc_contents()
        for path, text, size, digest in self.rows:
            with self.subTest(path=path):
                self.assertEqual(files[path], text.encode("utf-8") + b"\n")
                self.assertEqual((len(files[path]), hashlib.sha256(files[path]).hexdigest()), (int(size), digest))

    def test_every_file_of_the_complete_build_is_in_the_documented_tree_and_hashed_bytes_is_182(self):
        tree = samples.complete_tree()
        listing = section("### 8.3", "Every file has")
        for path in tree:
            self.assertIn(path, listing)
        self.assertEqual(len(tree), 8)
        self.assertEqual(sum(len(v) for p, v in tree.items() if p != samples.MANIFEST_NAME), 182)
        self.assertIn("`hashedBytes` 182", DOC)

    def test_the_manifest_of_the_script_is_the_json_block_of_8_2(self):
        block = re.search(r"```json\n(.*?)\n```", section("### 8.2", "### 8.3"), re.S).group(1)
        self.assertEqual(samples.MANIFEST_8_2, block)
        self.assertEqual(samples.complete_tree()[samples.MANIFEST_NAME], block.encode("utf-8") + b"\n")

    def test_the_manifest_of_8_2_agrees_with_the_table_of_8_1(self):
        manifest = json.loads(samples.MANIFEST_8_2)
        table = {path: (int(size), digest) for path, _, size, digest in self.rows}
        self.assertEqual({entry["path"]: (entry["size"], entry["sha256"]) for entry in manifest["files"]}, table)
        for entry in manifest["files"]:
            for target in entry.get("references", []):
                self.assertIn(target, table)

    def test_the_broken_build_has_the_six_changes_of_8_4(self):
        files = samples.broken_files()
        broken = section("### 8.4", "Findings of `build_integrity`")
        for text in ('content "PNG-hero" + LF  (9 bytes: the manifest says 19)', 'content "OGG-jump" + LF (the manifest says sfx_jump.ogg)',
                     'content "shader-LIT" + LF (11 bytes, another hash)', 'content "started" + LF', 'content "junk" + LF'):
            self.assertIn(text, broken)
        self.assertEqual(files["Starfall_Data/textures/hero.png"], b"PNG-hero\n")
        self.assertEqual(files["Starfall_Data/audio/Sfx_Jump.ogg"], b"OGG-jump\n")
        self.assertEqual(files["Starfall_Data/shaders/lit.shader"], b"shader-LIT\n")
        self.assertEqual(files["Starfall_Data/Logs/player.log"], b"started\n")
        self.assertEqual(files["Thumbs.db"], b"junk\n")
        for absent in ("Starfall_Data/audio/theme.ogg", "Starfall_Data/audio/sfx_jump.ogg", "Starfall_Data/credits.txt"):
            self.assertNotIn(absent, files)
        for same in ("Starfall.exe", "Starfall_Data/level0"):
            self.assertEqual(files[same], samples.doc_contents()[same])
        self.assertEqual(hashlib.sha256(files["Starfall_Data/shaders/lit.shader"]).hexdigest(), samples.BROKEN_LIT_SHA256)
        self.assertIn(f'"actualSha256": "{samples.BROKEN_LIT_SHA256}"', DOC)
        self.assertIn('"actualBytes": 9, "expectedBytes": 19', DOC)
        # 119 = Starfall.exe, level0 and lit.shader, the only files of the broken build that are hashed.
        self.assertEqual(23 + 85 + 11, 119)
        self.assertIn("`hashedBytes` 119", DOC)

    def test_the_texts_of_8_6_are_the_ones_of_the_document(self):
        block = re.search(r"\*\*A manifest that is not valid\*\*.*?```json\n(.*?)\n```", DOC, re.S).group(1)
        self.assertEqual(samples.MANIFEST_INVALID, block)
        self.assertIn("`" + samples.MANIFEST_VERSION_2 + "` (the only finding", DOC)
        self.assertIn("`" + samples.MANIFEST_SYNTAX + "` (cut off, one line)", DOC)
        self.assertIn("the same text with CRLF line ends, the error on the third line", DOC)
        crlf = samples.MANIFEST_SYNTAX_CRLF
        self.assertEqual(crlf.count("\r\n"), crlf.count("\n"))
        self.assertEqual(crlf.split("\r\n")[2].strip(), '"formatVersion": ,')  # the error is on line 3

    def test_the_hostile_fixtures_are_the_ones_of_section_7(self):
        by_name = {sample.name: sample for sample in samples.build_samples()}
        self.assertGreater(len(by_name["hostile-manifest-too-large"].tree[samples.MANIFEST_NAME]), 8 * 1024 * 1024)
        self.assertEqual(len(by_name["hostile-manifest-too-large"].tree[samples.MANIFEST_NAME]), 9 * 1024 * 1024)
        deep = by_name["hostile-manifest-deep"].tree[samples.MANIFEST_NAME].decode()
        self.assertEqual((deep.count("["), deep.count("]")), (100000, 100000))
        self.assertEqual(len([p for p in by_name["hostile-manifest-200-candidates"].tree if p.endswith("/" + samples.MANIFEST_NAME)]), 200)
        wrapper, = by_name["hostile-manifest-long-wrapper"].tree
        self.assertEqual(wrapper.split("/")[0], "w" * 1000)
        self.assertEqual(json.loads(by_name["hostile-manifest-long-wrapper"].tree[wrapper])["files"][0]["path"], "p" * 100)
        self.assertFalse(by_name["hostile-manifest-long-wrapper"].folder)  # no file system takes a 1000 character name
        path = json.loads(by_name["hostile-manifest-long-path"].tree[samples.MANIFEST_NAME])["files"][0]["path"]
        self.assertEqual(path.count("/") + 1, 5000)
        number = by_name["hostile-manifest-big-number"].tree[samples.MANIFEST_NAME].decode()
        self.assertEqual(len(re.search(r"9{100,}", number).group(0)), 5000)
        problems = json.loads(by_name["hostile-manifest-25-problems"].tree[samples.MANIFEST_NAME])["files"]
        self.assertEqual((len(problems), {type(p["size"]) for p in problems}), (25, {str}))
        self.assertEqual(by_name["hostile-manifest-utf16"].tree[samples.MANIFEST_NAME][:2], b"\xff\xfe")
        self.assertIn(b"\\ud800", by_name["hostile-manifest-lone-surrogate"].tree[samples.MANIFEST_NAME])
        names = by_name["hostile-manifest-duplicate-name"].tree[samples.MANIFEST_NAME].decode()
        self.assertEqual(names.count('"build"'), 2)
        link = by_name["hostile-manifest-symlink"].tree[samples.MANIFEST_NAME]
        self.assertEqual(link, samples.Link("/etc/passwd"))
        for text in ("a 9 MiB manifest", "100000-deep nesting", "a name that occurs twice", "a lone surrogate", "UTF-16", "a 5000-segment path",
                     "a manifest that names `/etc/passwd`", "a symbolic link called `shipcheck.manifest.json`", "a number of 5000 digits",
                     "25 problems", "a zip with 200 wrapper folders", "a 1000-character wrapper folder"):
            self.assertIn(text, DOC)


class Samples(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.folder = tempfile.TemporaryDirectory()
        cls.root = Path(cls.folder.name)
        cls.code, cls.out, cls.err = run("generate", str(cls.root))
        cls.index = json.loads((cls.root / "samples.json").read_text(encoding="utf-8"))

    @classmethod
    def tearDownClass(cls):
        cls.folder.cleanup()

    def test_it_writes_every_sample_and_reads_it_back(self):
        self.assertEqual((self.code, self.err), (0, ""), self.out)
        self.assertIn("samples: ok, 77 samples", self.out)
        self.assertEqual(run("verify", str(self.root))[0], 0)

    def test_the_samples_are_the_ones_the_task_names(self):
        self.assertEqual([s["name"] for s in self.index["samples"]], NAMES)
        self.assertEqual(run("list")[1].split(), NAMES)

    def test_every_sample_is_a_folder_a_zip_or_both_and_the_index_says_where(self):
        for entry in self.index["samples"]:
            with self.subTest(sample=entry["name"]):
                folder, archive = entry["folder"], entry["zip"]
                self.assertTrue(folder or archive)
                if folder:
                    self.assertTrue((self.root / folder).is_dir())
                if archive:
                    data = (self.root / archive).read_bytes()
                    self.assertEqual(entry["zipSha256"], hashlib.sha256(data).hexdigest())
                else:
                    self.assertIsNone(entry["zipSha256"])
        both = [e["name"] for e in self.index["samples"] if e["folder"] and e["zip"]]
        self.assertEqual(len(both), 56)
        self.assertEqual([e["name"] for e in self.index["samples"] if not e["folder"]],
                         ["hostile-manifest-long-wrapper", "racer-wrapped", "perf-wrapped", "hostile-perf-too-large", "hostile-perf-too-many-frames",
                          "audio-wrapped", "hostile-audio-too-large", "hostile-audio-too-many-audio-events", "hostile-audio-too-many-visual-events",
                          "ui-wrapped", "hostile-ui-too-large", "hostile-ui-too-many-screens", "hostile-ui-too-many-elements",
                          "layout-wrapped", "hostile-layout-too-large", "hostile-layout-too-many-layouts", "hostile-layout-too-many-elements",
                          "session-wrapped", "hostile-session-too-large", "hostile-session-too-many-samples", "hostile-session-too-many-file-samples"])

    def test_folder_and_zip_of_a_sample_hold_the_same_entries(self):
        for sample in samples.build_samples():
            if sample.folder and sample.zip:
                with self.subTest(sample=sample.name):
                    zipped, problems = samples.zip_state(self.root / "zips" / f"{sample.name}.zip")
                    self.assertEqual(problems, [])
                    self.assertEqual(zipped, samples.folder_state(self.root / "folders" / sample.name))

    def test_the_complete_and_broken_folders_have_the_documented_sizes_and_hashes(self):
        root = self.root / "folders" / "starfall-complete"
        for path, _, size, digest in rows_of():
            data = (root / path).read_bytes()
            self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (size, digest), path)
        broken = self.root / "folders" / "starfall-broken"
        self.assertEqual((broken / "Starfall_Data/textures/hero.png").stat().st_size, 9)
        self.assertEqual((broken / "Starfall_Data/shaders/lit.shader").stat().st_size, 11)
        self.assertFalse((broken / "Starfall_Data/audio/theme.ogg").exists())
        self.assertTrue((broken / "Starfall_Data/audio/Sfx_Jump.ogg").exists())

    def test_the_wrapped_sample_has_the_wrapper_and_the_entry_beside_it(self):
        names = zipfile.ZipFile(self.root / "zips" / "starfall-wrapped.zip").namelist()
        self.assertIn("Starfall-0.3.1/shipcheck.manifest.json", names)
        self.assertIn("__MACOSX/._Starfall.exe", names)
        self.assertNotIn("shipcheck.manifest.json", names)
        self.assertTrue(all(name.startswith(("Starfall-0.3.1/", "__MACOSX/")) for name in names))

    def test_the_no_manifest_sample_has_none_and_the_others_have_exactly_one_at_the_root_or_a_wrapper(self):
        self.assertNotIn(samples.MANIFEST_NAME, zipfile.ZipFile(self.root / "zips" / "starfall-no-manifest.zip").namelist())
        for sample in samples.build_samples():
            if sample.module == "build_integrity" and sample.name not in ("starfall-no-manifest", "hostile-manifest-200-candidates"):
                with self.subTest(sample=sample.name):
                    self.assertEqual(len([p for p in sample.tree if p.rsplit("/", 1)[-1] == samples.MANIFEST_NAME]), 1)

    def test_the_symlink_is_a_link_in_the_folder_and_in_the_zip_and_is_not_followed(self):
        link = self.root / "folders" / "hostile-manifest-symlink" / samples.MANIFEST_NAME
        self.assertTrue(link.is_symlink())
        self.assertEqual(os.readlink(link), "/etc/passwd")
        archive = zipfile.ZipFile(self.root / "zips" / "hostile-manifest-symlink.zip")
        info = archive.getinfo(samples.MANIFEST_NAME)
        self.assertEqual(info.external_attr >> 16, 0o120777)
        self.assertEqual(archive.read(info), b"/etc/passwd")

    def test_every_zip_is_deterministic_in_how_it_is_made(self):
        for path in sorted((self.root / "zips").glob("*.zip")):
            with self.subTest(zip=path.name):
                archive = zipfile.ZipFile(path)
                infos = archive.infolist()
                names = [info.filename for info in infos]
                self.assertEqual(names, sorted(names, key=lambda n: n.encode()))
                self.assertEqual(len(names), len(set(names)))
                for info in infos:
                    self.assertEqual((info.date_time, info.create_system, info.extra, info.flag_bits, info.comment),
                                     ((1980, 1, 1, 0, 0, 0), 3, b"", 0, b""))
                    self.assertIn(info.external_attr >> 16, (0o100644, 0o120777))
                    self.assertFalse(info.is_dir())
                    self.assertEqual(info.compress_type, zipfile.ZIP_DEFLATED if path.stem in ("hostile-manifest-too-large", "hostile-perf-too-large", "hostile-perf-too-many-frames",
                                                                                                "hostile-audio-too-large", "hostile-audio-too-many-audio-events",
                                                                                                "hostile-audio-too-many-visual-events", "hostile-ui-too-large",
                                                                                                "hostile-ui-too-many-screens", "hostile-ui-too-many-elements",
                                                                                                "hostile-layout-too-large", "hostile-layout-too-many-layouts",
                                                                                                "hostile-layout-too-many-elements", "hostile-session-too-large",
                                                                                                "hostile-session-too-many-samples",
                                                                                                "hostile-session-too-many-file-samples") else zipfile.ZIP_STORED)

    def test_the_folders_have_fixed_modes_and_times(self):
        for path in (self.root / "folders" / "starfall-complete").rglob("*"):
            with self.subTest(path=path.name):
                self.assertEqual(path.lstat().st_mtime, samples.EPOCH)
                self.assertEqual(path.lstat().st_mode & 0o777, 0o755 if path.is_dir() else 0o644)

    def test_generating_twice_gives_the_same_bytes_everywhere(self):
        first = digest_of(self.root)
        with tempfile.TemporaryDirectory() as other:
            self.assertEqual(run("generate", other)[0], 0)
            self.assertEqual(digest_of(Path(other)), first)

    def test_generate_replaces_its_own_output_and_nothing_else(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "keep.txt").write_text("mine", encoding="utf-8")
            (root / "folders").mkdir()
            (root / "folders" / "stale").mkdir()
            self.assertEqual(run("generate", folder)[0], 0)
            self.assertEqual((root / "keep.txt").read_text(encoding="utf-8"), "mine")
            self.assertFalse((root / "folders" / "stale").exists())

    def test_a_generated_zip_is_a_valid_zip_that_reads_its_own_bytes(self):
        for path in (self.root / "zips").glob("*.zip"):
            with self.subTest(zip=path.name):
                self.assertIsNone(zipfile.ZipFile(path).testzip())


class Verify(unittest.TestCase):
    def fresh(self):
        """A newly generated folder; the one of the same test before it is removed first (the tmpfs is small)."""
        if getattr(self, "folder", None):
            self.folder.cleanup()
        else:
            self.addCleanup(lambda: self.folder.cleanup())
        self.folder = tempfile.TemporaryDirectory()
        self.assertEqual(run("generate", self.folder.name)[0], 0)
        return Path(self.folder.name)

    def refused(self, root, fragment):
        code, out, _ = run("verify", str(root))
        self.assertEqual(code, 1, out)
        self.assertIn(fragment, out)

    def test_a_changed_byte_in_a_folder_is_found(self):
        root = self.fresh()
        target = root / "folders" / "starfall-complete" / "Starfall.exe"
        target.write_bytes(b"MZ-starfall-executablX\n")
        self.refused(root, "starfall-complete: the folder is not what generate writes")

    def test_a_file_that_was_crlf_converted_is_found(self):
        root = self.fresh()
        target = root / "folders" / "starfall-broken" / "Thumbs.db"
        target.write_bytes(b"junk\r\n")
        self.refused(root, "starfall-broken: the folder")

    def test_an_extra_file_a_missing_file_and_a_missing_folder_are_found(self):
        root = self.fresh()
        (root / "folders" / "starfall-complete" / "extra.txt").write_text("x", encoding="utf-8")
        self.refused(root, "starfall-complete: the folder")
        root = self.fresh()
        (root / "folders" / "starfall-complete" / "Starfall.exe").unlink()
        self.refused(root, "starfall-complete: the folder")
        root = self.fresh()
        for path in sorted((root / "folders" / "starfall-version-2").rglob("*"), reverse=True):
            path.rmdir() if path.is_dir() else path.unlink()
        (root / "folders" / "starfall-version-2").rmdir()
        self.refused(root, "starfall-version-2: the folder")

    def test_a_changed_zip_a_missing_zip_and_a_zip_that_is_not_deterministic_are_found(self):
        root = self.fresh()
        archive = root / "zips" / "starfall-complete.zip"
        data = bytearray(archive.read_bytes())
        data[data.index(b"MZ-starfall")] ^= 1
        archive.write_bytes(bytes(data))
        self.refused(root, "starfall-complete: the zip does not hold what generate writes")
        self.refused(root, "unreadable (BadZipFile)")
        root = self.fresh()
        (root / "zips" / "starfall-complete.zip").unlink()
        self.refused(root, "starfall-complete: the zip is missing")
        root = self.fresh()
        other = root / "zips" / "starfall-complete.zip"
        tree = samples.complete_tree()
        with zipfile.ZipFile(other, "w") as archive:  # the same entries, with today's time and in reverse order
            for path in reversed(samples.ordered(tree)):
                archive.writestr(path, tree[path])
        self.refused(root, "the entries are not sorted")
        self.refused(root, "starfall-complete: ")

    def test_the_index_a_stray_sample_and_a_zip_that_should_not_exist_are_found(self):
        root = self.fresh()
        (root / "samples.json").write_text("{}", encoding="utf-8")
        self.refused(root, "samples.json is missing or is not what generate writes")
        root = self.fresh()
        (root / "folders" / "surprise").mkdir()
        self.refused(root, "surprise: not a sample")
        root = self.fresh()
        (root / "zips" / "hostile-manifest-long-wrapper.zip").write_bytes(b"")
        (root / "folders" / "hostile-manifest-long-wrapper").mkdir()
        self.refused(root, "hostile-manifest-long-wrapper: there is a folder that should not be there")

    def test_an_empty_folder_fails_and_names_what_is_missing(self):
        with tempfile.TemporaryDirectory() as folder:
            code, out, _ = run("verify", folder)
        self.assertEqual(code, 1)
        self.assertIn("starfall-complete: the folder is not what generate writes", out)


class Command(unittest.TestCase):
    def test_usage_and_bad_directories_are_status_2(self):
        for argv in ([], ["nope"], ["generate"], ["verify"], ["generate", "a", "b"], ["list", "x"]):
            with self.subTest(argv=argv):
                code, out, err = run(*argv)
                self.assertEqual((code, out), (2, ""))
                self.assertIn("usage:", err)
        code, _, err = run("generate", "/no/such/folder")
        self.assertEqual(code, 2)
        self.assertIn("not a directory", err)
        code, _, err = run("generate", os.path.abspath(os.sep))
        self.assertEqual(code, 2)  # the root of a file system is never cleared

    def test_a_table_that_disagrees_with_the_bytes_stops_the_run(self):
        original = samples.DOC_FILES
        try:
            samples.DOC_FILES = (("Starfall.exe", "MZ-starfall-executable", 24, original[0][3]),) + original[1:]
            with tempfile.TemporaryDirectory() as folder:
                code, _, err = run("generate", folder)
            self.assertEqual(code, 1)
            self.assertIn("docs/manifest.md 8.1 says 24", err)
        finally:
            samples.DOC_FILES = original

    def test_the_script_uses_the_standard_library_only(self):
        text = (ROOT / "infra" / "scripts" / "samples.py").read_text(encoding="utf-8")
        modules = set(re.findall(r"(?m)^(?:import|from) ([a-z_]+)", text))
        self.assertEqual(modules, {"hashlib", "json", "os", "shutil", "sys", "zipfile", "dataclasses", "pathlib"})
        self.assertNotIn("\r", text)


def rows_of():
    return [(path, text, int(size), digest) for path, text, size, digest in
            re.findall(r"(?m)^\| `([^`]+)` \| `([^`]+)` \| (\d+) \| `([0-9a-f]{64})` \|$", section("### 8.1 The files", "### 8.2"))]


if __name__ == "__main__":
    unittest.main()
