#!/usr/bin/env python3
"""ShipCheck license tooling (task X1).

Reads the dependency inventory each lane prints (format: infra/README.md) and
offers three commands:

  check          fail on GPL/AGPL and on any license that is neither permissive nor
                 approved in DECISIONS.md ("License approvals" table)
  notices        print THIRD_PARTY_NOTICES.md on stdout
  notices-check  fail when the committed THIRD_PARTY_NOTICES.md is stale

Exit codes: 0 ok, 1 policy violation or stale notices, 2 unreadable input.

Standard library only. It never writes a file (the Makefile redirects stdout), never
uses the network and never executes anything it reads. It runs through the
`infra-tools` Compose service (`make license-check`, `make notices`).
"""
from __future__ import annotations

import argparse
import difflib
import fnmatch
import re
import sys
import unicodedata
from dataclasses import dataclass, field
from pathlib import Path

HEADER = "# shipcheck-inventory v1"
EXIT_OK, EXIT_POLICY, EXIT_INPUT = 0, 1, 2

# Licenses accepted without a decision (SPDX ids, lower case). Everything else
# needs an approval row in DECISIONS.md. Extending this list is an infra task.
PERMISSIVE = frozenset(
    """
    mit mit-0 apache-2.0 bsd-1-clause bsd-2-clause bsd-3-clause 0bsd isc unlicense
    cc0-1.0 zlib blueoak-1.0.0 python-2.0 psf-2.0 postgresql bsl-1.0 x11 ncsa curl
    unicode-3.0 unicode-dfs-2016
    """.split()
)
# Never allowed, never approvable: GPL, AGPL and the server-side-public family.
DENIED = re.compile(r"^(a?gpl|sspl)(-|$)")
# Weak copyleft: allowed only for a package approved in DECISIONS.md (decision 13).
WEAK_COPYLEFT = re.compile(r"^(lgpl|mpl|epl|cddl|cpl|eupl|osl|cecill|ms-rl)(-|$)")

# The one GPL-family expression that can be approved (DECISIONS.md #45): GPL-2.0 or GPL-3.0 (never AGPL) with the
# Classpath exception, the terms of the Java runtime that ships with the desktop app, per exact package only.
CLASSPATH_APPROVABLE = re.compile(r"^gpl-[23]\.0(-only|-or-later)? with classpath-exception-2\.0$")
CLASSPATH_EXCEPTION = "classpath-exception-2.0"

# SPDX operators are upper case only: `MIT or GPL-3.0-only` is not a valid expression.
OPERATORS = frozenset({"AND", "OR", "WITH"})
MAX_DEPTH = 16  # parentheses nesting; the parser is recursive
MAX_LICENSE_LENGTH = 512
ID_TOKEN = re.compile(r"^[A-Za-z0-9][A-Za-z0-9.+:_-]*$")
LANE_NAME = re.compile(r"^[a-z][a-z0-9-]*$")
URL = re.compile(r"^https?://[^\s<>()`|\[\]]+$")
# Markup characters that would change how a cell renders in THIRD_PARTY_NOTICES.md.
MARKUP_CHARS = frozenset("`|<>[]~")
# Free-text spellings of the GPL family (`GPL v3`, `GPLv3`, `AGPLv3`, `GNU General Public
# License`); LGPL does not match because `\b` cannot start inside `LGPL`.
GPL_SPELLING = re.compile(r"\b(a?gpl|gnu\s+(affero\s+)?general\s+public)", re.I)


def forbidden_character(value: str) -> str | None:
    """First character of an inventory cell that must not be there, or None.

    Controls, format characters (bidi marks and overrides, zero-width), line and
    paragraph separators, and markup characters. They could hide text from a reviewer
    or change how the notices render.
    """
    for char in value:
        if char in MARKUP_CHARS or unicodedata.category(char) in {"Cc", "Cf", "Zl", "Zp"}:
            return char
    return None

# Font Awesome Free credit required by DECISIONS.md #18. Rendered only when an
# inventory lists the package, so the file never mentions it before F1 adds it.
FONT_AWESOME_NAME = re.compile(
    r"^(@fortawesome/(fontawesome-free|free-[a-z0-9-]+-svg-icons)|font-awesome)$", re.I
)
FONT_AWESOME_TEMPLATE = """\
## Font Awesome Free

Font Awesome Free {version} by @fontawesome - https://fontawesome.com
License - https://fontawesome.com/license/free (Icons: CC BY 4.0, Fonts: SIL OFL 1.1, Code: MIT License)
Copyright Fonticons, Inc.

Icons are licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/), fonts under the SIL Open Font License 1.1 (https://openfontlicense.org/) and code under the MIT License. The attribution comments embedded in the bundled Font Awesome files are kept as they are.
"""


class InputError(Exception):
    """The inventory, DECISIONS.md or the command line is unusable (exit 2)."""


# ---------------------------------------------------------------- inventory


@dataclass(frozen=True)
class Dependency:
    name: str
    version: str
    license: str
    url: str = ""


@dataclass
class Inventory:
    lane: str
    skipped: str = ""
    dependencies: list[Dependency] = field(default_factory=list)


def shown(text: str, limit: int = 80) -> str:
    """A line of a file that failed validation, for an error message: printable characters only, cut at `limit`."""
    text = "".join(c if c.isprintable() else "?" for c in text.strip())
    return repr(text if len(text) <= limit else text[: limit - 1] + "…")


def split_lines(text: str) -> list[str]:
    # Windows `make` writes the skip markers with CRLF; accept both.
    return text.replace("\r\n", "\n").replace("\r", "\n").split("\n")


def parse_inventory(lane: str, text: str) -> Inventory:
    lines = split_lines(text)
    first = next((i for i, line in enumerate(lines) if line.strip()), None)
    if first is None or lines[first].strip() != HEADER:
        found = "nothing" if first is None else f"line {first + 1}: {shown(lines[first])}"
        raise InputError(
            f"{lane}: inventory must start with '{HEADER}' (the lane target printed "
            f"something else, or nothing, on stdout; see infra/README.md); first non-blank line is {found}, "
            f"{len(lines)} lines in all"
        )
    inventory = Inventory(lane)
    seen: dict[tuple[str, str], str] = {}
    for number in range(first + 1, len(lines)):
        raw = lines[number]
        where = f"{lane}: line {number + 1}"
        if not raw.strip():
            continue
        if raw.startswith("#"):
            marker = re.match(r"#\s*skipped:\s*(.*)$", raw)
            if marker:
                inventory.skipped = marker.group(1).strip() or "skipped"
            continue
        # Strip spaces only: str.strip() would also eat U+0085, U+2028 and friends
        # before the forbidden-character check could see them.
        parts = [part.strip(" ") for part in raw.split("\t")]
        if not 3 <= len(parts) <= 4 or not all(parts[:3]):
            raise InputError(f"{where}: expected name<TAB>version<TAB>license[<TAB>url]")
        name, version, lic = parts[:3]
        url = parts[3] if len(parts) == 4 else ""
        for label, value in (("name", name), ("version", version), ("license", lic), ("url", url)):
            bad = forbidden_character(value)
            if bad:
                raise InputError(
                    f"{where}: {label} contains a character that is not allowed (U+{ord(bad):04X})"
                )
        if len(lic) > MAX_LICENSE_LENGTH:
            raise InputError(f"{where}: license is longer than {MAX_LICENSE_LENGTH} characters")
        if url and not URL.match(url):
            raise InputError(f"{where}: url must be an http(s) URL without spaces or markup")
        key = (name, version)
        if key in seen and seen[key] != lic:
            raise InputError(f"{where}: {name} {version} listed with two licenses")
        if key not in seen:
            seen[key] = lic
            inventory.dependencies.append(Dependency(name, version, lic, url))
    if inventory.skipped and inventory.dependencies:
        raise InputError(f"{lane}: a skipped inventory must not list dependencies")
    return inventory


def load_inventories(directory: str, lanes: list[str]) -> list[Inventory]:
    result = []
    for lane in lanes:
        if not LANE_NAME.match(lane):
            raise InputError(f"invalid lane name: {lane!r}")
        path = Path(directory) / f"{lane}.tsv"
        try:
            text = path.read_text(encoding="utf-8")
        except OSError as error:
            raise InputError(
                f"cannot read {path} ({error.strerror}); run through `make`, which "
                "collects the inventory of each lane first"
            ) from error
        result.append(parse_inventory(lane, text))
    return result


# ------------------------------------------------------------- SPDX expression


class ExpressionError(Exception):
    pass


def parse_expression(text: str):
    """SPDX expression to a tree: ('or'|'and', [nodes]) or ('leaf', id, exception).

    Precedence as in SPDX: WITH binds tightest, then AND, then OR.
    """
    tokens = re.findall(r"\(|\)|[^\s()]+", text)
    if not tokens:
        raise ExpressionError("empty license expression")
    position = 0

    def peek():
        return tokens[position] if position < len(tokens) else None

    def advance():
        nonlocal position
        position += 1
        return tokens[position - 1]

    def operator(token):
        return token in OPERATORS

    depth = 0

    def parse_or():
        nodes = [parse_and()]
        while peek() == "OR":
            advance()
            nodes.append(parse_and())
        return nodes[0] if len(nodes) == 1 else ("or", nodes)

    def parse_and():
        nodes = [parse_atom()]
        while peek() == "AND":
            advance()
            nodes.append(parse_atom())
        return nodes[0] if len(nodes) == 1 else ("and", nodes)

    def parse_atom():
        nonlocal depth
        token = peek()
        if token is None:
            raise ExpressionError("expression ends early")
        if token == "(":
            depth += 1
            if depth > MAX_DEPTH:
                # Malformed input rather than a licence verdict: exit 2, not 1.
                raise InputError(f"license expression is nested more than {MAX_DEPTH} levels deep")
            advance()
            node = parse_or()
            if peek() != ")":
                raise ExpressionError("missing closing parenthesis")
            advance()
            depth -= 1
            return node
        if token == ")" or operator(token) or not ID_TOKEN.match(token):
            raise ExpressionError(f"unexpected token {token!r}")
        advance()
        exception = ""
        if peek() == "WITH":
            advance()
            exception = peek() or ""
            if not exception or operator(exception) or not ID_TOKEN.match(exception):
                raise ExpressionError("WITH needs an exception id")
            advance()
        return ("leaf", token, exception)

    tree = parse_or()
    if peek() is not None:
        raise ExpressionError(f"unexpected token {peek()!r}")
    return tree


def normalize_id(identifier: str) -> str:
    identifier = " ".join(identifier.lower().split())
    return identifier[:-1] if identifier.endswith("+") else identifier


def classify(identifier: str) -> str:
    key = normalize_id(identifier)
    if DENIED.match(key) or GPL_SPELLING.search(key):  # also `GPLv3`, `AGPLv3`
        return "denied"
    if key in PERMISSIVE:
        return "allowed"
    if WEAK_COPYLEFT.match(key):
        return "weak-copyleft"
    return "unrecognised"


# ----------------------------------------------------------------- approvals


@dataclass(frozen=True)
class Approval:
    package: str
    license: str
    decision: str


class Approvals:
    def __init__(self, rows: list[Approval]):
        self.rows = rows

    def find(self, package: str, identifier: str) -> Approval | None:
        wanted = normalize_id(identifier)
        for row in self.rows:
            if normalize_id(row.license) == wanted and fnmatch.fnmatchcase(package, row.package):
                return row
        return None


def parse_approvals(text: str) -> Approvals:
    """Read the 'License approvals' table of DECISIONS.md.

    A heading line starting with 'License approvals' opens the section; the rows are
    `| package | SPDX id | decision |` (package may use `*`); the next heading closes it.
    No such section means no approvals.
    """
    rows: list[Approval] = []
    inside = False
    for number, line in enumerate(split_lines(text), 1):
        if re.match(r"^#{2,6}\s+License approvals\b", line, re.I):
            inside = True
            continue
        if not inside:
            continue
        if re.match(r"^#{1,6}\s", line):
            inside = False  # the section ends; a later 'License approvals' heading reopens it
            continue
        stripped = line.strip()
        if not stripped.startswith("|"):
            continue
        cells = [cell.strip().strip("`").strip() for cell in stripped.strip("|").split("|")]
        if all(re.fullmatch(r":?-{3,}:?", cell) for cell in cells):
            continue
        if cells[0].lower() in {"package", "component", "name"}:
            continue
        if len(cells) < 3 or not all(cells[:3]):
            raise InputError(
                f"DECISIONS.md line {number}: a license approval row needs package, license and decision"
            )
        package, lic, decision = cells[:3]
        if CLASSPATH_APPROVABLE.match(normalize_id(lic)):
            if "*" in package or "?" in package or "[" in package:
                raise InputError(f"DECISIONS.md line {number}: {lic} can be approved for one exact package, not for '{package}'")
        elif classify(lic) == "denied" or GPL_SPELLING.search(lic):
            raise InputError(f"DECISIONS.md line {number}: {lic} (GPL/AGPL family) can never be approved")
        rows.append(Approval(package, lic, decision))
    return Approvals(rows)


def load_approvals(path: str) -> Approvals:
    try:
        return parse_approvals(Path(path).read_text(encoding="utf-8"))
    except OSError as error:
        raise InputError(f"cannot read {path} ({error.strerror})") from error


# ---------------------------------------------------------------- evaluation


@dataclass
class Verdict:
    ok: bool
    reasons: list[str] = field(default_factory=list)
    approvals: list[str] = field(default_factory=list)


def evaluate_node(node, package: str, approvals: Approvals) -> Verdict:
    kind = node[0]
    if kind == "leaf":
        identifier = node[1]
        category = classify(identifier)
        if category == "denied" and node[2].lower() == CLASSPATH_EXCEPTION:
            expression = f"{identifier} WITH {node[2]}"
            approval = approvals.find(package, expression) if CLASSPATH_APPROVABLE.match(normalize_id(expression)) else None
            if approval:
                return Verdict(True, approvals=[f"{package}: {expression} approved by {approval.decision}"])
            return Verdict(False, [f"{expression} is allowed only for a package listed with exactly that expression in DECISIONS.md (#45); {package} is not"])
        if category == "allowed":
            return Verdict(True)
        if category == "denied":
            return Verdict(False, [f"{identifier} is GPL/AGPL-family: never allowed (DECISIONS.md #13)"])
        approval = approvals.find(package, identifier)
        if approval:
            return Verdict(True, approvals=[f"{package}: {identifier} approved by {approval.decision}"])
        what = "weak copyleft" if category == "weak-copyleft" else "not a known permissive license"
        return Verdict(False, [f"{identifier} is {what} and {package} has no approval in DECISIONS.md"])
    children = [evaluate_node(child, package, approvals) for child in node[1]]
    if kind == "and":
        failed = [child for child in children if not child.ok]
        if failed:
            return Verdict(False, [reason for child in failed for reason in child.reasons])
        return Verdict(True, approvals=[a for child in children for a in child.approvals])
    passing = [child for child in children if child.ok]  # "or": one acceptable branch is enough
    if passing:
        return min(passing, key=lambda child: len(child.approvals))
    return Verdict(False, ["no acceptable alternative: " + "; ".join(r for c in children for r in c.reasons)])


def evaluate_dependency(dep: Dependency, approvals: Approvals) -> Verdict:
    try:
        tree = parse_expression(dep.license)
    except InputError as error:  # nesting limit: malformed input, not a verdict
        raise InputError(f"{dep.name} {dep.version}: {error}") from error
    except ExpressionError as error:
        if GPL_SPELLING.search(dep.license):
            return Verdict(False, [f"'{dep.license}' reads as GPL/AGPL and is not valid SPDX: never allowed (DECISIONS.md #13)"])
        approval = approvals.find(dep.name, dep.license)
        if approval:
            return Verdict(True, approvals=[f"{dep.name}: '{dep.license}' approved by {approval.decision}"])
        return Verdict(False, [f"'{dep.license}' is not a valid SPDX expression ({error}); fix the lane's mapping"])
    return evaluate_node(tree, dep.name, approvals)


# ------------------------------------------------------------------- notices


def md_text(value: str) -> str:
    return re.sub(r"([\\*_&#])", r"\\\1", value)


def sort_key(dep: Dependency):
    return (dep.name.lower(), dep.name, dep.version)


def render_notices(inventories: list[Inventory]) -> str:
    lanes = ", ".join(inventory.lane for inventory in inventories)
    out = [
        "# Third-party notices",
        "",
        "ShipCheck is released under the MIT License (see `LICENSE`). It uses the third-party "
        "components listed below, each under its own license. The lists come from the "
        f"dependency inventory of each lane ({lanes}).",
        "",
        "This file is generated by `make notices` and checked by `make notices-check`. "
        "Do not edit it by hand.",
        "",
    ]
    font_awesome: list[Dependency] = []
    for inventory in inventories:
        out += [f"## {inventory.lane.capitalize()}", ""]
        if inventory.skipped:
            out += ["No dependencies yet (this lane has not published a dependency inventory).", ""]
            continue
        if not inventory.dependencies:
            out += ["No dependencies yet.", ""]
            continue
        deps = sorted(inventory.dependencies, key=sort_key)
        out += [f"{len(deps)} components.", "", "| Component | Version | License |", "| --- | --- | --- |"]
        for dep in deps:
            name = f"`{dep.name}`"
            if dep.url:
                name = f"[{name}]({dep.url})"
            out.append(f"| {name} | `{dep.version}` | {md_text(dep.license)} |")
            if FONT_AWESOME_NAME.match(dep.name):
                font_awesome.append(dep)
        out.append("")
    if font_awesome:
        primary = sorted(
            font_awesome,
            key=lambda dep: (0 if re.search(r"(fontawesome-free|font-awesome)$", dep.name, re.I) else 1, *sort_key(dep)),
        )[0]
        out += FONT_AWESOME_TEMPLATE.format(version=primary.version).split("\n")
    while out and out[-1] == "":
        out.pop()
    return "\n".join(out) + "\n"


# ------------------------------------------------------------------ commands


def emit(text: str) -> None:
    sys.stdout.write(text)


def command_check(args) -> int:
    approvals = load_approvals(args.decisions)
    inventories = load_inventories(args.inventory, args.lanes)
    rejected = 0
    used: list[str] = []
    for inventory in inventories:
        if inventory.skipped:
            emit(f"license-check: {inventory.lane}: skipped ({inventory.skipped})\n")
            continue
        lane_rejected = 0
        for dep in sorted(inventory.dependencies, key=sort_key):
            verdict = evaluate_dependency(dep, approvals)
            used += verdict.approvals
            if not verdict.ok:
                lane_rejected += 1
                emit(f"  REJECTED {inventory.lane}: {dep.name} {dep.version} [{dep.license}]\n")
                for reason in verdict.reasons:
                    emit(f"    {reason}\n")
        rejected += lane_rejected
        emit(
            f"license-check: {inventory.lane}: {len(inventory.dependencies)} dependencies, "
            f"{lane_rejected} rejected\n"
        )
    for line in sorted(set(used)):
        emit(f"  approved: {line}\n")
    if rejected:
        emit(f"license-check: FAILED, {rejected} dependencies rejected\n")
        return EXIT_POLICY
    emit("license-check: ok\n")
    return EXIT_OK


def command_notices(args) -> int:
    inventories = load_inventories(args.inventory, args.lanes)
    document = render_notices(inventories)
    if not args.validate:
        emit(document)
    return EXIT_OK


def command_notices_check(args) -> int:
    expected = render_notices(load_inventories(args.inventory, args.lanes))
    try:
        actual = Path(args.notices).read_text(encoding="utf-8").replace("\r\n", "\n")
    except OSError as error:
        raise InputError(f"cannot read {args.notices} ({error.strerror})") from error
    if actual == expected:
        emit("notices-check: THIRD_PARTY_NOTICES.md is up to date\n")
        return EXIT_OK
    diff = list(
        difflib.unified_diff(
            actual.splitlines(), expected.splitlines(), "committed", "generated", lineterm="", n=1
        )
    )
    for line in diff[:60]:
        emit(f"{line}\n")
    if len(diff) > 60:
        emit(f"... {len(diff) - 60} more diff lines\n")
    emit("notices-check: THIRD_PARTY_NOTICES.md is stale: run `make notices` and commit it\n")
    return EXIT_POLICY


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="licenses.py", description=__doc__.split("\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    for name in ("check", "notices", "notices-check"):
        sub = commands.add_parser(name)
        sub.add_argument("--inventory", default="infra/inventory", help="folder with <lane>.tsv files")
        sub.add_argument("--decisions", default="DECISIONS.md")
        if name == "notices":
            sub.add_argument("--validate", action="store_true", help="parse everything, print nothing")
        if name == "notices-check":
            sub.add_argument("--notices", default="THIRD_PARTY_NOTICES.md")
        sub.add_argument("--lanes", nargs="+", required=True)
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    handler = {"check": command_check, "notices": command_notices, "notices-check": command_notices_check}
    try:
        return handler[args.command](args)
    except InputError as error:
        print(f"licenses.py: error: {error}", file=sys.stderr)
        return EXIT_INPUT
    except RecursionError:
        # Belt and braces behind MAX_DEPTH: hostile input must end in a clean exit 2.
        print("licenses.py: error: input is nested too deeply", file=sys.stderr)
        return EXIT_INPUT


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")  # LF on every platform
    sys.exit(main())
