"""Tests of infra/scripts/release.py and infra/release.mk (task X4): the checks of the release workflow.

Nothing is built here; the build is `make -C desktop package`, proven by lane D. What is proven: a tag that is not the
version, a CHANGELOG without the section, and a tag that is not four numeric parts all stop the release before any
build, and the text of the Release is exactly the CHANGELOG section. Run with `make test-infra`.
"""
import io
import json
import re
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import release  # noqa: E402
import release_published  # noqa: E402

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


def published_file(*versions):
    return json.dumps({"published": list(versions)})


def run(command, tag="v0.2.0.0", version="0.2.0.0\n", changelog=CHANGELOG, published=published_file("0.1.0.0")):
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        if published is not None:
            (root / "infra" / "reports").mkdir(parents=True)
            (root / "infra" / "reports" / "published-releases.json").write_text(published, encoding="utf-8")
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
        self.assertIn("`shipcheck-godot3-0.2.0.0.zip`", out)  # X26: named, with the one version it is tested on
        self.assertIn("tested on Godot 3.6.3 only", out)
        self.assertEqual(out.count("shipcheck-godot3-"), 1)
        # X27: the Unreal line carries the label and says it is source only, built with the reader's own engine
        self.assertIn("`shipcheck-unreal-0.2.0.0.zip`", out)
        self.assertIn("Unreal Engine 5.9 target; core tested in CI; not verified in Unreal", out)
        self.assertIn("Source only", out)
        self.assertIn("your own engine", out)
        self.assertEqual(out.count("shipcheck-unreal-"), 1)
        # X28: the Ren'Py line carries the EX-47 label word for word
        self.assertIn("`shipcheck-renpy-0.2.0.0.zip`", out)
        self.assertIn("Ren'Py 8.6.2 tested in CI on Linux x86_64 (headless); Windows, macOS, a real GPU or audio device and other versions not tested", out)
        self.assertEqual(out.count("shipcheck-renpy-"), 1)
        # X29: the MonoGame line says it is a source zip of the seven formats that serves MonoGame and FNA, and carries the label of EX-62 as shipped
        self.assertIn("MonoGame and FNA exporter: `shipcheck-monogame-0.2.0.0.zip` (source zip", out)
        self.assertIn("writes all seven formats; the UI contrast and layout stress files hold only the elements the game reports. ", out)
        self.assertIn("MonoGame 3.8.6.1 DesktopGL and FNA 26.12 tested in CI on Linux x86_64, headless, on .NET 8 and 11 runtimes; "
                      "Windows, macOS, a real GPU, audio device or gamepad and other versions not tested", out)
        self.assertEqual(out.count("shipcheck-monogame-"), 1)
        self.assertEqual(out.count("shipcheck-godot-"), 1)
        self.assertEqual(out.count("shipcheck-unity-"), 1)
        self.assertIn("not verified in Unity", out)  # docs/exporters.md EX-4
        self.assertNotRegex(out, r"(?i)\bsupports?\b|\bsupported\b|\bcompatible\b|\b20\d\d\b|\bUnity \d")

    def test_the_last_section_and_crlf_files_work(self):
        code, out, _ = run("notes", tag="v0.1.0.0", version="0.1.0.0", changelog=CHANGELOG.replace("\n", "\r\n"),
                           published=published_file("0.0.1.0"))
        self.assertEqual((code, out), (0, "### Added\n- Initial planning.\n\n" + release.exporter_note("0.1.0.0")
                                    + "\n\n" + release.PUBLISH_NOTE + "\n"))

    def test_a_missing_section_is_a_failure_and_prints_nothing(self):
        code, out, err = run("notes", tag="v9.9.9.9")
        self.assertEqual((code, out), (1, ""))
        self.assertIn("no section", err)

    def test_notes_do_not_need_the_version_file(self):
        self.assertEqual(run("notes", version=None)[0], 0)


THREE = CHANGELOG.replace("## [0.2.0.0]", """## [0.3.0.0] - 2026-12-21

### Added
- Newest.

## [0.2.0.0]""")


class Unpublished(unittest.TestCase):
    """X23: the notes carry every section since the last published release (v0.7.0.0 was a red tag, never published)."""

    def test_two_sections_are_joined_newest_first_with_their_headings_when_the_older_tag_was_never_published(self):
        code, out, err = run("notes", tag="v0.3.0.0", version="0.3.0.0", changelog=THREE, published=published_file("0.1.0.0"))
        self.assertEqual((code, err), (0, ""))
        self.assertTrue(out.startswith("## [0.3.0.0] - 2026-12-21\n\n### Added\n- Newest.\n\n## [0.2.0.0] - 2026-12-20\n\n"
                                       "### Added\n- A feature.\n\n### Fixed\n- A bug.\n\n"), out)
        self.assertEqual(out.count("## ["), 2)
        self.assertNotIn("Initial planning", out)  # 0.1.0.0 was published: not repeated
        self.assertNotIn("Later work", out)  # [Unreleased] is never in the notes
        self.assertIn(release.exporter_note("0.3.0.0"), out)
        self.assertNotIn("shipcheck-godot-0.2.0.0", out)  # the assets named are the tag's own

    def test_only_its_own_section_when_the_previous_one_was_published(self):
        code, out, _ = run("notes", tag="v0.3.0.0", version="0.3.0.0", changelog=THREE, published=published_file("0.1.0.0", "0.2.0.0"))
        self.assertEqual(code, 0)
        self.assertTrue(out.startswith("### Added\n- Newest.\n\n" + release.exporter_note("0.3.0.0")), out)
        self.assertNotIn("## [", out)
        self.assertNotIn("A feature", out)

    def test_the_last_published_version_is_the_newest_older_than_the_tag_whatever_the_order_or_later_ones(self):
        listed = published_file("0.2.0.0", "0.1.0.0", "0.10.0.0")  # 0.10.0.0 is newer than the tag: ignored
        out = run("notes", tag="v0.3.0.0", version="0.3.0.0", changelog=THREE, published=listed)[1]
        self.assertEqual(out.count("## ["), 0)
        listed = published_file("0.1.0.0", "0.2.0.0", "0.3.0.0")  # the tag itself published (a re-run): still its own only
        self.assertEqual(run("notes", tag="v0.3.0.0", version="0.3.0.0", changelog=THREE, published=listed)[0], 0)

    def test_versions_compare_as_numbers_not_text(self):
        log = "## [0.10.0.0] - 2026-12-22\n\n- ten\n\n## [0.9.0.0] - 2026-12-21\n\n- nine\n\n## [0.2.0.0] - 2026-12-20\n\n- two\n"
        out = run("notes", tag="v0.10.0.0", version="0.10.0.0", changelog=log, published=published_file("0.2.0.0"))[1]
        self.assertLess(out.index("## [0.10.0.0]"), out.index("## [0.9.0.0]"))
        self.assertNotIn("- two", out)

    def test_it_fails_closed_without_the_list_with_a_bad_one_or_with_nothing_older_published(self):
        cases = {"missing": None, "not JSON": "<html>", "no key": "{}", "not a list": '{"published": 3}',
                 "empty": published_file(), "only newer": published_file("0.3.0.0"), "only junk": published_file("latest", 7)}
        for name, published in cases.items():
            code, out, err = run("notes", published=published)
            self.assertEqual((code, out), (1, ""), name)
            self.assertRegex(err, r"release\.py: .*(published|cannot read)", name)

    def test_an_empty_section_in_the_range_is_refused(self):
        log = THREE.replace("### Added\n- Newest.\n", "")
        self.assertEqual(run("notes", tag="v0.3.0.0", version="0.3.0.0", changelog=log, published=published_file("0.1.0.0"))[0], 1)

    def test_check_does_not_need_the_list(self):
        self.assertEqual(run("check", published=None)[0], 0)


class Fetch(unittest.TestCase):
    """X23: the list of published releases, with a fake GitHub (no network)."""

    ENV = {"GITHUB_TOKEN": "t0k3n", "GITHUB_REPOSITORY": "owner/repo"}

    @staticmethod
    def opener(pages, seen=None):
        pages = list(pages)

        class Response:
            def __init__(self, raw):
                self.raw = raw

            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

            def read(self, limit=-1):
                return self.raw if limit < 0 else self.raw[:limit]

        def open_(request, timeout):
            if seen is not None:
                seen.append((request.full_url, request.get_header("Authorization"), timeout))
            page = pages.pop(0)
            if isinstance(page, Exception):
                raise page
            return Response(page if isinstance(page, bytes) else json.dumps(page).encode())
        return open_

    def go(self, pages, env=None, seen=None):
        out, err = io.StringIO(), io.StringIO()
        code = release_published.main(self.ENV if env is None else env, out, err, opener=self.opener(pages, seen))
        return code, out.getvalue(), err.getvalue()

    def test_drafts_and_foreign_tags_are_left_out_and_versions_are_sorted_numerically(self):
        page = [{"tag_name": "v0.10.0.0", "draft": False}, {"tag_name": "v0.9.0.0", "draft": False},
                {"tag_name": "v0.11.0.0", "draft": True}, {"tag_name": "nightly", "draft": False},
                {"tag_name": "v1.0", "draft": False}, {"tag_name": "v0.9.0.0", "draft": False}]
        seen = []
        code, out, err = self.go([page], seen=seen)
        self.assertEqual((code, err), (0, ""))
        self.assertEqual(json.loads(out), {"published": ["0.9.0.0", "0.10.0.0"]})
        self.assertEqual(seen, [("https://api.github.com/repos/owner/repo/releases?per_page=100&page=1", "Bearer t0k3n", 30)])

    def test_it_follows_the_pages_until_a_short_one(self):
        full = [{"tag_name": f"v0.{n}.0.0", "draft": False} for n in range(100)]
        code, out, _ = self.go([full, [{"tag_name": "v1.0.0.0", "draft": False}]])
        self.assertEqual(code, 0)
        self.assertEqual(len(json.loads(out)["published"]), 101)

    def test_the_output_is_what_release_py_reads(self):
        out = self.go([[{"tag_name": "v0.1.0.0", "draft": False}]])[1]
        self.assertEqual(run("notes", published=out)[0], 0)

    def test_every_failure_is_an_error_with_a_message_and_prints_no_list(self):
        import urllib.error
        http = urllib.error.HTTPError("u", 403, "Forbidden", {}, io.BytesIO(b""))
        self.addCleanup(http.close)
        cases = {"http": [http], "network": [urllib.error.URLError("down")], "timeout": [TimeoutError()],
                 "not json": [b"<html>"], "not a list": [{"message": "Not Found"}], "entry": [[3]],
                 "none published": [[{"tag_name": "v0.1.0.0", "draft": True}]], "empty": [[]]}
        for name, pages in cases.items():
            code, out, err = self.go(pages)
            self.assertEqual((code, out), (1, ""), name)
            self.assertTrue(err.startswith("release_published.py: "), name)
            self.assertNotIn("t0k3n", err, name)
        self.assertIn("HTTP 403", self.go([http])[2])

    def test_a_page_over_the_size_cap_is_refused_and_the_read_is_bounded(self):
        big = b"[" + b" " * release_published.MAX_PAGE_BYTES + b"]"
        code, out, err = self.go([big])
        self.assertEqual((code, out), (1, ""))
        self.assertIn("refusing it", err)
        self.assertIn("read(MAX_PAGE_BYTES + 1)", (ROOT / "infra" / "scripts" / "release_published.py").read_text(encoding="utf-8"))

    def test_a_redirect_is_refused_naming_the_status_and_never_followed(self):
        import urllib.error
        import urllib.request
        handler = release_published.NoRedirect()
        request = urllib.request.Request("https://api.github.com/x", headers={"Authorization": "Bearer t0k3n"})
        with self.assertRaises(urllib.error.HTTPError) as caught:
            handler.redirect_request(request, io.BytesIO(b""), 302, "Found", {}, "https://evil.example/")
        self.addCleanup(caught.exception.close)
        self.assertEqual(caught.exception.code, 302)
        redirect = urllib.error.HTTPError("u", 301, "Moved", {}, io.BytesIO(b""))
        self.addCleanup(redirect.close)
        code, out, err = self.go([redirect])
        self.assertEqual((code, out), (1, ""))
        self.assertIn("HTTP 301", err)
        self.assertIn("build_opener(NoRedirect)", (ROOT / "infra" / "scripts" / "release_published.py").read_text(encoding="utf-8"))

    def test_a_missing_token_or_a_bad_repository_stops_before_any_request(self):
        for env in ({"GITHUB_REPOSITORY": "o/r"}, {"GITHUB_TOKEN": "x"}, {"GITHUB_TOKEN": "x", "GITHUB_REPOSITORY": "../x?y"}):
            self.assertEqual(self.go([], env=env)[0], 1)

    def test_it_never_stops_at_a_page_limit_silently(self):
        full = [{"tag_name": "v0.1.0.0", "draft": False}] * 100
        code, out, err = self.go([full] * release_published.MAX_PAGES)
        self.assertEqual((code, out), (1, ""))
        self.assertIn("refusing to guess", err)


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
        for target in ("release-check", "release-build", "release-windows", "release-notes", "release-published", "release-exporters"):
            self.assertIn(target, phony)
            self.assertIn(".PHONY: release-check release-build release-windows release-notes release-published release-exporters", self.mk)

    def test_the_checks_run_in_the_tools_container_and_the_build_is_the_desktop_lane_target(self):
        self.assertEqual(self.recipe("release-check"), "\t@$(TOOLS) /repo/infra/scripts/release.py check\n")
        self.assertEqual(self.recipe("release-build"), "\t@$(MAKE) --no-print-directory -C desktop package package-test\n")
        self.assertEqual(self.recipe("release-windows"), "\t@$(MAKE) --no-print-directory -C desktop package-windows\n")
        notes = self.recipe("release-notes")
        self.assertIn("release.py notes > $(RELEASE_NOTES)", notes)
        self.assertIn("RELEASE_NOTES := desktop/release/RELEASE_NOTES.md", self.mk)

    def test_published_releases_come_from_the_one_networked_container_and_leave_no_file_on_failure(self):
        recipe = self.recipe("release-published")
        self.assertIn("infra-github > $(RELEASE_PUBLISHED_FILE) || { rm -f $(RELEASE_PUBLISHED_FILE); exit 1; }", recipe)
        self.assertIn("RELEASE_PUBLISHED_FILE := infra/reports/published-releases.json", self.mk)
        self.assertIn(release.PUBLISHED, self.mk)
        block = re.search(r"(?ms)^  infra-github:\n(.*?)^  [a-z#]", self.compose).group(1)
        self.assertIn("python:3.15.3-alpine3.25", block)
        self.assertNotIn("network_mode", block)  # this one reaches api.github.com
        self.assertIn("    networks: [release-egress]\n", block)  # not the project default network (postgres, backend)
        self.assertRegex(self.compose, r"(?m)^networks:\n  release-egress:\n")
        self.assertEqual(self.compose.count("release-egress"), 2)  # only this service uses it, plus the definition
        for needle in ("read_only: true\n", "cap_drop: [ALL]", 'user: "65534:65534"', "no-new-privileges:true",
                       "GITHUB_TOKEN: ${GITHUB_TOKEN:-}", "GITHUB_REPOSITORY: ${GITHUB_REPOSITORY:-}",
                       "source: ./infra/scripts\n        target: /repo/infra/scripts\n        read_only: true\n"):
            self.assertIn(needle, block)
        self.assertNotIn("GITHUB_TOKEN", re.search(r"(?ms)^  infra-tools:\n(.*?)^  [a-z]", self.compose).group(1))

    def test_the_tools_container_gets_the_tag_and_reads_only_what_it_needs_read_only(self):
        block = re.search(r"(?ms)^  infra-tools:\n(.*?)^  [a-z]", self.compose).group(1)
        self.assertIn("      RELEASE_TAG: ${RELEASE_TAG:-}\n", block)
        for source in ("./VERSION", "./CHANGELOG.md"):
            self.assertRegex(block, rf"(?m)^        source: {re.escape(source)}\n        target: /repo/{source[2:]}\n        read_only: true\n")
        self.assertIn("network_mode: none", block)  # the tag text goes nowhere

    def test_the_script_is_standard_library_only_and_writes_nothing(self):
        code = (ROOT / "infra" / "scripts" / "release.py").read_text(encoding="utf-8")
        self.assertEqual(sorted(re.findall(r"(?m)^(?:import|from) (\w+)", code)), ["json", "os", "pathlib", "re", "sys"])
        for forbidden in ("write_text", "open(", "subprocess", "urllib", "socket"):
            self.assertNotIn(forbidden, code)  # the notes stay offline: the list is a file made by release_published.py
        fetch = (ROOT / "infra" / "scripts" / "release_published.py").read_text(encoding="utf-8")
        self.assertEqual(sorted(re.findall(r"(?m)^(?:import|from) ([\w.]+)", fetch)),
                         ["json", "os", "re", "sys", "urllib.error", "urllib.request"])
        for forbidden in ("write_text", "subprocess", "environ["):
            self.assertNotIn(forbidden, fetch)
        self.assertNotRegex(fetch, r"(?<![.\w])open\(")  # no file is opened; only the opener's own .open(request)


if __name__ == "__main__":
    unittest.main()
