"""Smoke checks of the integrated Docker environment (task X2): `make smoke`.

Three commands, all standard library only, all run in the `infra-smoke` container (unprivileged,
read-only, on the project network only; no Docker socket):

  checks [--frontend]   HTTP checks against the real backend (and, with --frontend, the dev server)
  ports                 reads `docker compose ps --format json` on stdin: what is published, and where
  logs                  reads `docker compose logs` on stdin: no secret in the output (CP13)

The checks follow docs/api.md and the X2 column of docs/desktop.md section 10.1 (CP5 to CP8, CP13).
They never read a log line to decide readiness. The session token is only ever sent to the backend;
every message is passed through `redact`, so a token echoed by a faulty service is not printed either.
Exit status: 0 when every check passed, 1 when one failed, 2 on a usage or configuration error.
"""
import http.client
import json
import os
import re
import sys
import time
import urllib.parse

START_TIMEOUT_S = 60  # docs/desktop.md START_TIMEOUT_MS (60 s): the first 200 of /health after the start
REQUEST_TIMEOUT_S = 10
MAX_BODY_BYTES = 8 * 1024 * 1024
HEALTH = "/api/v1/health"
VERSION_PATH = "/api/v1/version"
SETTINGS = "/api/v1/settings"
LOOPBACK = "127.0.0.1"
HOSTILE_HOSTS = ("evil.example", "127.0.0.1.evil.example", "backend.evil.example", "localhost.evil.example")
HOSTILE_ORIGIN = "http://evil.example"
# What the published ports of each service of `docker compose ps` must look like (X2).
EXPECTED_PORTS = {"backend": 8080, "frontend-dev": 4200}
# docs/api.md "CORS": the preflight of an allowed origin. The methods are a floor, not an exact set: contract
# 0.2.0 answers `GET, POST, PATCH, DELETE, OPTIONS`, a backend that still implements 0.1.x answers fewer.
PREFLIGHT_METHODS = {"get", "patch", "options"}
PREFLIGHT_HEADERS = {"authorization", "content-type"}
PREFLIGHT_MAX_AGE = "600"
SEMVER = re.compile(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")


class Response:
    def __init__(self, status, headers, body):
        self.status, self.headers, self.body = status, headers, body

    def text(self):
        return self.body.decode("utf-8", "replace")

    def json(self):
        try:
            value = json.loads(self.body.decode("utf-8"))
        except ValueError:
            return None
        return value if isinstance(value, dict) else None

    def code(self):
        body = self.json()
        return body.get("code") if body else None


class Client:
    """Raw HTTP/1.1 with full control of Host and every other header. Keeps every response it saw."""

    def __init__(self, base_url):
        parts = urllib.parse.urlsplit(base_url)
        self.host, self.port = parts.hostname, parts.port or 80
        self.seen = []

    def request(self, method, path, host=None, headers=None):
        connection = http.client.HTTPConnection(self.host, self.port, timeout=REQUEST_TIMEOUT_S)
        try:
            connection.putrequest(method, path, skip_host=True, skip_accept_encoding=True)
            connection.putheader("Host", host if host is not None else f"{self.host}:{self.port}")
            connection.putheader("Connection", "close")
            for name, value in (headers or {}).items():
                connection.putheader(name, value)
            connection.endheaders()
            raw = connection.getresponse()
            body = raw.read(MAX_BODY_BYTES + 1)[:MAX_BODY_BYTES]
            received = {}
            for name, value in raw.getheaders():
                key = name.lower()
                received[key] = f"{received[key]}, {value}" if key in received else value
            response = Response(raw.status, received, body)
        finally:
            connection.close()
        self.seen.append((f"{method} {path}", response))
        return response


def header_values(response, name):
    """The comma-separated values of a response header, lower-cased."""
    return [v.strip().lower() for v in response.headers.get(name, "").split(",") if v.strip()]


def preflight_problems(response, origin):
    """What is wrong with the answer to a preflight from an allowed origin (docs/api.md "CORS")."""
    problems = []
    if response.status != 204:
        problems.append(f"HTTP {response.status}, wanted 204")
    allowed_origin = response.headers.get("access-control-allow-origin")
    if allowed_origin != origin:
        problems.append(f"Access-Control-Allow-Origin {allowed_origin!r}, wanted {origin!r}")
    methods = header_values(response, "access-control-allow-methods")
    if not PREFLIGHT_METHODS <= set(methods) or "*" in methods:
        problems.append(f"Access-Control-Allow-Methods {response.headers.get('access-control-allow-methods')!r}, "
                        f"wanted at least GET, PATCH and OPTIONS and no *")
    headers = header_values(response, "access-control-allow-headers")
    if not PREFLIGHT_HEADERS <= set(headers) or "*" in headers:
        problems.append(f"Access-Control-Allow-Headers {response.headers.get('access-control-allow-headers')!r}, "
                        f"wanted Authorization and Content-Type and no *")
    if response.headers.get("access-control-max-age") != PREFLIGHT_MAX_AGE:
        problems.append(f"Access-Control-Max-Age {response.headers.get('access-control-max-age')!r}, wanted {PREFLIGHT_MAX_AGE!r}")
    if "origin" not in header_values(response, "vary"):
        problems.append(f"Vary {response.headers.get('vary')!r} lacks Origin")
    return problems


class Report:
    def __init__(self, secrets, out):
        self.secrets = [s for s in secrets if s]
        self.out = out
        self.results = []

    def redact(self, text):
        for secret in self.secrets:
            text = text.replace(secret, "***")
        return text

    def check(self, name, ok, detail=""):
        self.results.append((name, bool(ok)))
        label = "ok  " if ok else "FAIL"
        suffix = "" if ok else f": {self.redact(detail)}" if detail else ""
        print(f"{label} {name}{suffix}", file=self.out, flush=True)  # flushed: a long run shows its progress
        return bool(ok)

    def note(self, text):
        print(self.redact(text), file=self.out, flush=True)

    @property
    def failed(self):
        return [name for name, ok in self.results if not ok]

    def finish(self):
        total, failed = len(self.results), len(self.failed)
        print(f"smoke: {total - failed} of {total} checks passed" + (f", {failed} FAILED" if failed else ""), file=self.out)
        return 1 if failed or not total else 0


class Config:
    def __init__(self, env):
        self.token = env.get("SHIPCHECK_SESSION_TOKEN", "")
        self.backend_url = env.get("SMOKE_BACKEND_URL", "http://backend:8080")
        self.frontend_url = env.get("SMOKE_FRONTEND_URL", "http://frontend-dev:4200")
        self.backend_port = env.get("SMOKE_BACKEND_PUBLISHED_PORT", "8080")
        self.frontend_port = env.get("SMOKE_FRONTEND_PUBLISHED_PORT", "4200")
        self.origins = [o.strip() for o in env.get("SHIPCHECK_ALLOWED_ORIGINS", "").split(",") if o.strip()]
        self.hosts = [h.strip() for h in env.get("SHIPCHECK_ALLOWED_HOSTS", "").split(",") if h.strip()]
        self.version_file = env.get("SMOKE_VERSION_FILE", "/repo/VERSION")
        self.start_timeout = float(env.get("SMOKE_START_TIMEOUT_S", START_TIMEOUT_S))
        self.secrets = [self.token]
        password = env.get("POSTGRES_PASSWORD", "")
        if len(password) >= 12:  # a short password would match ordinary words in a log
            self.secrets.append(password)

    def bearer(self, token=None):
        return {"Authorization": f"Bearer {self.token if token is None else token}"}


def attempt(report, name, function):
    """Run one group of checks; a network error is a failed check, not a crash."""
    try:
        function()
    except (OSError, http.client.HTTPException) as error:
        report.check(name, False, f"{type(error).__name__}: {error}")


def wait_until_ready(client, config, report, sleep=time.sleep, clock=time.monotonic):
    """Poll the authenticated health endpoint until it answers 200 (never a log line)."""
    deadline = clock() + config.start_timeout
    last = "no answer"
    while True:
        try:
            response = client.request("GET", HEALTH, host=f"{LOOPBACK}:{config.backend_port}", headers=config.bearer())
            if response.status == 200:
                return report.check("backend.ready: GET /api/v1/health answers 200", True)
            last = f"HTTP {response.status}"
        except (OSError, http.client.HTTPException) as error:
            last = f"{type(error).__name__}: {error}"
        if clock() >= deadline:
            return report.check("backend.ready: GET /api/v1/health answers 200", False, f"{last} after {config.start_timeout:.0f} s")
        sleep(1)


def backend_checks(config, report, client):
    host = f"{LOOPBACK}:{config.backend_port}"
    bearer = config.bearer()

    def token_gate():
        missing = client.request("GET", HEALTH, host=host)
        report.check(
            "token.missing: no Authorization header gives 401 auth.token_missing with WWW-Authenticate: Bearer",
            missing.status == 401 and missing.code() == "auth.token_missing"
            and missing.headers.get("www-authenticate", "").startswith("Bearer"),
            f"HTTP {missing.status}, code {missing.code()}, WWW-Authenticate {missing.headers.get('www-authenticate')!r}",
        )
        wrong_value = "x" * 43
        wrong = client.request("GET", HEALTH, host=host, headers=config.bearer(wrong_value))
        report.check(
            "token.wrong: a wrong token gives 401 auth.token_invalid with WWW-Authenticate: Bearer and is never echoed",
            wrong.status == 401 and wrong.code() == "auth.token_invalid"
            and wrong.headers.get("www-authenticate", "").startswith("Bearer")
            and wrong_value not in wrong.text() and (not config.token or config.token not in wrong.text()),
            f"HTTP {wrong.status}, code {wrong.code()}, WWW-Authenticate {wrong.headers.get('www-authenticate')!r}",
        )

    def health_and_version():
        health = client.request("GET", HEALTH, host=host, headers=bearer)
        body = health.json() or {}
        report.check(
            "health.up: 200 UP with the database UP",
            health.status == 200 and body.get("status") == "UP" and (body.get("checks") or {}).get("database") == "UP",
            f"HTTP {health.status}, body {health.text()[:200]!r}",
        )
        version = client.request("GET", VERSION_PATH, host=host, headers=bearer)
        try:
            with open(config.version_file, encoding="utf-8") as handle:
                wanted = handle.read().strip()
        except OSError as error:
            wanted = None
            report.check("version.file: the VERSION file is readable", False, str(error))
        body = version.json() or {}
        if wanted is not None:
            # The apiVersion is not compared with docs/api.openapi.yaml here: a backend that has not yet
            # implemented the newest contract answers an older number. Its shape is checked.
            api_version = body.get("apiVersion")
            report.check(
                "version.matches: GET /api/v1/version has the VERSION file's version and a MAJOR.MINOR.PATCH apiVersion",
                version.status == 200 and body.get("version") == wanted
                and isinstance(api_version, str) and bool(SEMVER.fullmatch(api_version)),
                f"HTTP {version.status}, version {body.get('version')!r}, VERSION file {wanted!r} "
                f"(rebuild the image after `make version`), apiVersion {api_version!r}",
            )

    def hosts():
        refused = []
        for hostile in HOSTILE_HOSTS:
            for label, headers in (("with the token", bearer), ("without a token", None)):
                response = client.request("GET", HEALTH, host=hostile, headers=headers)
                if response.status != 403 or response.code() != "request.host_not_allowed":
                    refused.append(f"{hostile} {label}: HTTP {response.status} {response.code()}")
        report.check(
            "host.foreign: another Host is 403 request.host_not_allowed, before the token is looked at",
            not refused, "; ".join(refused),
        )
        accepted = [f"{LOOPBACK}:{config.backend_port}", f"localhost:{config.backend_port}", LOOPBACK]
        accepted += [f"{name}:{client.port}" for name in config.hosts]
        refused = []
        for name in accepted:
            response = client.request("GET", HEALTH, host=name, headers=bearer)
            if response.status != 200:
                refused.append(f"{name}: HTTP {response.status} {response.code()}")
        report.check(
            "host.allowed: 127.0.0.1, localhost and every SHIPCHECK_ALLOWED_HOSTS entry are accepted",
            not refused, "; ".join(refused),
        )

    def cors():
        if not config.origins:
            report.check("cors.configured: SHIPCHECK_ALLOWED_ORIGINS is known to the smoke container", False, "empty")
            return
        asked = {"Access-Control-Request-Method": "PATCH", "Access-Control-Request-Headers": "authorization,content-type"}
        for origin in config.origins:
            allowed = client.request("OPTIONS", SETTINGS, host=host, headers={"Origin": origin, **asked})
            found = preflight_problems(allowed, origin)
            report.check(
                f"cors.preflight_allowed: {origin} gets 204 with its own origin, the methods, the headers, max age 600 and Vary: Origin",
                not found, "; ".join(found),
            )
        problems = []
        for hostile in (HOSTILE_ORIGIN, "null"):
            response = client.request("OPTIONS", SETTINGS, host=host, headers={"Origin": hostile, **asked})
            leaked = [k for k in response.headers if k.startswith("access-control-")]
            if leaked or response.status != 403 or response.body:
                problems.append(f"Origin {hostile}: HTTP {response.status}, CORS headers {leaked}, {len(response.body)} body bytes")
        report.check("cors.preflight_refused: another origin and null get an empty 403 without CORS headers", not problems, "; ".join(problems))
        from_hostile = client.request("GET", HEALTH, host=host, headers={**bearer, "Origin": HOSTILE_ORIGIN})
        for origin in config.origins:
            from_origin = client.request("GET", HEALTH, host=host, headers={**bearer, "Origin": origin})
            report.check(
                f"cors.exact_origin: {origin} gets its own Access-Control-Allow-Origin (never *) and Vary: Origin",
                from_origin.headers.get("access-control-allow-origin") == origin and "origin" in header_values(from_origin, "vary"),
                f"Access-Control-Allow-Origin {from_origin.headers.get('access-control-allow-origin')!r}, Vary {from_origin.headers.get('vary')!r}",
            )
        report.check(
            "cors.no_origin_for_others: a response to another origin carries no Access-Control-Allow-Origin",
            "access-control-allow-origin" not in from_hostile.headers,
            f"got {from_hostile.headers.get('access-control-allow-origin')!r}",
        )

    def unknown_route():
        missing = client.request("GET", "/api/v1/no-such-route", host=host, headers=bearer)
        report.check(
            "routing.not_found: an unknown route is a JSON 404 resource.not_found",
            missing.status == 404 and missing.code() == "resource.not_found", f"HTTP {missing.status} {missing.code()}",
        )
        anonymous = client.request("GET", "/api/v1/no-such-route", host=host)
        report.check(
            "routing.unauthenticated_first: an unknown route without a token is 401, never 404",
            anonymous.status == 401 and anonymous.code() == "auth.token_missing", f"HTTP {anonymous.status} {anonymous.code()}",
        )

    attempt(report, "token", token_gate)
    attempt(report, "health", health_and_version)
    attempt(report, "host", hosts)
    attempt(report, "cors", cors)
    attempt(report, "routing", unknown_route)
    # Last, so it covers every response above: success, 401, 403, 404, preflight.
    bad = [f"{what} HTTP {r.status}" for what, r in client.seen if r.headers.get("cache-control", "").lower() != "no-store"]
    report.check(f"no_store: Cache-Control: no-store on all {len(client.seen)} responses", not bad, "; ".join(bad[:5]))


SCRIPT_REF = re.compile(r"""(?:src|href)\s*=\s*["']([^"'#?]+\.(?:m?js|css))["']""", re.I)


def frontend_checks(config, report):
    client = Client(config.frontend_url)
    host = f"localhost:{config.frontend_port}"  # what a browser sends; the dev server checks its Host header

    def page_and_proxy():
        page = client.request("GET", "/", host=host)
        report.check("frontend.page: the dev server serves the app shell", page.status == 200 and "<app-root" in page.text(), f"HTTP {page.status}")
        proxied = client.request("GET", HEALTH, host=host)
        body = proxied.json() or {}
        report.check(
            "frontend.proxy_adds_token: GET /api/v1/health through the dev server, with no Authorization header, is 200 UP",
            proxied.status == 200 and body.get("status") == "UP",
            f"HTTP {proxied.status} {proxied.code()} (a 403 request.host_not_allowed means SHIPCHECK_ALLOWED_HOSTS lacks the "
            f"service name of SHIPCHECK_BACKEND_URL; a 401 means the dev server has no or another token)",
        )
        forged = client.request("GET", HEALTH, host=host, headers={"Authorization": "Bearer " + "f" * 43})
        report.check("frontend.proxy_replaces_authorization: a header sent by the browser is replaced", forged.status == 200, f"HTTP {forged.status} {forged.code()}")
        report.check(
            "frontend.proxy_no_store: Cache-Control: no-store survives the proxy",
            proxied.headers.get("cache-control", "").lower() == "no-store", f"got {proxied.headers.get('cache-control')!r}",
        )

    def foreign_host():
        # DNS rebinding: a page on another name that resolves to the dev server must not be served, and the
        # proxy must not add the token for it. Whatever the refusal looks like, it is not a 200.
        answered = []
        for hostile in ("evil.example", "localhost.evil.example"):
            for path in ("/", HEALTH):
                response = client.request("GET", path, host=hostile)
                if response.status == 200:
                    answered.append(f"Host {hostile} {path}: HTTP 200")
        report.check("frontend.host_foreign: the dev server does not answer another Host with 200", not answered, "; ".join(answered))

    def token_not_exposed():
        shell = client.request("GET", "/", host=host)
        assets = [ref if ref.startswith("/") else "/" + ref for ref in SCRIPT_REF.findall(shell.text()) if "://" not in ref]
        for path in dict.fromkeys(assets):
            client.request("GET", path, host=host)
        # Everything this client received so far: the page, its scripts and styles, the proxied answers.
        leaked = sorted({
            what for what, response in client.seen
            if config.token in response.text() + " ".join(f"{k}: {v}" for k, v in response.headers.items())
        })
        report.check(
            f"frontend.token_not_exposed: the token is in no header or body of the page, its {len(set(assets))} scripts and styles, or the proxied answers",
            not leaked, f"found in {', '.join(leaked)}",
        )

    attempt(report, "frontend.page", page_and_proxy)
    attempt(report, "frontend.host_foreign", foreign_host)
    attempt(report, "frontend.token_not_exposed", token_not_exposed)


def check_ports(text, report, expected=None, published_ports=None):
    """`docker compose ps --all --format json` (a JSON array or one object per line)."""
    expected = EXPECTED_PORTS if expected is None else expected
    published_ports = published_ports or {}
    items = []
    stripped = text.strip()
    try:
        data = json.loads(stripped) if stripped.startswith("[") else [json.loads(line) for line in stripped.splitlines() if line.strip()]
        items = [item for item in data if isinstance(item, dict)]
    except ValueError:
        return report.check("ports.input: the output of `docker compose ps --format json` is readable", False, "not JSON")
    containers = {}
    for item in items:
        containers.setdefault(item.get("Service", "?"), []).append(item)
    report.check("ports.stack: postgres and backend are running", all(
        any(c.get("State") == "running" for c in containers.get(name, [])) for name in ("postgres", "backend")
    ), f"services seen: {sorted(containers)}")
    for service, group in sorted(containers.items()):
        published = [p for c in group for p in (c.get("Publishers") or []) if p.get("PublishedPort")]
        if service == "postgres":
            report.check("ports.postgres: PostgreSQL publishes nothing on the host", not published, f"published: {published}")
            continue
        if service not in expected:
            report.check(f"ports.{service}: publishes nothing on the host", not published, f"published: {published}")
            continue
        wrong = [p for p in published if p.get("URL") != LOOPBACK or p.get("TargetPort") != expected[service]]
        wanted = int(published_ports.get(service, 0))
        wrong += [p for p in published if wanted and p.get("PublishedPort") != wanted]
        report.check(
            f"ports.{service}: published only as {LOOPBACK}:{wanted or '<port>'} -> {expected[service]}",
            bool(published) and not wrong, f"published: {published}",
        )
    return None


def scan_logs(text, report, secrets):
    report.check("logs.input: there is output to scan", bool(text.strip()), "no log line was read; is the service running?")
    leaked = sum(1 for secret in secrets if secret and secret in text)
    report.check(f"logs.secrets: none of the {len([s for s in secrets if s])} secrets is in the output of the services (CP13)", leaked == 0, f"{leaked} secret(s) found in the log")


def main(argv, env, stdin, out, err, sleep=time.sleep, clock=time.monotonic):
    config = Config(env)
    command = argv[0] if argv else ""
    flags = argv[1:]
    report = Report(config.secrets, out)
    if command == "checks" and set(flags) <= {"--frontend"}:
        if not config.token:
            print("smoke: SHIPCHECK_SESSION_TOKEN is not set in the smoke container", file=err)
            return 2
        client = Client(config.backend_url)
        if wait_until_ready(client, config, report, sleep, clock):
            client.seen.clear()
            backend_checks(config, report, client)
            if "--frontend" in flags:
                frontend_checks(config, report)
        return report.finish()
    if command == "ports" and not flags:
        published = {"backend": config.backend_port, "frontend-dev": config.frontend_port}
        check_ports(stdin.read(), report, published_ports=published)
        return report.finish()
    if command == "logs" and not flags:
        scan_logs(stdin.read(), report, config.secrets)
        return report.finish()
    print("usage: smoke.py checks [--frontend] | ports | logs", file=err)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:], os.environ, sys.stdin, sys.stdout, sys.stderr))
