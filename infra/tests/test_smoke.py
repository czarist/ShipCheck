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
    hosts = ("127.0.0.1", "localhost") if "backend_host_refused" in faults else ("127.0.0.1", "localhost", "backend")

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
            if host.split(":")[0] not in hosts and "foreign_host_accepted" not in faults:
                refusal = {}
                if "cors_on_host_refusal" in faults and origin in origins:
                    refusal = {"Access-Control-Allow-Origin": origin, "Vary": "Origin"}
                if "host_refusal_wildcard" in faults:
                    refusal = {"Access-Control-Allow-Origin": "*"}
                if "host_refusal_other_origin" in faults:
                    refusal = {"Access-Control-Allow-Origin": "https://evil.example"}
                for fault, header in (("host_refusal_methods", "Access-Control-Allow-Methods"), ("host_refusal_headers", "Access-Control-Allow-Headers"),
                                      ("host_refusal_max_age", "Access-Control-Max-Age")):
                    if fault in faults:
                        refusal[header] = "600"
                return self.send(403, {"code": "request.host_not_allowed", "params": {}}, refusal or None)
            prefix_allowed = bool({"prefix_origin_allowed", "prefix_preflight_allowed"} & faults) and any(origin.startswith(o) for o in origins)
            null_allowed = origin == "null" and "null_preflight_allowed" in faults
            if origin in origins or "hostile_origin_allowed" in faults or prefix_allowed or null_allowed:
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
            if host.split(":")[0] not in hosts and "foreign_host_accepted" not in faults:
                return self.send(403, {"code": "request.host_not_allowed", "params": {}})
            cors = {}
            origin = self.headers.get("Origin")
            prefix_allowed = bool({"prefix_origin_allowed", "prefix_get_allowed"} & faults) and origin and any(origin.startswith(o) for o in origins)
            null_allowed = origin == "null" and "null_get_allowed" in faults
            if origin in origins or (origin and "hostile_origin_allowed" in faults) or prefix_allowed or null_allowed:
                cors = {"Access-Control-Allow-Origin": origin}
                if "response_no_vary" not in faults:
                    cors["Vary"] = "Origin"
            auth = self.headers.get("Authorization")
            if self.path.endswith("no-such-route") and "not_found_before_token" in faults and auth is None:
                return self.send(404, {"code": "resource.not_found", "params": {}}, cors)
            open_route = (self.path.endswith("/health") and "health_open" in faults) or (self.path == "/api/v1/settings" and "settings_open" in faults)
            if not open_route:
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
            if self.path == "/api/v1/settings" and "settings_404" not in faults:
                # docs/api.md 0.2.3: a fresh install; the key is never in it.
                ai = {"enabled": False, "baseUrl": None, "model": None, "apiKeyConfigured": False}
                body = {"language": "en", "ai": ai}
                if "settings_key_returned" in faults:
                    ai["apiKey"] = "sk-stored-key"
                if "settings_token_in_body" in faults:
                    body["debug"] = TOKEN
                if "settings_bad_shape" in faults:
                    ai["enabled"] = "false"
                if "settings_no_ai" in faults:
                    del body["ai"]
                if "settings_no_cors" in faults:
                    cors = {}
                return self.send(200, body, {**cors, "Content-Type": "text/plain" if "settings_text" in faults else "application/json"})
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
        self.assertIn("smoke: 19 of 19 checks passed", out)
        for name in ("backend.ready", "token.missing", "token.wrong", "health.up", "version.matches", "host.foreign",
                     "host.allowed", "cors.preflight_allowed", "cors.preflight_refused", "cors.exact_origin",
                     "cors.no_origin_for_others", "cors.exact_not_prefix", "cors.host_first",
                     "settings.requires_token", "settings.read", "settings.cors", "routing.not_found", "routing.unauthenticated_first", "no_store"):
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
        self.assertIn("smoke: 22 of 22 checks passed", out)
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
        # The preflight to a foreign Host is the second place it shows: the Host is checked before CORS.
        self.expect_failure("foreign_host_accepted", "host.foreign", "cors.host_first")

    def test_the_403_of_a_foreign_host_may_carry_the_origin_headers_like_any_response_to_an_allowed_origin(self):
        # docs/api.md: "every other response to a request from an allowed origin carries Access-Control-Allow-Origin";
        # the real backend does so on its 403 request.host_not_allowed too. The check wants the 403, not the 204.
        code, out, err = self.smoke("cors_on_host_refusal")
        self.assertEqual((code, err), (0, ""), out)
        self.assertIn("ok   cors.host_first", out)

    def test_a_preflight_to_a_foreign_host_answered_204_is_caught(self):
        self.expect_failure("foreign_host_accepted", "cors.host_first")

    def test_the_403_of_a_foreign_host_may_not_answer_the_preflight_or_name_another_origin(self):
        for fault in ("host_refusal_wildcard", "host_refusal_other_origin", "host_refusal_methods", "host_refusal_headers", "host_refusal_max_age"):
            with self.subTest(fault=fault):
                out = self.expect_failure(fault, "cors.host_first")
                self.assertEqual(failed_names(out), ["cors.host_first"], out)

    def test_each_leg_of_the_rules_for_foreign_origins_is_checked_on_its_own(self):
        expected = {
            "null_preflight_allowed": ["cors.preflight_refused"],       # the preflight of `null` alone
            "null_get_allowed": ["cors.no_origin_for_others"],          # the GET of `null` alone
            "prefix_preflight_allowed": ["cors.exact_not_prefix"],      # the preflight of a lookalike alone
            "prefix_get_allowed": ["cors.exact_not_prefix"],            # the GET of a lookalike alone
        }
        for origins in ((ORIGIN,), (ORIGIN, SECOND_ORIGIN)):
            for fault, names in expected.items():
                with self.subTest(fault=fault, origins=origins):
                    env = {"SHIPCHECK_ALLOWED_ORIGINS": ",".join(origins)}
                    with Server(fake_backend(frozenset({fault}), origins=origins)) as backend:
                        code, out, err = run_smoke(["checks"], backend_url=backend.url, env_extra=env)
                    self.assertEqual(code, 1, out)
                    self.assertEqual(failed_names(out), names, out)
                    self.assertNotIn(TOKEN, out + err)

    def test_the_lookalike_of_the_second_origin_is_checked_too(self):
        # With two origins, a backend that matches the prefix of the second one only must still fail.
        env = {"SHIPCHECK_ALLOWED_ORIGINS": f"{ORIGIN},{SECOND_ORIGIN}"}
        with Server(fake_backend(frozenset({"prefix_origin_allowed"}), origins=(SECOND_ORIGIN,))) as backend:
            code, out, _ = run_smoke(["checks"], backend_url=backend.url, env_extra=env)
        self.assertIn("cors.exact_not_prefix", failed_names(out))
        self.assertIn(f"{SECOND_ORIGIN}.evil.example", out)

    def test_an_origin_that_only_starts_like_an_allowed_one_must_get_nothing(self):
        for origins in ((ORIGIN,), (ORIGIN, SECOND_ORIGIN)):
            with self.subTest(origins=origins):
                env = {"SHIPCHECK_ALLOWED_ORIGINS": ",".join(origins)}
                with Server(fake_backend(frozenset({"prefix_origin_allowed"}), origins=origins)) as backend:
                    code, out, err = run_smoke(["checks"], backend_url=backend.url, env_extra=env)
                self.assertEqual(code, 1, out)
                self.assertIn("cors.exact_not_prefix", failed_names(out))
                self.assertIn(".evil.example", out)
                self.assertNotIn(TOKEN, out + err)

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

    def test_the_settings_are_read_with_the_token_and_without_a_key(self):
        code, out, err = self.smoke()
        self.assertEqual((code, err), (0, ""), out)
        for name in ("settings.requires_token", "settings.read", "settings.cors"):
            self.assertIn(f"ok   {name}: ", out)

    def test_each_fault_of_the_settings_read_fails_only_its_check(self):
        expected = {
            "settings_404": ["settings.read", "settings.cors"],  # B6 not implemented: the route is not there
            "settings_key_returned": "settings.read",   # the key is write-only
            "settings_token_in_body": "settings.read",
            "settings_bad_shape": "settings.read",
            "settings_no_ai": "settings.read",
            "settings_text": "settings.read",
            "settings_open": "settings.requires_token",
            "settings_no_cors": "settings.cors",
        }
        for fault, names in expected.items():
            names = [names] if isinstance(names, str) else names
            with self.subTest(fault=fault):
                out = self.expect_failure(fault, *names)
                self.assertEqual(failed_names(out), names, out)

    def test_the_settings_are_read_for_every_configured_origin_and_one_origin_alone_can_fail(self):
        env = {"SHIPCHECK_ALLOWED_ORIGINS": f"{ORIGIN},{SECOND_ORIGIN}"}
        with Server(fake_backend(origins=(ORIGIN,))) as backend:  # the second origin is not known to the backend
            code, out, _ = run_smoke(["checks"], backend_url=backend.url, env_extra=env)
        self.assertEqual(code, 1)
        self.assertIn(f"FAIL settings.cors: {SECOND_ORIGIN} ", out)
        self.assertIn(f"ok   settings.cors: {ORIGIN} ", out)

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
        self.assertIn("smoke: 25 of 25 checks passed", out)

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


EXTERNAL_ENV = {"SHIPCHECK_ALLOWED_ORIGINS": f"{ORIGIN},{SECOND_ORIGIN}", "SHIPCHECK_ALLOWED_HOSTS": "backend"}


class ExternalChecks(unittest.TestCase):
    """`checks --external`: the smoke of the stack started with docker-compose.external.yml."""

    def smoke(self, env=None, faults=(), origins=(ORIGIN, SECOND_ORIGIN), flags=("--external",)):
        with Server(fake_backend(frozenset(faults), origins=origins)) as backend:
            return run_smoke(["checks", *flags], backend_url=backend.url, env_extra={**EXTERNAL_ENV, **(env or {})})

    def test_both_origins_and_the_host_name_of_the_override_pass_and_both_origins_are_looped_over(self):
        code, out, err = self.smoke()
        self.assertEqual((code, err), (0, ""), out)
        self.assertIn("ok   external.configured", out)
        for origin in (ORIGIN, SECOND_ORIGIN):
            for name in ("cors.preflight_allowed", "cors.exact_origin", "settings.cors"):
                self.assertIn(f"ok   {name}: {origin} ", out)
        self.assertIn("ok   host.allowed", out)  # Host: backend:<port>, what the Electron run sends
        self.assertIn("smoke: 23 of 23 checks passed", out)

    def test_a_stack_started_without_the_override_is_refused_though_its_one_origin_works(self):
        code, out, _ = self.smoke(env={"SHIPCHECK_ALLOWED_ORIGINS": ORIGIN}, origins=(ORIGIN,))
        self.assertEqual(code, 1, out)
        self.assertEqual(failed_names(out), ["external.configured"])
        self.assertIn("make up EXTERNAL=1", out)

    def test_anything_but_exactly_the_two_origins_and_the_one_host_name_is_refused(self):
        variants = {
            "an extra origin": {"SHIPCHECK_ALLOWED_ORIGINS": f"{ORIGIN},{SECOND_ORIGIN},http://other.example"},
            "the dev origin missing": {"SHIPCHECK_ALLOWED_ORIGINS": SECOND_ORIGIN},
            "the packaged origin misspelled": {"SHIPCHECK_ALLOWED_ORIGINS": f"{ORIGIN},app://shipcheck.app"},
            "no host name": {"SHIPCHECK_ALLOWED_HOSTS": ""},
            "an extra host name": {"SHIPCHECK_ALLOWED_HOSTS": "backend,other"},
        }
        for label, env in variants.items():
            with self.subTest(variant=label):
                code, out, _ = self.smoke(env=env, origins=(ORIGIN, SECOND_ORIGIN, "app://shipcheck.app", "http://other.example"))
                self.assertEqual(code, 1, out)
                self.assertIn("external.configured", failed_names(out))

    def test_a_backend_that_does_not_know_the_packaged_origin_is_caught_by_the_loop(self):
        code, out, _ = self.smoke(origins=(ORIGIN,))
        self.assertEqual(code, 1, out)
        failing = failed_names(out)
        self.assertIn("cors.preflight_allowed", failing)
        self.assertIn(f"FAIL cors.preflight_allowed: {SECOND_ORIGIN} ", out)
        self.assertIn(f"FAIL cors.exact_origin: {SECOND_ORIGIN} ", out)
        self.assertIn(f"ok   cors.preflight_allowed: {ORIGIN} ", out)

    def test_a_host_name_the_backend_refuses_is_caught(self):
        # The Electron run sends Host: backend:8080; a backend without SHIPCHECK_ALLOWED_HOSTS=backend answers 403.
        code, out, _ = self.smoke(faults=("backend_host_refused",))
        self.assertEqual(code, 1, out)
        self.assertIn("host.allowed", failed_names(out))
        self.assertIn("backend:", out)

    def test_without_the_flag_the_override_is_not_required(self):
        code, out, err = self.smoke(env={"SHIPCHECK_ALLOWED_ORIGINS": ORIGIN}, origins=(ORIGIN,), flags=())
        self.assertEqual((code, err), (0, ""), out)
        self.assertNotIn("external.configured", out)

    def test_the_flag_combines_with_the_dev_server_flag(self):
        code, out, _ = self.smoke(flags=("--frontend", "--external"))
        self.assertIn("external.configured", out)
        self.assertIn("frontend.page", out)  # the dev server is not running here: its checks fail, they were still asked for
        self.assertEqual(code, 1)


NETWORK = "shipcheck_default"


def inspect_of_the_container():
    """What `docker inspect` of the running desktop-external container looks like (keys as Docker 29 prints them)."""
    return {
        "Id": "0123456789abcdef", "Name": "/shipcheck-desktop-external-smoke-1",
        "State": {"Status": "running", "Running": True},
        "Config": {"User": "1000:1000", "Env": [f"SHIPCHECK_SESSION_TOKEN={TOKEN}", "HOME=/work/home"], "ExposedPorts": {"3000/tcp": {}}},
        "HostConfig": {
            "NetworkMode": NETWORK, "PortBindings": {}, "PublishAllPorts": False, "ReadonlyRootfs": True,
            "CapDrop": ["ALL"], "CapAdd": None, "SecurityOpt": ["no-new-privileges:true"], "Privileged": False,
            "PidMode": "", "IpcMode": "private", "UTSMode": "", "UsernsMode": "", "Devices": [], "DeviceRequests": None,
        },
        "Mounts": [
            {"Type": "bind", "Source": "/host/shipcheck/desktop", "Destination": "/src", "Mode": "ro", "RW": False},
            {"Type": "bind", "Source": "/host/shipcheck/frontend/dist/shipcheck/browser", "Destination": "/frontend-build", "Mode": "ro", "RW": False},
        ],
        "NetworkSettings": {"Ports": {"3000/tcp": None}, "Networks": {NETWORK: {"NetworkID": "abc"}}},
    }


class ContainerFlags(unittest.TestCase):
    """`container`: the flags of the container that is running, not those of the Compose file."""

    def check(self, change=None, network=NETWORK, text=None):
        item = inspect_of_the_container()
        if change:
            change(item)
        stdin = text if text is not None else json.dumps([item])
        return run_smoke(["container"], stdin=stdin, env_extra={"SMOKE_EXTERNAL_NETWORK": network})

    def test_the_container_as_run_passes_and_the_token_in_its_environment_is_not_printed(self):
        code, out, err = self.check()
        self.assertEqual((code, err), (0, ""), out)
        self.assertIn("smoke: 9 of 9 checks passed", out)
        self.assertNotIn(TOKEN, out)
        self.assertIn("runs as 1000:1000", out)

    def test_a_container_that_finished_before_it_was_looked_at_is_checked_like_a_running_one(self):
        # GitHub runner of 2026-12-15: the whole run took under a second. The configuration of an exited container
        # is still the one it was started with; a flag that does not hold fails there as well.
        finished = lambda item: item["State"].update(Running=False, Status="exited", ExitCode=0, StartedAt="2026-12-15T10:00:00Z")
        code, out, err = self.check(finished)
        self.assertEqual((code, err), (0, ""), out)
        self.assertIn("smoke: 9 of 9 checks passed", out)
        code, out, _ = self.check(lambda item: (finished(item), item["HostConfig"].update(ReadonlyRootfs=False)))
        self.assertEqual((code, failed_names(out)), (1, ["container.read_only"]))

    def test_each_flag_is_checked_and_a_failure_never_prints_the_token(self):
        def host(**values):
            return lambda item: item["HostConfig"].update(values)

        mutations = {
            "container.started": [
                lambda item: item["State"].update(Running=False, Status="exited"),  # no StartedAt: it never started
                lambda item: item["State"].update(Running=False, Status="exited", StartedAt="0001-01-01T00:00:00Z"),
                lambda item: item["State"].update(Running=False, Status="created", StartedAt="2026-12-15T10:00:00Z"),
            ],
            "container.user": [lambda item: item["Config"].update(User=user) for user in ("", "0", "root", "0:0", "1000", "1000:0", "nobody")],
            "container.read_only": [host(ReadonlyRootfs=False), host(ReadonlyRootfs=None)],
            "container.capabilities": [host(CapDrop=[]), host(CapDrop=None), host(CapDrop=["NET_RAW"]), host(CapAdd=["SYS_ADMIN"])],
            "container.no_new_privileges": [
                host(SecurityOpt=[]), host(SecurityOpt=None), host(SecurityOpt=["no-new-privileges:false"]),
                host(SecurityOpt=["no-new-privileges:true", "seccomp=unconfined"]), host(SecurityOpt=["no-new-privileges", "label=disable"]),
            ],
            "container.unprivileged": [
                host(Privileged=True), host(Devices=[{"PathOnHost": "/dev/kvm"}]), host(PidMode="host"), host(IpcMode="host"),
                host(IpcMode="container:abc"), host(UsernsMode="host"), host(UTSMode="host"), host(DeviceRequests=[{"Driver": "nvidia"}]),
                host(PidMode="service:backend"), host(IpcMode="service:backend"), host(UTSMode="container:abc"), host(UsernsMode="container:abc"),
                host(Privileged=None), lambda item: item["HostConfig"].pop("Privileged"),  # a missing key is not "not privileged"
            ],
            "container.no_published_ports": [
                host(PortBindings={"8080/tcp": [{"HostIp": "127.0.0.1", "HostPort": "8080"}]}),
                lambda item: item["NetworkSettings"].update(Ports={"8080/tcp": [{"HostIp": "0.0.0.0", "HostPort": "32768"}]}),
                host(PublishAllPorts=True), host(PublishAllPorts=None), lambda item: item["HostConfig"].pop("PublishAllPorts"),
            ],
            "container.network": [
                lambda item: item["NetworkSettings"]["Networks"].update(bridge={}),
                host(NetworkMode="bridge"),
                lambda item: item["NetworkSettings"].update(Networks={}),
                lambda item: item["NetworkSettings"].update(Networks={"other_default": {}}),
            ],
            "container.mounts": [
                lambda item: item["Mounts"][0].update(RW=True, Mode="rw"),
                lambda item: item["Mounts"].append({"Type": "bind", "Source": "/var/run/docker.sock", "Destination": "/s", "RW": False}),
                lambda item: item["Mounts"].append({"Type": "bind", "Source": "//./pipe/docker_engine", "Destination": "/p", "RW": False}),
                # a volume outlives the container, even a read-only one is not a bind of the checkout
                lambda item: item["Mounts"].append({"Type": "volume", "Name": "data", "Source": "/var/lib/docker/volumes/data/_data", "Destination": "/data", "RW": True}),
                lambda item: item["Mounts"].append({"Type": "volume", "Name": "data", "Source": "/var/lib/docker/volumes/data/_data", "Destination": "/data", "RW": False}),
                lambda item: item["Mounts"].append({"Type": "npipe", "Source": "", "Destination": "/p", "RW": False}),
                lambda item: item["Mounts"].append({"Type": "bind", "Source": "/host/shipcheck/x", "Destination": "/x"}),  # no RW key
                lambda item: item["Mounts"].append({"Destination": "/untyped", "RW": False}),
            ],
        }
        for expected, changes in mutations.items():
            for number, change in enumerate(changes):
                with self.subTest(check=expected, variant=number):
                    code, out, err = self.check(change)
                    self.assertEqual(code, 1, out)
                    self.assertIn(expected, failed_names(out))
                    self.assertEqual(len(failed_names(out)), 1, out)  # only the flag that was bent
                    self.assertNotIn(TOKEN, out + err)

    def test_a_tmpfs_mount_is_allowed(self):
        code, out, _ = self.check(lambda item: item["Mounts"].append({"Type": "tmpfs", "Source": "", "Destination": "/tmp", "RW": True}))
        self.assertEqual(code, 0, out)

    def test_the_failure_of_a_volume_names_the_mount_and_not_the_token(self):
        code, out, err = self.check(lambda item: item["Mounts"].append({"Type": "volume", "Name": "data", "Destination": "/data", "RW": True}))
        self.assertEqual(code, 1)
        self.assertIn("volume /data", out)
        self.assertNotIn(TOKEN, out + err)

    def test_both_spellings_of_the_security_option_are_accepted(self):
        for option in ("no-new-privileges:true", "no-new-privileges=true", "no-new-privileges"):
            with self.subTest(option=option):
                self.assertEqual(self.check(lambda item: item["HostConfig"].update(SecurityOpt=[option]))[0], 0)

    def test_a_checkout_whose_path_merely_contains_pipe_is_not_a_named_pipe(self):
        code, out, _ = self.check(lambda item: item["Mounts"][0].update(Source="/home/runner/work/pipeline/shipcheck/desktop"))
        self.assertEqual(code, 0, out)

    def test_lower_case_capability_names_are_read_as_the_same_capability(self):
        self.assertEqual(self.check(lambda item: item["HostConfig"].update(CapDrop=["all"]))[0], 0)

    def test_the_network_must_be_the_one_it_was_asked_for(self):
        code, out, _ = self.check(network="other_default")
        self.assertEqual(code, 1)
        self.assertIn("container.network", failed_names(out))

    def test_unreadable_or_unexpected_input_fails_without_a_crash(self):
        for text in ("", "not json", "{}", "[]", json.dumps([inspect_of_the_container(), inspect_of_the_container()]), "[1]"):
            with self.subTest(text=text[:20]):
                code, out, err = self.check(text=text)
                self.assertEqual((code, err), (1, ""), out)
                self.assertIn("FAIL container.input", out)

    def test_a_missing_network_name_is_a_configuration_error(self):
        code, out, err = run_smoke(["container"], stdin=json.dumps([inspect_of_the_container()]))
        self.assertEqual((code, out), (2, ""))
        self.assertIn("SMOKE_EXTERNAL_NETWORK", err)


class RealInspectCapture(unittest.TestCase):
    """The checks against `docker inspect` of the running desktop-external container as Docker printed it.

    infra/tests/fixtures/inspect-desktop-external.json is derived from `docker inspect` of the running container on
    2026-12-15 (real stack, `make up EXTERNAL=1`, the desktop service run as `make smoke-external` runs it; Docker
    Engine 29.10.1, Compose v5.8.1 on Docker Desktop for Windows). It is not a full capture: it is reduced to the keys
    the checks read plus their neighbours (`State`, `Config` with `User`, `Env`, `Cmd`, `Entrypoint` and
    `ExposedPorts`, the whole `HostConfig`, `Mounts`, `NetworkSettings` with `Networks` and `Ports`); the shape of
    every value is the one Docker printed. What names the host or the run was replaced: the values of the
    environment (it held the session token), the id, the names, the host paths of the two bind mounts, the network
    id and the network name (`shipcheck_default`).
    """

    TEXT = (Path(__file__).resolve().parent / "fixtures" / "inspect-desktop-external.json").read_text(encoding="utf-8")

    def run_check(self, change=None, network="shipcheck_default"):
        data = json.loads(self.TEXT)
        if change:
            change(data[0])
        return run_smoke(["container"], stdin=json.dumps(data), env_extra={"SMOKE_EXTERNAL_NETWORK": network})

    def test_the_capture_has_the_keys_the_checks_rely_on(self):
        item = json.loads(self.TEXT)[0]
        self.assertEqual(item["Config"]["User"], "1000:1000")
        host = item["HostConfig"]
        self.assertEqual((host["ReadonlyRootfs"], host["CapDrop"], host["SecurityOpt"], host["PortBindings"], host["Privileged"]),
                         (True, ["ALL"], ["no-new-privileges:true"], {}, False))
        self.assertEqual(item["NetworkSettings"]["Ports"], {})
        self.assertEqual(list(item["NetworkSettings"]["Networks"]), ["shipcheck_default"])
        self.assertTrue(all(m["Type"] == "bind" and m["RW"] is False for m in item["Mounts"]))
        self.assertTrue(all(value.endswith("=<redacted>") for value in item["Config"]["Env"]))

    def test_the_capture_passes_with_its_network(self):
        code, out, err = self.run_check()
        self.assertEqual((code, err), (0, ""), out)
        self.assertIn("smoke: 9 of 9 checks passed", out)

    def test_another_network_fails_against_the_capture(self):
        self.assertIn("container.network", failed_names(self.run_check(network="shipcheck_other")[1]))

    def test_each_mutation_of_the_capture_fails_the_matching_check(self):
        def host(**values):
            return lambda item: item["HostConfig"].update(values)

        mutations = {
            "container.read_only": host(ReadonlyRootfs=False),
            "container.capabilities": host(CapDrop=None),
            "container.no_new_privileges": host(SecurityOpt=None),
            "container.user": lambda item: item["Config"].update(User="0:0"),
            "container.unprivileged": host(Privileged=True),
            "container.no_published_ports": host(PortBindings={"8080/tcp": [{"HostIp": "0.0.0.0", "HostPort": "8080"}]}),
            "container.network": lambda item: item["NetworkSettings"]["Networks"].update(bridge={}),
            "container.mounts": lambda item: item["Mounts"][0].update(RW=True),
            "container.started": lambda item: item["State"].update(Running=False),
        }
        for name, mutate in mutations.items():
            with self.subTest(check=name):
                code, out, _ = self.run_check(mutate)
                self.assertEqual(code, 1, out)
                self.assertEqual(failed_names(out), [name], out)


class ElectronOutput(unittest.TestCase):
    def test_a_clean_output_passes(self):
        code, out, err = run_smoke(["output"], stdin="external-check: ok\n")
        self.assertEqual((code, err), (0, ""), out)
        self.assertIn("smoke: 2 of 2 checks passed", out)

    def test_the_token_or_the_password_in_the_output_fails_and_is_not_printed(self):
        for secret in (TOKEN, PASSWORD):
            with self.subTest(secret=secret[:6]):
                code, out, err = run_smoke(["output"], stdin=f"external-check: backend said {secret}\n")
                self.assertEqual(code, 1)
                self.assertIn("FAIL external.secrets", out)
                self.assertNotIn(secret, out + err)

    def test_a_scan_with_no_secret_to_look_for_is_a_configuration_error_not_a_pass(self):
        # Fail closed: with SHIPCHECK_SESSION_TOKEN unset the scan could not find anything, so it is not run.
        for command in ("output", "logs"):
            with self.subTest(command=command):
                code, out, err = run_smoke([command], stdin="anything at all\n", env_extra={"SHIPCHECK_SESSION_TOKEN": "", "POSTGRES_PASSWORD": ""})
                self.assertEqual((code, out), (2, ""))
                self.assertIn("nothing to look for", err)

    def test_one_secret_is_enough_to_scan(self):
        for command in ("output", "logs"):
            with self.subTest(command=command):
                code, out, _ = run_smoke([command], stdin="clean\n", env_extra={"SHIPCHECK_SESSION_TOKEN": "", "POSTGRES_PASSWORD": PASSWORD})
                self.assertEqual(code, 0, out)

    def test_no_output_is_not_a_pass(self):
        for text in ("", "\n \n"):
            with self.subTest(text=repr(text)):
                code, out, _ = run_smoke(["output"], stdin=text)
                self.assertEqual(code, 1)
                self.assertIn("FAIL external.output", out)


class Command(unittest.TestCase):
    def test_usage_errors_are_status_2(self):
        for argv in ([], ["nope"], ["checks", "--nope"], ["ports", "extra"], ["logs", "extra"], ["container", "extra"], ["output", "extra"]):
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
