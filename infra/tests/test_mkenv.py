"""Tests of infra/scripts/mkenv.py (task X2): `make env` fills the token of .env.example.

The token must reach stdout only (the Makefile redirects that into the untracked .env); every failure
prints nothing on stdout and never the token. Run with `make test-infra`.
"""
import io
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPTS = ROOT / "infra" / "scripts"
sys.path.insert(0, str(SCRIPTS))

import mkenv  # noqa: E402
import preflight  # noqa: E402

FIXED = "F" * 43


def run(template_text, make_token=lambda: FIXED, *extra):
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "template"
        path.write_bytes(template_text if isinstance(template_text, bytes) else template_text.encode("utf-8"))
        out, err = io.BytesIO(), io.StringIO()
        code = mkenv.main([str(path), *extra], out, err, make_token)
    return code, out.getvalue().decode("utf-8"), err.getvalue()


class Rendering(unittest.TestCase):
    def test_the_empty_line_gets_the_token_and_nothing_else_changes(self):
        template = "A=1\n# note\nSHIPCHECK_SESSION_TOKEN=\nB=2\n"
        code, out, err = run(template)
        self.assertEqual((code, err), (0, ""))
        self.assertEqual(out, f"A=1\n# note\nSHIPCHECK_SESSION_TOKEN={FIXED}\nB=2\n")

    def test_line_endings_and_a_missing_final_newline_are_kept(self):
        self.assertEqual(run("X=1\r\nSHIPCHECK_SESSION_TOKEN=\r\nY=2\r\n")[1], f"X=1\r\nSHIPCHECK_SESSION_TOKEN={FIXED}\r\nY=2\r\n")
        self.assertEqual(run("SHIPCHECK_SESSION_TOKEN=")[1], f"SHIPCHECK_SESSION_TOKEN={FIXED}")

    def test_a_commented_line_is_not_the_assignment(self):
        template = "# SHIPCHECK_SESSION_TOKEN=\nSHIPCHECK_SESSION_TOKEN=\n"
        self.assertEqual(run(template)[1], f"# SHIPCHECK_SESSION_TOKEN=\nSHIPCHECK_SESSION_TOKEN={FIXED}\n")

    def test_trailing_blanks_after_the_equal_sign_still_count_as_empty(self):
        self.assertEqual(run("SHIPCHECK_SESSION_TOKEN=  \n")[1], f"SHIPCHECK_SESSION_TOKEN={FIXED}\n")


class Refusals(unittest.TestCase):
    SECRET = "SECRET-value-that-must-not-leak"

    def refused(self, template, *extra):
        code, out, err = run(template, lambda: FIXED, *extra)
        self.assertEqual(code, 1)
        self.assertEqual(out, "", "nothing may reach stdout on a failure")
        for text in (out, err):
            self.assertNotIn(FIXED, text)
            self.assertNotIn(self.SECRET, text)
        return err

    def test_a_template_with_a_value_is_refused_without_showing_it(self):
        err = self.refused(f"SHIPCHECK_SESSION_TOKEN={self.SECRET}\n")
        self.assertIn("is not empty", err)

    def test_no_token_line_is_refused(self):
        self.assertIn("has no SHIPCHECK_SESSION_TOKEN=", self.refused("A=1\n# SHIPCHECK_SESSION_TOKEN=\n"))

    def test_two_token_lines_are_refused(self):
        self.assertIn("2 SHIPCHECK_SESSION_TOKEN= lines", self.refused("SHIPCHECK_SESSION_TOKEN=\nSHIPCHECK_SESSION_TOKEN=\n"))

    def test_a_missing_template_is_a_clean_failure(self):
        out, err = io.BytesIO(), io.StringIO()
        self.assertEqual(mkenv.main(["/no/such/template"], out, err, lambda: FIXED), 1)
        self.assertEqual(out.getvalue(), b"")
        self.assertIn("cannot read the template", err.getvalue())

    def test_a_template_that_is_not_utf8_is_a_clean_failure(self):
        self.refused(b"\xff\xfe SHIPCHECK_SESSION_TOKEN=\n")

    def test_extra_arguments_are_a_usage_error(self):
        out, err = io.BytesIO(), io.StringIO()
        self.assertEqual(mkenv.main(["a", "b"], out, err, lambda: FIXED), 2)
        self.assertEqual(out.getvalue(), b"")


class RealTemplate(unittest.TestCase):
    TEMPLATE = (ROOT / ".env.example").read_text(encoding="utf-8")

    def test_the_committed_template_has_one_empty_token_line(self):
        self.assertEqual([l for l in self.TEMPLATE.splitlines() if l.startswith("SHIPCHECK_SESSION_TOKEN=")], ["SHIPCHECK_SESSION_TOKEN="])

    def test_the_generated_token_passes_the_preflight_rules(self):
        out = io.BytesIO()
        self.assertEqual(mkenv.main([str(ROOT / ".env.example")], out, io.StringIO()), 0)
        text = out.getvalue().decode("utf-8")
        token = re.search(r"(?m)^SHIPCHECK_SESSION_TOKEN=(.*)$", text).group(1)
        self.assertRegex(token, r"[A-Za-z0-9_-]{43,}")
        self.assertEqual(preflight.problems({"SHIPCHECK_SESSION_TOKEN": token}), [])
        # Everything but that one line is a byte-for-byte copy.
        changed = [(a, b) for a, b in zip(self.TEMPLATE.splitlines(), text.splitlines()) if a != b]
        self.assertEqual(len(self.TEMPLATE.splitlines()), len(text.splitlines()))
        self.assertEqual(changed, [("SHIPCHECK_SESSION_TOKEN=", f"SHIPCHECK_SESSION_TOKEN={token}")])

    def test_two_runs_give_two_tokens(self):
        tokens = set()
        for _ in range(3):
            out = io.BytesIO()
            mkenv.main([str(ROOT / ".env.example")], out, io.StringIO())
            tokens.add(re.search(rb"(?m)^SHIPCHECK_SESSION_TOKEN=(.*)$", out.getvalue()).group(1))
        self.assertEqual(len(tokens), 3)

    def test_the_script_in_a_subprocess_writes_only_stdout(self):
        done = subprocess.run(
            [sys.executable, "-I", "-B", str(SCRIPTS / "mkenv.py"), str(ROOT / ".env.example")],
            capture_output=True, timeout=30,
        )
        self.assertEqual(done.returncode, 0)
        self.assertEqual(done.stderr, b"")
        token = re.search(rb"(?m)^SHIPCHECK_SESSION_TOKEN=(.*)$", done.stdout).group(1)
        self.assertGreaterEqual(len(token), 43)


if __name__ == "__main__":
    unittest.main()
