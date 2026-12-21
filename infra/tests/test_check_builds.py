"""Tests of infra/scripts/check_builds.py and infra/builds.mk (task X24): a locally built image needs a `build:` section.

`make check-builds` feeds the script the real merged Compose files; here a small configuration is bent one rule at
a time, and the Makefile text is checked for the groups and the self-test. Run with `make test-infra`.
"""
import copy
import io
import json
import re
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import check_builds  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
GOOD = {"services": {
    "postgres": {"image": "postgres:19.0-alpine3.25"},
    "backend": {"image": "shipcheck-backend:dev", "build": {"context": "backend"}},
    "pkg-package": {"image": "shipcheck-desktop-package", "build": {"context": "."}},
    "unity": {"image": "mcr.microsoft.com/dotnet/sdk:9.0", "entrypoint": ["dotnet"]},
}}


def run(config, group="stack", raw=None):
    out, err = io.StringIO(), io.StringIO()
    stdin = io.StringIO(raw if raw is not None else json.dumps(config))
    return check_builds.main(stdin, out, err, [group]), out.getvalue(), err.getvalue()


class Rules(unittest.TestCase):
    def test_a_good_configuration_passes(self):
        code, out, err = run(GOOD)
        self.assertEqual((code, err), (0, ""))
        self.assertIn("4 services", out)

    def test_the_e11_bug_a_shipcheck_image_without_build_fails_and_names_the_service(self):
        bad = copy.deepcopy(GOOD)
        bad["services"]["exporters-package-unity"] = {"image": "shipcheck-exporters-unity:1"}
        code, out, err = run(bad, group="exporters")
        self.assertEqual((code, out), (1, ""))
        self.assertIn("check-builds[exporters]: exporters-package-unity: image shipcheck-exporters-unity:1", err)
        self.assertEqual(err.count("\n"), 1, "only the offender is named")

    def test_removing_the_build_of_a_good_service_makes_it_fail(self):
        for name in ("backend", "pkg-package"):
            bad = copy.deepcopy(GOOD)
            del bad["services"][name]["build"]
            code, _, err = run(bad)
            self.assertEqual(code, 1, name)
            self.assertIn(f"{name}: image ", err)

    def test_every_offender_is_named_in_order(self):
        bad = copy.deepcopy(GOOD)
        bad["services"]["b-late"] = {"image": "shipcheck-b"}
        bad["services"]["a-early"] = {"image": "shipcheck-a:2", "build": {}}  # an empty build is no build
        code, _, err = run(bad)
        self.assertEqual(code, 1)
        self.assertEqual([line.split(": ")[1] for line in err.splitlines()], ["a-early", "b-late"])

    def test_what_counts_as_a_local_image(self):
        for image in ("shipcheck-x", "shipcheck-x:1", "shipcheck-x:1.0_a", "shipcheck/x:1", "local/shipcheck-x:1",
                      "shipcheck-x@sha256:" + "a" * 64, "shipcheck-x:1@sha256:" + "a" * 64):
            self.assertTrue(check_builds.is_local(image), image)
        for image in ("postgres:19", "python:3.15.3-alpine3.25", "mcr.microsoft.com/playwright:v1.5-noble",
                      "eclipse-temurin:27.0.1.1_4-jdk-resolute", "myshipcheck-x:1", "x/myshipcheck:1", "", None, 3):
            self.assertFalse(check_builds.is_local(image), image)

    def test_a_service_without_an_image_is_not_this_checks_business(self):
        self.assertEqual(run({"services": {"x": {"build": {"context": "."}}, "y": {}}})[0], 0)
        self.assertEqual(run({})[0], 0)

    def test_bad_input_and_usage_are_exit_2_and_print_no_values(self):
        self.assertEqual(run(None, raw="not json")[0], 2)
        self.assertEqual(run(None, raw="[]")[0], 2)
        for argv in ([], ["a", "b"], ["Bad Group"]):
            self.assertEqual(check_builds.main(io.StringIO("{}"), io.StringIO(), io.StringIO(), argv), 2)
        bad = {"services": {"s": {"image": "shipcheck-s", "environment": {"SHIPCHECK_SESSION_TOKEN": "sekret-value"}}}}
        self.assertNotIn("sekret-value", run(bad)[2])

    def test_the_script_is_standard_library_only_offline_and_writes_nothing(self):
        code = (ROOT / "infra" / "scripts" / "check_builds.py").read_text(encoding="utf-8")
        self.assertEqual(sorted(re.findall(r"(?m)^(?:import|from) (\w+)", code)), ["json", "re", "sys"])
        for forbidden in ("write_text", "open(", "subprocess", "urllib", "socket"):
            self.assertNotIn(forbidden, code)


class Wiring(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.mk = (ROOT / "infra" / "builds.mk").read_text(encoding="utf-8")
        cls.root = (ROOT / "Makefile").read_text(encoding="utf-8")

    def test_the_groups_are_the_ones_the_lane_makefiles_merge(self):
        for group, files in {
            "backend": "-f docker-compose.yml -f backend/docker-compose.backend.yml",
            "frontend": "-f docker-compose.yml -f frontend/docker-compose.yml",
            "exporters": "-f exporters/docker-compose.exporters.yml",
            "e2e": "-f infra/e2e/docker-compose.yml",
            "e2e-mcp": "-f infra/e2e/docker-compose.mcp.yml",
        }.items():
            self.assertIn(f"BUILD_FILES_{group} := {files}\n", self.mk)
        self.assertIn("BUILD_FILES_stack := $(STACK_FILES) -f docker-compose.external.yml -f infra/e2e/docker-compose.db.yml\n", self.mk)
        for name in ("docker-compose.yml", "docker-compose.renderer.yml", "docker-compose.external.yml", "docker-compose.package.yml"):
            self.assertIn(f"desktop/{name}", re.search(r"BUILD_FILES_desktop := .*", self.mk).group(0))
        self.assertIn("BUILD_GROUPS := stack backend frontend desktop exporters e2e e2e-mcp\n", self.mk)

    def test_every_profile_is_rendered_and_a_file_in_no_group_is_an_error_and_site_is_never_listed(self):
        self.assertIn('config --format json | $(TOOLS) /repo/infra/scripts/check_builds.py $*', self.mk)
        self.assertIn('--profile "*"', self.mk)
        self.assertIn("$(error check-builds: Compose file(s) in no group of infra/builds.mk: $(BUILD_UNCOVERED))", self.mk)
        self.assertIn("filter-out site/%", self.mk)
        self.assertNotRegex(self.mk, r"(?m)^[^#\n]*\bsite/(?!%)")

    def test_it_is_plugged_into_the_root_makefile_and_check_infra_so_that_ci_runs_it(self):
        self.assertIn("include infra/builds.mk\n", self.root)
        line = re.search(r"(?m)^check-infra:.*$", self.root).group(0)
        self.assertIn(" check-builds check-builds-selftest ", line)

    def test_check_builds_renders_without_a_dotenv_or_a_session_token_regression_of_the_runner_failure(self):
        # GitHub (dev, 9c002e1): "required variable SHIPCHECK_SESSION_TOKEN is missing a value" in the desktop group,
        # because the render used .env / .env.example. It must use only the placeholder file, never .env.
        self.assertIn("BUILD_COMPOSE := docker compose -p shipcheck --env-file infra/check-builds.env\n", self.mk)
        recipes = [line for line in self.mk.splitlines() if "config --format json" in line]
        self.assertGreaterEqual(len(recipes), 3)
        for line in recipes:
            self.assertIn("$(BUILD_COMPOSE)", line)
            self.assertNotIn("$(COMPOSE)", line)
            self.assertNotIn("ENV_FILE", line)
        env = (ROOT / "infra" / "check-builds.env").read_text(encoding="utf-8")
        given = set(re.findall(r"(?m)^([A-Z_]+)=\S+$", env))
        compose = (ROOT / "docker-compose.yml").read_text(encoding="utf-8")
        for name in set(re.findall(r"\$\{([A-Z_]+):\?", compose)):
            self.assertIn(name, given, f"{name} is required by docker-compose.yml")
        self.assertIn("SHIPCHECK_SESSION_TOKEN", given)  # required by docker-compose.external.yml
        self.assertNotRegex(env, r"(?i)sk-|ghp_|[0-9a-f]{32}")  # placeholders, no secret
        self.assertIn("env -u SHIPCHECK_SESSION_TOKEN", self.mk)  # the self-test renders with the token unset

    def test_the_self_test_injects_a_service_without_build_and_demands_it_be_named(self):
        self.assertIn("image: shipcheck-injected:1", self.mk)
        self.assertIn('grep -q "injected-without-build"', self.mk)
        self.assertIn("-ne 1", self.mk)


if __name__ == "__main__":
    unittest.main()
