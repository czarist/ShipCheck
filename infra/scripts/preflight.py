"""Environment rules of `make up` (task X2), checked before anything is built or started.

Runs in the `infra-preflight` container (no network, read-only, unprivileged). Compose gives it
the values the backend would get, so it validates what `make up` will really use: the shell
environment first, then `.env`, then `.env.example`. Standard library only.

The session token is never printed, not even in part: problems name the variable and the rule.
"""
import os
import re
import sys

# docs/api.md and backend/README.md: [A-Za-z0-9_-], at least 43 characters (256 bits as base64url).
TOKEN_MIN_CHARS = 43
TOKEN_ALPHABET = re.compile(r"[A-Za-z0-9_-]+")
# Host ports below 1024 need privileges on some systems and are never what a development environment
# wants, so they are refused here. (This is a rule of the integrated environment, not of the backend's
# own SHIPCHECK_PORT, which has its range in backend/README.md.)
PORT_MIN, PORT_MAX = 1024, 65535
# The image of the Docker-only hint; infra/tests/test_preflight.py keeps it equal to infra-tools.
HINT_IMAGE = "python:3.15.3-alpine3.25"

TOKEN_HINT = f"""\
  Simplest: `make env` writes an untracked .env from .env.example with a generated token (it refuses to
  overwrite an existing .env). By hand: generate one locally and keep it in your untracked .env (a local
  .env REPLACES .env.example, so copy the whole file first: cp .env.example .env). With openssl:
      openssl rand -base64 32 | tr '+/' '-_' | tr -d '='
  or with Docker only:
      docker run --rm {HINT_IMAGE} python -c "import secrets; print(secrets.token_urlsafe(32))"
  It can also be exported in the shell for one run. Never commit it; this check never prints it."""


def check_token(env):
    token = env.get("SHIPCHECK_SESSION_TOKEN", "")
    if token == "":
        return [
            "SHIPCHECK_SESSION_TOKEN is not set (or empty). The backend refuses to start without it "
            "(exit 78).\n" + TOKEN_HINT
        ]
    if not TOKEN_ALPHABET.fullmatch(token):
        return [
            "SHIPCHECK_SESSION_TOKEN contains a character outside [A-Za-z0-9_-] (whitespace, quotes, '+', '/' "
            "and '=' are the usual ones). The backend would refuse it (exit 78).\n" + TOKEN_HINT
        ]
    if len(token) < TOKEN_MIN_CHARS:
        return [
            f"SHIPCHECK_SESSION_TOKEN is too short: the backend needs at least {TOKEN_MIN_CHARS} characters "
            "(256 bits as base64url). It would refuse it (exit 78).\n" + TOKEN_HINT
        ]
    return []


def check_port(env, name, default):
    value = env.get(name, "")
    if value == "":
        value = default
    ok = re.fullmatch(r"[1-9][0-9]{0,4}", value) and PORT_MIN <= int(value) <= PORT_MAX
    if not ok:
        return None, f"{name} must be a whole number from {PORT_MIN} to {PORT_MAX} without leading zeros, got '{value}'"
    return int(value), None


def problems(env, frontend=False):
    """Every problem of the environment, as printable text. Empty means ready."""
    found = check_token(env)
    backend_port, error = check_port(env, "BACKEND_PORT", "8080")
    if error:
        found.append(error)
    if frontend:
        frontend_port, error = check_port(env, "FRONTEND_PORT", "4200")
        if error:
            found.append(error)
        elif backend_port is not None and frontend_port == backend_port:
            found.append(f"BACKEND_PORT and FRONTEND_PORT are both {backend_port}; they must differ")
    return found


BUSY_VARIABLES = ("BACKEND_PORT", "FRONTEND_PORT")


def busy(name, err):
    """`make up` calls this when Docker could not bind the host port (the message is Docker's, above it)."""
    print(f"preflight: the host port of {name} is not available on 127.0.0.1 (Docker's message is above). "
          f"Stop what uses it, or set another {name} in your untracked .env. Nothing was started.", file=err)
    return 1


def up_failed(err):
    """`make up` calls this after printing `ps` and the log tails: the stack did not become healthy."""
    print("preflight: the stack did not become healthy (a container exited or the wait time ran out; the state "
          "and the last log lines are above). Usual causes: the backend exited (its exit code and message are in "
          "the log: 78 is a refused SHIPCHECK_* value), the image build failed (its error is above that), or the "
          "first start of the dev server is still installing npm packages (it needs the network once; run "
          "`make up` again). Containers that did start were left for inspection; `make down` removes them.", file=err)
    return 1


def main(argv, env, out, err):
    if len(argv) == 2 and argv[0] == "--busy" and argv[1] in BUSY_VARIABLES:
        return busy(argv[1], err)
    if argv == ["--up-failed"]:
        return up_failed(err)
    unknown = [arg for arg in argv if arg != "--frontend"]
    if unknown:
        print(f"usage: preflight.py [--frontend] | --busy BACKEND_PORT|FRONTEND_PORT | --up-failed; unknown argument: {unknown[0]}", file=err)
        return 2
    found = problems(env, frontend="--frontend" in argv)
    if not found:
        print("preflight: ok", file=out)
        return 0
    print("preflight: the environment is not ready, nothing was started", file=err)
    for text in found:
        print(f"preflight: {text}", file=err)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:], os.environ, sys.stdout, sys.stderr))
