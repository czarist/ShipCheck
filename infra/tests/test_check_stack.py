"""Tests of infra/scripts/check_stack.py (task X2): rules for the rendered Compose configuration.

`make check-stack` feeds it the real merged configuration; here a small valid configuration is bent one
rule at a time, so every rule is shown to fail. Run with `make test-infra`.
"""
import copy
import io
import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import check_stack  # noqa: E402


def port(target, published, host_ip="127.0.0.1"):
    return {"mode": "ingress", "host_ip": host_ip, "target": target, "published": str(published), "protocol": "tcp"}


GOOD = {
    "name": "shipcheck",
    "services": {
        "postgres": {"image": "postgres:19.0-alpine3.25"},
        "backend": {
            "image": "shipcheck-backend:dev",
            "build": {"context": "backend"},
            "ports": [port(8080, 8080)],
            "healthcheck": {"test": ["CMD", "true"]},
            "environment": {
                "QUARKUS_PROFILE": "dev",
                "SHIPCHECK_ALLOWED_ORIGINS": "http://localhost:4200",
                "SHIPCHECK_ALLOWED_HOSTS": "backend",
                "SHIPCHECK_SESSION_TOKEN": "never-printed",
            },
        },
        "frontend-dev": {"image": "shipcheck-frontend:node26.15.0-pw1.66.0", "build": {"context": "frontend"}, "ports": [port(4200, 4200)]},
        "infra-smoke": {"image": "python:3.15.3-alpine3.25"},
    },
}


def bent(change):
    config = copy.deepcopy(GOOD)
    change(config["services"])
    return config


class Rules(unittest.TestCase):
    def test_the_good_configuration_has_no_problem(self):
        self.assertEqual(check_stack.problems(GOOD), [])

    def assert_problem(self, config, text):
        found = check_stack.problems(config)
        self.assertTrue(any(text in line for line in found), f"{text!r} not in {found}")

    def test_postgres_must_stay_internal(self):
        for ip in ("127.0.0.1", "0.0.0.0"):
            with self.subTest(host_ip=ip):
                self.assert_problem(bent(lambda s: s["postgres"].update(ports=[port(5432, 5432, ip)])), "postgres publishes a port")

    def test_a_port_on_every_interface_is_refused(self):
        for ip in ("0.0.0.0", "::", "", None, "192.168.0.2"):
            with self.subTest(host_ip=ip):
                self.assert_problem(bent(lambda s: s["backend"].update(ports=[port(8080, 8080, ip)])), "only 127.0.0.1 is allowed")

    def test_a_random_host_port_is_refused(self):
        self.assert_problem(bent(lambda s: s["backend"].update(ports=[port(8080, "")])), "no fixed host port")

    def test_a_published_port_nobody_listed_is_refused(self):
        self.assert_problem(bent(lambda s: s["backend"].update(ports=[port(8080, 8080), port(5005, 5005)])), "not in the allowed list")
        self.assert_problem(bent(lambda s: s["infra-smoke"].update(ports=[port(80, 8081)])), "infra-smoke: publishes container port 80")

    def test_a_port_without_a_container_port_is_a_problem_not_a_crash(self):
        for target in (None, "", "8080", True):
            with self.subTest(target=target):
                self.assert_problem(bent(lambda s: s["backend"].update(ports=[{"host_ip": "127.0.0.1", "published": "8080", "target": target}])), "no container port")
        self.assert_problem(bent(lambda s: s["backend"].update(ports=[{"host_ip": "127.0.0.1", "published": "8080"}])), "no container port")

    def test_host_namespaces_privileges_and_the_docker_socket_are_refused(self):
        for key in ("network_mode", "pid", "ipc", "userns_mode", "uts", "cgroup"):
            with self.subTest(key=key):
                self.assert_problem(bent(lambda s: s["backend"].update({key: "host"})), f"{key}: host")
        self.assert_problem(bent(lambda s: s["backend"].update(privileged=True)), "privileged")
        self.assert_problem(bent(lambda s: s["backend"].update(cap_add=["SYS_ADMIN"])), "cap_add")
        self.assert_problem(bent(lambda s: s["backend"].update(devices=["/dev/kvm"])), "devices")
        self.assert_problem(bent(lambda s: s["backend"].update(volumes=[{"type": "bind", "source": "/var/run/docker.sock", "target": "/s"}])), "socket")

    def test_joining_another_containers_namespaces_is_refused(self):
        for key in ("network_mode", "pid", "ipc"):
            for value in ("container:abc", "service:postgres"):
                with self.subTest(key=key, value=value):
                    self.assert_problem(bent(lambda s: s["backend"].update({key: value})), f"{key}: {value} is not allowed")
        for value in ("none", "bridge", None):
            with self.subTest(network_mode=value):
                self.assertEqual(check_stack.problems(bent(lambda s: s["infra-smoke"].update(network_mode=value))), [])

    def test_a_cgroup_parent_and_extra_hosts_are_refused(self):
        self.assert_problem(bent(lambda s: s["backend"].update(cgroup_parent="/escape")), "cgroup_parent")
        self.assert_problem(bent(lambda s: s["backend"].update(extra_hosts=["host.docker.internal:host-gateway"])), "extra_hosts")
        self.assertEqual(check_stack.problems(bent(lambda s: s["backend"].update(cgroup="private", extra_hosts=[]))), [])

    def test_options_that_remove_a_confinement_are_refused(self):
        for option in ("seccomp=unconfined", "seccomp:unconfined", "apparmor=unconfined", "apparmor:unconfined", "systempaths=unconfined",
                       "label=disable", "label:disable", "no-new-privileges:false", "no-new-privileges=false", "SECCOMP=UNCONFINED"):
            with self.subTest(option=option):
                self.assert_problem(bent(lambda s: s["backend"].update(security_opt=["no-new-privileges:true", option])), "removes a confinement")
        for option in ("no-new-privileges:true", "seccomp=/profiles/default.json", "label=type:svirt_apache_t"):
            with self.subTest(option=option):
                self.assertEqual(check_stack.problems(bent(lambda s: s["backend"].update(security_opt=[option]))), [])

    def test_dangerous_bind_mounts_are_refused(self):
        refused = ("/", "/run", "/var/run", "/var/run/", "/proc", "/proc/1/root", "/sys", "/sys/fs/cgroup", "/etc", "/etc/shadow",
                   "/dev", "/var/lib/docker", "/var/lib/docker/volumes", "/run/docker.sock", "/run/user/1000/podman/podman.sock",
                   "/var/run/docker.sock", "//./pipe/docker_engine", "\\\\.\\pipe\\docker_engine", "//?/pipe/docker_engine",
                   "C:\\", "C:/", "d:", "/usr", "/home", "/root", "/boot", "/var")
        for source in refused:
            with self.subTest(source=source):
                found = check_stack.problems(bent(lambda s: s["backend"].update(volumes=[{"type": "bind", "source": source, "target": "/x"}])))
                self.assertTrue(any(line.startswith("backend: ") and "mounted" in line for line in found), f"{source!r}: {found}")

    def test_ordinary_bind_mounts_and_volumes_are_accepted(self):
        accepted = ("/home/runner/work/shipcheck/shipcheck/infra", "/home/user/shipcheck", "/run/media/user/disk/shipcheck",
                    "/mnt/c/projetos/shipcheck", "C:\\projetos\\shipcheck\\infra", "/usr/local/src/x", "/var/tmp/x", "/etcetera", "/proc2",
                    "pgdata", "frontend_node_modules")
        for source in accepted:
            with self.subTest(source=source):
                kind = "volume" if "/" not in source and "\\" not in source else "bind"
                self.assertEqual(check_stack.problems(bent(lambda s: s["backend"].update(volumes=[{"type": kind, "source": source, "target": "/x"}]))), [])
        self.assertEqual(check_stack.problems(bent(lambda s: s["backend"].update(volumes=[{"type": "tmpfs", "target": "/tmp"}]))), [])

    def test_the_sample_builds_volume_is_read_only_everywhere_but_in_the_service_that_writes_it(self):
        mount = {"type": "volume", "source": "samples", "target": "/samples"}
        for name in ("backend", "infra-smoke"):
            with self.subTest(service=name):
                self.assert_problem(bent(lambda s: s[name].update(volumes=[mount])), f"{name}: the volume samples is mounted read-write")
                self.assertEqual(check_stack.problems(bent(lambda s: s[name].update(volumes=[{**mount, "read_only": True}]))), [])
        writer = bent(lambda s: s.update({"infra-samples": {"image": "shipcheck-infra-samples:py3.15.3", "build": {"context": "infra/samples"}, "volumes": [mount]}}))
        self.assertEqual(check_stack.problems(writer), [])

    def test_images_must_be_pinned(self):
        for image in ("postgres", "postgres:latest", "python@", "ghcr.io/x/y"):
            with self.subTest(image=image):
                self.assertTrue(check_stack.problems(bent(lambda s: s["postgres"].update(image=image))), image)
        for image in ("postgres:19.0-alpine3.25", "rhysd/actionlint:1.7.12", "python@sha256:" + "a" * 64):
            with self.subTest(image=image):
                self.assertEqual(check_stack.problems(bent(lambda s: s["postgres"].update(image=image))), [])

    def test_a_local_looking_image_needs_a_build_section(self):
        # Without `build:` the name would be pulled from a registry, so the prefix alone proves nothing.
        self.assertEqual(check_stack.problems(bent(lambda s: s["postgres"].update(image="shipcheck-x:dev", build={"context": "."}))), [])
        for build in (None, {}, ""):
            with self.subTest(build=build):
                self.assert_problem(bent(lambda s: s["postgres"].update(image="shipcheck-x:dev", build=build)), "no build section")
        self.assert_problem(bent(lambda s: s["backend"].pop("build")), "no build section")

    def test_origins_never_allow_a_wildcard_or_null(self):
        for origin in ("*", "null", "http://*.example", "http://localhost:4200,*"):
            with self.subTest(origin=origin):
                self.assert_problem(bent(lambda s: s["backend"]["environment"].update(SHIPCHECK_ALLOWED_ORIGINS=origin)), "never allowed")
        self.assert_problem(bent(lambda s: s["backend"]["environment"].update(SHIPCHECK_ALLOWED_ORIGINS="")), "is empty")

    def test_extra_hosts_are_names_without_a_port(self):
        for host in ("backend:8080", "*", "a b", "http://backend"):
            with self.subTest(host=host):
                self.assert_problem(bent(lambda s: s["backend"]["environment"].update(SHIPCHECK_ALLOWED_HOSTS=host)), "without port")
        self.assertEqual(check_stack.problems(bent(lambda s: s["backend"]["environment"].update(SHIPCHECK_ALLOWED_HOSTS="backend,frontend-dev"))), [])
        self.assertEqual(check_stack.problems(bent(lambda s: s["backend"]["environment"].update(SHIPCHECK_ALLOWED_HOSTS=""))), [])

    def test_the_stack_runs_the_dev_profile_and_waits_for_the_backend(self):
        self.assert_problem(bent(lambda s: s["backend"]["environment"].update(QUARKUS_PROFILE="prod")), "dev profile")
        self.assert_problem(bent(lambda s: s["backend"].pop("healthcheck")), "no healthcheck")

    def test_the_stack_needs_postgres_and_the_backend_and_the_project_name(self):
        self.assert_problem(bent(lambda s: s.pop("postgres")), "postgres is missing")
        self.assert_problem(bent(lambda s: s.pop("backend")), "backend is missing")
        self.assert_problem({**GOOD, "name": "other"}, "project name")


EXTERNAL_ORIGINS = "http://localhost:4200,app://shipcheck"


def with_override(change=None):
    """GOOD with docker-compose.external.yml merged: the literals on the backend and on the smoke container."""
    def apply(services):
        for name in ("backend", "infra-smoke"):
            services[name].setdefault("environment", {}).update(SHIPCHECK_ALLOWED_ORIGINS=EXTERNAL_ORIGINS, SHIPCHECK_ALLOWED_HOSTS="backend")
        if change:
            change(services)
    return bent(apply)


class ExternalOverride(unittest.TestCase):
    def assert_problem(self, config, text, external=True):
        found = check_stack.problems(config, external)
        self.assertTrue(any(text in line for line in found), f"{text!r} not in {found}")

    def test_the_override_as_merged_has_no_problem(self):
        self.assertEqual(check_stack.problems(with_override(), True), [])

    def test_the_packaged_origin_is_refused_everywhere_but_in_the_override(self):
        # The override is the one place that allows app://shipcheck; the dev stack must not.
        found = check_stack.problems(with_override(), False)
        self.assertTrue(any("app://shipcheck without docker-compose.external.yml" in line and "EXTERNAL=1" in line for line in found), found)
        self.assertEqual(check_stack.problems(GOOD, False), [])

    def test_a_stack_without_the_override_fails_the_rules_of_the_external_one(self):
        self.assert_problem(GOOD, "must be exactly http://localhost:4200,app://shipcheck")

    def test_the_backend_gets_exactly_the_two_origins_and_the_one_host_name(self):
        variants = {
            "an extra origin": {"SHIPCHECK_ALLOWED_ORIGINS": EXTERNAL_ORIGINS + ",http://other.example"},
            "the dev origin missing": {"SHIPCHECK_ALLOWED_ORIGINS": "app://shipcheck"},
            "the packaged origin missing": {"SHIPCHECK_ALLOWED_ORIGINS": "http://localhost:4200"},
            "a misspelled packaged origin": {"SHIPCHECK_ALLOWED_ORIGINS": "http://localhost:4200,app://shipcheck.app"},
            "an extra host": {"SHIPCHECK_ALLOWED_HOSTS": "backend,frontend-dev"},
            "no host": {"SHIPCHECK_ALLOWED_HOSTS": ""},
            "another host": {"SHIPCHECK_ALLOWED_HOSTS": "frontend-dev"},
        }
        for label, values in variants.items():
            for service in ("backend", "infra-smoke"):
                with self.subTest(variant=label, service=service):
                    config = with_override(lambda s: s[service]["environment"].update(values))
                    self.assert_problem(config, f"{service}: with docker-compose.external.yml")

    def test_the_smoke_container_needs_the_same_lists_as_the_backend(self):
        self.assert_problem(with_override(lambda s: s.pop("infra-smoke")), "infra-smoke: with docker-compose.external.yml")

    def test_the_wildcard_and_null_stay_refused_in_the_override_too(self):
        self.assert_problem(with_override(lambda s: s["backend"]["environment"].update(SHIPCHECK_ALLOWED_ORIGINS=EXTERNAL_ORIGINS + ",null")), "never allowed")

    def test_the_other_rules_still_apply_in_the_override(self):
        self.assert_problem(with_override(lambda s: s["backend"].update(ports=[port(8080, 8080, "0.0.0.0")])), "only 127.0.0.1 is allowed")
        self.assert_problem(with_override(lambda s: s["postgres"].update(ports=[port(5432, 5432)])), "postgres publishes a port")


class Command(unittest.TestCase):
    def run_main(self, text, argv=()):
        out, err = io.StringIO(), io.StringIO()
        return check_stack.main(io.StringIO(text), out, err, argv), out.getvalue(), err.getvalue()

    def test_the_external_flag_selects_the_override_rules(self):
        code, out, err = self.run_main(json.dumps(with_override()), ["--external"])
        self.assertEqual((code, err), (0, ""))
        self.assertIn("external override", out)
        self.assertEqual(self.run_main(json.dumps(with_override()))[0], 1)  # the same config without the flag: the packaged origin is refused
        self.assertEqual(self.run_main(json.dumps(GOOD), ["--external"])[0], 1)

    def test_an_unknown_argument_is_a_usage_error(self):
        for argv in (["--nope"], ["--external", "--external"], ["external"]):
            with self.subTest(argv=argv):
                code, out, err = self.run_main(json.dumps(GOOD), argv)
                self.assertEqual((code, out), (2, ""))
                self.assertIn("usage:", err)

    def test_a_good_configuration_exits_0_and_never_prints_a_value(self):
        code, out, err = self.run_main(json.dumps(GOOD))
        self.assertEqual((code, err), (0, ""))
        self.assertIn("ok, 4 services", out)
        self.assertNotIn("never-printed", out)

    def test_a_bad_configuration_exits_1_and_never_prints_a_value(self):
        config = copy.deepcopy(GOOD)
        config["services"]["backend"]["ports"] = [port(8080, 8080, "0.0.0.0")]
        code, out, err = self.run_main(json.dumps(config))
        self.assertEqual((code, out), (1, ""))
        self.assertIn("check-stack:", err)
        self.assertNotIn("never-printed", err)

    def test_input_that_is_not_json_is_status_2(self):
        self.assertEqual(self.run_main("services: {}")[0], 2)
        self.assertEqual(self.run_main("")[0], 2)


if __name__ == "__main__":
    unittest.main()
