"""`make env` (task X2): print .env.example with a freshly generated session token.

Runs in the `infra-tools` container (no network, read-only mounts). The root Makefile redirects the
output into the untracked `.env`, so the token reaches that file and nothing else: it is never written
to the terminal, to stderr or to a log. When something is wrong nothing at all is printed on stdout, so
a half-written file cannot be mistaken for a good one. Standard library only.

The template must contain exactly one `SHIPCHECK_SESSION_TOKEN=` line and it must be empty: a template
with a value in it is refused (a committed secret is a bug to fix, not to copy into `.env`).
"""
import secrets
import sys

TEMPLATE = "/repo/.env.example"
VARIABLE = "SHIPCHECK_SESSION_TOKEN="
# 32 random bytes as unpadded base64url: 43 characters of [A-Za-z0-9_-], the minimum of docs/api.md.
TOKEN_BYTES = 32


class TemplateError(Exception):
    pass


def render(text, token):
    """The template with the one empty token line filled in. Every other byte is kept."""
    lines = text.splitlines(keepends=True)
    hits = [i for i, line in enumerate(lines) if line.startswith(VARIABLE)]
    if not hits:
        raise TemplateError(f"the template has no {VARIABLE} line")
    if len(hits) > 1:
        raise TemplateError(f"the template has {len(hits)} {VARIABLE} lines, it must have exactly one")
    index = hits[0]
    line = lines[index]
    if line[len(VARIABLE):].strip() != "":
        raise TemplateError(f"the {VARIABLE} line of the template is not empty (its value is not shown); "
                            "a committed secret must be removed from the template first")
    ending = line[len(line.rstrip("\r\n")):]
    lines[index] = f"{VARIABLE}{token}{ending}"
    return "".join(lines)


def main(argv, out, err, make_token=lambda: secrets.token_urlsafe(TOKEN_BYTES)):
    if len(argv) > 1:
        print("usage: mkenv.py [TEMPLATE]", file=err)
        return 2
    path = argv[0] if argv else TEMPLATE
    try:
        with open(path, "rb") as handle:
            text = handle.read().decode("utf-8")
    except (OSError, UnicodeDecodeError) as error:
        print(f"mkenv: cannot read the template {path}: {type(error).__name__}", file=err)
        return 1
    try:
        rendered = render(text, make_token())
    except TemplateError as error:
        print(f"mkenv: {error}", file=err)
        return 1
    out.write(rendered.encode("utf-8"))
    out.flush()
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:], sys.stdout.buffer, sys.stderr))
