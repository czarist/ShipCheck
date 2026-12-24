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


class TheLintReportCheck(unittest.TestCase):
    """E32 (R1): `lint` exits 0 with the line "The init priority (1000) is not in the -999 to 999 range" for the seam, and the level 3 check
    only looked for the words "lint report" and "Statistics"."""

    def test_the_seam_init_priority_was_out_of_the_range_the_engine_accepts(self):
        from tests.support import vectors
        for name in ["seam.rpy", "ui.rpy"]:
            text = vectors.read_text(vectors.REPO + "/exporters/renpy/shipcheck/" + name)
            for line in text.split("\n"):
                found = re.match(r"^init\s+(-?\d+)\s+python", line)
                if found:
                    self.assertTrue(-999 <= int(found.group(1)) <= 999, name + ": " + line)

    def test_the_lint_report_is_read_for_any_line_that_names_the_plugin_and_the_check_is_shown_red_on_a_planted_priority(self):
        text = script("run-sdk-tests.sh")
        self.assertIn("lint_report_names_plugin()", text)
        self.assertIn("sed -n '/lint report/,/^Statistics/p'", text)
        self.assertIn("lint reported a line that names shipcheck", text)
        self.assertIn("The init priority (1000) is not in the -999 to 999 range", text, "the planted priority must show in the report")
        self.assertIn("s/^init 999 python:/init 1000 python:/", text)
        self.assertIn("planted_priority_seen()", text)
        self.assertIn("[ \"$1\" -eq 0 ] || return 1", text, "a lint that timed out or was killed is no pass")


class TheLevelFourChecker(unittest.TestCase):
    """E27/E28 review: an engine run that timed out or was killed was judged by its log alone."""

    def run_check(self, scenario, status, log):
        import contextlib
        import importlib.util
        import io
        import shutil
        import tempfile
        spec = importlib.util.spec_from_file_location("check_level4", os.path.join(HERE, "..", "engine", "check_level4.py"))
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        base = tempfile.mkdtemp(prefix="shipcheck-l4-")
        try:
            os.makedirs(os.path.join(base, scenario, "out"))
            for name, text in [("status", status), ("engine.log", log), ("result.txt", "")]:
                with open(os.path.join(base, scenario, name), "w", encoding="utf-8") as stream:
                    stream.write(text)
            tree = os.path.normpath(os.path.join(HERE, "..", ".."))
            sink = io.StringIO()
            with contextlib.redirect_stdout(sink):
                code = module.main(["check_level4.py", tree, base, scenario])
            return code, sink.getvalue()
        finally:
            shutil.rmtree(base, ignore_errors=True)

    def test_a_refusal_in_the_log_of_a_run_that_timed_out_is_a_failure(self):
        code, output = self.run_check("wrong", "124", "exporter.switch_invalid: --kinds=performance\n")
        self.assertEqual(code, 1)
        self.assertIn("timed out", output)

    def test_a_run_ended_by_a_signal_is_a_failure(self):
        for status in ["137", "143", "130"]:
            self.assertEqual(self.run_check("wrong", status, "exporter.switch_invalid\n")[0], 1, status)

    def test_a_missing_or_unexpected_status_is_a_failure_and_the_expected_one_passes(self):
        self.assertEqual(self.run_check("wrong", "", "exporter.switch_invalid\n")[0], 1)
        self.assertEqual(self.run_check("wrong", "1", "exporter.switch_invalid\n")[0], 1)
        self.assertEqual(self.run_check("wrong", "0", "exporter.switch_invalid\n")[0], 0)


class TheReadme(unittest.TestCase):
    def test_level_2_is_said_to_run_the_shared_checks_and_the_scans_and_not_the_rest(self):
        from tests.support import vectors
        text = vectors.read_text(vectors.REPO + "/exporters/renpy/README.md")
        line = [line for line in text.split("\n") if line.startswith("2. **Level 2**")][0]
        for part in ["shared core and conformance checks", "source scans", "parity", "version", "gate", "level 1 only"]:
            self.assertIn(part, line)


if __name__ == "__main__":
    unittest.main()
