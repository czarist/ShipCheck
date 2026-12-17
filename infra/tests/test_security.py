"""Tests of infra/scripts/security.py (task X6): the decisions of the security scanners.

The scanners are Docker tools that need the network or the repository; what is decided from their reports
is plain Python and is tested here against recorded reports (infra/tests/fixtures: the real output of
OSV-Scanner, gitleaks, SpotBugs and ESLint on the made-up input of `make security-selftest`, trimmed) and
against reports built in the test. Nothing here needs the network or Docker. The real scanners are proved
by `make security-selftest`. Run with `make test-infra`.
"""
import contextlib
import io
import json
import re
import subprocess
import sys
import tarfile
import tempfile
import unittest
from datetime import date
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "infra" / "scripts"))

import security  # noqa: E402

FIXTURES = ROOT / "infra" / "tests" / "fixtures"
TODAY = date(2026, 12, 15)
LOCK = "/repo/frontend/package-lock.json"


def run(*argv):
    """(status, stdout, stderr) of `security.py <argv>` with the date fixed."""
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        try:
            status = security.main(list(argv))
        except SystemExit as exit_:
            status = exit_.code
    return status, out.getvalue(), err.getvalue()


class Files:
    """Temporary files for one test."""

    def __init__(self):
        self.directory = tempfile.TemporaryDirectory()
        self.counter = 0

    def write(self, text, suffix=".txt"):
        self.counter += 1
        path = Path(self.directory.name) / f"file{self.counter}{suffix}"
        path.write_text(text, encoding="utf-8", newline="\n")
        return str(path)

    def json(self, value, suffix=".json"):
        return self.write(json.dumps(value), suffix)

    def close(self):
        self.directory.cleanup()


def cells(row):
    """A row of accepted.tsv: (key, expires, reference, reason) covers one finding; with the count after the key
    (key, count, expires, reference, reason) it is taken as it is."""
    return tuple(row) if len(row) == 5 else (row[0], "1") + tuple(row[1:])


class Base(unittest.TestCase):
    def setUp(self):
        self.files = Files()
        self.addCleanup(self.files.close)

    def accepted(self, *rows):
        """An accepted.tsv with the given rows (see `cells`)."""
        return self.files.write("\n".join("\t".join(cells(row)) for row in rows) + "\n", ".tsv")


def package(name, version, groups=(), score=None, ids=None, aliases=None, dev=None, summary="A flaw"):
    """One OSV-Scanner `packages` entry; groups is a list of (id, alias, score)."""
    entry = {"package": {"name": name, "version": version, "ecosystem": "npm"}, "groups": [], "vulnerabilities": []}
    if dev:
        entry["dependency_groups"] = dev
    for advisory, alias, max_severity in groups:
        entry["groups"].append({"ids": [advisory], "aliases": [advisory, alias], "max_severity": max_severity})
        entry["vulnerabilities"].append({"id": advisory, "summary": summary})
    return entry


def osv(*sources):
    """An OSV-Scanner report; each source is (path, [packages])."""
    return {"results": [{"source": {"path": path, "type": "lockfile"}, "packages": packages} for path, packages in sources]}


class Levels(unittest.TestCase):
    def test_a_score_becomes_a_level_at_the_cvss_boundaries(self):
        for score, level in (("0.0", "low"), ("3.9", "low"), ("4.0", "medium"), ("6.9", "medium"), ("7.0", "high"),
                             ("8.9", "high"), ("9.0", "critical"), ("10", "critical"), (" 7.5 ", "high"), (7.5, "high")):
            with self.subTest(score=score):
                self.assertEqual(security.level_from_score(score), level)

    def test_a_missing_or_nonsense_score_has_no_level_and_counts_as_high(self):
        for score in ("", None, "N/A", "11", "-1", "7,5", "nan", "inf"):
            with self.subTest(score=score):
                self.assertIsNone(security.level_from_score(score))
        self.assertEqual(security.rank(None), security.rank("high"))
        self.assertLess(security.rank("medium"), security.rank(None))
        self.assertGreater(security.rank("critical"), security.rank(None))

    def test_a_threshold_must_be_a_known_level(self):
        self.assertEqual(security.parse_level(" High ", "--fail-on"), "high")
        with self.assertRaises(security.InputError):
            security.parse_level("severe", "--fail-on")


class AcceptedFindings(Base):
    ROW = ("GHSA-aaaa-bbbb-cccc", "2027-06-30", "#12", "Only reachable from a test fixture here.")

    def parse(self, *rows):
        return security.parse_accepted("# comment\n\n" + "\n".join("\t".join(cells(r)) for r in rows) + "\n", TODAY)

    def test_a_good_line_is_read(self):
        (entry,) = self.parse(self.ROW)
        self.assertEqual((entry.key, entry.count, entry.expires, entry.reference), ("GHSA-aaaa-bbbb-cccc", 1, date(2027, 6, 30), "#12"))
        (entry,) = self.parse(("spotbugs:SQL_INJECTION_JDBC:a.B", "2", "2027-06-30", "X6 review 2026-12-15", "Two sites were read."))
        self.assertEqual((entry.count, entry.reference), (2, "X6 review 2026-12-15"))

    def test_the_keys_of_the_three_kinds_are_accepted(self):
        keys = ("GHSA-aaaa-bbbb-cccc", "spotbugs:SQL_INJECTION_JDBC:io.shipcheck.backend.model.Outer$Inner",
                "eslint:@microsoft/sdl/no-insecure-url:desktop/src/main/backend/managed.ts")
        self.assertEqual(len(self.parse(*[(k,) + self.ROW[1:] for k in keys])), 3)

    def test_every_malformed_line_is_refused_with_its_number(self):
        bad = {
            "three cells": "a\tb\tc",
            "the four cells of the old format": "GHSA-1234\t2027-01-01\t#1\tA sentence long enough.",
            "a key with a space": "GHSA 1\t1\t2027-01-01\t#1\tA sentence long enough.",
            "no count": "GHSA-1234\t\t2027-01-01\t#1\tA sentence long enough.",
            "a count that is not a number": "GHSA-1234\ttwo\t2027-01-01\t#1\tA sentence long enough.",
            "a count of zero": "GHSA-1234\t0\t2027-01-01\t#1\tA sentence long enough.",
            "a negative count": "GHSA-1234\t-1\t2027-01-01\t#1\tA sentence long enough.",
            "a count that covers everything": "GHSA-1234\t201\t2027-01-01\t#1\tA sentence long enough.",
            "a date that is not one": "GHSA-1234\t1\t15/12/2027\t#1\tA sentence long enough.",
            "forever": "GHSA-1234\t1\t2099-01-01\t#1\tA sentence long enough.",
            "no reference": "GHSA-1234\t1\t2027-01-01\tlater\tA sentence long enough.",
            "a review without a date": "GHSA-1234\t1\t2027-01-01\tX6 review\tA sentence long enough.",
            "no reason": "GHSA-1234\t1\t2027-01-01\t#1\tok",
        }
        for name, line in bad.items():
            with self.subTest(case=name):
                with self.assertRaisesRegex(security.InputError, "line 1"):
                    security.parse_accepted(line + "\n", TODAY)

    def test_a_key_listed_twice_is_refused(self):
        with self.assertRaisesRegex(security.InputError, "twice"):
            self.parse(self.ROW, self.ROW)

    def test_the_last_day_of_the_year_is_allowed(self):
        row = ("GHSA-aaaa-bbbb-cccc", "2027-12-16", "X6", "Looked at it, will be fixed by the next upgrade.")
        self.assertEqual(len(self.parse(row)), 1)  # 366 days after 2026-12-15
        with self.assertRaisesRegex(security.InputError, "at most 366 days"):
            self.parse(("GHSA-aaaa-bbbb-cccc", "2027-12-17", "X6", "Looked at it, will be fixed by the next upgrade."))

    def test_the_file_of_the_repository_is_well_formed_and_every_line_says_which_review_approved_it(self):
        entries = security.parse_accepted((ROOT / "infra" / "security" / "accepted.tsv").read_text(encoding="utf-8"), date.today())
        self.assertTrue(entries)
        for entry in entries:
            with self.subTest(key=entry.key):
                self.assertRegex(entry.reference, r" review \d{4}-\d{2}-\d{2}$")
                self.assertNotIn("proposal", entry.reason.lower())


class Deps(Base):
    def report(self, *sources):
        return self.files.json(osv(*sources))

    def deps(self, report, *extra, expect=((LOCK, "frontend"),)):
        args = ["deps", "--report", report, "--today", TODAY.isoformat()]
        for path, label in expect:
            args += ["--expect", f"{path}={label}"]
        return run(*args, *extra)

    def test_a_clean_scan_passes_and_says_how_much_it_checked(self):
        report = self.report((LOCK, [package("rxjs", "7.8.2"), package("tslib", "2.8.1")]))
        status, out, _ = self.deps(report)
        self.assertEqual(status, 0, out)
        self.assertIn("deps: frontend: 2 packages checked", out)
        self.assertIn("deps: ok: 2 packages, 0 at or above the threshold", out)

    def test_the_recorded_scan_of_the_planted_lockfile_fails_for_the_shipped_and_the_development_package(self):
        status, out, _ = self.deps(str(FIXTURES / "osv-planted.json"), expect=(("/repo/selftest/package-lock.json", "selftest"),))
        self.assertEqual(status, 1, out)
        self.assertRegex(out, r"deps: FAIL selftest lodash@4\.17\.15 GHSA-r5fr-rjxr-66jc \(CVE-2026-4800\) \(shipped\) \[high\]")
        self.assertRegex(out, r"deps: FAIL selftest minimist@1\.2\.0 GHSA-xvch-5gv4-984h \(CVE-2021-44906\) \(dev\) \[critical\]")
        self.assertRegex(out, r"deps: info selftest lodash@4\.17\.15 GHSA-29mw-wpgm-hmr9 .*\[medium\]")  # below the threshold: listed only
        self.assertIn("deps: FAILED: 2 packages, 4 at or above the threshold, 0 of them accepted", out)

    def test_the_selftest_mode_passes_only_when_both_kinds_are_refused(self):
        planted = (("/repo/selftest/package-lock.json", "selftest"),)
        status, out, _ = self.deps(str(FIXTURES / "osv-planted.json"), "--selftest", expect=planted)
        self.assertEqual(status, 0, out)
        self.assertIn("deps: selftest ok", out)
        # A gate that is too lax to refuse the development package does not pass the proof.
        status, out, _ = self.deps(str(FIXTURES / "osv-planted.json"), "--selftest", "--fail-on-dev", "critical", "--fail-on", "critical", expect=planted)
        self.assertEqual(status, 1, out)
        self.assertIn("deps: selftest FAILED", out)

    def test_the_threshold_for_shipped_and_for_development_packages_are_separate(self):
        report = self.report((LOCK, [package("lib", "1.0", [("GHSA-1111-2222-3333", "CVE-2026-1", "8.0")]),
                                     package("tool", "1.0", [("GHSA-4444-5555-6666", "CVE-2026-2", "8.0")], dev=["dev"])]))
        status, out, _ = self.deps(report)  # defaults: shipped >= high, dev >= critical
        self.assertEqual(status, 1)
        self.assertIn("FAIL frontend lib@1.0", out)
        self.assertIn("info frontend tool@1.0", out)
        status, out, _ = self.deps(report, "--fail-on", "critical")
        self.assertEqual(status, 0, out)
        status, out, _ = self.deps(report, "--fail-on", "critical", "--fail-on-dev", "high")
        self.assertEqual(status, 1)
        self.assertIn("FAIL frontend tool@1.0", out)

    def test_a_package_used_by_development_and_something_else_is_shipped(self):
        report = self.report((LOCK, [package("both", "1.0", [("GHSA-1111-2222-3333", "CVE-2026-1", "8.0")], dev=["dev", "optional"])]))
        status, out, _ = self.deps(report)
        self.assertEqual(status, 1)
        self.assertIn("(shipped)", out)

    def test_an_advisory_without_a_score_counts_as_high_and_says_so(self):
        report = self.report((LOCK, [package("odd", "1.0", [("GHSA-1111-2222-3333", "CVE-2026-1", "")])]))
        status, out, _ = self.deps(report)
        self.assertEqual(status, 1)
        self.assertIn("[high (no score)]", out)
        self.assertEqual(self.deps(report, "--fail-on", "critical")[0], 0)

    def test_a_lane_that_was_not_reported_or_has_no_package_fails_closed(self):
        report = self.report((LOCK, [package("rxjs", "7.8.2")]))
        status, out, _ = self.deps(report, expect=((LOCK, "frontend"), ("/repo/desktop/package-lock.json", "desktop")))
        self.assertEqual(status, 1)
        self.assertIn("deps: FAIL desktop: /repo/desktop/package-lock.json was not scanned", out)
        empty = self.report((LOCK, []))
        status, out, _ = self.deps(empty)
        self.assertEqual(status, 1)
        self.assertIn("holds no packages, so nothing was checked", out)

    def test_unusable_input_is_an_error_not_a_pass(self):
        for name, text in (("empty", ""), ("not json", "<html>"), ("no results", "{}"), ("a list", "[]")):
            with self.subTest(case=name):
                status, _, err = self.deps(self.files.write(text, ".json"))
                self.assertEqual(status, 2)
                self.assertIn("security.py: error:", err)
        self.assertEqual(self.deps("/nonexistent/osv.json")[0], 2)
        self.assertEqual(self.deps(self.report((LOCK, [])), "--fail-on", "severe")[0], 2)

    def test_an_acceptance_by_advisory_id_or_alias_lets_the_finding_pass_until_it_expires(self):
        report = self.report((LOCK, [package("lib", "1.0", [("GHSA-1111-2222-3333", "CVE-2026-1", "8.0")])]))
        for key in ("GHSA-1111-2222-3333", "CVE-2026-1"):
            with self.subTest(key=key):
                accepted = self.accepted((key, "2026-12-15", "#12", "Not reachable: only a test uses it."))
                status, out, _ = self.deps(report, "--accepted", accepted)
                self.assertEqual(status, 0, out)  # the last day still counts
                self.assertIn("deps: accepted frontend lib@1.0", out)
                self.assertIn("1 of them accepted", out)
        expired = self.accepted(("GHSA-1111-2222-3333", "2026-12-14", "#12", "Not reachable: only a test uses it."))
        status, out, _ = self.deps(report, "--accepted", expired)
        self.assertEqual(status, 1)
        self.assertIn("its acceptance expired on 2026-12-14", out)

    def test_an_acceptance_covers_the_findings_it_counts_and_a_new_one_of_the_same_kind_fails(self):
        advisory = ("GHSA-1111-2222-3333", "CVE-2026-1", "8.0")
        two = self.report((LOCK, [package("lib", "1.0", [advisory]), package("lib", "2.0", [advisory])]))
        status, out, _ = self.deps(two, "--accepted", self.accepted(("GHSA-1111-2222-3333", "1", "2026-12-15", "#12", "Not reachable: only a test uses it.")))
        self.assertEqual(status, 1)
        self.assertEqual(out.count("deps: FAIL "), 2)  # the count is a limit for the key: both sites fail, none is picked
        self.assertIn("its acceptance covers 1 findings and this run found 2", out)
        status, out, _ = self.deps(two, "--accepted", self.accepted(("GHSA-1111-2222-3333", "2", "2026-12-15", "#12", "Not reachable: only a test uses it.")))
        self.assertEqual(status, 0, out)
        self.assertIn("2 of them accepted", out)
        one = self.report((LOCK, [package("lib", "1.0", [advisory])]))
        status, out, _ = self.deps(one, "--accepted", self.accepted(("GHSA-1111-2222-3333", "2", "2026-12-15", "#12", "Not reachable: only a test uses it.")))
        self.assertEqual(status, 0, out)  # fewer than counted is not a failure, it is a note to lower the count
        self.assertIn("covers 2 findings and only 1 were found; lower its count", out)

    def test_a_vulnerability_that_no_group_names_is_judged_as_one_without_a_score(self):
        entry = package("odd", "1.0")
        entry["vulnerabilities"] = [{"id": "GHSA-7777-8888-9999", "aliases": ["CVE-2026-7"], "summary": "Not in a group"}]
        entry["groups"] = []
        report = self.report((LOCK, [entry]))
        status, out, _ = self.deps(report)
        self.assertEqual(status, 1)
        self.assertIn("deps: FAIL frontend odd@1.0 GHSA-7777-8888-9999 (shipped) [high (no score)], not in any group of the report", out)
        accepted = self.accepted(("CVE-2026-7", "2026-12-15", "#12", "Not reachable: only a test uses it."))
        self.assertEqual(self.deps(report, "--accepted", accepted)[0], 0)
        # A vulnerability that a group already covers is not counted twice.
        covered = package("lib", "1.0", [("GHSA-1111-2222-3333", "CVE-2026-1", "8.0")])
        status, out, _ = self.deps(self.report((LOCK, [covered])))
        self.assertEqual(out.count("deps: FAIL "), 1)

    def test_an_acceptance_that_matches_nothing_is_reported_and_one_for_another_tool_is_not(self):
        report = self.report((LOCK, [package("rxjs", "7.8.2")]))
        accepted = self.accepted(("GHSA-9999-9999-9999", "2027-01-01", "#12", "Leftover from an old upgrade."),
                                 ("spotbugs:REDOS:a.B", "2027-01-01", "X6", "Belongs to the Java analysis."))
        status, out, _ = self.deps(report, "--accepted", accepted)
        self.assertEqual(status, 0)
        self.assertIn("the acceptance of GHSA-9999-9999-9999 matches no finding now", out)
        self.assertNotIn("spotbugs:REDOS", out)

    def test_many_findings_below_the_threshold_are_summarized(self):
        many = [package(f"lib{i}", "1.0", [(f"GHSA-0000-0000-{i:04d}", f"CVE-2026-{i}", "5.0")]) for i in range(security.INFO_LINES + 10)]
        status, out, _ = self.deps(self.report((LOCK, many)))
        self.assertEqual(status, 0)
        self.assertEqual(out.count("deps: info"), security.INFO_LINES)
        self.assertIn("and 10 more findings below the threshold", out)

    def test_text_from_a_report_cannot_forge_a_line_or_a_colour(self):
        hostile = package("evil\nname\x1b[31m", "1.0", [("GHSA-1111-2222-3333", "CVE-2026-1", "8.0")], summary="x\ny\x1b[0m")
        status, out, _ = self.deps(self.report((LOCK, [hostile])))
        self.assertEqual(status, 1)
        self.assertNotIn("\x1b", out)
        self.assertTrue(all(line.startswith("deps:") for line in out.splitlines()), out)


# What gitleaks writes on stderr (recorded from real runs, 2026-12-15).
LOG_HISTORY = "10:34AM INF 21 commits scanned.\n10:34AM INF scanned ~4833239 bytes (4.83 MB) in 6.42s\n10:34AM INF no leaks found\n"
LOG_TREE = "10:34AM INF scanned ~6596436 bytes (6.60 MB) in 1.98s\n10:34AM WRN leaks found: 6\n"
# git refused a repository owned by another user: no commit, no byte, an error, and still "no leaks found" and exit 0.
LOG_REFUSED = '10:46AM ERR error="stderr is not empty"\n10:46AM INF 0 commits scanned.\n10:46AM INF scanned ~0 bytes (0) in 23ms\n10:46AM INF no leaks found\n'


class Secrets(Base):
    def finding(self, rule, path, line=1, secret="REDACTED", commit=""):
        return {"RuleID": rule, "File": path, "StartLine": line, "Secret": secret, "Match": "key = 'REDACTED'", "Commit": commit}

    def secrets(self, findings, mode="history", *extra, log=None):
        log = self.files.write(log if log is not None else (LOG_HISTORY if mode == "history" else LOG_TREE), ".log")
        return run("secrets", "--mode", mode, "--report", self.files.json(findings), "--log", log, *extra)

    def test_a_scan_that_read_nothing_is_not_a_clean_scan(self):
        # What `docker run --user 65534` against a repository owned by uid 1001 printed without safe.directory.
        status, out, _ = self.secrets([], "history", log=LOG_REFUSED)
        self.assertEqual(status, 1)
        self.assertIn('secrets: FAIL gitleaks reported an error: error="stderr is not empty"', out)
        self.assertIn("secrets: FAIL the history scan saw no commit", out)
        self.assertIn("secrets: FAIL the history scan read no byte", out)
        self.assertIn("secrets: FAILED: 0 findings in the history scan", out)

    def test_the_log_is_read_for_the_tree_scan_too_and_a_missing_one_is_an_error(self):
        status, out, _ = self.secrets([], "tree", log="10:34AM INF scanned ~0 bytes (0) in 1ms\n")
        self.assertEqual(status, 1)
        self.assertIn("secrets: FAIL the tree scan read no byte", out)
        self.assertNotIn("commit", out)  # a tree scan has no commits to count
        status, out, _ = self.secrets([], "tree", log="")
        self.assertEqual(status, 1)
        status, _, err = run("secrets", "--mode", "history", "--report", self.files.json([]))
        self.assertEqual(status, 2)
        self.assertIn("--log is required", err)
        status, _, err = run("secrets", "--mode", "history", "--report", self.files.json([]), "--log", "/nonexistent/gitleaks.log")
        self.assertEqual(status, 2)

    def test_a_good_scan_says_how_much_it_read(self):
        status, out, _ = self.secrets([], "history")
        self.assertEqual(status, 0)
        self.assertIn("secrets: gitleaks read 4833239 bytes in 21 commits", out)
        status, out, _ = self.secrets([], "tree")
        self.assertIn("secrets: gitleaks read 6596436 bytes", out)

    def test_no_finding_passes(self):
        status, out, _ = self.secrets([])
        self.assertEqual(status, 0)
        self.assertIn("secrets: ok: 0 findings in the history scan", out)

    def test_any_finding_fails_and_names_the_rule_the_file_and_the_line_but_not_the_secret(self):
        status, out, _ = self.secrets([self.finding("github-pat", "src/a.ts", 7, commit="0123456789abcdef")])
        self.assertEqual(status, 1)
        self.assertIn("secrets: FAIL github-pat in src/a.ts line 7 commit 0123456789a", out)
        self.assertNotIn("key =", out)

    def test_the_recorded_report_of_the_planted_secrets_fails(self):
        log = self.files.write(LOG_TREE, ".log")
        status, out, _ = run("secrets", "--mode", "tree", "--report", str(FIXTURES / "gitleaks-selftest.json"), "--log", log)
        self.assertEqual(status, 1)
        self.assertEqual(out.count("secrets: FAIL "), 3)

    def test_a_report_that_still_holds_a_secret_is_refused(self):
        status, _, err = self.secrets([self.finding("github-pat", "a.ts", secret="ghp_notredacted")])
        self.assertEqual(status, 2)
        self.assertIn("not redacted", err)
        self.assertNotIn("ghp_notredacted", err)

    def test_a_broken_report_is_an_error_not_a_pass(self):
        for name, content in (("empty", ""), ("not json", "oops"), ("an object", "{}"), ("a finding without a file", '[{"RuleID": "x"}]')):
            with self.subTest(case=name):
                status, _, err = run("secrets", "--mode", "history", "--report", self.files.write(content, ".json"), "--log", self.files.write(LOG_HISTORY, ".log"))
                self.assertEqual(status, 2)
                self.assertIn("security.py: error:", err)

    def test_the_scan_of_the_tree_leaves_out_git_ignored_local_files_and_the_history_does_not(self):
        local = [".env", ".env.local", ".idea/workspace.xml", ".vscode/settings.json", "frontend/node_modules/x/index.js",
                 "backend/target/classes/a", "frontend/dist/app.js", "infra/reports/selftest/leak.txt", "desktop/out/main.js"]
        tracked = [".env.example", "config/.env", "src/main.ts", "backend/src/main/resources/application.properties", ".claude/settings.json"]
        findings = [self.finding("generic-api-key", p) for p in local + tracked]
        status, out, _ = self.secrets(findings, "tree")
        self.assertEqual(status, 1)
        for path in tracked:
            self.assertIn(f" in {path} ", out)
        for path in local:
            self.assertNotIn(f" in {path} ", out)
        self.assertIn(f"secrets: {len(local)} findings in local git-ignored files left out of the tree scan", out)
        status, out, _ = self.secrets(findings, "history")
        self.assertEqual(out.count("secrets: FAIL "), len(local) + len(tracked))

    def test_every_pattern_of_the_root_gitignore_is_covered_by_the_local_files_list(self):
        patterns = [line.strip() for line in (ROOT / ".gitignore").read_text(encoding="utf-8").splitlines()
                    if line.strip() and not line.startswith(("#", "!"))]
        skipped = {"*.iml", ".DS_Store", "Thumbs.db", "hs_err_pid*", "*.class", ".vscode/*"}  # no secret, or listed another way
        compiled = [re.compile(p) for p in security.LOCAL_IGNORED]
        self.assertTrue(patterns)
        for pattern in patterns:
            if pattern in skipped:
                continue
            sample = pattern.replace("*", "x") if "*" in pattern else pattern
            sample = sample + "file" if sample.endswith("/") else sample
            if "/" not in pattern.rstrip("/") and not pattern.startswith("."):
                sample = "lane/" + sample  # a bare name matches at any depth
            with self.subTest(pattern=pattern, sample=sample):
                self.assertTrue(any(c.search(sample) for c in compiled), f"{pattern} is ignored by git but a finding in it would fail the tree scan")
        self.assertFalse(any(c.search(".env.example") for c in compiled), ".env.example is tracked and must stay scanned")

    def test_what_a_nested_gitignore_keeps_out_is_left_out_of_the_tree_scan_and_nothing_else(self):
        # desktop/.gitignore has `/build/`: the root list of patterns does not know it, git does (`git ls-files --others --ignored`).
        listing = "desktop/build/\0frontend/.cache/deep/\0notes/local.txt\0"
        ignored = self.files.write(listing, ".txt")
        ours = ["desktop/build/cache/fpm/x.rb", "desktop/build/stage/jre/conf/security/java.security", "frontend/.cache/deep/a/b.js", "notes/local.txt"]
        tracked = ["desktop/src/main.ts", "desktop/builder/x.ts", "frontend/.cache/other.js", "notes/local.txt.bak", "desktop/build-info.json"]
        findings = [self.finding("generic-api-key", path) for path in ours + tracked]
        status, out, _ = self.secrets(findings, "tree", "--ignored", ignored)
        self.assertEqual(status, 1)
        for path in tracked:
            self.assertIn(f" in {path} ", out)  # tracked or untracked-not-ignored: still scanned (a prefix is not a name prefix)
        for path in ours:
            self.assertNotIn(f" in {path} ", out)
        self.assertIn(f"secrets: {len(ours)} findings in local git-ignored files left out of the tree scan", out)
        # Without the list the same findings all fail: the list is the only thing that leaves them out.
        status, out, _ = self.secrets(findings, "tree")
        self.assertEqual(out.count("secrets: FAIL "), len(ours) + len(tracked))
        # The history scan never uses it.
        status, out, _ = self.secrets(findings, "history", "--ignored", ignored)
        self.assertEqual(out.count("secrets: FAIL "), len(ours) + len(tracked))

    def test_a_hostile_ignored_list_cannot_hide_more_than_it_names(self):
        ignored = self.files.write("/etc/\0../frontend/\0a/../b/\0\0", ".txt")
        findings = [self.finding("generic-api-key", path) for path in ("etc/passwd", "frontend/x.ts", "b/x.ts", "/etc/x")]
        status, out, _ = self.secrets(findings, "tree", "--ignored", ignored)
        self.assertEqual(out.count("secrets: FAIL generic-api-key"), 4, out)

    def test_a_file_name_cannot_forge_a_line(self):
        status, out, _ = self.secrets([self.finding("generic-api-key", "a\nsecrets: ok\x1b[0m.ts")])
        self.assertEqual(status, 1)
        self.assertNotIn("\x1b", out)
        self.assertFalse([line for line in out.splitlines() if line.startswith("secrets: ok")], out)


CONFIG = ROOT / "infra" / "security" / "gitleaks.toml"
# A configuration with one allowlist for a rule (one file, one value) and the one for site/ that names no rule.
SYNTHETIC = r"""
[extend]
useDefault = true

[[allowlists]]
description = "site"
paths = ['''^site/''']

[[allowlists]]
description = "a made-up value"
condition = "AND"
targetRules = ["generic-api-key"]
paths = ['''^app/a\.ts$''']
regexes = ['''^fake-value-1$''']
"""
SECOND = r"""
[[allowlists]]
description = "another made-up value"
condition = "AND"
targetRules = ["generic-api-key"]
paths = ['''^app/b\.ts$''']
regexes = ['''^fake-value-2$''']
"""
PLAIN, ALLOWED, IGNORED, UNLISTED ="src/config.txt", "src/allowed.txt", "src/ignored.txt", "desktop/tests/unit/other.test.ts"
GENERIC, PAT = "generic-api-key", "github-pat"
SCAN_LOG = "10:34AM INF scanned ~1551 bytes (1.55 KB) in 61.7ms\n10:34AM WRN leaks found: 5\n"


class SecretSelftest(Base):
    """The planted tree of `make security-selftest` and what each of its scans must report."""

    def selftest(self, mode, findings, config=SYNTHETIC, log=None):
        args = ["secrets", "--selftest", mode, "--report", self.files.json([
            {"RuleID": rule, "File": path, "StartLine": line, "Secret": "REDACTED", "Match": "REDACTED"} for rule, path, line in findings])]
        if mode != "empty":
            args += ["--config", self.files.write(config, ".toml")]
        if log is not None:
            args += ["--log", self.files.write(log, ".log")]
        return run(*args)

    CONTROL = [(PAT, PLAIN, 2), (GENERIC, UNLISTED, 2), (GENERIC, "app/a.ts", 2), (GENERIC, "app/a.ts", 3)]
    REAL = [(PAT, PLAIN, 2), (PAT, ALLOWED, 2), (PAT, IGNORED, 2), (GENERIC, UNLISTED, 2), (GENERIC, "app/a.ts", 3)]

    def test_the_control_scan_must_find_every_plant_and_must_be_silenced_only_by_the_two_silencers(self):
        status, out, _ = self.selftest("control", self.CONTROL)
        self.assertEqual(status, 0, out)
        self.assertIn("secrets: selftest control ok", out)
        # A plant that the rule does not find proves nothing about the scan of the real configuration.
        for missing in self.CONTROL:
            with self.subTest(missing=missing):
                status, out, _ = self.selftest("control", [f for f in self.CONTROL if f != missing])
                self.assertEqual(status, 1)
                self.assertIn(f"secrets: FAIL expected {missing[0]} in {missing[1]} line {missing[2]} and it was not reported", out)
        # The comment and the .gitleaksignore are only a proof when gitleaks honors them by default.
        for loud in ((PAT, ALLOWED, 2), (PAT, IGNORED, 2)):
            with self.subTest(loud=loud):
                status, out, _ = self.selftest("control", self.CONTROL + [loud])
                self.assertEqual(status, 1)
                self.assertIn(f"secrets: FAIL {loud[0]} in {loud[1]} line 2 was reported and must not be", out)

    def test_the_real_scan_must_find_what_the_silencers_hide_and_what_sits_next_to_an_allowlisted_value(self):
        status, out, _ = self.selftest("real", self.REAL)
        self.assertEqual(status, 0, out)
        self.assertIn("secrets: selftest real ok", out)
        # A comment or a .gitleaksignore that silences a finding: the scan is not "cannot be silenced".
        for silenced in ((PAT, ALLOWED, 2), (PAT, IGNORED, 2)):
            with self.subTest(silenced=silenced):
                status, out, _ = self.selftest("real", [f for f in self.REAL if f != silenced])
                self.assertEqual(status, 1)
                self.assertIn(f"secrets: FAIL expected {silenced[0]} in {silenced[1]} line 2 and it was not reported", out)
        # An allowlist that hides the whole file (the other token on line 3 is gone too) is a hole.
        status, out, _ = self.selftest("real", [f for f in self.REAL if f != (GENERIC, "app/a.ts", 3)])
        self.assertEqual(status, 1)
        self.assertIn(f"secrets: FAIL expected {GENERIC} in app/a.ts line 3 and it was not reported", out)
        # An allowlist that does not hide its own value is wrong the other way.
        status, out, _ = self.selftest("real", self.REAL + [(GENERIC, "app/a.ts", 2)])
        self.assertEqual(status, 1)
        self.assertIn(f"secrets: FAIL {GENERIC} in app/a.ts line 2 was reported and must not be", out)

    def test_the_expectations_follow_the_allowlists_of_the_configuration(self):
        self.assertEqual(security.allowlisted_values(SYNTHETIC), [("app/a.ts", "fake-value-1")])
        second = SYNTHETIC + SECOND
        self.assertEqual(security.allowlisted_values(second), [("app/a.ts", "fake-value-1"), ("app/b.ts", "fake-value-2")])
        status, out, _ = self.selftest("control", self.CONTROL, config=second)
        self.assertEqual(status, 1)  # the second allowlist adds two expected findings that this report lacks
        self.assertIn("expected generic-api-key in app/b.ts line 2", out)

    def test_the_selftest_of_the_empty_folder_wants_the_refusal_for_reading_nothing(self):
        status, out, _ = self.selftest("empty", [], log="10:34AM INF scanned ~0 bytes (0) in 1ms\n10:34AM INF no leaks found\n")
        self.assertEqual(status, 0, out)
        self.assertIn("secrets: refused, as the selftest expects: the tree scan read no byte", out)
        self.assertIn("secrets: selftest empty ok", out)
        # Refused for another reason, or not refused at all, or a finding: the proof fails.
        for name, findings, log in (("a scan that read something", [], SCAN_LOG),
                                    ("an error and some bytes", [], '10:46AM ERR error="boom"\n' + SCAN_LOG),
                                    ("a finding", [(PAT, PLAIN, 2)], "10:34AM INF scanned ~0 bytes (0) in 1ms\n")):
            with self.subTest(case=name):
                status, out, _ = self.selftest("empty", findings, log=log)
                self.assertEqual(status, 1, out)
                self.assertIn("secrets: selftest empty FAILED", out)

    def test_the_selftest_arguments_are_checked(self):
        status, _, err = run("secrets", "--report", self.files.json([]), "--log", self.files.write(SCAN_LOG, ".log"))
        self.assertEqual((status, "--mode is required" in err), (2, True))
        status, _, err = run("secrets", "--selftest", "control", "--report", self.files.json([]))
        self.assertEqual((status, "--config is required" in err), (2, True))
        status, _, err = run("secrets", "--selftest", "empty", "--report", self.files.json([]))
        self.assertEqual((status, "--log is required" in err), (2, True))

    def test_the_selftest_report_must_be_redacted_too(self):
        report = self.files.json([{"RuleID": PAT, "File": PLAIN, "StartLine": 2, "Secret": "ghp_notredacted"}])
        status, _, err = run("secrets", "--selftest", "control", "--report", report, "--config", self.files.write(SYNTHETIC, ".toml"))
        self.assertEqual(status, 2)
        self.assertNotIn("ghp_notredacted", err)


class SecretPlant(unittest.TestCase):
    def test_a_value_of_an_allowlist_is_a_literal_and_anything_cleverer_is_refused(self):
        self.assertEqual(security.literal(r"^a\.ts$"), "a.ts")
        self.assertEqual(security.literal("^sk-test-0123$"), "sk-test-0123")
        for pattern in ("a.ts", "^a.ts", "a.ts$", "^a.*$", "^a|b$", "^(a)$", "^[ab]$", "^a+$", r"^.*a\.ts$"):
            with self.subTest(pattern=pattern):
                with self.assertRaises(security.InputError):
                    security.literal(pattern)

    def test_an_allowlist_for_a_rule_must_name_one_file_one_value_and_and(self):
        template = ("[[allowlists]]\n{condition}targetRules = [\"generic-api-key\"]\npaths = [{paths}]\nregexes = [{regexes}]\n")
        good = dict(condition='condition = "AND"\n', paths="'''^a\\.ts$'''", regexes="'''^v1$'''")
        self.assertEqual(security.allowlisted_values(template.format(**good)), [("a.ts", "v1")])
        for name, change in (("the default OR", {"condition": ""}), ("two files", {"paths": "'''^a\\.ts$''', '''^b\\.ts$'''"}),
                             ("no value", {"regexes": ""}), ("a value that is a pattern", {"regexes": "'''^v.*$'''"}),
                             ("a path that is a pattern", {"paths": "'''^src/.*$'''"})):
            with self.subTest(case=name):
                with self.assertRaises(security.InputError):
                    security.allowlisted_values(template.format(**{**good, **change}))
        with self.assertRaises(security.InputError):
            security.allowlisted_values("[[allowlists]\n")

    def test_an_allowlist_may_target_the_match_and_no_other_part(self):
        template = ('[[allowlists]]\ncondition = "AND"\ntargetRules = ["generic-api-key"]\nregexTarget = "{target}"\n'
                    "paths = ['''^a\\.ts$''']\nregexes = ['''^key-1', 'name-2 $''']\n")
        expected = [("a.ts", "key-1', 'name-2 ")]
        self.assertEqual(security.allowlisted_values(template.format(target="match")), expected)
        self.assertEqual(security.allowlisted_values(template.format(target="secret")), expected)
        for target in ("line", "path", "other"):
            with self.subTest(target=target):
                with self.assertRaises(security.InputError):
                    security.allowlisted_values(template.format(target=target))
        # the plant holds the whole match text, then a different token
        lines = security.secret_plant(template.format(target="match"))["a.ts"].splitlines()
        self.assertEqual(lines[1], "  'key-1', 'name-2 | libasound2',")
        self.assertRegex(lines[2], r"^const OTHER_TOKEN = '[A-Za-z0-9]{40}';$")

    def test_the_configuration_of_the_repository_hides_one_value_in_one_file_per_allowlist(self):
        values = security.allowlisted_values(CONFIG.read_text(encoding="utf-8"))
        self.assertEqual(len(values), 19)
        self.assertEqual(len({path for path, _ in values}), 19)  # one entry per file
        self.assertEqual(len(set(values)), 19)  # a made-up value may repeat across files, a (file, value) pair never
        for path, value in values:
            with self.subTest(path=path):
                self.assertNotIn("*", path)
                self.assertGreaterEqual(len(value), 16, "a short value would hide too much")
        # The files and values themselves are proved by the scan of the tree (`make security-secrets`): a value
        # that no longer matches its file is reported there, and the lanes' folders are not visible here.

    def test_the_plant_holds_every_silencer_and_every_allowlisted_value_next_to_a_different_token(self):
        files = security.secret_plant(SYNTHETIC)
        self.assertEqual(sorted(files), sorted([PLAIN, ALLOWED, IGNORED, ".gitleaksignore", UNLISTED, "app/a.ts"]))
        self.assertRegex(files[PLAIN], r'github_token = "ghp_[A-Za-z0-9]{36}"\n')
        self.assertRegex(files[ALLOWED].splitlines()[1], r'github_token = "ghp_[A-Za-z0-9]{36}" # gitleaks:allow$')
        self.assertEqual(files[".gitleaksignore"], f"{IGNORED}:github-pat:2\n")
        self.assertRegex(files[IGNORED].splitlines()[1], r'^github_token = "ghp_[A-Za-z0-9]{36}"$')
        self.assertRegex(files[UNLISTED].splitlines()[1], r"^const TOKEN = '[A-Za-z0-9]{40}';$")
        lines = files["app/a.ts"].splitlines()
        self.assertEqual(lines[1], "const TOKEN = 'fake-value-1';")
        self.assertRegex(lines[2], r"^const OTHER_TOKEN = '[A-Za-z0-9]{40}';$")
        # Every line that the expectations name is the line that was planted.
        control, real = (security.secret_expectations(SYNTHETIC)[m] for m in ("control", "real"))
        self.assertEqual(control[0], {(PAT, PLAIN, 2), (GENERIC, UNLISTED, 2), (GENERIC, "app/a.ts", 2), (GENERIC, "app/a.ts", 3)})
        self.assertEqual(control[1], {(PAT, ALLOWED, 2), (PAT, IGNORED, 2)})
        self.assertEqual(real[0], {(PAT, PLAIN, 2), (PAT, ALLOWED, 2), (PAT, IGNORED, 2), (GENERIC, UNLISTED, 2), (GENERIC, "app/a.ts", 3)})
        self.assertEqual(real[1], {(GENERIC, "app/a.ts", 2)})

    def test_the_plant_is_the_same_on_every_run_and_every_token_differs(self):
        first, second = security.secret_plant(SYNTHETIC), security.secret_plant(SYNTHETIC)
        self.assertEqual(first, second)
        tokens = re.findall(r"ghp_[A-Za-z0-9]{36}|'[A-Za-z0-9]{40}'", "".join(first.values()))
        self.assertEqual(len(tokens), 5)
        self.assertEqual(len(set(tokens)), 5)
        self.assertEqual(security.secret_plant_tar(SYNTHETIC), security.secret_plant_tar(SYNTHETIC))

    def test_nothing_planted_is_a_real_credential_and_the_repository_does_not_hold_the_tokens(self):
        for path, content in security.secret_plant(SYNTHETIC).items():
            if path != ".gitleaksignore":
                self.assertIn("made up for `make security-selftest`", content, path)
        # The tokens are computed, not stored: the script and its tests contain none of them.
        tokens = re.findall(r"ghp_[A-Za-z0-9]{36}|'[A-Za-z0-9]{40}'", "".join(security.secret_plant(SYNTHETIC).values()))
        text = (ROOT / "infra" / "scripts" / "security.py").read_text(encoding="utf-8") + Path(__file__).read_text(encoding="utf-8")
        for token in tokens:
            self.assertNotIn(token.strip("'"), text)

    def test_the_command_writes_a_tar_of_the_tree_on_stdout(self):
        config = Path(tempfile.mkdtemp()) / "gitleaks.toml"
        config.write_text(SYNTHETIC, encoding="utf-8")
        self.addCleanup(lambda: (config.unlink(), config.parent.rmdir()))
        done = subprocess.run([sys.executable, "-I", str(ROOT / "infra" / "scripts" / "security.py"), "plant", "secrets", "--config", str(config)],
                              capture_output=True, check=False)
        self.assertEqual(done.returncode, 0, done.stderr)
        with tarfile.open(fileobj=io.BytesIO(done.stdout)) as archive:
            self.assertEqual(sorted(archive.getnames()), sorted(security.secret_plant(SYNTHETIC)))
            self.assertEqual(archive.extractfile("app/a.ts").read().decode("utf-8"), security.secret_plant(SYNTHETIC)["app/a.ts"])
        self.assertEqual(done.stdout, security.secret_plant_tar(SYNTHETIC))
        missing = subprocess.run([sys.executable, "-I", str(ROOT / "infra" / "scripts" / "security.py"), "plant", "secrets"], capture_output=True, check=False)
        self.assertEqual(missing.returncode, 2)


class SastJava(Base):
    def java(self, report, *extra):
        return run("sast-java", "--report", report, "--today", TODAY.isoformat(), *extra)

    BACKEND = str(FIXTURES / "spotbugs-backend.xml")
    PLANTED = str(FIXTURES / "spotbugs-planted.xml")
    SQL = ("SQL_INJECTION_JDBC", ["io.shipcheck.backend.model.ArtifactRepository", "io.shipcheck.backend.model.FindingRepository",
                                  "io.shipcheck.backend.model.FindingRepository$Filter", "io.shipcheck.backend.model.ProjectRepository",
                                  "io.shipcheck.backend.model.Sql"])

    def test_the_backend_report_has_no_high_priority_bug_but_seven_medium_ones(self):
        status, out, _ = self.java(self.BACKEND, "--fail-on", "high")
        self.assertEqual(status, 0, out)
        self.assertIn("sast-java: ok: 20 findings, 0 at or above the threshold", out)
        status, out, _ = self.java(self.BACKEND, "--fail-on", "medium")
        self.assertEqual(status, 1)
        self.assertEqual(out.count("sast-java: FAIL "), 7)
        self.assertRegex(out, r"sast-java: FAIL backend REDOS io\.shipcheck\.backend\.startup\.EnvironmentValidator:46 \[medium\]")

    def rows(self, artifact_sites=2):
        """One acceptance per class of the recorded report; ArtifactRepository has two sites of the bug in it."""
        rows = [(f"spotbugs:SQL_INJECTION_JDBC:{cls}", str(artifact_sites if cls.endswith(".ArtifactRepository") else 1), "2027-06-30", "X6",
                 "Constant fragments only; values are bound.") for cls in self.SQL[1]]
        rows.append(("spotbugs:REDOS:io.shipcheck.backend.startup.EnvironmentValidator", "1", "2027-06-30", "X6", "Only the operator's variable reaches it."))
        return rows

    def test_each_finding_can_be_accepted_once_and_the_acceptance_names_type_and_class(self):
        rows = self.rows()
        status, out, _ = self.java(self.BACKEND, "--fail-on", "medium", "--accepted", self.accepted(*rows))
        self.assertEqual(status, 0, out)
        self.assertIn("7 of them accepted", out)
        status, out, _ = self.java(self.BACKEND, "--fail-on", "medium", "--accepted", self.accepted(*rows[:-1]))
        self.assertEqual(status, 1)
        self.assertEqual(out.count("sast-java: FAIL "), 1)

    def test_a_second_site_of_an_accepted_bug_in_the_same_class_is_a_new_finding(self):
        # ArtifactRepository carries the bug twice in the recorded report: an acceptance that counted one site
        # does not cover the second, so both fail until somebody has read them again and counted two.
        status, out, _ = self.java(self.BACKEND, "--fail-on", "medium", "--accepted", self.accepted(*self.rows(artifact_sites=1)))
        self.assertEqual(status, 1)
        self.assertEqual(out.count("sast-java: FAIL "), 2)
        self.assertIn("its acceptance covers 1 findings and this run found 2", out)
        # A count that is too high only asks to be lowered.
        status, out, _ = self.java(self.BACKEND, "--fail-on", "medium", "--accepted", self.accepted(*self.rows(artifact_sites=3)))
        self.assertEqual(status, 0, out)
        self.assertIn("covers 3 findings and only 2 were found; lower its count", out)

    def test_the_recorded_report_of_the_planted_class_is_refused_for_each_known_weakness(self):
        status, out, _ = self.java(self.PLANTED, "--fail-on", "medium")
        self.assertEqual(status, 1)
        for bug in ("WEAK_MESSAGE_DIGEST_MD5", "SQL_NONCONSTANT_STRING_PASSED_TO_EXECUTE", "XXE_DOCUMENT", "COMMAND_INJECTION",
                    "SQL_INJECTION_JDBC", "PATH_TRAVERSAL_IN"):
            self.assertIn(f"sast-java: FAIL backend {bug} selftest.Vulnerable", out)
        # At the level of the first lane (high), only the two priority 1 patterns gate.
        status, out, _ = self.java(self.PLANTED, "--fail-on", "high")
        self.assertEqual((status, out.count("sast-java: FAIL ")), (1, 2))

    def test_the_selftest_mode_needs_the_gate_to_fail_and_every_expected_pattern(self):
        expect = [a for bug in ("XXE_DOCUMENT", "COMMAND_INJECTION", "PATH_TRAVERSAL_IN") for a in ("--selftest-expect", bug)]
        self.assertEqual(self.java(self.PLANTED, "--fail-on", "medium", *expect)[0], 0)
        status, out, _ = self.java(self.PLANTED, "--fail-on", "medium", *expect, "--selftest-expect", "LDAP_INJECTION")
        self.assertEqual(status, 1)
        self.assertIn("not refused: LDAP_INJECTION", out)
        status, out, _ = self.java(self.PLANTED, "--fail-on", "critical", "--selftest-expect", "XXE_DOCUMENT")
        self.assertEqual(status, 1)  # a threshold that lets everything through cannot pass the proof

    def test_an_analysis_that_covered_nothing_or_reported_errors_fails_closed(self):
        clean = '<BugCollection><Errors errors="{e}" missingClasses="0"/><FindBugsSummary total_classes="{c}" total_bugs="0"/></BugCollection>'
        self.assertEqual(self.java(self.files.write(clean.format(e=0, c=12)))[0], 0)
        status, out, _ = self.java(self.files.write(clean.format(e=0, c=0)))
        self.assertEqual(status, 1)
        self.assertIn("no class was analyzed", out)
        status, out, _ = self.java(self.files.write(clean.format(e=3, c=12)))
        self.assertEqual(status, 1)
        self.assertIn("reported 3 errors", out)

    def test_classes_that_the_analysis_needed_and_did_not_find_fail_closed(self):
        report = '<BugCollection><Errors errors="0" missingClasses="2"/><FindBugsSummary total_classes="12" total_bugs="0"/></BugCollection>'
        status, out, _ = self.java(self.files.write(report))
        self.assertEqual(status, 1)
        self.assertIn("2 classes that the analysis needed were missing", out)
        bad = '<BugCollection><Errors errors="0" missingClasses="many"/><FindBugsSummary total_classes="12" total_bugs="0"/></BugCollection>'
        self.assertEqual(self.java(self.files.write(bad))[0], 2)

    def test_an_unreadable_report_is_an_error(self):
        for name, text in (("empty", ""), ("not xml", "#1 [internal] load build definition"), ("another document", "<html/>")):
            with self.subTest(case=name):
                status, _, err = self.java(self.files.write(text))
                self.assertEqual(status, 2)
                self.assertIn("security.py: error:", err)

    def test_a_priority_that_is_not_known_counts_as_high(self):
        bug = '<BugInstance type="ODD" priority="0"><Class classname="a.B" primary="true"/></BugInstance>'
        report = f'<BugCollection>{bug}<Errors errors="0"/><FindBugsSummary total_classes="1"/></BugCollection>'
        status, out, _ = self.java(self.files.write(report), "--fail-on", "high")
        self.assertEqual(status, 1)
        self.assertIn("[high (no score)]", out)


class SastTs(Base):
    def ts(self, report, *extra):
        return run("sast-ts", "--report", report, "--today", TODAY.isoformat(), *extra)

    PLANTED = str(FIXTURES / "eslint-planted.json")
    DESKTOP = str(FIXTURES / "eslint-desktop.json")
    ACCEPT_URL = ("eslint:@microsoft/sdl/no-insecure-url:desktop/src/main/backend/managed.ts", "2027-06-30", "X6", "The loopback origin of the local backend.")

    def test_the_recorded_report_of_the_planted_file_is_refused_for_each_known_weakness(self):
        status, out, _ = self.ts(self.PLANTED)
        self.assertEqual(status, 1)
        for rule in ("no-eval", "@microsoft/sdl/no-inner-html", "@microsoft/sdl/no-electron-node-integration", "@microsoft/sdl/no-insecure-random"):
            self.assertIn(f"sast-ts: FAIL selftest-src {rule} selftest-src/planted.ts:", out)

    def test_the_selftest_mode_needs_every_expected_rule(self):
        expect = ["--selftest-expect", "no-eval", "--selftest-expect", "@microsoft/sdl/no-inner-html"]
        self.assertEqual(self.ts(self.PLANTED, *expect)[0], 0)
        status, out, _ = self.ts(self.PLANTED, *expect, "--selftest-expect", "security/detect-child-process")
        self.assertEqual(status, 1)
        self.assertIn("not refused: security/detect-child-process", out)

    def test_the_desktop_report_has_one_error_that_an_acceptance_clears_and_warnings_that_only_gate_at_medium(self):
        status, out, _ = self.ts(self.DESKTOP)
        self.assertEqual(status, 1)
        self.assertEqual(out.count("sast-ts: FAIL "), 1)
        self.assertIn("desktop/src/main/backend/managed.ts:502", out)
        status, out, _ = self.ts(self.DESKTOP, "--accepted", self.accepted(self.ACCEPT_URL))
        self.assertEqual(status, 0, out)
        self.assertIn("1 of them accepted", out)
        status, out, _ = self.ts(self.DESKTOP, "--accepted", self.accepted(self.ACCEPT_URL), "--fail-on", "medium")
        self.assertEqual(status, 1)
        self.assertIn("sast-ts: FAIL desktop security/detect-unsafe-regex", out)

    def test_an_acceptance_for_a_lane_that_was_not_analyzed_is_left_alone_and_a_stale_one_of_a_lane_that_was_is_reported(self):
        report = self.files.json([{"filePath": "/scan/frontend/src/a.ts", "messages": []}])  # LANES=frontend
        stale = ("eslint:no-eval:frontend/src/a.ts", "2027-06-30", "X6", "A leftover of an old fix.")
        status, out, _ = self.ts(report, "--accepted", self.accepted(self.ACCEPT_URL, stale))
        self.assertEqual(status, 0, out)
        self.assertIn("the acceptance of eslint:no-eval:frontend/src/a.ts matches no finding now", out)
        self.assertNotIn("managed.ts", out)

    def test_a_severity_that_is_not_known_counts_as_high(self):
        def report(severity):
            return self.files.json([{"filePath": "/scan/desktop/src/a.ts", "messages": [{"ruleId": "no-eval", "severity": severity, "message": "eval", "line": 3}]}])

        for severity in (0, 3, None, "error"):
            with self.subTest(severity=severity):
                status, out, _ = self.ts(report(severity))
                self.assertEqual(status, 1, out)
                self.assertIn("[high (no score)]", out)
        self.assertEqual(self.ts(report(1))[0], 0)  # a warning is medium: listed, not failing at the default
        self.assertEqual(self.ts(report(1), "--fail-on", "medium")[0], 1)

    def test_a_file_that_cannot_be_parsed_or_an_empty_analysis_fails_closed(self):
        broken = [{"filePath": "/scan/desktop/src/a.ts", "messages": [{"ruleId": None, "fatal": True, "severity": 2, "message": "Parsing error", "line": 1}]}]
        status, out, _ = self.ts(self.files.json(broken))
        self.assertEqual(status, 1)
        self.assertIn("desktop/src/a.ts: Parsing error (a file that cannot be parsed is not checked)", out)
        status, out, _ = self.ts(self.files.json([]))
        self.assertEqual(status, 1)
        self.assertIn("analyzed no file", out)

    def test_a_report_that_is_not_a_list_is_an_error(self):
        status, _, err = self.ts(self.files.json({"results": []}))
        self.assertEqual(status, 2)
        self.assertIn("not a list", err)


class Sbom(Base):
    INVENTORY = "# shipcheck-inventory v1\ncom.fasterxml.jackson.core:jackson-core\t2.21.0\tApache-2.0\thttps://example.org\n# a comment\n\norg.example:my+lib\t1.0-SNAPSHOT\tMIT\n"

    def test_the_inventory_becomes_a_cyclonedx_file_with_one_purl_per_component(self):
        status, out, _ = run("sbom", "--inventory", self.files.write(self.INVENTORY, ".tsv"), "--name", "backend")
        self.assertEqual(status, 0)
        document = json.loads(out)
        self.assertEqual((document["bomFormat"], document["specVersion"]), ("CycloneDX", "1.5"))
        purls = [c["purl"] for c in document["components"]]
        self.assertEqual(purls, ["pkg:maven/com.fasterxml.jackson.core/jackson-core@2.21.0", "pkg:maven/org.example/my%2Blib@1.0-SNAPSHOT"])
        self.assertEqual(document["components"][0]["group"], "com.fasterxml.jackson.core")
        self.assertEqual(document["metadata"]["component"]["name"], "shipcheck-backend")

    def test_the_output_is_deterministic(self):
        path = self.files.write(self.INVENTORY, ".tsv")
        self.assertEqual(run("sbom", "--inventory", path)[1], run("sbom", "--inventory", path)[1])

    def test_a_bad_row_is_shown_bounded_and_without_control_characters(self):
        # GitHub runner of 2026-12-15: line 213 of backend.tsv was not a dependency (the Compose build log); say what it was.
        text = "# shipcheck-inventory v1\na:b\t1.0\tMIT\nDockerfile:12 \x1b[31mwarning\x1b[0m " + "y" * 300 + "\n"
        status, _, err = run("sbom", "--inventory", self.files.write(text, ".tsv"))
        self.assertEqual(status, 2)
        self.assertIn("line 3: expected group:artifact<TAB>version, got 'Dockerfile:12 ?[31mwarning?[0m", err)
        self.assertNotIn("\x1b", err)
        self.assertLess(len(err), 500)

    def test_an_inventory_without_components_or_with_a_bad_row_is_an_error(self):
        for name, text in (("only the header", "# shipcheck-inventory v1\n"), ("skipped marker", "# shipcheck-inventory v1\n# skipped: no manifest\n"),
                           ("no group", "# shipcheck-inventory v1\nlib\t1.0\tMIT\n"), ("no version", "# shipcheck-inventory v1\na:b\t\tMIT\n")):
            with self.subTest(case=name):
                status, _, err = run("sbom", "--inventory", self.files.write(text, ".tsv"))
                self.assertEqual(status, 2)
                self.assertIn("security.py: error:", err)


class Plant(unittest.TestCase):
    def test_the_lockfile_holds_a_shipped_and_a_development_package_with_known_advisories(self):
        document = json.loads(run("plant", "lockfile")[1])
        packages = document["packages"]
        self.assertEqual(packages["node_modules/lodash"]["version"], "4.17.15")
        self.assertNotIn("dev", packages["node_modules/lodash"])
        self.assertTrue(packages["node_modules/minimist"]["dev"])

    def test_the_code_planted_has_the_weaknesses_the_selftest_expects(self):
        java, ts = run("plant", "java")[1], run("plant", "ts")[1]
        for needle in ("DocumentBuilderFactory", "Runtime.getRuntime().exec", "executeQuery(", 'getInstance("MD5")', "new java.io.File("):
            self.assertIn(needle, java)
        for needle in ("eval(input)", ".innerHTML =", "nodeIntegration: true", "Math.random()"):
            self.assertIn(needle, ts)


if __name__ == "__main__":
    unittest.main()
