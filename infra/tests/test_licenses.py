"""Tests of infra/scripts/licenses.py (task X1). Run with `make test-infra`."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import licenses  # noqa: E402

HEADER = licenses.HEADER
LANES = ["backend", "frontend", "desktop"]

DECISIONS_WITHOUT_SECTION = "# Decisions\n\n| 13 | Licenses | no GPL |\n"
DECISIONS_WITH_APPROVALS = """# Decisions

### License approvals

| Package | License | Decision |
| --- | --- | --- |
| `@fortawesome/fontawesome-free` | CC-BY-4.0 | #18 |
| `@fortawesome/fontawesome-free` | OFL-1.1 | #18 |
| `org.example:weak-*` | LGPL-2.1-only | #99 |

## Open questions

| `other` | GPL-3.0-only | not read: outside the section |
"""


def inventory(*rows, skipped=""):
    lines = [HEADER]
    if skipped:
        lines.append(f"# skipped: {skipped}")
    lines += ["\t".join(row) for row in rows]
    return "\n".join(lines) + "\n"


class Workspace:
    """A throwaway repository layout: inventories, DECISIONS.md, notices file."""

    def __init__(self, test, decisions=DECISIONS_WITHOUT_SECTION, **by_lane):
        folder = tempfile.TemporaryDirectory()
        test.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        (self.root / "inventory").mkdir()
        for lane in LANES:
            text = by_lane.get(lane, inventory())
            (self.root / "inventory" / f"{lane}.tsv").write_text(text, encoding="utf-8")
        (self.root / "DECISIONS.md").write_text(decisions, encoding="utf-8")
        self.notices = self.root / "THIRD_PARTY_NOTICES.md"

    def run(self, command, *extra):
        argv = [
            command,
            "--inventory", str(self.root / "inventory"),
            "--decisions", str(self.root / "DECISIONS.md"),
            *extra,
            "--lanes", *LANES,
        ]
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = licenses.main(argv)
        return code, out.getvalue(), err.getvalue()


class LicenseCheck(unittest.TestCase):
    def test_allowed_license_passes(self):
        ws = Workspace(self, backend=inventory(("org.example:lib", "1.0", "Apache-2.0")))
        code, out, _ = ws.run("check")
        self.assertEqual(code, licenses.EXIT_OK, out)
        self.assertIn("backend: 1 dependencies, 0 rejected", out)
        self.assertIn("license-check: ok", out)

    def test_gpl_fails(self):
        ws = Workspace(self, backend=inventory(("org.example:gpl", "1.0", "GPL-3.0-only")))
        code, out, _ = ws.run("check")
        self.assertEqual(code, licenses.EXIT_POLICY)
        self.assertIn("REJECTED backend: org.example:gpl 1.0", out)
        self.assertIn("GPL/AGPL-family", out)

    def test_agpl_fails(self):
        ws = Workspace(self, frontend=inventory(("agpl-pkg", "2.0.0", "AGPL-3.0-or-later")))
        code, out, _ = ws.run("check")
        self.assertEqual(code, licenses.EXIT_POLICY)
        self.assertIn("REJECTED frontend: agpl-pkg", out)

    def test_unlisted_lgpl_fails(self):
        ws = Workspace(self, backend=inventory(("org.example:weak", "1.0", "LGPL-2.1-only")))
        code, out, _ = ws.run("check")
        self.assertEqual(code, licenses.EXIT_POLICY)
        self.assertIn("weak copyleft", out)
        self.assertIn("no approval in DECISIONS.md", out)

    def test_unlisted_mpl_and_epl_fail(self):
        for lic in ("MPL-2.0", "EPL-2.0"):
            with self.subTest(lic=lic):
                ws = Workspace(self, desktop=inventory(("pkg", "1", lic)))
                self.assertEqual(ws.run("check")[0], licenses.EXIT_POLICY)

    def test_listed_lgpl_passes_and_is_reported(self):
        ws = Workspace(
            self,
            decisions=DECISIONS_WITH_APPROVALS,
            backend=inventory(("org.example:weak-core", "1.0", "LGPL-2.1-only")),
        )
        code, out, _ = ws.run("check")
        self.assertEqual(code, licenses.EXIT_OK, out)
        self.assertIn("approved: org.example:weak-core: LGPL-2.1-only approved by #99", out)

    def test_approval_is_per_package_and_per_license(self):
        ws = Workspace(
            self,
            decisions=DECISIONS_WITH_APPROVALS,
            backend=inventory(
                ("org.example:weak-core", "1.0", "LGPL-3.0-only"),  # other license
                ("org.example:other", "1.0", "LGPL-2.1-only"),  # other package
            ),
        )
        code, out, _ = ws.run("check")
        self.assertEqual(code, licenses.EXIT_POLICY)
        self.assertIn("backend: 2 dependencies, 2 rejected", out)

    def test_approvals_section_ends_at_next_heading(self):
        approvals = licenses.parse_approvals(DECISIONS_WITH_APPROVALS)
        self.assertEqual(len(approvals.rows), 3)
        self.assertIsNone(approvals.find("other", "GPL-3.0-only"))

    def test_a_second_approvals_section_is_read_too(self):
        text = DECISIONS_WITH_APPROVALS + "\n### License approvals (more)\n\n| `late` | MPL-2.0 | #7 |\n"
        approvals = licenses.parse_approvals(text)
        self.assertEqual(len(approvals.rows), 4)
        self.assertIsNotNone(approvals.find("late", "MPL-2.0"))

    def test_unrecognised_license_fails(self):
        for lic in ("UNKNOWN", "UNLICENSED", "SEE LICENSE IN LICENSE.md", "Some Custom License"):
            with self.subTest(lic=lic):
                ws = Workspace(self, frontend=inventory(("pkg", "1", lic)))
                code, out, _ = ws.run("check")
                self.assertEqual(code, licenses.EXIT_POLICY)
                self.assertIn("REJECTED frontend: pkg", out)

    def test_fontawesome_needs_the_approval_of_decision_18(self):
        row = ("@fortawesome/fontawesome-free", "7.1.0", "(CC-BY-4.0 AND OFL-1.1 AND MIT)")
        self.assertEqual(Workspace(self, frontend=inventory(row)).run("check")[0], licenses.EXIT_POLICY)
        ws = Workspace(self, decisions=DECISIONS_WITH_APPROVALS, frontend=inventory(row))
        self.assertEqual(ws.run("check")[0], licenses.EXIT_OK)

    def test_skipped_lane_is_reported_and_not_a_failure(self):
        ws = Workspace(self, backend=inventory(skipped="backend/Makefile not present yet"))
        code, out, _ = ws.run("check")
        self.assertEqual(code, licenses.EXIT_OK)
        self.assertIn("backend: skipped (backend/Makefile not present yet)", out)

    def test_exit_code_2_on_unusable_input(self):
        cases = {
            "no header": "name\t1\tMIT\n",
            "empty output": "",
            "two fields": inventory(("only", "1.0")),
            "markup in name": inventory(("pkg`x", "1", "MIT")),
            "bad url": inventory(("pkg", "1", "MIT", "javascript:alert(1)")),
            "conflicting license": inventory(("pkg", "1", "MIT"), ("pkg", "1", "ISC")),
            "skipped with entries": inventory(("pkg", "1", "MIT"), skipped="x"),
        }
        for label, text in cases.items():
            with self.subTest(label):
                code, _, err = Workspace(self, backend=text).run("check")
                self.assertEqual(code, licenses.EXIT_INPUT, err)
                self.assertIn("backend", err)

    def test_missing_inventory_file_is_exit_2(self):
        ws = Workspace(self)
        (ws.root / "inventory" / "desktop.tsv").unlink()
        code, _, err = ws.run("check")
        self.assertEqual(code, licenses.EXIT_INPUT)
        self.assertIn("desktop.tsv", err)

    def test_gpl_can_never_be_approved(self):
        decisions = "### License approvals\n\n| Package | License | Decision |\n| --- | --- | --- |\n| `x` | GPL-3.0-only | #1 |\n"
        code, _, err = Workspace(self, decisions=decisions).run("check")
        self.assertEqual(code, licenses.EXIT_INPUT)
        self.assertIn("can never be approved", err)

    def test_malformed_approval_row_is_exit_2(self):
        decisions = "### License approvals\n\n| `x` | LGPL-2.1-only |\n"
        self.assertEqual(Workspace(self, decisions=decisions).run("check")[0], licenses.EXIT_INPUT)

    def test_a_build_log_in_front_of_the_inventory_is_named_in_the_error(self):
        # GitHub runner of 2026-12-15: `docker compose run` built a missing image and its log went to stdout, so the
        # file did not start with the header. The message must show what it started with, bounded and printable.
        log = "#1 [internal] load build definition from Dockerfile\n#1 DONE 0.0s\n" + inventory(("pkg", "1", "MIT"))
        status, _, err = Workspace(self, backend=log).run("check")
        self.assertEqual(status, licenses.EXIT_INPUT)
        self.assertIn("line 1: '#1 [internal] load build definition from Dockerfile'", err)
        self.assertIn("lines in all", err)
        status, _, err = Workspace(self, backend="\x1b[2K" + "x" * 500 + "\n").run("check")
        self.assertNotIn("\x1b", err)
        self.assertLess(len(err), 600)
        status, _, err = Workspace(self, backend="\n\n").run("check")
        self.assertIn("is nothing", err)

    def test_crlf_inventory_is_accepted(self):
        text = inventory(("pkg", "1", "MIT")).replace("\n", "\r\n")
        self.assertEqual(Workspace(self, backend=text).run("check")[0], licenses.EXIT_OK)

    def test_lane_name_cannot_escape_the_inventory_folder(self):
        with self.assertRaises(licenses.InputError):
            licenses.load_inventories("inventory", ["../etc"])

    def approvals_table(self, license_text):
        return (
            "### License approvals\n\n| Package | License | Decision |\n| --- | --- | --- |\n"
            f"| `x` | {license_text} | #1 |\n"
        )

    def test_free_text_spellings_of_gpl_and_agpl_can_never_be_approved(self):
        spellings = (
            "GPL v3", "GPLv3", "gplv2", "GPL 2.0", "GNU General Public License",
            "gnu general public license v3", "AGPLv3", "AGPL v3", "agpl",
            "GNU Affero General Public License", "MIT OR GPL-3.0-only",
        )
        for spelling in spellings:
            with self.subTest(spelling):
                code, _, err = Workspace(self, decisions=self.approvals_table(spelling)).run("check")
                self.assertEqual(code, licenses.EXIT_INPUT, err)
                self.assertIn("can never be approved", err)

    def test_lgpl_spellings_are_not_mistaken_for_gpl_when_approved(self):
        for spelling in ("LGPL-2.1-only", "LGPLv2.1", "GNU Lesser General Public License v2.1"):
            with self.subTest(spelling):
                approvals = licenses.parse_approvals(self.approvals_table(spelling))
                self.assertEqual(len(approvals.rows), 1)

    def test_free_text_gpl_in_an_inventory_is_rejected_with_a_clear_reason(self):
        for text in ("GPL v3", "GNU General Public License v3", "AGPLv3"):
            with self.subTest(text):
                code, out, _ = Workspace(self, backend=inventory(("pkg", "1", text))).run("check")
                self.assertEqual(code, licenses.EXIT_POLICY)
                self.assertRegex(out, r"reads as GPL/AGPL|GPL/AGPL-family")

    def test_nesting_beyond_the_limit_is_exit_2(self):
        limit = licenses.MAX_DEPTH
        inside = "(" * limit + "MIT" + ")" * limit
        self.assertEqual(Workspace(self, backend=inventory(("pkg", "1", inside))).run("check")[0], licenses.EXIT_OK)
        too_deep = "(" * (limit + 1) + "MIT" + ")" * (limit + 1)
        code, _, err = Workspace(self, backend=inventory(("pkg", "1", too_deep))).run("check")
        self.assertEqual(code, licenses.EXIT_INPUT)
        self.assertIn("nested more than", err)

    def test_thousands_of_parentheses_end_in_exit_2_not_a_traceback(self):
        hostile = "(" * 5000 + "MIT" + ")" * 5000
        code, out, err = Workspace(self, backend=inventory(("pkg", "1", hostile))).run("check")
        self.assertEqual(code, licenses.EXIT_INPUT)
        self.assertNotIn("Traceback", out + err)

    def test_license_text_longer_than_the_limit_is_exit_2(self):
        long_text = "MIT" + " OR MIT" * 200
        code, _, err = Workspace(self, backend=inventory(("pkg", "1", long_text))).run("check")
        self.assertEqual(code, licenses.EXIT_INPUT)
        self.assertIn("longer than", err)

    def test_recursion_error_anywhere_is_exit_2_with_a_short_message(self):
        ws = Workspace(self)
        with mock.patch.object(licenses, "command_check", side_effect=RecursionError):
            code, out, err = ws.run("check")
        self.assertEqual(code, licenses.EXIT_INPUT)
        self.assertEqual(err, "licenses.py: error: input is nested too deeply\n")
        self.assertNotIn("Traceback", out + err)

    def test_control_bidi_and_markup_characters_are_rejected_in_every_cell(self):
        hostile = {
            "bell": "\x07", "escape": "\x1b", "nul": "\x00", "c1 control": "\x85",
            "right-to-left override": "‮", "isolate": "⁦", "left-to-right mark": "‎",
            "zero-width space": "​", "byte order mark": "﻿",
            "line separator": " ", "paragraph separator": " ", "tilde": "~",
            "backtick": "`", "pipe": "|", "angle": "<", "bracket": "[",
        }
        for label, char in hostile.items():
            for cell in range(4):
                row = ["pkg", "1.0", "MIT", "https://example.org/pkg"]
                row[cell] = row[cell] + char
                with self.subTest(character=label, cell=cell):
                    code, _, err = Workspace(self, backend=inventory(tuple(row))).run("check")
                    self.assertEqual(code, licenses.EXIT_INPUT, err)
                    self.assertIn("not allowed", err)

    def test_ordinary_non_ascii_text_is_still_accepted(self):
        row = ("org.example:café", "1.0.0-β", "MIT")
        self.assertEqual(Workspace(self, backend=inventory(row)).run("check")[0], licenses.EXIT_OK)


class Expressions(unittest.TestCase):
    def verdict(self, expression, package="pkg", decisions=DECISIONS_WITHOUT_SECTION):
        dep = licenses.Dependency(package, "1", expression)
        return licenses.evaluate_dependency(dep, licenses.parse_approvals(decisions)).ok

    def test_allowed_ids_ignore_case_and_plus(self):
        for expression in ("MIT", "mit", "Apache-2.0", "BSD-3-Clause", "ISC", "0BSD", "(MIT)", "Apache-2.0+"):
            with self.subTest(expression):
                self.assertTrue(self.verdict(expression))

    def test_or_needs_one_acceptable_branch(self):
        self.assertTrue(self.verdict("MIT OR GPL-3.0-only"))
        self.assertTrue(self.verdict("(GPL-2.0-only OR LGPL-2.1-only OR MIT)"))
        self.assertFalse(self.verdict("GPL-2.0-only OR LGPL-2.1-only"))

    def test_and_needs_every_branch(self):
        self.assertTrue(self.verdict("MIT AND Apache-2.0"))
        self.assertFalse(self.verdict("MIT AND GPL-2.0-only"))

    def test_and_binds_tighter_than_or(self):
        self.assertTrue(self.verdict("MIT OR GPL-2.0-only AND GPL-3.0-only"))
        self.assertFalse(self.verdict("(MIT OR GPL-2.0-only) AND GPL-3.0-only"))

    def test_gpl_with_exception_is_still_gpl(self):
        self.assertFalse(self.verdict("GPL-2.0-only WITH Classpath-exception-2.0"))
        self.assertTrue(self.verdict("MIT OR GPL-2.0-only WITH Classpath-exception-2.0"))

    CP = "GPL-2.0-only WITH Classpath-exception-2.0"
    CP_ROW = "### License approvals\n\n| `azul-zulu-jre-linux` | GPL-2.0-only WITH Classpath-exception-2.0 | #45 |\n"

    def test_classpath_exception_is_allowed_for_the_exactly_listed_package_only(self):
        self.assertTrue(self.verdict(self.CP, "azul-zulu-jre-linux", self.CP_ROW))
        self.assertTrue(self.verdict("gpl-2.0-only   WITH   classpath-exception-2.0", "azul-zulu-jre-linux", self.CP_ROW))
        self.assertFalse(self.verdict("GPL-2.0-only with Classpath-exception-2.0", "azul-zulu-jre-linux", self.CP_ROW))  # operators are upper case
        self.assertFalse(self.verdict(self.CP, "azul-zulu-jre-windows", self.CP_ROW))  # another package
        self.assertFalse(self.verdict(self.CP, "azul-zulu-jre-linux"))  # no approval at all
        self.assertFalse(self.verdict("GPL-2.0-only", "azul-zulu-jre-linux", self.CP_ROW))  # plain GPL stays denied
        self.assertFalse(self.verdict("GPL-3.0-only WITH Classpath-exception-2.0", "azul-zulu-jre-linux", self.CP_ROW))  # not the listed expression
        self.assertFalse(self.verdict("GPL-2.0-only WITH GCC-exception-3.1", "azul-zulu-jre-linux", self.CP_ROW))  # another exception

    def test_known_limit_an_approval_names_the_package_only_not_its_version_or_lane(self):
        # Pinned on purpose (DECISIONS.md #24): a row approves a package name for every version and every lane.
        # The inventories are produced by the lane targets, so the lane controls the names it reports (infra/README.md).
        for version in ("27.0.1.1", "99.0", "0"):
            dep = licenses.Dependency("azul-zulu-jre-linux", version, self.CP)
            self.assertTrue(licenses.evaluate_dependency(dep, licenses.parse_approvals(self.CP_ROW)).ok, version)

    def test_classpath_exception_does_not_make_agpl_or_a_wildcard_approvable(self):
        for row in ("| `x` | AGPL-3.0-only WITH Classpath-exception-2.0 | #1 |", "| `x` | GPL-2.0-only | #1 |",
                    "| `x` | GPL-2.0-only WITH GCC-exception-3.1 | #1 |", "| `*` | GPL-2.0-only WITH Classpath-exception-2.0 | #1 |",
                    "| `azul-*` | GPL-2.0-only WITH Classpath-exception-2.0 | #1 |"):
            with self.subTest(row=row):
                with self.assertRaises(licenses.InputError):
                    licenses.parse_approvals("### License approvals\n\n" + row + "\n")

    def test_the_classpath_approval_travels_through_the_check_and_is_reported(self):
        ws = Workspace(self, decisions=self.CP_ROW, backend=inventory(("azul-zulu-jre-linux", "27.0.1.1", self.CP)))
        status, out, _ = ws.run("check")
        self.assertEqual(status, licenses.EXIT_OK)
        ws = Workspace(self, decisions=self.CP_ROW, backend=inventory(("other-jre", "1", self.CP)))
        self.assertEqual(ws.run("check")[0], licenses.EXIT_POLICY)

    def test_plus_does_not_hide_gpl(self):
        self.assertFalse(self.verdict("GPL-2.0+"))
        self.assertFalse(self.verdict("AGPL-3.0"))
        self.assertFalse(self.verdict("GPL"))

    def test_operators_must_be_upper_case(self):
        for expression in (
            "MIT or GPL-3.0-only", "Apache-2.0 and MIT", "GPL-2.0-only with Classpath-exception-2.0",
            "MIT Or ISC", "(MIT or ISC)",
        ):
            with self.subTest(expression):
                self.assertFalse(self.verdict(expression))
        self.assertTrue(self.verdict("MIT OR ISC"))
        self.assertTrue(self.verdict("MIT AND ISC"))

    def test_lgpl_is_not_mistaken_for_gpl(self):
        self.assertEqual(licenses.classify("LGPL-2.1-only"), "weak-copyleft")
        self.assertEqual(licenses.classify("GPL-2.0-only"), "denied")

    def test_invalid_expressions_fail(self):
        for expression in ("", "MIT OR", "(MIT", "MIT)", "MIT AND AND ISC", "WITH MIT", "MIT WITH"):
            with self.subTest(expression):
                self.assertFalse(self.verdict(expression or " "))


class Notices(unittest.TestCase):
    def sample(self):
        return {
            "backend": inventory(
                ("org.zeta:z", "2.0", "MIT"),
                ("org.alpha:a", "1.0", "Apache-2.0", "https://example.org/a"),
                ("org.alpha:a", "0.9", "Apache-2.0"),
            ),
        }

    def render(self, **by_lane):
        ws = Workspace(self, **by_lane)
        code, out, err = ws.run("notices")
        self.assertEqual(code, licenses.EXIT_OK, err)
        return ws, out

    def test_empty_lanes_say_no_dependencies_yet(self):
        _, out = self.render()
        self.assertIn("# Third-party notices", out)
        for lane in ("Backend", "Frontend", "Desktop"):
            self.assertIn(f"## {lane}\n\nNo dependencies yet.\n", out)

    def test_skipped_lane_says_no_inventory_yet(self):
        _, out = self.render(backend=inventory(skipped="x"))
        self.assertIn("## Backend\n\nNo dependencies yet (this lane has not published", out)

    def test_table_is_sorted_and_deterministic(self):
        ws, first = self.render(**self.sample())
        self.assertEqual(first, ws.run("notices")[1])
        order = [first.index(token) for token in ("org.alpha:a`", "org.zeta:z")]
        self.assertEqual(order, sorted(order))
        self.assertLess(first.index("`0.9`"), first.index("`1.0`"))
        self.assertIn("[`org.alpha:a`](https://example.org/a)", first)
        self.assertIn("3 components.", first)

    def test_output_is_lf_with_one_trailing_newline(self):
        _, out = self.render(**self.sample())
        self.assertNotIn("\r", out)
        self.assertTrue(out.endswith("\n") and not out.endswith("\n\n"))

    def test_no_font_awesome_text_without_the_package(self):
        _, out = self.render(**self.sample())
        self.assertNotIn("Font Awesome", out)

    def test_font_awesome_credit_appears_with_the_package_version(self):
        row = ("@fortawesome/fontawesome-free", "7.1.0", "(CC-BY-4.0 AND OFL-1.1 AND MIT)")
        _, out = self.render(frontend=inventory(row))
        self.assertIn("## Font Awesome Free", out)
        self.assertIn("Font Awesome Free 7.1.0 by @fontawesome - https://fontawesome.com", out)
        self.assertIn("Icons: CC BY 4.0, Fonts: SIL OFL 1.1, Code: MIT License", out)

    def test_font_awesome_is_credited_when_only_a_free_icon_set_is_listed(self):
        row = ("@fortawesome/free-solid-svg-icons", "7.1.0", "(CC-BY-4.0 AND MIT)")
        _, out = self.render(frontend=inventory(row))
        self.assertIn("Font Awesome Free 7.1.0", out)

    def test_markup_in_license_text_is_escaped(self):
        _, out = self.render(backend=inventory(("pkg", "1", "MIT *x*")))
        self.assertIn("MIT \\*x\\*", out)

    def test_validate_prints_nothing(self):
        ws = Workspace(self, **self.sample())
        code, out, _ = ws.run("notices", "--validate")
        self.assertEqual((code, out), (licenses.EXIT_OK, ""))

    def test_notices_check_passes_when_fresh_and_fails_when_stale(self):
        ws = Workspace(self, **self.sample())
        _, generated, _ = ws.run("notices")
        ws.notices.write_text(generated, encoding="utf-8")
        code, out, _ = ws.run("notices-check", "--notices", str(ws.notices))
        self.assertEqual(code, licenses.EXIT_OK, out)
        ws.notices.write_text(generated.replace("MIT", "ISC"), encoding="utf-8")
        code, out, _ = ws.run("notices-check", "--notices", str(ws.notices))
        self.assertEqual(code, licenses.EXIT_POLICY)
        self.assertIn("stale: run `make notices`", out)
        self.assertIn("--- committed", out)

    def test_notices_check_ignores_crlf_from_windows_editors(self):
        ws = Workspace(self, **self.sample())
        _, generated, _ = ws.run("notices")
        ws.notices.write_bytes(generated.replace("\n", "\r\n").encode("utf-8"))
        self.assertEqual(ws.run("notices-check", "--notices", str(ws.notices))[0], licenses.EXIT_OK)

    def test_notices_check_fails_when_the_file_is_missing(self):
        ws = Workspace(self)
        code, _, err = ws.run("notices-check", "--notices", str(ws.root / "missing.md"))
        self.assertEqual(code, licenses.EXIT_INPUT)
        self.assertIn("missing.md", err)


if __name__ == "__main__":
    unittest.main()
