"""Structure rules for the integrated environment (task X2): the new Compose services, the override file
and the wiring of `make up`, `make smoke`, `make down` and `make env` in the root Makefile.

The files use a small, regular subset of YAML and Make, so plain text matching is enough (like
test_compose.py). What Compose really renders is checked by `make check-stack`; what `make up` does with a
bad environment by infra/tests/stack/Makefile. Run with `make test-infra`.
"""
import re
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "infra" / "scripts"))

import check_stack  # noqa: E402

from test_compose import service_block  # noqa: E402

PYTHON_IMAGE = re.compile(r"(?m)^    image: python:\d+\.\d+\.\d+-alpine\d+\.\d+$")


def recipe(makefile, target):
    """The recipe lines of one target (lines starting with a tab), up to the next rule."""
    match = re.search(rf"(?m)^{re.escape(target)}:[^\n]*\n((?:\t.*\n)+)", makefile)
    return match.group(1) if match else None


class Services(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        cls.integrated = (ROOT / "docker-compose.integrated.yml").read_text(encoding="utf-8")
        cls.blocks = {name: service_block(cls.compose, name) for name in ("infra-tools", "infra-preflight", "infra-smoke")}
        cls.blocks.update({name: service_block(cls.integrated, name) for name in ("infra-portprobe-backend", "infra-portprobe-frontend")})

    def test_every_tool_service_exists_on_the_tools_profile_with_the_same_pinned_image(self):
        images = set()
        for name, block in self.blocks.items():
            with self.subTest(service=name):
                self.assertIsNotNone(block, f"{name} missing")
                self.assertIn('    profiles: ["tools"]\n', block)
                self.assertRegex(block, PYTHON_IMAGE)
                images.add(re.search(r"(?m)^    image: (\S+)$", block).group(1))
        self.assertEqual(len(images), 1, f"one pinned image for every tool service, got {images}")

    def test_every_tool_service_is_unprivileged_and_read_only(self):
        for name, block in self.blocks.items():
            with self.subTest(service=name):
                self.assertRegex(block, r"(?m)^    read_only: true$")
                self.assertIn("    cap_drop: [ALL]\n", block)
                self.assertIn('    security_opt: ["no-new-privileges:true"]\n', block)
                self.assertIn('    user: "65534:65534"\n', block)
                for forbidden in ("cap_add", "privileged", "pid:", "ipc:", "devices:", "docker.sock", "network_mode: host"):
                    self.assertNotIn(forbidden, block)

    def test_preflight_has_no_network_and_publishes_nothing(self):
        block = self.blocks["infra-preflight"]
        self.assertIn("    network_mode: none\n", block)
        self.assertNotIn("ports:", block)
        self.assertIn('    entrypoint: ["python", "-I", "-B", "/repo/infra/scripts/preflight.py"]\n', block)

    def test_smoke_reaches_the_stack_but_publishes_nothing_and_mounts_read_only(self):
        block = self.blocks["infra-smoke"]
        self.assertNotIn("network_mode", block)
        self.assertNotIn("ports:", block)
        self.assertIn('    entrypoint: ["python", "-I", "-B", "/repo/infra/scripts/smoke.py"]\n', block)
        mounts = block.count("      - type: bind\n")
        self.assertEqual(mounts, 2)  # infra/ and VERSION
        self.assertEqual(block.count("        read_only: true\n"), mounts + 1)  # the two binds and the samples volume
        self.assertEqual(block.count("          create_host_path: false\n"), mounts)
        # The one named volume is the sample builds, read-only (X3 stage 2): the smoke reads samples.json.
        self.assertEqual(re.findall(r"(?m)^      - type: volume\n        source: (\w+)\n        target: (\S+)\n        read_only: true$", block), [("samples", "/samples")])
        self.assertEqual(block.count("type: volume"), 1)

    def test_smoke_gets_the_token_only_from_interpolation_never_as_a_literal(self):
        for name in ("infra-preflight", "infra-smoke"):
            line = re.search(r"(?m)^      SHIPCHECK_SESSION_TOKEN: (.*)$", self.blocks[name]).group(1)
            self.assertEqual(line, "${SHIPCHECK_SESSION_TOKEN:-}", name)

    def test_the_port_probes_are_not_in_the_root_file_so_a_bad_port_cannot_stop_it_loading(self):
        # The root file uses the port variables only as plain environment values, never as a `ports:` binding,
        # so Compose can always load it and `make preflight` can explain a malformed port.
        self.assertNotIn("portprobe", self.compose)
        self.assertEqual(len(re.findall(r"(?m)^    ports:$", self.compose)), 0)

    def test_the_port_probes_bind_loopback_only_and_match_the_stack_ports(self):
        for name, variable, port in (("infra-portprobe-backend", "BACKEND_PORT", 8080), ("infra-portprobe-frontend", "FRONTEND_PORT", 4200)):
            block = self.blocks[name]
            with self.subTest(service=name):
                self.assertEqual(re.findall(r'(?m)^      - "(.*)"$', block), [f"127.0.0.1:${{{variable}:-{port}}}:{port}"])
                self.assertIn(port, check_stack.ALLOWED_PUBLISHED[name])
                self.assertIn('entrypoint: ["python", "-I", "-B", "-c", "pass"]', block)

    def test_infra_tools_can_read_the_files_the_x2_tests_need(self):
        block = self.blocks["infra-tools"]
        for source in ("./docker-compose.integrated.yml", "./docker-compose.external.yml", "./Makefile", "./.env.example", "./desktop/README.md", "./docs/manifest.md", "./exporters/Makefile"):
            self.assertIn(f"        source: {source}\n", block)

    def test_infra_tools_has_no_network_and_mounts_the_environment_example_read_only(self):
        # `make env` runs mkenv.py there: the token it generates can go nowhere but its stdout.
        block = self.blocks["infra-tools"]
        self.assertIn("    network_mode: none\n", block)
        match = re.search(r"(?s)source: \./\.env\.example\n        target: /repo/\.env\.example\n        read_only: true\n", block)
        self.assertIsNotNone(match)


class SamplesService(unittest.TestCase):
    """`make samples` (task X3): the service that writes the sample builds into the volume `samples`."""

    @classmethod
    def setUpClass(cls):
        cls.compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        cls.block = service_block(cls.compose, "infra-samples")
        cls.makefile = (ROOT / "infra" / "samples.mk").read_text(encoding="utf-8")
        cls.dockerfile = (ROOT / "infra" / "samples" / "Dockerfile").read_text(encoding="utf-8")

    def test_it_is_a_tool_unprivileged_without_network_and_read_only_but_for_its_volume(self):
        block = self.block
        self.assertIn('    profiles: ["tools"]\n', block)
        self.assertIn('    user: "65534:65534"\n', block)
        self.assertIn("    network_mode: none\n", block)
        self.assertRegex(block, r"(?m)^    read_only: true$")
        self.assertIn("    cap_drop: [ALL]\n", block)
        self.assertIn('    security_opt: ["no-new-privileges:true"]\n', block)
        self.assertNotIn("ports:", block)
        for forbidden in ("cap_add", "privileged", "pid:", "ipc:", "devices:", "docker.sock", "network_mode: host"):
            self.assertNotIn(forbidden, block)

    def test_the_only_writable_mount_is_the_volume_and_the_checkout_is_read_only(self):
        self.assertEqual(self.block.count("      - type: bind\n"), 1)
        self.assertIn("        source: ./infra\n        target: /repo/infra\n        read_only: true\n", self.block)
        self.assertEqual(re.findall(r"(?m)^      - type: volume\n        source: (\w+)\n        target: (\S+)$", self.block), [("samples", "/samples")])
        self.assertRegex(self.compose, r"(?m)^volumes:\n  pgdata:\n  samples:$")

    def test_the_entrypoint_is_the_generator_and_the_image_is_built_locally_from_the_pinned_python(self):
        self.assertIn('    entrypoint: ["python", "-I", "-B", "/repo/infra/scripts/samples.py"]\n', self.block)
        self.assertRegex(self.block, r"(?m)^    image: shipcheck-infra-samples:py\d+\.\d+\.\d+$")
        self.assertIn("      context: ./infra/samples\n      dockerfile: Dockerfile\n", self.block)
        tools = re.search(r"(?m)^    image: (python:\S+)$", service_block(self.compose, "infra-tools")).group(1)
        self.assertEqual(self.dockerfile.splitlines()[-2], f"FROM {tools}")
        self.assertEqual(self.dockerfile.splitlines()[-1], "RUN install -d -o 65534 -g 65534 -m 0755 /samples")
        self.assertNotIn("USER root", self.dockerfile)

    def test_the_targets_run_the_generator_through_the_service_and_clean_only_the_volume_of_the_project(self):
        self.assertEqual(recipe(self.makefile, "samples"), "\t@$(SAMPLES_SERVICE) generate /samples\n")
        self.assertEqual(recipe(self.makefile, "samples-verify"), "\t@$(SAMPLES_SERVICE) verify /samples\n")
        self.assertIn("SAMPLES_SERVICE := $(COMPOSE) --profile tools run --rm -T infra-samples", self.makefile)
        clean = recipe(self.makefile, "samples-clean")
        self.assertIn("label=com.docker.compose.project=$(SAMPLES_PROJECT)", clean)
        self.assertIn("label=com.docker.compose.volume=samples", clean)
        self.assertEqual(clean.count("docker volume rm"), 1)
        for forbidden in ("prune", "docker system", "-f ", "--force"):
            self.assertNotIn(forbidden, self.makefile.replace("--filter", ""))
        root = (ROOT / "Makefile").read_text(encoding="utf-8")
        self.assertIn("include infra/samples.mk\n", root)

    def test_nothing_the_script_generates_can_be_committed_from_here(self):
        # The samples live in a volume, not in the checkout: no folder of the repository may hold them.
        for name in ("samples-out", "samples.json", "folders", "zips"):
            self.assertFalse((ROOT / name).exists(), name)
        self.assertEqual(sorted(path.name for path in (ROOT / "infra" / "samples").iterdir()), ["Dockerfile"])


class IntegratedOverride(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = (ROOT / "docker-compose.integrated.yml").read_text(encoding="utf-8")
        cls.compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")

    def test_it_only_extends_the_two_lane_services_and_defines_no_port(self):
        services = re.findall(r"(?m)^  ([a-z][a-z0-9-]*):$", self.text)
        self.assertEqual(services, ["backend", "frontend-dev", "infra-portprobe-backend", "infra-portprobe-frontend"])
        # The two lane services get no port and no image from here; only the probes publish, on loopback.
        lane_part = self.text.split("  infra-portprobe-backend:")[0]
        self.assertNotIn("ports:", lane_part)
        self.assertNotIn("image:", lane_part)
        self.assertNotIn("network_mode", self.text)
        self.assertEqual(re.findall(r'(?m)^      - "(127\.0\.0\.1:[^"]*)"$', self.text),
                         ["127.0.0.1:${BACKEND_PORT:-8080}:8080", "127.0.0.1:${FRONTEND_PORT:-4200}:4200"])

    def test_the_default_of_the_allowed_hosts_comes_from_the_makefile_only_with_the_dev_server(self):
        # An explicit SHIPCHECK_ALLOWED_HOSTS wins; otherwise the Makefile's STACK_ALLOWED_HOSTS (set only when the
        # dev server is part of the run); otherwise nothing: the loopback names only.
        default = "SHIPCHECK_ALLOWED_HOSTS: ${SHIPCHECK_ALLOWED_HOSTS:-${STACK_ALLOWED_HOSTS:-}}"
        self.assertIn(default, self.text)
        self.assertIn(default, service_block(self.compose, "infra-smoke"))
        self.assertNotIn("SHIPCHECK_ALLOWED_HOSTS:-backend", self.text + self.compose)

    def test_the_session_token_is_never_a_literal(self):
        self.assertNotIn("SHIPCHECK_SESSION_TOKEN", self.text)  # the backend file passes it through; X2 adds none

    def test_the_allowed_origins_are_not_widened_here(self):
        # The packaged app's origin belongs to the Electron `external` run (stage 2), not to the dev stack.
        self.assertNotIn("SHIPCHECK_ALLOWED_ORIGINS", self.text)
        self.assertNotIn("app://", self.text)

    def test_the_backend_mounts_the_sample_builds_read_only_at_the_path_the_smoke_sends(self):
        # X3 stage 2: `smoke.py build-integrity` asks for /samples/folders/<name> and /samples/zips/<name>.zip.
        backend = self.text.split("  frontend-dev:")[0]
        self.assertEqual(re.findall(r"(?m)^      - type: volume\n        source: (\w+)\n        target: (\S+)\n        read_only: true$", backend), [("samples", "/samples")])
        self.assertEqual(self.text.count("type: volume"), 1)
        self.assertNotIn("type: bind", self.text)  # nothing of the host is mounted into the backend from here

    def test_the_backend_healthcheck_uses_bash_because_the_image_has_no_curl(self):
        self.assertIn("        - bash\n", self.text)
        self.assertIn("/dev/tcp/127.0.0.1/8080", self.text)
        self.assertIn("' 401 '", self.text)  # the unauthenticated answer proves a live gate, docs/api.md
        self.assertNotIn("curl", self.text.replace("no curl", ""))

    def test_the_dev_server_waits_for_a_healthy_backend(self):
        self.assertRegex(self.text, r"(?s)frontend-dev:\n    depends_on:\n      backend:\n        condition: service_healthy")


class Makefile(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = (ROOT / "Makefile").read_text(encoding="utf-8")

    def test_the_stack_is_the_five_files_in_order(self):
        files = re.search(r"(?m)^STACK_FILES := (.*)$", self.text).group(1)
        self.assertEqual(
            files,
            "-f docker-compose.yml -f backend/docker-compose.backend.yml -f frontend/docker-compose.yml -f docker-compose.integrated.yml -f docker-compose.security.yml",
        )

    def test_the_dev_server_is_on_by_default_and_off_for_0_no_false(self):
        self.assertRegex(self.text, r"(?m)^FRONTEND \?= 1$")
        self.assertIn("FRONTEND_ON := $(filter-out 0 no false,$(strip $(FRONTEND)))", self.text)
        self.assertIn("UP_SERVICES := $(if $(E2E_DB_ON),postgres-e2e,postgres) backend$(if $(FRONTEND_ON), frontend-dev)", self.text)
        self.assertIn("UP_TIMEOUT := $(if $(FRONTEND_ON),600,120)", self.text)
        # Nothing else decides on FRONTEND directly: every use goes through FRONTEND_ON.
        uses = [line for line in self.text.splitlines() if "$(FRONTEND)" in line and not line.startswith("#")]
        self.assertEqual(uses, ["FRONTEND_ON := $(filter-out 0 no false,$(strip $(FRONTEND)))"])

    def test_the_hosts_default_and_the_host_uid_are_exported_only_with_the_dev_server(self):
        block = re.search(r"(?ms)^ifneq \(\$\(FRONTEND_ON\),\)\n(.*?)^endif$", self.text).group(1)
        self.assertIn("export STACK_ALLOWED_HOSTS := backend", block)
        self.assertIn("export FRONTEND_UID", block)
        self.assertEqual(self.text.count("STACK_ALLOWED_HOSTS"), 1)  # set nowhere else

    def test_up_runs_the_preflight_first_then_the_port_probes_then_the_stack(self):
        self.assertRegex(self.text, r"(?m)^up: preflight$")
        lines = recipe(self.text, "up").splitlines()
        markers = ("PROBE_BACKEND", "PROBE_FRONTEND", "$(MAKE) --no-print-directory up-run")
        positions = [next(i for i, line in enumerate(lines) if marker in line) for marker in markers]
        self.assertEqual(positions, sorted(positions))
        self.assertIn("|| $(MAKE) --no-print-directory up-failed", lines[positions[2]])
        body = recipe(self.text, "up-run")
        self.assertIn("up -d --build --wait --wait-timeout $(UP_TIMEOUT) $(UP_SERVICES)", body)

    def test_a_failed_up_prints_the_state_and_the_logs_and_still_fails(self):
        body = recipe(self.text, "up-failed")
        self.assertIn("ps --all", body)
        self.assertIn("logs --no-color --tail 40 backend$(if $(FRONTEND_ON), frontend-dev)", body)
        lines = body.splitlines()
        self.assertTrue(all(line.startswith("\t-@") for line in lines[:-1]), "ps and logs may fail without hiding the status")
        self.assertEqual(lines[-1].strip(), "@$(PREFLIGHT) --up-failed")  # its status (1) is the status of `make up`

    def test_a_sub_make_is_only_ever_alone_on_its_line_so_a_dry_run_runs_no_docker(self):
        # GNU make runs a recipe line that mentions $(MAKE) even under -n; the sub-make inherits -n, so such a
        # line is a dry run if it holds nothing but sub-make calls. Every other line is only printed under -n.
        section = self.text.split("# --- X2:", 1)[1]
        for line in section.splitlines():
            if line.startswith("\t") and "$(MAKE)" in line:
                with self.subTest(line=line):
                    for forbidden in ("docker", "$(STACK)", "$(COMPOSE)", "$(PREFLIGHT)", "$(PORT_PROBE)", "$(SMOKE)", "$(TOOLS)", ";", "&&"):
                        self.assertNotIn(forbidden, line)
                    self.assertRegex(line, r"^\t@\$\(MAKE\) [^|]*( \|\| \$\(MAKE\) [^|]*)?$")
        for target in ("up-run", "up-failed", "port-check-backend", "port-check-frontend", "preflight", "smoke-checks", "smoke-build-integrity", "smoke-performance-budget", "smoke-audio-cues", "smoke-ui-contrast", "smoke-layout-stress", "smoke-session-stability", "smoke-ports", "smoke-logs", "down", "env"):
            self.assertNotIn("$(MAKE)", recipe(self.text, target), target)

    def test_a_busy_port_is_reported_by_the_preflight_tool(self):
        self.assertIn("PROBE_BACKEND = $(PORT_PROBE) infra-portprobe-backend || $(PREFLIGHT) --busy BACKEND_PORT", self.text)
        self.assertIn("PROBE_FRONTEND = $(PORT_PROBE) infra-portprobe-frontend || $(PREFLIGHT) --busy FRONTEND_PORT", self.text)

    def test_smoke_runs_every_step_to_the_end_and_fails_when_one_failed(self):
        self.assertRegex(self.text, r"(?m)^smoke: up$")
        self.assertEqual(recipe(self.text, "smoke").splitlines(), ["\t@$(MAKE) -k --no-print-directory smoke-checks smoke-build-integrity smoke-performance-budget smoke-audio-cues smoke-ui-contrast smoke-layout-stress smoke-session-stability smoke-ports smoke-logs"])
        # No `;`, `||` or `-` prefix that would swallow a status, anywhere in the smoke steps.
        for target in ("smoke-checks", "smoke-build-integrity", "smoke-performance-budget", "smoke-audio-cues", "smoke-ui-contrast", "smoke-layout-stress", "smoke-session-stability", "smoke-ports", "smoke-logs"):
            body = recipe(self.text, target)
            self.assertEqual(len(body.splitlines()), 1, target)
            for swallowed in (";", "||", "\t-"):
                self.assertNotIn(swallowed, body)
        self.assertIn("checks$(if $(FRONTEND_UP), --frontend)", recipe(self.text, "smoke-checks"))
        self.assertEqual(recipe(self.text, "smoke-build-integrity"), "\t@$(SMOKE) build-integrity\n")
        self.assertEqual(recipe(self.text, "smoke-performance-budget"), "\t@$(SMOKE) performance-budget\n")
        self.assertEqual(recipe(self.text, "smoke-audio-cues"), "\t@$(SMOKE) audio-cues\n")
        self.assertIn("ps --all --format json | $(SMOKE) ports", recipe(self.text, "smoke-ports"))
        logs = recipe(self.text, "smoke-logs")
        self.assertIn("logs --no-color --no-log-prefix backend$(if $(FRONTEND_UP), frontend-dev) | $(SMOKE) logs", logs)

    def test_the_dev_server_is_smoked_when_started_or_already_running(self):
        self.assertIn("FRONTEND_UP = $(or $(FRONTEND_ON),$(shell $(STACK) ps -q frontend-dev))", self.text)

    def test_down_removes_only_the_three_services_never_volumes_networks_or_orphans(self):
        self.assertIn("DOWN_SERVICES := backend frontend-dev $(if $(E2E_DB_ON),postgres-e2e,postgres)", self.text)
        body = recipe(self.text, "down")
        self.assertEqual(body.strip(), "@$(STACK) rm --stop --force $(DOWN_SERVICES)")
        for forbidden in (" -v", "--volumes", "prune", "docker stop", "docker rm", "docker system", "down", "ORPHANS", "orphans"):
            self.assertNotIn(forbidden, body)
        code = [line for line in self.text.splitlines() if not line.startswith("#")]
        for line in code:
            self.assertNotIn("$(ORPHANS)", line)
            self.assertNotIn("--remove-orphans", line)
        self.assertFalse([line for line in code if line.startswith("ORPHANS")])
        self.assertIn("export COMPOSE_IGNORE_ORPHANS := true", self.text)

    def test_env_writes_a_full_copy_with_a_generated_token_and_never_overwrites(self):
        self.assertRegex(self.text, r"(?m)^ENV_TARGET \?= \.env$")
        self.assertIn("MKENV := $(TOOLS) /repo/infra/scripts/mkenv.py", self.text)
        body = recipe(self.text, "env")
        refuse, write, say = body.splitlines()
        self.assertIn("$(if $(wildcard $(ENV_TARGET)),$(error", refuse)
        self.assertIn("never overwrites", refuse)
        # umask first, written under a temporary name, renamed only on success, removed on any failure.
        self.assertIn("@umask 077 && $(MKENV) > $(ENV_TARGET).tmp && mv $(ENV_TARGET).tmp $(ENV_TARGET) || { rm -f $(ENV_TARGET).tmp; exit 1; }", write)
        self.assertNotIn("SESSION_TOKEN", body)
        self.assertNotIn("$(shell", body)
        self.assertNotIn("$(MKENV)", say)
        phony = re.search(r"(?ms)^\.PHONY:(.*?)\n\n", self.text).group(1).replace("\\\n", " ").split()
        for target in ("env", "up-run", "up-failed", "smoke-checks", "smoke-build-integrity", "smoke-performance-budget", "smoke-audio-cues", "smoke-ui-contrast", "smoke-layout-stress", "smoke-session-stability", "smoke-ports", "smoke-logs"):
            self.assertIn(target, phony)

    def test_the_project_name_is_fixed(self):
        self.assertIn("COMPOSE := docker compose -p shipcheck --env-file $(ENV_FILE)", self.text)
        self.assertNotRegex(self.text, r"(?m)^(export )?PROJECT\w* *[:?]?=")

    def test_nothing_in_the_makefile_prunes_or_stops_foreign_containers(self):
        for forbidden in ("system prune", "volume prune", "docker stop", "docker kill", "docker rm"):
            self.assertNotIn(forbidden, self.text)

    def test_check_infra_includes_the_stack_rules_and_test_infra_the_stack_tests(self):
        self.assertRegex(self.text, r"(?m)^check-infra: .*\bcheck-stack\b")
        self.assertRegex(self.text, r"(?m)^test-infra: .*\btest-infra-stack\b")

    def test_the_session_token_never_appears_in_a_recipe_argument(self):
        for line in self.text.splitlines():
            if line.startswith("\t"):
                self.assertNotIn("SESSION_TOKEN", line, line)


def code_of(text):
    """The text without its comment lines (the comments explain the files and may name what the files must not hold)."""
    return "".join(line + "\n" for line in text.splitlines() if not line.lstrip().startswith("#"))


class ExternalOverrideFile(unittest.TestCase):
    """docker-compose.external.yml: the override that the Electron `external` run needs (stage 2 of X2)."""

    @classmethod
    def setUpClass(cls):
        cls.text = (ROOT / "docker-compose.external.yml").read_text(encoding="utf-8")
        cls.code = code_of(cls.text)

    def test_it_sets_two_literals_on_the_backend_and_the_smoke_container_and_nothing_else(self):
        self.assertEqual(re.findall(r"(?m)^  ([a-z][a-z0-9-]*):$", self.code), ["backend", "infra-smoke"])
        for name in ("backend", "infra-smoke"):
            block = service_block(self.code, name)
            with self.subTest(service=name):
                self.assertEqual(
                    re.findall(r"(?m)^      ([A-Z_]+): (.*)$", block),
                    [("SHIPCHECK_ALLOWED_ORIGINS", "http://localhost:4200,app://shipcheck"), ("SHIPCHECK_ALLOWED_HOSTS", "backend")],
                )
                self.assertEqual(block.strip().splitlines()[0].strip(), "environment:")
                self.assertEqual(len(block.strip().splitlines()), 3)
        top_level = re.findall(r"(?m)^([a-z]\w*):", self.code)
        self.assertEqual(top_level, ["services"])

    def test_the_values_are_literals_so_a_stray_variable_cannot_weaken_or_widen_them(self):
        self.assertNotIn("${", self.code)
        self.assertNotIn("SESSION_TOKEN", self.code)
        for forbidden in ("ports:", "image:", "build:", "volumes:", "network_mode", "privileged", "cap_add", "devices:", "profiles:", "*", "null"):
            self.assertNotIn(forbidden, self.code, forbidden)

    def test_it_says_why_it_is_an_override_and_not_the_default(self):
        self.assertIn("Why an override and not the default", self.text)
        self.assertIn("make smoke-external", self.text)

    def test_the_packaged_origin_is_in_no_other_compose_file_nor_in_the_environment_example(self):
        for name in ("docker-compose.yml", "docker-compose.integrated.yml", "docker-compose.security.yml", ".env.example"):
            with self.subTest(file=name):
                self.assertNotIn("app://", code_of((ROOT / name).read_text(encoding="utf-8")))
        self.assertEqual(self.code.count("app://shipcheck"), 2)  # backend and smoke container, nowhere else

    def test_the_default_origin_of_the_stack_is_still_the_dev_server_only(self):
        self.assertRegex((ROOT / ".env.example").read_text(encoding="utf-8"), r"(?m)^SHIPCHECK_ALLOWED_ORIGINS=http://localhost:4200$")
        compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        self.assertIn("SHIPCHECK_ALLOWED_ORIGINS: ${SHIPCHECK_ALLOWED_ORIGINS:-http://localhost:4200}", compose)


class ExternalWiring(unittest.TestCase):
    """The root Makefile and infra/external.mk: `EXTERNAL=1`, `make smoke-external`."""

    @classmethod
    def setUpClass(cls):
        cls.root = (ROOT / "Makefile").read_text(encoding="utf-8")
        cls.mk = (ROOT / "infra" / "external.mk").read_text(encoding="utf-8")

    def test_the_override_is_off_by_default_and_is_the_last_stack_file_only_when_on(self):
        self.assertRegex(self.root, r"(?m)^EXTERNAL \?= 0$")
        self.assertIn("EXTERNAL_ON := $(filter 1 yes true,$(strip $(EXTERNAL)))", self.root)  # an allow-list: anything else is off
        self.assertIn("EXTERNAL_FILE := $(if $(EXTERNAL_ON), -f docker-compose.external.yml)", self.root)
        self.assertIn("STACK := $(COMPOSE) --profile dev --profile tools $(STACK_FILES)$(EXTERNAL_FILE)", self.root)
        stack_files = re.search(r"(?m)^STACK_FILES := (.*)$", self.root).group(1)
        self.assertNotIn("external", stack_files)
        uses = [line for line in self.root.splitlines() if "$(EXTERNAL)" in line and not line.startswith("#")]
        self.assertEqual(uses, ["EXTERNAL_ON := $(filter 1 yes true,$(strip $(EXTERNAL)))"])  # everything else asks EXTERNAL_ON
        code = [line for line in code_of(self.root).splitlines() if "docker-compose.external.yml" in line]
        self.assertEqual(code, ["EXTERNAL_FILE := $(if $(EXTERNAL_ON), -f docker-compose.external.yml)"])  # named nowhere else

    def test_the_checks_know_which_stack_they_look_at(self):
        self.assertIn("check_stack.py$(if $(EXTERNAL_ON), --external)", recipe(self.root, "check-stack"))
        self.assertIn("checks$(if $(FRONTEND_UP), --frontend)$(if $(EXTERNAL_ON), --external)", recipe(self.root, "smoke-checks"))
        self.assertEqual(recipe(self.root, "check-stack-external").strip(), "@$(MAKE) --no-print-directory check-stack EXTERNAL=1")
        self.assertRegex(self.root, r"(?m)^check-infra: .*\bcheck-stack-external\b")
        phony = re.search(r"(?ms)^\.PHONY:(.*?)\n\n", self.root).group(1).replace("\\\n", " ").split()
        self.assertIn("check-stack-external", phony)

    def test_the_external_targets_are_included_and_declared(self):
        self.assertRegex(self.root, r"(?m)^include infra/external\.mk$")
        self.assertRegex(self.mk, r"(?m)^\.PHONY: frontend-build desktop-image smoke-external$")
        for target in ("frontend-build", "desktop-image", "smoke-external"):
            self.assertRegex(self.mk, rf"(?m)^{target}:$")  # no prerequisite: none of them starts or builds anything else

    def test_the_two_preparation_targets_are_lone_sub_makes_of_the_lanes(self):
        self.assertEqual(recipe(self.mk, "frontend-build"), "\t@$(MAKE) -C frontend build\n")
        self.assertEqual(recipe(self.mk, "desktop-image"), "\t@$(MAKE) -C desktop image\n")

    def test_smoke_external_runs_the_script_with_the_compose_commands_and_no_secret(self):
        body = recipe(self.mk, "smoke-external")
        self.assertEqual(
            body.strip(),
            '@SMOKE_EXTERNAL_STACK="$(STACK)" SMOKE_EXTERNAL_PREFLIGHT="$(PREFLIGHT)" SMOKE_EXTERNAL_ENV_FILE="$(ENV_FILE)" sh infra/scripts/smoke-external.sh',
        )
        for line in code_of(self.mk).splitlines():
            if line.startswith("\t"):
                self.assertNotIn("SESSION_TOKEN", line)
        # Not through the desktop lane's own target, which reports every failure as status 2.
        self.assertNotIn("make -C desktop external", code_of(self.mk))
        self.assertNotIn("$(MAKE) -C desktop external", code_of(self.mk))

    def test_nothing_in_the_external_targets_stops_removes_or_prunes(self):
        code = code_of(self.mk)
        for forbidden in ("docker stop", "docker rm", "docker kill", "prune", " down", " rm ", "--remove-orphans", " -v "):
            self.assertNotIn(forbidden, code)


class StackTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = (ROOT / "infra" / "tests" / "stack" / "Makefile").read_text(encoding="utf-8")

    def test_it_uses_the_pinned_tool_image_and_two_named_throwaway_containers(self):
        compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        image = re.search(r"(?m)^    image: (python:\S+)$", service_block(compose, "infra-tools")).group(1)
        self.assertIn(f"PYTHON_IMAGE := {image}\n", self.text)
        # The only containers it creates have fixed names in the project's namespace and are removed by those names.
        self.assertRegex(self.text, r"(?m)^PICKER := shipcheck-x2-test-port-picker$")
        self.assertRegex(self.text, r"(?m)^HOLDER := shipcheck-x2-test-port-holder$")
        # No stop, kill or prune; the picker is only asked for a port, the holder keeps it explicitly.
        self.assertEqual(sorted(set(re.findall(r"\$\(shell docker (\w+)", self.text))), ["port", "rm", "run"])
        removed = re.findall(r"docker rm -f ((?:\$\(\w+\) ?)+)", self.text)
        self.assertEqual([r.strip() for r in removed], ["$(PICKER) $(HOLDER)", "$(PICKER)", "$(HOLDER)"])
        self.assertEqual(len(re.findall(r"docker rm ", self.text)), 3)  # never by anything but those names

    def test_the_throwaway_containers_are_hardened_and_the_holder_port_is_chosen_by_docker(self):
        harden = re.search(r"(?m)^HARDEN := (.*)$", self.text).group(1)
        for flag in ("--read-only", "--cap-drop ALL", "--security-opt no-new-privileges", "--user 65534:65534"):
            self.assertIn(flag, harden)
        runs = re.findall(r"(?m)^\w+ := \$\(shell docker run .*$", self.text)
        self.assertEqual(len(runs), 2)
        for line in runs:
            self.assertIn("$(HARDEN)", line)
            self.assertNotIn("0.0.0.0", line)
        self.assertIn("-p 127.0.0.1::8000", runs[0])  # the engine picks the port
        self.assertIn("-p 127.0.0.1:$(HOLDER_PORT):8000", runs[1])  # held explicitly, the binding `make up` asks for

    def test_no_case_can_touch_the_real_project(self):
        # Every case either names the project-less COMPOSE of NOT_A_STACK or gives its own COMPOSE with another
        # project name; none of them leaves the project `shipcheck` to chance.
        self.assertRegex(self.text, r"(?m)^DRY_PROJECT := shipcheck-x2-dry-run$")
        self.assertIn('NOT_A_STACK := COMPOSE="docker compose -p $(DRY_PROJECT) --env-file .env.example"', self.text)
        cases = re.findall(r"(?m)^\$\(eval \$\(call RUN_CASE,(\w+),(.*)\)\)$", self.text)
        self.assertGreaterEqual(len(cases), 25)
        for name, arguments in cases:
            with self.subTest(case=name):
                self.assertTrue("$(NOT_A_STACK)" in arguments or "-p $(DRY_PROJECT)" in arguments, arguments)
                self.assertNotIn("-p shipcheck ", arguments)

    def test_the_announced_number_of_cases_is_the_number_of_cases(self):
        cases = re.findall(r"(?m)^\$\(eval \$\(call RUN_CASE,", self.text)
        announced = re.search(r"@echo stack tests: (\d+) cases ok", self.text).group(1)
        self.assertEqual(int(announced), len(cases))

    def test_every_case_is_checked(self):
        cases = re.findall(r"(?m)^\$\(eval \$\(call RUN_CASE,(\w+),", self.text)
        recipe_text = self.text.split("\ntest:\n", 1)[1]
        for name in cases:
            with self.subTest(case=name):
                self.assertRegex(recipe_text, rf"\$\(call CHECK,{name},")

    def test_the_case_files_are_ignored_by_git(self):
        ignored = (ROOT / "infra" / "tests" / "stack" / ".gitignore").read_text(encoding="utf-8").split()
        self.assertTrue({"out.env", "out.env.tmp", "fail.env", "fail.env.tmp"} <= set(ignored))

    def test_the_only_docker_command_of_the_recipe_removes_the_dry_run_network_by_name(self):
        recipe_text = self.text.split("\ntest:\n", 1)[1]
        commands = re.findall(r"docker (\w+ \w+) ", recipe_text)
        self.assertEqual(commands, ["network rm"])
        self.assertIn("docker network rm $(DRY_PROJECT)_default", recipe_text)


class EnvironmentFile(unittest.TestCase):
    def test_the_example_has_no_token_and_documents_the_ports(self):
        text = (ROOT / ".env.example").read_text(encoding="utf-8")
        self.assertRegex(text, r"(?m)^SHIPCHECK_SESSION_TOKEN=$")
        self.assertRegex(text, r"(?m)^BACKEND_PORT=8080$")
        self.assertRegex(text, r"(?m)^FRONTEND_PORT=4200$")


if __name__ == "__main__":
    unittest.main()
