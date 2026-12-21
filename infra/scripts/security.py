#!/usr/bin/env python3
"""ShipCheck security scanner policy (task X6).

The scanners themselves are tool containers (docker-compose.security.yml); this script is the part
that decides, so the decision is the same on a laptop and in CI and is covered by unit tests with
recorded reports. Commands:

  sbom         turn a lane's dependency inventory (infra/README.md) into a CycloneDX file that
               osv-scanner can read (the resolved Maven tree, which pom.xml alone does not give)
  deps         OSV-Scanner JSON report: fail on a vulnerability at or above a severity
  secrets      gitleaks JSON report: fail on any finding
  sast-java    SpotBugs + Find Security Bugs XML report: fail on a bug at or above a severity
  sast-ts      ESLint JSON report (security rule sets): fail on a finding at or above a severity
  plant        write a made-up vulnerable or secret-bearing input for `make security-selftest`
               (secrets: a tar of the whole planted tree)

Severity scale for every command: low, medium, high, critical. A vulnerability's level comes from the
CVSS base score of its advisory (OSV-Scanner's `max_severity`); an advisory without a score counts as
high, so a missing score can never hide a finding. SpotBugs priority 1, 2, 3 are high, medium, low (Find Security Bugs rates most real
findings medium, so the default threshold for it is medium); ESLint error and warning are high and medium. A secret is always a failure.

A finding can be accepted in infra/security/accepted.tsv: one line with the key, how many findings it
covers, one expiry date (at most a year ahead), the decision or task that approved it and the reason. An
expired line stops working, so every acceptance is looked at again, and a line covers no more findings than
the count it names: when a run finds more (a second site of the same bug in the same class), all of them fail.

The result is "fail closed": a report that cannot be read, a scan that covered none of the expected
inputs and an analysis that reports errors are failures, not passes.

Exit codes: 0 ok, 1 policy violation (also: nothing was scanned), 2 unreadable input.

Standard library only. It never writes a file (the Makefile redirects stdout), never uses the
network, never prints a secret and never executes anything it reads. It runs through the
`infra-tools` Compose service.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import io
import json
import re
import sys
import tarfile
import tomllib
import unicodedata
import urllib.parse
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta, timezone

EXIT_OK, EXIT_POLICY, EXIT_INPUT = 0, 1, 2

SEVERITIES = ("low", "medium", "high", "critical")
UNKNOWN_SEVERITY_AS = "high"
MAX_ACCEPT_DAYS = 366
INFO_LINES = 40

# Local files that .gitignore keeps out of the repository and that a developer machine has (a generated
# .env with a real token, IDE state, build output). Dropped from the scan of the working tree only; the
# scan of the history never uses this list, so a file committed by mistake is still found there.
# infra/tests/test_security.py checks it against the root .gitignore.
LOCAL_IGNORED = [
    r"^\.env$",
    r"^\.env\.(?!example$)",
    r"^\.idea/",
    r"^\.vscode/",
    r"^\.claude/settings\.local\.json$",
    r"(^|/)node_modules/",
    r"^backend/target/",
    r"^frontend/(dist|\.angular)/",
    r"^desktop/(dist|out|release)/",
    r"(^|/)(coverage|e2e-results|test-results|playwright-report|perf-results|tmp)/",
    r"^infra/(reports|inventory)/",
    r"(^|/)__pycache__/",
    r"\.pyc$",
    r"\.(log|pem|key)$",
]


class InputError(Exception):
    pass


def ignored_paths(path: str):
    """(folder prefixes, file names) from `git ls-files -z --others --ignored --exclude-standard --directory`: what git itself
    says every .gitignore (the root one and the nested ones) keeps out of the repository. Tracked files are never listed."""
    prefixes, files = [], set()
    for entry in read_text(path).split("\0"):
        entry = entry.strip("\r\n")
        if not entry or entry.startswith("/") or ".." in entry.split("/"):
            continue
        (prefixes.append(entry) if entry.endswith("/") else files.add(entry))
    return prefixes, files


def is_ignored(file: str, ignored) -> bool:
    prefixes, files = ignored
    return file in files or any(file.startswith(prefix) for prefix in prefixes)


# --- shared helpers -----------------------------------------------------------------------------------


def clean(value: object, limit: int = 160) -> str:
    """Text from a report or a file name, safe for a log line: no control, format or line characters."""
    text = "" if value is None else str(value)
    text = "".join(
        "?" if unicodedata.category(c) in ("Cc", "Cf", "Zl", "Zp") else c for c in text
    ).strip()
    return text if len(text) <= limit else text[: limit - 1] + "…"


def parse_level(name: str, what: str) -> str:
    level = str(name).strip().lower()
    if level not in SEVERITIES:
        raise InputError(f"{what} must be one of {', '.join(SEVERITIES)}, got {clean(name, 40)!r}")
    return level


def rank(level: str | None) -> int:
    return SEVERITIES.index(level or UNKNOWN_SEVERITY_AS)


def level_from_score(score: object) -> str | None:
    """CVSS base score to a level; None when there is no usable number (the caller treats it as high)."""
    try:
        value = float(str(score).strip())
    except ValueError:
        return None
    if not 0 <= value <= 10:
        return None
    if value >= 9.0:
        return "critical"
    if value >= 7.0:
        return "high"
    if value >= 4.0:
        return "medium"
    return "low"


def read_text(path: str) -> str:
    try:
        with open(path, encoding="utf-8") as handle:
            return handle.read()
    except (OSError, UnicodeDecodeError) as error:
        raise InputError(f"cannot read {clean(path)}: {error.__class__.__name__}") from error


def read_json(path: str, what: str):
    text = read_text(path)
    if not text.strip():
        raise InputError(f"{what} is empty: {clean(path)} (the scanner did not write a report)")
    try:
        return json.loads(text)
    except ValueError as error:
        raise InputError(f"{what} is not JSON: {clean(path)}") from error


# --- accepted findings --------------------------------------------------------------------------------


@dataclass(frozen=True)
class Accepted:
    key: str
    count: int
    expires: date
    reference: str
    reason: str


KEY_PATTERN = re.compile(r"^[A-Za-z0-9@:._/+$-]{3,300}$")
REFERENCE_PATTERN = re.compile(r"^(#\d+|[A-Z]\d+)( review \d{4}-\d{2}-\d{2})?$")
MAX_ACCEPT_COUNT = 200


def parse_accepted(text: str, today: date) -> list[Accepted]:
    found: list[Accepted] = []
    for number, line in enumerate(text.splitlines(), 1):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        cells = line.split("\t")
        if len(cells) != 5:
            raise InputError(f"accepted.tsv line {number}: five tab-separated cells needed (key, count, expires, reference, reason)")
        key, count_text, expires, reference, reason = (cell.strip() for cell in cells)
        if not KEY_PATTERN.match(key):
            raise InputError(f"accepted.tsv line {number}: key {clean(key, 40)!r} is not an advisory id, spotbugs:TYPE:class or eslint:rule:path")
        if not count_text.isdigit() or not 1 <= int(count_text) <= MAX_ACCEPT_COUNT:
            raise InputError(f"accepted.tsv line {number}: count is how many findings the line covers, 1 to {MAX_ACCEPT_COUNT}, got {clean(count_text, 20)!r}")
        try:
            expiry = date.fromisoformat(expires)
        except ValueError:
            raise InputError(f"accepted.tsv line {number}: expires must be YYYY-MM-DD, got {clean(expires, 20)!r}") from None
        if expiry > today + timedelta(days=MAX_ACCEPT_DAYS):
            raise InputError(f"accepted.tsv line {number}: an acceptance lasts at most {MAX_ACCEPT_DAYS} days, so it is looked at again")
        if not REFERENCE_PATTERN.match(reference):
            raise InputError(f"accepted.tsv line {number}: reference must be a decision (#12) or a task (X6), and may say when it was reviewed (X6 review 2026-12-15)")
        if len(reason) < 10:
            raise InputError(f"accepted.tsv line {number}: say why, in a sentence")
        found.append(Accepted(key, int(count_text), expiry, reference, reason))
    keys = [a.key for a in found]
    if len(keys) != len(set(keys)):
        raise InputError("accepted.tsv: a key is listed twice")
    return found


def load_accepted(path: str | None, today: date) -> list[Accepted]:
    return parse_accepted(read_text(path), today) if path else []


# --- findings and the verdict -------------------------------------------------------------------------


@dataclass
class Finding:
    scope: str  # lane, or "tree"/"history"
    what: str  # what was found, one line
    where: str  # where, one line
    level: str | None  # None: unknown, counted as UNKNOWN_SEVERITY_AS
    threshold: str  # level from which this finding fails the gate
    keys: list[str] = field(default_factory=list)  # names an acceptance can use
    note: str = ""
    tag: str = ""  # "shipped" or "dev" for a dependency

    @property
    def effective(self) -> str:
        return self.level or UNKNOWN_SEVERITY_AS

    @property
    def gating(self) -> bool:
        return rank(self.level) >= rank(self.threshold)


@dataclass
class Verdict:
    lines: list[str]
    failed: bool
    accepted: int = 0


def judge(tool: str, findings: list[Finding], accepted: list[Accepted], today: date, owns) -> Verdict:
    """One line per finding that gates (or was accepted), a bounded list of the rest, and the status.
    `owns(key)` says which acceptances belong to this tool, so an unused one is reported by its own tool."""
    lines: list[str] = []
    info: list[str] = []
    used: set[str] = set()
    failed = False
    taken = 0
    order = sorted(findings, key=lambda f: (-rank(f.level), f.scope, f.where, f.what))
    # How many findings that gate each accepted key matches in this run: an acceptance covers its count and no more.
    found: dict[str, int] = {}
    for item in findings:
        if item.gating:
            for entry in accepted:
                if entry.key in item.keys:
                    found[entry.key] = found.get(entry.key, 0) + 1
    for item in order:
        label = f"{item.scope} {item.what} {item.where}{' (' + item.tag + ')' if item.tag else ''}".strip()
        level = f"{item.effective}{' (no score)' if item.level is None else ''}"
        if not item.gating:
            info.append(f"{tool}: info {label} [{level}]{item.note}")
            continue
        hit = next((a for a in accepted if a.key in item.keys), None)
        if hit and hit.expires >= today and found[hit.key] <= hit.count:
            used.add(hit.key)
            taken += 1
            lines.append(f"{tool}: accepted {label} [{level}] until {hit.expires} ({hit.reference}: {clean(hit.reason, 80)})")
            continue
        failed = True
        if hit and hit.expires < today:
            used.add(hit.key)
            lines.append(f"{tool}: FAIL {label} [{level}]{item.note}; its acceptance expired on {hit.expires}")
        elif hit:
            used.add(hit.key)
            lines.append(f"{tool}: FAIL {label} [{level}]{item.note}; its acceptance covers {hit.count} findings and this run found {found[hit.key]}: look at it again")
        else:
            lines.append(f"{tool}: FAIL {label} [{level}]{item.note}")
    for entry in accepted:
        if not owns(entry.key):
            continue
        if entry.key not in used:
            lines.append(f"{tool}: note: the acceptance of {entry.key} matches no finding now; remove it from infra/security/accepted.tsv")
        elif entry.expires >= today and found.get(entry.key, 0) < entry.count:
            lines.append(f"{tool}: note: the acceptance of {entry.key} covers {entry.count} findings and only {found.get(entry.key, 0)} were found; lower its count in infra/security/accepted.tsv")
    lines.extend(info[:INFO_LINES])
    if len(info) > INFO_LINES:
        lines.append(f"{tool}: and {len(info) - INFO_LINES} more findings below the threshold")
    return Verdict(lines, failed, taken)


def owns_spotbugs(key: str) -> bool:
    return key.startswith("spotbugs:")


def owns_eslint(key: str) -> bool:
    return key.startswith("eslint:")


def eslint_scope(key: str) -> str:
    """The folder (the lane) that an `eslint:<rule>:<path>` key is about."""
    return key[len("eslint:"):].partition(":")[2].split("/", 1)[0]


def owns_advisory(key: str) -> bool:
    return not key.startswith(("spotbugs:", "eslint:"))


def emit(lines: list[str]) -> None:
    for line in lines:
        print(line)


# --- sbom ---------------------------------------------------------------------------------------------


def command_sbom(args) -> int:
    components = []
    for number, line in enumerate(read_text(args.inventory).splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        cells = line.split("\t")
        if len(cells) < 2 or ":" not in cells[0] or not cells[1].strip():
            raise InputError(f"{clean(args.inventory)} line {number}: expected group:artifact<TAB>version, got {clean(line, 80)!r}")
        group, _, artifact = cells[0].partition(":")
        version = cells[1].strip()
        purl = "pkg:maven/{}/{}@{}".format(*(urllib.parse.quote(part, safe="") for part in (group, artifact, version)))
        components.append({"type": "library", "bom-ref": purl, "group": group, "name": artifact, "version": version, "purl": purl})
    if not components:
        raise InputError(f"{clean(args.inventory)} lists no components, so there is nothing to scan")
    components.sort(key=lambda c: c["purl"])
    document = {
        "bomFormat": "CycloneDX",
        "specVersion": "1.5",
        "version": 1,
        "metadata": {"component": {"type": "application", "name": f"shipcheck-{args.name}"}},
        "components": components,
    }
    print(json.dumps(document, indent=1, sort_keys=True))
    return EXIT_OK


# --- deps ---------------------------------------------------------------------------------------------


def parse_expect(values: list[str]) -> dict[str, str]:
    expected: dict[str, str] = {}
    for value in values:
        path, sep, label = value.rpartition("=")
        if not sep or not path or not label:
            raise InputError(f"--expect needs PATH=LABEL, got {clean(value, 60)!r}")
        expected[path] = label
    return expected


def command_deps(args) -> int:
    today = args.today
    fail_prod = parse_level(args.fail_on, "--fail-on")
    fail_dev = parse_level(args.fail_on_dev, "--fail-on-dev")
    accepted = load_accepted(args.accepted, today)
    expected = parse_expect(args.expect)
    report = read_json(args.report, "the OSV-Scanner report")
    if not isinstance(report, dict) or not isinstance(report.get("results"), list):
        raise InputError("the OSV-Scanner report has no `results` list")

    findings: list[Finding] = []
    counts: dict[str, int] = {}
    problems: list[str] = []
    for result in report["results"]:
        source = (result.get("source") or {}).get("path", "")
        label = expected.get(source, clean(source, 80))
        packages = result.get("packages") or []
        counts[label] = counts.get(label, 0) + len(packages)
        for entry in packages:
            package = entry.get("package") or {}
            groups_of = entry.get("dependency_groups") or []
            development = bool(groups_of) and all(g == "dev" for g in groups_of)
            summaries = {v.get("id"): v.get("summary") for v in entry.get("vulnerabilities") or []}
            covered: set[str] = set()
            for group in entry.get("groups") or []:
                covered.update(str(name) for name in (group.get("ids") or []) + (group.get("aliases") or []))
            # A vulnerability that no group names has no score in the report: it still counts, as an unscored one.
            for vulnerability in entry.get("vulnerabilities") or []:
                names = [clean(n, 60) for n in [vulnerability.get("id")] + list(vulnerability.get("aliases") or []) if n]
                if covered.intersection(names):
                    continue
                findings.append(
                    Finding(
                        scope=label,
                        what=f"{clean(package.get('name'), 80)}@{clean(package.get('version'), 40)}",
                        where=names[0] if names else "unknown advisory",
                        tag="dev" if development else "shipped",
                        level=None,
                        threshold=fail_dev if development else fail_prod,
                        keys=names,
                        note=f", not in any group of the report: {clean(vulnerability.get('summary'), 90)}",
                    )
                )
            for group in entry.get("groups") or []:
                ids = [clean(i, 60) for i in group.get("ids") or []]
                aliases = [clean(a, 60) for a in group.get("aliases") or []]
                first = ids[0] if ids else (aliases[0] if aliases else "unknown advisory")
                cves = [a for a in aliases if a.startswith("CVE-")]
                score = group.get("max_severity")
                level = level_from_score(score)
                findings.append(
                    Finding(
                        scope=label,
                        what=f"{clean(package.get('name'), 80)}@{clean(package.get('version'), 40)}",
                        where=f"{first}{' (' + ', '.join(cves[:2]) + ')' if cves else ''}",
                        tag="dev" if development else "shipped",
                        level=level,
                        threshold=fail_dev if development else fail_prod,
                        keys=ids + aliases,
                        note=f", score {clean(score, 8)}: {clean(summaries.get(group.get('ids', [''])[0]), 90)}" if score else "",
                    )
                )
    for path, label in expected.items():
        if label not in counts:
            problems.append(f"deps: FAIL {label}: {path} was not scanned (a lane that is scanned must be reported even when clean)")
        elif counts[label] == 0:
            problems.append(f"deps: FAIL {label}: {path} holds no packages, so nothing was checked")

    verdict = judge("deps", findings, accepted, today, owns_advisory)
    total = sum(counts.values())
    header = [f"deps: {label}: {count} packages checked" for label, count in sorted(counts.items())]
    header.append(f"deps: thresholds: shipped >= {fail_prod}, development-only >= {fail_dev}; advisories without a score count as {UNKNOWN_SEVERITY_AS}")
    failed = verdict.failed or bool(problems)
    if args.selftest:
        shipped = any(f.gating and f.tag == "shipped" for f in findings)
        development = any(f.gating and f.tag == "dev" for f in findings)
        ok = shipped and development and not problems
        emit(header + problems + verdict.lines)
        print(f"deps: selftest {'ok' if ok else 'FAILED'}: the planted lockfile {'is' if ok else 'must be'} refused for a shipped and a development-only vulnerability")
        return EXIT_OK if ok else EXIT_POLICY
    emit(header + problems + verdict.lines)
    print(f"deps: {'FAILED' if failed else 'ok'}: {total} packages, {sum(1 for f in findings if f.gating)} at or above the threshold, {verdict.accepted} of them accepted")
    return EXIT_POLICY if failed else EXIT_OK


# --- secrets ------------------------------------------------------------------------------------------


GITLEAKS_LINE = re.compile(r"^\d{1,2}:\d{2}(?:AM|PM) (INF|WRN|ERR|FTL|DBG) (.*)$")


def check_gitleaks_log(path: str, mode: str) -> tuple[str, list[str]]:
    """What gitleaks says on stderr and its exit status and report do not: it exits 0 with `[]` and "no leaks
    found" when git refuses the repository (another owner than the container's user, a missing safe.directory)
    or when nothing was there to read. A scan that read nothing is not a clean scan."""
    text = read_text(path)
    problems: list[str] = []
    for line in text.splitlines():
        match = GITLEAKS_LINE.match(line)
        if match and match.group(1) in ("ERR", "FTL"):
            problems.append(f"secrets: FAIL gitleaks reported an error: {clean(match.group(2), 120)}")
    commits = [int(n) for n in re.findall(r"(\d+) commits scanned", text)]
    sizes = [int(n) for n in re.findall(r"scanned ~(\d+) bytes", text)]
    if mode == "history" and (not commits or commits[-1] < 1):
        problems.append("secrets: FAIL the history scan saw no commit (git refused the repository or it has no history), so nothing was checked")
    if not sizes or sizes[-1] < 1:
        problems.append(f"secrets: FAIL the {mode} scan read no byte, so nothing was checked")
    summary = f"secrets: gitleaks read {sizes[-1] if sizes else 0} bytes" + (f" in {commits[-1] if commits else 0} commits" if mode == "history" else "")
    return summary, problems


# --- the secret selftest: what is planted and what each run must report ----------------------------------
# `make security-selftest` plants made-up secrets in a throwaway tree and scans it twice with the real gitleaks:
#   control  the defaults (no configuration, `gitleaks:allow` and .gitleaksignore honored): proves that each
#            plant is found by its rule and that the two silencers are well formed, so they WOULD silence it;
#   real     the flags and configuration of `make security`: the silencers must not work, the value-anchored
#            allowlists must hide exactly their one value, and a different secret in the same file must be found.

SELFTEST_PLAIN = "src/config.txt"
SELFTEST_ALLOW_COMMENT = "src/allowed.txt"
SELFTEST_IGNORED = "src/ignored.txt"
SELFTEST_IGNORE_FILE = ".gitleaksignore"
SELFTEST_UNLISTED = "desktop/tests/unit/other.test.ts"
SELFTEST_NOTE = "made up for `make security-selftest`, not a credential"
SELFTEST_SEED = "x6-1"


def literal(pattern: str) -> str:
    """The text that an allowlist pattern of the form ^literal$ matches; anything cleverer is refused."""
    if not (pattern.startswith("^") and pattern.endswith("$")):
        raise InputError(f"gitleaks.toml: {clean(pattern, 60)!r} is not anchored with ^ and $")
    inner = pattern[1:-1]
    if re.search(r"(?<!\\)[.*+?|()\[\]{}^$]", inner):
        raise InputError(f"gitleaks.toml: {clean(pattern, 60)!r} is not a literal (escape every special character)")
    return re.sub(r"\\(.)", r"\1", inner)


def allowlisted_entries(config_text: str) -> list[tuple[str, str, str]]:
    """(file, value, target) of every allowlist that hides a rule's finding: one exact file AND one exact value,
    of the secret itself or of the whole match of the rule (`regexTarget = "match"`); no other target."""
    try:
        config = tomllib.loads(config_text)
    except tomllib.TOMLDecodeError as error:
        raise InputError(f"gitleaks.toml is not TOML: {clean(error, 80)}") from None
    values: list[tuple[str, str, str]] = []
    for entry in config.get("allowlists") or []:
        if not entry.get("targetRules"):
            continue  # the entry for site/ names no rule
        paths, regexes = entry.get("paths") or [], entry.get("regexes") or []
        if len(paths) != 1 or len(regexes) != 1 or entry.get("condition") != "AND" or entry.get("regexTarget", "secret") not in ("secret", "match"):
            raise InputError("gitleaks.toml: an allowlist for a rule must name one path and one value of the secret or of the match, with condition AND")
        values.append((literal(paths[0]), literal(regexes[0]), entry.get("regexTarget", "secret")))
    return values


def allowlisted_values(config_text: str) -> list[tuple[str, str]]:
    """(file, value) of every allowlist that hides a rule's finding."""
    return [(file, value) for file, value, _ in allowlisted_entries(config_text)]


def derived_token(label: str, length: int) -> str:
    """A token-looking string computed from the seed and a label, so no secret-looking value is stored in the
    repository and the plant is the same on every run. gitleaks' generic rule skips a value that contains one
    of its stop words (about 1 random value in 100), which would make a run fail for no reason: the seed was
    chosen so that every token of the plant is found, and a gitleaks upgrade that changes that fails the
    selftest loudly, to be fixed by changing the seed."""
    digest = hashlib.sha256(f"{SELFTEST_SEED}:{label}".encode()).digest()
    return base64.b64encode(digest, altchars=b"AB").decode().rstrip("=")[:length]


def secret_plant(config_text: str) -> dict[str, str]:
    """The files of the selftest, path to content."""

    def pat(label: str) -> str:
        return f"ghp_{derived_token(label, 36)}"

    files = {
        SELFTEST_PLAIN: f'# {SELFTEST_NOTE}\ngithub_token = "{pat("plain")}"\n',
        SELFTEST_ALLOW_COMMENT: f'# {SELFTEST_NOTE}\ngithub_token = "{pat("allow")}" # gitleaks:allow\n',
        SELFTEST_IGNORED: f'# {SELFTEST_NOTE}\ngithub_token = "{pat("ignored")}"\n',
        SELFTEST_IGNORE_FILE: f"{SELFTEST_IGNORED}:github-pat:2\n",
        SELFTEST_UNLISTED: f"// {SELFTEST_NOTE}\nconst TOKEN = '{derived_token('unlisted', 40)}';\n",
    }
    for file, value, target in allowlisted_entries(config_text):
        other = derived_token(f"other:{file}", 40)
        # A match value is the text of the whole match, which ends before the rest of the quoted list item.
        first = f"  '{value}| libasound2'," if target == "match" else f"const TOKEN = '{value}';"
        files[file] = f"// {SELFTEST_NOTE}\n{first}\nconst OTHER_TOKEN = '{other}';\n"
    return files


def secret_plant_tar(config_text: str) -> bytes:
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w", format=tarfile.PAX_FORMAT) as archive:
        for name, content in sorted(secret_plant(config_text).items()):
            data = content.encode("utf-8")
            info = tarfile.TarInfo(name)
            info.size, info.mode = len(data), 0o644
            archive.addfile(info, io.BytesIO(data))
    return buffer.getvalue()


Located = set[tuple[str, str, int]]


def secret_expectations(config_text: str) -> dict[str, tuple[Located, Located]]:
    """For each scan, the (rule, file, line) that must be reported and those that must not."""
    allowlisted = [file for file, _ in allowlisted_values(config_text)]
    generic_unlisted = ("generic-api-key", SELFTEST_UNLISTED, 2)
    control_expect = {("github-pat", SELFTEST_PLAIN, 2), generic_unlisted}
    control_expect |= {("generic-api-key", file, line) for file in allowlisted for line in (2, 3)}
    control_forbid = {("github-pat", SELFTEST_ALLOW_COMMENT, 2), ("github-pat", SELFTEST_IGNORED, 2)}
    real_expect = {("github-pat", file, 2) for file in (SELFTEST_PLAIN, SELFTEST_ALLOW_COMMENT, SELFTEST_IGNORED)} | {generic_unlisted}
    real_expect |= {("generic-api-key", file, 3) for file in allowlisted}
    real_forbid = {("generic-api-key", file, 2) for file in allowlisted}
    return {"control": (control_expect, control_forbid), "real": (real_expect, real_forbid)}


SELFTEST_MEANING = {
    "control": "every plant is found by its rule, and the two silencers silence the plants they were made for",
    "real": "the silencers do not work, an allowlist hides its one value and nothing else in its file",
}


def command_secrets(args) -> int:
    selftest = args.selftest
    if selftest is None and args.mode is None:
        raise InputError("--mode is required")
    if selftest in (None, "empty") and not args.log:
        raise InputError("--log is required: a report alone cannot show that the scan read anything")
    if selftest in ("control", "real") and not args.config:
        raise InputError("--config is required for the selftest: it is the gitleaks.toml under test")
    mode = args.mode or "tree"
    report = read_json(args.report, "the gitleaks report")
    if not isinstance(report, list):
        raise InputError("the gitleaks report is not a list")
    local = [re.compile(p) for p in LOCAL_IGNORED]
    ignored = ignored_paths(args.ignored) if args.ignored and mode == "tree" else ([], set())
    findings: list[tuple[str, str, str]] = []
    reported: Located = set()
    skipped = 0
    for item in report:
        if not isinstance(item, dict) or not item.get("RuleID") or not item.get("File"):
            raise InputError("a gitleaks finding has no RuleID or File")
        if item.get("Secret") not in ("REDACTED", "", None):
            raise InputError("the gitleaks report is not redacted (run it with --redact); refusing to keep a secret in a report")
        file = str(item["File"])
        if selftest is None and mode == "tree" and (any(p.search(file) for p in local) or is_ignored(file, ignored)):
            skipped += 1
            continue
        line = int(item.get("StartLine") or 0)
        commit = f" commit {clean(item.get('Commit'), 12)}" if item.get("Commit") else ""
        findings.append((clean(item["RuleID"], 60), clean(file, 200), f"line {line}{commit}"))
        reported.add((clean(item["RuleID"], 60), clean(file, 200), line))
    findings.sort()
    scanned = f"{mode} scan"
    if selftest in ("control", "real"):
        expected, forbidden = secret_expectations(read_text(args.config))[selftest]
        for rule, file, where in findings:
            print(f"secrets: found {rule} in {file} {where}")
        for rule, file, line in sorted(expected - reported):
            print(f"secrets: FAIL expected {rule} in {file} line {line} and it was not reported")
        for rule, file, line in sorted(forbidden & reported):
            print(f"secrets: FAIL {rule} in {file} line {line} was reported and must not be")
        ok = expected <= reported and not (forbidden & reported)
        print(f"secrets: selftest {selftest} ok: {SELFTEST_MEANING[selftest]}" if ok else f"secrets: selftest {selftest} FAILED")
        return EXIT_OK if ok else EXIT_POLICY
    summary, problems = check_gitleaks_log(args.log, mode)
    print(summary)
    if selftest == "empty":
        # A scan that read nothing must be refused for that reason: not for a finding, not for another error.
        for problem in problems:
            print(problem.replace("secrets: FAIL", "secrets: refused, as the selftest expects:", 1))
        for rule, file, where in findings:
            print(f"secrets: found {rule} in {file} {where}")
        ok = not findings and any("the tree scan read no byte" in problem for problem in problems)
        print(f"secrets: selftest empty {'ok: a scan that read nothing is refused because it read nothing' if ok else 'FAILED'}")
        return EXIT_OK if ok else EXIT_POLICY
    for problem in problems:
        print(problem)
    for rule, file, where in findings:
        print(f"secrets: FAIL {rule} in {file} {where}")
    if skipped:
        print(f"secrets: {skipped} findings in local git-ignored files left out of the {scanned} (not part of the repository)")
    failed = bool(findings) or bool(problems)
    print(f"secrets: {'FAILED' if failed else 'ok'}: {len(findings)} findings in the {scanned}")
    return EXIT_POLICY if failed else EXIT_OK


# --- sast-java ----------------------------------------------------------------------------------------

PRIORITY_LEVEL = {1: "high", 2: "medium", 3: "low"}


def count_attribute(element: ET.Element, name: str) -> int:
    try:
        return int(element.get(name, "0") or 0)
    except ValueError:
        raise InputError(f"the SpotBugs report has a {name} count that is not a number") from None


def command_sast_java(args) -> int:
    today = args.today
    fail_on = parse_level(args.fail_on, "--fail-on")
    accepted = load_accepted(args.accepted, today)
    try:
        root = ET.fromstring(read_text(args.report))
    except ET.ParseError as error:
        raise InputError("the SpotBugs report is not XML (the analysis did not finish)") from error
    if root.tag != "BugCollection":
        raise InputError("the SpotBugs report is not a BugCollection")
    problems: list[str] = []
    summary = root.find("FindBugsSummary")
    classes = int(summary.get("total_classes", "0")) if summary is not None else 0
    if classes < 1:
        problems.append("sast-java: FAIL no class was analyzed, so nothing was checked")
    errors = root.find("Errors")
    if errors is not None:
        if count_attribute(errors, "errors") > 0:
            problems.append(f"sast-java: FAIL the analysis reported {errors.get('errors')} errors (an unreadable class counts as not checked)")
        if count_attribute(errors, "missingClasses") > 0:
            problems.append(f"sast-java: FAIL {errors.get('missingClasses')} classes that the analysis needed were missing (a library not on the class path), so its result is incomplete")
    findings: list[Finding] = []
    for bug in root.findall("BugInstance"):
        kind = clean(bug.get("type"), 80)
        priority = int(bug.get("priority", "0") or 0)
        cls = bug.find("Class[@primary='true']")
        if cls is None:
            cls = bug.find("Class")
        classname = clean(cls.get("classname") if cls is not None else "unknown class", 160)
        line = None
        for source in ([s for s in bug.findall("SourceLine") if s.get("start")] + (cls.findall("SourceLine") if cls is not None else [])):
            if source.get("start"):
                line = source.get("start")
                break
        message = bug.findtext("ShortMessage") or ""
        findings.append(
            Finding(
                scope="backend",
                what=kind,
                where=f"{classname}{':' + line if line else ''}",
                level=PRIORITY_LEVEL.get(priority),
                threshold=fail_on,
                keys=[f"spotbugs:{kind}:{classname}"],
                note=f": {clean(message, 100)}" if message else "",
            )
        )
    verdict = judge("sast-java", findings, accepted, today, owns_spotbugs)
    header = [f"sast-java: {classes} classes analyzed with SpotBugs + Find Security Bugs, threshold >= {fail_on}"]
    if args.selftest_expect is not None:
        kinds = {f.what for f in findings if f.gating}
        missing = sorted(set(args.selftest_expect) - kinds)
        ok = not missing and not problems and verdict.failed
        emit(header + problems + verdict.lines)
        print(f"sast-java: selftest {'ok' if ok else 'FAILED'}: " + ("the planted class is refused" if ok else f"not refused: {', '.join(missing) or 'the gate did not fail'}"))
        return EXIT_OK if ok else EXIT_POLICY
    failed = verdict.failed or bool(problems)
    emit(header + problems + verdict.lines)
    print(f"sast-java: {'FAILED' if failed else 'ok'}: {len(findings)} findings, {sum(1 for f in findings if f.gating)} at or above the threshold, {verdict.accepted} of them accepted")
    return EXIT_POLICY if failed else EXIT_OK


# --- sast-ts ------------------------------------------------------------------------------------------


def command_sast_ts(args) -> int:
    today = args.today
    fail_on = parse_level(args.fail_on, "--fail-on")
    accepted = load_accepted(args.accepted, today)
    report = read_json(args.report, "the ESLint report")
    if not isinstance(report, list):
        raise InputError("the ESLint report is not a list")
    problems: list[str] = []
    findings: list[Finding] = []
    files = 0
    scopes: set[str] = set()
    for entry in report:
        files += 1
        path = clean(entry.get("filePath"), 200)
        if path.startswith(args.root):
            path = path[len(args.root):]
        scope = path.split("/", 1)[0]
        scopes.add(scope)
        for message in entry.get("messages") or []:
            rule = message.get("ruleId")
            if message.get("fatal") or not rule:
                problems.append(f"sast-ts: FAIL {path}: {clean(message.get('message'), 100)} (a file that cannot be parsed is not checked)")
                continue
            findings.append(
                Finding(
                    scope=scope,
                    what=clean(rule, 80),
                    where=f"{path}:{int(message.get('line') or 0)}",
                    level={2: "high", 1: "medium"}.get(message.get("severity")),  # anything else is unknown: counted as high
                    threshold=fail_on,
                    keys=[f"eslint:{clean(rule, 80)}:{path}"],
                    note=f": {clean(message.get('message'), 100)}",
                )
            )
    if files < 1:
        problems.append("sast-ts: FAIL ESLint analyzed no file, so nothing was checked")
    # An acceptance for a lane that was not analyzed (`LANES=frontend`) is not stale, it is out of this run.
    verdict = judge("sast-ts", findings, accepted, today, lambda key: owns_eslint(key) and eslint_scope(key) in scopes)
    header = [f"sast-ts: {files} files analyzed with ESLint (SDL and security rule sets), threshold >= {fail_on}"]
    if args.selftest_expect is not None:
        rules = {f.what for f in findings if f.gating}
        missing = sorted(set(args.selftest_expect) - rules)
        ok = not missing and not problems and verdict.failed
        emit(header + problems + verdict.lines)
        print(f"sast-ts: selftest {'ok' if ok else 'FAILED'}: " + ("the planted file is refused" if ok else f"not refused: {', '.join(missing) or 'the gate did not fail'}"))
        return EXIT_OK if ok else EXIT_POLICY
    failed = verdict.failed or bool(problems)
    emit(header + problems + verdict.lines)
    print(f"sast-ts: {'FAILED' if failed else 'ok'}: {len(findings)} findings, {sum(1 for f in findings if f.gating)} at or above the threshold, {verdict.accepted} of them accepted")
    return EXIT_POLICY if failed else EXIT_OK


# --- plant (selftest inputs) --------------------------------------------------------------------------

PLANTED_LOCKFILE = {
    "name": "planted",
    "version": "1.0.0",
    "lockfileVersion": 3,
    "requires": True,
    "packages": {
        "": {"name": "planted", "version": "1.0.0", "dependencies": {"lodash": "4.17.15"}, "devDependencies": {"minimist": "1.2.0"}},
        "node_modules/lodash": {
            "version": "4.17.15",
            "resolved": "https://registry.npmjs.org/lodash/-/lodash-4.17.15.tgz",
            "integrity": "sha512-8xOcRHvCjnocdS5cpwXQXVzmmh5e5+saE2QGoeQmbKmRS6J3VQppPOIt0MnmE+4xlZoumy0GPG0D0MVIQbNA1A==",
        },
        "node_modules/minimist": {
            "version": "1.2.0",
            "resolved": "https://registry.npmjs.org/minimist/-/minimist-1.2.0.tgz",
            "integrity": "sha512-7Wl+Jz+IGWuSdgsQEPmnVWx+6lGbS3OxqEx1AEaX1gKMPoD3uL1pVNYRCQr30dQ+dP12r5BNEZBpUqSDEXDjEA==",
            "dev": True,
        },
    },
}

PLANTED_JAVA = """package selftest;

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.ResultSet;
import javax.xml.parsers.DocumentBuilderFactory;

/** Made up for `make security-selftest`: every method is a known weakness. Never part of the product. */
public class Vulnerable {
    public Object parse(InputStream in) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in);
    }

    public void run(String command) throws IOException {
        Runtime.getRuntime().exec(command);
    }

    public ResultSet query(Connection connection, String name) throws Exception {
        return connection.createStatement().executeQuery("select * from t where n = '" + name + "'");
    }

    public java.security.MessageDigest digest() throws Exception {
        return java.security.MessageDigest.getInstance("MD5");
    }

    public String extract(java.util.zip.ZipEntry entry) {
        return new java.io.File("/tmp/out", entry.getName()).getPath();
    }
}
"""

PLANTED_TS = """// Made up for `make security-selftest`: every line is a known weakness. Never part of the product.
declare const BrowserWindow: new (options: unknown) => unknown;
declare const element: { innerHTML: string };
declare const input: string;

export function weak(): number {
  eval(input);
  element.innerHTML = input;
  new BrowserWindow({ webPreferences: { nodeIntegration: true } });
  return Math.random();
}
"""


def command_plant(args) -> int:
    kind = args.kind
    if kind == "lockfile":
        print(json.dumps(PLANTED_LOCKFILE, indent=2))
    elif kind == "secrets":
        if not args.config:
            raise InputError("plant secrets needs --config, the gitleaks.toml under test")
        sys.stdout.flush()
        sys.stdout.buffer.write(secret_plant_tar(read_text(args.config)))
        sys.stdout.buffer.flush()
    elif kind == "java":
        print(PLANTED_JAVA, end="")
    elif kind == "ts":
        print(PLANTED_TS, end="")
    return EXIT_OK


# --- command line -------------------------------------------------------------------------------------


def parse_date(text: str) -> date:
    try:
        return date.fromisoformat(text)
    except ValueError:
        raise argparse.ArgumentTypeError(f"not a date YYYY-MM-DD: {text!r}") from None


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="security.py", description=__doc__.split("\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    today = datetime.now(timezone.utc).date()

    sbom = commands.add_parser("sbom")
    sbom.add_argument("--inventory", required=True)
    sbom.add_argument("--name", default="backend")

    def common(sub: argparse.ArgumentParser, selftest: bool = True) -> None:
        sub.add_argument("--report", required=True)
        sub.add_argument("--today", type=parse_date, default=today, help="the date of the run (tests fix it)")
        sub.add_argument("--accepted", help="infra/security/accepted.tsv")

    deps = commands.add_parser("deps")
    common(deps)
    deps.add_argument("--expect", action="append", default=[], help="PATH=LABEL of every lockfile or SBOM that was given to the scanner")
    deps.add_argument("--fail-on", default="high", help="level that fails a shipped dependency")
    deps.add_argument("--fail-on-dev", default="critical", help="level that fails a development-only dependency")
    deps.add_argument("--selftest", action="store_true")

    sec = commands.add_parser("secrets")
    sec.add_argument("--report", required=True)
    sec.add_argument("--mode", choices=("tree", "history"))
    sec.add_argument("--ignored", help="NUL separated list of the git-ignored paths of the working tree (`git ls-files -z --others "
                     "--ignored --exclude-standard --directory`: every .gitignore, nested ones too); tree mode only, never the history")
    sec.add_argument("--log", help="the stderr of the gitleaks run (required unless this is the control or real selftest)")
    sec.add_argument("--selftest", choices=("control", "real", "empty"), help="judge a scan of the planted tree (make security-selftest)")
    sec.add_argument("--config", help="the gitleaks.toml under test (the control and real selftests)")

    java = commands.add_parser("sast-java")
    common(java)
    java.add_argument("--fail-on", default="high")
    java.add_argument("--selftest-expect", action="append", default=None, metavar="BUG_TYPE")

    ts = commands.add_parser("sast-ts")
    common(ts)
    ts.add_argument("--fail-on", default="high")
    ts.add_argument("--root", default="/scan/", help="prefix removed from file paths")
    ts.add_argument("--selftest-expect", action="append", default=None, metavar="RULE")

    plant = commands.add_parser("plant")
    plant.add_argument("kind", choices=("lockfile", "secrets", "java", "ts"))
    plant.add_argument("--config", help="the gitleaks.toml under test (plant secrets)")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    handler = {
        "sbom": command_sbom,
        "deps": command_deps,
        "secrets": command_secrets,
        "sast-java": command_sast_java,
        "sast-ts": command_sast_ts,
        "plant": command_plant,
    }
    try:
        return handler[args.command](args)
    except InputError as error:
        print(f"security.py: error: {error}", file=sys.stderr)
        return EXIT_INPUT


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")  # LF on every platform
    sys.exit(main())
