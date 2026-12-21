"""Tests of infra/scripts/release.py and infra/release.mk (task X4): the checks of the release workflow.

Nothing is built here; the build is `make -C desktop package`, proven by lane D. What is proven: a tag that is not the
version, a CHANGELOG without the section, and a tag that is not four numeric parts all stop the release before any
build, and the text of the Release is exactly the CHANGELOG section. Run with `make test-infra`.
"""
import io
import re
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import release  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
CHANGELOG = """# Changelog

## [Unreleased]

### Added
- Later work.

## [0.2.0.0] - 2026-12-20

### Added
- A feature.

### Fixed
- A bug.

## [0.1.0.0] - 2026-12-15

### Added
- Initial planning.
"""


def run(command, tag="v0.2.0.0", version="0.2.0.0\n", changelog=CHANGELOG):
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        if version is not None:
            (root / "VERSION").write_text(version, encoding="utf-8")
        if changelog is not None:
            (root / "CHANGELOG.md").write_text(changelog, encoding="utf-8")
        out, err = io.StringIO(), io.StringIO()
        code = release.main([command], {"RELEASE_TAG": tag} if tag is not None else {}, out, err, root=root)
        return code, out.getvalue(), err.getvalue()


class Check(unittest.TestCase):
    def test_the_tag_that_equals_the_version_with_a_section_passes(self):
        code, out, err = run("check")
        self.assertEqual((code, err), (0, ""))
        self.assertIn("tag v0.2.0.0 equals VERSION", out)

    def test_a_tag_that_is_not_the_version_is_refused_and_says_both(self):
        code, _, err = run("check", tag="v0.2.0.1")
        self.assertEqual(code, 1)
        self.assertIn("tag says 0.2.0.1 but VERSION says 0.2.0.0", err)

    def test_a_tag_that_is_not_four_numeric_parts_is_refused(self):
        for tag in ("0.2.0.0", "v0.2.0", "v0.2.0.0.1", "v1.2.3.x", "v01.2.3.4", "v0.2.0.0-rc1", "V0.2.0.0", "v0.2.0.0\n", "", "v0.2.0.0\n0", "v" + "9" * 100):
            with self.subTest(tag=tag[:20]):
                code, _, err = run("check", tag=tag)
                self.assertEqual(code, 1)
                self.assertIn("RELEASE_TAG must be v<MAJOR.MINOR.PATCH.BUILD>", err)
                self.assertLess(len(err), 300)

    def test_a_missing_tag_variable_is_refused(self):
        self.assertEqual(run("check", tag=None)[0], 1)

    def test_a_changelog_without_the_section_or_with_an_empty_one_is_refused(self):
        code, _, err = run("check", changelog=CHANGELOG.replace("## [0.2.0.0] - 2026-12-20", "## [0.3.0.0] - 2026-12-20"))
        self.assertEqual(code, 1)
        self.assertIn("no section '## [0.2.0.0] - <date>'", err)
        code, _, err = run("check", changelog="# Changelog\n\n## [0.2.0.0] - 2026-12-20\n\n## [0.1.0.0] - 2026-12-15\n\n- x\n")
        self.assertEqual(code, 1)
        self.assertIn("is empty", err)
        # [Unreleased] is not a release: a tag cannot be made from it.
        code, _, _ = run("check", changelog="# Changelog\n\n## [Unreleased]\n\n- x\n")
        self.assertEqual(code, 1)

    def test_the_heading_must_carry_a_date_as_documented(self):
        for heading in ("## [0.2.0.0]", "## [0.2.0.0] - soon", "## [0.2.0.0] - 2026-12-2", "## [0.2.0.0] -2026-12-20"):
            with self.subTest(heading=heading):
                code, _, err = run("check", changelog=CHANGELOG.replace("## [0.2.0.0] - 2026-12-20", heading))
                self.assertEqual(code, 1)
                self.assertIn("<date>", err)
                self.assertEqual(run("notes", changelog=CHANGELOG.replace("## [0.2.0.0] - 2026-12-20", heading))[0], 1)

    def test_version_dots_are_literal_in_the_heading_search(self):
        code, _, _ = run("check", tag="v0.2.0.0", version="0.2.0.0\n", changelog=CHANGELOG.replace("[0.2.0.0]", "[0x2x0x0]"))
        self.assertEqual(code, 1)

    def test_unreadable_files_are_a_failure_not_a_crash(self):
        self.assertEqual(run("check", version=None)[0], 1)
        self.assertEqual(run("check", changelog=None)[0], 1)


class Notes(unittest.TestCase):
    def test_the_text_is_the_section_without_its_heading_or_the_next_one(self):
        code, out, err = run("notes")
        self.assertEqual((code, err), (0, ""))
        self.assertEqual(out, "### Added\n- A feature.\n\n### Fixed\n- A bug.\n\n" + release.exporter_note("0.2.0.0")
                         + "\n\n" + release.PUBLISH_NOTE + "\n")
        self.assertIn("only after every workflow", out)

    def test_the_text_lists_both_exporter_assets_of_that_version_and_claims_no_unity_version(self):
        out = run("notes")[1]
        self.assertIn("`shipcheck-godot-0.2.0.0.zip`", out)
        self.assertIn("`shipcheck-unity-0.2.0.0.tgz`", out)
        self.assertEqual(out.count("shipcheck-godot-"), 1)
        self.assertEqual(out.count("shipcheck-unity-"), 1)
        self.assertIn("not verified in Unity", out)  # docs/exporters.md EX-4
        self.assertNotRegex(out, r"(?i)\bsupports?\b|\bsupported\b|\bcompatible\b|\b20\d\d\b|\bUnity \d")

    def test_the_last_section_and_crlf_files_work(self):
        code, out, _ = run("notes", tag="v0.1.0.0", version="0.1.0.0", changelog=CHANGELOG.replace("\n", "\r\n"))
        self.assertEqual((code, out), (0, "### Added\n- Initial planning.\n\n" + release.exporter_note("0.1.0.0")
                                    + "\n\n" + release.PUBLISH_NOTE + "\n"))

    def test_a_missing_section_is_a_failure_and_prints_nothing(self):
        code, out, err = run("notes", tag="v9.9.9.9")
        self.assertEqual((code, out), (1, ""))
        self.assertIn("no section", err)

    def test_notes_do_not_need_the_version_file(self):
        self.assertEqual(run("notes", version=None)[0], 0)


class Usage(unittest.TestCase):
    def test_only_check_and_notes_exist(self):
        for argv in ([], ["build"], ["check", "x"], ["notes", "--tag"]):
            with self.subTest(argv=argv):
                err = io.StringIO()
                self.assertEqual(release.main(argv, {}, io.StringIO(), err), 2)
                self.assertIn("usage", err.getvalue())


class Wiring(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.mk = (ROOT / "infra" / "release.mk").read_text(encoding="utf-8")
        cls.root = (ROOT / "Makefile").read_text(encoding="utf-8")
        cls.compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")

    def recipe(self, target):
        return re.search(rf"(?m)^{target}:\n((?:\t[^\n]*\n)+)", self.mk).group(1)

    def test_the_targets_are_plugged_in_and_phony(self):
        self.assertIn("include infra/release.mk\n", self.root)
        phony = re.search(r"(?ms)^\.PHONY:(.*?)\n\n", self.root).group(1).replace("\\\n", " ").split()
        for target in ("release-check", "release-build", "release-windows", "release-notes", "release-exporters"):
            self.assertIn(target, phony)
            self.assertIn(".PHONY: release-check release-build release-windows release-notes release-exporters", self.mk)

    def test_the_checks_run_in_the_tools_container_and_the_build_is_the_desktop_lane_target(self):
        self.assertEqual(self.recipe("release-check"), "\t@$(TOOLS) /repo/infra/scripts/release.py check\n")
        self.assertEqual(self.recipe("release-build"), "\t@$(MAKE) --no-print-directory -C desktop package package-test\n")
        self.assertEqual(self.recipe("release-windows"), "\t@$(MAKE) --no-print-directory -C desktop package-windows\n")
        notes = self.recipe("release-notes")
        self.assertIn("release.py notes > $(RELEASE_NOTES)", notes)
        self.assertIn("RELEASE_NOTES := desktop/release/RELEASE_NOTES.md", self.mk)

    def test_the_tools_container_gets_the_tag_and_reads_only_what_it_needs_read_only(self):
        block = re.search(r"(?ms)^  infra-tools:\n(.*?)^  [a-z]", self.compose).group(1)
        self.assertIn("      RELEASE_TAG: ${RELEASE_TAG:-}\n", block)
        for source in ("./VERSION", "./CHANGELOG.md"):
            self.assertRegex(block, rf"(?m)^        source: {re.escape(source)}\n        target: /repo/{source[2:]}\n        read_only: true\n")
        self.assertIn("network_mode: none", block)  # the tag text goes nowhere

    def test_the_script_is_standard_library_only_and_writes_nothing(self):
        code = (ROOT / "infra" / "scripts" / "release.py").read_text(encoding="utf-8")
        self.assertEqual(sorted(re.findall(r"(?m)^(?:import|from) (\w+)", code)), ["os", "pathlib", "re", "sys"])
        for forbidden in ("write_text", "open(", "subprocess", "urllib", "socket"):
            self.assertNotIn(forbidden, code)


if __name__ == "__main__":
    unittest.main()
