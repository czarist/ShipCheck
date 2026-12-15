"""Tests of infra/scripts/smoke.py (task X2): `make smoke`.

The smoke checks are only worth something if they can fail. Here they run against an in-process fake of
the backend contract (docs/api.md) and of the Angular dev proxy, once without faults (everything passes)
and once per injected fault (the matching check fails, the exit status is 1, the token is never printed).
The container has no network but has loopback, which is all these tests use. Run with `make test-infra`.
"""
import http.client
import io
import json
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import smoke  # noqa: E402

TOKEN = "T0kenForTheFakeBackend-0123456789abcdefghijklmnopqr"
PASSWORD = "database-password-of-the-fake"
VERSION = "9.8.7.6"
ORIGIN = "http://localhost:4200"
SECOND_ORIGIN = "app://shipcheck"


class Server:
    def __init__(self, handler_class):
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), handler_class)
        self.url = f"http://127.0.0.1:{self.httpd.server_address[1]}"
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(5)


def fake_backend(faults=frozenset(), origins=(ORIGIN,), methods="GET, PATCH, OPTIONS", api_version="0.1.1"):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"

        def log_message(self, *args):
            pass

        def send(self, status, body=None, headers=None, no_store=True):
            payload = b"" if body is None else json.dumps(body).encode()
            self.send_response(status)
            for name, value in (headers or {}).items():
                self.send_header(name, value)
            if no_store and not ("no_store_missing" in faults and self.path.endswith("no-such-route")):
                self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def do_OPTIONS(self):
            host = self.headers.get("Host", "")
            origin = self.headers.get("Origin", "")
            if host.split(":")[0] not in ("127.0.0.1", "localhost", "backend") and "foreign_host_accepted" not in faults:
                return self.send(403, {"code": "request.host_not_allowed", "params": {}})
            if origin in origins or "hostile_origin_allowed" in faults:
                allow = "*" if "preflight_wildcard" in faults else origin
                answer = {
                    "Access-Control-Allow-Origin": allow,
                    "Access-Control-Allow-Methods": "GET" if "preflight_few_methods" in faults else "*" if "preflight_any_method" in faults else methods,
                    "Access-Control-Allow-Headers": "Authorization" if "preflight_few_headers" in faults else "Authorization, Content-Type",
                    "Access-Control-Max-Age": "86400" if "preflight_max_age" in faults else "600",
                }
                if "preflight_no_vary" not in faults:
                    answer["Vary"] = "Origin"
                if "only_second_origin_broken" in faults and origin == SECOND_ORIGIN:
                    answer["Access-Control-Allow-Origin"] = ORIGIN
                return self.send(204, headers=answer)
            return self.send(403)

        def do_GET(self):
            host = self.headers.get("Host", "")
            if host.split(":")[0] not in ("127.0.0.1", "localhost", "backend") and "foreign_host_accepted" not in faults:
                return self.send(403, {"code": "request.host_not_allowed", "params": {}})
            cors = {}
            origin = self.headers.get("Origin")
            if origin in origins or (origin and "hostile_origin_allowed" in faults):
                cors = {"Access-Control-Allow-Origin": origin}
                if "response_no_vary" not in faults:
                    cors["Vary"] = "Origin"
            auth = self.headers.get("Authorization")
            if self.path.endswith("no-such-route") and "not_found_before_token" in faults and auth is None:
                return self.send(404, {"code": "resource.not_found", "params": {}}, cors)
            if not (self.path.endswith("/health") and "health_open" in faults):
                if auth is None:
                    return self.send(401, {"code": "auth.token_missing", "params": {}}, {"WWW-Authenticate": "Bearer"})
                if auth != f"Bearer {TOKEN}":
                    body = {"code": "auth.token_invalid", "params": {}}
                    if "echo_token" in faults:
                        body["echo"] = TOKEN
                    return self.send(401, body, {} if "wrong_token_no_challenge" in faults else {"WWW-Authenticate": "Bearer"})
            if self.path == "/api/v1/health":
                if "db_down" in faults:
                    return self.send(503, {"status": "DOWN", "checks": {"database": "DOWN"}}, cors)
                return self.send(200, {"status": "UP", "checks": {"database": "UP"}}, cors)
            if self.path == "/api/v1/version":
                shown = "0.0.0.1" if "version_mismatch" in faults else VERSION
                shown_api = {"api_missing": None, "api_junk": "v1", "api_two_parts": "0.2", "api_empty": ""}.get(
                    next((f for f in faults if f.startswith("api_")), ""), api_version)
                body = {"version": shown} if shown_api is None else {"version": shown, "apiVersion": shown_api}
                return self.send(200, body, cors)
            code = "request.not_found" if "old_not_found_code" in faults else "resource.not_found"
            return self.send(404, {"code": code, "params": {}}, cors)

    return Handler


def fake_frontend(backend_url, faults=frozenset()):
    """What the Angular dev server does: serves the shell and proxies /api with the token."""
    backend = backend_url.split("//")[1]
    host, port = backend.split(":")

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"

        def log_message(self, *args):
            pass

        def reply(self, status, body, content_type="application/json", extra=None):
            payload = body if isinstance(body, bytes) else body.encode()
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            for name, value in (extra or {}).items():
                self.send_header(name, value)
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def do_GET(self):
            if self.headers.get("Host", "").split(":")[0] != "localhost" and "foreign_host_served" not in faults:
                return self.reply(403, "Blocked request. This host is not allowed.", "text/plain")
            if self.path == "/":
                return self.reply(200, '<html><app-root></app-root><script src="main.js" type="module"></script>'
                                       '<link rel="stylesheet" href="styles.css"></html>', "text/html")
            if self.path == "/main.js":
                leak = f"const t='{TOKEN}';" if "token_in_bundle" in faults else "console.log(1);"
                return self.reply(200, leak, "text/javascript")
            if self.path == "/styles.css":
                return self.reply(200, "body{}", "text/css")
            if self.path.startswith("/api/"):
                headers = {} if "proxy_without_token" in faults else {"Authorization": f"Bearer {TOKEN}"}
                if "keeps_browser_header" in faults and self.headers.get("Authorization"):
                    headers = {"Authorization": self.headers["Authorization"]}
                connection = http.client.HTTPConnection(host, int(port), timeout=5)
                connection.request("GET", self.path, headers={"Host": f"backend:{port}", **headers})
                upstream = connection.getresponse()
                body = upstream.read()
                extra = {} if "proxy_drops_no_store" in faults else {"Cache-Control": "no-store"}
                if "token_in_header" in faults:
                    extra["X-Debug"] = TOKEN
                connection.close()
                return self.reply(upstream.status, body, extra=extra)
            return self.reply(404, "{}")

    return Handler


def run_smoke(argv, env_extra=None, stdin="", backend_url=None, frontend_url=None, version=VERSION):
    with tempfile.TemporaryDirectory() as folder:
        version_file = Path(folder) / "VERSION"
        version_file.write_text(version + "\n", encoding="utf-8")
        env = {
            "SHIPCHECK_SESSION_TOKEN": TOKEN,
            "POSTGRES_PASSWORD": PASSWORD,
            "SHIPCHECK_ALLOWED_ORIGINS": ORIGIN,
            "SHIPCHECK_ALLOWED_HOSTS": "backend",
            "SMOKE_BACKEND_URL": backend_url or "http://127.0.0.1:9",
            "SMOKE_FRONTEND_URL": frontend_url or "http://127.0.0.1:9",
            "SMOKE_VERSION_FILE": str(version_file),
            "SMOKE_START_TIMEOUT_S": "0",
            **(env_extra or {}),
        }
        out, err = io.StringIO(), io.StringIO()
        code = smoke.main(argv, env, io.StringIO(stdin), out, err, sleep=lambda s: None)
        return code, out.getvalue(), err.getvalue()


def failed_names(output):
    return [line.split(":")[0][5:] for line in output.splitlines() if line.startswith("FAIL")]


class BackendChecks(unittest.TestCase):
    def smoke(self, *faults):
        with Server(fake_backend(frozenset(faults))) as backend:
            return run_smoke(["checks"], backend_url=backend.url)

    def test_a_conforming_backend_passes_every_check(self):
        code, out, err = self.smoke()
        self.assertEqual((code, err), (0, ""), out)
        self.assertEqual(failed_names(out), [])
        self.assertIn("smoke: 14 of 14 checks passed", out)
        for name in ("backend.ready", "token.missing", "token.wrong", "health.up", "version.matches", "host.foreign",
                     "host.allowed", "cors.preflight_allowed", "cors.preflight_refused", "cors.exact_origin",
                     "cors.no_origin_for_others", "routing.not_found", "routing.unauthenticated_first", "no_store"):
            self.assertIn(f"ok   {name}", out)

    def test_the_methods_of_contract_0_2_0_and_its_version_pass_too(self):
        # docs/api.md 0.2.0 answers GET, POST, PATCH, DELETE, OPTIONS; the check is a floor, not an exact set.
        with Server(fake_backend(methods="GET, POST, PATCH, DELETE, OPTIONS", api_version="0.2.0")) as backend:
            code, out, err = run_smoke(["checks"], backend_url=backend.url)
        self.assertEqual((code, err), (0, ""), out)

    def test_every_configured_origin_is_checked(self):
        env = {"SHIPCHECK_ALLOWED_ORIGINS": f"{ORIGIN},{SECOND_ORIGIN}"}
        with Server(fake_backend(origins=(ORIGIN, SECOND_ORIGIN))) as backend:
            code, out, err = run_smoke(["checks"], backend_url=backend.url, env_extra=env)
        self.assertEqual((code, err), (0, ""), out)
        self.assertIn("smoke: 16 of 16 checks passed", out)
        for origin in (ORIGIN, SECOND_ORIGIN):
            self.assertIn(f"ok   cors.preflight_allowed: {origin} ", out)
            self.assertIn(f"ok   cors.exact_origin: {origin} ", out)

    def test_a_second_origin_that_is_wrong_is_caught_though_the_first_is_fine(self):
        env = {"SHIPCHECK_ALLOWED_ORIGINS": f"{ORIGIN},{SECOND_ORIGIN}"}
        with Server(fake_backend(frozenset({"only_second_origin_broken"}), origins=(ORIGIN, SECOND_ORIGIN))) as backend:
            code, out, _ = run_smoke(["checks"], backend_url=backend.url, env_extra=env)
        self.assertEqual(code, 1)
        self.assertIn(f"FAIL cors.preflight_allowed: {SECOND_ORIGIN} ", out)
        self.assertIn(f"ok   cors.preflight_allowed: {ORIGIN} ", out)

    def test_an_origin_missing_from_the_configuration_of_the_backend_is_caught(self):
        env = {"SHIPCHECK_ALLOWED_ORIGINS": f"{ORIGIN},{SECOND_ORIGIN}"}
        with Server(fake_backend()) as backend:  # the backend only knows the first origin
            code, out, _ = run_smoke(["checks"], backend_url=backend.url, env_extra=env)
        self.assertEqual(code, 1)
        self.assertIn(f"FAIL cors.preflight_allowed: {SECOND_ORIGIN} ", out)

    def expect_failure(self, fault, *names):
        code, out, err = self.smoke(fault)
        self.assertEqual(code, 1, f"{fault}: {out}")
        failing = failed_names(out)
        for name in names:
            self.assertIn(name, failing, f"{fault}: {out}")
        self.assertNotIn(TOKEN, out + err, f"{fault} printed the token")
        return out

    def test_health_without_a_token_is_caught(self):
        self.expect_failure("health_open", "token.missing")

    def test_a_token_echoed_in_an_error_is_caught_and_not_printed(self):
        out = self.expect_failure("echo_token", "token.wrong")
        self.assertIn("token.wrong", out)

    def test_a_foreign_host_that_is_served_is_caught(self):
        self.expect_failure("foreign_host_accepted", "host.foreign")

    def test_a_version_that_differs_from_the_version_file_is_caught(self):
        out = self.expect_failure("version_mismatch", "version.matches")
        self.assertIn("rebuild the image", out)

    def test_a_response_without_no_store_is_caught(self):
        self.expect_failure("no_store_missing", "no_store")

    def test_a_wildcard_cors_answer_is_caught(self):
        self.expect_failure("preflight_wildcard", "cors.preflight_allowed")

    def test_each_part_of_the_preflight_answer_is_checked(self):
        for fault in ("preflight_few_methods", "preflight_any_method", "preflight_few_headers", "preflight_max_age", "preflight_no_vary"):
            with self.subTest(fault=fault):
                self.expect_failure(fault, "cors.preflight_allowed")

    def test_a_response_to_an_allowed_origin_without_vary_origin_is_caught(self):
        self.expect_failure("response_no_vary", "cors.exact_origin")

    def test_a_wrong_token_answer_without_the_bearer_challenge_is_caught(self):
        self.expect_failure("wrong_token_no_challenge", "token.wrong")

    def test_an_unknown_route_must_give_the_code_of_the_contract(self):
        self.expect_failure("old_not_found_code", "routing.not_found")

    def test_an_unknown_route_without_a_token_must_be_401_not_404(self):
        self.expect_failure("not_found_before_token", "routing.unauthenticated_first")

    def test_an_api_version_that_is_not_semver_shaped_is_caught(self):
        for fault in ("api_missing", "api_junk", "api_two_parts", "api_empty"):
            with self.subTest(fault=fault):
                self.expect_failure(fault, "version.matches")

    def test_a_hostile_origin_that_is_allowed_is_caught(self):
        self.expect_failure("hostile_origin_allowed", "cors.preflight_refused", "cors.no_origin_for_others")

    def test_a_backend_whose_database_is_down_is_never_ready(self):
        out = self.expect_failure("db_down", "backend.ready")
        self.assertNotIn("token.missing", out, "no check runs against a backend that is not ready")

    def test_nothing_listening_is_a_failed_readiness_not_a_crash(self):
        code, out, err = run_smoke(["checks"])
        self.assertEqual(code, 1)
        self.assertIn("FAIL backend.ready", out)
        self.assertEqual(err, "")

    def test_the_wait_polls_until_the_backend_answers(self):
        calls = []
        with Server(fake_backend()) as backend:
            config = smoke.Config({"SHIPCHECK_SESSION_TOKEN": TOKEN, "SMOKE_START_TIMEOUT_S": "30"})
            client = smoke.Client(backend.url)
            original = client.request

            def refuse_twice(*args, **kwargs):
                calls.append(1)
                if len(calls) <= 2:
                    raise ConnectionRefusedError("not yet")
                return original(*args, **kwargs)

            client.request = refuse_twice
            report = smoke.Report([TOKEN], io.StringIO())
            self.assertTrue(smoke.wait_until_ready(client, config, report, sleep=lambda s: None))
            self.assertEqual(len(calls), 3)

    def test_the_wait_gives_up_after_the_timeout(self):
        ticks = iter(range(0, 1000, 10))
        config = smoke.Config({"SHIPCHECK_SESSION_TOKEN": TOKEN, "SMOKE_START_TIMEOUT_S": "25"})
        report = smoke.Report([TOKEN], io.StringIO())
        self.assertFalse(smoke.wait_until_ready(smoke.Client("http://127.0.0.1:9"), config, report, sleep=lambda s: None, clock=lambda: next(ticks)))
        self.assertIn("after 25 s", report.out.getvalue())


class FrontendChecks(unittest.TestCase):
    def smoke(self, *faults):
        with Server(fake_backend()) as backend, Server(fake_frontend(backend.url, frozenset(faults))) as frontend:
            return run_smoke(["checks", "--frontend"], backend_url=backend.url, frontend_url=frontend.url)

    def test_a_conforming_dev_proxy_passes(self):
        code, out, err = self.smoke()
        self.assertEqual((code, err), (0, ""), out)
        for name in ("frontend.page", "frontend.proxy_adds_token", "frontend.proxy_replaces_authorization",
                     "frontend.proxy_no_store", "frontend.host_foreign", "frontend.token_not_exposed"):
            self.assertIn(f"ok   {name}", out)
        self.assertIn("smoke: 20 of 20 checks passed", out)

    def test_a_dev_server_that_answers_another_host_is_caught(self):
        self.expect_failure("foreign_host_served", "frontend.host_foreign")

    def expect_failure(self, fault, *names):
        code, out, err = self.smoke(fault)
        self.assertEqual(code, 1, f"{fault}: {out}")
        for name in names:
            self.assertIn(name, failed_names(out), f"{fault}: {out}")
        self.assertNotIn(TOKEN, out + err, f"{fault} printed the token")

    def test_a_proxy_that_adds_no_token_is_caught(self):
        self.expect_failure("proxy_without_token", "frontend.proxy_adds_token")

    def test_a_proxy_that_keeps_the_browsers_authorization_is_caught(self):
        self.expect_failure("keeps_browser_header", "frontend.proxy_replaces_authorization")

    def test_a_proxy_that_drops_no_store_is_caught(self):
        self.expect_failure("proxy_drops_no_store", "frontend.proxy_no_store")

    def test_a_token_in_a_served_script_is_caught_and_not_printed(self):
        self.expect_failure("token_in_bundle", "frontend.token_not_exposed")

    def test_a_token_in_a_response_header_is_caught(self):
        self.expect_failure("token_in_header", "frontend.token_not_exposed")

    def test_a_dev_server_that_is_down_fails_without_crashing(self):
        with Server(fake_backend()) as backend:
            code, out, err = run_smoke(["checks", "--frontend"], backend_url=backend.url)
        self.assertEqual(code, 1)
        self.assertIn("FAIL frontend.page", out)
        self.assertEqual(err, "")


def ps_line(service, state="running", publishers=()):
    return json.dumps({"Service": service, "State": state, "Publishers": [
        {"URL": url, "TargetPort": target, "PublishedPort": published, "Protocol": "tcp"} for url, target, published in publishers
    ]})


GOOD_PS = [
    ps_line("postgres", publishers=[("", 5432, 0)]),
    ps_line("backend", publishers=[("127.0.0.1", 8080, 8080)]),
]


class Ports(unittest.TestCase):
    def check(self, lines, array=False, env=None):
        text = "[" + ",".join(lines) + "]" if array else "\n".join(lines)
        return run_smoke(["ports"], stdin=text, env_extra=env)

    def test_postgres_internal_and_backend_on_loopback_pass(self):
        for array in (False, True):
            with self.subTest(array=array):
                code, out, err = self.check(GOOD_PS, array=array)
                self.assertEqual((code, err), (0, ""), out)
                self.assertIn("ports.backend: published only as 127.0.0.1:8080 -> 8080", out)

    def test_the_frontend_is_checked_when_it_runs(self):
        lines = GOOD_PS + [ps_line("frontend-dev", publishers=[("127.0.0.1", 4200, 4200)])]
        self.assertEqual(self.check(lines)[0], 0)
        lines[-1] = ps_line("frontend-dev", publishers=[("0.0.0.0", 4200, 4200)])
        code, out, _ = self.check(lines)
        self.assertEqual(code, 1)
        self.assertIn("FAIL ports.frontend-dev", out)

    def test_every_way_to_publish_beyond_loopback_is_refused(self):
        for url in ("0.0.0.0", "::", "", "192.168.1.5"):
            with self.subTest(url=url):
                lines = [GOOD_PS[0], ps_line("backend", publishers=[(url, 8080, 8080)])]
                code, out, _ = self.check(lines)
                self.assertEqual(code, 1)
                self.assertIn("FAIL ports.backend", out)

    def test_postgres_published_anywhere_is_refused(self):
        for url in ("127.0.0.1", "0.0.0.0"):
            with self.subTest(url=url):
                lines = [ps_line("postgres", publishers=[(url, 5432, 5432)]), GOOD_PS[1]]
                code, out, _ = self.check(lines)
                self.assertEqual(code, 1)
                self.assertIn("FAIL ports.postgres", out)

    def test_the_published_port_must_be_the_configured_one(self):
        code, out, _ = self.check(GOOD_PS, env={"SMOKE_BACKEND_PUBLISHED_PORT": "18080"})
        self.assertEqual(code, 1)
        self.assertIn("FAIL ports.backend", out)
        lines = [GOOD_PS[0], ps_line("backend", publishers=[("127.0.0.1", 8080, 18080)])]
        self.assertEqual(self.check(lines, env={"SMOKE_BACKEND_PUBLISHED_PORT": "18080"})[0], 0)

    def test_the_wrong_container_port_is_refused(self):
        lines = [GOOD_PS[0], ps_line("backend", publishers=[("127.0.0.1", 9000, 8080)])]
        self.assertEqual(self.check(lines)[0], 1)

    def test_an_unexpected_service_must_publish_nothing(self):
        lines = GOOD_PS + [ps_line("something-else", publishers=[("127.0.0.1", 9, 9999)])]
        code, out, _ = self.check(lines)
        self.assertEqual(code, 1)
        self.assertIn("FAIL ports.something-else", out)
        self.assertEqual(self.check(GOOD_PS + [ps_line("infra-smoke", publishers=[])])[0], 0)

    def test_a_stack_that_is_not_running_fails_instead_of_passing_vacuously(self):
        for lines in ([], [GOOD_PS[0]], [GOOD_PS[0], ps_line("backend", state="exited")]):
            with self.subTest(lines=len(lines)):
                self.assertEqual(self.check(lines)[0], 1)

    def test_unreadable_input_fails(self):
        self.assertEqual(run_smoke(["ports"], stdin="not json")[0], 1)

    def test_a_backend_without_a_published_port_is_refused(self):
        self.assertEqual(self.check([GOOD_PS[0], json.dumps({"Service": "backend", "State": "running", "Publishers": None})])[0], 1)


class RealCapture(unittest.TestCase):
    """The parser against `docker compose ps --all --format json` as the real Compose printed it.

    infra/tests/fixtures/compose-ps-x2.ndjson was captured on 2026-12-15 from the real stack (`make up` with
    BACKEND_PORT=18080 and FRONTEND_PORT=14200, Docker Engine 29.10.1, Compose v5.8.1 on Docker Desktop): one JSON
    object per line, three services. Only what names the host or the run was replaced (ids, dates, labels, mounts,
    the command, the project name); every key and the shape of every value are the ones Compose printed.
    """

    TEXT = (Path(__file__).resolve().parent / "fixtures" / "compose-ps-x2.ndjson").read_text(encoding="utf-8")
    ENV = {"SMOKE_BACKEND_PUBLISHED_PORT": "18080", "SMOKE_FRONTEND_PUBLISHED_PORT": "14200"}

    def rows(self):
        return [json.loads(line) for line in self.TEXT.splitlines()]

    def check(self, rows, env=None):
        return run_smoke(["ports"], stdin="\n".join(json.dumps(row) for row in rows), env_extra=env or self.ENV)

    def test_the_capture_has_the_shape_the_parser_relies_on(self):
        rows = self.rows()
        self.assertEqual(sorted(row["Service"] for row in rows), ["backend", "frontend-dev", "postgres"])
        for row in rows:
            self.assertEqual(row["State"], "running")
            self.assertEqual(sorted(row["Publishers"][0]), ["Protocol", "PublishedPort", "TargetPort", "URL"])
        by_service = {row["Service"]: row["Publishers"][0] for row in rows}
        self.assertEqual((by_service["backend"]["URL"], by_service["backend"]["PublishedPort"]), ("127.0.0.1", 18080))
        self.assertEqual((by_service["postgres"]["URL"], by_service["postgres"]["PublishedPort"]), ("", 0))

    def test_the_capture_passes_with_the_ports_it_was_taken_with(self):
        code, out, err = run_smoke(["ports"], stdin=self.TEXT, env_extra=self.ENV)
        self.assertEqual((code, err), (0, ""), out)
        self.assertIn("smoke: 4 of 4 checks passed", out)

    def test_the_same_capture_as_a_json_array_passes_too(self):
        code, out, _ = run_smoke(["ports"], stdin="[" + ",".join(self.TEXT.splitlines()) + "]", env_extra=self.ENV)
        self.assertEqual(code, 0, out)

    def test_another_configured_port_fails_against_the_capture(self):
        self.assertEqual(run_smoke(["ports"], stdin=self.TEXT)[0], 1)  # the defaults 8080 and 4200

    def test_each_mutation_of_the_capture_fails(self):
        def publish(service, url, port=None):
            def change(rows):
                for row in rows:
                    if row["Service"] == service:
                        row["Publishers"][0]["URL"] = url
                        if port is not None:
                            row["Publishers"][0]["PublishedPort"] = port
            return change

        def stop(service):
            def change(rows):
                for row in rows:
                    if row["Service"] == service:
                        row["State"] = "exited"
            return change

        mutations = {
            "backend on all interfaces": publish("backend", "0.0.0.0"),
            "backend on ::": publish("backend", "::"),
            "dev server on all interfaces": publish("frontend-dev", "0.0.0.0"),
            "postgres published on loopback": publish("postgres", "127.0.0.1", 5432),
            "postgres published on all interfaces": publish("postgres", "0.0.0.0", 5432),
            "backend stopped": stop("backend"),
            "postgres stopped": stop("postgres"),
        }
        for name, mutate in mutations.items():
            with self.subTest(mutation=name):
                rows = self.rows()
                mutate(rows)
                code, out, _ = self.check(rows)
                self.assertEqual(code, 1, out)
                self.assertIn("FAIL", out)


class Logs(unittest.TestCase):
    def test_a_clean_log_passes(self):
        code, out, _ = run_smoke(["logs"], stdin="INFO started\nINFO listening\n")
        self.assertEqual(code, 0, out)
        self.assertIn("none of the 2 secrets", out)

    def test_the_token_in_a_log_fails_and_is_not_printed(self):
        code, out, err = run_smoke(["logs"], stdin=f"INFO started\nDEBUG header Authorization: Bearer {TOKEN}\n")
        self.assertEqual(code, 1)
        self.assertIn("FAIL logs.secrets", out)
        self.assertNotIn(TOKEN, out + err)

    def test_the_database_password_in_a_log_fails_and_is_not_printed(self):
        code, out, err = run_smoke(["logs"], stdin=f"jdbc password={PASSWORD}\n")
        self.assertEqual(code, 1)
        self.assertNotIn(PASSWORD, out + err)

    def test_a_short_password_is_not_scanned_for_it_would_match_ordinary_words(self):
        code, out, _ = run_smoke(["logs"], stdin="INFO shipcheck started\n", env_extra={"POSTGRES_PASSWORD": "shipcheck"})
        self.assertEqual(code, 0, out)
        self.assertIn("none of the 1 secrets", out)

    def test_an_empty_log_fails_instead_of_passing_vacuously(self):
        for text in ("", "\n  \n"):
            with self.subTest(text=repr(text)):
                code, out, _ = run_smoke(["logs"], stdin=text)
                self.assertEqual(code, 1)
                self.assertIn("FAIL logs.input", out)


class Command(unittest.TestCase):
    def test_usage_errors_are_status_2(self):
        for argv in ([], ["nope"], ["checks", "--nope"], ["ports", "extra"], ["logs", "extra"]):
            with self.subTest(argv=argv):
                code, out, err = run_smoke(argv)
                self.assertEqual((code, out), (2, ""))
                self.assertIn("usage:", err)

    def test_checks_without_a_token_is_a_configuration_error(self):
        code, out, err = run_smoke(["checks"], env_extra={"SHIPCHECK_SESSION_TOKEN": ""})
        self.assertEqual((code, out), (2, ""))
        self.assertIn("SHIPCHECK_SESSION_TOKEN", err)

    def test_the_report_redacts_anything_it_is_told_is_secret(self):
        out = io.StringIO()
        report = smoke.Report(["hunter2-hunter2"], out)
        report.check("x", False, "the server said hunter2-hunter2")
        self.assertNotIn("hunter2", out.getvalue())
        self.assertIn("***", out.getvalue())

    def test_a_run_with_no_checks_is_not_a_pass(self):
        self.assertEqual(smoke.Report([], io.StringIO()).finish(), 1)


if __name__ == "__main__":
    unittest.main()
