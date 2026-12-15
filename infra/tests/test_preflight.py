"""Tests of infra/scripts/preflight.py (task X2): the environment rules of `make up`.

Negative cases first: an unset or empty token, a token that is too short or has characters the backend
refuses, ports out of range or equal. The token itself must never be printed. Run with `make test-infra`.
"""
import io
import re
import subprocess
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPTS = ROOT / "infra" / "scripts"
sys.path.insert(0, str(SCRIPTS))

import preflight  # noqa: E402

GOOD_TOKEN = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGH"  # 44 characters
assert len(GOOD_TOKEN) >= preflight.TOKEN_MIN_CHARS


def run(env, *argv):
    out, err = io.StringIO(), io.StringIO()
    code = preflight.main(list(argv), env, out, err)
    return code, out.getvalue(), err.getvalue()


class TokenRules(unittest.TestCase):
    def test_a_valid_token_passes(self):
        self.assertEqual(preflight.problems({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN}), [])

    def test_the_boundary_is_43_characters(self):
        self.assertEqual(preflight.problems({"SHIPCHECK_SESSION_TOKEN": "a" * 43}), [])
        self.assertEqual(len(preflight.problems({"SHIPCHECK_SESSION_TOKEN": "a" * 42})), 1)

    def test_base64url_characters_are_all_accepted(self):
        self.assertEqual(preflight.problems({"SHIPCHECK_SESSION_TOKEN": "A_b-9" * 9}), [])

    def test_unset_and_empty_are_refused_with_a_hint_to_generate_one(self):
        for env in ({}, {"SHIPCHECK_SESSION_TOKEN": ""}):
            with self.subTest(env=env):
                found = preflight.problems(env)
                self.assertEqual(len(found), 1)
                self.assertIn("SHIPCHECK_SESSION_TOKEN is not set", found[0])
                self.assertIn("openssl rand -base64 32", found[0])
                self.assertIn("secrets.token_urlsafe(32)", found[0])
                self.assertIn(".env", found[0])

    def test_too_short_says_so_and_the_minimum_but_not_the_length_it_has(self):
        found = preflight.problems({"SHIPCHECK_SESSION_TOKEN": "short"})
        self.assertIn("too short", found[0])
        self.assertIn("at least 43", found[0])
        # Not even the length of the secret is printed.
        for length in (1, 5, 17, 42):
            with self.subTest(length=length):
                message = preflight.problems({"SHIPCHECK_SESSION_TOKEN": "a" * length})[0]
                self.assertNotRegex(message, r"it has|\b%d characters" % length)
                self.assertEqual(message, found[0])

    def test_the_hint_names_make_env(self):
        self.assertIn("`make env`", preflight.problems({})[0])

    def test_characters_outside_base64url_are_refused(self):
        for bad in ("a b", "a+b", "a/b", "a=b", 'a"b', "a'b", "a\nb", "a\tb", "ä", "a.b", "a​b"):
            with self.subTest(character=repr(bad)):
                found = preflight.problems({"SHIPCHECK_SESSION_TOKEN": "x" * 43 + bad})
                self.assertEqual(len(found), 1)
                self.assertIn("outside [A-Za-z0-9_-]", found[0])

    def test_a_token_with_a_trailing_newline_is_refused(self):
        # `fullmatch`, not `match`: a newline at the end must not slip through the alphabet rule.
        self.assertEqual(len(preflight.problems({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN + "\n"})), 1)


class NeverPrintsTheToken(unittest.TestCase):
    SECRET = "SECRETvalue-that-must-not-leak"

    def test_no_output_contains_the_value_in_any_failure(self):
        cases = [
            self.SECRET,  # too short
            self.SECRET + "+" * 20,  # bad character
            "  " + self.SECRET + "  ",  # whitespace
            self.SECRET + "a" * 60 + "=",  # long, bad character
        ]
        for token in cases:
            with self.subTest(length=len(token)):
                code, out, err = run({"SHIPCHECK_SESSION_TOKEN": token, "BACKEND_PORT": "80"})
                self.assertEqual(code, 1)
                for stream in (out, err):
                    self.assertNotIn("SECRETvalue", stream)
                    self.assertNotIn(token.strip(), stream)

    def test_no_output_contains_a_valid_token_either(self):
        code, out, err = run({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN})
        self.assertEqual((code, out), (0, "preflight: ok\n"))
        self.assertEqual(err, "")
        self.assertNotIn(GOOD_TOKEN, out + err)

    def test_the_real_script_in_a_subprocess_prints_nothing_secret(self):
        for token in ("", self.SECRET, GOOD_TOKEN):
            with self.subTest(length=len(token)):
                done = subprocess.run(
                    [sys.executable, "-I", "-B", str(SCRIPTS / "preflight.py")],
                    env={"SHIPCHECK_SESSION_TOKEN": token}, capture_output=True, text=True, timeout=30,
                )
                self.assertEqual(done.returncode, 0 if token == GOOD_TOKEN else 1)
                if token:
                    self.assertNotIn(token, done.stdout + done.stderr)


class PortRules(unittest.TestCase):
    def ports(self, **values):
        return preflight.problems({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN, **values}, frontend="FRONTEND_PORT" in values or False)

    def test_defaults_are_accepted(self):
        self.assertEqual(preflight.problems({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN}, frontend=True), [])

    def test_range_boundaries(self):
        for value in ("1024", "8080", "65535"):
            with self.subTest(value=value):
                self.assertEqual(self.ports(BACKEND_PORT=value), [])
        for value in ("1023", "80", "0", "65536", "99999", "100000"):
            with self.subTest(value=value):
                self.assertEqual(len(self.ports(BACKEND_PORT=value)), 1)

    def test_not_a_plain_number_is_refused(self):
        for value in ("abc", "08080", "-1", "80.0", "8080 ", " 8080", "0x1F90", "８０８０"):
            with self.subTest(value=value):
                found = self.ports(BACKEND_PORT=value)
                self.assertEqual(len(found), 1)
                self.assertIn("BACKEND_PORT must be a whole number", found[0])

    def test_an_empty_value_falls_back_to_the_default(self):
        self.assertEqual(self.ports(BACKEND_PORT=""), [])

    def test_the_frontend_port_is_checked_only_when_the_frontend_is_asked_for(self):
        env = {"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN, "FRONTEND_PORT": "nope"}
        self.assertEqual(preflight.problems(env, frontend=False), [])
        found = preflight.problems(env, frontend=True)
        self.assertEqual(len(found), 1)
        self.assertIn("FRONTEND_PORT", found[0])

    def test_equal_ports_are_refused(self):
        env = {"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN, "BACKEND_PORT": "9000", "FRONTEND_PORT": "9000"}
        self.assertEqual(preflight.problems(env, frontend=False), [])
        self.assertIn("must differ", preflight.problems(env, frontend=True)[0])

    def test_every_problem_is_reported_at_once(self):
        found = preflight.problems({"SHIPCHECK_SESSION_TOKEN": "x", "BACKEND_PORT": "x"})
        self.assertEqual(len(found), 2)


class Command(unittest.TestCase):
    def test_exit_codes(self):
        self.assertEqual(run({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN})[0], 0)
        self.assertEqual(run({})[0], 1)
        self.assertEqual(run({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN}, "--frontend")[0], 0)
        self.assertEqual(run({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN}, "--nope")[0], 2)

    def test_a_failure_says_nothing_was_started(self):
        code, out, err = run({})
        self.assertEqual((code, out), (1, ""))
        self.assertIn("nothing was started", err)

    def test_busy_names_the_variable_and_never_prints_the_token(self):
        for name in ("BACKEND_PORT", "FRONTEND_PORT"):
            with self.subTest(variable=name):
                code, out, err = run({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN}, "--busy", name)
                self.assertEqual((code, out), (1, ""))
                self.assertIn(f"host port of {name} is not available on 127.0.0.1", err)
                self.assertIn("untracked .env", err)
                self.assertIn("Nothing was started", err)
                self.assertNotIn(GOOD_TOKEN, err)

    def test_busy_accepts_only_the_two_port_variables(self):
        for argv in (["--busy"], ["--busy", "SHIPCHECK_SESSION_TOKEN"], ["--busy", "BACKEND_PORT", "x"], ["--busy", ""]):
            with self.subTest(argv=argv):
                self.assertEqual(run({}, *argv)[0], 2)

    def test_up_failed_explains_and_prints_nothing_on_stdout(self):
        code, out, err = run({"SHIPCHECK_SESSION_TOKEN": GOOD_TOKEN}, "--up-failed")
        self.assertEqual((code, out), (1, ""))
        self.assertIn("did not become healthy", err)
        self.assertIn("make down", err)
        self.assertNotIn(GOOD_TOKEN, err)

    def test_up_failed_takes_no_other_argument(self):
        for argv in (["--up-failed", "--frontend"], ["--up-failed", "x"], ["--up-failed", "--busy", "BACKEND_PORT"]):
            with self.subTest(argv=argv):
                self.assertEqual(run({}, *argv)[0], 2)

    def test_the_docker_only_hint_uses_the_pinned_python_image(self):
        compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        pinned = re.search(r"(?m)^  infra-tools:\n(?:    .*\n)*?    image: (\S+)$", compose).group(1)
        self.assertEqual(preflight.HINT_IMAGE, pinned)
        self.assertIn(pinned, preflight.TOKEN_HINT)


if __name__ == "__main__":
    unittest.main()
