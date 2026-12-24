"""The runner scripts of tools/ are shell and cannot be unit tested by running them here, so what a negative check must say is
pinned as text: a check that a thing fails must see the right failure (the exact status or the engine's own message), never any
failure (docs/testing.md, the E27 review)."""

import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.normpath(os.path.join(HERE, "..", "..", "tools"))


def script(name):
    with open(os.path.join(TOOLS, name), encoding="utf-8") as stream:
        return stream.read()


class TheCoverageRunner(unittest.TestCase):
    def test_the_sparse_report_must_exit_exactly_1_and_say_what_the_gate_says(self):
        text = script("run-tests.sh")
        start = text.index("the gate must fail on a run that executes little")
        part = text[start:]
        self.assertIn('[ "$status" != 1 ]', part, "the exit status is exactly 1, not just non-zero")
        self.assertIn("gate: FAILED on", part, "and the gate's own words are in its output")


class TheLevelThreeRunner(unittest.TestCase):
    def setUp(self):
        text = script("run-sdk-tests.sh")
        self.part = text[text.index("a planted syntax error in the seam must fail"):]

    def test_every_planted_error_is_run_through_one_helper_that_rejects_timeouts_and_signals(self):
        self.assertIn("expect_failure()", self.part)
        for status in ["124", "137", "143"]:
            self.assertIn(status, self.part, "the status " + status + " is not a failure of the planted error")
        self.assertIn('-ge 128', self.part, "a terminated process is not a failure of the planted error")

    def test_lint_and_compile_each_see_the_planted_syntax_error_and_the_planted_import_error(self):
        calls = re.findall(r"^expect_failure \"[^\"]*\" (\S+) ", self.part, re.M)
        self.assertEqual(sorted(calls), ["compile-import", "compile-syntax", "lint-import", "lint-syntax"])
        for name in calls:
            self.assertRegex(self.part, r"expect_failure \"[^\"]*\" %s .*renpy\.sh" % name)
        self.assertEqual(self.part.count("was never closed"), 2, "compile names the syntax error as lint does")
        self.assertEqual(self.part.count("No module named 'shipcheck.core.nothing_like_this'"), 2, "and the import error")


class TheReadme(unittest.TestCase):
    def test_level_2_is_said_to_run_the_shared_checks_and_the_scans_and_not_the_rest(self):
        from tests.support import vectors
        text = vectors.read_text(vectors.REPO + "/exporters/renpy/README.md")
        line = [line for line in text.split("\n") if line.startswith("2. **Level 2**")][0]
        for part in ["shared core and conformance checks", "source scans", "parity", "version", "gate", "level 1 only"]:
            self.assertIn(part, line)


if __name__ == "__main__":
    unittest.main()
