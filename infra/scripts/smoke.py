"""Smoke checks of the integrated Docker environment (task X2): `make smoke`.

Eleven commands, all standard library only, all run in the `infra-smoke` container (unprivileged,
read-only, on the project network only; no Docker socket):

  checks [--frontend] [--external]
                        HTTP checks against the real backend (and, with --frontend, the dev server); --external
                        also requires the origins and Host name of docker-compose.external.yml
  build-integrity       the Build Integrity flow of the sample builds through the real backend (smoke_bi.py, X3 stage 2)
  performance-budget    the Performance Budget flow of the sample captures through the real backend (smoke_pb.py, X14 stage 2)
  audio-cues            the Audio Cues flow of the sample logs through the real backend (smoke_ac.py, X15 stage 2)
  ui-contrast           the UI Contrast flow of the sample exports through the real backend (smoke_uc.py, X16 stage 2)
  layout-stress         the Layout Stress flow of the sample exports through the real backend (smoke_ls.py, X17 stage 2)
  session-stability     the Session Stability flow of the sample logs through the real backend (smoke_ss.py, X18 stage 2)
  exporters             the round trip of the Godot exporter fixture through the real backend (smoke_ex.py, X20; `make smoke-exporters`)
  exporters-godot3      the same for the Godot 3.x exporter fixture (X26)
  exporters-unreal      the same for the SCRIPTED Unreal exporter fixture, checks `exu.*` (X27)
  exporters-renpy       the same for the Ren'Py exporter fixture (five modules, `notFed` names the rest), checks `exr.*` (X28)
  exporters-monogame    the same for the MonoGame exporter fixture (five modules, `notFed` names the two UI ones), checks `exm.*` (X29)
  exporters-fna         the same for the FNA exporter fixture (five modules), checks `exf.*` (X30)
  ports                 reads `docker compose ps --format json` on stdin: what is published, and where
  logs                  reads `docker compose logs` on stdin: no secret in the output (CP13)
  container             reads `docker inspect` of the running Electron `external` container on stdin: the flags
                        it really runs with (user, read-only root, capabilities, no-new-privileges, ports, network)
  output                reads the output of the Electron `external` run on stdin: no secret in it (CP13)

The checks follow docs/api.md and the X2 column of docs/desktop.md section 10.1 (CP5 to CP8, CP13).
They never read a log line to decide readiness. The session token is only ever sent to the backend;
every message is passed through `redact`, so a token echoed by a faulty service is not printed either
(`docker inspect` output holds the token in the container's environment; it is read here and never printed).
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
RUN_TIMEOUT_S = 180  # one sample run of the Build Integrity smoke (the largest sample is a 9 MiB manifest)
MAX_BODY_BYTES = 8 * 1024 * 1024
HEALTH = "/api/v1/health"
VERSION_PATH = "/api/v1/version"
SETTINGS = "/api/v1/settings"
LOOPBACK = "127.0.0.1"
HOSTILE_HOSTS = ("evil.example", "127.0.0.1.evil.example", "backend.evil.example", "localhost.evil.example")
HOSTILE_ORIGIN = "http://evil.example"
# docker-compose.external.yml (the Electron `external` run): exactly what the backend and this container are given.
EXTERNAL_ORIGINS = ["http://localhost:4200", "app://shipcheck"]
EXTERNAL_HOSTS = ["backend"]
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

    def request(self, method, path, host=None, headers=None, body=None):
        connection = http.client.HTTPConnection(self.host, self.port, timeout=REQUEST_TIMEOUT_S)
        try:
            connection.putrequest(method, path, skip_host=True, skip_accept_encoding=True)
            connection.putheader("Host", host if host is not None else f"{self.host}:{self.port}")
            connection.putheader("Connection", "close")
            for name, value in (headers or {}).items():
                connection.putheader(name, value)
            if body is not None:
                connection.putheader("Content-Length", str(len(body)))
            connection.endheaders(body)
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
        self.external_network = env.get("SMOKE_EXTERNAL_NETWORK", "")
        self.start_timeout = float(env.get("SMOKE_START_TIMEOUT_S", START_TIMEOUT_S))
        # X3 stage 2 (smoke_bi.py): where this container sees the sample builds, where the backend does, and how long a run may take.
        self.samples_dir = env.get("SMOKE_SAMPLES_DIR", "/samples")
        self.backend_samples = env.get("SMOKE_BACKEND_SAMPLES", "/samples")
        self.run_timeout = float(env.get("SMOKE_RUN_TIMEOUT_S", RUN_TIMEOUT_S))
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
    except (TypeError, KeyError, ValueError, AttributeError, IndexError) as error:
        # An answer that is not the shape of the contract: a failed check with a clean line, never a traceback.
        report.check(name, False, f"unexpected answer: {type(error).__name__}: {error}")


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


def backend_checks(config, report, client, external=False):
    host = f"{LOOPBACK}:{config.backend_port}"
    bearer = config.bearer()

    def external_configuration():
        # docker-compose.external.yml gives the backend and this container the same two literals. If the run was
        # started without it, the loop below would cover one origin only and look fine: say so instead.
        report.check(
            f"external.configured: the origins are exactly {','.join(EXTERNAL_ORIGINS)} and the Host name {','.join(EXTERNAL_HOSTS)} (docker-compose.external.yml)",
            sorted(config.origins) == sorted(EXTERNAL_ORIGINS) and config.hosts == EXTERNAL_HOSTS,
            f"origins {config.origins}, hosts {config.hosts}; start the stack with `make up EXTERNAL=1`",
        )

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
        for origin in config.origins:
            from_origin = client.request("GET", HEALTH, host=host, headers={**bearer, "Origin": origin})
            report.check(
                f"cors.exact_origin: {origin} gets its own Access-Control-Allow-Origin (never *) and Vary: Origin on a GET with the token",
                from_origin.headers.get("access-control-allow-origin") == origin and "origin" in header_values(from_origin, "vary"),
                f"Access-Control-Allow-Origin {from_origin.headers.get('access-control-allow-origin')!r}, Vary {from_origin.headers.get('vary')!r}",
            )
        granted = []
        for hostile in (HOSTILE_ORIGIN, "null"):
            response = client.request("GET", HEALTH, host=host, headers={**bearer, "Origin": hostile})
            if "access-control-allow-origin" in response.headers:
                granted.append(f"Origin {hostile}: Access-Control-Allow-Origin {response.headers['access-control-allow-origin']!r}")
        report.check(
            "cors.no_origin_for_others: a response to another origin or to null carries no Access-Control-Allow-Origin",
            not granted, "; ".join(granted),
        )
        # The match is exact: a name that only starts like an allowed origin gets nothing.
        near = []
        for origin in config.origins:
            lookalike = f"{origin}.evil.example"
            for what, response in (
                ("preflight", client.request("OPTIONS", SETTINGS, host=host, headers={"Origin": lookalike, **asked})),
                ("GET", client.request("GET", HEALTH, host=host, headers={**bearer, "Origin": lookalike})),
            ):
                leaked = [k for k in response.headers if k.startswith("access-control-")]
                if leaked:
                    near.append(f"{lookalike} {what}: HTTP {response.status}, {leaked}")
        report.check("cors.exact_not_prefix: an origin that only starts like an allowed one gets no CORS header", not near, "; ".join(near))
        # docs/api.md "Check order": the Host comes before the CORS preflight, so a foreign Host never gets the 204 of
        # an allowed origin. (The 403 is a response to a request from an allowed origin, so it may carry the origin
        # header like any other: the contract does not say otherwise. It is then exactly that origin, never `*` or
        # another one, and it never answers the preflight itself: no Allow-Methods, Allow-Headers or Max-Age.)
        wrong = []
        for origin in config.origins:
            refused = client.request("OPTIONS", SETTINGS, host=HOSTILE_HOSTS[0], headers={"Origin": origin, **asked})
            echoed = refused.headers.get("access-control-allow-origin")
            answered = [k for k in ("access-control-allow-methods", "access-control-allow-headers", "access-control-max-age") if k in refused.headers]
            if refused.status != 403 or refused.code() != "request.host_not_allowed" or echoed not in (None, origin) or answered:
                wrong.append(f"{origin} to Host {HOSTILE_HOSTS[0]}: HTTP {refused.status} {refused.code()}, Allow-Origin {echoed!r}, preflight answers {answered}")
        report.check(
            "cors.host_first: a preflight from an allowed origin to a foreign Host is 403 request.host_not_allowed, not the 204 of the origin",
            not wrong, "; ".join(wrong),
        )

    def settings_read():
        """GET /settings (B6, docs/api.md 0.2.3): readable with the token, never without it, and the key is never in it."""
        anonymous = client.request("GET", SETTINGS, host=host)
        report.check(
            "settings.requires_token: GET /api/v1/settings without a token is 401 auth.token_missing",
            anonymous.status == 401 and anonymous.code() == "auth.token_missing", f"HTTP {anonymous.status} {anonymous.code()}",
        )
        read = client.request("GET", SETTINGS, host=host, headers=bearer)
        body = read.json() or {}
        ai = body.get("ai") if isinstance(body.get("ai"), dict) else {}
        wrong = []
        if read.status != 200:
            wrong.append(f"HTTP {read.status} {read.code()}")
        if not isinstance(body.get("language"), str) or not body.get("language"):
            wrong.append("language is not a non-empty string")
        if not isinstance(ai.get("enabled"), bool) or not isinstance(ai.get("apiKeyConfigured"), bool):
            wrong.append("ai.enabled and ai.apiKeyConfigured are not booleans")
        for member in ("baseUrl", "model"):
            if member not in ai or not (ai[member] is None or isinstance(ai[member], str)):
                wrong.append(f"ai.{member} is not a string or null")
        # The key is write-only: no member of the body may carry it, and the token is not in the body either.
        if "apiKey" in ai or "apiKey" in body or (config.token and config.token in read.text()):
            wrong.append("the answer carries a key member or the session token")
        if "application/json" not in read.headers.get("content-type", "").lower():
            wrong.append(f"Content-Type {read.headers.get('content-type')!r}")
        report.check(
            "settings.read: GET /api/v1/settings with the token is 200 JSON with language, ai.enabled, ai.baseUrl, ai.model and ai.apiKeyConfigured, and no key",
            not wrong, "; ".join(wrong),
        )
        for origin in config.origins:
            from_origin = client.request("GET", SETTINGS, host=host, headers={**bearer, "Origin": origin})
            echoed = from_origin.headers.get("access-control-allow-origin")
            report.check(
                f"settings.cors: {origin} gets 200 and its own Access-Control-Allow-Origin (never *) and Vary: Origin on GET /api/v1/settings",
                from_origin.status == 200 and echoed == origin and "origin" in header_values(from_origin, "vary"),
                f"HTTP {from_origin.status}, Access-Control-Allow-Origin {echoed!r}, Vary {from_origin.headers.get('vary')!r}",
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

    if external:
        external_configuration()
    attempt(report, "token", token_gate)
    attempt(report, "health", health_and_version)
    attempt(report, "host", hosts)
    attempt(report, "cors", cors)
    attempt(report, "settings", settings_read)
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


def scan_output(text, report, secrets):
    """The output of the Electron `external` run (CP13): there is some, and no secret is in it."""
    report.check("external.output: the run printed something to scan", bool(text.strip()), "no output was read")
    leaked = sum(1 for secret in secrets if secret and secret in text)
    report.check(f"external.secrets: none of the {len([s for s in secrets if s])} secrets is in the output of the Electron run (CP13)",
                 leaked == 0, f"{leaked} secret(s) found in the output")


def numeric_id(value):
    return value.isdigit() and int(value) > 0


def is_engine_endpoint(source):
    """A bind mount source that is a socket or a Windows named pipe (the Docker engine)."""
    path = source.replace("\\", "/").lower()
    return path.startswith(("//./pipe", "//?/pipe")) or path.endswith(".sock") or "docker.sock" in path


def container_problems(item, network):
    """What `docker inspect` of the running `desktop-external` container shows against what the run promises.
    Returns (check name, ok, detail) for each aspect; the name carries what was observed."""
    state, host, settings = item.get("State") or {}, item.get("HostConfig") or {}, item.get("NetworkSettings") or {}
    user = str((item.get("Config") or {}).get("User") or "")
    uid, _, gid = user.partition(":")
    drops = [str(c).upper() for c in host.get("CapDrop") or []]
    adds = [str(c).upper() for c in host.get("CapAdd") or []]
    options = [str(o).lower().replace("=", ":") for o in host.get("SecurityOpt") or []]
    unconfined = any("unconfined" in o or o in ("label:disable", "no-new-privileges:false") for o in options)
    bound = sorted({
        f"{port}->{b.get('HostIp', '')}:{b.get('HostPort', '')}"
        for source in (host.get("PortBindings") or {}, settings.get("Ports") or {})
        for port, bindings in source.items() for b in bindings or []
    })
    networks = sorted((settings.get("Networks") or {}).keys())
    namespaces = {key: str(host.get(key) or "") for key in ("PidMode", "IpcMode", "UTSMode", "UsernsMode")}
    shared = [f"{k}={v}" for k, v in namespaces.items() if v == "host" or v.startswith(("container:", "service:"))]
    # Every mount is a read-only bind or a tmpfs: a writable bind, a volume (it outlives the container) or any other
    # type fails, and so does a bind whose source is the Docker engine's socket or pipe.
    mounts = [m for m in item.get("Mounts") or [] if isinstance(m, dict)]
    socket = [m.get("Source") for m in mounts if is_engine_endpoint(str(m.get("Source", "")))]
    writable = [
        f"{m.get('Type')} {m.get('Destination')}" for m in mounts
        if not (m.get("Type") == "tmpfs" or (m.get("Type") == "bind" and m.get("RW") is False))
    ]
    # A run that is over before it is looked at is exited, not running; the flags it was started with are still there.
    # `StartedAt` of a container that never started is Docker's zero time.
    started = state.get("Running") is True or (
        state.get("Status") in ("exited", "dead") and str(state.get("StartedAt") or "") not in ("", "0001-01-01T00:00:00Z"))
    return [
        ("container.started: the container was started (running when it was inspected, or finished after running)", started,
         f"state {state.get('Status')!r}, StartedAt {state.get('StartedAt')!r}"),
        (f"container.user: runs as {user or 'root (no user set)'}, a numeric non-root uid:gid",
         numeric_id(uid) and numeric_id(gid), f"User {user!r}"),
        ("container.read_only: the root filesystem is read-only", host.get("ReadonlyRootfs") is True, f"ReadonlyRootfs {host.get('ReadonlyRootfs')!r}"),
        (f"container.capabilities: every capability dropped ({','.join(drops) or 'none'}), none added", "ALL" in drops and not adds,
         f"CapDrop {drops}, CapAdd {adds}"),
        ("container.no_new_privileges: no-new-privileges is on and no confinement is removed",
         ("no-new-privileges:true" in options or "no-new-privileges" in options) and not unconfined,
         f"SecurityOpt {host.get('SecurityOpt')!r}"),
        ("container.unprivileged: not privileged, no device, no namespace shared with the host or another container",
         host.get("Privileged") is False and not host.get("Devices") and not host.get("DeviceRequests") and not shared,
         f"Privileged {host.get('Privileged')!r}, Devices {host.get('Devices')!r}, shared {shared}"),
        ("container.no_published_ports: no port is published", not bound and host.get("PublishAllPorts") is False, f"published {bound}, PublishAllPorts {host.get('PublishAllPorts')!r}"),
        (f"container.network: only the network of the stack ({network or '?'})",
         bool(network) and networks == [network] and str(host.get("NetworkMode") or "") == network,
         f"networks {networks}, NetworkMode {host.get('NetworkMode')!r}, wanted {network!r}"),
        ("container.mounts: every mount is a read-only bind or a tmpfs, and none is a Docker socket or pipe", not writable and not socket,
         f"writable or other mounts {writable}, sockets {socket}"),
    ]


def check_container(text, report, network):
    """`docker inspect <container>` on stdin: a JSON array with the one container."""
    try:
        data = json.loads(text)
    except ValueError:
        return report.check("container.input: the output of `docker inspect` is readable", False, "not JSON")
    if not isinstance(data, list) or len(data) != 1 or not isinstance(data[0], dict):
        return report.check("container.input: `docker inspect` described exactly one container", False,
                            f"got {len(data) if isinstance(data, list) else type(data).__name__}")
    for name, ok, detail in container_problems(data[0], network):
        report.check(name, ok, detail)
    return None


def main(argv, env, stdin, out, err, sleep=time.sleep, clock=time.monotonic):
    config = Config(env)
    command = argv[0] if argv else ""
    flags = argv[1:]
    report = Report(config.secrets, out)
    if command == "checks" and set(flags) <= {"--frontend", "--external"}:
        if not config.token:
            print("smoke: SHIPCHECK_SESSION_TOKEN is not set in the smoke container", file=err)
            return 2
        client = Client(config.backend_url)
        if wait_until_ready(client, config, report, sleep, clock):
            client.seen.clear()
            backend_checks(config, report, client, external="--external" in flags)
            if "--frontend" in flags:
                frontend_checks(config, report)
        return report.finish()
    if command == "build-integrity" and not flags:
        if not config.token:
            print("smoke: SHIPCHECK_SESSION_TOKEN is not set in the smoke container", file=err)
            return 2
        client = Client(config.backend_url)
        if wait_until_ready(client, config, report, sleep, clock):
            client.seen.clear()
            # Imported here: `python -I` does not put this folder on the path, and the other commands do not need it.
            sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
            import smoke_bi
            attempt(report, "bi", lambda: smoke_bi.build_integrity_checks(config, report, client, f"{LOOPBACK}:{config.backend_port}", sleep, clock))
            bad = [f"{what} HTTP {r.status}" for what, r in client.seen if r.headers.get("cache-control", "").lower() != "no-store"]
            report.check(f"bi.no_store: Cache-Control: no-store on all {len(client.seen)} responses", not bad, "; ".join(bad[:5]))
        return report.finish()
    if command == "performance-budget" and not flags:
        if not config.token:
            print("smoke: SHIPCHECK_SESSION_TOKEN is not set in the smoke container", file=err)
            return 2
        client = Client(config.backend_url)
        if wait_until_ready(client, config, report, sleep, clock):
            client.seen.clear()
            # Imported here: `python -I` does not put this folder on the path, and the other commands do not need it.
            sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
            import smoke_pb
            attempt(report, "pb", lambda: smoke_pb.performance_budget_checks(config, report, client, f"{LOOPBACK}:{config.backend_port}", sleep, clock))
            bad = [f"{what} HTTP {r.status}" for what, r in client.seen if r.headers.get("cache-control", "").lower() != "no-store"]
            report.check(f"pb.no_store: Cache-Control: no-store on all {len(client.seen)} responses", not bad, "; ".join(bad[:5]))
        return report.finish()
    if command == "audio-cues" and not flags:
        if not config.token:
            print("smoke: SHIPCHECK_SESSION_TOKEN is not set in the smoke container", file=err)
            return 2
        client = Client(config.backend_url)
        if wait_until_ready(client, config, report, sleep, clock):
            client.seen.clear()
            # Imported here: `python -I` does not put this folder on the path, and the other commands do not need it.
            sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
            import smoke_ac
            attempt(report, "ac", lambda: smoke_ac.audio_cues_checks(config, report, client, f"{LOOPBACK}:{config.backend_port}", sleep, clock))
            bad = [f"{what} HTTP {r.status}" for what, r in client.seen if r.headers.get("cache-control", "").lower() != "no-store"]
            report.check(f"ac.no_store: Cache-Control: no-store on all {len(client.seen)} responses", not bad, "; ".join(bad[:5]))
        return report.finish()
    if command == "ui-contrast" and not flags:
        if not config.token:
            print("smoke: SHIPCHECK_SESSION_TOKEN is not set in the smoke container", file=err)
            return 2
        client = Client(config.backend_url)
        if wait_until_ready(client, config, report, sleep, clock):
            client.seen.clear()
            # Imported here: `python -I` does not put this folder on the path, and the other commands do not need it.
            sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
            import smoke_uc
            attempt(report, "uc", lambda: smoke_uc.ui_contrast_checks(config, report, client, f"{LOOPBACK}:{config.backend_port}", sleep, clock))
            bad = [f"{what} HTTP {r.status}" for what, r in client.seen if r.headers.get("cache-control", "").lower() != "no-store"]
            report.check(f"uc.no_store: Cache-Control: no-store on all {len(client.seen)} responses", not bad, "; ".join(bad[:5]))
        return report.finish()
    if command == "layout-stress" and not flags:
        if not config.token:
            print("smoke: SHIPCHECK_SESSION_TOKEN is not set in the smoke container", file=err)
            return 2
        client = Client(config.backend_url)
        if wait_until_ready(client, config, report, sleep, clock):
            client.seen.clear()
            # Imported here: `python -I` does not put this folder on the path, and the other commands do not need it.
            sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
            import smoke_ls
            attempt(report, "ls", lambda: smoke_ls.layout_stress_checks(config, report, client, f"{LOOPBACK}:{config.backend_port}", sleep, clock))
            bad = [f"{what} HTTP {r.status}" for what, r in client.seen if r.headers.get("cache-control", "").lower() != "no-store"]
            report.check(f"ls.no_store: Cache-Control: no-store on all {len(client.seen)} responses", not bad, "; ".join(bad[:5]))
        return report.finish()
    if command == "session-stability" and not flags:
        if not config.token:
            print("smoke: SHIPCHECK_SESSION_TOKEN is not set in the smoke container", file=err)
            return 2
        client = Client(config.backend_url)
        if wait_until_ready(client, config, report, sleep, clock):
            client.seen.clear()
            # Imported here: `python -I` does not put this folder on the path, and the other commands do not need it.
            sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
            import smoke_ss
            attempt(report, "ss", lambda: smoke_ss.session_stability_checks(config, report, client, f"{LOOPBACK}:{config.backend_port}", sleep, clock))
            bad = [f"{what} HTTP {r.status}" for what, r in client.seen if r.headers.get("cache-control", "").lower() != "no-store"]
            report.check(f"ss.no_store: Cache-Control: no-store on all {len(client.seen)} responses", not bad, "; ".join(bad[:5]))
        return report.finish()
    if command in ("exporters", "exporters-godot3", "exporters-unreal", "exporters-renpy", "exporters-monogame", "exporters-fna") and not flags:
        if not config.token:
            print("smoke: SHIPCHECK_SESSION_TOKEN is not set in the smoke container", file=err)
            return 2
        client = Client(config.backend_url)
        if wait_until_ready(client, config, report, sleep, clock):
            client.seen.clear()
            # Imported here: `python -I` does not put this folder on the path, and the other commands do not need it.
            sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
            import smoke_ex
            tree = {"exporters-godot3": "godot3", "exporters-unreal": "unreal", "exporters-renpy": "renpy", "exporters-monogame": "monogame", "exporters-fna": "fna"}.get(command, "godot")
            prefix = smoke_ex.TREES[tree][1]
            attempt(report, prefix, lambda: smoke_ex.exporters_checks(config, report, client, f"{LOOPBACK}:{config.backend_port}", sleep, clock, tree))
            bad = [f"{what} HTTP {r.status}" for what, r in client.seen if r.headers.get("cache-control", "").lower() != "no-store"]
            report.check(f"{prefix}.no_store: Cache-Control: no-store on all {len(client.seen)} responses", not bad, "; ".join(bad[:5]))
        return report.finish()
    if command == "container" and not flags:
        if not config.external_network:
            print("smoke: SMOKE_EXTERNAL_NETWORK is not set in the smoke container", file=err)
            return 2
        check_container(stdin.read(), report, config.external_network)
        return report.finish()
    if command in ("output", "logs") and not flags and not report.secrets:
        # Fail closed: a scan with nothing to look for would pass every output, so it is not run.
        print("smoke: no secret is set in the smoke container (SHIPCHECK_SESSION_TOKEN), so there is nothing to look for in the output", file=err)
        return 2
    if command == "output" and not flags:
        scan_output(stdin.read(), report, config.secrets)
        return report.finish()
    if command == "ports" and not flags:
        published = {"backend": config.backend_port, "frontend-dev": config.frontend_port}
        check_ports(stdin.read(), report, published_ports=published)
        return report.finish()
    if command == "logs" and not flags:
        scan_logs(stdin.read(), report, config.secrets)
        return report.finish()
    print("usage: smoke.py checks [--frontend] [--external] | build-integrity | performance-budget | audio-cues | ui-contrast | layout-stress | session-stability | exporters | exporters-godot3 | exporters-unreal | exporters-renpy | exporters-monogame | exporters-fna | ports | logs | container | output", file=err)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:], os.environ, sys.stdin, sys.stdout, sys.stderr))
